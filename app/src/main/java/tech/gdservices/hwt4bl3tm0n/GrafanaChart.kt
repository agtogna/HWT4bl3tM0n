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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.inset
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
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
private const val STEPS = SLOTS - 2 // intervals visible: the newest one is the gliding head

/** Per stack level: ECG-style glowing line (and tip dot glow) and a top-down fade fill, rebuilt only when the plot height changes. */
private class Series(val colors: List<Color>, val d: Float, val stacked: Boolean, val bg: Color) {
    val count = colors.size
    val line = Stroke(2.5f * d, cap = StrokeCap.Round, join = StrokeJoin.Round) // same pen as the ECG chart
    val glow = Stroke(8f * d, cap = StrokeCap.Round, join = StrokeJoin.Round)
    val glows = colors.map { it.copy(alpha = 0.25f) }
    val linePath = Path()
    val areaPath = Path()
    val head = HeadCache(count) // the newest full segment per level, rebuilt once per sample so the GPU path cache hits
    private var h = -1f
    private var fills = emptyList<Brush>()

    fun fill(j: Int, height: Float): Brush {
        if (height != h) {
            h = height
            // stacked levels overlap, so their fades are blended with the background instead of translucent
            fills = colors.map {
                val (top, bottom) = if (stacked) lerp(bg, it, 0.8f) to lerp(bg, it, 0.3f) else it.copy(alpha = 0.8f) to it.copy(alpha = 0.3f)
                Brush.verticalGradient(listOf(top, bottom), 0f, height)
            }
        }
        return fills[j]
    }
}

/** Slot k in time order: 0 is the oldest, SLOTS - 1 the newest. */
private fun Card.at(k: Int, j: Int): Float {
    val cum = slots[(head + k) % SLOTS]?.cum ?: return Float.NaN // NaN = unreadable, so nothing boxes
    return if (j < cum.size) cum[j] else 0f
}

private fun DrawScope.baseline(d: Float) = size.height - INSET * d
private fun DrawScope.plotY(v: Float, yMax: Float, d: Float) =
    baseline(d) - (size.height - 2 * INSET * d) * (v / yMax).coerceIn(0f, 1f)

/** Completed samples (all but the newest), unshifted: sample k at k * step. Runs of readable slots get a fill and a line. */
private fun DrawScope.drawSeries(card: Card, s: Series, yMax: Float) {
    val d = s.d
    val bottom = baseline(d)
    val step = size.width / STEPS
    for (j in s.count - 1 downTo 0) {
        var i = 0
        while (i < SLOTS - 1) {
            val first = card.at(i, j)
            if (first.isNaN()) { i++; continue }
            val x0 = i * step
            s.linePath.rewind(); s.areaPath.rewind()
            s.linePath.moveTo(x0, plotY(first, yMax, d))
            s.areaPath.moveTo(x0, bottom)
            s.areaPath.lineTo(x0, plotY(first, yMax, d))
            var xe = x0
            i++
            while (i < SLOTS - 1) {
                val v = card.at(i, j)
                if (v.isNaN()) break
                xe = i * step
                s.linePath.lineTo(xe, plotY(v, yMax, d))
                s.areaPath.lineTo(xe, plotY(v, yMax, d))
                i++
            }
            if (xe == x0) s.linePath.lineTo(x0 + 0.1f, plotY(first, yMax, d)) // a lone slot still gets a visible point
            s.areaPath.lineTo(xe, bottom)
            s.areaPath.close()
            drawPath(s.areaPath, s.fill(j, size.height))
            drawPath(s.linePath, s.glows[j], style = s.glow)
            drawPath(s.linePath, s.colors[j], style = s.line)
        }
    }
}

/** Builds the newest segment's paths (from width - step to width) once per sample and draws their fills; the layer around it is re-recorded once per sample and only translated per frame. Scope = the plot rect. */
private fun DrawScope.drawHeadFill(card: Card, s: Series, yMax: Float) {
    val d = s.d
    val bottom = baseline(d)
    val w = size.width
    val step = w / STEPS
    if (s.head.key.stale(card.seq, yMax, w, size.height)) for (j in 0 until s.count) {
        s.head.fill[j].rewind(); s.head.line[j].rewind()
        val prev = card.at(SLOTS - 2, j)
        val cur = card.at(SLOTS - 1, j)
        if (prev.isNaN() || cur.isNaN()) continue
        s.head.fill[j].moveTo(w - step, bottom); s.head.fill[j].lineTo(w - step, plotY(prev, yMax, d)); s.head.fill[j].lineTo(w, plotY(cur, yMax, d)); s.head.fill[j].lineTo(w, bottom); s.head.fill[j].close()
        s.head.line[j].moveTo(w - step, plotY(prev, yMax, d)); s.head.line[j].lineTo(w, plotY(cur, yMax, d))
    }
    for (j in s.count - 1 downTo 0) drawPath(s.head.fill[j], s.fill(j, size.height))
}

