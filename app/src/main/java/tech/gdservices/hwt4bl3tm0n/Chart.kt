package tech.gdservices.hwt4bl3tm0n

import android.os.SystemClock
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableLongState
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import kotlin.math.pow

private val Grid = Color.White.copy(alpha = 0.22f)
private val Axis = Color.White.copy(alpha = 0.45f)
private val Paper = Color(0xFF33FF66).copy(alpha = 0.12f)
private const val GRID_COLS = 6
private const val PAPER_COLS = 12
private const val PAPER_ROWS = 4
private const val ERASE_GAP = 1.5f // slots of blank between the head and the old sweep

private const val FRAME_NS = 30_000_000L // ~30 fps: ticks closer than this are skipped, so on a 60 Hz display every second vsync redraws

/** Frame time shared by all charts, ticking at most every [FRAME_NS]; provide it once with [rememberFrameTicker] so there is a single vsync loop. */
val LocalFrame = staticCompositionLocalOf<MutableLongState> { error("no frame ticker provided") }

@Composable
fun rememberFrameTicker(): MutableLongState {
    val frame = remember { mutableLongStateOf(0L) }
    LaunchedEffect(Unit) { while (true) withFrameNanos { if (it - frame.longValue >= FRAME_NS) frame.longValue = it } }
    return frame
}

/** Smallest 1/2/5 x 10^k at or above v. */
internal fun niceMax(v: Float): Float {
    if (v <= 0f) return 1f
    val p = 10f.pow(kotlin.math.floor(kotlin.math.log10(v)))
    val m = v / p
    return p * (listOf(1f, 2f, 3f, 4f, 5f, 6f, 8f).firstOrNull { m <= it } ?: 10f)
}

/** Axis maximum: [yNeed], or the larger earlier value (yHi): the axis grows at once and shrinks only in [nextCards], once per sweep. */
internal fun Card.yMax() = maxOf(yHi, yNeed())

/** Smallest axis maximum the buffer needs: the metric's fixed max, else the peak rounded up to a nice value (1, 2, 3, 4, 5, 6, 8 x 10^k), at least axisStart. */
internal fun Card.yNeed(): Float {
    val start = metric.axisStart
    if (start == null) metric.max?.let { return it }
    var peak = 0f
    for (s in slots) if (s != null && s.cum.isNotEmpty()) for (v in s.cum) peak = maxOf(peak, v)
    return if (start == null || peak > start) niceMax(peak * 1.05f) else start // niceMax steps are coarse: under the start it must not jump
}

internal fun Card.yTicks(yMax: Float) =
    if (metric.max != null) listOf(0f, .25f, .5f, .75f, 1f).map { it * yMax } else listOf(0f, yMax / 2, yMax)

/** Per chart segment: fill, glowing outline and dot colors, bright for the current sweep and dim for the previous one. */
private class Lines(colors: List<Color>, filled: Boolean, stacked: Boolean) {
    val count = colors.size
    val fill = if (stacked) colors else colors.map { it.copy(alpha = 0.4f) } // unstacked areas overlap, so translucent: they add up where they meet
    val oldFill = colors.map { it.copy(alpha = if (stacked) 0.35f else 0.15f) }
    val line = if (filled) colors.map { lerp(it, Color.White, 0.35f) } else colors // lighter, so the outline shows against its own fill
    val glow = colors.map { it.copy(alpha = 0.25f) }
    val oldLine = line.map { it.copy(alpha = 0.3f) }
    val oldGlow = colors.map { it.copy(alpha = 0.08f) }
}

/** Screen density, strokes and a reusable path. */
private class Pen(val d: Float) {
    val line = Stroke(2.5f * d, cap = StrokeCap.Round, join = StrokeJoin.Round)
    val glow = Stroke(8f * d, cap = StrokeCap.Round, join = StrokeJoin.Round)
    val path = Path()
}

/** Stack level j (running total up to the j-th chart segment) of slot i, NaN when unreadable or i is -1 (NaN, not null, so nothing boxes). */
internal fun Card.level(i: Int, j: Int): Float {
    val cum = (if (i < 0) null else slots[i])?.cum ?: return Float.NaN
    return if (j < cum.size) cum[j] else 0f
}

/** Which pass over the ring this card belongs to; it changes exactly when the head wraps, however many cards a composition skipped. */
internal fun Card.sweep() = seq / SLOTS

internal fun Card.chartColors() = segs.filter { it.chart }.map { Color(it.color) }

/** Cheap stand-in for chartColors() as a remember key: segs carries values that change every sample, and the list itself would allocate. */
internal fun Card.colorsKey() = segs.fold(0) { h, s -> if (s.chart) h * 31 + s.color.hashCode() else h }

private fun Card.fresh() = if (head == 0) SLOTS else head // fresh slots are 0 until this, the newest is one before

internal fun Card.glide() = ((SystemClock.uptimeMillis() - t) / (INTERVAL_S * 1000).toFloat()).coerceIn(0f, 1f)

