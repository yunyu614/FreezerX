package dev.freezerx.app.root

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * ROM-Aware Systemless Debloat & Anti-Conflict Manager (Beta).
 *
 * Key safety guarantees:
 *  1. Independent module (`freezerx_debloat`) completely isolated from `freezerx_helper`.
 *  2. 3-bootloop auto-rollback watchdog in `post-fs-data.sh` + `service.sh`.
 *  3. Hard-coded + cloud redline blocklist (355+ bootloop-critical packages).
 *  4. Alternative-app pre-check before allowing browser/gallery/file-manager/calendar removal.
 *  5. Offline bundled `assets/debloat/debloat_rules.json` + cloud hot-update + manual anonymous report.
 */
object RomDebloatManager {
    private const val CLOUD_RULES_URL = "https://freezerx.liancan.top/debloat_rules.json"
    private const val REPORT_API_URL = "https://api.liancan.top/api/debloat/report"
    private const val PREFS_NAME = "freezerx_debloat_prefs"
    private const val KEY_CLOUD_CACHE = "cloud_rules_json"
    private const val KEY_CLOUD_TS = "cloud_rules_ts"
    private const val KEY_SELECTED_PKGS = "selected_debloat_pkgs"
    private const val KEY_DISABLE_VENDOR_FREEZER = "disable_vendor_freezer"
    private const val CACHE_TTL_MS = 12 * 3600_000L

    data class RomIdentity(
        val key: String,
        val displayName: String,
        val versionDetail: String,
        val hasVendorFreezerTweak: Boolean,
        val vendorFreezerActive: Boolean,
        val vendorFreezerDesc: String,
    )

    data class DebloatEntry(
        val packageName: String,
        val label: String,
        val categoryKey: String,
        val categoryName: String,
        val tier: String, // "safe" | "advanced"
        val overlayTargetDir: String?, // e.g. "/system/product/app/MSA-Global"
        val lockedReason: String? = null,
    )

    data class ScanResult(
        val rom: RomIdentity,
        val rulesVersion: String,
        val rulesSource: String,
        val items: List<DebloatEntry>,
        val categoryNames: Map<String, String>,
        val moduleInstalled: Boolean,
        val rolledBackNotice: Boolean,
        val unknownSystemPackages: List<String>,
    )

