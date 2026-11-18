package tech.gdservices.hwt4bl3tm0n

import android.os.SystemClock
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.roundToLong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn

/** Totals of the node_exporter series the dashboard uses; a group missing from the text is null (memKb: empty). */
internal class Prom(val cpu: CpuTimes?, val memKb: Map<String, Long>, val disk: LongArray?, val net: LongArray?)

private val PROM_LINE = Regex("""^([a-zA-Z_:][a-zA-Z0-9_:]*)(?:\{([^}]*)\})?\s+(\S+)""")
private val PROM_MODE = Regex("""mode="([^"]*)"""")
private val CPU_MODES = listOf("user", "nice", "system", "idle", "iowait", "irq", "softirq", "steal")

/** Parses Prometheus text exposition. Disk is in sectors (bytes/512) to match /proc/diskstats, net in bytes, cpu in jiffies (seconds*100). */
internal fun parseProm(text: String): Prom {
    val cpu = HashMap<String, Double>()
    val mem = HashMap<String, Long>()
    var read: Double? = null; var written: Double? = null; var rx: Double? = null; var tx: Double? = null
    for (line in text.lineSequence()) {
        val m = PROM_LINE.find(line.trim()) ?: continue // also skips blanks and # comments
        val v = m.groupValues[3].toDoubleOrNull()?.takeIf { it.isFinite() } ?: continue
        val name = m.groupValues[1]
        when {
            name == "node_cpu_seconds_total" -> PROM_MODE.find(m.groupValues[2])?.groupValues?.get(1)
                ?.takeIf { it in CPU_MODES }?.let { cpu[it] = (cpu[it] ?: 0.0) + v }
            name.startsWith("node_memory_") && name.endsWith("_bytes") ->
                mem[name.removePrefix("node_memory_").removeSuffix("_bytes")] = (v / 1024).toLong()
            name == "node_disk_read_bytes_total" -> read = (read ?: 0.0) + v
            name == "node_disk_written_bytes_total" -> written = (written ?: 0.0) + v
            name == "node_network_receive_bytes_total" -> rx = (rx ?: 0.0) + v
            name == "node_network_transmit_bytes_total" -> tx = (tx ?: 0.0) + v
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
    )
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
    return Metric("mem", "MEM", 100f * (total - avail) / total, segments = listOf(
        Segment("sys", p(sys), RED), Segment("run", p(run), BLUE),
        Segment("cache", p(cache), PURPLE), Segment("free", p(free), GREY, chart = false, legend = false),
    ))
}

private fun unreadable() = listOf(
    Metric("cpu", "CPU", null), Metric("mem", "MEM", null),
    Metric("disk", "DISK", null, " MB/s", null), Metric("net", "NET", null, " KB/s", null),
)

// shortcut: cleartext HTTP, no auth, fixed URL; fine on a trusted LAN, add TLS/config beyond that
class PrometheusMetricSource(private val url: String) : MetricSource {

    private fun fetch(): Prom? = try {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 1000; c.readTimeout = 1000
        try {
            if (c.responseCode != 200) null else parseProm(c.inputStream.bufferedReader().use { it.readText() })
        } finally { c.disconnect() }
    } catch (e: Exception) { null }

    override fun metrics(): Flow<List<Metric>> = flow {
        var prev: Prom? = null
        var prevT = 0L
        while (true) {
            delay((INTERVAL_S * 1000).toLong())
            val cur = fetch()
            val now = SystemClock.elapsedRealtime()
            if (cur == null) { prev = null; emit(unreadable()); continue }
            val p = prev
            val secs = (now - prevT) / 1000f
            emit(listOf(cpu(p?.cpu, cur.cpu), promMem(cur.memKb), diskIo(p?.disk, cur.disk, secs), net(p?.net, cur.net, secs)))
            prev = cur; prevT = now
        }
    }.flowOn(Dispatchers.IO)
}
