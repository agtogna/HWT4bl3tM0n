package tech.gdservices.hwt4bl3tm0n

import android.os.SystemClock
import java.io.Reader
import java.net.Inet4Address
import java.net.HttpURLConnection
import java.net.NetworkInterface
import java.net.URL
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.math.roundToLong
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull

private const val PORT = 9100
private const val SCAN_CONCURRENCY = 64
private const val MAX_BACKOFF_MS = 30_000L
private const val SCAN_GIVE_UP_MS = 60_000L
private const val MAX_BODY_CHARS = 1 shl 16 // real output is a few KB; 64 scan probes at once must not be able to fill the heap
private const val FETCH_DEADLINE_MS = 3000L // the 1 s socket timeouts are per read, so a trickling host would never hit them; the watchdog enforces this total
// sane per-series ceilings that keep sums and *100 within Long: byte counters can legitimately pass 1e15 (1 PB) on a busy host
private const val MAX_CPU_SECONDS = 1e12
private const val MAX_MEM_BYTES = 1e15
private const val MAX_COUNTER_BYTES = 9e17

// the fetch watchdog: disconnect() aborts a blocking connect/read that the socket timeouts do not
private val watchdog = ScheduledThreadPoolExecutor(1) { Thread(it, "fetch-watchdog").apply { isDaemon = true } }.apply { removeOnCancelPolicy = true }

/** Totals of the node_exporter series the dashboard uses; a group missing from the text is null (memKb: empty). */
internal class Prom(
    val cpu: CpuTimes?, val memKb: Map<String, Long>, val disk: LongArray?, val net: LongArray?,
    val temps: Map<String, Float> = emptyMap(), val fans: Map<String, Float> = emptyMap(), // temps by chip, fans by label or "chip sensor" (Celsius, RPM)
)

