package tech.gdservices.hwt4bl3tm0n

import android.os.SystemClock
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

const val INTERVAL_S = 1.0
const val WINDOW_MS = 60_000L
const val SLOTS = (WINDOW_MS / (INTERVAL_S * 1000)).toInt()
const val SAVE_MS = 30_000L // history is also saved in stop(), so a longer gap only risks a killed process

/** cum[j] = running stack total up to and including the j-th chart segment (just its own value when the metric is not stacked). */
class Sample(val cum: FloatArray)

/**
 * slots is a ring buffer of SLOTS samples (null = unreadable); head is the next slot to write, t the uptime ms the newest sample arrived.
 * segs keeps the last known segments so an unreadable sample still draws. seq counts the samples written so far (0 for the first).
 * yHi is the current axis maximum: it grows with the peak and, once per sweep, drops by half the range the buffer no longer needs.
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
    // once per sweep (the head wrapped) the axis gives back half of its unneeded range, rounded up to a nice value; an empty buffer (source down) keeps it
    val need = c.yNeed()
    val hi = c.yMax().let { if (c.head == 0 && need < it && slots.any { s -> s != null }) niceMax((it + need) / 2).let { h -> if (h < it) h else need } else it } // rounding up must not stall the shrink
    Card(m, segs, slots, c.head, t, c.seq, hi, peaksOf(old?.peaks.orEmpty(), m.segments))
}

/** True when at least one metric of a sample is readable. */
internal fun isLive(list: List<Metric>) = list.any { it.value != null }

class DashboardViewModel(private val source: MetricSource, private val store: CardStore? = null) : ViewModel() {
    private var acc = store?.load().orEmpty()
    private val _cards = MutableStateFlow<List<Card>>(emptyList())
    val cards: StateFlow<List<Card>> = _cards.asStateFlow()
    val raw: StateFlow<List<String>> get() = source.raw
    val full: StateFlow<List<String>?> get() = source.full
    private val _live = MutableStateFlow(true)
    /** False while no metric of the last sample was readable (host down or scan gave up): the activity then lets the screen sleep. */
    val live: StateFlow<Boolean> = _live.asStateFlow()
    fun wantFull(on: Boolean) = source.wantFull(on)
    private var metricsJob: Job? = null
    private var lastSave = 0L
    // conflated: only the newest snapshot is written, and one writer keeps writes in order
    private val saves = Channel<List<Card>>(Channel.CONFLATED)

    // the async writer and the sync save in stop() share this lock; savedSeq keeps an older snapshot from overwriting a newer one
    private val saveLock = Any()
    private var savedSeq = -1L

    init { viewModelScope.launch(Dispatchers.IO) { for (snap in saves) write(snap) } }

    private fun write(snap: List<Card>) = synchronized(saveLock) {
        val v = snap.maxOfOrNull { it.seq } ?: -1L
        if (v > savedSeq) { store?.save(snap); savedSeq = v }
    }

    /** Starts the metric loop; called from onResume. */
    fun start() {
        if (metricsJob != null) return
        metricsJob = viewModelScope.launch {
            source.metrics().collect { list ->
                acc = nextCards(acc, list, SystemClock.uptimeMillis())
                _cards.value = acc
                _live.value = isLive(list)
                // save only while samples arrive, at most every SAVE_MS
                val now = SystemClock.elapsedRealtime()
                if (now - lastSave >= SAVE_MS) { lastSave = now; saves.trySend(acc) }
            }
        }
    }

    /** Stops the metric loop and saves; called from onStop and onDestroy. */
    fun stop() {
        metricsJob?.cancel()
        metricsJob = null
        saves.trySend(acc) // the writer thread saves it: the main thread must not wait on flash or on the writer's lock
    }
}