private fun DrawScope.plotY(v: Float, yMax: Float, d: Float): Float {
    val top = MARGIN * d
    val bottom = size.height - top
    return bottom - (bottom - top) * (v / yMax).coerceIn(0f, 1f)
}

private fun DrawScope.stepX() = (size.width - 8f) / (SLOTS - 1)

/** Fills every stack level over slots [from, until): runs of readable slots as one closed path. */
private fun DrawScope.fillStack(card: Card, p: Pen, yMax: Float, from: Int, until: Int, colors: List<Color>) {
    val bottom = size.height - MARGIN * p.d
    val step = stepX()
    fun y(v: Float) = plotY(v, yMax, p.d)
    for (j in colors.indices.reversed()) {
        p.path.rewind()
        var i = from
        while (i < until) {
            if (card.slots[i] == null) { i++; continue }
            p.path.moveTo(4f + i * step, bottom)
            var last = i
            while (i < until) {
                val v = card.level(i, j)
                if (v.isNaN()) break
                p.path.lineTo(4f + i * step, y(v))
                last = i
                i++
            }
            p.path.lineTo(4f + last * step, bottom)
            p.path.close()
        }
        drawPath(p.path, colors[j])
    }
}

/** Strokes the outline of every stack level over slots [from, until): runs of readable slots as one path, glow then line. */
private fun DrawScope.drawTraces(card: Card, p: Pen, yMax: Float, from: Int, until: Int, glow: List<Color>, line: List<Color>) {
    val step = stepX()
    fun y(v: Float) = plotY(v, yMax, p.d)
    for (j in line.indices.reversed()) {
        p.path.rewind()
        var i = from
        while (i < until) {
            val v = card.level(i, j)
            if (v.isNaN()) { i++; continue }
            val px = 4f + i * step
            p.path.moveTo(px, y(v))
            // a lone slot still gets a visible point
            if (i + 1 >= until || card.level(i + 1, j).isNaN()) p.path.lineTo(px + 0.1f, y(v))
            i++
            while (i < until) {
                val w = card.level(i, j)
                if (w.isNaN()) break
                p.path.lineTo(4f + i * step, y(w))
                i++
            }
        }
        drawPath(p.path, glow[j], style = p.glow)
        drawPath(p.path, line[j], style = p.line)
    }
}

/** Remembers what the head paths were built for; true when they must be rebuilt. */
internal class HeadKey {
    private var seq = -1L
    private var yMax = Float.NaN
    private var w = -1f
    private var h = -1f
    fun stale(seq: Long, yMax: Float, w: Float, h: Float): Boolean {
        if (seq == this.seq && yMax == this.yMax && w == this.w && h == this.h) return false
        this.seq = seq; this.yMax = yMax; this.w = w; this.h = h
        return true
    }
}

/** The newest segment's paths per level, rebuilt once per sample: unchanged between samples, so the GPU path cache hits and a frame only moves a clip. */
internal class HeadCache(n: Int) {
    val fill = Array(n) { Path() }
    val line = Array(n) { Path() }
    val key = HeadKey()
}

/** Newest segment of every level gliding in from its predecessor (filled if asked), revealed up to the glide by a clip, with a bright dot at each tip. */
private fun DrawScope.drawHead(card: Card, p: Pen, yMax: Float, lines: Lines, filled: Boolean, hc: HeadCache) {
    val f = card.glide()
    val h = card.fresh()
    val step = stepX()
    val bottom = size.height - MARGIN * p.d
    val x0 = 4f + (h - 2) * step
    val x1 = x0 + f * step
    fun y(v: Float) = plotY(v, yMax, p.d)
    if (hc.key.stale(card.seq, yMax, size.width, size.height)) for (j in 0 until lines.count) {
        hc.fill[j].rewind(); hc.line[j].rewind()
        val prev = card.level(h - 2, j)
        val cur = card.level(h - 1, j)
        if (prev.isNaN() || cur.isNaN()) continue
        hc.fill[j].moveTo(x0, bottom); hc.fill[j].lineTo(x0, y(prev)); hc.fill[j].lineTo(x0 + step, y(cur)); hc.fill[j].lineTo(x0 + step, bottom); hc.fill[j].close()
        hc.line[j].moveTo(x0, y(prev)); hc.line[j].lineTo(x0 + step, y(cur))
    }
    clipRect(right = x1) {
        if (filled) for (j in lines.count - 1 downTo 0) drawPath(hc.fill[j], lines.fill[j])
        for (j in lines.count - 1 downTo 0) {
            drawPath(hc.line[j], lines.glow[j], style = p.glow)
            drawPath(hc.line[j], lines.line[j], style = p.line)
        }
    }
    for (j in lines.count - 1 downTo 0) {
        val prev = card.level(h - 2, j)
        val cur = card.level(h - 1, j)
        if (prev.isNaN() || cur.isNaN()) continue
        val b = Offset(x1, y(prev + (cur - prev) * f))
        drawCircle(lines.glow[j], 7f * p.d, b)
        drawCircle(Color.White, 3f * p.d, b)
    }
}

