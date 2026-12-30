package dev.freezerx.app.root

import android.content.Context

/**
 * Recovery-only helper retained for users upgrading from v2.1.0/v2.1.1 who previously installed
 * the retired experimental `freezerx_debloat` module. All debloat/disable logic has been removed.
 */
object RomDebloatManager {

    private const val PREFS_NAME = "freezerx_debloat_prefs"
    private const val KEY_SELECTED_PKGS = "selected_debloat_pkgs"
    private const val KEY_DISABLE_VENDOR_FREEZER = "disable_vendor_freezer"
    private val VALID_PKG_REGEX = Regex("^[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z0-9_]+)+$")

    /** Safely removes any legacy `freezerx_debloat` module and re-enables previously disabled apps. */
    fun restoreAllDebloat(context: Context, root: RootFreezerController): Result<String> = runCatching {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val saved = prefs.getStringSet(KEY_SELECTED_PKGS, emptySet())
            .orEmpty()
            .filter { VALID_PKG_REGEX.matches(it) }
        val enableSaved = saved.joinToString("\n") { pkg -> "pm enable '$pkg' >/dev/null 2>&1 || true" }
        val script = """
            $enableSaved
            if [ -f /data/adb/freezerx/debloat_pkgs.txt ]; then
              while IFS= read -r p; do
                case "${'$'}p" in
                  ""|\#*) continue ;;
                  *) pm enable "${'$'}p" >/dev/null 2>&1 || true ;;
                esac
              done < /data/adb/freezerx/debloat_pkgs.txt
            fi
            settings put global cached_apps_freezer default >/dev/null 2>&1 || true
            rm -rf /data/adb/modules/freezerx_debloat /data/adb/modules_update/freezerx_debloat /data/adb/freezerx/debloat_pkgs.txt /data/adb/freezerx/.debloat_boot_count /data/adb/freezerx/.debloat_rolled_back
            echo "OK"
        """.trimIndent()
        val out = root.runRootCommand(script)
        if (!out.contains("OK")) {
            error("Root 恢复指令未返回成功，请确认已授予 Root 权限后重试")
        }
        prefs.edit()
            .remove(KEY_SELECTED_PKGS)
            .putBoolean(KEY_DISABLE_VENDOR_FREEZER, false)
            .apply()
        "已移除旧版 freezerx_debloat 模块并恢复所有已禁用系统应用，重启后完全恢复原厂状态"
    }
}