    fun detectRom(root: RootFreezerController): RomIdentity {
        val probe = root.runRootCommand(
            """
            printf 'MI=%s\nOPLUS=%s\nVIVO=%s\nONEUI=%s\nHONOR=%s\nHW=%s\nFLYME=%s\nMILLET=%s\n' \
              "$(getprop ro.mi.os.version.name 2>/dev/null || getprop ro.miui.ui.version.name 2>/dev/null)" \
              "$(getprop ro.build.version.oplusrom 2>/dev/null || getprop ro.build.version.opporom 2>/dev/null)" \
              "$(getprop ro.vivo.os.version 2>/dev/null)" \
              "$(getprop ro.build.version.oneui 2>/dev/null)" \
              "$(getprop ro.build.version.magic 2>/dev/null)" \
              "$(getprop ro.build.version.emui 2>/dev/null)" \
              "$(getprop ro.build.display.id 2>/dev/null | grep -i flyme)" \
              "$(getprop persist.sys.powmillet.enable 2>/dev/null)"
            """.trimIndent(),
        )
        val map = probe.lineSequence()
            .filter { '=' in it }
            .associate { it.substringBefore('=') to it.substringAfter('=').trim() }

        val brand = Build.BRAND.lowercase()
        val mi = map["MI"].orEmpty()
        val oplus = map["OPLUS"].orEmpty()
        val vivo = map["VIVO"].orEmpty()
        val oneui = map["ONEUI"].orEmpty()
        val honor = map["HONOR"].orEmpty()
        val hw = map["HW"].orEmpty()
        val flyme = map["FLYME"].orEmpty()
        val milletActive = map["MILLET"].equals("true", ignoreCase = true)

        return when {
            mi.isNotBlank() || brand in setOf("xiaomi", "redmi", "poco") -> RomIdentity(
                key = "hyperos",
                displayName = if (mi.startsWith("OS")) "HyperOS ($mi)" else "MIUI / HyperOS",
                versionDetail = mi.ifBlank { Build.DISPLAY },
                hasVendorFreezerTweak = true,
                vendorFreezerActive = milletActive,
                vendorFreezerDesc = "内存中关闭小米自带 Millet 墓碑（零卡米风险，防止与 FreezerX 双墓碑打架）",
            )
            oplus.isNotBlank() || brand in setOf("oppo", "oneplus", "realme") -> RomIdentity(
                key = "coloros",
                displayName = "ColorOS / OPLUS",
                versionDetail = oplus.ifBlank { Build.DISPLAY },
                hasVendorFreezerTweak = false,
                vendorFreezerActive = false,
                vendorFreezerDesc = "",
            )
            vivo.isNotBlank() || brand in setOf("vivo", "iqoo") -> RomIdentity(
                key = "originos",
                displayName = "OriginOS / vivo",
                versionDetail = vivo.ifBlank { Build.DISPLAY },
                hasVendorFreezerTweak = false,
                vendorFreezerActive = false,
                vendorFreezerDesc = "",
            )
            oneui.isNotBlank() || brand == "samsung" -> RomIdentity(
                key = "oneui",
                displayName = "Samsung OneUI",
                versionDetail = oneui.ifBlank { Build.DISPLAY },
                hasVendorFreezerTweak = false,
                vendorFreezerActive = false,
                vendorFreezerDesc = "",
            )
            honor.isNotBlank() || hw.isNotBlank() || brand in setOf("honor", "huawei") -> RomIdentity(
                key = "magicos",
                displayName = if (honor.isNotBlank() || brand == "honor") "MagicOS / 荣耀" else "EMUI / 华为",
                versionDetail = honor.ifBlank { hw.ifBlank { Build.DISPLAY } },
                hasVendorFreezerTweak = false,
                vendorFreezerActive = false,
                vendorFreezerDesc = "",
            )
            flyme.isNotBlank() || brand == "meizu" -> RomIdentity(
                key = "flyme",
                displayName = "Flyme / 魅族",
                versionDetail = flyme.ifBlank { Build.DISPLAY },
                hasVendorFreezerTweak = false,
                vendorFreezerActive = false,
                vendorFreezerDesc = "",
            )
            else -> RomIdentity(
                key = "aosp",
                displayName = "${Build.BRAND} (类原生 / 通用)",
                versionDetail = "Android ${Build.VERSION.RELEASE}",
                hasVendorFreezerTweak = false,
                vendorFreezerActive = false,
                vendorFreezerDesc = "",
            )
        }
    }

    private fun loadRulesJson(context: Context, forceCloudRefresh: Boolean): Pair<JSONObject, String> {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        val cached = prefs.getString(KEY_CLOUD_CACHE, null)
        val cachedTs = prefs.getLong(KEY_CLOUD_TS, 0L)

        if (forceCloudRefresh || cached.isNullOrBlank() || now - cachedTs > CACHE_TTL_MS) {
            runCatching {
                val conn = (URL(CLOUD_RULES_URL).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 5_000
                    readTimeout = 6_000
                    setRequestProperty("User-Agent", "FreezerX-Debloat/2.1.0-beta.1")
                }
                try {
                    if (conn.responseCode == 200) {
                        val text = conn.inputStream.bufferedReader().use { it.readText() }
                        val parsed = JSONObject(text)
                        if (parsed.has("profiles") && parsed.has("redline")) {
                            prefs.edit()
                                .putString(KEY_CLOUD_CACHE, text)
                                .putLong(KEY_CLOUD_TS, now)
                                .apply()
                            return parsed to "云端最新规则"
                        }
                    }
                } finally {
                    conn.disconnect()
                }
            }
        }

        if (!cached.isNullOrBlank()) {
            runCatching { return JSONObject(cached) to "云端缓存规则" }
        }

        val bundled = context.assets.open("debloat/debloat_rules.json").bufferedReader().use { it.readText() }
        return JSONObject(bundled) to "App 内置规则"
    }