/** Newest segment's glowing lines gliding in at the right edge, from the paths [drawHeadFill] built: shifted left by the glide and clipped at the edge. */
private fun DrawScope.drawHead(s: Series, f: Float) {
    val step = size.width / STEPS
    clipRect(right = size.width) {
        translate(left = (1f - f) * step) {
            for (j in s.count - 1 downTo 0) {
                drawPath(s.head.line[j], s.glows[j], style = s.glow)
                drawPath(s.head.line[j], s.colors[j], style = s.line)
            }
        }
    }
}

/** Bright dot at the tip of every line, on the plot's right edge; drawn outside the clipped plot box so it shows whole. Scope = the plot rect. */
private fun DrawScope.drawDots(card: Card, s: Series, yMax: Float, f: Float) {
    for (j in s.count - 1 downTo 0) {
        val prev = card.at(SLOTS - 2, j)
        val cur = card.at(SLOTS - 1, j)
        if (prev.isNaN() || cur.isNaN()) continue
        val b = Offset(size.width, plotY(prev + (cur - prev) * f, yMax, s.d))
        drawCircle(s.glows[j], 7f * s.d, b)
        drawCircle(Color.White, 3f * s.d, b)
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
 * with labeled y ticks, horizontal grid, time labels and a faded fill under each stacked line, drawn with the ECG chart's glowing pen and a bright dot at the newest tip. No sweep.
 * Completed samples live in a cached layer re-recorded once per sample and translated per frame; only the newest segment is redrawn.
 */
@Composable
fun GrafanaChart(card: Card, modifier: Modifier, labels: Boolean = true) {
    val frame = LocalFrame.current
    val d = LocalDensity.current.density
    val bg = MaterialTheme.colorScheme.background
    val s = remember(card.colorsKey(), d, card.metric.stacked, bg) { Series(card.chartColors(), d, card.metric.stacked, bg) }
    val yMax = remember(card) { card.yMax() }
    val measurer = rememberTextMeasurer()
    val style = remember { axisStyle() }
    val left = if (labels) LEFT else RIGHT // without axis labels the plot only keeps the small margin
    val bottom = if (labels) BOTTOM else RIGHT

    Box(modifier) {
        Canvas(Modifier.fillMaxSize().graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }) { axes(card, yMax, d, measurer, style, labels) } // cached: re-recorded once per sample, not per frame
        Box(Modifier.fillMaxSize().padding(left, TOP, RIGHT, bottom).clipToBounds()) {
            Canvas(
                Modifier.fillMaxSize().graphicsLayer {
                    compositingStrategy = CompositingStrategy.Offscreen
                    frame.longValue
                    translationX = -card.glide() * size.width / STEPS
                }
            ) { drawSeries(card, s, yMax) }
            // newest segment's fills: gradient-shaded paths are too dear to draw every frame, so they sit in a cached layer that only slides in
            Canvas(
                Modifier.fillMaxSize().graphicsLayer {
                    compositingStrategy = CompositingStrategy.Offscreen
                    frame.longValue
                    translationX = (1f - card.glide()) * size.width / STEPS
                }
            ) { drawHeadFill(card, s, yMax) }
        }
        // outside the clipped box so the tip dots show whole; head and dots share one glide
        Canvas(Modifier.fillMaxSize().graphicsLayer {}) { // own layer, so the frame tick does not re-record the axes and cards around it
            frame.longValue
            val f = card.glide()
            inset(left.toPx(), TOP.toPx(), RIGHT.toPx(), bottom.toPx()) {
                drawHead(s, f)
                drawDots(card, s, yMax, f)
            }
        }
    }
}

internal fun axisStyle() = TextStyle(color = Label, fontSize = 13.sp, fontFamily = Pixel, textAlign = TextAlign.Right, lineHeight = 13.sp)
