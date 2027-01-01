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
}