private val PROM_LINE = Regex("""^([a-zA-Z_:][a-zA-Z0-9_:]*)(?:\{([^}]*)\})?\s+(\S+)""")
private val PROM_MODE = Regex("""mode="([^"]*)"""")
private const val TEMP = "node_hwmon_temp_celsius"
private const val FAN = "node_hwmon_fan_rpm"

/** Value of [key] in a label set such as `chip="nvme",label="x"`; empty when absent. */
private fun promLabel(labels: String, key: String): String = PROM_LABELS.getValue(key).find(labels)?.groupValues?.get(1) ?: ""
private val PROM_LABELS = listOf("chip", "label", "sensor").associateWith { Regex("""\b$it="([^"]*)"""") }
private val CPU_MODES = listOf("user", "nice", "system", "idle", "iowait", "irq", "softirq", "steal")

/** Parses Prometheus text exposition. Disk is in sectors (bytes/512) to match /proc/diskstats, net in bytes, cpu in jiffies (seconds*100). */
internal fun parseProm(text: String): Prom {
    val cpu = HashMap<String, Double>()
    val mem = HashMap<String, Long>()
    val temps = HashMap<String, Float>(); val fans = HashMap<String, Float>()
    var read: Double? = null; var written: Double? = null; var rx: Double? = null; var tx: Double? = null
    for (line in text.lineSequence()) {
        val m = PROM_LINE.find(line.trim()) ?: continue // also skips blanks and # comments
        val name = m.groupValues[1]
        val labels = m.groupValues[2]
        val chip = if (name == TEMP || name == FAN) promLabel(labels, "chip") else ""
        val max = if (name == TEMP) 150.0 else if (name == FAN) 1e5 else if (name == "node_cpu_seconds_total") MAX_CPU_SECONDS else if (name.startsWith("node_memory_")) MAX_MEM_BYTES else MAX_COUNTER_BYTES
        val v = m.groupValues[3].toDoubleOrNull()?.takeIf { it in 0.0..max } ?: continue // drops NaN, Inf, negative and absurd values
        when {
            name == "node_cpu_seconds_total" -> PROM_MODE.find(labels)?.groupValues?.get(1)
                ?.takeIf { it in CPU_MODES }?.let { cpu[it] = (cpu[it] ?: 0.0) + v }
            name.startsWith("node_memory_") && name.endsWith("_bytes") ->
                mem[name.removePrefix("node_memory_").removeSuffix("_bytes")] = (v / 1024).toLong()
            name == "node_disk_read_bytes_total" -> read = (read ?: 0.0) + v
            name == "node_disk_written_bytes_total" -> written = (written ?: 0.0) + v
            name == "node_network_receive_bytes_total" -> rx = (rx ?: 0.0) + v
            name == "node_network_transmit_bytes_total" -> tx = (tx ?: 0.0) + v
            chip.isNotEmpty() -> {
                if (name == TEMP) temps[chip] = maxOf(temps[chip] ?: v.toFloat(), v.toFloat()) // two drives on one chip name: keep the hotter
                else {
                    val key = promLabel(labels, "label").ifEmpty { "$chip ${promLabel(labels, "sensor")}".trim() }.take(24) // a hostile label must not blow up the legend
                    fans[key] = maxOf(fans[key] ?: v.toFloat(), v.toFloat())
                }
            }
        }
    }
    fun j(k: String) = ((cpu[k] ?: 0.0) * 100).roundToLong()
    return Prom(
        cpu = if (cpu.isEmpty()) null else CpuTimes(
            user = j("user") + j("nice"), sys = j("system") + j("irq") + j("softirq"),
            iowait = j("iowait"), total = CPU_MODES.sumOf { j(it) },
        ),
        memKb = mem,
        disk = if (read == null && written == null) null else longArrayOf(((read ?: 0.0) / 512).toLong(), ((written ?: 0.0) / 512).toLong()),
        net = if (rx == null && tx == null) null else longArrayOf((rx ?: 0.0).toLong(), (tx ?: 0.0).toLong()),
        temps = temps, fans = fans,
    )
}

/** Reads at most [maxChars]; null when the body is longer, so a junk host counts as a failure. */
internal fun readCapped(r: Reader, maxChars: Int): String? {
    val sb = StringBuilder()
    val b = CharArray(8192)
    while (sb.length <= maxChars) {
        val n = r.read(b)
        if (n < 0) return sb.toString()
        sb.append(b, 0, n)
    }
    return null
}

/** MEM from MemAvailable plus the same segments as LocalMetricSource.mem(); null when MemTotal is missing. */
internal fun promMem(kb: Map<String, Long>): Metric {
    val total = kb["MemTotal"]?.takeIf { it > 0 }?.toFloat()
    val avail = kb["MemAvailable"]; val free = kb["MemFree"]
    if (total == null || avail == null || free == null) return Metric("mem", "MEM", null)
    val cache = (kb["Buffers"] ?: 0) + (kb["Cached"] ?: 0)
    val sys = (kb["Slab"] ?: 0) + (kb["KernelStack"] ?: 0) + (kb["PageTables"] ?: 0)
    val run = (total.toLong() - free - cache - sys).coerceAtLeast(0)
    fun p(v: Long) = 100f * v / total
    return Metric("mem", "MEM", 100f * (total - minOf(avail.toFloat(), total)) / total, segments = listOf(
        Segment("sys", p(sys), RED), Segment("run", p(run), BLUE),
        Segment("cache", p(cache), PURPLE), Segment("free", p(free), GREY, chart = false, legend = false),
    ))
}

private val TEMP_NAMES = listOf("coretemp" to "CPU", "acpitz" to "Chip", "amdgpu|nvidia|radeon|nouveau" to "GPU", "nvme" to "Disk") // acpitz is the generic ACPI zone: best guess for the chipset
private val TEMP_COLORS = mapOf("CPU" to RED, "Chip" to ORANGE, "GPU" to GREEN, "Disk" to CYAN)
private val FAN_COLORS = listOf(BLUE, GREEN, CYAN, PINK, YELLOW)

/** TEMP: the big number is the hottest sensor; every sensor group is its own unstacked line. Null when no sensor. */
internal fun promTemps(t: Map<String, Float>): Metric {
    val named = TEMP_NAMES.mapNotNull { (chips, name) -> t.filterKeys { it in chips.split('|') }.values.maxOrNull()?.let { name to it } }
    val hot = named.maxOfOrNull { it.second } ?: return Metric("temp", "TEMP", null, " C", 100f, bar = false)
    return Metric("temp", "TEMP", hot, " C", 100f, bar = false, stacked = false, axisStart = 100f, segments = named.map { (n, v) -> Segment(n, v, TEMP_COLORS.getValue(n)) })
}

/** FAN: the big number is the fastest fan; every fan is its own unstacked line, the first 3 by key are listed. Null when no fan. */
internal fun promFans(f: Map<String, Float>): Metric {
    val fans = f.toSortedMap().entries
    val top = f.values.maxOrNull() ?: return Metric("fan", "FAN", null, " RPM", null)
    return Metric("fan", "FAN", top, " RPM", null, stacked = false, axisStart = 1500f, segments = fans.mapIndexed { i, e -> Segment(e.key, e.value, FAN_COLORS[i % FAN_COLORS.size], legend = i < 3) })
}

private fun unreadable(off: Boolean = false) = listOf(
    Metric("cpu", "CPU", null, off = off), Metric("mem", "MEM", null, off = off),
    Metric("disk", "DISK", null, " MB/s", null, off = off), Metric("net", "NET", null, " KB/s", null, off = off),
    Metric("temp", "TEMP", null, " C", 100f, off = off), Metric("fan", "FAN", null, " RPM", null, off = off),
)

/** Other hosts of each own address's /24, e.g. 192.168.1.10 -> 192.168.1.1..254 minus .10. */
internal fun scanTargets(own: List<String>): List<String> = own.flatMap { ip ->
    val net = ip.substringBeforeLast('.')
    (1..254).map { "$net.$it" }.filter { it != ip }
}.distinct()

/** Wait before the next poll or scan after [fails] consecutive failures: INTERVAL_S doubling up to MAX_BACKOFF_MS. */
internal fun backoffMs(fails: Int): Long {
    val base = (INTERVAL_S * 1000).toLong()
    return if (fails <= 0) base else minOf(MAX_BACKOFF_MS, base shl minOf(fails, 6))
}

// shortcut: assumes a /24; fine on a home LAN, use mDNS/NSD beyond that. getNetworkInterfaces() can be null on some devices: that throws here and the scan finds nothing
private fun ownSiteLocalIps(): List<String> = NetworkInterface.getNetworkInterfaces().asSequence()
    .filter { it.isUp && !it.isLoopback }
    .flatMap { it.inetAddresses.asSequence() }
    .filterIsInstance<Inet4Address>().filter { it.isSiteLocalAddress }
    .mapNotNull { it.hostAddress }.toList()

// shortcut: cleartext HTTP, no auth; fine on a trusted LAN, add TLS/config beyond that
/**
 * Polls [url], or when null finds the server once at start by scanning the local /24s for :9100/metrics (SCAN_CONCURRENCY at a time; retried only until one is found,
 * and given up after SCAN_GIVE_UP_MS, when the cards show "off" and the flow ends; "off" can land up to FETCH_DEADLINE_MS late, the blocking probes cannot be interrupted).
 * The flow restarts, and so scans again, whenever the ViewModel's stateIn resubscribes (app backgrounded for more than 5 s).
 * After a drop it keeps polling the same address, backing off from INTERVAL_S doubling up to MAX_BACKOFF_MS until it answers again;
 * it still emits an unreadable sample every INTERVAL_S meanwhile, because the charts assume one slot per INTERVAL_S.
 */
class PrometheusMetricSource(private val url: String? = null) : MetricSource {

    private fun fetch(target: String, reuse: Boolean = false): Prom? = try {
        val c = URL(target).openConnection() as HttpURLConnection
        c.connectTimeout = 1000; c.readTimeout = 1000
        c.instanceFollowRedirects = false // a probed host must not make the tablet GET other addresses
        val abort = watchdog.schedule({ c.disconnect() }, FETCH_DEADLINE_MS, TimeUnit.MILLISECONDS)
        var pooled = false // the socket goes back to the pool only after a fully read 200; every other path disconnects
        try {
            if (c.responseCode != 200) null
            else c.inputStream.bufferedReader().use { r -> readCapped(r, MAX_BODY_CHARS) }?.also { pooled = reuse }?.let(::parseProm)
        } finally { abort.cancel(false); if (!pooled) c.disconnect() }
    } catch (e: Exception) { null }

    /** First host answering with node_cpu_seconds_total. The probes run in a detached scope: blocking ones still in flight after a winner finish alone (watchdog-bounded) instead of delaying the return. */
    private suspend fun scan(): String? {
        val found = CompletableDeferred<String?>()
        val sem = Semaphore(SCAN_CONCURRENCY)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val jobs = runCatching { scanTargets(ownSiteLocalIps()) }.getOrDefault(emptyList()).map { ip ->
                scope.launch { sem.withPermit {
                    val u = "http://$ip:$PORT/metrics"
                    if (!found.isCompleted && fetch(u)?.cpu != null) found.complete(u)
                } }
            }
            scope.launch { jobs.joinAll(); found.complete(null) }
            return found.await()
        } finally { scope.cancel() }
    }

    override fun metrics(): Flow<List<Metric>> = flow {
        var base = url
        var prev: Prom? = null
        var prevT = 0L
        var fails = 0 // consecutive failed scans or polls
        var fetchMs = 0L // last poll's duration, taken off the wait so samples land every INTERVAL_S, not INTERVAL_S + fetch (the head glide would stall)
        val deadline = SystemClock.elapsedRealtime() + SCAN_GIVE_UP_MS
        while (true) {
            var wait = backoffMs(fails)
            if (fails == 0) wait = (wait - fetchMs).coerceAtLeast(0)
            if (base == null) wait = wait.coerceAtMost(deadline - SystemClock.elapsedRealtime()).coerceAtLeast(0)
            var left = wait
            while (left > 0) {
                val step = minOf(left, (INTERVAL_S * 1000).toLong())
                delay(step); left -= step
                if (left > 0) emit(unreadable())
            }
            if (base == null) {
                emit(unreadable())
                val left = deadline - SystemClock.elapsedRealtime()
                base = if (left > 0) withTimeoutOrNull(left) { scan() } else null
                if (base == null && SystemClock.elapsedRealtime() >= deadline) { emit(unreadable(off = true)); return@flow }
                fails = if (base == null) fails + 1 else 0
                continue
            }
            val t0 = SystemClock.elapsedRealtime()
            val cur = fetch(base, reuse = true)
            val now = SystemClock.elapsedRealtime()
            fetchMs = now - t0
            if (cur == null) { prev = null; fails++; emit(unreadable()); continue }
            fails = 0
            val p = prev
            val secs = (now - prevT) / 1000f
            emit(listOf(cpu(p?.cpu, cur.cpu), promMem(cur.memKb), diskIo(p?.disk, cur.disk, secs), net(p?.net, cur.net, secs), promTemps(cur.temps), promFans(cur.fans)))
            prev = cur; prevT = now
        }
    }.flowOn(Dispatchers.IO)
}
