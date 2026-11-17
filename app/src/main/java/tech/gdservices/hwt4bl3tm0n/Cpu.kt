package tech.gdservices.hwt4bl3tm0n

class CpuTimes(val user: Long, val sys: Long, val iowait: Long, val total: Long)

internal val WS = Regex("\\s+")

/** Parses the aggregate "cpu ..." line of /proc/stat. user includes nice, sys includes irq/softirq. */
fun parseCpuLine(line: String): CpuTimes? {
    val f = line.trim().split(WS)
    if (f.size < 6 || f[0] != "cpu") return null
    val v = f.drop(1).mapNotNull { it.toLongOrNull() }
    if (v.size < 5) return null
    return CpuTimes(
        user = v[0] + v[1],
        sys = v[2] + v.getOrElse(5) { 0 } + v.getOrElse(6) { 0 },
        iowait = v[4],
        total = v.take(8).sum(),
    )
}

/** [usr, sys, iowait, idle] in percent, summing to 100. */
fun cpuSplit(prev: CpuTimes, cur: CpuTimes): FloatArray? {
    val dt = cur.total - prev.total
    if (dt <= 0) return null
    fun pct(c: Long, p: Long) = (100f * (c - p) / dt).coerceAtLeast(0f)
    val usr = pct(cur.user, prev.user)
    val sys = pct(cur.sys, prev.sys)
    val iow = pct(cur.iowait, prev.iowait)
    return floatArrayOf(usr, sys, iow, (100f - usr - sys - iow).coerceAtLeast(0f))
}
