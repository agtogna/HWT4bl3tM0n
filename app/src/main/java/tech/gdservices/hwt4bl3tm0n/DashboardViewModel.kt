package tech.gdservices.hwt4bl3tm0n

import android.os.SystemClock
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.scan
import kotlinx.coroutines.flow.stateIn

const val INTERVAL_S = 0.5
const val WINDOW_MS = 60_000L
const val SLOTS = (WINDOW_MS / (INTERVAL_S * 1000)).toInt()

/** cum[j] = running stack total up to and including the j-th chart segment (just its own value when the metric is not stacked). */
class Sample(val cum: FloatArray)

/**
 * slots is a ring buffer of SLOTS samples (null = unreadable); head is the next slot to write, t the uptime ms the newest sample arrived.
 * segs keeps the last known segments so an unreadable sample still draws. seq counts the samples written so far (0 for the first).
 */
class Card(val metric: Metric, val segs: List<Segment>, val slots: Array<Sample?>, val head: Int, val t: Long, val seq: Long)

/** Next card list: each metric writes its sample into its ring slot at the head, then the head advances. */
internal fun nextCards(acc: List<Card>, list: List<Metric>, t: Long): List<Card> = list.map { m ->
    val old = acc.firstOrNull { it.metric.id == m.id }
    val segs = m.segments.ifEmpty { old?.segs.orEmpty() }
    val slots = old?.slots?.copyOf() ?: arrayOfNulls(SLOTS)
    val head = old?.head ?: 0
    slots[head] = if (m.value == null || m.segments.isEmpty()) null else {
        var run = 0f
        Sample(m.segments.filter { it.chart }.map { if (m.stacked) { run += it.value; run } else it.value }.toFloatArray())
    }
    Card(m, segs, slots, (head + 1) % SLOTS, t, (old?.seq ?: -1L) + 1)
}

class DashboardViewModel(source: MetricSource) : ViewModel() {
    val cards: StateFlow<List<Card>> = source.metrics()
        .scan(emptyList<Card>()) { acc, list -> nextCards(acc, list, SystemClock.uptimeMillis()) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
}
