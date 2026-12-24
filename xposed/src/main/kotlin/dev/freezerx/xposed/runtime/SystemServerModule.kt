package dev.freezerx.xposed.runtime

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import dev.freezerx.common.config.ConfigCodec
import dev.freezerx.common.config.ModuleConfig
import dev.freezerx.common.ipc.CommandType
import dev.freezerx.common.ipc.ControlCommand
import dev.freezerx.common.ipc.Ipc
import dev.freezerx.common.ipc.IpcPayloads
import dev.freezerx.common.ipc.LogPush
import dev.freezerx.common.ipc.StatusPush
import dev.freezerx.common.log.LogLevel
import dev.freezerx.common.log.LogRecord
import dev.freezerx.common.log.RingLog
import dev.freezerx.common.runtime.EngineState
import dev.freezerx.engine.Cancellable
import dev.freezerx.engine.EngineClock
import dev.freezerx.engine.EngineEvent
import dev.freezerx.engine.EngineListener
import dev.freezerx.engine.FreezerEngine
import dev.freezerx.engine.ProcessProbe
import dev.freezerx.engine.TaskRunner
import dev.freezerx.engine.WakeKind
import dev.freezerx.kernel.KernelEvent
import dev.freezerx.kernel.KernelHub
import dev.freezerx.kernel.KernelState
import dev.freezerx.xposed.compat.CompatResolver
import dev.freezerx.xposed.compat.ReflectionTypeLookup
import dev.freezerx.xposed.executor.FreezerExecutors
import dev.freezerx.xposed.hook.HookCall
import dev.freezerx.xposed.hook.HookInstaller
import dev.freezerx.xposed.hook.HookRegistrar
import dev.freezerx.xposed.hook.Reflect
import dev.freezerx.xposed.ipc.ProviderChannel
import java.io.File
import java.lang.ref.WeakReference
import java.util.Collections
import java.util.IdentityHashMap
import java.util.concurrent.ConcurrentHashMap

/**
 * Everything the module does inside system_server.
 *
 * Threading model
 *  - Framework callbacks run on whatever thread calls the hooked method. They only read a few
 *    arguments and post the work to the single engine thread. The two exceptions are the ANR
 *    filters and the system-freezer veto, which must answer immediately; they use the engine's
 *    own synchronized queries.
 *  - The engine thread runs the engine, the signal polls, config pulls and status pushes.
 *  - The kernel bridge owns a receive thread and posts its events to the engine thread.
 *  - Provider calls run on a separate IPC thread, so a slow management app never stalls the
 *    engine thread.
 *
 * Nothing in this class may throw into framework code; every callback is guarded.
 *
 * TODO(handoff): verify field names on Android 17. Method signatures were checked against the
 * system jars of Android 14, 16 and 17; the field names read through [Reflect] (mUid,
 * mPackageName, mProc, uid, this$0, ...) come from public AOSP source and each read has
 * alternatives, but they were not verified on a device.
 */
