package dev.freezerx.app.power

/**
 * Authoritative discharge-cycle summary parsed from Android system_server (`dumpsys batterystats`).
 *
 * Because `BatteryStatsService` runs inside `system_server` (UID 1000) and is driven directly by
 * kernel/PowerManagerService wakefulness interrupts, it is 100% immune to:
 * - OEM background killing (HyperOS, ColorOS Athena, OriginOS PEM, Samsung Sleeping Apps)
 * - AOD (Always-On Display) / FOD (in-display fingerprint) false screen-on readings
 * - Deep Doze user-space timer suspension
 * - Vendor-specific backlight sysfs quirks
 */
data class SystemBatteryStatsSnapshot(
    val onBattery: Boolean,
    val timeOnBatteryMs: Long,
    val screenOnMs: Long,
    val screenOffMs: Long,
    val screenDozeMs: Long,
    val totalDischargeMah: Double,
    val screenOnMah: Double,
    val screenOffMah: Double,
    val screenDozeMah: Double,
) {
    /** Total non-interactive discharge (pure screen-off + AOD/doze). */
    val screenOffTotalMah: Double
        get() = (screenOffMah + screenDozeMah).coerceAtLeast(0.0)
}

/**
 * Pure, cross-OEM parser for the `Statistics since last charge:` summary block of
 * `dumpsys batterystats` (Android 12–17 across Xiaomi HyperOS, OPPO/OnePlus/Realme ColorOS,
 * vivo/iQOO OriginOS, Samsung OneUI, and AOSP/Pixel).
 */
object BatteryStatsParser {

    private val DURATION_TOKEN = Regex("""(\d+)\s*(ms|d|h|m|s)\b""")
    private val MAH_VALUE = Regex("""(\d+(?:\.\d+)?)\s*(?:-\s*(\d+(?:\.\d+)?)\s*)?mAh""", RegexOption.IGNORE_CASE)

    /**
     * Parses an Android `TimeUtils` formatted duration such as:
     * - `14h 22m 18s 412ms`
     * - `1d 2h 3m 4s 500ms`
     * - `45m 12s 10ms`
     * - `32s 100ms`
     * - `0ms`
     */
    fun parseDurationMs(segment: String): Long {
        // Stop before percentage/parenthesis/comma metadata so we never parse unrelated numbers
        val clean = segment.substringBefore('(').substringBefore(',').trim()
        if (clean.isEmpty()) return 0L
        var total = 0L
        var matched = false
        for (m in DURATION_TOKEN.findAll(clean)) {
            val value = m.groupValues[1].toLongOrNull() ?: continue
            matched = true
            total += when (m.groupValues[2]) {
                "d" -> value * 86_400_000L
                "h" -> value * 3_600_000L
                "m" -> value * 60_000L
                "s" -> value * 1_000L
                "ms" -> value
                else -> 0L
            }
        }
        return if (matched) total.coerceAtLeast(0L) else 0L
    }

    /** Parses a mAh value (or range like `1800-1900 mAh` -> midpoint `1850.0`). */
    fun parseMah(line: String): Double {
        val m = MAH_VALUE.find(line) ?: return 0.0
        val lo = m.groupValues[1].toDoubleOrNull() ?: return 0.0
        val hi = m.groupValues[2].toDoubleOrNull()
        return if (hi != null && hi >= lo) (lo + hi) / 2.0 else lo
    }

