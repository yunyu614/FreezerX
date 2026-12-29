package dev.freezerx.engine

import dev.freezerx.common.config.AppRule
import dev.freezerx.common.config.AutoStartPolicy
import dev.freezerx.common.config.ModuleConfig
import dev.freezerx.common.config.WakePolicy
import dev.freezerx.common.log.ModuleLogger
import dev.freezerx.common.runtime.EngineState
import dev.freezerx.common.runtime.KernelChannelStatus
import dev.freezerx.common.runtime.RuntimeSnapshot

/**
 * The freeze engine: decides when each app is frozen and thawed and carries it out.
 *
 * Design rules:
 *  - No Android, Xposed or kernel dependency. Everything the engine needs arrives through its
 *    constructor ports, so behaviour is fully testable on a desktop JVM.
 *  - All public methods are synchronized on the engine. Hook callbacks arrive on arbitrary
 *    system_server threads and delayed tasks on the engine's runner thread; the lock keeps the
 *    per-app state consistent. No method blocks, sleeps or calls out to slow code while holding
 *    the lock, apart from the executor calls, which are quick kernel operations.
 *  - An app is all processes of one uid, so multi-process apps are frozen and thawed together
 *    and work profiles are kept apart by the uid's user id.
 *
 * Callers must not call back into the engine from [EngineListener] callbacks on the same thread
 * while... in fact re-entrant calls are safe because the lock is reentrant, but listeners should
 * stay cheap.
 */
