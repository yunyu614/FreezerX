package dev.freezerx.app

import dev.freezerx.app.power.BatteryStatsParser
import dev.freezerx.app.power.ChargeCycleRecord
import dev.freezerx.app.power.PowerMonitor
import dev.freezerx.app.power.SystemMemorySnapshot
import dev.freezerx.app.update.UpdateChecker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FreezerXAuditRegressionTest {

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
        assertTrue(UpdateChecker.compareSemver("2.4.2", "2.4.2-beta.1") > 0)
        assertTrue(UpdateChecker.compareSemver("2.4.2", "2.4.1") > 0)
        assertTrue(UpdateChecker.compareSemver("2.1.0-beta.4", "2.1.0-beta.1") > 0)
        assertTrue(UpdateChecker.compareSemver("2.1.0-rc.1", "2.1.0-beta.9") > 0)
        assertEquals(0, UpdateChecker.compareSemver("v2.4.2", "2.4.2"))
    }

    @Test
    fun `update checker enforces trusted HTTPS host allowlist`() {
        assertTrue(UpdateChecker.isAllowedDownloadUrl("https://freezerx.liancan.top/downloads/FreezerX-v2.4.2-release.apk"))
        assertTrue(UpdateChecker.isAllowedDownloadUrl("https://github.com/yunyu614/FreezerX/releases/download/v2.4.2/FreezerX.apk"))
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
    fun `computeIntervalPowerMw prevents wake-up spike and preserves real abnormal standby drain`() {
        // Screen was OFF at 120mW, then just turned ON with a 3800mW wake spike after 90s -> keeps 120mW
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

        // Abnormal screen-off drain (e.g. 900mW) is NOT artificially clamped to 350mW, while extreme spikes cap at 4500mW
        val abnormalDrain = PowerMonitor.computeIntervalPowerMw(
            intervalScreenOn = false,
            currentScreenOn = false,
            prevPowerMw = 850,
            currentPowerMw = 950,
            gapMs = 2L * 3_600_000L,
        )
        assertEquals(900, abnormalDrain)

        val clampedSpike = PowerMonitor.computeIntervalPowerMw(
            intervalScreenOn = false,
            currentScreenOn = false,
            prevPowerMw = 6_000,
            currentPowerMw = 6_000,
            gapMs = 60_000L,
        )
        assertEquals(4_500, clampedSpike)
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

    @Test
    fun `system memory snapshot computes safe bounded ratios`() {
        val snap = SystemMemorySnapshot(
            ramTotalKb = 12_000_000L,
            ramAvailKb = 4_800_000L,
            swapTotalKb = 8_000_000L,
            swapFreeKb = 6_000_000L,
        )
        assertEquals(7_200_000L, snap.ramUsedKb)
        assertEquals(60, snap.ramPercent)
        assertEquals(2_000_000L, snap.swapUsedKb)
        assertEquals(0.25f, snap.swapRatio, 0.001f)
    }

    @Test
    fun `batteryStatsParser parses multi-OEM dumpsys batterystats with AOD doze cleanly`() {
        val sample = """
            Statistics since last charge:
              System starts: 0, currently on battery: true
              Time on battery: 1d 2h 10m 5s 250ms (99.1%) realtime, 4h 30m 0s 0ms (17.2%) uptime
              Time on battery screen off: 22h 0m 5s 250ms (84.0%) realtime, 20m 0s 0ms (1.3%) uptime
              Time on battery screen doze: 3h 15m 0s 0ms (12.4%)
              Discharge: 2150 mAh
              Screen off discharge: 140 mAh (doesn't include WiFi/BT/etc.)
              Screen doze discharge: 60 mAh
              Screen on discharge: 1950 mAh
              Screen on: 4h 12m 0s 0ms (16.0%) 24x, Interactive: 4h 10m 0s 0ms (15.9%)
        """.trimIndent()

        val parsed = BatteryStatsParser.parseSinceLastCharge(sample)!!
        assertTrue(parsed.onBattery)
        val expectedTotal = 86_400_000L + 2L * 3_600_000L + 10L * 60_000L + 5_250L
        val expectedOn = 4L * 3_600_000L + 10L * 60_000L // Prefers Interactive (AOD-immune)
        assertEquals(expectedTotal, parsed.timeOnBatteryMs)
        assertEquals(expectedOn, parsed.screenOnMs)
        assertEquals(expectedTotal - expectedOn, parsed.screenOffMs)
        assertEquals(3L * 3_600_000L + 15L * 60_000L, parsed.screenDozeMs)
        assertEquals(1950.0, parsed.screenOnMah, 0.01)
        assertEquals(200.0, parsed.screenOffTotalMah, 0.01) // 140 off + 60 doze
    }

    @Test
    fun `batteryStatsParser derives screen-off mAh when OEM omits separate off discharge line`() {
        val sample = """
            Statistics since last charge:
              System starts: 0, currently on battery: true
              Time on battery: 8h 0m 0s 0ms (100%) realtime, 1h 0m 0s 0ms (12.5%) uptime
              Discharge: 1000-1100 mAh
              Screen on discharge: 850 mAh
              Screen on: 1h 30m 0s 0ms (18.8%) 10x, Interactive: 1h 30m 0s 0ms (18.8%)
        """.trimIndent()

        val parsed = BatteryStatsParser.parseSinceLastCharge(sample)!!
        assertEquals(1050.0, parsed.totalDischargeMah, 0.01)
        assertEquals(850.0, parsed.screenOnMah, 0.01)
        assertEquals(200.0, parsed.screenOffTotalMah, 0.01)
        assertEquals(6L * 3_600_000L + 30L * 60_000L, parsed.screenOffMs)
    }
}
