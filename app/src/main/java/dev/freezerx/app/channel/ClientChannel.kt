package dev.freezerx.app.channel

import android.content.Context
import android.content.Intent
import dev.freezerx.common.config.ConfigCodec
import dev.freezerx.common.config.ModuleConfig
import dev.freezerx.common.ipc.CommandType
import dev.freezerx.common.ipc.ControlCommand
import dev.freezerx.common.ipc.Ipc
import dev.freezerx.common.ipc.IpcEnvelope
import dev.freezerx.common.ipc.IpcPayloads
import dev.freezerx.common.ipc.LogPush
import dev.freezerx.common.ipc.StatusPush
import dev.freezerx.common.log.LogRecord
import dev.freezerx.common.runtime.RuntimeSnapshot
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

/** Stores the configuration as a JSON file so it survives restarts and can be exported. */
class ConfigStore(private val file: File) {
    @Volatile
    private var current: ModuleConfig = load(file)

    private val flow = MutableStateFlow(current)

    /** The configuration as the UI sees it. */
    val config: StateFlow<ModuleConfig> = flow.asStateFlow()

    fun current(): ModuleConfig = current

    /** Applies a change and saves it. Returns false when the file could not be written. */
    @Synchronized
    fun update(transform: (ModuleConfig) -> ModuleConfig): Boolean {
        val next = transform(current)
        current = next
        flow.value = next
        return runCatching {
            file.parentFile?.mkdirs()
            // Write beside the real file and rename, so a crash cannot leave a truncated config.
            val temporary = File(file.path + ".tmp")
            temporary.writeText(ConfigCodec.encode(next))
            temporary.renameTo(file)
        }.isSuccess
    }

    /** Replaces the whole configuration from exported text. The previous one is kept on failure. */
    fun import(text: String): Result<ModuleConfig> = ConfigCodec.decode(text).mapCatching { imported ->
        check(update { imported }) { "the configuration file could not be written" }
        imported
    }

    private fun load(file: File): ModuleConfig =
        if (file.isFile) ConfigCodec.decode(file.readText()).getOrElse { ModuleConfig() } else ModuleConfig()
}

/** How the app sees its link to the module inside system_server. */
enum class LinkState {
    /** A status snapshot arrived within the last few seconds. */
    CONNECTED,

    /** Snapshots arrived before but have stopped. */
    STALE,

    /** The module has never answered; it is probably not enabled in LSPosed. */
    NEVER_ANSWERED,
}

/**
 * The app-side hub: receives pushes from the module, exposes them as flows for the UI, and
 * sends commands to the module.
 *
 * A single instance lives for the app process because the provider and the UI share it.
 */
class ClientChannel private constructor(private val context: Context) {
    private val store = ConfigStore(File(context.filesDir, "config.json"))

    private val snapshots = MutableStateFlow<RuntimeSnapshot?>(null)
    private val logRecords = MutableStateFlow<List<LogRecord>>(emptyList())
    private val links = MutableStateFlow(LinkState.NEVER_ANSWERED)

    /** Latest snapshot from the module, or null before the first one. */
    val snapshot: StateFlow<RuntimeSnapshot?> = snapshots.asStateFlow()

    /** Newest log records, oldest first. */
    val logs: StateFlow<List<LogRecord>> = logRecords.asStateFlow()

    val link: StateFlow<LinkState> = links.asStateFlow()

    val config: StateFlow<ModuleConfig> = store.config

    private var lastStatusSequence = -1L
    private var lastLogSequence = -1L
    private val snapshotListeners = java.util.concurrent.CopyOnWriteArrayList<() -> Unit>()

    fun addSnapshotListener(listener: () -> Unit) {
        if (!snapshotListeners.contains(listener)) snapshotListeners += listener
    }

    fun removeSnapshotListener(listener: () -> Unit) {
        snapshotListeners.remove(listener)
    }

    private fun notifySnapshotListeners() {
        for (l in snapshotListeners) runCatching { l() }
    }

