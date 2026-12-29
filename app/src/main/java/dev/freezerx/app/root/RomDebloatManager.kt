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
    internal val VALID_PKG_REGEX = Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+$")

    /**
     * Hard-coded anti-bootloop redline that cannot be bypassed even if a cloud rule update
     * or stale JSON accidentally marks one of these packages as "safe".
     */
    internal val HARD_REDLINE_PACKAGES: Set<String> = setOf(
        // OneUI bootloop & core auth/biometrics/telephony
        "com.samsung.android.framework.res",
        "com.samsung.android.authfw",
        "com.sec.android.providers.security",
        "com.samsung.android.knox.containercore",
        "com.samsung.android.knox.zt.framework",
        "com.sec.knox.seandroid",
        "com.samsung.android.biometrics.app.setting",
        "com.samsung.android.bio.face.service",
        "com.samsung.android.fingerprint.service",
        "com.sec.phone",
        "com.sec.ims.android",
        "com.sec.imsservice",
        "com.sec.epdg",
        "com.samsung.commonimsservice",
        // HyperOS / MIUI bootloop & security/input/NFC
        "com.miui.cloudservice.sysbase",
        "com.miui.cloudservice",
        "com.miui.system.overlay",
        "com.miui.systemui.devices.overlay",
        "com.miui.settings.rro.device.type.overlay",
        "com.miui.securityinputmethod",
        "com.miui.tsmclient",
        "com.miui.securityadd",
        "com.miui.daemon",
        "com.miui.biometric",
        // ColorOS / OPLUS / OnePlus core overlays, media, security, AOD
        "com.oneplus.vendoroverlay.com.android.providers.settings",
        "com.oneplus.providers.media",
        "com.oplus.securitykeyboard",
        "com.coloros.securitykeyboard",
        "com.coloros.securityguard",
        "com.oplus.aod",
        "com.oneplus.aod",
        "com.oplus.launcher",
        "com.oplus.systemui",
        "com.oplus.biometrics",
        // OriginOS / vivo core UI/system services
        "com.vivo.systemblur.server",
        "com.vivo.sps",
        "com.vivo.epm",
        "com.vivo.upslide",
        "com.vivo.permissionmanager",
        "com.vivo.fingerprintui",
        "com.vivo.faceui",
        "com.bbk.account",
        // MagicOS / EMUI framework, bluetooth, permissions
        "com.huawei.frameworkhwext.honor",
        "com.huawei.featurelayer.featureframework",
        "com.huawei.bluetooth",
        "com.hihonor.bluetooth",
        "com.huawei.permissioncontroller",
        "com.hihonor.permissioncontroller",
        "com.hihonor.systemui",
        // Flyme core account/setup/systemui
        "com.meizu.account",
        "com.meizu.flyme.service.find",
        "com.meizu.setup",
        "com.meizu.systemui",
        // Google / AOSP universal Wi-Fi, UDFPS, RIL, Bluetooth, NFC, Media, NetworkStack
        "com.google.android.wifi.resources.xiaomi",
        "com.google.android.wifi.resources.overlay.common",
        "com.google.android.overlay.udfpsoverlay",
        "com.google.android.grilservice",
        "com.android.bluetooth",
        "com.android.nfc",
        "com.android.providers.media.module",
        "com.android.networkstack",
        "com.android.networkstack.tethering",
        "com.google.android.networkstack",
        "com.google.android.networkstack.tethering",
    )

    internal fun isHardProtectedDebloatPackage(pkg: String): Boolean {
        val p = pkg.trim()
        if (!VALID_PKG_REGEX.matches(p)) return true
        if (p in HARD_REDLINE_PACKAGES) return true
        val lower = p.lowercase()
        if (lower.endsWith(".framework.res") || lower.contains(".rro.") || lower.endsWith(".rro")) return true
        if (lower.contains(".vendoroverlay.") || lower.contains("udfpsoverlay") || lower.contains("wifi.resources")) return true
        if (lower.startsWith("com.samsung.android.biometrics") || lower.startsWith("com.android.networkstack")) return true
        return false
    }

    internal fun isSafeOverlayPath(path: String): Boolean {
        if (!path.startsWith("/system/")) return false
        if (path.contains("..") || path.any { it == '\'' || it == '"' || it == '`' || it == '$' || it == ';' || it == '\n' || it == '\r' || it == ' ' }) {
            return false
        }
        return true
    }

    private const val CLOUD_RULES_URL = "https://freezerx.liancan.top/debloat_rules.json"
    private const val REPORT_API_URL = "https://api.liancan.top/api/debloat/report"
    private const val PREFS_NAME = "freezerx_debloat_prefs"
    private const val KEY_CLOUD_CACHE = "cloud_rules_json"
    private const val KEY_CLOUD_TS = "cloud_rules_ts"
    private const val KEY_SELECTED_PKGS = "selected_debloat_pkgs"
    private const val KEY_DISABLE_VENDOR_FREEZER = "disable_vendor_freezer"
    private const val KEY_DISCLAIMER_ACCEPTED = "beta_disclaimer_accepted_v21"
    private const val KEY_LAST_REPORT_SIG = "last_report_sig"
    private const val KEY_LAST_REPORT_TS = "last_report_ts"
    private const val REPORT_COOLDOWN_MS = 24L * 3_600_000L
    private const val CACHE_TTL_MS = 12 * 3600_000L

    fun hasAcceptedDisclaimer(context: Context): Boolean =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_DISCLAIMER_ACCEPTED, false)

    fun setAcceptedDisclaimer(context: Context) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_DISCLAIMER_ACCEPTED, true)
            .apply()
    }

    private fun reportSignature(romKey: String, unknownPackages: List<String>): String =
        "$romKey:${unknownPackages.sorted().joinToString(",").hashCode()}:${unknownPackages.size}"

    fun isAlreadyReported(context: Context, romKey: String, unknownPackages: List<String>): Boolean {
        if (unknownPackages.isEmpty()) return false
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val savedSig = prefs.getString(KEY_LAST_REPORT_SIG, null) ?: return false
        val savedTs = prefs.getLong(KEY_LAST_REPORT_TS, 0L)
        return savedSig == reportSignature(romKey, unknownPackages) &&
            (System.currentTimeMillis() - savedTs) in 0L until REPORT_COOLDOWN_MS
    }

    fun markReported(context: Context, romKey: String, unknownPackages: List<String>) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putString(KEY_LAST_REPORT_SIG, reportSignature(romKey, unknownPackages))
            .putLong(KEY_LAST_REPORT_TS, System.currentTimeMillis())
            .apply()
    }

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
                vendorFreezerDesc = "内存中关闭小米 Millet 墓碑与原生冻结冲突项，不修改原厂分区，重启或回滚即恢复",
            )
            oplus.isNotBlank() || brand in setOf("oppo", "oneplus", "realme") -> RomIdentity(
                key = "coloros",
                displayName = "ColorOS / OPLUS",
                versionDetail = oplus.ifBlank { Build.DISPLAY },
                hasVendorFreezerTweak = true,
                vendorFreezerActive = false,
                vendorFreezerDesc = "内存中关闭 Hans 冻结属性与系统原生缓存冻结冲突项（保留 Athena 框架防异常，配合守护自解冻）",
            )
            vivo.isNotBlank() || brand in setOf("vivo", "iqoo") -> RomIdentity(
                key = "originos",
                displayName = "OriginOS / vivo",
                versionDetail = vivo.ifBlank { Build.DISPLAY },
                hasVendorFreezerTweak = true,
                vendorFreezerActive = false,
                vendorFreezerDesc = "内存中关闭 PEM 冻结属性与系统原生缓存冻结冲突项（保留核心省电服务，配合守护自解冻）",
            )
            oneui.isNotBlank() || brand == "samsung" -> RomIdentity(
                key = "oneui",
                displayName = "Samsung OneUI",
                versionDetail = oneui.ifBlank { Build.DISPLAY },
                hasVendorFreezerTweak = true,
                vendorFreezerActive = false,
                vendorFreezerDesc = "关闭系统原生缓存冻结器（cached_apps_freezer），减少与 FreezerX 抢占冲突，一键恢复即还原",
            )
            honor.isNotBlank() || hw.isNotBlank() || brand in setOf("honor", "huawei") -> RomIdentity(
                key = "magicos",
                displayName = if (honor.isNotBlank() || brand == "honor") "MagicOS / 荣耀" else "EMUI / 华为",
                versionDetail = honor.ifBlank { hw.ifBlank { Build.DISPLAY } },
                hasVendorFreezerTweak = true,
                vendorFreezerActive = false,
                vendorFreezerDesc = "关闭系统原生缓存冻结冲突项（厂商私有省电仍需配合系统自启动白名单）",
            )
            flyme.isNotBlank() || brand == "meizu" -> RomIdentity(
                key = "flyme",
                displayName = "Flyme / 魅族",
                versionDetail = flyme.ifBlank { Build.DISPLAY },
                hasVendorFreezerTweak = true,
                vendorFreezerActive = false,
                vendorFreezerDesc = "关闭系统原生缓存冻结冲突项（厂商私有省电仍需配合系统自启动白名单）",
            )
            else -> RomIdentity(
                key = "aosp",
                displayName = "${Build.BRAND} (类原生 / 通用)",
                versionDetail = "Android ${Build.VERSION.RELEASE}",
                hasVendorFreezerTweak = true,
                vendorFreezerActive = false,
                vendorFreezerDesc = "关闭 Android 原生缓存冻结器（cached_apps_freezer），减少双墓碑冲突，一键恢复即还原",
            )
        }
    }

    private fun loadRulesJson(context: Context, allowCloud: Boolean, forceCloudRefresh: Boolean): Pair<JSONObject, String> {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        val cached = prefs.getString(KEY_CLOUD_CACHE, null)
        val cachedTs = prefs.getLong(KEY_CLOUD_TS, 0L)

        if (allowCloud && (forceCloudRefresh || cached.isNullOrBlank() || now - cachedTs > CACHE_TTL_MS)) {
            runCatching {
                val conn = (URL(CLOUD_RULES_URL).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 5_000
                    readTimeout = 6_000
                    setRequestProperty("User-Agent", "FreezerX-Debloat/2.1.0")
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
                            return parsed to "云端最新规则 (Pro)"
                        }
                    }
                } finally {
                    conn.disconnect()
                }
            }
        }

        if (allowCloud && !cached.isNullOrBlank()) {
            runCatching { return JSONObject(cached) to "云端缓存规则 (Pro)" }
        }

        val bundled = context.assets.open("debloat/debloat_rules.json").bufferedReader().use { it.readText() }
        return JSONObject(bundled) to "App 本地内置规则"
    }

    internal fun resolveOverlayDir(sourceDir: String?): String? {
        if (sourceDir.isNullOrBlank()) return null
        val parent = File(sourceDir).parent ?: return null
        val normalized = when {
            parent.startsWith("/system/app/") || parent.startsWith("/system/priv-app/") -> parent
            parent.startsWith("/system/product/app/") || parent.startsWith("/system/product/priv-app/") -> parent
            parent.startsWith("/system/system_ext/app/") || parent.startsWith("/system/system_ext/priv-app/") -> parent
            parent.startsWith("/system/vendor/app/") || parent.startsWith("/system/vendor/priv-app/") -> parent
            parent.startsWith("/product/app/") || parent.startsWith("/product/priv-app/") -> "/system$parent"
            parent.startsWith("/system_ext/app/") || parent.startsWith("/system_ext/priv-app/") -> "/system$parent"
            parent.startsWith("/vendor/app/") || parent.startsWith("/vendor/priv-app/") -> "/system$parent"
            else -> null
        }
        return normalized?.takeIf { isSafeOverlayPath(it) }
    }

    private fun detectEnabledPackages(pm: PackageManager): Set<String> =
        runCatching {
            pm.getInstalledApplications(0)
                .filter { it.enabled }
                .map { it.packageName }
                .toSet()
        }.getOrDefault(emptySet())

    internal fun hasAlternativeFor(alt: String, targetPkg: String, enabledPkgs: Set<String>): Boolean {
        val candidates = when (alt) {
            "browser" -> setOf("com.android.chrome", "com.microsoft.emmx", "org.mozilla.firefox", "com.quark.browser", "mark.via", "com.brave.browser", "com.UCMobile")
            "gallery" -> setOf("com.google.android.apps.photos", "com.simplemobiletools.gallery.pro", "org.fossify.gallery", "deckers.thibault.aves")
            "file_manager" -> setOf("bin.mt.plus", "com.google.android.apps.nbu.files", "pl.solidexplorer2", "ru.zdevs.zarchiver", "com.mixplorer")
            "calendar" -> setOf("com.google.android.calendar", "org.fossify.calendar", "com.microsoft.office.outlook")
            else -> return true
        }
        return candidates.any { it != targetPkg && it in enabledPkgs }
    }

    fun scanDevice(
        context: Context,
        root: RootFreezerController,
        allowCloud: Boolean = false,
        forceCloudRefresh: Boolean = false,
    ): ScanResult {
        val rom = detectRom(root)
        val (doc, sourceLabel) = loadRulesJson(context, allowCloud = allowCloud, forceCloudRefresh = forceCloudRefresh)
        val rulesVersion = doc.optString("version", "2026.12.29")

        val redline = HashSet<String>(RootFreezerController.CORE_SYSTEM_BLOCKLIST).apply {
            addAll(HARD_REDLINE_PACKAGES)
        }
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
        val enabledPkgs = detectEnabledPackages(pm)
        val installed = runCatching { pm.getInstalledApplications(PackageManager.MATCH_DISABLED_COMPONENTS) }
            .getOrDefault(emptyList())

        val matched = ArrayList<DebloatEntry>()
        val unknownSys = ArrayList<String>()

        for (info in installed) {
            val pkg = info.packageName
            if (pkg in redline || isHardProtectedDebloatPackage(pkg) || RootFreezerController.isCoreProtected(pkg)) continue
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
                    alt == "browser" && !hasAlternativeFor("browser", pkg, enabledPkgs) -> "未检测到替代浏览器，已锁定防误删"
                    alt == "gallery" && !hasAlternativeFor("gallery", pkg, enabledPkgs) -> "未检测到替代相册，已锁定防误删"
                    alt == "file_manager" && !hasAlternativeFor("file_manager", pkg, enabledPkgs) -> "未检测到替代文件管理器，已锁定防误删"
                    alt == "calendar" && !hasAlternativeFor("calendar", pkg, enabledPkgs) -> "未检测到替代日历，已锁定防误删"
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

    internal fun buildPostFsDataScript(disableVendorFreezer: Boolean, romKey: String): String {
        val vendorTweakBlock = if (!disableVendorFreezer) {
            "# Vendor freezer tweak disabled"
        } else {
            when (romKey) {
                "hyperos" -> """
                    if command -v resetprop >/dev/null 2>&1; then
                      resetprop -n persist.sys.powmillet.enable false 2>/dev/null
                      resetprop -n persist.sys.millet.handshake true 2>/dev/null
                    fi
                """.trimIndent()
                "coloros" -> """
                    if command -v resetprop >/dev/null 2>&1; then
                      resetprop -n persist.sys.hans.enable false 2>/dev/null
                    fi
                """.trimIndent()
                "originos" -> """
                    if command -v resetprop >/dev/null 2>&1; then
                      resetprop -n persist.sys.pem.freezer.enable false 2>/dev/null
                    fi
                """.trimIndent()
                else -> "# Handled via cached_apps_freezer in service.sh"
            }
        }
        return """
            #!/system/bin/sh
            # 3-Bootloop Auto-Rollback Watchdog + optional memory-only vendor freezer tweak.
            export PATH="/data/adb/ksu/bin:/data/adb/ap/bin:/data/adb/magisk:/sbin:/system/bin:/vendor/bin:${'$'}{PATH}"
            MODDIR=${'$'}{0%/*}
            GUARD_DIR=/data/adb/freezerx
            COUNT_FILE="${'$'}GUARD_DIR/.debloat_boot_count"
            mkdir -p "${'$'}GUARD_DIR"

            if [ -f "${'$'}MODDIR/disable" ] || [ -f "${'$'}GUARD_DIR/.debloat_rolled_back" ]; then
              exit 0
            fi

            CNT=0
            [ -f "${'$'}COUNT_FILE" ] && CNT=$(cat "${'$'}COUNT_FILE" 2>/dev/null | tr -dc '0-9')
            [ -z "${'$'}CNT" ] && CNT=0
            CNT=$((CNT + 1))
            echo "${'$'}CNT" > "${'$'}COUNT_FILE"
            sync 2>/dev/null || true

            if [ "${'$'}CNT" -ge 3 ]; then
              # 2 consecutive boots failed to complete -> auto-disable this module & restore pm-disabled packages!
              touch "${'$'}MODDIR/disable"
              rm -rf "${'$'}MODDIR/system"
              echo "0" > "${'$'}COUNT_FILE"
              date > "${'$'}GUARD_DIR/.debloat_rolled_back" 2>/dev/null || touch "${'$'}GUARD_DIR/.debloat_rolled_back"
              sync 2>/dev/null || true
              (
                WAITED=0
                while [ "$(getprop sys.boot_completed 2>/dev/null)" != "1" ] && [ "${'$'}WAITED" -lt 180 ]; do
                  sleep 2
                  WAITED=$((WAITED + 2))
                done
                if [ -f "${'$'}GUARD_DIR/debloat_pkgs.txt" ]; then
                  while IFS= read -r pkg; do
                    [ -z "${'$'}pkg" ] && continue
                    pm enable "${'$'}pkg" >/dev/null 2>&1 || true
                  done < "${'$'}GUARD_DIR/debloat_pkgs.txt"
                  rm -f "${'$'}GUARD_DIR/debloat_pkgs.txt"
                fi
                settings put global cached_apps_freezer default >/dev/null 2>&1 || true
              ) >/dev/null 2>&1 &
              exit 0
            fi

            $vendorTweakBlock
            exit 0
        """.trimIndent() + "\n"
    }

    internal fun buildServiceScript(disableVendorFreezer: Boolean = false): String {
        val freezerSettingsLine = if (disableVendorFreezer) {
            "settings put global cached_apps_freezer disabled >/dev/null 2>&1 || true"
        } else {
            "settings put global cached_apps_freezer default >/dev/null 2>&1 || true"
        }
        return """
        #!/system/bin/sh
        export PATH="/data/adb/ksu/bin:/data/adb/ap/bin:/data/adb/magisk:/sbin:/system/bin:/system/xbin:/vendor/bin:${'$'}{PATH}"
        MODDIR=${'$'}{0%/*}
        GUARD_DIR=/data/adb/freezerx

        # Never run or clear rollback notice if module was disabled/rolled back in post-fs-data.
        if [ -f "${'$'}MODDIR/disable" ] || [ -f "${'$'}GUARD_DIR/.debloat_rolled_back" ]; then
          exit 0
        fi

        WAITED=0
        while [ "$(getprop sys.boot_completed 2>/dev/null)" != "1" ] && [ "${'$'}WAITED" -lt 120 ]; do
          sleep 2
          WAITED=$((WAITED + 2))
        done

        # CRITICAL: Do NOT reset watchdog counter if boot did not actually complete!
        if [ "$(getprop sys.boot_completed 2>/dev/null)" != "1" ]; then
          exit 0
        fi

        # Boot succeeded cleanly -> reset bootloop watchdog counter (leave .debloat_rolled_back to App UI).
        mkdir -p "${'$'}GUARD_DIR"
        echo "0" > "${'$'}GUARD_DIR/.debloat_boot_count"
        sync 2>/dev/null || true

        $freezerSettingsLine

        # Apply live list stored in /data/adb/freezerx/debloat_pkgs.txt (best-effort)
        if [ -f "${'$'}GUARD_DIR/debloat_pkgs.txt" ]; then
          while IFS= read -r pkg; do
            [ -z "${'$'}pkg" ] && continue
            pm disable-user --user 0 "${'$'}pkg" >/dev/null 2>&1 || true
          done < "${'$'}GUARD_DIR/debloat_pkgs.txt"
        fi
    """.trimIndent() + "\n"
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
        val prevSelection = getSavedSelection(context).filter { VALID_PKG_REGEX.matches(it) }.toSet()
        val safeItems = selectedItems.filter {
            it.lockedReason == null &&
                VALID_PKG_REGEX.matches(it.packageName) &&
                !isHardProtectedDebloatPackage(it.packageName) &&
                !RootFreezerController.isCoreProtected(it.packageName)
        }
        val nextSelection = safeItems.map { it.packageName }.toSet()
        saveSelection(context, nextSelection, disableVendorFreezer)

        val overlayPaths = safeItems.mapNotNull { it.overlayTargetDir }.filter { isSafeOverlayPath(it) }.distinct().sorted()
        val disablePkgs = safeItems.map { it.packageName }.distinct().sorted()
        val removedPkgs = (prevSelection - nextSelection).sorted()
        if (overlayPaths.isEmpty() && disablePkgs.isEmpty() && !disableVendorFreezer && removedPkgs.isEmpty()) {
            error("请至少勾选 1 项精简内容或关闭厂商自带墓碑")
        }

        // Check if base module `freezerx_debloat` is ALREADY installed so we can hot-sync live
        // without re-flashing the module zip!
        val modAlreadyInstalled = root.runRootCommand(
            "[ -f /data/adb/modules/freezerx_debloat/module.prop ] && [ ! -f /data/adb/modules/freezerx_debloat/remove ] && echo 1 || echo 0",
        ).trim() == "1"

        val postFsDataSh = buildPostFsDataScript(disableVendorFreezer, rom.key)
        val pkgListStr = disablePkgs.joinToString("\n")
        val serviceSh = buildServiceScript(disableVendorFreezer)

        // Always persist live package list for instant sync & boot consistency
        val tmpPkgList = File(context.cacheDir, "debloat_pkgs.txt").apply { writeText(pkgListStr + "\n") }
        val livePmCmds = buildString {
            for (pkg in disablePkgs) {
                appendLine("if pm disable-user --user 0 '$pkg' >/dev/null 2>&1; then am force-stop '$pkg' >/dev/null 2>&1 || true; LIVE_OK=$((LIVE_OK + 1)); fi")
            }
            for (pkg in removedPkgs) {
                appendLine("if pm enable '$pkg' >/dev/null 2>&1; then LIVE_RESTORED=$((LIVE_RESTORED + 1)); fi")
            }
        }

        if (modAlreadyInstalled) {
            // LIVE HOT-SYNC PATH: update /data/adb/modules/freezerx_debloat in place — ZERO re-flashing!
            val stageDir = File(context.cacheDir, "freezerx_debloat_live").apply {
                deleteRecursively()
                mkdirs()
            }
            File(stageDir, "post-fs-data.sh").writeText(postFsDataSh)
            File(stageDir, "service.sh").writeText(serviceSh)
            for (rp in overlayPaths) {
                val f = File(stageDir, "${rp.removePrefix("/")}/.replace")
                f.parentFile?.mkdirs()
                f.writeText("")
            }
            val liveScript = """
                DST=/data/adb/modules/freezerx_debloat
                STAGE='${stageDir.absolutePath}'
                mkdir -p /data/adb/freezerx "${'$'}DST"
                rm -f "${'$'}DST/disable" "${'$'}DST/remove" /data/adb/freezerx/.debloat_rolled_back
                cp -f '${tmpPkgList.absolutePath}' /data/adb/freezerx/debloat_pkgs.txt
                rm -rf "${'$'}DST/system"
                if [ -d "${'$'}STAGE/system" ]; then
                  cp -af "${'$'}STAGE/system" "${'$'}DST/system"
                  chown -R 0:0 "${'$'}DST/system" 2>/dev/null || true
                  find "${'$'}DST/system" -type d -exec chmod 0755 {} + 2>/dev/null || true
                  find "${'$'}DST/system" -type f -exec chmod 0644 {} + 2>/dev/null || true
                  for rep in $(find "${'$'}DST/system" -name '.replace' 2>/dev/null); do
                    rdir=$(dirname "${'$'}rep")
                    (setfattr -n trusted.overlay.opaque -v y "${'$'}rdir" 2>/dev/null || true)
                  done
                  (chcon -R u:object_r:system_file:s0 "${'$'}DST/system" 2>/dev/null || true)
                fi
                cp -f "${'$'}STAGE/post-fs-data.sh" "${'$'}DST/post-fs-data.sh"
                cp -f "${'$'}STAGE/service.sh" "${'$'}DST/service.sh"
                chown 0:0 "${'$'}DST/post-fs-data.sh" "${'$'}DST/service.sh" 2>/dev/null || true
                chmod 0755 "${'$'}DST/post-fs-data.sh" "${'$'}DST/service.sh"
                (chcon u:object_r:adb_data_file:s0 "${'$'}DST/post-fs-data.sh" "${'$'}DST/service.sh" 2>/dev/null || true)
                echo "0" > /data/adb/freezerx/.debloat_boot_count
                sync 2>/dev/null || true
                LIVE_OK=0
                LIVE_RESTORED=0
                $livePmCmds
                echo "HOTSYNC:${'$'}LIVE_OK:${'$'}LIVE_RESTORED"
            """.trimIndent()
            val out = root.runRootCommand(liveScript)
            stageDir.deleteRecursively()
            tmpPkgList.delete()
            val line = out.lineSequence().lastOrNull { it.startsWith("HOTSYNC:") }
                ?: error("实时同步失败：$out")
            val parts = line.split(':')
            val liveOk = parts.getOrNull(1)?.toIntOrNull() ?: 0
            val liveRestored = parts.getOrNull(2)?.toIntOrNull() ?: 0
            return@runCatching when {
                liveOk > 0 || liveRestored > 0 ->
                    "已实时热同步（无需重刷模块）：即时停用 $liveOk 项 / 恢复 $liveRestored 项，已同步写入 ${overlayPaths.size} 项 Overlay 屏蔽"
                else ->
                    "已实时更新模块清单（无需重刷模块，共 ${overlayPaths.size} 项 Overlay 屏蔽），重启后全量生效"
            }
        }

        // FIRST-TIME INSTALL PATH: build & install `freezerx_debloat` base module once
        val moduleProp = """
            id=freezerx_debloat
            name=FreezerX ROM Debloat & Guard
            version=2.1.0
            versionCode=210
            author=yunyu614
            description=Systemless ROM debloat (${safeItems.size} items) + anti-conflict vendor freezer tweak with 3-bootloop auto-rollback watchdog.
        """.trimIndent() + "\n"

        val replaceBlock = overlayPaths.joinToString("\n")
        val customizeSh = """
            #!/system/bin/sh
            SKIPUNZIP=0
            SKIPMOUNT=0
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
            mkdir -p /data/adb/freezerx
            cp -f '${tmpPkgList.absolutePath}' /data/adb/freezerx/debloat_pkgs.txt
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
              rm -rf "${'$'}DST" /data/adb/modules_update/freezerx_debloat && mkdir -p "${'$'}DST" && cp -af "${'$'}STAGE/." "${'$'}DST/" &&
                chown -R 0:0 "${'$'}DST" 2>/dev/null || true
                chmod 0755 "${'$'}DST" "${'$'}DST/post-fs-data.sh" "${'$'}DST/service.sh" "${'$'}DST/customize.sh" &&
                chmod 0644 "${'$'}DST/module.prop" &&
                (chcon -R u:object_r:adb_data_file:s0 "${'$'}DST" 2>/dev/null || true) &&
                if [ -d "${'$'}DST/system" ]; then
                  find "${'$'}DST/system" -type d -exec chmod 0755 {} + 2>/dev/null || true
                  find "${'$'}DST/system" -type f -exec chmod 0644 {} + 2>/dev/null || true
                  for rep in $(find "${'$'}DST/system" -name '.replace' 2>/dev/null); do
                    rdir=$(dirname "${'$'}rep")
                    (setfattr -n trusted.overlay.opaque -v y "${'$'}rdir" 2>/dev/null || true)
                  done
                  (chcon -R u:object_r:system_file:s0 "${'$'}DST/system" 2>/dev/null || true)
                fi &&
                INSTALLED="Direct"
            fi

            rm -f "${'$'}ZIP" /data/adb/freezerx/.debloat_rolled_back
            echo "0" > /data/adb/freezerx/.debloat_boot_count
            sync 2>/dev/null || true
            LIVE_OK=0
            LIVE_RESTORED=0
            $livePmCmds
            [ -n "${'$'}INSTALLED" ] && echo "OK:${'$'}INSTALLED:${'$'}LIVE_OK"
        """.trimIndent()

        val out = root.runRootCommand(installScript)
        stageDir.deleteRecursively()
        tmpZip.delete()
        tmpPkgList.delete()
        if (out.isBlank()) error("Root 权限未就绪")
        val okLine = out.lineSequence().lastOrNull { it.startsWith("OK:") }
            ?: error("刷入失败：$out")
        val parts = okLine.split(':')
        val mode = parts.getOrNull(1).orEmpty()
        val liveOk = parts.getOrNull(2)?.toIntOrNull() ?: 0
        "已通过 $mode 首次安装底座模块 freezerx_debloat（${overlayPaths.size} 项屏蔽，即时生效 $liveOk 项，含 3 次防卡米自动回滚）；后续增减应用无需再刷模块！"
    }

    /** Completely removes `freezerx_debloat` and re-enables any pm-disabled packages. */
    fun restoreAllDebloat(context: Context, root: RootFreezerController): Result<String> = runCatching {
        val prevPkgs = getSavedSelection(context).filter { VALID_PKG_REGEX.matches(it) }
        val reenableLines = prevPkgs.joinToString("\n") { pkg ->
            "pm enable '$pkg' >/dev/null 2>&1 || true"
        }
        val out = root.runRootCommand(
            """
            if [ -f /data/adb/freezerx/debloat_pkgs.txt ]; then
              while IFS= read -r pkg; do
                [ -z "${'$'}pkg" ] && continue
                pm enable "${'$'}pkg" >/dev/null 2>&1 || true
              done < /data/adb/freezerx/debloat_pkgs.txt
            fi
            $reenableLines
            settings put global cached_apps_freezer default >/dev/null 2>&1 || true
            rm -rf /data/adb/modules/freezerx_debloat /data/adb/modules_update/freezerx_debloat /data/adb/freezerx/debloat_pkgs.txt /data/adb/freezerx/.debloat_boot_count /data/adb/freezerx/.debloat_rolled_back
            sync 2>/dev/null || true
            echo OK
            """.trimIndent(),
        )
        if (!out.lineSequence().any { it.trim() == "OK" }) {
            error("恢复失败，Root 命令未返回成功：$out")
        }
        saveSelection(context, emptySet(), false)
        "已移除 freezerx_debloat 模块并恢复所有已禁用系统应用，重启后完全恢复原厂状态"
    }

    /** Manually triggered anonymous upload of unknown system packages to improve cloud rules. */
    fun reportUnknownPackages(rom: RomIdentity, unknownPackages: List<String>): Result<String> = runCatching {
        if (unknownPackages.isEmpty()) error("当前设备没有未收录的系统预装包")
        val payload = JSONObject().apply {
            put("romKey", rom.key)
            put("romName", rom.displayName)
            put("romVersion", rom.versionDetail.take(64))
            put("androidApi", Build.VERSION.SDK_INT)
            put("packages", JSONArray(unknownPackages.filter { VALID_PKG_REGEX.matches(it) }.take(100)))
        }
        val conn = (URL(REPORT_API_URL).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 8_000
            readTimeout = 8_000
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            setRequestProperty("User-Agent", "FreezerX-Debloat/2.1.0-beta.4")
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
