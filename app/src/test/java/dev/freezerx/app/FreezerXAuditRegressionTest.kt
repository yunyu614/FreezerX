package dev.freezerx.app

import dev.freezerx.app.power.PowerMonitor
import dev.freezerx.app.root.RomDebloatManager
import dev.freezerx.app.update.UpdateChecker
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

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
        assertEquals(100L, PowerMonitor.uncoveredDurationMs(100L, 700L, covered))
    }

    @Test
    fun `hard redline blocks all bootloop and core OEM packages and shell injection`() {
        val mustBlock = listOf(
            "com.samsung.android.framework.res",
            "com.miui.cloudservice.sysbase",
            "com.miui.system.overlay",
            "com.oneplus.vendoroverlay.com.android.providers.settings",
            "com.huawei.bluetooth",
            "com.google.android.overlay.udfpsoverlay",
            "com.google.android.wifi.resources.xiaomi",
            "com.android.networkstack.tethering",
            "com.foo.bar; rm -rf /",
            "com.foo'$(id)",
        )
        for (pkg in mustBlock) {
            assertTrue("Expected $pkg to be hard-protected", RomDebloatManager.isHardProtectedDebloatPackage(pkg))
        }
        assertFalse(RomDebloatManager.isHardProtectedDebloatPackage("com.miui.analytics"))
    }

    @Test
    fun `resolveOverlayDir supports vendor and product partitions and rejects unsafe paths`() {
        assertEquals("/system/vendor/app/TestBloat", RomDebloatManager.resolveOverlayDir("/vendor/app/TestBloat/TestBloat.apk"))
        assertEquals("/system/product/priv-app/Msa", RomDebloatManager.resolveOverlayDir("/product/priv-app/Msa/Msa.apk"))
        assertNull(RomDebloatManager.resolveOverlayDir("/data/app/com.example/base.apk"))
        assertFalse(RomDebloatManager.isSafeOverlayPath("/system/app/Bad'Dir"))
        assertFalse(RomDebloatManager.isSafeOverlayPath("/system/app/../etc"))
    }

    @Test
    fun `hasAlternativeFor never allows a package to satisfy its own alternative requirement`() {
        val onlyChrome = setOf("com.android.chrome")
        assertFalse(RomDebloatManager.hasAlternativeFor("browser", "com.android.chrome", onlyChrome))
        assertTrue(RomDebloatManager.hasAlternativeFor("browser", "com.android.browser", onlyChrome))
    }

    @Test
    fun `watchdog scripts never reset boot count on timeout and restore pm-disabled packages on rollback`() {
        val postFs = RomDebloatManager.buildPostFsDataScript(disableVendorFreezer = true, romKey = "hyperos")
        val service = RomDebloatManager.buildServiceScript()

        assertTrue(postFs.contains("pm enable"))
        assertTrue(postFs.contains("sync"))
        assertTrue(postFs.contains(".debloat_rolled_back"))
        assertTrue(service.contains("[ -f \"\$MODDIR/disable\" ] || [ -f \"\$GUARD_DIR/.debloat_rolled_back\" ]"))
        assertTrue(service.contains("if [ \"\$(getprop sys.boot_completed 2>/dev/null)\" != \"1\" ]; then\n  exit 0\nfi"))
        assertFalse("service.sh must never delete .debloat_rolled_back", service.contains("rm -f") && service.contains(".debloat_rolled_back"))

        val colorosPostFs = RomDebloatManager.buildPostFsDataScript(disableVendorFreezer = true, romKey = "coloros")
        val originosPostFs = RomDebloatManager.buildPostFsDataScript(disableVendorFreezer = true, romKey = "originos")
        val serviceWithTweak = RomDebloatManager.buildServiceScript(disableVendorFreezer = true)
        assertTrue(colorosPostFs.contains("persist.sys.hans.enable false"))
        assertTrue(originosPostFs.contains("persist.sys.pem.freezer.enable false"))
        assertTrue(serviceWithTweak.contains("cached_apps_freezer disabled"))
    }

    @Test
    fun `update checker compares stable above beta and filters pre-releases`() {
        assertTrue(UpdateChecker.isPreRelease("2.1.0-beta.1"))
        assertFalse(UpdateChecker.isPreRelease("2.1.0"))
        assertTrue(UpdateChecker.compareSemver("2.1.0", "2.1.0-beta.1") > 0)
        assertTrue(UpdateChecker.compareSemver("2.1.0-beta.2", "2.1.0-beta.1") > 0)
        assertTrue(UpdateChecker.compareSemver("2.1.0-rc.1", "2.1.0-beta.9") > 0)
        assertEquals(0, UpdateChecker.compareSemver("2.1.0", "v2.1.0"))
    }

    @Test
    fun `bundled debloat_rules json is valid and contains zero bootloop or redline packages in profiles`() {
        val candidates = listOf(
            File("src/main/assets/debloat/debloat_rules.json"),
            File("app/src/main/assets/debloat/debloat_rules.json"),
        )
        val rulesFile = candidates.firstOrNull { it.isFile }
        assertNotNull("debloat_rules.json must exist", rulesFile)
        val doc = JSONObject(rulesFile!!.readText())

        val redline = HashSet<String>()
        val redArr = doc.getJSONArray("redline")
        for (i in 0 until redArr.length()) redline += redArr.getString(i)

        val profiles = doc.getJSONObject("profiles")
        val groupKeys = profiles.keys()
        while (groupKeys.hasNext()) {
            val group = groupKeys.next()
            val gObj = profiles.getJSONObject(group)
            val seenLower = HashSet<String>()
            val pkgKeys = gObj.keys()
            while (pkgKeys.hasNext()) {
                val pkg = pkgKeys.next()
                assertFalse("Profile $group contains redline package $pkg", pkg in redline)
                assertFalse(
                    "Profile $group contains hard-protected package $pkg",
                    RomDebloatManager.isHardProtectedDebloatPackage(pkg),
                )
                assertTrue("Profile $group contains case-duplicate key $pkg", seenLower.add(pkg.lowercase()))
            }
        }
    }

    @Test
    fun `update checker enforces trusted HTTPS host allowlist`() {
        assertTrue(UpdateChecker.isAllowedDownloadUrl("https://freezerx.liancan.top/downloads/FreezerX-v2.1.1-beta.1-release.apk"))
        assertTrue(UpdateChecker.isAllowedDownloadUrl("https://github.com/yunyu614/FreezerX/releases/download/v2.1.1-beta.1/FreezerX.apk"))
        assertTrue(UpdateChecker.isAllowedDownloadUrl("https://objects.githubusercontent.com/some/path/FreezerX.apk"))
        assertFalse(UpdateChecker.isAllowedDownloadUrl("http://freezerx.liancan.top/downloads/FreezerX.apk"))
        assertFalse(UpdateChecker.isAllowedDownloadUrl("https://evil.example.com/FreezerX.apk"))
    }
}