    private fun resolveOverlayDir(sourceDir: String?): String? {
        if (sourceDir.isNullOrBlank()) return null
        val parent = File(sourceDir).parent ?: return null
        return when {
            parent.startsWith("/system/app/") || parent.startsWith("/system/priv-app/") -> parent
            parent.startsWith("/system/product/app/") || parent.startsWith("/system/product/priv-app/") -> parent
            parent.startsWith("/system/system_ext/app/") || parent.startsWith("/system/system_ext/priv-app/") -> parent
            parent.startsWith("/product/app/") || parent.startsWith("/product/priv-app/") -> "/system$parent"
            parent.startsWith("/system_ext/app/") || parent.startsWith("/system_ext/priv-app/") -> "/system$parent"
            else -> null
        }
    }

    private fun detectAlternatives(pm: PackageManager): Set<String> {
        val have = HashSet<String>()
        val installedPkgs = runCatching { pm.getInstalledApplications(0).map { it.packageName }.toSet() }.getOrDefault(emptySet())
        val altBrowsers = setOf("com.android.chrome", "com.microsoft.emmx", "org.mozilla.firefox", "com.quark.browser", "mark.via", "com.brave.browser", "com.UCMobile")
        if (altBrowsers.any { it in installedPkgs }) have += "browser"
        val altGalleries = setOf("com.google.android.apps.photos", "com.simplemobiletools.gallery.pro", "org.fossify.gallery", "deckers.thibault.aves")
        if (altGalleries.any { it in installedPkgs }) have += "gallery"
        val altFiles = setOf("bin.mt.plus", "com.google.android.apps.nbu.files", "pl.solidexplorer2", "ru.zdevs.zarchiver", "com.mixplorer")
        if (altFiles.any { it in installedPkgs }) have += "file_manager"
        val altCalendars = setOf("com.google.android.calendar", "org.fossify.calendar", "com.microsoft.office.outlook")
        if (altCalendars.any { it in installedPkgs }) have += "calendar"
        return have
    }

    fun scanDevice(context: Context, root: RootFreezerController, forceCloudRefresh: Boolean = false): ScanResult {
        val rom = detectRom(root)
        val (doc, sourceLabel) = loadRulesJson(context, forceCloudRefresh)
        val rulesVersion = doc.optString("version", "2026.12.29")

        val redline = HashSet<String>(RootFreezerController.CORE_SYSTEM_BLOCKLIST)
        val redArr = doc.optJSONArray("redline")
        if (redArr != null) {
            for (i in 0 until redArr.length()) redline += redArr.optString(i)
        }

        val catNames = LinkedHashMap<String, String>()
        val catsObj = doc.optJSONObject("categories")
        if (catsObj != null) {
            val keys = catsObj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                catNames[k] = catsObj.optJSONObject(k)?.optString("name", k) ?: k
            }
        }

        val profilesObj = doc.optJSONObject("profiles")
        val mergedRules = LinkedHashMap<String, JSONObject>()
        val activeGroups = buildList {
            if (rom.key != "aosp") add(rom.key)
            add("google")
            add("universal")
        }
        for (group in activeGroups) {
            val gObj = profilesObj?.optJSONObject(group) ?: continue
            val keys = gObj.keys()
            while (keys.hasNext()) {
                val pkg = keys.next()
                if (pkg !in redline && pkg !in mergedRules) {
                    gObj.optJSONObject(pkg)?.let { mergedRules[pkg] = it }
                }
            }
        }

        val pm = context.packageManager
        val alternatives = detectAlternatives(pm)
        val installed = runCatching { pm.getInstalledApplications(PackageManager.MATCH_DISABLED_COMPONENTS) }
            .getOrDefault(emptyList())

        val matched = ArrayList<DebloatEntry>()
        val unknownSys = ArrayList<String>()