/**
 * Chart of a ring buffer: the write head sweeps left to right and, once it wraps, overwrites the previous sweep,
 * which stays visible (dimmed) ahead of a small gap at the head. Every stack level gets a glowing outline with a bright dot
 * at the head. filled adds the stacked areas under the lines and a dashed grid with axes; otherwise it is a heart-monitor
 * view on a faint green grid. The newest point glides in from its predecessor over one sample interval, so the head moves
 * smoothly (the chart lags real time by one interval). Grid, completed samples and old sweep live in cached layers
 * (grid on scale change, completed samples once per sample, old sweep once per sweep); each frame only moves the old-sweep clip and redraws the newest segment, without allocating.
 */
@Composable
fun Chart(card: Card, filled: Boolean, modifier: Modifier) {
    val frame = LocalFrame.current
    val d = LocalDensity.current.density
    val p = remember(d) { Pen(d) }
    val m = card.metric
    val lines = remember(card.colorsKey(), filled, m.stacked) { Lines(card.chartColors(), filled, m.stacked) }
    // first card of this sweep (or of this composition): slots from its head on are still the previous sweep, so the old layer re-records once per sweep
    val old = remember(card.sweep()) { card }
    val dash = remember { PathEffect.dashPathEffect(floatArrayOf(6f, 6f)) }
    val yMax = remember(card) { card.yMax() }
    val yTicks = remember(yMax, m.max) { card.yTicks(yMax) }
    val headCache = remember(lines.count) { HeadCache(lines.count) }

    // pad so the plot rect (this chart's 4 px / MARGIN dp margins inside) lands on the Grafana chart's: same x axis in every mode
    val sx = (4f / d).dp
    val pad = PaddingValues((LEFT - sx).coerceAtLeast(0.dp), (TOP - MARGIN.dp + INSET.dp), (RIGHT - sx).coerceAtLeast(0.dp), (BOTTOM - MARGIN.dp + INSET.dp))
    val measurer = rememberTextMeasurer()
    val style = remember { axisStyle() }
    Box(modifier) {
        Canvas(Modifier.fillMaxSize()) { yLabels(card, yMax, d, measurer, style) }
        Box(Modifier.fillMaxSize().padding(pad)) {
            // static layer: grid (and axes)
            Canvas(Modifier.fillMaxSize().graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }) {
                val left = 4f
                val right = size.width - 4f
                val top = MARGIN * d
                val bottom = size.height - MARGIN * d
                if (filled) {
                    fun y(v: Float) = plotY(v, yMax, d)
                    for (k in 1..GRID_COLS) {
                        val gx = left + (right - left) * k / GRID_COLS
                        drawLine(Grid, Offset(gx, top), Offset(gx, bottom), pathEffect = dash)
                    }
                    yTicks.forEach { drawLine(Grid, Offset(left, y(it)), Offset(right, y(it)), pathEffect = dash) }
                    drawLine(Axis, Offset(left, top), Offset(left, bottom))
                    drawLine(Axis, Offset(left, bottom), Offset(right, bottom))
                } else {
                    for (k in 0..PAPER_COLS) {
                        val gx = left + (right - left) * k / PAPER_COLS
                        drawLine(Paper, Offset(gx, top), Offset(gx, bottom))
                    }
                    for (k in 0..PAPER_ROWS) {
                        val gy = top + (bottom - top) * k / PAPER_ROWS
                        drawLine(Paper, Offset(left, gy), Offset(right, gy))
                    }
                }
            }

            // completed samples of the current sweep, cached
            Canvas(Modifier.fillMaxSize().graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }) {
                val h = card.fresh()
                if (filled) fillStack(card, p, yMax, 0, h - 1, lines.fill)
                drawTraces(card, p, yMax, 0, h - 1, lines.glow, lines.line)
            }

            // previous sweep, cached and re-recorded once per sweep; a per-frame clip hides it up to the head plus a fixed gap
            Canvas(
                Modifier.fillMaxSize()
                    .graphicsLayer {} // own layer, so the per-frame clip does not re-record the card around it
                    .drawWithContent {
                        frame.longValue
                        val edge = 4f + (card.fresh() - 2 + card.glide()) * stepX()
                        clipRect(left = edge + ERASE_GAP * stepX()) { this@drawWithContent.drawContent() }
                    }
                    .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
            ) {
                val h = old.fresh()
                if (filled) fillStack(old, p, yMax, h, SLOTS, lines.oldFill)
                drawTraces(old, p, yMax, h, SLOTS, lines.oldGlow, lines.oldLine)
            }

            // head, redrawn every frame
            Canvas(Modifier.fillMaxSize().graphicsLayer {}) { // own layer for the same reason
                frame.longValue
                drawHead(card, p, yMax, lines, filled, headCache)
            }
        }
    }
}
