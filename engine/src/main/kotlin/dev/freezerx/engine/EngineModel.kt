package dev.freezerx.engine

import dev.freezerx.common.config.FreezeMode
import dev.freezerx.common.log.ModuleLogger
import dev.freezerx.common.runtime.AppRuntime
import dev.freezerx.common.runtime.EngineState
import dev.freezerx.common.runtime.KernelChannelStatus
import dev.freezerx.common.runtime.ProcessInfo
import dev.freezerx.common.runtime.RuntimeSnapshot
import dev.freezerx.common.runtime.SnapshotStats

/** Time source, injectable so tests never wait. */
fun interface EngineClock {
    fun now(): Long
}

/** Delayed execution, injectable so tests never sleep. */
interface TaskRunner {
    fun postDelayed(delayMs: Long, task: () -> Unit): Cancellable
}

interface Cancellable {
    fun cancel()
}

/** Reads facts about processes that the engine cannot know without the OS. */
fun interface ProcessProbe {
    /** Resident set size in KiB, or -1 when unknown. */
    fun rssKb(pid: Int): Long

    /** Reads VmRSS from /proc, which is readable from system_server on Android 12+. */
    object Proc : ProcessProbe {
        override fun rssKb(pid: Int): Long = runCatching {
            java.io.File("/proc/$pid/status").useLines { lines ->
                lines.firstOrNull { it.startsWith("VmRSS:") }
                    ?.substringAfter("VmRSS:")?.trim()?.substringBefore(' ')?.toLongOrNull() ?: -1L
            }
        }.getOrDefault(-1L)
    }
}

/** Everything the engine reports, in call order. Implementations must not throw. */
interface EngineListener {
    fun onEvent(event: EngineEvent)

    /** The set of frozen apps changed; a fresh snapshot would look different. */
    fun onSnapshotInvalidated() {}
}

sealed interface EngineEvent {
    val uid: Int

    data class StateChanged(
        override val uid: Int,
        val packageName: String,
        val from: EngineState,
        val to: EngineState,
        val cause: String,
    ) : EngineEvent

    data class FreezeFailed(
        override val uid: Int,
        val packageName: String,
        /** pid → error, for the processes that could not be frozen. */
        val errors: Map<Int, String>,
        /** True when the engine will try again. */
        val willRetry: Boolean,
    ) : EngineEvent

    data class ThawFailed(override val uid: Int, val packageName: String, val pids: List<Int>) : EngineEvent

    /** A wake-up was not acted on, e.g. because the app's rule says to keep it frozen. */
    data class WakeIgnored(override val uid: Int, val kind: WakeKind, val why: String) : EngineEvent
}

/**
 * Which transitions between [EngineState] values are legal. Anything else is a bug in the
 * caller and is rejected (and logged) instead of silently applied.
 */
object StateTable {
    private val allowed: Set<Pair<EngineState, EngineState>> = hashSetOf(
        EngineState.ACTIVE to EngineState.PENDING_FREEZE,
        EngineState.ACTIVE to EngineState.EXEMPTED,
        EngineState.PENDING_FREEZE to EngineState.ACTIVE,
        EngineState.PENDING_FREEZE to EngineState.EXEMPTED,
        EngineState.PENDING_FREEZE to EngineState.FROZEN,
        EngineState.PENDING_FREEZE to EngineState.TEMP_THAWED,
        EngineState.EXEMPTED to EngineState.ACTIVE,
        EngineState.EXEMPTED to EngineState.PENDING_FREEZE,
        EngineState.EXEMPTED to EngineState.FROZEN,
        EngineState.FROZEN to EngineState.ACTIVE,
        EngineState.FROZEN to EngineState.EXEMPTED,
        EngineState.FROZEN to EngineState.TEMP_THAWED,
        EngineState.TEMP_THAWED to EngineState.ACTIVE,
        EngineState.TEMP_THAWED to EngineState.EXEMPTED,
        EngineState.TEMP_THAWED to EngineState.FROZEN,
    )

    fun allows(from: EngineState, to: EngineState): Boolean =
        (from == to && from in RE_ENTRY) || (from to to) in allowed

    // Re-entering PENDING_FREEZE or TEMP_THAWED re-arms the timer; it is always legal.
    private val RE_ENTRY = setOf(EngineState.PENDING_FREEZE, EngineState.TEMP_THAWED)
}

/**
 * Decides which exemptions apply to an app from its live signals and its rule.
 *
 * Engine-enforced exemptions always win. The others depend on the per-app switches, which
 * default to keeping the app running while it is doing something a user would notice.
 */
