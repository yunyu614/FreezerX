package dev.freezerx.app

import dev.freezerx.app.power.ChargeCycleRecord
import dev.freezerx.app.power.PowerMonitor
import dev.freezerx.app.update.UpdateChecker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FreezerXAuditRegressionTest {

    @Test
    fun `uncoveredDurationMs preserves 8h Deep Doze gap even when trailing 3s overlap live sample`() {
        val t0 = 1_700_000_000_000L
        val eightHours = 8L * 3_600_000L
        val tWake = t0 + eightHours
        val covered = listOf((tWake - 1_000L) to (tWake + 2_000L))
        val uncovered = PowerMonitor.uncoveredDurationMs(t0, tWake + 1_000L, covered)
        assertEquals(eightHours - 1_000L, uncovered)
    }

    @Test
    fun `uncoveredDurationMs returns zero when fully covered and merges overlapping intervals`() {
        val covered = listOf(100L to 300L, 250L to 500L, 600L to 700L)
        assertEquals(0L, PowerMonitor.uncoveredDurationMs(150L, 450L, covered))
        assertEquals(100L, PowerMonitor.uncoveredDurationMs(400L, 700L, covered))
    }

    @Test
    fun `filterDisplayCycles keeps active 0m cycle and drops historical ghost cycles`() {
        val activeZero = ChargeCycleRecord(10L, 1000L, 1000L, 100, 100, 0L, 0L, 0.0, 0.0, 280)
        val ghostOld = ChargeCycleRecord(9L, 900L, 900L, 8, 8, 0L, 0L, 0.0, 0.0, 260)
        val realOld = ChargeCycleRecord(8L, 100L, 800L, 77, 7, 7L * 3_600_000L, 18L * 60_000L, 20000.0, 250.0, 350)
        val filtered = PowerMonitor.filterDisplayCycles(listOf(activeZero, ghostOld, realOld), activeCycleId = 10L)
        assertEquals(listOf(10L, 8L), filtered.map { it.id })
    }

    @Test
    fun `update checker compares semver and prefers stable over beta`() {
        assertTrue(UpdateChecker.compareSemver("2.1.4", "2.1.4-beta.1") > 0)
        assertTrue(UpdateChecker.compareSemver("2.1.4", "2.1.2") > 0)
        assertTrue(UpdateChecker.compareSemver("2.1.0-beta.4", "2.1.0-beta.1") > 0)
        assertTrue(UpdateChecker.compareSemver("2.1.0-rc.1", "2.1.0-beta.9") > 0)
        assertEquals(0, UpdateChecker.compareSemver("v2.1.4", "2.1.4"))
    }

    @Test
    fun `update checker enforces trusted HTTPS host allowlist`() {
        assertTrue(UpdateChecker.isAllowedDownloadUrl("https://freezerx.liancan.top/downloads/FreezerX-v2.1.4-release.apk"))
        assertTrue(UpdateChecker.isAllowedDownloadUrl("https://github.com/yunyu614/FreezerX/releases/download/v2.1.4/FreezerX.apk"))
        assertTrue(UpdateChecker.isAllowedDownloadUrl("https://objects.githubusercontent.com/some/path/FreezerX.apk"))
        assertFalse(UpdateChecker.isAllowedDownloadUrl("http://freezerx.liancan.top/downloads/FreezerX.apk"))
        assertFalse(UpdateChecker.isAllowedDownloadUrl("https://evil.example.com/FreezerX.apk"))
    }

    @Test
    fun `pay asset allowlist restricts dynamic QR to official HTTPS hosts`() {
        assertTrue(UpdateChecker.isAllowedPayAssetUrl("https://freezerx.liancan.top/qr.png"))
        assertTrue(UpdateChecker.isAllowedPayAssetUrl("https://yunyu614.github.io/FreezerX/qr.png"))
        assertFalse(UpdateChecker.isAllowedPayAssetUrl("http://freezerx.liancan.top/qr.png"))
        assertFalse(UpdateChecker.isAllowedPayAssetUrl("https://evil.example.com/qr.png"))
        assertFalse(UpdateChecker.isAllowedPayAssetUrl("https://freezerx.liancan.top.evil.com/qr.png"))
    }

    @Test
    fun `semver comparison ranks v2_4_0 above v2_3_0`() {
        assertTrue(UpdateChecker.compareSemver("2.4.0", "2.3.0") > 0)
        assertTrue(UpdateChecker.compareSemver("v2.4.0", "2.4.0-rc.1") > 0)
    }

    @Test
    fun `persisted intervals round-trip and preserve 8h overnight gap after morning wake`() {
        val tSleep = 1_700_000_000_000L
        val eightHours = 8L * 3_600_000L
        val tWake = tSleep + eightHours
        val original = listOf(
            (tSleep - 3_600_000L) to tSleep,
            tWake to (tWake + 3_000L),
        )
        val restored = PowerMonitor.deserializeIntervals(PowerMonitor.serializeIntervals(original))
        assertEquals(original, restored)
        // Daemon CSV interval spanning the overnight sleep must stay 100% uncovered even after morning sampleNow() ran!
        assertEquals(eightHours, PowerMonitor.uncoveredDurationMs(tSleep, tWake, restored))
    }

    @Test
    fun `computeIntervalPowerMw prevents wake-up spike from polluting screen-off energy`() {
        // Screen was OFF at 120mW, then just turned ON with a 3800mW wake spike after 90s
        val eff = PowerMonitor.computeIntervalPowerMw(
            intervalScreenOn = false,
            currentScreenOn = true,
            prevPowerMw = 120,
            currentPowerMw = 3_800,
            gapMs = 90_000L,
        )
        assertEquals(120, eff)

        // Contiguous screen-ON uses trapezoidal average
        val onAvg = PowerMonitor.computeIntervalPowerMw(
            intervalScreenOn = true,
            currentScreenOn = true,
            prevPowerMw = 1_800,
            currentPowerMw = 2_200,
            gapMs = 3_000L,
        )
        assertEquals(2_000, onAvg)

        // Long screen-off Deep Doze gap (>15m) caps conservatively
        val doze = PowerMonitor.computeIntervalPowerMw(
            intervalScreenOn = false,
            currentScreenOn = false,
            prevPowerMw = 90,
            currentPowerMw = 1_200,
            gapMs = 4L * 3_600_000L,
        )
        assertEquals(90, doze)
    }

    @Test
    fun `computeIntervalEnergyMwh uses hardware Coulomb counter across 8h Deep Sleep`() {
        // 8 hours of overnight sleep: 4500mAh -> 4420mAh (80mAh burned) at 3.85V = 308.0 mWh (~38.5mW),
        // even if instantaneous current_now readings at endpoints were noisy (450mW and 900mW)
        val mwh = PowerMonitor.computeIntervalEnergyMwh(
            intervalScreenOn = false,
            currentScreenOn = true,
            prevPowerMw = 450,
            currentPowerMw = 900,
            prevChargeUah = 4_500_000L,
            currentChargeUah = 4_420_000L,
            effectiveVoltageMv = 3_850,
            gapMs = 8L * 3_600_000L,
        )
        assertEquals(308.0, mwh, 0.01)

        // Falls back cleanly to computeIntervalPowerMw when charge_counter is unavailable (0)
        val fallbackMwh = PowerMonitor.computeIntervalEnergyMwh(
            intervalScreenOn = false,
            currentScreenOn = true,
            prevPowerMw = 120,
            currentPowerMw = 3_800,
            prevChargeUah = 0L,
            currentChargeUah = 0L,
            effectiveVoltageMv = 3_850,
            gapMs = 3_600_000L,
        )
        assertEquals(120.0, fallbackMwh, 0.01)
    }
}