        for (info in installed) {
            val pkg = info.packageName
            if (pkg in redline || RootFreezerController.isCoreProtected(pkg)) continue
            val isSystem = (info.flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0
            val overlayDir = resolveOverlayDir(info.sourceDir)

            val rule = mergedRules[pkg]
            if (rule != null) {
                val catKey = rule.optString("cat", "misc_bloat")
                val tier = rule.optString("tier", "advanced")
                val customLabel = rule.optString("label", "").trim()
                val appLabel = customLabel.ifBlank {
                    runCatching { pm.getApplicationLabel(info).toString() }.getOrDefault(pkg)
                }
                val alt = rule.optString("alt", "").trim()
                val lockedReason = when {
                    alt == "browser" && "browser" !in alternatives -> "未检测到替代浏览器，已锁定防误删"
                    alt == "gallery" && "gallery" !in alternatives -> "未检测到替代相册，已锁定防误删"
                    alt == "file_manager" && "file_manager" !in alternatives -> "未检测到替代文件管理器，已锁定防误删"
                    alt == "calendar" && "calendar" !in alternatives -> "未检测到替代日历，已锁定防误删"
                    else -> null
                }
                matched += DebloatEntry(
                    packageName = pkg,
                    label = appLabel,
                    categoryKey = catKey,
                    categoryName = catNames[catKey] ?: "其他预装",
                    tier = tier,
                    overlayTargetDir = overlayDir,
                    lockedReason = lockedReason,
                )
            } else if (isSystem && overlayDir != null && !pkg.contains(".overlay") && !pkg.contains(".rro")) {
                unknownSys += pkg
            }
        }

        val modCheck = root.runRootCommand(
            """
            MOD=0
            if [ -f /data/adb/modules_update/freezerx_debloat/module.prop ]; then
              MOD=1
            elif [ -f /data/adb/modules/freezerx_debloat/module.prop ] && [ ! -f /data/adb/modules/freezerx_debloat/remove ] && [ ! -f /data/adb/modules/freezerx_debloat/disable ]; then
              MOD=1
            fi
            RB=$([ -f /data/adb/freezerx/.debloat_rolled_back ] && echo 1 || echo 0)
            printf 'MOD=%s\nRB=%s\n' "${'$'}MOD" "${'$'}RB"
            """.trimIndent(),
        )
        val modInstalled = modCheck.lineSequence().any { it.trim() == "MOD=1" }
        val rolledBack = modCheck.lineSequence().any { it.trim() == "RB=1" }

        matched.sortWith(compareBy<DebloatEntry> { it.tier != "safe" }.thenBy { it.categoryKey }.thenBy { it.label })
        return ScanResult(
            rom = rom,
            rulesVersion = rulesVersion,
            rulesSource = sourceLabel,
            items = matched,
            categoryNames = catNames,
            moduleInstalled = modInstalled,
            rolledBackNotice = rolledBack,
            unknownSystemPackages = unknownSys.distinct().sorted().take(120),
        )
    }

    fun getSavedSelection(context: Context): Set<String> =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getStringSet(KEY_SELECTED_PKGS, emptySet())
            ?.toSet().orEmpty()