class FreezerEngine(
    @Volatile
    private var executor: FreezerExecutor,
    private val clock: EngineClock,
    private val runner: TaskRunner,
    private val listener: EngineListener,
    private val probe: ProcessProbe,
    private val log: ModuleLogger,
    config: ModuleConfig,
) {
    private val records = LinkedHashMap<Int, AppRecord>()
    private val pidToUid = HashMap<Int, Int>()
    private val plans = HashMap<Int, Cancellable>()

    @Volatile
    private var config: ModuleConfig = config.sanitized().config

    @Volatile
    var screenOn: Boolean = true
        private set

    @Volatile
    var foregroundPackage: String? = null
        private set

    val currentConfig: ModuleConfig get() = config

    /** Replaces the active freeze executor chain without requiring a reboot. */
    @Synchronized
    fun swapExecutor(newExecutor: FreezerExecutor) {
        executor = newExecutor
        log.info(TAG, "switched executor chain to ${newExecutor.name}")
        listener.onSnapshotInvalidated()
    }

    // ---- configuration ---------------------------------------------------------------------------------

    /** Replaces the configuration. Apps are re-evaluated immediately; turning the module off thaws everything. */
    @Synchronized
    fun applyConfig(newConfig: ModuleConfig) {
        val sanitized = newConfig.sanitized()
        for (fix in sanitized.correctedFields) log.warn(TAG, "config value out of range, reset: $fix")
        config = sanitized.config
        val reason = if (config.global.masterEnabled) ThawReason.CONSISTENCY else ThawReason.MASTER_OFF
        for (record in records.values.toList()) {
            if (!config.global.masterEnabled || !config.isUserEnabled(record.userId)) {
                if (record.state == EngineState.FROZEN || record.state == EngineState.TEMP_THAWED) {
                    transition(record, EngineState.ACTIVE, "module disabled", reason)
                }
            } else {
                reevaluate(record, "config changed")
            }
        }
        listener.onSnapshotInvalidated()
    }

    // ---- process lifecycle --------------------------------------------------------------------------------

    @Synchronized
    fun onProcessStarted(uid: Int, packageName: String, pid: Int) {
        if (pid <= 0 || !isManaged(uid)) return
        val record = records.getOrPut(uid) { AppRecord(uid, packageName) }
        record.processes[pid] = false
        pidToUid[pid] = uid
        // A process that just started is running, so the app is no longer fully frozen.
        if (record.state == EngineState.FROZEN || record.state == EngineState.TEMP_THAWED) {
            transition(record, EngineState.ACTIVE, "process ${pid} started", ThawReason.CONSISTENCY)
            record.lastBackgroundAt = clock.now()
            schedule(record, "process started")
        }
    }

    @Synchronized
    fun onProcessDied(pid: Int) {
        val uid = pidToUid.remove(pid) ?: return
        val record = records[uid] ?: return
        record.processes.remove(pid)
        if (record.livePids.isEmpty()) {
            plans.remove(uid)?.cancel()
            records.remove(uid)
            listener.onSnapshotInvalidated()
        }
    }

    // ---- foreground and screen -------------------------------------------------------------------------------

    @Synchronized
    fun onForeground(uid: Int, packageName: String) {
        foregroundPackage = packageName
        if (!isManaged(uid)) return
        transition(records.getOrPut(uid) { AppRecord(uid, packageName) }, EngineState.ACTIVE, "foreground", ThawReason.FOREGROUND)
    }

    @Synchronized
    fun onBackground(uid: Int, packageName: String) {
        if (!isManaged(uid)) return
        val record = records.getOrPut(uid) { AppRecord(uid, packageName) }
        record.lastBackgroundAt = clock.now()
        record.consecutiveFailures = 0
        record.gaveUp = false
        schedule(record, "background")
    }

    /** With the screen off, pending freezes use the shorter delay. */
    @Synchronized
    fun onScreenOff() {
        screenOn = false
        for (record in records.values.toList()) {
            if (record.state == EngineState.PENDING_FREEZE) schedule(record, "screen off")
        }
    }

    @Synchronized
    fun onScreenOn() {
        screenOn = true
        listener.onSnapshotInvalidated()
    }

    // ---- exemptions ------------------------------------------------------------------------------------------

    /** Replaces what is known about an app; the engine re-decides whether it must stay unfrozen. */
    @Synchronized
    fun updateSignals(uid: Int, packageName: String, signals: AppSignals) {
        if (!isManaged(uid)) return
        val record = records.getOrPut(uid) { AppRecord(uid, packageName) }
        record.signals = signals
        reevaluate(record, "signals changed")
    }

    private fun reevaluate(record: AppRecord, cause: String) {
        val exemptions = refreshExemptions(record)
        if (exemptions.isEmpty()) {
            // Also resumes apps that waited in ACTIVE because they were disabled or not managed.
            if (record.state == EngineState.EXEMPTED || (record.state == EngineState.ACTIVE && record.lastBackgroundAt != null)) {
                schedule(record, cause)
            }
            return
        }
        // Exemptions only matter in the background; a foreground app is never frozen anyway.
        if (record.lastBackgroundAt == null) {
            if (record.state == EngineState.EXEMPTED) transition(record, EngineState.ACTIVE, cause, ThawReason.EXEMPTION)
            return
        }
        if (record.state != EngineState.EXEMPTED) transition(record, EngineState.EXEMPTED, cause, ThawReason.EXEMPTION)
    }

    /** Recomputes the exemption set from the current signals and rule. Returns the new set. */
    private fun refreshExemptions(record: AppRecord): Set<Exemption> {
        record.exemptions = ExemptionArbiter.decide(record.signals, rule(record))
        return record.exemptions
    }

    // ---- wake-ups and starts ---------------------------------------------------------------------------------------

    /** The system or another app is about to call into a frozen app. */
    @Synchronized
    fun onWake(uid: Int, kind: WakeKind) {
        val record = records[uid] ?: return
        if (record.state != EngineState.FROZEN && record.state != EngineState.TEMP_THAWED) return
        val rule = config.ruleFor(record.packageName)
        if (kind.canBeIgnored && rule.wakePolicy == WakePolicy.KEEP_FROZEN) {
            log.debug(TAG, "${record.packageName}: ${kind} ignored (rule keeps it frozen)")
            listener.onEvent(EngineEvent.WakeIgnored(uid, kind, "wake policy"))
            return
        }
        val window = when (kind) {
            WakeKind.PUSH -> config.global.pushThawMs
            WakeKind.NETWORK -> config.global.networkThawMs
            else -> config.global.tempThawMs
        }
        if (transition(record, EngineState.TEMP_THAWED, "wake: $kind", ThawReason.WAKE)) {
            record.tempThawUntil = clock.now() + window
            plan(record, window) { evaluate(it) }
        }
    }

    /**
     * A frozen app is being started from the background. Returns false when the start should be
     * blocked, true when it may proceed.
     */
    @Synchronized
    fun onAutoStart(uid: Int): Boolean {
        val record = records[uid] ?: return true
        if (record.state != EngineState.FROZEN && record.state != EngineState.TEMP_THAWED) return true
        return when (config.ruleFor(record.packageName).autoStartPolicy) {
            AutoStartPolicy.ALLOW -> transition(record, EngineState.ACTIVE, "auto-start", ThawReason.AUTO_START)
            AutoStartPolicy.REFREEZE -> {
                onWake(uid, WakeKind.AUTO_START)
                true
            }
            AutoStartPolicy.BLOCK -> false
        }
    }

    // ---- user commands -------------------------------------------------------------------------------------------

    /** Thaws an app until its next background transition. Returns the resulting state. */
    @Synchronized
    fun requestThaw(uid: Int): EngineState? {
        val record = records[uid] ?: return null
        if (record.state == EngineState.FROZEN || record.state == EngineState.TEMP_THAWED) {
            transition(record, EngineState.ACTIVE, "user thaw", ThawReason.USER)
        }
        return record.state
    }

    /**
     * Freezes an app at once, ignoring the delay. Refused for apps in front or exempt, so the
     * test can never freeze an app the user is looking at. Returns the resulting state.
     */
    @Synchronized
    fun requestFreezeNow(uid: Int): EngineState? {
        val record = records[uid] ?: return null
        if (record.livePids.isEmpty() || record.lastBackgroundAt == null || record.exemptions.isNotEmpty()) return record.state
        record.consecutiveFailures = 0
        record.gaveUp = false
        transition(record, EngineState.PENDING_FREEZE, "user freeze request")
        transition(record, EngineState.FROZEN, "user freeze request")
        return record.state
    }

    // ---- queries -------------------------------------------------------------------------------------------------

    @Synchronized
    fun isFrozen(uid: Int): Boolean = records[uid]?.state == EngineState.FROZEN

    @Synchronized
    fun isFrozenOrThawing(uid: Int): Boolean =
        records[uid]?.state.let { it == EngineState.FROZEN || it == EngineState.TEMP_THAWED }

    @Synchronized
    fun stateOf(uid: Int): EngineState? = records[uid]?.state

    /** The uid an app has in the given Android user, if the engine is tracking it. */
    @Synchronized
    fun findUid(packageName: String, userId: Int): Int? =
        records.values.firstOrNull { it.packageName == packageName && it.userId == userId }?.uid

    /** Uids the engine currently tracks. */
    @Synchronized
    fun trackedUids(): Set<Int> = records.keys.toSet()

    /** The package name the engine knows an app by, or null when it is not tracked. */
    @Synchronized
    fun packageNameOf(uid: Int): String? = records[uid]?.packageName

    private fun ruleForRecord(record: AppRecord): AppRule {
        if (record.userId != 0) {
            val scopedKey = "${record.packageName}@${record.userId}"
            config.rules[scopedKey]?.let { return it }
        }
        return config.ruleFor(record.packageName)
    }

    /**
     * Whether the system's own cached-app freezer may freeze an app. False when the user
     * whitelisted it or an exemption keeps it running, so the two freezers never disagree.
     */
    @Synchronized
    fun isSystemFreezeAllowed(uid: Int): Boolean {
        val record = records[uid] ?: return true
        return record.state != EngineState.EXEMPTED && !ruleForRecord(record).exempt
    }

    @Synchronized
    fun snapshot(androidSdk: Int, kernel: KernelChannelStatus): RuntimeSnapshot = buildSnapshot(
        records = records.values.filter { it.livePids.isNotEmpty() },
        probe = probe,
        now = clock.now(),
        androidSdk = androidSdk,
        configuredMode = config.global.freezeMode,
        activeExecutor = executor.name,
        screenOn = screenOn,
        kernel = kernel,
        foregroundPackage = foregroundPackage,
    )

    // ---- internals --------------------------------------------------------------------------------------------------

    private fun isManaged(uid: Int): Boolean = uid >= AppRecord.FIRST_APPLICATION_UID

    private fun rule(record: AppRecord) = config.ruleFor(record.packageName)

    /** Cancels the pending timer for an app and invalidates any timer callback already in flight. */
    private fun cancelPlan(record: AppRecord) {
        plans.remove(record.uid)?.cancel()
        record.generation++
    }

    private fun plan(record: AppRecord, delayMs: Long, action: (AppRecord) -> Unit) {
        cancelPlan(record)
        val generation = record.generation
        plans[record.uid] = runner.postDelayed(delayMs.coerceAtLeast(0)) {
            synchronized(this) {
                // The app may have been forgotten, or the plan replaced, while we were waiting.
                if (records[record.uid] !== record || record.generation != generation) return@synchronized
                plans.remove(record.uid)
                action(record)
            }
        }
    }

    /** Asks the decision logic what, if anything, waits between the app and being frozen. */
    private fun schedule(record: AppRecord, cause: String) {
        cancelPlan(record)
        // Rules may have changed since the app was last looked at; decide on fresh exemptions.
        refreshExemptions(record)
        val now = clock.now()
        when (val block = FreezeDecision.blocking(record, config, rule(record), screenOn, now)) {
            null -> {
                // TEMP_THAWED goes straight back to FROZEN; its background delay already ran out.
                if (record.state != EngineState.TEMP_THAWED && record.state != EngineState.PENDING_FREEZE) {
                    transition(record, EngineState.PENDING_FREEZE, cause)
                }
                transition(record, EngineState.FROZEN, cause)
            }

            is Block.WaitFor -> {
                if (record.state != EngineState.PENDING_FREEZE) transition(record, EngineState.PENDING_FREEZE, cause)
                plan(record, block.untilMs - now) { evaluate(it) }
            }

            is Block.Hard -> when {
                block.reason.startsWith("exempt") -> transition(record, EngineState.EXEMPTED, cause, ThawReason.EXEMPTION)
                block.reason == "no live process" -> Unit
                else -> if (record.lastBackgroundAt == null || block.reason.startsWith("module disabled") || block.reason == "user not managed") {
                    transition(record, EngineState.ACTIVE, cause, ThawReason.DISABLED)
                }
            }
        }
    }

    /** Timer fired: freeze now, wait longer, or stop waiting because the situation changed. */
    private fun evaluate(record: AppRecord) {
        if (record.state != EngineState.PENDING_FREEZE && record.state != EngineState.TEMP_THAWED) return
        schedule(record, "timer")
    }

    private fun transition(record: AppRecord, to: EngineState, cause: String, reason: ThawReason = ThawReason.CONSISTENCY): Boolean {
        val from = record.state
        if (from == to && to != EngineState.PENDING_FREEZE && to != EngineState.TEMP_THAWED) return false
        if (!StateTable.allows(from, to)) {
            log.warn(TAG, "${record.packageName}: rejected ${from} -> $to ($cause)")
            return false
        }
        // Any transition invalidates the app's timer; callers that need a new one call plan().
        cancelPlan(record)
        when (to) {
            EngineState.ACTIVE -> {
                if (from == EngineState.FROZEN || from == EngineState.TEMP_THAWED) thawAll(record, reason)
                // A disabled or given-up app is still in the background; remembering that lets
                // freezing resume by itself once it is enabled again or goes to the back again.
                if (reason != ThawReason.DISABLED && reason != ThawReason.MASTER_OFF) record.lastBackgroundAt = null
                record.tempThawUntil = 0
                record.frozenSince = 0
            }

            EngineState.EXEMPTED -> {
                if (from == EngineState.FROZEN || from == EngineState.TEMP_THAWED) thawAll(record, ThawReason.EXEMPTION)
                record.tempThawUntil = 0
                record.frozenSince = 0
            }

            EngineState.FROZEN -> if (!freezeAll(record)) return false

            EngineState.TEMP_THAWED -> {
                thawAll(record, reason)
                record.frozenSince = 0
            }

            EngineState.PENDING_FREEZE -> record.tempThawUntil = 0
        }
        record.state = to
        record.lastTransitionAt = clock.now()
        log.info(TAG, "${record.packageName}: $from -> $to ($cause)")
        listener.onEvent(EngineEvent.StateChanged(record.uid, record.packageName, from, to, cause))
        listener.onSnapshotInvalidated()
        return true
    }

    /** Freezes every live process. On any failure the app is left fully thawed and reported. */
    private fun freezeAll(record: AppRecord): Boolean {
        val errors = LinkedHashMap<Int, String>()
        val frozen = ArrayList<Int>()
        for (pid in record.livePids) {
            val error = try {
                executor.freeze(pid, record.uid)
            } catch (t: Throwable) {
                "threw ${t.javaClass.simpleName}: ${t.message}"
            }
            if (error == null) {
                record.processes[pid] = true
                frozen += pid
            } else {
                errors[pid] = error
            }
        }
        if (errors.isEmpty()) {
            record.consecutiveFailures = 0
            record.gaveUp = false
            return true
        }
        for (pid in frozen) {
            executor.thaw(pid, record.uid, ThawReason.ROLLBACK)
            record.processes[pid] = false
        }
        record.consecutiveFailures++
        val willRetry = record.consecutiveFailures < config.global.maxFreezeAttempts
        log.warn(TAG, "${record.packageName}: freeze failed for ${errors.keys}${if (willRetry) "" else "; giving up until next background"}")
        listener.onEvent(EngineEvent.FreezeFailed(record.uid, record.packageName, errors, willRetry))
        if (willRetry) {
            plan(record, config.global.backgroundDelayMs) { evaluate(it) }
        } else {
            // Stop trying until the app's next background transition. lastBackgroundAt is kept so
            // the snapshot still shows the app as being in the background.
            record.gaveUp = true
            transition(record, EngineState.ACTIVE, "gave up after ${record.consecutiveFailures} failures", ThawReason.DISABLED)
        }
        return false
    }

    private fun thawAll(record: AppRecord, reason: ThawReason) {
        val failed = ArrayList<Int>()
        for ((pid, wasFrozen) in record.processes) {
            if (!wasFrozen) continue
            val thawed = try {
                executor.thaw(pid, record.uid, reason)
            } catch (t: Throwable) {
                false
            }
            record.processes[pid] = false
            if (!thawed) failed += pid
        }
        if (failed.isNotEmpty()) {
            log.warn(TAG, "${record.packageName}: thaw failed for $failed")
            listener.onEvent(EngineEvent.ThawFailed(record.uid, record.packageName, failed))
        }
    }
}

private const val TAG = "engine"
