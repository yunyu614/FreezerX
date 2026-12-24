package dev.freezerx.common.config

import dev.freezerx.common.log.LogLevel
import kotlinx.serialization.Serializable

/** How processes are frozen. The engine tries executors in order until one succeeds. */
enum class FreezeMode {
    /** Prefer the system's own cached-app freezer, then the process API, then the cgroup file. */
    AUTO,

    /** Route through the framework's CachedAppOptimizer so its bookkeeping stays consistent. */
    CACHED_APP_OPTIMIZER,

    /** Call the process freeze API directly; works even when the ROM disables the system freezer. */
    PROCESS_API,

    /** Write cgroup v2 cgroup.freeze files directly. */
    CGROUP_V2,
}

/** What to do when the system or another app calls into a frozen app. */
enum class WakePolicy {
    /** Thaw it for [GlobalConfig.tempThawMs], then freeze again. */
    TEMP_THAW,

    /** Leave it frozen; only chosen deliberately by the user. */
    KEEP_FROZEN,
}

/** What to do when a frozen app is started from the background (service, receiver, job). */
enum class AutoStartPolicy {
    /** Let it start and stay running until it goes to the background again. */
    ALLOW,

    /** Let it start, then freeze it again shortly after. */
    REFREEZE,

    /** Block the start while the app is frozen. */
    BLOCK,
}

/** Settings that apply to every app. Values are validated by [validate]. */
@Serializable
data class GlobalConfig(
    val masterEnabled: Boolean = true,
    val freezeMode: FreezeMode = FreezeMode.AUTO,
    /** Quiet time after an app leaves the foreground before it is frozen. */
    val backgroundDelayMs: Long = 3_000,
    /** Shorter quiet time used while the screen is off. */
    val screenOffDelayMs: Long = 1_000,
    /** How long a wake-up keeps an app running before it is frozen again. */
    val tempThawMs: Long = 3_000,
    /** Thaw window used for push-style notifications. */
    val pushThawMs: Long = 15_000,
    /** Thaw window used for detected network activity. */
    val networkThawMs: Long = 8_000,
    /** Give up on an app after this many consecutive freeze failures until its next background transition. */
    val maxFreezeAttempts: Int = 3,
    /** Also freeze the binder interface of frozen processes. Safer for the system, riskier for the app. */
    val binderFreeze: Boolean = false,
    /** Suppress ANR reports raised against apps this module froze. */
    val filterAnr: Boolean = true,
    val logLevel: LogLevel = LogLevel.INFO,
    /** Android user ids (0 = owner) whose apps are managed. */
    val enabledUsers: Set<Int> = setOf(0),
) {
    fun validate(): List<String> {
        val problems = ArrayList<String>()
        if (backgroundDelayMs !in 500..600_000) problems += "backgroundDelayMs must be 500..600000"
        if (screenOffDelayMs !in 500..600_000) problems += "screenOffDelayMs must be 500..600000"
        if (tempThawMs !in 500..600_000) problems += "tempThawMs must be 500..600000"
        if (pushThawMs !in 500..600_000) problems += "pushThawMs must be 500..600000"
        if (networkThawMs !in 500..600_000) problems += "networkThawMs must be 500..600000"
        if (maxFreezeAttempts !in 1..10) problems += "maxFreezeAttempts must be 1..10"
        if (enabledUsers.isEmpty()) problems += "enabledUsers must not be empty"
        return problems
    }
}

