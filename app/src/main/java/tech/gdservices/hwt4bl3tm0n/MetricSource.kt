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
)

/** Swap this to feed the dashboard from somewhere else (remote host, etc.). */
interface MetricSource {
    fun metrics(): Flow<List<Metric>>

    /** The newest incoming data as text lines, for the data view; empty when there is none or the source has no text form. */
    val raw: StateFlow<List<String>> get() = NO_RAW
}

private val NO_RAW = MutableStateFlow(emptyList<String>())
