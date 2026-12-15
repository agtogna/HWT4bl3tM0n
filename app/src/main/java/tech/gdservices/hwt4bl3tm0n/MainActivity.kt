package tech.gdservices.hwt4bl3tm0n

import android.content.Context
import android.content.res.Configuration
import android.os.Bundle
import android.os.SystemClock
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import java.io.File
import java.util.Locale
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.MutableState
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card as M3Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal val Pixel = FontFamily(Font(R.font.boldpixels))
private val LabelColor = Color.White.copy(alpha = 0.75f)

// continuous hue: 120 (green) at 0 % to 0 (red) at 100 %
private fun levelColor(p: Float?) =
    if (p == null) Color.Gray else Color.hsv(120f * (1f - p.coerceIn(0f, 100f) / 100f), 0.8f, 0.9f)

private val RATES = arrayOf("KB/s", "MB/s", "GB/s")

/** KB/s and MB/s values in the best of KB/s, MB/s, GB/s for [ref] (the value itself, or an axis maximum): the larger unit only above 1000 of the smaller, so 1 MB/s reads 1000 KB/s. Null for other units. */
private fun rate(v: Float, unit: String, ref: Float): Pair<Float, String>? {
    val base = RATES.indexOf(unit.trim()).takeIf { it >= 0 } ?: return null
    var idx = base
    var r = Math.abs(ref)
    fun shown() = Math.round(r * 10f) / 10f // the unit follows the number as displayed: 999.96 and 1000.04 both read 1000.0 KB/s
    while (shown() > 1000f && idx < RATES.lastIndex) { r /= 1000f; idx++ }
    while (shown() <= 1f && idx > 0) { r *= 1000f; idx-- }
    val k = Math.pow(1000.0, Math.abs(base - idx).toDouble()).toFloat() // divide, not multiply by 0.001f: 3000f * 0.001f is 3.0000002
    return (if (idx > base) v / k else v * k) to RATES[idx]
}

internal fun fmt(v: Float, unit: String, ref: Float = v): String {
    rate(v, unit, ref)?.let { (x, u) -> return "%.1f %s".format(Locale.ROOT, x, u) } // Locale.ROOT: a decimal comma would break the number/unit split in MetricCard
    return if (unit == "%") "%.0f%%".format(Locale.ROOT, v) else if (unit == " RPM") "%.0f%s".format(Locale.ROOT, v, unit) else "%.1f%s".format(Locale.ROOT, v, unit)
}

/** y-axis tick label: whole number (one decimal when not whole), unit on a second line to keep the axis narrow; none for %. [ref] is the axis maximum, so every tick shares one unit; [withUnit] false for the number alone. */
internal fun fmtAxis(v: Float, unit: String, ref: Float = v, withUnit: Boolean = true): String {
    val (x, u) = if (unit == "%") v to "" else rate(v, unit, ref) ?: (v to unit.trim())
    val n = (if (x == Math.rint(x.toDouble()).toFloat()) "%.0f" else "%.1f").format(Locale.ROOT, x)
    return if (withUnit && u.isNotEmpty()) "$n\n$u" else n
}

/** Card name with its pixel icon, as tall as the text. */
@Composable
private fun Name(m: Metric, size: TextUnit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        PixelIcon(m.id, with(LocalDensity.current) { size.toDp() }, Color.White.copy(alpha = 0.9f))
        Text(m.label, fontSize = size, fontFamily = Pixel)
    }
}

private const val BRIGHTNESS = 0.25f // window brightness 0..1 (the system value is not changed)
private const val OFFLINE_SLEEP_MS = 3 * 60_000L // no readable metric for this long: stop holding the screen on
private val CARD_BG = Color(0xFF141414) // near black: an AMOLED pixel at 0 draws nothing, and the cards still show against the black background

private enum class Mode { FILLED, ECG, GRAFANA, SLICES, DATA, FULL }

