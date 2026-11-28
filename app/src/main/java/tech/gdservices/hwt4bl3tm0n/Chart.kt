package tech.gdservices.hwt4bl3tm0n

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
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
/** Stacked fills are the color blended into [bg], so they look translucent but stay opaque and levels below do not tint the ones above. */
private class Lines(colors: List<Color>, filled: Boolean, stacked: Boolean, bg: Color) {
    val count = colors.size
    val fill = colors.map { if (stacked) lerp(bg, it, 0.8f) else it.copy(alpha = 0.35f) } // unstacked areas overlap, so translucent: they add up where they meet
    val oldFill = colors.map { if (stacked) lerp(bg, it, 0.35f) else it.copy(alpha = 0.15f) }
    val line = if (filled) colors.map { lerp(it, Color.White, 0.35f) } else colors // lighter, so the outline shows against its own fill
    val glow = colors.map { it.copy(alpha = 0.25f) }
    val oldLine = line.map { it.copy(alpha = 0.3f) }
    val oldGlow = colors.map { it.copy(alpha = 0.08f) }
    // the same as ARGB ints for the GPU draws
    val fillA = fill.map { it.toArgb() }; val oldFillA = oldFill.map { it.toArgb() }
    val glowA = glow.map { it.toArgb() }; val lineA = line.map { it.toArgb() }
    val oldGlowA = oldGlow.map { it.toArgb() }; val oldLineA = oldLine.map { it.toArgb() }
}

/** Screen density and the reusable buffers of the GPU draws. */
private class Pen(val d: Float) {
    val strokes = Strokes(d)
    val strip = Strip()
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

private fun DrawScope.plotY(v: Float, yMax: Float, d: Float): Float {
    val top = MARGIN * d
    val bottom = size.height - top
    return bottom - (bottom - top) * (v / yMax).coerceIn(0f, 1f)
}

private fun DrawScope.stepX() = (size.width - 8f) / (SLOTS - 1)

/** Fills every stack level over slots [from, until): runs of readable slots as one GPU mesh. [colors] are ARGB. */
private fun DrawScope.fillStack(card: Card, p: Pen, yMax: Float, from: Int, until: Int, colors: List<Int>) {
    val bottom = size.height - MARGIN * p.d
    val step = stepX()
    fun y(v: Float) = plotY(v, yMax, p.d)
    for (j in colors.indices.reversed()) {
        var i = from
        while (i < until) {
            if (card.slots[i] == null) { i++; continue }
            p.strip.clear()
            while (i < until) {
                val v = card.level(i, j)
                if (v.isNaN()) break
                p.strip.add(4f + i * step, y(v), bottom, colors[j])
                i++
            }
            p.strip.draw(this)
            if (p.strip.n == 0) i++ // an unreadable level in a stored slot
        }
    }
}

/** Strokes the outline of every stack level over slots [from, until): runs of readable slots as GPU lines, glow then line. [glow] and [line] are ARGB. */
private fun DrawScope.drawTraces(card: Card, p: Pen, yMax: Float, from: Int, until: Int, glow: List<Int>, line: List<Int>, dim: Boolean = false) {
    val step = stepX()
    val seg = p.strokes.seg
    fun y(v: Float) = plotY(v, yMax, p.d)
    for (j in line.indices.reversed()) {
        var i = from
        while (i < until) {
            val v = card.level(i, j)
            if (v.isNaN()) { i++; continue }
            var px = 4f + i * step
            var py = y(v)
            var n = 0
            // a lone slot still gets a visible point
            if (i + 1 >= until || card.level(i + 1, j).isNaN()) { seg[0] = px; seg[1] = py; seg[2] = px + 0.1f; seg[3] = py; n = 1 }
            i++
            while (i < until) {
                val w = card.level(i, j)
                if (w.isNaN()) break
                val x = 4f + i * step
                val yy = y(w)
                seg[4 * n] = px; seg[4 * n + 1] = py; seg[4 * n + 2] = x; seg[4 * n + 3] = yy
                n++; px = x; py = yy
                i++
            }
            drawSegments(p.strokes, n, glow[j], line[j], dim)
        }
    }
}

/** The last card seen before the sweep changed: the ring overwrites the previous sweep behind the head, so the whole of it is kept here. */
internal class OldSweep(first: Card) {
    private var last = first
    private var sweep = first.sweep()
    private var old = first
    fun update(card: Card): Card {
        if (card.sweep() != sweep) { sweep = card.sweep(); old = last }
        last = card
        return old
    }
}

/** A dot in the line color at the newest sample of every level. */
private fun DrawScope.drawTips(card: Card, p: Pen, yMax: Float, lines: Lines) {
    val h = card.fresh()
    val x = 4f + (h - 1) * stepX()
    for (j in lines.count - 1 downTo 0) {
        val v = card.level(h - 1, j)
        if (v.isNaN()) continue
        val b = Offset(x, plotY(v, yMax, p.d))
        drawCircle(lines.glow[j], 7f * p.d, b)
        drawCircle(lines.line[j], 3f * p.d, b)
    }
}

/**
 * Chart of a ring buffer: the write head sweeps left to right and, once it wraps, draws over the previous sweep,
 * which stays visible (dimmed) in the background, also behind the head. Every stack level gets a glowing outline with a dot in the line color
 * at the head. filled adds the stacked areas under the lines and a dashed grid with axes; otherwise it is a heart-monitor
 * view on a faint green grid. The chart is drawn only when a sample arrives: nothing animates between samples, so the idle CPU and GPU load is near zero
 * (a 60 fps glide of the newest segment cost 18% of the app's CPU on the SM-T819 against 3% now). The grid and the old sweep live in cached layers (grid on scale change, old sweep once per sweep).
 */
@Composable
fun Chart(card: Card, old: Card, filled: Boolean, modifier: Modifier) {
    val d = LocalDensity.current.density
    val p = remember(d) { Pen(d) }
    val m = card.metric
    val bg = MaterialTheme.colorScheme.background
    val lines = remember(card.colorsKey(), filled, m.stacked, bg) { Lines(card.chartColors(), filled, m.stacked, bg) }
    val dash = remember { PathEffect.dashPathEffect(floatArrayOf(6f, 6f)) }
    val yMax = remember(card) { card.yMax() }
    val yTicks = remember(yMax, m.max) { card.yTicks(yMax) }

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

            // previous sweep, whole, cached and re-recorded once per sweep; the live sweep draws over it
            Canvas(Modifier.fillMaxSize().graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }) {
                if (filled) fillStack(old, p, yMax, 0, SLOTS, lines.oldFillA)
                drawTraces(old, p, yMax, 0, SLOTS, lines.oldGlowA, lines.oldLineA, dim = true)
            }

            // samples of the current sweep and the dots at their tip
            Canvas(Modifier.fillMaxSize()) {
                val h = card.fresh()
                if (filled) fillStack(card, p, yMax, 0, h, lines.fillA)
                drawTraces(card, p, yMax, 0, h, lines.glowA, lines.lineA)
                drawTips(card, p, yMax, lines)
            }
        }
    }
}
