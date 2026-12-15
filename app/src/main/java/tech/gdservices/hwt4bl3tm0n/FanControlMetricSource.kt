package tech.gdservices.hwt4bl3tm0n

import android.os.SystemClock
import java.io.Reader
import java.net.Inet4Address
import java.net.HttpURLConnection
import java.net.NetworkInterface
import java.net.URL
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.zip.CRC32
import kotlin.math.roundToLong
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull

private const val PORT = 9117 // the FanControl plugin (METRICS_SCHEMA.md); the Node server uses it too
private const val SCAN_CONCURRENCY = 64
private const val MAX_BACKOFF_MS = 30_000L
private const val SCAN_GIVE_UP_MS = 60_000L
private const val REMEMBERED_MS = 1000L // the remembered host's time to answer before the scan starts
private const val STALE_FAILS = 3 // failed polls (about 7 s with backoff) before a remembered address that has not answered since the flow started is scanned for again
private const val MAX_RAW_LINE = 200 // chars; a junk host must not make the data view lay out one huge line every second
private const val MAX_RAW_LINES = 150 // the data view shows the body as is; the FanControl plugin's /metrics_compact has about 100 series
private const val MAX_BODY_CHARS = 1 shl 16 // real output is a few KB; 64 scan probes at once must not be able to fill the heap
private const val MAX_FULL_CHARS = 1 shl 18 // /metrics_full lists every sensor, about 4x /metrics
private const val MAX_FULL_LINES = 2000 // the full page scrolls; lines beyond this are cut
private const val FULL_EVERY = 10 // polls between /metrics_full fetches while the full page is on screen
private const val FULL_STALE_FAILS = 3 // failed /metrics_full fetches in a row before the full page reads n/a
private const val COMPACT_RETRY = 30 // polls on plain /metrics before /metrics_layout + /metrics_compact are tried again after a failure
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
    val temps: Map<String, Float> = emptyMap(), val fans: Map<String, Float> = emptyMap(), // temps by chip (FanControl custom sensors, chip "mix", by "mix/" + label; each curve's source temperature by "curve/" + name), fans by label or "chip sensor" (Celsius, RPM)
    val diskRate: DoubleArray? = null, // read, write bytes/s summed from the host's own per-second series; null = the host has none, use the counters in [disk]
)