class MainActivity : ComponentActivity() {
    private val vm: DashboardViewModel by viewModels {
        viewModelFactory { initializer {
            val prefs = getSharedPreferences("dashboard", MODE_PRIVATE)
            DashboardViewModel(FanControlMetricSource(remembered = prefs.getString("last_host", null), onFound = { prefs.edit().putString("last_host", it).apply() }), CardStore(File(filesDir, "cards.bin")))
        } }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.attributes = window.attributes.also { it.screenBrightness = BRIGHTNESS } // a glanceable dashboard: the screen is the biggest battery cost
        // host down for OFFLINE_SLEEP_MS: stop holding the screen on, the system timeout takes over; a reading (or the next resume) holds it again
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                vm.live.collectLatest { live ->
                    window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    if (!live) { delay(OFFLINE_SLEEP_MS); window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
                }
            }
        }
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(background = Color.Black, surface = Color.Black, surfaceVariant = CARD_BG, surfaceContainerHighest = CARD_BG)) {
                Dashboard(vm)
            }
        }
    }

    override fun onResume() { super.onResume(); vm.start() }
    override fun onStop() { vm.stop(); super.onStop() }
    override fun onDestroy() { vm.stop(); super.onDestroy() }
}

// near-square cells: <=4 cards 2x2, <=6 cards 3x2, else 3x3 (columns x rows); portrait swaps the axes
private fun gridSize(n: Int, landscape: Boolean): Pair<Int, Int> {
    val (cols, rows) = when { n <= 4 -> 2 to 2; n <= 6 -> 3 to 2; else -> 3 to 3 }
    return if (landscape) cols to rows else rows to cols
}

