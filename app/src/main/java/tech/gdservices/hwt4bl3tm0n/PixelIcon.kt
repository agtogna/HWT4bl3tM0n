package tech.gdservices.hwt4bl3tm0n

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp

/** Pixelarticons (24x24 grid, MIT, see NOTICE) by metric id. */
internal val ICONS = mapOf(
    "cpu" to R.drawable.ic_metric_cpu, "mem" to R.drawable.ic_metric_mem, "disk" to R.drawable.ic_metric_disk,
    "net" to R.drawable.ic_metric_net, "temp" to R.drawable.ic_metric_temp, "fan" to R.drawable.ic_metric_fan,
)

/** Pixel icon for a metric id, nothing for an id without one. Its size is rounded down to a whole number of device pixels per icon pixel so the edges stay sharp. */
@Composable
fun PixelIcon(id: String, size: Dp, color: Color) {
    val res = ICONS[id] ?: return
    val d = LocalDensity.current
    val px = (with(d) { size.toPx() } / 24).toInt().coerceAtLeast(1) * 24
    Image(painterResource(res), null, Modifier.size(with(d) { px.toDp() }), colorFilter = ColorFilter.tint(color))
}