    /** Handles one call from the module. Runs on a Binder thread. */
    fun onModuleCall(request: IpcEnvelope): IpcEnvelope? = try {
        when (request.method) {
            Ipc.Method.PULL_CONFIG -> IpcEnvelope(method = request.method, payload = ConfigCodec.encode(store.current()))
            Ipc.Method.PUSH_STATUS -> {
                val push = IpcPayloads.read<StatusPush>(request.payload)
                // Pushes can overtake each other; only a newer one replaces the current snapshot.
                if (push.sequence > lastStatusSequence) {
                    lastStatusSequence = push.sequence
                    snapshots.value = IpcPayloads.read<RuntimeSnapshot>(push.snapshotJson)
                }
                links.value = LinkState.CONNECTED
                notifySnapshotListeners()
                IpcEnvelope(method = request.method)
            }
            Ipc.Method.PUSH_LOGS -> {
                val push = IpcPayloads.read<LogPush>(request.payload)
                if (push.nextSequence > lastLogSequence) {
                    lastLogSequence = push.nextSequence
                    val received: List<LogRecord> = IpcPayloads.read(push.recordsJson)
                    // Each push carries only records added since the previous one, so batches
                    // are simply appended.
                    // TODO(handoff): a push that is lost leaves a gap that nothing re-requests;
                    // add a "resend from sequence" request if complete logs turn out to matter.
                    logRecords.value = (logRecords.value + received).takeLast(MAX_LOG_RECORDS)
                }
                IpcEnvelope(method = request.method)
            }
            else -> IpcEnvelope(method = request.method)
        }
    } catch (t: Throwable) {
        android.util.Log.w("FreezerX", "cannot handle ${request.method} from the module", t)
        null
    }

    /** Called by the standalone Root + eBPF controller to update UI state directly. */
    fun publishLocalSnapshot(snapshot: RuntimeSnapshot, newLogs: List<LogRecord>) {
        snapshots.value = snapshot
        links.value = LinkState.CONNECTED
        if (newLogs.isNotEmpty()) {
            logRecords.value = (logRecords.value + newLogs).takeLast(MAX_LOG_RECORDS)
        }
        notifySnapshotListeners()
    }

    /** Sends a command to the Root controller (if active) and also to LSPosed if loaded. */
    fun send(command: ControlCommand) {
        val root = dev.freezerx.app.root.RootFreezerController.get(context)
        when (command.type) {
            CommandType.THAW -> if (root.hasRoot && command.packageName.isNotBlank()) {
                root.thawPackage(command.packageName, command.userId)
            }
            CommandType.FREEZE_NOW -> if (root.hasRoot && command.packageName.isNotBlank()) {
                root.freezePackageNow(command.packageName, command.userId)
            }
            CommandType.CONFIG_CHANGED -> {
                root.syncConfigNow()
                if (!store.current().global.masterEnabled) root.thawAll()
            }
            CommandType.SYNC -> Unit
        }
        val envelope = IpcEnvelope(method = "control", payload = IpcPayloads.write(command))
        val intent = Intent(Ipc.ACTION_CONTROL)
            .putExtra(Ipc.KEY_ENVELOPE, Ipc.encode(envelope))
            .setPackage(context.packageName)
            .addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES)
        context.sendBroadcast(intent, Ipc.PERMISSION)
    }

    /** Changes the config, saves it and tells the module to pick it up. */
    fun updateConfig(transform: (ModuleConfig) -> ModuleConfig): Boolean {
        val saved = store.update(transform)
        if (saved) send(ControlCommand(CommandType.CONFIG_CHANGED))
        return saved
    }

    fun importConfig(text: String): Result<ModuleConfig> {
        val cfg = ConfigCodec.decode(text).getOrElse { return Result.failure(it) }
        val hasPro = dev.freezerx.app.license.LicenseManager.get(context).state.value.hasProAccess
        val sanitized = if (hasPro) {
            cfg
        } else {
            // Free tier: clamp Pro-only fine-tuning delays to standard preset defaults
            val cur = store.current().global
            cfg.copy(
                global = cfg.global.copy(
                    backgroundDelayMs = cur.backgroundDelayMs,
                    screenOffDelayMs = cur.screenOffDelayMs,
                    tempThawMs = cur.tempThawMs,
                ),
            )
        }
        val finalJson = ConfigCodec.encode(sanitized)
        return store.import(finalJson).also { result ->
            if (result.isSuccess) send(ControlCommand(CommandType.CONFIG_CHANGED))
        }
    }

    fun exportConfig(): String = ConfigCodec.encode(store.current())

    /** Marks a link that has gone quiet. Called by the UI while it is visible. */
    fun refreshLink() {
        val age = snapshots.value?.let { System.currentTimeMillis() - it.generatedAt } ?: return
        if (age > STALE_AFTER_MS && links.value == LinkState.CONNECTED) links.value = LinkState.STALE
    }

    companion object {
        private const val MAX_LOG_RECORDS = 2_000
        private const val STALE_AFTER_MS = 10_000L

        @Volatile
        private var instance: ClientChannel? = null

        fun get(): ClientChannel = instance ?: synchronized(this) {
            instance ?: ClientChannel(appContext()).also { instance = it }
        }

        private fun appContext(): Context {
            val thread = Class.forName("android.app.ActivityThread")
            val application = thread.getMethod("currentApplication").invoke(null) as Context
            return application
        }
    }
}