@Composable
private fun Dashboard(vm: DashboardViewModel) {
    val cards by vm.cards.collectAsStateWithLifecycle()
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    var mode by rememberSaveable { mutableStateOf(0) }
    val fullText = remember { mutableStateOf(AnnotatedString("n/a")) } // outlives the FULL page, so re-entering shows the last text while the new one is colored
    val fullOffered = vm.full.collectAsStateWithLifecycle().value != null
    val modes = if (fullOffered) Mode.entries else Mode.entries - Mode.FULL // the server serves /metrics_full: its page is in the tap cycle
    val cur = modes[mode.coerceAtMost(modes.lastIndex)]
    LaunchedEffect(cur) { vm.wantFull(cur == Mode.FULL) }
    LaunchedEffect(modes.size) { mode = mode.coerceAtMost(modes.lastIndex) } // the FULL page is gone: stay on the page shown, so it does not come back by itself
    val slices = cur == Mode.SLICES
    // slices: one row of vertical slices in landscape, one column of horizontal strips in portrait
    val (cols, rows) = if (slices) (if (landscape) maxOf(cards.size, 1) to 1 else 1 to maxOf(cards.size, 1)) else gridSize(cards.size, landscape)
    val gap = Arrangement.spacedBy(12.dp)
    // tallest card info (px) of each grid row: the graphs of a row get the same height, rows with less info do not carry the gap of the tallest. Kept per layout and row members, not reset on a mode switch, so modes that lay cards out alike (filled, ECG, Grafana) do not bounce and a visited layout comes back at once.
    val prefs = LocalContext.current.getSharedPreferences("dashboard", Context.MODE_PRIVATE)
    val infoMaxes = remember { HashMap<String, MutableIntState>() }
    val d = LocalDensity.current
    val infoKey = "info_${rows > 1 || slices}_${slices}_${landscape}_${cards.size}_${d.density}_${d.fontScale}" // px depend on density and font scale
    val orderKey = if (landscape) "order_landscape" else "order_portrait"
    var order by remember(orderKey) { mutableStateOf(decodeOrder(prefs.getString(orderKey, null))) }
    val shown by rememberUpdatedState(orderCards(cards, order))
    val bounds = remember { arrayOfNulls<Rect>(9) } // root bounds per grid slot, gridSize is at most 3x3
    var drag by remember(orderKey) { mutableIntStateOf(-1) } // slot being dragged
    var target by remember(orderKey) { mutableIntStateOf(-1) } // slot under the dragged card, -1 = none
    var offset by remember { mutableStateOf(Offset.Zero) } // read only in the dragged card's graphicsLayer
    val dragEnd = remember { LongArray(1) } // uptime ms of the last drag end
    // here, not in Chart: Chart is not composed in Grafana, slices and data mode, and the old sweep must keep tracking through them
    val sweeps = remember { HashMap<String, OldSweep>() }
    val olds = shown.associate { it.metric.id to sweeps.getOrPut(it.metric.id) { OldSweep(it) }.update(it) }
    val outline = MaterialTheme.colorScheme.primary
    val cardShape = CardDefaults.shape
    Column(
        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)
            // the click that follows a long-press release is not a tap: it must not cycle the mode
            .clickable(remember { MutableInteractionSource() }, indication = null) { if (SystemClock.uptimeMillis() - dragEnd[0] > 150) mode = (mode.coerceAtMost(modes.lastIndex) + 1) % modes.size }
            .statusBarsPadding().padding(12.dp),
        gap
    ) {
        val data = cur == Mode.DATA
        val full = cur == Mode.FULL
        if (data) DataView(vm.raw, shown, Modifier.weight(1f).fillMaxWidth(), gap)
        if (full) FullView(vm.full, fullText, Modifier.weight(1f).fillMaxWidth())
        for (r in 0 until if (data || full) 0 else rows) Row(Modifier.weight(1f).fillMaxWidth().zIndex(if (drag >= 0 && drag / cols == r) 1f else 0f), gap) {
            val ids = shown.drop(r * cols).take(cols).joinToString(",") { it.metric.id + ":" + it.metric.segments.count { s -> s.legend } } // the legend sizes are part of the key: a row whose legends shrank is measured again, not kept at its tallest
            val rowKey = "${infoKey}_r$r|$ids" // a moved card changes the row's members: measured again, not carried over
            val infoMax = infoMaxes.getOrPut(rowKey) { mutableIntStateOf(prefs.getString("${infoKey}_r$r", null)?.split('|')?.takeIf { it[0] == ids }?.getOrNull(1)?.toIntOrNull() ?: 0) } // saved per row, so a layout is right from the first frame after a restart
            LaunchedEffect(rowKey, infoMax.intValue) { if (infoMax.intValue > 0) prefs.edit().putString("${infoKey}_r$r", "$ids|${infoMax.intValue}").remove(infoKey).apply() } // remove: the old one value per layout
            for (c in 0 until cols) {
                val i = r * cols + c
                val card = shown.getOrNull(i)
                if (card != null) key(card.metric.id) {
                    val end = {
                        if (target >= 0) {
                            order = swapIds(order, shown.map { it.metric.id }, i, target)
                            prefs.edit().putString(orderKey, encodeOrder(order)).apply()
                        }
                        drag = -1; target = -1; offset = Offset.Zero
                        dragEnd[0] = SystemClock.uptimeMillis()
                    }
                    MetricCard(
                        card, olds.getValue(card.metric.id),
                        Modifier.weight(1f).fillMaxSize()
                            .onGloballyPositioned { bounds[i] = it.boundsInRoot() }
                            .pointerInput(orderKey, i) {
                                detectDragGesturesAfterLongPress(
                                    onDragStart = { drag = i; target = -1; offset = Offset.Zero },
                                    onDrag = { change, delta ->
                                        change.consume()
                                        offset += delta
                                        val at = bounds[i]!!.center + offset
                                        target = bounds.indexOfFirst { it?.contains(at) == true }.let { if (it == i || it >= shown.size) -1 else it }
                                    },
                                    onDragEnd = end,
                                    onDragCancel = { target = -1; end() },
                                )
                            }
                            .zIndex(if (drag == i) 1f else 0f)
                            .graphicsLayer {
                                if (drag == i) { translationX = offset.x; translationY = offset.y; scaleX = 1.05f; scaleY = 1.05f; shadowElevation = 16.dp.toPx(); shape = cardShape }
                            }
                            .then(if (i == target) Modifier.border(2.dp, outline, cardShape) else Modifier),
                        compact = rows > 1 || slices, cur, side = slices && !landscape, infoMax,
                    )
                } else Spacer(Modifier.weight(1f))
            }
        }
    }
}

// the formula behind each card's number, built from the series names the parser reads (FanControlMetricSource.kt) so it cannot drift; static, so only the values next to it recompose.
// Δ = change since the previous poll, Δt = seconds between them
private val SOURCES = mapOf(
    "cpu" to """CPU = usr + sys + iow
usr = Δ($CPU{mode="user"} + $CPU{mode="nice"}) / Δtotal
sys = Δ($CPU{mode="system"} + $CPU{mode="irq"} + $CPU{mode="softirq"}) / Δtotal
iow = Δ$CPU{mode="iowait"} / Δtotal
total = sum of $CPU over all modes""",
    "mem" to "MEM = (${MEM}MemTotal_bytes - ${MEM}MemAvailable_bytes) / ${MEM}MemTotal_bytes",
    "disk" to "DISK = $DISK_READ_RATE + $DISK_WRITE_RATE\n(no rate series: Δ($DISK_READ + $DISK_WRITTEN) / Δt)",
    "net" to "NET = Δ($NET_RX + $NET_TX) / Δt",
    "temp" to "TEMP = max of the temperature behind each FanControl curve ($CURVE{curve,chip,sensor} -> $TEMP{chip,sensor}), one line per curve, plus the custom sensors $TEMP{chip=\"mix\"}; without either max of " + TEMP_NAMES.joinToString(", ") { (chips, name) -> """$TEMP{chip="${chips.replace("|", "\"|\"")}"} ($name)""" },
    "fan" to "FAN = max of $FAN over all fans",
)

