package dev.freezerx.app.root

import android.content.pm.PackageManager
import dev.freezerx.common.config.AppRule
import dev.freezerx.common.config.HostingProfile

/**
 * Curated one-tap hosting preset distilled from anonymized real-user FreezerX cloud configurations
 * (ColorOS / HyperOS / OriginOS / AOSP).
 *
 * - FREE: system messaging/contacts, UnionPay TSM/NFC, IMEs, GKD/HMA/Scene/LSPosed/MT/VPN tools.
 * - SMART: payment, maps, ride-hailing, meetings, email (preserves push/navigation/calls).
 * - AGGRESSIVE: shopping, short video, feeds, cloud storage, OEM non-core bloatware (stores/themes/search).
 */
object SmartPresetCatalog {

    val FREE_PACKAGES = setOf(
        // System comms & NFC/TSM
        "com.android.mms",
        "com.android.contacts",
        "com.unionpay.tsmservice",
        // Popular geek & root/accessibility tools
        "li.songe.gkd",
        "org.frknkrc44.hma_oss",
        "bin.mt.termex",
        "bin.mt.plus",
        "com.omarea.vtools",
        "org.lsposed.manager",
        "com.lcstore.app",
        // Popular IMEs
        "com.tencent.wetype",
        "com.sohu.inputmethod.sogou",
        "com.sohu.inputmethod.sogouoem",
        "com.baidu.input",
        "com.iflytek.inputmethod",
        "com.google.android.inputmethod.latin",
        // Common VPN / proxy clients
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
        // E-commerce & second-hand
        "com.taobao.taobao",
        "com.xunmeng.pinduoduo",
        "com.jingdong.app.mall",
        "com.taobao.idlefish",
        "com.achievo.vipshop",
        "com.suning.mobile.ebuy",
        // Short video, feeds & reading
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
        // Cloud drives, downloaders & browsers
        "com.baidu.netdisk",
        "com.xunlei.downloadprovider",
        "com.quark.browser",
        "com.UCMobile",
        "com.luna.music",
        // Non-core OEM preinstalled stores, themes & quick search (ColorOS / HyperOS)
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
        val rules: Map<String, AppRule>,
    ) {
        val totalMatched: Int get() = freeCount + smartCount + aggressiveCount
    }

    /** Scans installed packages and computes the tailored recommended rule map for this device. */
    fun buildForDevice(pm: PackageManager): PresetMatchSummary {
        val installed = runCatching { pm.getInstalledApplications(0) }.getOrDefault(emptyList())
            .mapTo(HashSet()) { it.packageName }
        val rules = LinkedHashMap<String, AppRule>()
        var free = 0
        var smart = 0
        var aggressive = 0
        for (pkg in installed) {
            when (pkg) {
                in FREE_PACKAGES -> {
                    rules[pkg] = HostingProfile.FREE.toAppRule(pkg)
                    free++
                }
                in SMART_PACKAGES -> {
                    rules[pkg] = HostingProfile.SMART.toAppRule(pkg)
                    smart++
                }
                in AGGRESSIVE_PACKAGES -> {
                    rules[pkg] = HostingProfile.AGGRESSIVE.toAppRule(pkg)
                    aggressive++
                }
            }
        }
        return PresetMatchSummary(free, smart, aggressive, rules)
    }
}
