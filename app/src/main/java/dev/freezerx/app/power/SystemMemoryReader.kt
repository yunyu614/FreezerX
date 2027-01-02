package dev.freezerx.app.power

import android.app.ActivityManager
import android.content.Context
import java.io.File
import kotlin.math.roundToInt

/** Cross-ROM system RAM & Swap/ZRAM snapshot. */
data class SystemMemorySnapshot(
    val ramTotalKb: Long = 0L,
    val ramAvailKb: Long = 0L,
    val swapTotalKb: Long = 0L,
    val swapFreeKb: Long = 0L,
) {
    val ramUsedKb: Long get() = (ramTotalKb - ramAvailKb).coerceAtLeast(0L)
    val ramRatio: Float get() = if (ramTotalKb > 0L) (ramUsedKb.toFloat() / ramTotalKb.toFloat()).coerceIn(0f, 1f) else 0f
    val ramPercent: Int get() = (ramRatio * 100f).roundToInt().coerceIn(0, 100)
    val swapUsedKb: Long get() = (swapTotalKb - swapFreeKb).coerceAtLeast(0L)
    val swapRatio: Float get() = if (swapTotalKb > 0L) (swapUsedKb.toFloat() / swapTotalKb.toFloat()).coerceIn(0f, 1f) else 0f
}

/**
 * Unified cross-ROM memory reader:
 * 1. Parses /proc/meminfo (including SReclaimable for accurate MemAvailable fallback on older/custom kernels).
 * 2. Falls back to ActivityManager.getMemoryInfo() when SELinux restricts /proc/meminfo.
 */
object SystemMemoryReader {

    fun read(context: Context? = null): SystemMemorySnapshot {
        var memTotal = 0L
        var memAvail = 0L
        var memFree = 0L
        var buffers = 0L
        var cached = 0L
        var sReclaimable = 0L
        var swapTotal = 0L
        var swapFree = 0L

        runCatching {
            File("/proc/meminfo").forEachLine { line ->
                when {
                    line.startsWith("MemTotal:") -> memTotal = parseKb(line)
                    line.startsWith("MemAvailable:") -> memAvail = parseKb(line)
                    line.startsWith("MemFree:") -> memFree = parseKb(line)
                    line.startsWith("Buffers:") -> buffers = parseKb(line)
                    line.startsWith("Cached:") -> cached = parseKb(line)
                    line.startsWith("SReclaimable:") -> sReclaimable = parseKb(line)
                    line.startsWith("SwapTotal:") -> swapTotal = parseKb(line)
                    line.startsWith("SwapFree:") -> swapFree = parseKb(line)
                }
            }
        }

        if (memTotal <= 0L && context != null) {
            runCatching {
                val am = context.getSystemService(ActivityManager::class.java)
                val info = ActivityManager.MemoryInfo()
                am?.getMemoryInfo(info)
                if (info.totalMem > 0L) {
                    memTotal = info.totalMem / 1024L
                    memAvail = info.availMem / 1024L
                }
            }
        } else if (memAvail <= 0L && memTotal > 0L) {
            memAvail = (memFree + buffers + cached + sReclaimable).coerceIn(0L, memTotal)
        } else if (memTotal > 0L) {
            memAvail = memAvail.coerceIn(0L, memTotal)
        }

        swapFree = swapFree.coerceIn(0L, swapTotal.coerceAtLeast(0L))
        return SystemMemorySnapshot(memTotal, memAvail, swapTotal, swapFree)
    }

    private fun parseKb(line: String): Long =
        line.substringAfter(':').trim().substringBefore(' ').toLongOrNull()?.coerceAtLeast(0L) ?: 0L
}