/** The raw lines with each value in the color of the chart segment it feeds. */
private fun rawText(lines: List<String>) = buildAnnotatedString {
    val fans = rawFanKeys(lines)
    val temps = rawTempKeys(lines)
    lines.forEachIndexed { i, l ->
        if (i > 0) append('\n')
        val cut = l.lastIndexOf(' ') + 1 // the value follows the last space
        append(l, 0, cut)
        val c = rawValueColor(l, fans, temps)?.let { Color(it) }?.let { c -> if (c.luminance() < 0.1f) LabelColor else c }
        if (c == null) append(l.substring(cut)) else withStyle(SpanStyle(color = c)) { append(l.substring(cut)) }
    }
}

/** Fourth mode: two big cards, the incoming text on the left and how it maps to the metric cards on the right. */
@Composable
private fun DataView(raw: StateFlow<List<String>>, cards: List<Card>, modifier: Modifier, gap: Arrangement.Horizontal) {
    val lines by raw.collectAsStateWithLifecycle()
    Row(modifier, gap) {
        DataCard("INPUT", Modifier.weight(1f).fillMaxSize()) {
            Text(if (lines.isEmpty()) AnnotatedString("n/a") else remember(lines) { rawText(lines) }, fontSize = 12.sp, lineHeight = 14.sp, fontFamily = Pixel, color = LabelColor)
        }
        DataCard("MAPPING", Modifier.weight(1f).fillMaxSize()) {
            cards.forEach { c ->
                val m = c.metric
                Column {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Name(m, 24.sp)
                        Spacer(Modifier.weight(1f))
                        Text(m.value?.let { fmt(it, m.unit) } ?: if (m.off) "off" else "n/a", fontSize = 30.sp, fontFamily = Pixel, color = if (m.max == null) m.segments.firstOrNull()?.let { Color(it.color) } ?: Color.White else levelColor(m.value?.let { 100f * it / m.max }))
                    }
                    if (lines.isNotEmpty()) Text(SOURCES[m.id].orEmpty(), fontSize = 12.sp, lineHeight = 14.sp, fontFamily = Pixel, color = LabelColor)
                }
            }
        }
    }
}

/** Fifth page: every line of /metrics_full (unfiltered), scrolling. */
@Composable
private fun FullView(full: StateFlow<List<String>?>, text: MutableState<AnnotatedString>, modifier: Modifier) {
    val lines by full.collectAsStateWithLifecycle()
    // up to 2000 lines: colored off the main thread
    LaunchedEffect(lines) { text.value = lines?.takeIf { it.isNotEmpty() }?.let { l -> withContext(Dispatchers.Default) { rawText(l) } } ?: AnnotatedString("n/a") }
    DataCard("FULL", modifier) {
        Text(text.value, fontSize = 12.sp, lineHeight = 14.sp, fontFamily = Pixel, color = LabelColor)
    }
}

@Composable
private fun DataCard(title: String, modifier: Modifier, content: @Composable () -> Unit) = M3Card(modifier) {
    Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, fontSize = 30.sp, fontFamily = Pixel)
        content()
    }
}

