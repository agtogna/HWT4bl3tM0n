package tech.gdservices.hwt4bl3tm0n

import android.os.SystemClock
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.stateIn

const val INTERVAL_S = 0.5
const val WINDOW_MS = 60_000L
const val SLOTS = (WINDOW_MS / (INTERVAL_S * 1000)).toInt()

/** cum[j] = running stack total up to and including the j-th chart segment (just its own value when the metric is not stacked). */
class Sample(val cum: FloatArray)

/**
 * slots is a ring buffer of SLOTS samples (null = unreadable); head is the next slot to write, t the uptime ms the newest sample arrived.
 * segs keeps the last known segments so an unreadable sample still draws. seq counts the samples written so far (0 for the first).
 * yHi is the largest axis maximum seen so far, so a scale that grew stays after the peak scrolls out of the buffer.
 * peaks holds the largest value per segment name since the app started (shown as max on DISK and NET); not saved, a restart begins empty.
 */
class Card(val metric: Metric, val segs: List<Segment>, val slots: Array<Sample?>, val head: Int, val t: Long, val seq: Long, val yHi: Float = 0f, val peaks: Map<String, Float> = emptyMap())

/** [old] with each segment's value kept when it is the largest so far. */
private fun peaksOf(old: Map<String, Float>, segs: List<Segment>) = segs.fold(old) { acc, s -> if (s.value > (acc[s.name] ?: -1f)) acc + (s.name to s.value) else acc }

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
    val c = Card(m, segs, slots, (head + 1) % SLOTS, t, (old?.seq ?: -1L) + 1, old?.yHi ?: 0f)
    Card(m, segs, slots, c.head, t, c.seq, c.yMax(), peaksOf(old?.peaks.orEmpty(), m.segments))
}

class DashboardViewModel(source: MetricSource, private val store: CardStore? = null) : ViewModel() {
    // not scan(seed): that would emit the seed itself, with placeholder metrics, before the first live sample
    val cards: StateFlow<List<Card>> = flow {
        var acc = store?.load().orEmpty()
        source.metrics().collect { list -> acc = nextCards(acc, list, SystemClock.uptimeMillis()); emit(acc) }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    // a kill gives no callback, so save every few seconds
    init { store?.let { s -> viewModelScope.launch(Dispatchers.IO) { while (true) { delay(5000); s.save(cards.value) } } } }
}
