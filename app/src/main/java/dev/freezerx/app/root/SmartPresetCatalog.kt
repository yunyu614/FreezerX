package dev.freezerx.app.root

import android.content.Context
import android.content.pm.PackageManager
import dev.freezerx.common.config.AppRule
import dev.freezerx.common.config.HostingProfile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Cloud-backed one-tap hosting preset with 3-tier fallback:
 *  1. Primary: https://freezerx.liancan.top/presets.json (Cloudflare Pages, direct in China)
 *  2. Mirror:  https://yunyu614.github.io/FreezerX/presets.json
 *  3. Local cache (SharedPreferences) -> built-in baseline catalog (offline safe).
 */
object SmartPresetCatalog {
    private const val PRIMARY_URL = "https://freezerx.liancan.top/presets.json"
    private const val MIRROR_URL = "https://yunyu614.github.io/FreezerX/presets.json"
    private const val PREF_NAME = "freezerx_preset_cache"
    private const val KEY_JSON = "cached_presets_json"

    val FREE_PACKAGES = setOf(
        "com.android.mms",
        "com.android.contacts",
        "com.unionpay.tsmservice",
        "li.songe.gkd",
        "org.frknkrc44.hma_oss",
        "bin.mt.termex",
        "bin.mt.plus",
        "com.omarea.vtools",
        "org.lsposed.manager",
        "com.lcstore.app",
        "com.tencent.wetype",
        "com.sohu.inputmethod.sogou",
        "com.sohu.inputmethod.sogouoem",
        "com.sohu.inputmethod.sogou.xiaomi",
        "com.baidu.input",
        "com.baidu.input_mi",
        "com.baidu.input_oppo",
        "com.baidu.input_vivo",
        "com.baidu.input_huawei",
        "com.iflytek.inputmethod",
        "com.iflytek.inputmethod.miui",
        "com.google.android.inputmethod.latin",
        "com.github.kr328.clash",
        "com.github.metacubex.clash.meta",
        "com.v2ray.ang",
        "io.nekohasekai.sfa",
        "io.nekohasekai.sagernet",
    )

    val SMART_PACKAGES = setOf(
        "com.eg.android.AlipayGphone",
        "com.autonavi.minimap",
        "com.baidu.BaiduMap",
        "com.sankuai.meituan",
        "com.sdu.didi.psnger",
        "com.tencent.wemeet.app",
        "com.tencent.androidqqmail",
        "com.tencent.mm",
        "com.tencent.mobileqq",
        "com.alibaba.android.rimet",
        "com.ss.android.lark",
        "com.tencent.wework",
    )

    val AGGRESSIVE_PACKAGES = setOf(
        "com.taobao.taobao",
        "com.xunmeng.pinduoduo",
        "com.jingdong.app.mall",
        "com.taobao.idlefish",
        "com.achievo.vipshop",
        "com.suning.mobile.ebuy",
        "com.ss.android.ugc.aweme",
        "com.smile.gifmaker",
        "com.xingin.xhs",
        "com.zhihu.android",
        "tv.danmaku.bili",
        "com.bilibili.app.in",
        "com.coolapk.market",
        "com.sina.weibo",
        "com.dragon.read",
        "com.phoenix.read",
        "com.qidian.QDReader",
        "com.baidu.netdisk",
        "com.xunlei.downloadprovider",
        "com.quark.browser",
        "com.UCMobile",
        "com.luna.music",
        "com.heytap.quicksearchbox",
        "com.heytap.market",
        "com.heytap.themestore",
        "com.heytap.browser",
        "com.heytap.speechassist",
        "com.oppo.store",
        "com.oplus.aimemory",
        "com.miui.themestore",
        "com.xiaomi.market",
        "com.android.browser",
    )

    data class PresetMatchSummary(
        val freeCount: Int,
        val smartCount: Int,
        val aggressiveCount: Int,
        val isolatedCount: Int = 0,
        val rules: Map<String, AppRule>,
        val sourceLabel: String = "内置基础库",
    ) {
        val totalMatched: Int get() = freeCount + smartCount + aggressiveCount + isolatedCount
    }