@Composable
private fun MetricCard(card: Card, old: Card, modifier: Modifier, compact: Boolean, mode: Mode, side: Boolean = false, infoMax: MutableIntState) {
    val m = card.metric
    val color = if (m.max == null) Color.White else levelColor(m.value?.let { 100f * it / m.max })
    val slices = mode == Mode.SLICES
    val stack = slices && !side
    val pad = Modifier.padding(if (compact) 10.dp else 16.dp)
    val space = Arrangement.spacedBy(if (compact) 4.dp else 8.dp)
    M3Card(modifier) {
        // horizontal slice: data on the left, graph on the right; slices drop the axis labels to save space
        @Composable fun Info(m2: Modifier) = Box(m2.heightIn(min = with(LocalDensity.current) { infoMax.intValue.toDp() })) { Column(Modifier.onSizeChanged { if (it.height > infoMax.intValue) infoMax.intValue = it.height }, verticalArrangement = space) {
            val shown = m.value?.let { fmt(it, m.unit) } ?: if (m.off) "off" else "n/a"
            if (stack) { // vertical slice: name, number and unit one per line
                Name(m, 24.sp)
                val n = shown.takeWhile { it.isDigit() || it == '.' || it == '-' }
                Text(n.ifEmpty { shown }, fontSize = 44.sp, fontFamily = Pixel, color = color)
                shown.drop(n.length).trim().takeIf { it.isNotEmpty() }?.let { Text(it, fontSize = 22.sp, fontFamily = Pixel, color = color) }
            } else Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Name(m, if (compact) 24.sp else 32.sp)
                val n = shown.takeWhile { it.isDigit() || it == '.' || it == '-' }.ifEmpty { shown }
                Text(n, Modifier.weight(1f), fontSize = if (compact) 44.sp else 80.sp, fontFamily = Pixel, color = color, textAlign = TextAlign.Center)
                Text(shown.drop(n.length).trim(), fontSize = if (compact) 22.sp else 40.sp, fontFamily = Pixel, color = color)
            }
            if (m.bar || m.meter) Row(Modifier.fillMaxWidth().height(10.dp)) {
                m.segments.forEach { Box(Modifier.weight(maxOf(it.value, 0.001f)).height(10.dp).background(Color(it.color))) }
                if (m.meter) { // the rest of the chart's axis maximum, so the bar moves with the graph
                    val axis = remember(card) { card.yMax() }
                    Box(Modifier.weight(maxOf(axis - m.segments.sumOf { it.value.toDouble() }.toFloat(), 0.001f)).height(10.dp).background(Color(GREY)))
                }
            }
            Column { // legend and max lines sit together, without the card's spacing
                // vertical slice: too narrow for side-by-side items, so one per line
                // more than 3 items (4 temps, many fans) wrap into rows of 3, the last row padded so the columns line up
                @Composable fun Legend(n: Int, item: @Composable (Int, Modifier) -> Unit) {
                    if (stack) Column(Modifier.fillMaxWidth()) { repeat(n) { item(it, Modifier.fillMaxWidth()) } }
                    else {
                        val per = if (n <= 2) maxOf(n, 1) else if (side) 2 else if (n <= 3) n else 3 // the narrow data column of a horizontal strip fits two
                        for (first in 0 until n step per) Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
                            for (i in first until minOf(first + per, n)) item(i, Modifier.weight(1f))
                            if (first + per > n) repeat(first + per - n) { Spacer(Modifier.weight(1f)) } // pads only the last row
                        }
                    }
                }
                // a long name is cut, never the value after it
                @Composable fun Item(w: Modifier, name: String, value: String, c: Color) = Row(w) {
                    val size = if (compact) 14.sp else 18.sp; val line = if (compact) 16.sp else 20.sp
                    Text(name, Modifier.weight(1f, fill = false), c, fontSize = size, fontFamily = Pixel, lineHeight = line, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(" $value", color = c, fontSize = size, fontFamily = Pixel, lineHeight = line, maxLines = 1, softWrap = false)
                }
                val listed = m.segments.filter { it.legend }
                Legend(listed.size) { i, w -> val s = listed[i]; Item(w, s.name, fmt(s.value, m.unit), Color(s.color).let { c -> if (c.luminance() < 0.1f) LabelColor else c }) }
                if (m.id == "disk" || m.id == "net") {
                    val maxed = card.segs.filter { it.legend }
                    Legend(maxed.size) { i, w -> val s = maxed[i]; Item(w, "max ${s.name}", fmt(card.peaks[s.name] ?: 0f, m.unit), Color(s.color).copy(alpha = 0.75f)) }
                }
            }
        } }
        @Composable fun Plot(m2: Modifier) = if (mode == Mode.GRAFANA || slices) GrafanaChart(card, m2, labels = !slices) else Chart(card, old, filled = mode == Mode.FILLED, m2)
        if (side) Row(pad, Arrangement.spacedBy(12.dp)) { Info(Modifier.weight(0.4f).fillMaxHeight()); Plot(Modifier.weight(0.6f).fillMaxHeight()) }
        else Column(pad, space) { Info(Modifier); Plot(Modifier.weight(1f).fillMaxWidth()) } // every card's info is as tall as the tallest, so all graphs get the same height and fill the rest
    }
}
