package dev.freezerx.common.runtime

import dev.freezerx.common.config.FreezeMode
import kotlinx.serialization.Serializable

/**
 * The lifecycle of one app (all processes of one uid) as tracked by the engine.
 *
 *   ACTIVE ──goes to background──▶ PENDING_FREEZE ──delay elapsed──▶ FROZEN
 *      ▲                               │                              │
 *      │                               │ exemption appears            │ wake-up
 *      └──────── foreground ───────────┴────▶ EXEMPTED            TEMP_THAWED
 *
 * EXEMPTED returns to PENDING_FREEZE when the last exemption clears, or to ACTIVE when the app
 * comes to the foreground. Any state returns to ACTIVE when the app is in front, and to
 * nothing at all when its last process dies.
 */
enum class EngineState {
    /** In front, or never seen in the background. Never frozen from this state. */
    ACTIVE,

    /** In the background and waiting for the delay to elapse. */
    PENDING_FREEZE,

    /** Would be frozen, but at least one exemption applies. */
    EXEMPTED,

    /** Every process of the app is frozen. */
    FROZEN,

    /** Thawed temporarily by a wake-up; goes back to FROZEN when the window ends. */
    TEMP_THAWED,
}

@Serializable
data class ProcessInfo(
    val pid: Int,
    /** True when the engine successfully froze this process. */
    val frozen: Boolean,
    /** Resident set size in KiB, or -1 when it could not be read. */
    val rssKb: Long,
)

@Serializable
data class AppRuntime(
    val packageName: String,
    val uid: Int,
    val userId: Int,
    val state: EngineState,
    val processes: List<ProcessInfo>,
    /** Names of the exemptions currently in force, for display. */
    val exemptions: List<String>,
    /** Epoch millis of the last state change. */
    val since: Long,
    /** Epoch millis since which the app has been frozen, or 0 when not frozen. */
    val frozenSince: Long,
)

@Serializable
data class KernelChannelStatus(
    /** Identifier of the bridge in use, e.g. "rekernel" or "none". */
    val type: String,
    val connected: Boolean,
    /** Short human-readable state, e.g. "connected", "unsupported", "error". */
    val state: String,
    val detail: String,
)

@Serializable
data class SnapshotStats(
    val tracked: Int,
    val frozen: Int,
    val exempted: Int,
    val pendingFreeze: Int,
    val tempThawed: Int,
)

/** A point-in-time view of the engine, pushed from system_server to the UI. */
@Serializable
data class RuntimeSnapshot(
    val generatedAt: Long,
    val androidSdk: Int,
    /** The freeze mode the user asked for. */
    val configuredMode: FreezeMode,
    /** The executor actually in use, e.g. "CachedAppOptimizer". */
    val activeExecutor: String,
    val screenOn: Boolean,
    val kernel: KernelChannelStatus,
    val apps: List<AppRuntime>,
    val stats: SnapshotStats,
    /** Package name currently in the foreground, reported by system_server for power attribution. */
    val foregroundPackage: String? = null,
)