    fun getSavedDisableVendorFreezer(context: Context): Boolean =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_DISABLE_VENDOR_FREEZER, false)

    fun saveSelection(context: Context, selectedPkgs: Set<String>, disableVendorFreezer: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putStringSet(KEY_SELECTED_PKGS, selectedPkgs)
            .putBoolean(KEY_DISABLE_VENDOR_FREEZER, disableVendorFreezer)
            .apply()
    }

    /**
     * Dynamically builds the independent `freezerx_debloat` module (with 3-bootloop auto-rollback
     * watchdog) and installs it via KernelSU / APatch / Magisk / zero-unzip direct fallback.
     */
    fun applyDebloatModule(
        context: Context,
        root: RootFreezerController,
        rom: RomIdentity,
        selectedItems: List<DebloatEntry>,
        disableVendorFreezer: Boolean,
    ): Result<String> = runCatching {
        val safeItems = selectedItems.filter { it.lockedReason == null && !RootFreezerController.isCoreProtected(it.packageName) }
        saveSelection(context, safeItems.map { it.packageName }.toSet(), disableVendorFreezer)

        val overlayPaths = safeItems.mapNotNull { it.overlayTargetDir }.distinct().sorted()
        val disablePkgs = safeItems.map { it.packageName }.distinct().sorted()
        if (overlayPaths.isEmpty() && disablePkgs.isEmpty() && !disableVendorFreezer) {
            error("请至少勾选 1 项精简内容或关闭厂商自带墓碑")
        }

        val moduleProp = """
            id=freezerx_debloat
            name=FreezerX ROM Debloat & Guard
            version=2.1.0-beta.1
            versionCode=201
            author=yunyu614
            description=Systemless ROM debloat (${safeItems.size} items) + anti-conflict vendor freezer tweak with 3-bootloop auto-rollback watchdog.
        """.trimIndent() + "\n"

        val replaceBlock = overlayPaths.joinToString("\n")
        val customizeSh = """
            #!/system/bin/sh
            SKIPUNZIP=0
            SKIPMOUNT=${if (overlayPaths.isEmpty()) 1 else 0}
            PROPFILE=false
            POSTFSDATA=true
            LATESTARTSERVICE=true

            REPLACE="
            $replaceBlock
            "

            ui_print "- FreezerX ROM Debloat & Guard (Beta)"
            ui_print "- Overlay targets: ${overlayPaths.size}, Vendor tweak: ${if (disableVendorFreezer) "ON" else "OFF"}"
            ui_print "- 3-bootloop auto-rollback watchdog enabled."

            if type set_perm_recursive >/dev/null 2>&1; then
              set_perm_recursive "${'$'}MODPATH" 0 0 0755 0644
              set_perm "${'$'}MODPATH/post-fs-data.sh" 0 0 0755
              set_perm "${'$'}MODPATH/service.sh" 0 0 0755
            else
              chmod 0755 "${'$'}MODPATH" "${'$'}MODPATH/post-fs-data.sh" "${'$'}MODPATH/service.sh" 2>/dev/null
              chmod 0644 "${'$'}MODPATH/module.prop" 2>/dev/null
            fi
        """.trimIndent() + "\n"

        val vendorTweakBlock = if (disableVendorFreezer && rom.key == "hyperos") {
            """
            if command -v resetprop >/dev/null 2>&1; then
              resetprop -n persist.sys.powmillet.enable false 2>/dev/null
              resetprop -n persist.sys.millet.handshake true 2>/dev/null
            fi
            """.trimIndent()
        } else {
            "# Vendor freezer tweak disabled"
        }

        val postFsDataSh = """
            #!/system/bin/sh
            # 3-Bootloop Auto-Rollback Watchdog + optional memory-only vendor freezer tweak.
            export PATH="/data/adb/ksu/bin:/data/adb/ap/bin:/data/adb/magisk:/sbin:/system/bin:/vendor/bin:${'$'}{PATH}"
            MODDIR=${'$'}{0%/*}
            GUARD_DIR=/data/adb/freezerx
            COUNT_FILE="${'$'}GUARD_DIR/.debloat_boot_count"
            mkdir -p "${'$'}GUARD_DIR"

            CNT=0
            [ -f "${'$'}COUNT_FILE" ] && CNT=$(cat "${'$'}COUNT_FILE" 2>/dev/null | tr -dc '0-9')
            [ -z "${'$'}CNT" ] && CNT=0
            CNT=$((CNT + 1))
            echo "${'$'}CNT" > "${'$'}COUNT_FILE"

            if [ "${'$'}CNT" -ge 3 ]; then
              # 2 consecutive boots failed to complete -> auto-disable this module to prevent bootloop!
              touch "${'$'}MODDIR/disable"
              rm -rf "${'$'}MODDIR/system"
              echo "0" > "${'$'}COUNT_FILE"
              date > "${'$'}GUARD_DIR/.debloat_rolled_back" 2>/dev/null || touch "${'$'}GUARD_DIR/.debloat_rolled_back"
              exit 0
            fi

            $vendorTweakBlock
            exit 0
        """.trimIndent() + "\n"

        val pkgListStr = disablePkgs.joinToString("\n")
        val serviceSh = """
            #!/system/bin/sh
            export PATH="/data/adb/ksu/bin:/data/adb/ap/bin:/data/adb/magisk:/sbin:/system/bin:/system/xbin:/vendor/bin:${'$'}{PATH}"
            WAITED=0
            while [ "$(getprop sys.boot_completed 2>/dev/null)" != "1" ] && [ "${'$'}WAITED" -lt 120 ]; do
              sleep 2
              WAITED=$((WAITED + 2))
            done

            # Boot succeeded cleanly -> reset bootloop watchdog counter!
            mkdir -p /data/adb/freezerx
            echo "0" > /data/adb/freezerx/.debloat_boot_count
            rm -f /data/adb/freezerx/.debloat_rolled_back

            # Fallback pm disable-user for packages outside standard overlay paths (best-effort)
            for pkg in $pkgListStr; do
              pm disable-user --user 0 "${'$'}pkg" >/dev/null 2>&1 || true
            done
        """.trimIndent() + "\n"

        val updateBinary = """
            #!/sbin/sh
            umask 022
            ui_print() { echo "${'$'}1"; }
            OUTFD=${'$'}2
            ZIPFILE=${'$'}3
            mount /data 2>/dev/null
            [ -f /data/adb/magisk/util_functions.sh ] || { ui_print "! Please install Magisk v20.4+"; exit 1; }
            . /data/adb/magisk/util_functions.sh
            install_module
            exit 0
        """.trimIndent() + "\n"

        val tmpZip = File(context.cacheDir, "FreezerX-debloat.zip")
        val stageDir = File(context.cacheDir, "freezerx_debloat_stage").apply {
            deleteRecursively()
            mkdirs()
        }

        File(stageDir, "module.prop").writeText(moduleProp)
        File(stageDir, "customize.sh").writeText(customizeSh)
        File(stageDir, "post-fs-data.sh").writeText(postFsDataSh)
        File(stageDir, "service.sh").writeText(serviceSh)
        for (rp in overlayPaths) {
            val f = File(stageDir, "${rp.removePrefix("/")}/.replace")
            f.parentFile?.mkdirs()
            f.writeText("")
        }

        ZipOutputStream(FileOutputStream(tmpZip)).use { zos ->
            fun put(name: String, text: String) {
                zos.putNextEntry(ZipEntry(name))
                zos.write(text.toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }
            put("META-INF/com/google/android/update-binary", updateBinary)
            put("META-INF/com/google/android/updater-script", "#MAGISK\n")
            put("module.prop", moduleProp)
            put("customize.sh", customizeSh)
            put("post-fs-data.sh", postFsDataSh)
            put("service.sh", serviceSh)
            for (rp in overlayPaths) {
                put("${rp.removePrefix("/")}/.replace", "")
            }
        }

        val installScript = """
            ZIP=/data/local/tmp/FreezerX-debloat.zip
            STAGE='${stageDir.absolutePath}'
            cp -f '${tmpZip.absolutePath}' "${'$'}ZIP" && chmod 644 "${'$'}ZIP"
            INSTALLED=""

            KSUD=""
            for cand in "$(command -v ksud 2>/dev/null)" /data/adb/ksud /data/adb/ksu/bin/ksud /data/adb/ksu/ksud /sbin/ksud /debug_ramdisk/ksud; do
              [ -n "${'$'}cand" ] && [ -x "${'$'}cand" ] && KSUD="${'$'}cand" && break
            done
            if [ -n "${'$'}KSUD" ] && "${'$'}KSUD" module install "${'$'}ZIP" 2>&1; then
              INSTALLED="KernelSU"
            fi

            if [ -z "${'$'}INSTALLED" ]; then
              APD=""
              for cand in "$(command -v apd 2>/dev/null)" /data/adb/apd /data/adb/ap/apd /data/adb/ap/bin/apd; do
                [ -n "${'$'}cand" ] && [ -x "${'$'}cand" ] && APD="${'$'}cand" && break
              done
              if [ -n "${'$'}APD" ] && "${'$'}APD" module install "${'$'}ZIP" 2>&1; then
                INSTALLED="APatch"
              fi
            fi

            if [ -z "${'$'}INSTALLED" ]; then
              MAGISK=""
              for cand in "$(command -v magisk 2>/dev/null)" /sbin/magisk /debug_ramdisk/magisk /system/bin/magisk; do
                [ -n "${'$'}cand" ] && [ -x "${'$'}cand" ] && MAGISK="${'$'}cand" && break
              done
              if [ -n "${'$'}MAGISK" ] && "${'$'}MAGISK" --install-module "${'$'}ZIP" 2>&1; then
                INSTALLED="Magisk"
              fi
            fi

            if [ -z "${'$'}INSTALLED" ]; then
              DST=/data/adb/modules/freezerx_debloat
              rm -rf "${'$'}DST" && mkdir -p "${'$'}DST" && cp -af "${'$'}STAGE/." "${'$'}DST/" &&
                chmod 0755 "${'$'}DST" "${'$'}DST/post-fs-data.sh" "${'$'}DST/service.sh" "${'$'}DST/customize.sh" &&
                chmod 0644 "${'$'}DST/module.prop" &&
                (chcon -R u:object_r:adb_data_file:s0 "${'$'}DST" 2>/dev/null || true) &&
                INSTALLED="Direct"
            fi

            rm -f "${'$'}ZIP" /data/adb/freezerx/.debloat_rolled_back
            echo "0" > /data/adb/freezerx/.debloat_boot_count
            [ -n "${'$'}INSTALLED" ] && echo "OK:${'$'}INSTALLED"
        """.trimIndent()

        val out = root.runRootCommand(installScript)
        stageDir.deleteRecursively()
        tmpZip.delete()
        if (out.isBlank()) error("Root 权限未就绪")
        val mode = out.lineSequence().lastOrNull { it.startsWith("OK:") }?.removePrefix("OK:")
            ?: error("刷入失败：$out")
        "已通过 $mode 写入独立模块 freezerx_debloat（${overlayPaths.size} 项无损屏蔽，含 3 次防卡米自动回滚），重启生效"
    }

    /** Completely removes `freezerx_debloat` and re-enables any pm-disabled packages. */
    fun restoreAllDebloat(context: Context, root: RootFreezerController): Result<String> = runCatching {
        val prevPkgs = getSavedSelection(context)
        val reenableLines = prevPkgs.joinToString("\n") { pkg ->
            "pm enable '$pkg' >/dev/null 2>&1 || true"
        }
        root.runRootCommand(
            """
            rm -rf /data/adb/modules/freezerx_debloat /data/adb/modules_update/freezerx_debloat /data/adb/freezerx/.debloat_boot_count /data/adb/freezerx/.debloat_rolled_back
            $reenableLines
            echo OK
            """.trimIndent(),
        )
        saveSelection(context, emptySet(), false)
        "已移除 freezerx_debloat 模块并重置精简列表，重启后完全恢复原厂状态"
    }

    /** Manually triggered anonymous upload of unknown system packages to improve cloud rules. */
    fun reportUnknownPackages(rom: RomIdentity, unknownPackages: List<String>): Result<String> = runCatching {
        if (unknownPackages.isEmpty()) error("当前设备没有未收录的系统预装包")
        val payload = JSONObject().apply {
            put("romKey", rom.key)
            put("romName", rom.displayName)
            put("romVersion", rom.versionDetail.take(64))
            put("androidApi", Build.VERSION.SDK_INT)
            put("packages", JSONArray(unknownPackages.take(120)))
        }
        val conn = (URL(REPORT_API_URL).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 8_000
            readTimeout = 8_000
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            setRequestProperty("User-Agent", "FreezerX-Debloat/2.1.0-beta.1")
        }
        try {
            conn.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val body = (if (code in 200..299) conn.inputStream else conn.errorStream)
                ?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (code !in 200..299) {
                error("云端暂未就绪 (HTTP $code)，稍后再试")
            }
            val resp = runCatching { JSONObject(body) }.getOrNull()
            val accepted = resp?.optInt("accepted", unknownPackages.size) ?: unknownPackages.size
            "已匿名上报 $accepted 个未收录系统包（仅含 ROM 与包名，无隐私数据），感谢共建！"
        } finally {
            conn.disconnect()
        }
    }
}