    /**
     * Parses the `Statistics since last charge:` section of `dumpsys batterystats`.
     * Returns `null` if the block is missing or contains no valid `Time on battery:` line.
     */
    fun parseSinceLastCharge(raw: String): SystemBatteryStatsSnapshot? {
        if (raw.isBlank()) return null
        var inSection = !raw.contains("Statistics since last charge:")
        var onBattery = true
        var timeOnBatteryMs = -1L
        var directScreenOffMs = -1L
        var screenOnRawMs = -1L
        var interactiveMs = -1L
        var screenDozeMs = 0L
        var totalDischargeMah = 0.0
        var screenOnMah = 0.0
        var screenOffMah = 0.0
        var screenDozeMah = 0.0

        for (rawLine in raw.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            if (!inSection) {
                if (line.startsWith("Statistics since last charge:")) {
                    inSection = true
                }
                continue
            }
            // Stop if we hit a subsequent top-level section
            if (line.startsWith("All kernel wake locks:") ||
                line.startsWith("All partial wake locks:") ||
                line.startsWith("Estimated power use") ||
                line.startsWith("Per-PID Stats:") ||
                line.startsWith("Discharge step durations:")
            ) {
                break
            }

            when {
                line.startsWith("System starts:") -> {
                    if (line.contains("currently on battery: false", ignoreCase = true)) {
                        onBattery = false
                    } else if (line.contains("currently on battery: true", ignoreCase = true)) {
                        onBattery = true
                    }
                }
                line.startsWith("Time on battery:") -> {
                    timeOnBatteryMs = parseDurationMs(line.substringAfter("Time on battery:"))
                }
                line.startsWith("Time on battery screen off:") -> {
                    directScreenOffMs = parseDurationMs(line.substringAfter("Time on battery screen off:"))
                }
                line.startsWith("Time on battery screen doze:") -> {
                    screenDozeMs = parseDurationMs(line.substringAfter("Time on battery screen doze:"))
                }
                line.startsWith("Screen on:") -> {
                    screenOnRawMs = parseDurationMs(line.substringAfter("Screen on:"))
                    val interIdx = line.indexOf("Interactive:")
                    if (interIdx >= 0) {
                        interactiveMs = parseDurationMs(line.substring(interIdx + "Interactive:".length))
                    }
                }
                line.startsWith("Discharge:") -> {
                    totalDischargeMah = parseMah(line)
                }
                line.startsWith("Screen on discharge:") -> {
                    screenOnMah = parseMah(line)
                }
                line.startsWith("Screen off discharge:") -> {
                    screenOffMah = parseMah(line)
                }
                line.startsWith("Screen doze discharge:") -> {
                    screenDozeMah = parseMah(line)
                }
            }
        }

        if (timeOnBatteryMs < 0L) return null

        // Prefer Interactive time when present (100% immune to AOD / FOD non-interactive display-on),
        // bounded to [0, timeOnBatteryMs].
        val effectiveScreenOnMs = when {
            interactiveMs >= 0L && screenOnRawMs >= 0L -> minOf(interactiveMs, screenOnRawMs)
            interactiveMs >= 0L -> interactiveMs
            screenOnRawMs >= 0L -> screenOnRawMs
            directScreenOffMs >= 0L -> (timeOnBatteryMs - directScreenOffMs).coerceAtLeast(0L)
            else -> 0L
        }.coerceIn(0L, timeOnBatteryMs)

        // Screen-off duration = total on-battery minus interactive screen-on (includes Deep Doze & AOD)
        val effectiveScreenOffMs = (timeOnBatteryMs - effectiveScreenOnMs).coerceAtLeast(0L)

        // If OEM reports total Discharge + Screen on discharge but omits Screen off discharge, derive remainder cleanly
        var effScreenOffMah = screenOffMah
        if (effScreenOffMah <= 0.0 && screenDozeMah <= 0.0 && totalDischargeMah > 0.0 && screenOnMah > 0.0) {
            effScreenOffMah = (totalDischargeMah - screenOnMah).coerceAtLeast(0.0)
        }

        return SystemBatteryStatsSnapshot(
            onBattery = onBattery,
            timeOnBatteryMs = timeOnBatteryMs,
            screenOnMs = effectiveScreenOnMs,
            screenOffMs = effectiveScreenOffMs,
            screenDozeMs = screenDozeMs.coerceIn(0L, effectiveScreenOffMs),
            totalDischargeMah = totalDischargeMah.coerceAtLeast(0.0),
            screenOnMah = screenOnMah.coerceAtLeast(0.0),
            screenOffMah = effScreenOffMah.coerceAtLeast(0.0),
            screenDozeMah = screenDozeMah.coerceAtLeast(0.0),
        )
    }
}
