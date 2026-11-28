package tech.gdservices.hwt4bl3tm0n

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.inset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val Grid = Color.White.copy(alpha = 0.12f)
internal val Label = Color.White.copy(alpha = 0.6f)
internal val LEFT = 38.dp
internal val TOP = 8.dp
internal val RIGHT = 4.dp
internal val BOTTOM = 16.dp
internal const val INSET = 2f // dp of headroom so lines at 0 and max are not clipped
internal const val MARGIN = 8f // dp: the filled/ECG chart's own top and bottom margin inside its box; equals TOP so both plots start at the same height
private const val STEPS = SLOTS - 1 // intervals visible

/** Per stack level: ECG-style glowing line (and tip dot glow) and a top-down fade fill, all drawn by the GPU (see Gpu.kt). */
private class Series(val colors: List<Color>, val d: Float, stacked: Boolean, bg: Color) {
    val count = colors.size
    val strokes = Strokes(d) // same pens as the ECG chart
    val strip = Strip()
    val glows = colors.map { it.copy(alpha = 0.25f) }
    val glowA = glows.map { it.toArgb() }
    val lineA = colors.map { it.toArgb() }
    // stacked levels overlap, so their fades are blended with the background instead of translucent
    private val fadeTop = colors.map { if (stacked) lerp(bg, it, 0.8f) else it.copy(alpha = 0.8f) }
    private val fadeBottom = colors.map { if (stacked) lerp(bg, it, 0.3f) else it.copy(alpha = 0.3f) }
    /** Fill color of level [j] at height [y] of a plot [height] high: a vertical gradient, which a mesh's per-vertex colors reproduce exactly. */
    fun fade(j: Int, y: Float, height: Float) = lerp(fadeTop[j], fadeBottom[j], (y / height).coerceIn(0f, 1f)).toArgb()
}

/** Slot k in time order: 0 is the oldest, SLOTS - 1 the newest. */
private fun Card.at(k: Int, j: Int): Float {
    val cum = slots[(head + k) % SLOTS]?.cum ?: return Float.NaN // NaN = unreadable, so nothing boxes
    return if (j < cum.size) cum[j] else 0f
}

private fun DrawScope.baseline(d: Float) = size.height - INSET * d
private fun DrawScope.plotY(v: Float, yMax: Float, d: Float) =
    baseline(d) - (size.height - 2 * INSET * d) * (v / yMax).coerceIn(0f, 1f)

/** Every sample: sample k at k * step. Runs of readable slots get a fill and a line. */
private fun DrawScope.drawSeries(card: Card, s: Series, yMax: Float) {
    val d = s.d
    val bottom = baseline(d)
    val step = size.width / STEPS
    val seg = s.strokes.seg
    for (j in s.count - 1 downTo 0) {
        var i = 0
        while (i < SLOTS) {
            val first = card.at(i, j)
            if (first.isNaN()) { i++; continue }
            var px = i * step
            var py = plotY(first, yMax, d)
            s.strip.clear()
            s.strip.add(px, py, bottom, s.fade(j, py, size.height), s.fade(j, bottom, size.height))
            var n = 0
            i++
            while (i < SLOTS) {
                val v = card.at(i, j)
                if (v.isNaN()) break
                val x = i * step
                val y = plotY(v, yMax, d)
                seg[4 * n] = px; seg[4 * n + 1] = py; seg[4 * n + 2] = x; seg[4 * n + 3] = y
                n++; px = x; py = y
                s.strip.add(x, y, bottom, s.fade(j, y, size.height), s.fade(j, bottom, size.height))
                i++
            }
            if (n == 0) { seg[0] = px; seg[1] = py; seg[2] = px + 0.1f; seg[3] = py; n = 1 } // a lone slot still gets a visible point
            s.strip.draw(this)
            drawSegments(s.strokes, n, s.glowA[j], s.lineA[j])
        }
    }
}

/** Dot in the line's color at the tip of every line, on the plot's right edge; drawn outside the clipped plot box so it shows whole. Scope = the plot rect. */
private fun DrawScope.drawDots(card: Card, s: Series, yMax: Float) {
    for (j in s.count - 1 downTo 0) {
        val v = card.at(SLOTS - 1, j)
        if (v.isNaN()) continue
        val b = Offset(size.width, plotY(v, yMax, s.d))
        drawCircle(s.glows[j], 7f * s.d, b)
        drawCircle(s.colors[j], 3f * s.d, b)
    }
}