class SystemServerModule private constructor(
    private val classLoader: ClassLoader,
    private val installer: HookInstaller,
    private val bridgeLog: (String) -> Unit,
) {
    private val log = RingLog(
        capacity = 800,
        minLevel = LogLevel.INFO,
        sink = { record: LogRecord ->
            val line = "[${record.level}] ${record.tag}: ${record.message}"
            Log.i("FreezerX", line)
            if (record.level.ordinal >= LogLevel.WARN.ordinal || record.tag == TAG || record.tag == "hooks" || record.tag == "kernel") {
                bridgeLog("[FreezerX] $line")
            }
        },
    )

    /** The engine thread. Everything below marked "engine thread" runs here. */
    private val handler = Handler(HandlerThread("freezerx-engine").apply { start() }.looper)
    private val resolver = CompatResolver(ReflectionTypeLookup(classLoader), log, Build.VERSION.SDK_INT)

    @Volatile
    private var cachedContext: Context? = null

    /**
     * Lazily resolves the system_server Context. LSPosed invokes handleLoadPackage before
     * system_server finishes creating its system context, so an eager lookup at boot returns null.
     */
    private fun resolveContext(): Context? {
        cachedContext?.let { return it }
        return SystemContext.get()?.also { cachedContext = it }
    }

    /** Framework process records by pid; the CachedAppOptimizer executor freezes through them. */
    private val processRecords = ConcurrentHashMap<Int, Any>()

    /** The pid each process record last announced; a reset to a non-positive pid means death. */
    private val lastPidOf: MutableMap<Any, Int> = Collections.synchronizedMap(IdentityHashMap())

    /** Content-provider authorities of frozen apps, read by the provider hook on framework threads. */
    private val frozenAuthorities = ConcurrentHashMap<String, Int>()

    /** Live CachedAppOptimizer instance captured from framework callbacks. */
    @Volatile
    private var capturedOptimizer: Any? = null

    private var config: ModuleConfig = ModuleConfig()
    private var engine: FreezerEngine? = null
    private var signals: SignalCenter? = null
    private var activities: ActivityTracker? = null
    private lateinit var channel: ProviderChannel
    private lateinit var hub: KernelHub
    private var uiInterestedUntil = 0L
    private var pushedLogSequence = 0L
    private var pushSequence = 0L
    private val wakeLogAt = HashMap<Int, Long>()
    private val monitoredNetworkUids = HashSet<Int>()

    fun start() {
        resolver.resolveAll()
        for (line in resolver.report()) log.info("compat", line)
        channel = ProviderChannel(::resolveContext, log)
        hub = KernelHub(log, ::onKernelEvent)
        // Create the engine immediately with default config so freezing works from boot even
        // before the management app is reachable to supply saved rules.
        createEngine(config)
        installHooks(HookRegistrar(resolver, installer, log))
        hub.start()
        // Retry pulling saved config after boot finishes dispatching the system context.
        handler.postDelayed({ pullConfig() }, 5_000L)
        handler.postDelayed({ pullConfig() }, 20_000L)
        handler.post(pollSignals)
        handler.post(pushStatusAndLogs)
        log.info(TAG, "module started on Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
    }

    companion object {
        private const val TAG = "module"
        private const val FIRST_APPLICATION_UID = 10_000
        private const val SIGNAL_POLL_MS = 3_000L
        private const val STATUS_PUSH_MS = 2_000L
        private const val UI_INTEREST_MS = 30_000L
        private const val SIGKILL = 9

        /** Common push broadcast actions that should temporarily thaw a frozen target app. */
        private val PUSH_ACTIONS = setOf(
            "com.google.android.c2dm.intent.RECEIVE",
            "com.google.firebase.MESSAGING_EVENT",
            "com.xiaomi.mipush.RECEIVE_MESSAGE",
            "com.xiaomi.mipush.MESSAGE_ARRIVED",
            "com.heytap.mcs.action.RECEIVE_MCS_MESSAGE",
            "com.coloros.mcs.action.RECEIVE_MCS_MESSAGE",
            "com.huawei.android.push.intent.RECEIVE",
            "com.vivo.pushclient.action.RECEIVE",
            "com.meizu.flyme.push.intent.MESSAGE",
        )

        @Volatile
        private var instance: SystemServerModule? = null

        /** Starts the module once. Returns null, after logging the reason, if it cannot start. */
        fun boot(
            classLoader: ClassLoader,
            installer: HookInstaller,
            bridgeLog: (String) -> Unit = {},
        ): SystemServerModule? {
            synchronized(this) {
                instance?.let { return it }
                val created = SystemServerModule(classLoader, installer, bridgeLog)
                try {
                    created.start()
                } catch (t: Throwable) {
                    created.log.error(TAG, "module could not start", t)
                    return null
                }
                instance = created
                return created
            }
        }
    }

    // ---- hook installation ------------------------------------------------------------------------------

    private fun installHooks(hooks: HookRegistrar) {
        // Process table.
        hooks.hook("atms.onProcessAdded", after = ::onProcessAdded)
        hooks.hook("atms.onProcessRemoved", after = ::onProcessRemoved)
        hooks.hook("processRecord.setPid", before = ::onProcessPidChanged)

        // Foreground and background.
        hooks.hook("activityRecord.setState", after = ::onActivityState)
        hooks.hook("windowState.onSurfaceShownChanged", after = ::onWindowShown)

        // Exemptions.
        hooks.hook("mediaSession.setPlaybackState", after = ::onPlaybackState)
        hooks.hook("batteryStats.noteStartAudio", after = { call -> call.arg<Int>()?.let { setAudio(it, true) } })
        hooks.hook("batteryStats.noteStopAudio", after = { call -> call.arg<Int>()?.let { setAudio(it, false) } })
        hooks.hook("activeServices.setForegroundInner", after = ::onForegroundService)

        // Wake-ups.
        hooks.hook("activeServices.realStartServiceLocked", before = { call -> wakeApp(call, 1, WakeKind.AUTO_START) })
        hooks.hookAny(
            listOf("activityTaskSupervisor.realStartActivityLocked", "activityStackSupervisor.realStartActivityLocked"),
            before = { call -> wakeApp(call, 1, WakeKind.AUTO_START) },
        )
        hooks.hookAny(
            listOf("contentProviderHelper.getContentProviderImpl", "contentProvider.getContentProviderImpl"),
            before = ::onContentProvider,
        )
        hooks.hook("pendingIntentRecord.sendInner", before = ::onPendingIntent)
        hooks.hook("alarmManager.deliverLocked", before = ::onAlarm)
        hooks.hook("jobServiceContext.executeRunnableJob", before = ::onJobExecute)

        // Control channel and screen state.
        hooks.hook("ams.broadcastIntentLocked", before = ::onBroadcast)

        // Safety.
        hooks.hookAny(
            listOf("anrHelper.appNotResponding", "processErrorStateRecord.appNotResponding"),
            before = ::suppressIfFrozen,
        )
        hooks.hook("activeServices.serviceTimeout", before = ::suppressIfFrozen)
        hooks.hook("broadcastSkipPolicy.shouldSkipMessage", before = ::skipBroadcastToFrozen)
        hooks.hook("cachedAppOptimizer.freezeAppAsyncLSP", before = ::vetoSystemFreeze)

        log.info("hooks", "${hooks.installedHooks.size} hooks installed")
    }

    /** Posts work to the engine thread. Anything thrown inside is logged, never propagated. */
    private fun onEngine(action: () -> Unit) {
        handler.post { try { action() } catch (t: Throwable) { log.warn(TAG, "engine task failed", t) } }
    }

    /** The package name the engine knows an app by; a placeholder keeps unknown apps distinct. */
    private fun nameOf(target: FreezerEngine, uid: Int) = target.packageNameOf(uid) ?: "uid:$uid"

    // ---- framework callbacks (arbitrary threads) ---------------------------------------------------------------

    private fun onProcessAdded(call: HookCall) {
        val controller = call.args.getOrNull(0) ?: return
        val pid = (Reflect.call(controller, "getPid") as? Int) ?: Reflect.int(controller, "mPid") ?: return
        val uid = Reflect.int(controller, "mUid", "uid") ?: return
        // Verified on API 34/36/37: WindowProcessController exposes mInfo (ApplicationInfo) and
        // mOwner (ProcessRecord / ProcessRecordInternal), not mPackageName or mProc.
        val packageName = Reflect.string(Reflect.field(controller, "mInfo"), "packageName")
            ?: (Reflect.field(controller, "mPkgList") as? Collection<*>)?.firstOrNull()?.toString()
            ?: Reflect.string(controller, "mPackageName", "packageName")
            ?: return
        if (pid <= 0 || uid < FIRST_APPLICATION_UID) return
        processRecords[pid] = Reflect.field(controller, "mOwner", "mProc") ?: MissingRecord
        onEngine {
            signals?.track(uid, packageName)
            engine?.onProcessStarted(uid, packageName, pid)
        }
    }

    private fun onProcessRemoved(call: HookCall) {
        val uid = call.args.getOrNull(1) as? Int ?: return
        onEngine {
            val stale = processRecords.filterValues { uidOf(it) == uid }.keys.filter { !File("/proc/$it").exists() }
            for (pid in stale) {
                processRecords.remove(pid)
                engine?.onProcessDied(pid)
            }
        }
    }

    private fun onProcessPidChanged(call: HookCall) {
        val record = call.thisObject ?: return
        val newPid = call.args.getOrNull(0) as? Int ?: return
        // Read and update together: two threads may report state changes of one record at once.
        val oldPid = synchronized(lastPidOf) {
            lastPidOf[record].also { if (newPid > 0) lastPidOf[record] = newPid else lastPidOf.remove(record) }
        }
        if (newPid <= 0 && oldPid != null && oldPid > 0) {
            processRecords.remove(oldPid)
            onEngine { engine?.onProcessDied(oldPid) }
        }
    }

    private fun onActivityState(call: HookCall) {
        val activity = call.thisObject ?: return
        // Verified on API 34/36/37: ActivityRecord has getUid() and info.applicationInfo.uid.
        val uid = (Reflect.call(activity, "getUid") as? Int)
            ?: Reflect.int(Reflect.field(Reflect.field(activity, "info"), "applicationInfo"), "uid")
            ?: Reflect.int(Reflect.field(activity, "app"), "mUid")
            ?: Reflect.int(activity, "uid")
            ?: return
        val packageName = Reflect.string(activity, "packageName") ?: return
        val state = call.args.getOrNull(0)?.toString() ?: return
        onEngine { activities?.onActivityState(uid, packageName, activity, state) }
    }

    private fun onWindowShown(call: HookCall) {
        val shown = call.args.getOrNull(0) as? Boolean ?: return
        val window = call.thisObject ?: return
        val attrs = Reflect.field(window, "mAttrs")
        val type = Reflect.int(attrs, "type") ?: 0
        // Only treat floating/overlay windows (WindowManager.LayoutParams.FIRST_SYSTEM_WINDOW = 2000)
        // or pinned (PiP) windows as background-visible exemptions. Regular activity windows are
        // already tracked by ActivityRecord.setState; tracking them here would keep apps EXEMPTED
        // after going to the background.
        val isPinned = (Reflect.call(window, "inPinnedWindowingMode") as? Boolean) == true
        if (type < 2000 && !isPinned) return
        val uid = Reflect.int(window, "mOwnerUid", "mUid") ?: return
        val packageName = (Reflect.call(window, "getOwningPackage") as? String)
            ?: Reflect.string(attrs, "packageName")
        onEngine {
            val target = engine ?: return@onEngine
            signals?.set(uid, packageName ?: nameOf(target, uid)) {
                if (isPinned) it.copy(pictureInPicture = shown) else it.copy(visibleWindow = shown)
            }
        }
    }

    private fun onPlaybackState(call: HookCall) {
        // API 34–36: SessionStub is an inner class with this$0.
        // API 37: SessionStub is static with WeakReference<MediaSessionRecord> mRecord.
        val owner = Reflect.outer(call.thisObject)
            ?: (Reflect.field(call.thisObject, "mRecord") as? WeakReference<*>)?.get()
            ?: return
        // Verified on API 34/36/37: MediaSessionRecord stores the owner uid in mOwnerUid.
        val uid = Reflect.int(owner, "mOwnerUid", "uid", "mUid") ?: return
        // PlaybackState.STATE_PLAYING == 3; the constant is read by name to avoid a hard import.
        val state = call.args.getOrNull(0)
        setAudio(uid, state != null && (Reflect.call(state, "getState") as? Int) == 3)
    }

    private fun setAudio(uid: Int, playing: Boolean) {
        onEngine {
            val target = engine ?: return@onEngine
            signals?.set(uid, nameOf(target, uid)) { it.copy(playingAudio = playing) }
        }
    }

    private fun onForegroundService(call: HookCall) {
        val service = call.args.getOrNull(0) ?: return
        val uid = Reflect.int(service, "uid") ?: Reflect.int(Reflect.field(service, "appInfo"), "uid") ?: return
        val foreground = (call.args.getOrNull(1) as? Int) != 0
        onEngine {
            val target = engine ?: return@onEngine
            signals?.set(uid, nameOf(target, uid)) { it.copy(foregroundService = foreground) }
        }
    }

    /**
     * Reads the uid of the app whose process record (or process controller) is the argument at
     * [index] and wakes it.
     */
    private fun wakeApp(call: HookCall, index: Int, kind: WakeKind) {
        val app = call.args.getOrNull(index) ?: return
        val uid = Reflect.int(app, "uid", "mUid") ?: return
        onEngine { engine?.onWake(uid, kind) }
    }

    /**
     * Called whenever any app acquires a content provider. Only arguments that name a provider
     * of a currently frozen app cause work; everything else costs a few map lookups.
     */
    private fun onContentProvider(call: HookCall) {
        for (authority in call.args.filterIsInstance<String>()) {
            val uid = frozenAuthorities[authority] ?: continue
            onEngine { engine?.onWake(uid, WakeKind.AUTO_START) }
        }
    }

    private fun onPendingIntent(call: HookCall) {
        val record = call.thisObject ?: return
        val uid = Reflect.int(record, "uid") ?: Reflect.int(Reflect.field(record, "key"), "uid") ?: return
        onEngine { engine?.onWake(uid, WakeKind.PUSH) }
    }

    private fun onAlarm(call: HookCall) {
        val alarm = call.args.getOrNull(0) ?: return
        val uid = Reflect.int(alarm, "uid") ?: Reflect.int(Reflect.field(alarm, "operation"), "uid") ?: return
        onEngine { engine?.onWake(uid, WakeKind.ALARM) }
    }

    private fun onJobExecute(call: HookCall) {
        val job = call.args.getOrNull(0) ?: return
        val uid = (Reflect.call(job, "getSourceUid") as? Int)
            ?: Reflect.int(job, "sourceUid", "callingUid")
            ?: (Reflect.call(job, "getUid") as? Int)
            ?: return
        onEngine { engine?.onWake(uid, WakeKind.AUTO_START) }
    }

    /** Drops an ANR or timeout report if the app it concerns was frozen by this module. */
    private fun suppressIfFrozen(call: HookCall) {
        if (!config.global.filterAnr) return
        val uid = (listOf(call.thisObject) + call.args).firstNotNullOfOrNull { obj -> obj?.let { uidOf(it) } } ?: return
        if (engine?.isFrozen(uid) == true) {
            log.info(TAG, "suppressed a timeout report for frozen uid $uid")
            call.skipOriginal()
        }
    }

    /** Tells the broadcast queue to skip a receiver whose process is frozen, except for push broadcasts. */
    private fun skipBroadcastToFrozen(call: HookCall) {
        val info = call.arg<ResolveInfo>() ?: return
        val uid = info.activityInfo?.applicationInfo?.uid ?: return
        if (engine?.isFrozen(uid) != true) return
        val record = call.args.getOrNull(0)
        val action = (Reflect.field(record, "intent") as? Intent)?.action
        if (action != null && action in PUSH_ACTIONS) {
            onEngine { engine?.onWake(uid, WakeKind.PUSH) }
            return
        }
        call.result = "FreezerX: the target process is frozen"
    }

    /** Keeps the system's own freezer from freezing an app this module is keeping running. */
    private fun vetoSystemFreeze(call: HookCall) {
        if (capturedOptimizer == null && call.thisObject != null) capturedOptimizer = call.thisObject
        val record = call.args.getOrNull(0) ?: return
        val uid = Reflect.int(record, "uid") ?: return
        if (engine?.isSystemFreezeAllowed(uid) == false) call.skipOriginal()
    }

    /** The uid a framework object belongs to, or null when it is not a process-related record. */
    private fun uidOf(obj: Any): Int? = Reflect.int(obj, "uid")

    /** Stands in for a pid whose process record was not available yet. */
    private object MissingRecord

    // ---- control channel (framework thread, then engine thread) ---------------------------------------------

    private fun onBroadcast(call: HookCall) {
        val intent = call.arg<Intent>() ?: return
        when (intent.action) {
            Intent.ACTION_SCREEN_OFF -> onEngine { engine?.onScreenOff() }
            Intent.ACTION_SCREEN_ON -> onEngine { engine?.onScreenOn() }
            Ipc.ACTION_CONTROL -> {
                // broadcastIntentLocked runs after Binder.clearCallingIdentity() on recent Android,
                // so checkCallingPermission() would inspect system_server instead of the sender.
                // Verify the caller via the broadcastIntentLocked callerPackage / callerApp args.
                val callerPkg = call.args.getOrNull(1) as? String
                    ?: Reflect.string(Reflect.field(call.args.getOrNull(0), "info"), "packageName")
                val ctx = resolveContext()
                val authorized = callerPkg == Ipc.MANAGEMENT_PACKAGE ||
                    (ctx != null && ctx.checkCallingPermission(Ipc.PERMISSION) == PackageManager.PERMISSION_GRANTED)
                if (!authorized) {
                    log.warn(TAG, "dropped control command from caller=$callerPkg")
                    return
                }
                val envelope = intent.getStringExtra(Ipc.KEY_ENVELOPE)?.let(Ipc::decode)?.getOrNull() ?: return
                val command = runCatching { IpcPayloads.read<ControlCommand>(envelope.payload) }.getOrNull() ?: return
                // broadcastIntentLocked returns primitive int (BROADCAST_SUCCESS = 0); returning null would NPE on unbox.
                call.result = 0
                onEngine { handle(command) }
            }
            in PUSH_ACTIONS -> {
                val targetPkg = intent.`package` ?: intent.component?.packageName ?: return
                onEngine {
                    val target = engine ?: return@onEngine
                    for (uid in target.trackedUids()) {
                        if (target.packageNameOf(uid) == targetPkg && target.isFrozenOrThawing(uid)) {
                            target.onWake(uid, WakeKind.PUSH)
                        }
                    }
                }
            }
        }
    }

    /** Engine thread. */
    private fun handle(command: ControlCommand) {
        uiInterestedUntil = System.currentTimeMillis() + UI_INTEREST_MS
        val target = engine
        if (target == null) {
            log.warn(TAG, "ignored ${command.type}: the engine is not ready")
            return
        }
        val uid = command.packageName.takeIf { it.isNotBlank() }?.let { target.findUid(it, command.userId) }
        when (command.type) {
            CommandType.SYNC -> Unit
            CommandType.CONFIG_CHANGED -> pullConfig()
            CommandType.THAW -> {
                if (uid != null) target.requestThaw(uid) else log.debug(TAG, "cannot thaw ${command.packageName}: not tracked")
            }
            CommandType.FREEZE_NOW -> {
                if (uid != null) target.requestFreezeNow(uid) else log.debug(TAG, "cannot freeze ${command.packageName}: not tracked")
            }
        }
        pushStatus(pushLogs = true)
    }

    // ---- engine thread -----------------------------------------------------------------------------------------

    private fun pullConfig() {
        val payload = channel.call(Ipc.Method.PULL_CONFIG)
        if (payload == null) {
            log.debug(TAG, "the management app did not answer the config request; keeping the current config")
            return
        }
        ConfigCodec.decode(payload)
            .onSuccess { applyConfig(it) }
            .onFailure { log.warn(TAG, "ignoring an unusable config from the app", it) }
    }

    private fun applyConfig(newConfig: ModuleConfig) {
        val firstSetup = engine == null
        val previous = config
        config = newConfig
        log.minLevel = newConfig.global.logLevel
        if (firstSetup) {
            createEngine(newConfig)
        } else {
            if (previous.global.freezeMode != newConfig.global.freezeMode ||
                previous.global.binderFreeze != newConfig.global.binderFreeze
            ) {
                engine?.swapExecutor(buildExecutor(newConfig))
            }
            engine?.applyConfig(newConfig)
        }
    }

    private fun buildExecutor(cfg: ModuleConfig) = FreezerExecutors.create(
        mode = cfg.global.freezeMode,
        binderFreeze = cfg.global.binderFreeze,
        resolver = resolver,
        recordOf = { pid -> processRecords[pid]?.takeUnless { it === MissingRecord } },
        capturedOptimizer = { capturedOptimizer },
        kernelReady = { hub.activeBridge.state == KernelState.CONNECTED },
        log = log,
    )

    private fun createEngine(initial: ModuleConfig) {
        val listener = object : EngineListener {
            override fun onEvent(event: EngineEvent) {
                when (event) {
                    is EngineEvent.StateChanged -> {
                        log.info("engine", "${event.packageName}: ${event.from} -> ${event.to} (${event.cause})")
                        syncNetworkMonitor(event.uid, event.to)
                    }
                    is EngineEvent.FreezeFailed -> log.warn(
                        "engine",
                        "${event.packageName}: could not freeze ${event.errors}${if (event.willRetry) "" else "; giving up until it next goes to the background"}",
                    )
                    is EngineEvent.ThawFailed -> log.warn("engine", "${event.packageName}: could not thaw ${event.pids}")
                    is EngineEvent.WakeIgnored -> log.debug("engine", "${event.uid}: ${event.kind} ignored (${event.why})")
                }
            }
        }
        val created = FreezerEngine(
            executor = buildExecutor(initial),
            clock = EngineClock { System.currentTimeMillis() },
            runner = object : TaskRunner {
                override fun postDelayed(delayMs: Long, task: () -> Unit): Cancellable {
                    val runnable = Runnable { try { task() } catch (t: Throwable) { log.warn(TAG, "timer task failed", t) } }
                    handler.postDelayed(runnable, delayMs)
                    return object : Cancellable {
                        override fun cancel() = handler.removeCallbacks(runnable)
                    }
                }
            },
            listener = listener,
            probe = ProcessProbe.Proc,
            log = log,
            config = initial,
        )
        engine = created
        signals = SignalCenter(created, RoleResolver(::resolveContext, log), listOf(OngoingNotificationPoll(log), NetworkActivityPoll(created, log)))
        activities = ActivityTracker(created)
        log.info(TAG, "engine ready; executor in use: ${created.snapshot(Build.VERSION.SDK_INT, hub.status()).activeExecutor}")
    }

    /** Re-reads roles and polled facts, and refreshes the provider authorities of frozen apps. */
    private val pollSignals = object : Runnable {
        override fun run() {
            try {
                signals?.refreshAll()
                refreshFrozenAuthorities()
            } catch (t: Throwable) {
                log.warn(TAG, "signal poll failed", t)
            }
            handler.postDelayed(this, SIGNAL_POLL_MS)
        }
    }

    private fun refreshFrozenAuthorities() {
        val target = engine ?: return
        val app = resolveContext() ?: return
        val next = HashMap<String, Int>()
        for (uid in target.trackedUids()) {
            if (!target.isFrozenOrThawing(uid)) continue
            val packageName = target.packageNameOf(uid) ?: continue
            runCatching {
                app.packageManager.getPackageInfo(packageName, PackageManager.GET_PROVIDERS)
                    .providers?.forEach { provider -> next[provider.authority] = uid }
            }
        }
        frozenAuthorities.clear()
        frozenAuthorities.putAll(next)
    }

    private val pushStatusAndLogs = object : Runnable {
        override fun run() {
            try {
                if (System.currentTimeMillis() < uiInterestedUntil) pushStatus(pushLogs = true)
            } catch (t: Throwable) {
                log.warn(TAG, "status push failed", t)
            }
            handler.postDelayed(this, STATUS_PUSH_MS)
        }
    }

    /** Asks the kernel bridge to watch network packets / eBPF frozen pids and stops watching once thawed. */
    private fun syncNetworkMonitor(uid: Int, state: EngineState) {
        val bridge = hub.activeBridge
        if (bridge.state != KernelState.CONNECTED) return
        val frozen = state == EngineState.FROZEN
        for ((pid, record) in processRecords) {
            if (uidOf(record) == uid) bridge.notifyProcessFrozen(pid, frozen)
        }
        if (frozen && monitoredNetworkUids.add(uid)) {
            bridge.monitorNetwork(uid, true)
        } else if (!frozen && monitoredNetworkUids.remove(uid)) {
            bridge.monitorNetwork(uid, false)
        }
    }

    /** Sends one snapshot and, optionally, the log records added since the previous push without blocking the engine thread. */
    private fun pushStatus(pushLogs: Boolean) {
        val target = engine ?: return
        val snapshot = target.snapshot(Build.VERSION.SDK_INT, hub.status())
        val statusPayload = IpcPayloads.write(StatusPush(++pushSequence, IpcPayloads.write(snapshot)))
        val logPayload = if (pushLogs) {
            val current = log.sequence()
            val records = log.since(pushedLogSequence)
            pushedLogSequence = current
            if (records.isNotEmpty()) IpcPayloads.write(LogPush(current, IpcPayloads.write(records))) else null
        } else {
            null
        }
        channel.postCoalesced { send ->
            send(Ipc.Method.PUSH_STATUS, statusPayload)
            if (logPayload != null) send(Ipc.Method.PUSH_LOGS, logPayload)
        }
    }

    // ---- kernel events (posted to the engine thread) -------------------------------------------------------------

    private fun onKernelEvent(event: KernelEvent) {
        onEngine {
            val target = engine ?: return@onEngine
            when (event) {
                is KernelEvent.BinderWake -> {
                    val kind = if (event.isBufferFull) WakeKind.BINDER_BUFFER_FULL else WakeKind.BINDER_SYNC
                    target.onWake(event.targetUid, kind)
                    logWake(target, event.targetUid, kind)
                }
                is KernelEvent.NetworkWake -> {
                    target.onWake(event.targetUid, WakeKind.NETWORK)
                    logWake(target, event.targetUid, WakeKind.NETWORK)
                }
                is KernelEvent.Signal -> if (event.signal == SIGKILL) target.onProcessDied(event.destinationPid)
            }
        }
    }

    /** Kernel events can arrive many times a second for one app; log at most once per second. */
    private fun logWake(target: FreezerEngine, uid: Int, kind: WakeKind) {
        val now = System.currentTimeMillis()
        if (now - (wakeLogAt[uid] ?: 0L) < 1_000 || !target.isFrozenOrThawing(uid)) return
        wakeLogAt[uid] = now
        log.info("kernel", "${nameOf(target, uid)}: woken by $kind")
    }

}