private val PROM_LINE = Regex("""^([a-zA-Z_:][a-zA-Z0-9_:]*)(?:\{([^}]*)\})?\s+(\S+)""")
private val PROM_MODE = Regex("""mode="([^"]*)"""")
// the series names of the Prometheus text; the data view's formulas (MainActivity SOURCES) are built from these
internal const val CPU = "node_cpu_seconds_total"
internal const val MEM = "node_memory_"
internal const val DISK_READ = "node_disk_read_bytes_total"
internal const val DISK_WRITTEN = "node_disk_written_bytes_total"
internal const val DISK_READ_RATE = "node_disk_read_bytes_per_second" // the host's own rates: its counters count whole megabytes, so their deltas read 0 most seconds
internal const val DISK_WRITE_RATE = "node_disk_write_bytes_per_second"
internal const val NET_RX = "node_network_receive_bytes_total"
internal const val NET_TX = "node_network_transmit_bytes_total"
internal const val TEMP = "node_hwmon_temp_celsius"
internal const val FAN = "node_hwmon_fan_rpm"
internal const val CURVE = "node_fancontrol_curve_source" // one row per FanControl curve: {curve, chip, sensor} names the temperature series that feeds it

/** Value of [key] in a label set such as `chip="nvme",label="x"`; empty when absent. */
private fun promLabel(labels: String, key: String): String = PROM_LABELS.getValue(key).find(labels)?.groupValues?.get(1) ?: ""
private val PROM_LABELS = listOf("chip", "label", "sensor", "curve").associateWith { Regex("""\b$it="([^"]*)"""") }
private val CPU_MODES = listOf("user", "nice", "system", "idle", "iowait", "irq", "softirq", "steal")

/** [text] as a number, or null for NaN, Inf, negative and absurd values (the ceiling depends on the series [name]). */
private fun promValue(name: String, text: String): Double? {
    val max = if (name == TEMP) 150.0 else if (name == FAN) 1e5 else if (name == CPU) MAX_CPU_SECONDS else if (name.startsWith(MEM)) MAX_MEM_BYTES else MAX_COUNTER_BYTES
    return text.toDoubleOrNull()?.takeIf { it in (if (name == TEMP) -100.0 else 0.0)..max } // a temperature can be below 0
}

/** Name of a fan: its label, else "chip sensor". */
private fun fanKey(labels: String) = promLabel(labels, "label").ifEmpty { "${promLabel(labels, "chip")} ${promLabel(labels, "sensor")}".trim() }.take(24) // a hostile label must not blow up the legend

/** Fan names of the raw [lines] in legend order (sorted, as promFans lists them). */
internal fun rawFanKeys(lines: List<String>): List<String> = lines.mapNotNull { l -> PROM_LINE.find(l.trim())?.takeIf { it.groupValues[1] == FAN && promValue(FAN, it.groupValues[3]) != null }?.let { fanKey(it.groupValues[2]) } }.distinct().sorted()

/** TEMP shows the temperature feeding each FanControl curve (named by the curve, [CURVE] rows) and every custom sensor (chip "mix"), curves first; with neither, the chip groups. A curve fed by a custom sensor repeats its value. */
private const val MIX = "mix"
private const val MIX_KEY = "mix/"
private const val CURVE_KEY = "curve/"

private const val MAX_LEGEND = 12 // legend entries per card (4 rows of 3); more series are charted but not listed, so a junk host cannot make the info block, and its saved height, huge

/** True for a hardware sensor's own limits (LibreHardwareMonitor "Warning Temperature" / "Critical Temperature"): not a reading, so the chip groups skip them. Custom sensors (chip "mix") carry user names and are exempt. */
private fun isThreshold(labels: String) = promLabel(labels, "label").let { it.contains("warning", true) || it.contains("critical", true) }

/** "chip/sensor" of the temperature series behind each TEMP line of the raw [lines], in legend order (as promTemps lists them); empty when TEMP falls back to the chip groups. */
internal fun rawTempKeys(lines: List<String>): List<String> {
    val seen = HashSet<String>() // chip/sensor of every valid temperature, a curve may use any
    val mix = ArrayList<Pair<String, String>>() // custom sensor legend name, chip/sensor
    val curves = ArrayList<Pair<String, String>>() // curve name, chip/sensor
    for (l in lines) {
        val m = PROM_LINE.find(l.trim()) ?: continue
        val labels = m.groupValues[2]
        val src = promLabel(labels, "chip") + "/" + promLabel(labels, "sensor")
        when (m.groupValues[1]) {
            TEMP -> if (promValue(TEMP, m.groupValues[3]) != null) { seen.add(src); if (promLabel(labels, "chip") == MIX) mix.add(fanKey(labels) to src) }
            CURVE -> curves.add(promLabel(labels, "curve") to src)
        }
    }
    // one entry per name, like promTemps, which merges equal names: the entry counts must match or the colors shift; ties go by source so the order is fixed
    fun order(l: List<Pair<String, String>>) = l.sortedWith(compareBy({ it.first }, { it.second })).distinctBy { it.first }.map { it.second }
    return order(curves.filter { it.second in seen }) + order(mix)
}

// muted tones, none of them a chart segment color, so a family-colored value is never mistaken for one a card uses
private val FAMILY_COLORS = longArrayOf(0xFFB0BEC5, 0xFFA1887F, 0xFF80CBC4, 0xFFE6EE9C, 0xFFFFAB91, 0xFFBCAAA4, 0xFF9FA8DA, 0xFFC5E1A5)

/** ARGB of the chart segment a raw line feeds, the same as on the cards; null when the line feeds none (MemTotal, MemAvailable). [fans] is rawFanKeys and [temps] rawTempKeys of the same lines. */
internal fun rawColor(line: String, fans: List<String>, temps: List<String> = emptyList()): Long? = lineColor(line, fans, temps, family = false)

/** Color of a raw line's value: its chart segment's ([rawColor]), else one per metric family (the name up to its third `_`, so node_hwmon_in_volts and node_hwmon_in_x share one); null for a line the parser drops. */
internal fun rawValueColor(line: String, fans: List<String>, temps: List<String> = emptyList()): Long? = lineColor(line, fans, temps, family = true)

private fun lineColor(line: String, fans: List<String>, temps: List<String>, family: Boolean): Long? {
    val m = PROM_LINE.find(line.trim()) ?: return null
    val name = m.groupValues[1]; val labels = m.groupValues[2]
    if (promValue(name, m.groupValues[3]) == null) return null // the parser drops this line, so it feeds no card
    val segment = when {
        name == CPU -> when (PROM_MODE.find(labels)?.groupValues?.get(1)) { "user", "nice" -> GREEN; "system", "irq", "softirq" -> RED; "iowait" -> ORANGE; else -> GREY }
        name.startsWith(MEM) -> when (name.removePrefix(MEM).removeSuffix("_bytes")) { "Buffers", "Cached" -> PURPLE; "Slab", "KernelStack", "PageTables" -> RED; "MemFree" -> GREY; else -> null }
        name == DISK_READ || name == DISK_READ_RATE -> CYAN
        name == DISK_WRITTEN || name == DISK_WRITE_RATE -> PINK
        name == NET_RX -> YELLOW
        name == NET_TX -> MAGENTA
        name == TEMP -> temps.indexOf(promLabel(labels, "chip") + "/" + promLabel(labels, "sensor")).let { i ->
            if (i >= 0) TEMP_CYCLE[i % TEMP_CYCLE.size]
            else if (temps.isNotEmpty() || (promLabel(labels, "chip") != MIX && isThreshold(labels))) null // curves or custom sensors present, or a drive limit: the other temperatures feed no card
            else TEMP_NAMES.firstOrNull { inGroup(promLabel(labels, "chip"), it.first) }?.let { TEMP_COLORS.getValue(it.second) }
        }
        name == FAN -> FAN_COLORS[fans.indexOf(fanKey(labels)).coerceAtLeast(0) % FAN_COLORS.size]
        else -> null
    }
    if (segment != null || !family) return segment
    return FAMILY_COLORS[(name.split('_').take(3).joinToString("_").hashCode() and 0x7fffffff) % FAMILY_COLORS.size]
}

/** Parses Prometheus text exposition. Disk is in sectors (bytes/512) to match /proc/diskstats, net in bytes, cpu in jiffies (seconds*100). */
internal fun parseProm(text: String): Prom {
    val cpu = HashMap<String, Double>()
    val mem = HashMap<String, Long>()
    val temps = HashMap<String, Float>(); val fans = HashMap<String, Float>()
    val bySensor = HashMap<String, Float>(); val curves = ArrayList<Pair<String, String>>() // temperature per chip/sensor; curve name to its source's chip/sensor
    var readRate: Double? = null; var writeRate: Double? = null
    var read: Double? = null; var written: Double? = null; var rx: Double? = null; var tx: Double? = null
    for (line in text.lineSequence()) {
        val m = PROM_LINE.find(line.trim()) ?: continue // also skips blanks and # comments
        val name = m.groupValues[1]
        val labels = m.groupValues[2]
        val chip = if (name == TEMP || name == FAN) promLabel(labels, "chip") else ""
        val v = promValue(name, m.groupValues[3]) ?: continue
        when {
            name == CPU -> PROM_MODE.find(labels)?.groupValues?.get(1)
                ?.takeIf { it in CPU_MODES }?.let { cpu[it] = (cpu[it] ?: 0.0) + v }
            name.startsWith(MEM) && name.endsWith("_bytes") ->
                mem[name.removePrefix(MEM).removeSuffix("_bytes")] = (v / 1024).toLong()
            name == DISK_READ -> read = (read ?: 0.0) + v
            name == DISK_WRITTEN -> written = (written ?: 0.0) + v
            name == CURVE -> curves.add(promLabel(labels, "curve") to promLabel(labels, "chip") + "/" + promLabel(labels, "sensor"))
            name == DISK_READ_RATE -> readRate = (readRate ?: 0.0) + v
            name == DISK_WRITE_RATE -> writeRate = (writeRate ?: 0.0) + v
            name == NET_RX -> rx = (rx ?: 0.0) + v
            name == NET_TX -> tx = (tx ?: 0.0) + v
            chip.isNotEmpty() -> {
                if (name == TEMP) {
                    bySensor[chip + "/" + promLabel(labels, "sensor")] = v.toFloat()
                    if (chip == MIX || !isThreshold(labels)) { // the chip groups must not read a drive's warning or critical limit as its temperature; a custom sensor is named by the user, whatever the name
                        val k = if (chip == MIX) MIX_KEY + fanKey(labels) else chip
                        temps[k] = maxOf(temps[k] ?: v.toFloat(), v.toFloat()) // two drives on one chip name: keep the hotter
                    }
                }
                else {
                    val key = fanKey(labels)
                    fans[key] = maxOf(fans[key] ?: v.toFloat(), v.toFloat())
                }
            }
        }
    }
    for ((curve, src) in curves) bySensor[src]?.let { temps[CURVE_KEY + curve] = maxOf(temps[CURVE_KEY + curve] ?: it, it) }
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
        diskRate = if (readRate == null && writeRate == null) null else doubleArrayOf(readRate ?: 0.0, writeRate ?: 0.0),
    )
}

/** A /metrics_layout or /metrics_compact body: the layout [id] and the lines between the `L<id>` and `C<crc>` frame lines. */
internal class Framed(val id: String, val lines: List<String>)

// shortcut: the CRC runs over the UTF-8 re-encoding of the decoded text; a body that is not UTF-8 fails it and the poll falls back to plain /metrics
internal fun crcHex(s: String): String = "%08x".format(CRC32().apply { update(s.toByteArray(Charsets.UTF_8)) }.value)

/** Splits `L<id>`, lines, `C<crc>`; null when a frame line is missing or the CRC of everything before the `C` line differs. */
internal fun parseFramed(body: String): Framed? {
    val end = body.trimEnd('\n').lastIndexOf('\n') + 1 // start of the C line
    val tail = body.substring(end).trim()
    val head = body.substring(0, end)
    if (end == 0 || !tail.startsWith("C") || tail.substring(1) != crcHex(head)) return null
    val rows = head.removeSuffix("\n").split('\n')
    if (!rows[0].startsWith("L")) return null
    return Framed(rows[0].substring(1), rows.drop(1))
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

/** MEM from MemAvailable, split into sys, run, cache and free; null when MemTotal, MemAvailable or MemFree is missing. */
internal fun promMem(kb: Map<String, Long>): Metric {
    val total = kb["MemTotal"]?.takeIf { it > 0 }?.toFloat()
    val avail = kb["MemAvailable"]; val free = kb["MemFree"] ?: avail // the plugin leaves MemFree out when Windows refuses the page-list call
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

// chips match by prefix: Linux hwmon names, then the plugin's (amdcpu_0, lpc_nct6798d, gpu_nvidia_0, nvme_2); acpitz and lpc are the generic board zones: best guess for the chipset
internal val TEMP_NAMES = listOf("coretemp|amdcpu|intelcpu" to "CPU", "acpitz|lpc" to "Chip", "amdgpu|nvidia|radeon|nouveau|gpu|adlx" to "GPU", "nvme|ahci|hdd|ssd" to "Disk")
private fun inGroup(chip: String, chips: String) = chips.split('|').any { chip.startsWith(it) }
private val TEMP_COLORS = mapOf("CPU" to RED, "Chip" to ORANGE, "GPU" to GREEN, "Disk" to CYAN)
private val TEMP_CYCLE = listOf(RED, ORANGE, GREEN, CYAN, PURPLE, YELLOW, PINK, BLUE)
private val FAN_COLORS = listOf(BLUE, GREEN, CYAN, PINK, YELLOW)

/** TEMP: the big number is the hottest sensor; every curve's source and every custom sensor (else every chip group) is its own unstacked line. Null when no sensor. */
internal fun promTemps(t: Map<String, Float>): Metric {
    val mix = t.filterKeys { it.startsWith(CURVE_KEY) }.toSortedMap().entries.toList() + t.filterKeys { it.startsWith(MIX_KEY) }.toSortedMap().entries
    // names are cut for the legend only: two long curve names with one prefix stay two lines
    if (mix.isNotEmpty()) return Metric("temp", "TEMP", mix.maxOf { it.value }, " C", 100f, bar = false, stacked = false, axisStart = 100f,
        segments = mix.mapIndexed { i, e -> Segment(e.key.substringAfter('/').take(24), e.value, TEMP_CYCLE[i % TEMP_CYCLE.size], legend = i < MAX_LEGEND) })
    val named = TEMP_NAMES.mapNotNull { (chips, name) -> t.filterKeys { inGroup(it, chips) }.values.maxOrNull()?.let { name to it } }
    val hot = named.maxOfOrNull { it.second } ?: return Metric("temp", "TEMP", null, " C", 100f, bar = false)
    return Metric("temp", "TEMP", hot, " C", 100f, bar = false, stacked = false, axisStart = 100f, segments = named.map { (n, v) -> Segment(n, v, TEMP_COLORS.getValue(n)) })
}

/** FAN: the big number is the fastest fan; every fan is its own unstacked line, the first [MAX_LEGEND] by key are listed. Null when no fan. */
internal fun promFans(f: Map<String, Float>): Metric {
    val fans = f.toSortedMap().entries
    val top = f.values.maxOrNull() ?: return Metric("fan", "FAN", null, " RPM", null)
    return Metric("fan", "FAN", top, " RPM", null, stacked = false, axisStart = 1500f, segments = fans.mapIndexed { i, e -> Segment(e.key, e.value, FAN_COLORS[i % FAN_COLORS.size], legend = i < MAX_LEGEND) })
}

private fun unreadable(off: Boolean = false) = listOf(
    Metric("cpu", "CPU", null, off = off), Metric("mem", "MEM", null, off = off),
    Metric("disk", "DISK", null, " MB/s", null, off = off, meter = true), Metric("net", "NET", null, " KB/s", null, off = off, meter = true),
    Metric("temp", "TEMP", null, " C", 100f, off = off), Metric("fan", "FAN", null, " RPM", null, off = off),
)

/** Other hosts of each own address's /24, e.g. 192.168.1.10 -> 192.168.1.1..254 minus .10. */
internal fun scanTargets(own: List<String>): List<String> = own.flatMap { ip ->
    val net = ip.substringBeforeLast('.')
    (1..254).map { "$net.$it" }.filter { it != ip }
}.distinct()

/** True when [url]'s host is an IPv4 address on the /24 of one of [own], the only networks the scan covers: a remembered host elsewhere is not worth a probe. */
internal fun onSameNet(own: List<String>, url: String): Boolean {
    val host = url.substringAfter("://").substringBefore('/').substringBefore(':')
    return Regex("""\d{1,3}(\.\d{1,3}){3}""").matches(host) && own.any { it.substringBeforeLast('.') == host.substringBeforeLast('.') }
}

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

/** True when [s] (an error body) ended within 4 KiB and is closed, so its connection can be reused. */
internal fun drained(s: java.io.InputStream?): Boolean {
    if (s == null) return true
    s.use {
        var left = 4096
        val buf = ByteArray(512)
        while (left > 0) {
            val r = s.read(buf)
            if (r < 0) return true
            left -= r
        }
    }
    return false
}

/** Body of a 200 from [target], null on any failure, other status or a body over [maxChars]. [reuse] puts the socket back in the keep-alive pool after a fully read 200. */
private fun httpGet(target: String, reuse: Boolean, maxChars: Int): String? = try {
    val c = URL(target).openConnection() as HttpURLConnection
    c.connectTimeout = 1000; c.readTimeout = 1000
    c.instanceFollowRedirects = false // a probed host must not make the tablet GET other addresses
    val abort = watchdog.schedule({ c.disconnect() }, FETCH_DEADLINE_MS, TimeUnit.MILLISECONDS)
    var pooled = false // the socket goes back to the pool only after a fully read response; every other path disconnects
    try {
        if (c.responseCode != 200) { // a 404 (no /metrics_full, no compact) is drained and its socket kept: a new connect costs radio time
            pooled = reuse && drained(c.errorStream)
            null
        } else c.inputStream.bufferedReader().use { r -> readCapped(r, maxChars) }?.also { pooled = reuse }
    } finally { abort.cancel(false); if (!pooled) c.disconnect() }
} catch (e: Exception) { null }

// shortcut: cleartext HTTP, no auth; fine on a trusted LAN, add TLS/config beyond that
/**
 * Polls [url], or when null finds the server by scanning the local /24s for :9117 /metrics (SCAN_CONCURRENCY at a time; retried only until one is found,
 * and given up after SCAN_GIVE_UP_MS, when the cards show "off" and the flow ends; "off" can land up to FETCH_DEADLINE_MS late, the blocking probes cannot be interrupted).
 * The address found is kept on this instance, so a restarted flow (the activity stopped and resumed, e.g. screen off and on) polls it at once instead of scanning again;
 * if it fails STALE_FAILS polls in a row before answering once in that flow (the PC may have a new DHCP lease), it is dropped and the flow scans again. A pinned [url] is never dropped.
 * After a drop it keeps polling the same address, backing off from INTERVAL_S doubling up to MAX_BACKOFF_MS until it answers again;
 * it still emits an unreadable sample every INTERVAL_S meanwhile, because the charts assume one slot per INTERVAL_S.
 * [now] (uptime ms) and [get] (see httpGet) are parameters only so tests can run the loop without Android or a network.
 */
class FanControlMetricSource(
    url: String? = null,
    private val now: () -> Long = SystemClock::elapsedRealtime,
    private val get: (String, Boolean, Int) -> String? = ::httpGet,
    remembered: String? = null, // the last /metrics url that answered, from an earlier run: a scan asks it first when it is on one of this network's /24s
    private val onFound: (String) -> Unit = {}, // called with each url that answers and differs from the last one, to remember it
    private val ownIps: () -> List<String> = ::ownSiteLocalIps,
) : MetricSource {

    private val _raw = MutableStateFlow(emptyList<String>())
    override val raw: StateFlow<List<String>> = _raw
    private val _full = MutableStateFlow<List<String>?>(null)
    override val full: StateFlow<List<String>?> = _full
    @Volatile private var want = false
    override fun wantFull(on: Boolean) { want = on }
    private val pinned = url
    @Volatile private var found = url
    private var lastFound = remembered
    private var layout: Framed? = null // the /metrics_layout of the host being polled; null = fetch it
    private var plainLeft = 0 // polls still on plain /metrics after /metrics_layout or /metrics_compact failed

    private fun fetch(target: String, reuse: Boolean = false, onBody: ((String) -> Unit)? = null): Prom? =
        get(target, reuse, MAX_BODY_CHARS)?.also { onBody?.invoke(it) }?.let(::parseProm)

    private fun setRaw(body: String) {
        _raw.value = body.lineSequence().filter { it.isNotBlank() && !it.startsWith("#") }.take(MAX_RAW_LINES).map { it.take(MAX_RAW_LINE) }.toList()
    }

    /** The sample lines of [root]'s /metrics from its layout and compact bodies; null when either is missing, fails its CRC or the layout id changed twice. */
    private fun compactText(root: String): String? {
        repeat(2) {
            val l = layout ?: get("$root/metrics_layout", true, MAX_BODY_CHARS)?.let(::parseFramed)?.takeIf { it.id == crcHex(it.lines.joinToString("") { k -> k + "\n" }) } ?: return null
            layout = l
            val c = parseFramed(get("$root/metrics_compact", true, MAX_BODY_CHARS) ?: return null) ?: return null
            if (c.id == l.id && c.lines.size == l.lines.size) return l.lines.zip(c.lines) { k, v -> "$k $v" }.joinToString("\n")
            layout = null // the server's sensor list changed: fetch the layout again
        }
        return null
    }

    /** One poll of [base] (its /metrics url): compact when the server has it, else plain /metrics, which is then kept for COMPACT_RETRY polls. */
    private fun poll(base: String): Prom? {
        val tryCompact = plainLeft <= 0
        if (tryCompact) compactText(base.removeSuffix("/metrics"))?.let { return parseProm(it).also { _ -> setRaw(it) } } else plainLeft--
        return fetch(base, reuse = true, ::setRaw).also { if (it != null && tryCompact) plainLeft = COMPACT_RETRY }
    }

    private fun fullLines(body: String) = body.lineSequence().filter { it.isNotBlank() && !it.startsWith("#") }.take(MAX_FULL_LINES).map { it.take(MAX_RAW_LINE) }.toList()

    /** The remembered host if it answers within [REMEMBERED_MS] and is on this network, else the first host answering with node_cpu_seconds_total. The probes run in a detached scope: blocking ones still in flight after a winner finish alone (watchdog-bounded) instead of delaying the return. */
    private suspend fun scan(): String? {
        val hit = CompletableDeferred<String?>()
        val sem = Semaphore(SCAN_CONCURRENCY)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val own = runCatching { ownIps() }.getOrDefault(emptyList())
            lastFound?.takeIf { onSameNet(own, it) }?.let { u -> // asked alone for up to REMEMBERED_MS, then the scan starts (a probe still running ends by its own watchdog)
                val ok = CompletableDeferred<Boolean>()
                scope.launch { ok.complete(fetch(u)?.cpu != null) }
                if (withTimeoutOrNull(REMEMBERED_MS) { ok.await() } == true) return u
            }
            val jobs = scanTargets(own).map { ip ->
                scope.launch { sem.withPermit {
                    val u = "http://$ip:$PORT/metrics"
                    if (!hit.isCompleted && fetch(u)?.cpu != null) hit.complete(u)
                } }
            }
            scope.launch { jobs.joinAll(); hit.complete(null) }
            return hit.await()
        } finally { scope.cancel() }
    }

    override fun metrics(): Flow<List<Metric>> = flow {
        var base = found
        var prev: Prom? = null
        var prevT = 0L
        var fails = 0 // consecutive failed scans or polls
        var answered = false // a poll succeeded in this flow
        var probed = false // /metrics_full was asked since the host last answered
        var wasOn = false // the full page was on screen at the previous poll
        var fullIn = 0 // polls until the next /metrics_full fetch
        var fullJob: Job? = null
        var fullFails = 0 // consecutive failed /metrics_full fetches
        val fullScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val deadline = now() + SCAN_GIVE_UP_MS
        try {
            while (true) {
                var wait = backoffMs(fails)
                if (base == null) wait = wait.coerceAtMost(deadline - now()).coerceAtLeast(0)
                var left = wait
                while (left > 0) {
                    val step = minOf(left, (INTERVAL_S * 1000).toLong())
                    delay(step); left -= step
                    if (left > 0) emit(unreadable())
                }
                if (base == null) {
                    emit(unreadable())
                    val left = deadline - now()
                    base = if (left > 0) withTimeoutOrNull(left) { scan() } else null
                    found = base
                    fullJob?.cancel(); resetHost()
                    if (base == null && now() >= deadline) { emit(unreadable(off = true)); return@flow }
                    fails = if (base == null) fails + 1 else 0
                    probed = false
                    continue
                }
                val cur = poll(base)
                val t = now()
                if (cur == null) {
                    prev = null; fails++; _raw.value = emptyList(); emit(unreadable())
                    probed = false // asked again once the host answers
                    if (!answered && base != pinned && fails >= STALE_FAILS) { base = null; found = null; fails = 0; fullJob?.cancel(); resetHost() }
                    continue
                }
                answered = true; fails = 0
                if (base != lastFound) { lastFound = base; onFound(base) }
                val p = prev
                val secs = (t - prevT) / 1000f
                emit(listOf(cpu(p?.cpu, cur.cpu), promMem(cur.memKb), cur.diskRate?.let(::diskRate) ?: diskIo(p?.disk, cur.disk, secs), net(p?.net, cur.net, secs), promTemps(cur.temps), promFans(cur.fans)))
                prev = cur; prevT = t
                // /metrics_full: asked once per host (answering 200 puts the full page in the tap cycle), then only while that page is on screen: at once, then every FULL_EVERY polls
                val on = want
                if (on && !wasOn) fullIn = 0
                wasOn = on
                if (fullJob?.isActive != true && (!probed || (on && _full.value != null && fullIn-- <= 0))) {
                    probed = true; fullIn = FULL_EVERY - 1
                    val url = "${base.removeSuffix("/metrics")}/metrics_full"
                    fullJob = fullScope.launch(start = CoroutineStart.ATOMIC) { // off the poll loop: a slow 256 KiB body must not delay the next sample
                        val body = get(url, true, MAX_FULL_CHARS)
                        ensureActive() // a cancelled fetch (host changed, flow ended) must not write
                        if (body != null) { fullFails = 0; _full.value = fullLines(body) }
                        else if (_full.value != null && ++fullFails >= FULL_STALE_FAILS) _full.value = emptyList() // the page reads n/a instead of showing old lines
                    }
                }
            }
        } finally { fullScope.cancel() }
    }.flowOn(Dispatchers.IO)

    private fun resetHost() { layout = null; plainLeft = 0; _full.value = null }
}
