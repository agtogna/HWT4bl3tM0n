package tech.gdservices.hwt4bl3tm0n

import android.graphics.Bitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.nativeCanvas

// Android 7's renderer rasterises every drawPath on the CPU and uploads it as a texture (about 45 ms per sample for the 20 chart lines and fills of the dashboard on the SM-T819).
// Lines (drawLines) and meshes (drawBitmapMesh) are drawn by the GPU directly, so the charts use those.

/** 1x1 white pixel that [drawStrip] tints with per-vertex colors. */
private val WHITE: Bitmap by lazy(LazyThreadSafetyMode.NONE) { Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888).also { it.eraseColor(android.graphics.Color.WHITE) } }

/** Columns of a filled area: x, the y of its top edge and of its bottom edge, and a color (ARGB) at each end, interpolated between columns. Reused: [clear], [add], then [drawStrip]. */
internal class Strip(private val cap: Int = SLOTS + 1) {
    private val x = FloatArray(cap); private val top = FloatArray(cap); private val bottom = FloatArray(cap)
    private val topColor = IntArray(cap); private val bottomColor = IntArray(cap)
    private val verts = FloatArray(cap * 4); private val colors = IntArray(cap * 2)
    var n = 0; private set
    fun clear() { n = 0 }
    fun add(px: Float, yTop: Float, yBottom: Float, cTop: Int, cBottom: Int = cTop) {
        if (n == cap) return // more columns than slots cannot happen; a junk caller must not crash the draw
        x[n] = px; top[n] = yTop; bottom[n] = yBottom; topColor[n] = cTop; bottomColor[n] = cBottom; n++
    }
    /** The mesh vertices are row by row: all top vertices, then all bottom ones. */
    fun draw(scope: DrawScope) {
        if (n < 2) return
        for (i in 0 until n) {
            verts[2 * i] = x[i]; verts[2 * i + 1] = top[i]; verts[2 * (n + i)] = x[i]; verts[2 * (n + i) + 1] = bottom[i]
            colors[i] = topColor[i]; colors[n + i] = bottomColor[i]
        }
        scope.drawContext.canvas.nativeCanvas.drawBitmapMesh(WHITE, n - 1, 1, verts, 0, colors, 0, null)
    }
}

/**
 * Strokes for [drawSegments]. Every segment is its own quad, so translucent ones must not overlap or touch with an antialiased edge: the glow and the dimmed old-sweep line are butt-capped and not antialiased
 * (abutting quads then tile exactly), only the opaque line is round and antialiased.
 */
internal class Strokes(d: Float, glowWidth: Float = 8f, lineWidth: Float = 2.5f) {
    private fun paint(width: Float, round: Boolean) = android.graphics.Paint().apply {
        isAntiAlias = round; style = android.graphics.Paint.Style.STROKE; strokeWidth = width
        strokeCap = if (round) android.graphics.Paint.Cap.ROUND else android.graphics.Paint.Cap.BUTT
    }
    val glow = paint(glowWidth * d, round = false)
    val line = paint(lineWidth * d, round = true)
    val dimLine = paint(lineWidth * d, round = false)
    /** Segments as x0, y0, x1, y1 quadruples. */
    val seg = FloatArray(4 * SLOTS)
}

/** Draws the first [n] segments of [Strokes.seg] as a glow and a line; [dim] when the line is translucent (the previous sweep). */
internal fun DrawScope.drawSegments(k: Strokes, n: Int, glow: Int, line: Int, dim: Boolean = false) {
    if (n <= 0) return
    val c = drawContext.canvas.nativeCanvas
    k.glow.color = glow; c.drawLines(k.seg, 0, 4 * n, k.glow)
    val l = if (dim) k.dimLine else k.line
    l.color = line; c.drawLines(k.seg, 0, 4 * n, l)
}
