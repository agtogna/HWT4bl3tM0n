package tech.gdservices.hwt4bl3tm0n

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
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
private val Label = Color.White.copy(alpha = 0.6f)
private val LEFT = 30.dp
private val TOP = 8.dp
private val RIGHT = 4.dp
private val BOTTOM = 16.dp
private const val INSET = 2f // dp of headroom so lines at 0 and max are not clipped
private const val STEPS = SLOTS - 2 // intervals visible: the newest one is the gliding head

/** Per stack level: line color and a top-down fade fill, rebuilt only when the plot height changes. */
private class Series(val colors: List<Color>, val d: Float) {
    val count = colors.size
    val line = Stroke(1.5f * d, cap = StrokeCap.Round, join = StrokeJoin.Round)
    val linePath = Path()
    val areaPath = Path()
    val headArea = Array(count) { Path() } // the newest full segment per level, rebuilt once per sample so the GPU path cache hits
    val headLine = Array(count) { Path() }
    private var seq = -1L
    private var yMax = Float.NaN
    private var w = -1f
    private var hgt = -1f
    private var h = -1f
    private var fills = emptyList<Brush>()

    fun headStale(seq: Long, yMax: Float, w: Float, h: Float): Boolean {
        if (seq == this.seq && yMax == this.yMax && w == this.w && h == this.hgt) return false
        this.seq = seq; this.yMax = yMax; this.w = w; this.hgt = h
        return true
    }

    fun fill(j: Int, height: Float): Brush {
        if (height != h) {
            h = height
            fills = colors.map { Brush.verticalGradient(listOf(it.copy(alpha = 0.35f), it.copy(alpha = 0f)), 0f, height) }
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
            drawPath(s.linePath, s.colors[j], style = s.line)
        }
    }
}

/** Newest segment gliding in at the right edge: its full path (from width - step to width) is cached per sample, shifted left by the glide and clipped at the edge. */
private fun DrawScope.drawHead(card: Card, s: Series, yMax: Float) {
    val d = s.d
    val bottom = baseline(d)
    val w = size.width
    val step = w / STEPS
    val f = card.glide()
    if (s.headStale(card.seq, yMax, w, size.height)) for (j in 0 until s.count) {
        s.headArea[j].rewind(); s.headLine[j].rewind()
        val prev = card.at(SLOTS - 2, j)
        val cur = card.at(SLOTS - 1, j)
        if (prev.isNaN() || cur.isNaN()) continue
        s.headArea[j].moveTo(w - step, bottom); s.headArea[j].lineTo(w - step, plotY(prev, yMax, d)); s.headArea[j].lineTo(w, plotY(cur, yMax, d)); s.headArea[j].lineTo(w, bottom); s.headArea[j].close()
        s.headLine[j].moveTo(w - step, plotY(prev, yMax, d)); s.headLine[j].lineTo(w, plotY(cur, yMax, d))
    }
    clipRect(right = w) {
        translate(left = (1f - f) * step) {
            for (j in s.count - 1 downTo 0) {
                drawPath(s.headArea[j], s.fill(j, size.height))
                drawPath(s.headLine[j], s.colors[j], style = s.line)
            }
        }
    }
}

private fun DrawScope.axes(card: Card, yMax: Float, d: Float, measurer: TextMeasurer, style: TextStyle) {
    val left = LEFT.toPx()
    val right = size.width - RIGHT.toPx()
    val top = TOP.toPx()
    val bottom = size.height - BOTTOM.toPx()
    val ins = INSET * d
    fun y(v: Float) = bottom - ins - (bottom - top - 2 * ins) * (v / yMax).coerceIn(0f, 1f)
    for (t in card.yTicks(yMax)) {
        val gy = y(t)
        drawLine(Grid, Offset(left, gy), Offset(right, gy))
        val r = measurer.measure(fmtAxis(t, card.metric.unit), style)
        drawText(r, topLeft = Offset(left - 4f * d - r.size.width, gy - r.size.height / 2f))
    }
    val secs = (WINDOW_MS / 1000).toInt()
    for ((k, text) in listOf(0f to "-${secs}s", .5f to "-${secs / 2}s", 1f to "now")) {
        val r = measurer.measure(text, style)
        val x = (left + (right - left) * k - r.size.width * k).coerceAtLeast(0f)
        drawText(r, topLeft = Offset(x, bottom + 2f * d))
    }
}

/**
 * Grafana-like time series: a continuous window scrolling left, oldest sample at the left edge and the newest at the right,
 * with labeled y ticks, horizontal grid, time labels and a faded fill under each thin stacked line. No sweep, glow or dots.
 * Completed samples live in a cached layer re-recorded once per sample and translated per frame; only the newest segment is redrawn.
 */
@Composable
fun GrafanaChart(card: Card, modifier: Modifier) {
    val frame = LocalFrame.current
    val d = LocalDensity.current.density
    val s = remember(card.colorsKey(), d) { Series(card.chartColors(), d) }
    val yMax = remember(card) { card.yMax() }
    val measurer = rememberTextMeasurer()
    val style = remember { TextStyle(color = Label, fontSize = 10.sp, fontFamily = Pixel, textAlign = TextAlign.Right, lineHeight = 10.sp) }

    Box(modifier) {
        Canvas(Modifier.fillMaxSize()) { axes(card, yMax, d, measurer, style) }
        Box(Modifier.fillMaxSize().padding(LEFT, TOP, RIGHT, BOTTOM).clipToBounds()) {
            Canvas(
                Modifier.fillMaxSize().graphicsLayer {
                    compositingStrategy = CompositingStrategy.Offscreen
                    frame.longValue
                    translationX = -card.glide() * size.width / STEPS
                }
            ) { drawSeries(card, s, yMax) }
            Canvas(Modifier.fillMaxSize()) {
                frame.longValue
                drawHead(card, s, yMax)
            }
        }
    }
}
