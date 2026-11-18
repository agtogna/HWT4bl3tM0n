package tech.gdservices.hwt4bl3tm0n

import kotlin.math.roundToLong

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
