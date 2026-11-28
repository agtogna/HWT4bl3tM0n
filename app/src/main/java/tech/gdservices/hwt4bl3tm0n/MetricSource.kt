package tech.gdservices.hwt4bl3tm0n

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** One stacked part of a metric; color is ARGB. Segments stack bottom to top; chart=false keeps it in bar/legend only, legend=false keeps it in the bar only. */
data class Segment(val name: String, val value: Float, val color: Long, val chart: Boolean = true, val legend: Boolean = true)

/**
 * value is the big number in [unit], null when it cannot be read right now.
 * max is the fixed axis maximum (100 for %), null = auto-scale; axisStart = the axis starts at this maximum and scales up (never down) past it, whatever max says. off marks a null value as "no source, gave up" (shown "off" instead of "n/a").
 */
data class Metric(
    val id: String,
    val label: String,
    val value: Float?,
    val unit: String = "%",
    val max: Float? = 100f,
    val segments: List<Segment> = emptyList(),
    val off: Boolean = false,
    val bar: Boolean = max != null, // stacked share bar; only meaningful when the segments sum to max
    val stacked: Boolean = true, // false: every chart segment is its own line from zero, not stacked on the previous
    val axisStart: Float? = null,
    val meter: Boolean = false, // no fixed max: the card still shows a bar of the current stacked values against the chart's axis maximum (DISK, NET)
)

/** Swap this to feed the dashboard from somewhere else (remote host, etc.). */
interface MetricSource {
    fun metrics(): Flow<List<Metric>>

    /** The newest incoming data as text lines, for the data view; empty when there is none or the source has no text form. */
    val raw: StateFlow<List<String>> get() = NO_RAW

    /** The unfiltered data (the server's /metrics_full) as text lines for the full page; null when the source has none, and the page is then not offered. */
    val full: StateFlow<List<String>?> get() = NO_FULL

    /** Tells the source whether the full page is on screen: it fetches [full] only then. */
    fun wantFull(on: Boolean) {}
}

private val NO_RAW = MutableStateFlow(emptyList<String>())
private val NO_FULL = MutableStateFlow<List<String>?>(null)

internal const val GREY = 0xFF3A3A44
internal const val GREEN = 0xFF4CAF50
internal const val RED = 0xFFE53935
internal const val ORANGE = 0xFFFFB300
internal const val BLUE = 0xFF42A5F5
internal const val PURPLE = 0xFF9575CD
internal const val CYAN = 0xFF26C6DA
internal const val PINK = 0xFFEC407A
internal const val YELLOW = 0xFFFFEE58
internal const val MAGENTA = 0xFFAB47BC

// rates from two cumulative readings; shared by every source that reads counters
internal fun cpu(prev: CpuTimes?, cur: CpuTimes?): Metric {
    val s = (if (prev != null && cur != null) cpuSplit(prev, cur) else null)
        ?: return Metric("cpu", "CPU", null)
    return Metric("cpu", "CPU", 100f - s[3], segments = listOf(
        Segment("sys", s[1], RED), Segment("usr", s[0], GREEN),
        Segment("iow", s[2], ORANGE), Segment("idle", s[3], GREY, chart = false, legend = false),
    ))
}

internal fun diskIo(prev: LongArray?, cur: LongArray?, secs: Float): Metric {
    if (prev == null || cur == null || secs <= 0f) return Metric("disk", "DISK", null, " MB/s", null, meter = true)
    fun mbs(c: Long, p: Long) = ((c - p) * 512f / 1e6f / secs).coerceAtLeast(0f)
    return disk(mbs(cur[0], prev[0]), mbs(cur[1], prev[1]))
}

/** DISK from rates the host measures itself: [bytesPerSec] is read, write. */
internal fun diskRate(bytesPerSec: DoubleArray): Metric = disk((bytesPerSec[0] / 1e6).toFloat(), (bytesPerSec[1] / 1e6).toFloat())

private fun disk(r: Float, w: Float) = Metric("disk", "DISK", r + w, " MB/s", null, listOf(Segment("read", r, CYAN), Segment("write", w, PINK)), meter = true)

internal fun net(prev: LongArray?, cur: LongArray?, secs: Float): Metric {
    if (prev == null || cur == null || secs <= 0f) return Metric("net", "NET", null, " KB/s", null, meter = true)
    fun kbs(c: Long, p: Long) = ((c - p) / 1000f / secs).coerceAtLeast(0f)
    val d = kbs(cur[0], prev[0])
    val u = kbs(cur[1], prev[1])
    return Metric("net", "NET", d + u, " KB/s", null, listOf(Segment("down", d, YELLOW), Segment("up", u, MAGENTA)), meter = true)
}
