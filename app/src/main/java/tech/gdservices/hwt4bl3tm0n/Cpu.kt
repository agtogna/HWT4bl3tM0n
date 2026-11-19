package tech.gdservices.hwt4bl3tm0n

class CpuTimes(val user: Long, val sys: Long, val iowait: Long, val total: Long)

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
