package tech.gdservices.hwt4bl3tm0n

import android.app.ActivityManager
import android.content.Context
import android.os.Environment
import android.net.TrafficStats
import android.os.SystemClock
import android.os.StatFs
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn

private const val SD_REFRESH_TICKS = 20
private const val GREY = 0xFF3A3A44
private const val GREEN = 0xFF4CAF50
private const val RED = 0xFFE53935
private const val ORANGE = 0xFFFFB300
private const val BLUE = 0xFF42A5F5
private const val PURPLE = 0xFF9575CD
private const val CYAN = 0xFF26C6DA
private const val PINK = 0xFFEC407A
private const val YELLOW = 0xFFFFEE58
private const val MAGENTA = 0xFFAB47BC

/** Parses /proc/meminfo into name -> kB. */
internal fun parseMeminfo(lines: List<String>): Map<String, Long> = lines.associate {
    val (k, v) = it.split(":"); k to v.trim().split(" ")[0].toLong()
}

/** Percent of a volume in use, null when its size is unknown (0 would give NaN and crash the bar). */
internal fun usedPercent(total: Long, avail: Long): Float? = if (total <= 0) null else 100f * (total - avail) / total

// shortcut: hardcoded flash name, DISK shows n/a on other devices; make it configurable if a second device appears
/** Cumulative sectors [read, written] of mmcblk0 from /proc/diskstats lines, null when absent. */
internal fun parseDiskstats(lines: Sequence<String>): LongArray? =
    lines.map { it.trim().split(WS) }.firstOrNull { it.size > 9 && it[2] == "mmcblk0" }
        ?.let { longArrayOf(it[5].toLong(), it[9].toLong()) }

class LocalMetricSource(private val context: Context) : MetricSource {

    // shortcut: /proc/stat is blocked for apps on API 26+; fine for this API 24 tablet, use a remote source beyond that
    private fun readCpu(): CpuTimes? = runCatching {
        File("/proc/stat").bufferedReader().use { parseCpuLine(it.readLine()) }
    }.getOrNull()

    private fun cpu(prev: CpuTimes?, cur: CpuTimes?): Metric {
        val s = (if (prev != null && cur != null) cpuSplit(prev, cur) else null)
            ?: return Metric("cpu", "CPU", null)
        return Metric("cpu", "CPU", 100f - s[3], segments = listOf(
            Segment("sys", s[1], RED), Segment("usr", s[0], GREEN),
            Segment("iow", s[2], ORANGE), Segment("idle", s[3], GREY, chart = false, legend = false),
        ))
    }

    private fun mem(): Metric = runCatching {
        val kb = parseMeminfo(File("/proc/meminfo").readLines())
        val total = kb.getValue("MemTotal").toFloat()
        val free = kb.getValue("MemFree")
        val cache = kb.getValue("Buffers") + kb.getValue("Cached")
        val sys = kb.getValue("Slab") + kb.getValue("KernelStack") + kb.getValue("PageTables")
        val run = (total.toLong() - free - cache - sys).coerceAtLeast(0)
        fun p(v: Long) = 100f * v / total
        val i = ActivityManager.MemoryInfo()
        (context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).getMemoryInfo(i)
        // MemAvailable is missing from this kernel's /proc/meminfo, so take "available" from ActivityManager
        Metric("mem", "MEM", 100f * (i.totalMem - i.availMem) / i.totalMem, segments = listOf(
            Segment("sys", p(sys), RED), Segment("run", p(run), BLUE),
            Segment("cache", p(cache), PURPLE), Segment("free", p(free), GREY, chart = false, legend = false),
        ))
    }.getOrElse { Metric("mem", "MEM", null) }

    private fun readDisk(): LongArray? = runCatching { File("/proc/diskstats").useLines(block = ::parseDiskstats) }.getOrNull()

    private fun diskIo(prev: LongArray?, cur: LongArray?, secs: Float): Metric {
        if (prev == null || cur == null || secs <= 0f) return Metric("disk", "DISK", null, " MB/s", null)
        fun mbs(c: Long, p: Long) = ((c - p) * 512f / 1e6f / secs).coerceAtLeast(0f)
        val r = mbs(cur[0], prev[0])
        val w = mbs(cur[1], prev[1])
        return Metric("disk", "DISK", r + w, " MB/s", null, listOf(Segment("read", r, CYAN), Segment("write", w, PINK)))
    }

    /** Cumulative bytes [received, sent] over all non-loopback interfaces. */
    private fun readNet(): LongArray? =
        longArrayOf(TrafficStats.getTotalRxBytes(), TrafficStats.getTotalTxBytes())
            .takeIf { it.all { v -> v != TrafficStats.UNSUPPORTED.toLong() } }

    private fun net(prev: LongArray?, cur: LongArray?, secs: Float): Metric {
        if (prev == null || cur == null || secs <= 0f) return Metric("net", "NET", null, " KB/s", null)
        fun kbs(c: Long, p: Long) = ((c - p) / 1000f / secs).coerceAtLeast(0f)
        val d = kbs(cur[0], prev[0])
        val u = kbs(cur[1], prev[1])
        return Metric("net", "NET", d + u, " KB/s", null, listOf(Segment("down", d, YELLOW), Segment("up", u, MAGENTA)))
    }

    private fun findSdPath(): String? = context.getExternalFilesDirs(null).drop(1)
        .firstOrNull { it != null && Environment.isExternalStorageRemovable(it) }?.path

    private fun sd(path: String): Metric = runCatching {
        // the cached path can outlive a pulled card, and StatFs would then report the folder's parent disk
        if (Environment.getExternalStorageState(File(path)) != Environment.MEDIA_MOUNTED) return@runCatching Metric("sd", "SD CARD", null)
        val s = StatFs(path)
        val used = usedPercent(s.totalBytes, s.availableBytes) ?: return@runCatching Metric("sd", "SD CARD", null)
        Metric("sd", "SD CARD", used, segments = listOf(Segment("used", used, BLUE), Segment("free", 100f - used, GREY, chart = false)))
    }.getOrElse { Metric("sd", "SD CARD", null) }

    override fun metrics(): Flow<List<Metric>> = flow {
        var prevCpu = readCpu()
        var prevDisk = readDisk()
        var prevNet = readNet()
        var prevT = SystemClock.elapsedRealtime()
        var sdPath: String? = null
        var tick = 0
        while (true) {
            delay((INTERVAL_S * 1000).toLong())
            val curCpu = readCpu()
            val curDisk = readDisk()
            val curNet = readNet()
            val now = SystemClock.elapsedRealtime()
            if (tick++ % SD_REFRESH_TICKS == 0) sdPath = findSdPath() // the card rarely changes; the lookup is a storage-service call
            val out = mutableListOf(cpu(prevCpu, curCpu), mem(), diskIo(prevDisk, curDisk, (now - prevT) / 1000f), net(prevNet, curNet, (now - prevT) / 1000f))
            sdPath?.let { out += sd(it) }
            prevCpu = curCpu; prevDisk = curDisk; prevNet = curNet; prevT = now
            emit(out)
        }
    }.flowOn(Dispatchers.IO)
}