/** Per-app settings. Fields default to "use the sensible safe behaviour". */
@Serializable
data class AppRule(
    val packageName: String,
    /** Never freeze this app. */
    val exempt: Boolean = false,
    /** Keep the app running while it plays audio. */
    val audioExempt: Boolean = true,
    /** Keep the app running while it shows an ongoing notification. */
    val ongoingNotificationExempt: Boolean = true,
    /** Keep the app running while it transfers data. */
    val networkActiveExempt: Boolean = false,
    /** Keep the app running while it has a foreground service. */
    val foregroundServiceExempt: Boolean = true,
    val wakePolicy: WakePolicy = WakePolicy.TEMP_THAW,
    val autoStartPolicy: AutoStartPolicy = AutoStartPolicy.REFREEZE,
    /** Use the shorter screen-off delay for this app. */
    val screenOffFastFreeze: Boolean = true,
) {
    /** Maps fine-grained rule flags to one of the four intuitive hosting profiles. */
    fun toHostingProfile(): HostingProfile = when {
        exempt -> HostingProfile.FREE
        autoStartPolicy == AutoStartPolicy.BLOCK && wakePolicy == WakePolicy.KEEP_FROZEN -> HostingProfile.ISOLATED
        !audioExempt && !ongoingNotificationExempt && !foregroundServiceExempt -> HostingProfile.AGGRESSIVE
        else -> HostingProfile.SMART
    }
}

/** Four-tier original hosting profiles so users rarely need to touch low-level switches. */
enum class HostingProfile(val label: String, val summary: String) {
    FREE("自由运行", "完全不管控，适合微信与关键通信"),
    SMART("智能托管", "退后台自动省电，听歌/下载/导航不打断"),
    AGGRESSIVE("强力省电", "退后台快速冻结，仅保留推送与前台点开"),
    ISOLATED("严格隔离", "彻底锁死，拦截后台自启与非同步唤醒");

    fun toAppRule(packageName: String): AppRule = when (this) {
        FREE -> AppRule(packageName = packageName, exempt = true)
        SMART -> AppRule(
            packageName = packageName,
            exempt = false,
            audioExempt = true,
            ongoingNotificationExempt = true,
            networkActiveExempt = true,
            foregroundServiceExempt = true,
            wakePolicy = WakePolicy.TEMP_THAW,
            autoStartPolicy = AutoStartPolicy.REFREEZE,
            screenOffFastFreeze = true,
        )
        AGGRESSIVE -> AppRule(
            packageName = packageName,
            exempt = false,
            audioExempt = false,
            ongoingNotificationExempt = false,
            networkActiveExempt = false,
            foregroundServiceExempt = false,
            wakePolicy = WakePolicy.TEMP_THAW,
            autoStartPolicy = AutoStartPolicy.REFREEZE,
            screenOffFastFreeze = true,
        )
        ISOLATED -> AppRule(
            packageName = packageName,
            exempt = false,
            audioExempt = false,
            ongoingNotificationExempt = false,
            networkActiveExempt = false,
            foregroundServiceExempt = false,
            wakePolicy = WakePolicy.KEEP_FROZEN,
            autoStartPolicy = AutoStartPolicy.BLOCK,
            screenOffFastFreeze = true,
        )
    }
}

/** Global one-tap power presets for beginners. */
enum class GlobalPreset(val label: String, val subtitle: String) {
    BALANCED("均衡省电", "推荐日常使用，兼顾续航与流畅"),
    EXTREME("极致续航", "更短延迟，熄屏瞬间压平功耗"),
    MESSAGING("消息优先", "放宽推送与唤醒窗口，不漏通知");

    fun applyTo(current: GlobalConfig): GlobalConfig = when (this) {
        BALANCED -> current.copy(
            backgroundDelayMs = 3_000,
            screenOffDelayMs = 1_000,
            tempThawMs = 3_000,
            pushThawMs = 15_000,
            networkThawMs = 8_000,
        )
        EXTREME -> current.copy(
            backgroundDelayMs = 1_500,
            screenOffDelayMs = 500,
            tempThawMs = 2_000,
            pushThawMs = 10_000,
            networkThawMs = 5_000,
        )
        MESSAGING -> current.copy(
            backgroundDelayMs = 8_000,
            screenOffDelayMs = 3_000,
            tempThawMs = 6_000,
            pushThawMs = 25_000,
            networkThawMs = 12_000,
        )
    }
}
