package dev.freezerx.app

import dev.freezerx.app.power.PowerMonitor
import dev.freezerx.app.root.RomDebloatManager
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
}