object ExemptionArbiter {
    fun decide(signals: AppSignals, rule: dev.freezerx.common.config.AppRule): Set<Exemption> {
        val result = LinkedHashSet<Exemption>()
        if (signals.self) result += Exemption.SELF
        if (signals.userDisabled) result += Exemption.USER_DISABLED
        if (signals.launcher) result += Exemption.LAUNCHER
        if (signals.inputMethod) result += Exemption.INPUT_METHOD
        if (signals.accessibility) result += Exemption.ACCESSIBILITY
        if (rule.exempt) result += Exemption.USER_RULE
        if (signals.visibleWindow) result += Exemption.VISIBLE_WINDOW
        if (rule.audioExempt && signals.playingAudio) result += Exemption.PLAYING_AUDIO
        if (rule.ongoingNotificationExempt && signals.ongoingNotification) result += Exemption.ONGOING_NOTIFICATION
        if (rule.networkActiveExempt && signals.networkActive) result += Exemption.NETWORK_ACTIVE
        if (rule.foregroundServiceExempt && signals.foregroundService) result += Exemption.FOREGROUND_SERVICE
        if (signals.pictureInPicture) result += Exemption.PICTURE_IN_PICTURE
        return result
    }
}

/** Mutable per-app record. Owned and mutated only by [FreezerEngine] under its lock. */
internal class AppRecord(val uid: Int, val packageName: String) {
    val userId: Int = uid / USER_ID_FACTOR
    val processes: LinkedHashMap<Int, Boolean> = LinkedHashMap() // pid → frozen by engine
    var signals: AppSignals = AppSignals()
    var exemptions: Set<Exemption> = emptySet()
    var state: EngineState = EngineState.ACTIVE
    var lastBackgroundAt: Long? = null
    var lastTransitionAt: Long = 0
    var frozenSince: Long = 0
    var tempThawUntil: Long = 0
    var consecutiveFailures: Int = 0
    var gaveUp: Boolean = false
    var generation: Int = 0

    val livePids: List<Int> get() = processes.keys.filter { it > 0 }

    companion object {
        /** Android allocates uids per user in blocks of 100000: uid = userId * 100000 + appId. */
        const val USER_ID_FACTOR = 100_000
        const val FIRST_APPLICATION_UID = 10_000
    }
}

internal sealed interface Block {
    val reason: String

    data class WaitFor(override val reason: String, val untilMs: Long) : Block
    data class Hard(override val reason: String) : Block
}

/** Pure decision logic: why an app cannot be frozen right now, or null when it can be. */
internal object FreezeDecision {
    fun blocking(
        record: AppRecord,
        config: dev.freezerx.common.config.ModuleConfig,
        rule: dev.freezerx.common.config.AppRule,
        screenOn: Boolean,
        now: Long,
    ): Block? {
        if (!config.global.masterEnabled) return Block.Hard("module disabled")
        if (!config.isUserEnabled(record.userId)) return Block.Hard("user not managed")
        if (record.gaveUp) return Block.Hard("gave up after repeated failures")
        if (record.exemptions.isNotEmpty()) return Block.Hard("exempt: ${record.exemptions}")
        val backgroundAt = record.lastBackgroundAt ?: return Block.Hard("not in background")
        if (record.livePids.isEmpty()) return Block.Hard("no live process")
        if (now < record.tempThawUntil) return Block.WaitFor("temporary thaw", record.tempThawUntil)
        val fast = !screenOn && rule.screenOffFastFreeze
        val delay = if (fast) config.global.screenOffDelayMs else config.global.backgroundDelayMs
        val freezeAt = backgroundAt + delay
        return if (now < freezeAt) Block.WaitFor("delay not elapsed", freezeAt) else null
    }
}

internal fun buildSnapshot(
    records: Collection<AppRecord>,
    probe: ProcessProbe,
    now: Long,
    androidSdk: Int,
    configuredMode: FreezeMode,
    activeExecutor: String,
    screenOn: Boolean,
    kernel: KernelChannelStatus,
    foregroundPackage: String? = null,
): RuntimeSnapshot {
    val apps = records.sortedWith(compareBy({ it.userId }, { it.packageName })).map { record ->
        AppRuntime(
            packageName = record.packageName,
            uid = record.uid,
            userId = record.userId,
            state = record.state,
            processes = record.processes.map { (pid, frozen) -> ProcessInfo(pid, frozen, probe.rssKb(pid)) },
            exemptions = record.exemptions.map { it.name },
            since = record.lastTransitionAt,
            frozenSince = record.frozenSince,
        )
    }
    return RuntimeSnapshot(
        generatedAt = now,
        androidSdk = androidSdk,
        configuredMode = configuredMode,
        activeExecutor = activeExecutor,
        screenOn = screenOn,
        kernel = kernel,
        apps = apps,
        stats = SnapshotStats(
            tracked = records.count { it.livePids.isNotEmpty() },
            frozen = records.count { it.state == EngineState.FROZEN },
            exempted = records.count { it.state == EngineState.EXEMPTED },
            pendingFreeze = records.count { it.state == EngineState.PENDING_FREEZE },
            tempThawed = records.count { it.state == EngineState.TEMP_THAWED },
        ),
        foregroundPackage = foregroundPackage,
    )
}
