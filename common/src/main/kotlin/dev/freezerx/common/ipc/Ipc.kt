package dev.freezerx.common.ipc

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Wire protocol between the management app and the module inside system_server.
 *
 * Two carriers are used, because the two directions have different needs:
 *
 *  - Uplink (app → system_server): a broadcast with action [Ipc.ACTION_CONTROL]. The module
 *    observes it inside the system's broadcast path and consumes it, so it is never delivered
 *    to other apps. Only apps holding [Ipc.PERMISSION] may send it; the module checks this.
 *
 *  - Downlink (system_server → app): a `call()` on the app's status provider with authority
 *    [Ipc.AUTHORITY]. The module pushes status snapshots and log records through it.
 *
 * Both carry an [IpcEnvelope]: a small versioned JSON wrapper whose payload is JSON too.
 * Carriers may change without touching the payloads.
 */
object Ipc {
    /** Package name of the management app; the module never freezes it. */
    const val MANAGEMENT_PACKAGE = "dev.freezerx.app"

    const val AUTHORITY = "dev.freezerx.app.channel"
    const val PERMISSION = "dev.freezerx.permission.CONTROL"
    const val ACTION_CONTROL = "dev.freezerx.CONTROL"
    const val KEY_ENVELOPE = "envelope"
    const val PROTOCOL_VERSION = 1

    /** Method names used in [IpcEnvelope.method]. */
    object Method {
        /** App → system: asks whether the module is loaded and which protocol it speaks. */
        const val HELLO = "hello"

        /** System → app: fetches the current config. Payload: empty; reply payload: config JSON. */
        const val PULL_CONFIG = "pullConfig"

        /** System → app: delivers a status snapshot. Payload: [StatusPush] JSON. */
        const val PUSH_STATUS = "pushStatus"

        /** System → app: delivers log records. Payload: [LogPush] JSON. */
        const val PUSH_LOGS = "pushLogs"
    }

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    fun encode(envelope: IpcEnvelope): String = json.encodeToString(envelope)

    fun decode(text: String): Result<IpcEnvelope> = runCatching { json.decodeFromString<IpcEnvelope>(text) }
}

/** The wrapper carried by both directions. [payload] is method-specific JSON. */
@Serializable
data class IpcEnvelope(
    val version: Int = Ipc.PROTOCOL_VERSION,
    val method: String,
    val payload: String = "",
) {
    val isCompatible: Boolean get() = version in 1..Ipc.PROTOCOL_VERSION
}

/** What the UI asks the module to do. */
enum class CommandType {
    /** Push a fresh status snapshot right away. */
    SYNC,

    /** Thaw an app until its next background transition. Payload names the package. */
    THAW,

    /** Freeze an app immediately, ignoring the background delay (diagnostics). */
    FREEZE_NOW,

    /** The stored config changed; pull it again. */
    CONFIG_CHANGED,
}

@Serializable
data class ControlCommand(
    val type: CommandType,
    val packageName: String = "",
    val userId: Int = 0,
)

@Serializable
data class StatusPush(
    /** Monotonic counter so the UI can discard out-of-order pushes. */
    val sequence: Long,
    /** JSON of the runtime snapshot as defined in the runtime model. */
    val snapshotJson: String,
)

@Serializable
data class LogPush(
    /** Sequence number of the first record that is *not* included. */
    val nextSequence: Long,
    val recordsJson: String,
)

object IpcPayloads {
    val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    inline fun <reified T> write(value: T): String = json.encodeToString(value)
    inline fun <reified T> read(text: String): T = json.decodeFromString(text)
}