/** Screen y of value v on the shared plot rect (TOP, BOTTOM, INSET); the filled/ECG chart pads its box to land on the same rect. */
private fun DrawScope.tickY(v: Float, yMax: Float, d: Float, bottomPad: Float = BOTTOM.toPx()): Float {
    val top = TOP.toPx()
    val bottom = size.height - bottomPad
    val ins = INSET * d
    return bottom - ins - (bottom - top - 2 * ins) * (v / yMax).coerceIn(0f, 1f)
}

/** Y tick labels right-aligned against the plot's left edge, the unit only under the 0; shared by every chart mode. */
internal fun DrawScope.yLabels(card: Card, yMax: Float, d: Float, measurer: TextMeasurer, style: TextStyle) {
    for (t in card.yTicks(yMax)) {
        val r = measurer.measure(fmtAxis(t, card.metric.unit, yMax, withUnit = t == 0f), style)
        drawText(r, topLeft = Offset(LEFT.toPx() - 4f * d - r.size.width, tickY(t, yMax, d) - r.size.height / 2f))
    }
}

private fun DrawScope.axes(card: Card, yMax: Float, d: Float, measurer: TextMeasurer, style: TextStyle, labels: Boolean) {
    val left = (if (labels) LEFT else RIGHT).toPx()
    val right = size.width - RIGHT.toPx()
    val bp = (if (labels) BOTTOM else RIGHT).toPx()
    val bottom = size.height - bp
    for (t in card.yTicks(yMax)) drawLine(Grid, Offset(left, tickY(t, yMax, d, bp)), Offset(right, tickY(t, yMax, d, bp)))
    if (!labels) return
    yLabels(card, yMax, d, measurer, style)
    val secs = (WINDOW_MS / 1000).toInt()
    for ((k, text) in listOf(0f to "-${secs}s", .5f to "-${secs / 2}s", 1f to "now")) {
        val r = measurer.measure(text, style)
        val x = (left + (right - left) * k - r.size.width * k).coerceAtLeast(0f)
        drawText(r, topLeft = Offset(x, bottom + 2f * d))
    }
}

/**
 * Grafana-like time series: a continuous window scrolling left, oldest sample at the left edge and the newest at the right,
 * with labeled y ticks, horizontal grid, time labels and a faded fill under each stacked line, drawn with the ECG chart's glowing pen and a dot at the newest tip. No sweep.
 * Drawn only when a sample arrives, like the ECG chart: the window steps one sample at a time and nothing animates in between.
 */
@Composable
fun GrafanaChart(card: Card, modifier: Modifier, labels: Boolean = true) {
    val d = LocalDensity.current.density
    val bg = MaterialTheme.colorScheme.background
    val s = remember(card.colorsKey(), d, card.metric.stacked, bg) { Series(card.chartColors(), d, card.metric.stacked, bg) }
    val yMax = remember(card) { card.yMax() }
    val measurer = rememberTextMeasurer()
    val style = remember { axisStyle() }
    val left = if (labels) LEFT else RIGHT // without axis labels the plot only keeps the small margin
    val bottom = if (labels) BOTTOM else RIGHT

    Box(modifier) {
        Canvas(Modifier.fillMaxSize()) { axes(card, yMax, d, measurer, style, labels) }
        Box(Modifier.fillMaxSize().padding(left, TOP, RIGHT, bottom).clipToBounds()) {
            Canvas(Modifier.fillMaxSize()) { drawSeries(card, s, yMax) }
        }
        // outside the clipped box so the tip dots show whole
        Canvas(Modifier.fillMaxSize()) {
            inset(left.toPx(), TOP.toPx(), RIGHT.toPx(), bottom.toPx()) { drawDots(card, s, yMax) }
        }
    }
}

internal fun axisStyle() = TextStyle(color = Label, fontSize = 13.sp, fontFamily = Pixel, textAlign = TextAlign.Right, lineHeight = 13.sp)