    private fun parseStringSet(arr: JSONArray?): Set<String> {
        if (arr == null) return emptySet()
        val out = HashSet<String>(arr.length())
        for (i in 0 until arr.length()) {
            val s = arr.optString(i, "").trim()
            if (s.isNotEmpty()) out += s
        }
        return out
    }

    private fun httpGet(url: String): String? {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 5_000
            readTimeout = 5_000
            setRequestProperty("Accept", "application/json")
            setRequestProperty("User-Agent", "FreezerX-Presets/2.0")
        }
        return try {
            if (conn.responseCode in 200..299) {
                conn.inputStream.bufferedReader().use { it.readText() }
            } else {
                null
            }
        } catch (_: Throwable) {
            null
        } finally {
            conn.disconnect()
        }
    }

    /**
     * Fetches the latest cloud preset JSON (with automatic mirror, local cache, and built-in fallback)
     * and matches it against installed packages on this device.
     */
    suspend fun fetchAndBuildForDevice(context: Context): PresetMatchSummary = withContext(Dispatchers.IO) {
        val prefs = context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val rawCloud = httpGet(PRIMARY_URL) ?: httpGet(MIRROR_URL)
        val parsedCloud = rawCloud?.let { runCatching { JSONObject(it) }.getOrNull() }
        val (jsonObj, sourcePrefix) = when {
            parsedCloud != null -> {
                prefs.edit().putString(KEY_JSON, rawCloud).apply()
                parsedCloud to "云端规则库"
            }
            else -> {
                val cached = prefs.getString(KEY_JSON, null)?.let { runCatching { JSONObject(it) }.getOrNull() }
                if (cached != null) cached to "本地缓存规则库" else null to "内置基础库"
            }
        }

        if (jsonObj != null) {
            val freeSet = parseStringSet(jsonObj.optJSONArray("free"))
            val smartSet = parseStringSet(jsonObj.optJSONArray("smart"))
            val aggSet = parseStringSet(jsonObj.optJSONArray("aggressive"))
            val isoSet = parseStringSet(jsonObj.optJSONArray("isolated"))
            val updatedAt = jsonObj.optString("updatedAt", "").trim()
            val label = if (updatedAt.isNotBlank()) "$sourcePrefix · $updatedAt" else sourcePrefix
            buildFromSets(context.packageManager, freeSet, smartSet, aggSet, isoSet, label)
        } else {
            buildFromSets(context.packageManager, FREE_PACKAGES, SMART_PACKAGES, AGGRESSIVE_PACKAGES, emptySet(), "内置基础库")
        }
    }

    fun buildForDevice(pm: PackageManager): PresetMatchSummary =
        buildFromSets(pm, FREE_PACKAGES, SMART_PACKAGES, AGGRESSIVE_PACKAGES, emptySet(), "内置基础库")

    private fun buildFromSets(
        pm: PackageManager,
        freeSet: Set<String>,
        smartSet: Set<String>,
        aggSet: Set<String>,
        isoSet: Set<String>,
        sourceLabel: String,
    ): PresetMatchSummary {
        val installed = runCatching { pm.getInstalledApplications(0) }.getOrDefault(emptyList())
            .mapTo(HashSet()) { it.packageName }
        val rules = LinkedHashMap<String, AppRule>()
        var free = 0
        var smart = 0
        var aggressive = 0
        var isolated = 0
        for (pkg in installed) {
            if (RootFreezerController.isCoreProtected(pkg)) continue
            when (pkg) {
                in freeSet -> {
                    rules[pkg] = HostingProfile.FREE.toAppRule(pkg)
                    free++
                }
                in smartSet -> {
                    rules[pkg] = HostingProfile.SMART.toAppRule(pkg)
                    smart++
                }
                in aggSet -> {
                    rules[pkg] = HostingProfile.AGGRESSIVE.toAppRule(pkg)
                    aggressive++
                }
                in isoSet -> {
                    rules[pkg] = HostingProfile.ISOLATED.toAppRule(pkg)
                    isolated++
                }
            }
        }
        return PresetMatchSummary(free, smart, aggressive, isolated, rules, sourceLabel)
    }
}
