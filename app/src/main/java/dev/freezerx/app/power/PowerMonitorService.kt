package dev.freezerx.app.power

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import dev.freezerx.app.channel.ClientChannel
import dev.freezerx.app.ui.MainActivity
import dev.freezerx.common.ipc.CommandType
import dev.freezerx.common.ipc.ControlCommand
import java.util.Locale
import kotlin.math.abs

/**
 * Foreground service that samples real-time power on a background HandlerThread and updates the
 * persistent status-bar notification with quick actions.
 */
class PowerMonitorService : Service() {
    private lateinit var workerThread: HandlerThread
    private lateinit var handler: Handler
    private lateinit var monitor: PowerMonitor
    private lateinit var nm: NotificationManager

    private val syncCallback: () -> Unit = {
        handler.removeCallbacks(notifyRefresh)
        handler.postDelayed(notifyRefresh, 250L)
    }

    private val notifyRefresh = Runnable {
        runCatching { nm.notify(NOTIFY_ID, buildNotification(monitor.state.value)) }
        FreezerWidgetProvider.requestUpdate(this@PowerMonitorService)
    }

    private var lastTickAt = 0L
    private var lastTickCharging: Boolean? = null
    private var lastNotifyAt = 0L
    private var lastNotifyPowerW = Double.NaN
    private var lastNotifyFrozen = -1
    private var lastNotifyCharging: Boolean? = null
    private var lastNotifyScreenOn: Boolean? = null

    private fun shouldPostNotify(now: Long, st: PowerLiveState, frozen: Int): Boolean {
        if (lastNotifyAt == 0L) return true
        if (lastNotifyFrozen != frozen || lastNotifyCharging != st.charging || lastNotifyScreenOn != st.screenOn) return true
        val powerDiff = if (lastNotifyPowerW.isNaN()) 999.0 else kotlin.math.abs(st.powerW - lastNotifyPowerW)
        if (powerDiff >= 0.20 && now - lastNotifyAt >= 5_000L) return true
        return now - lastNotifyAt >= 10_000L
    }

    private val ticker = object : Runnable {
        override fun run() {
            var delay = 3_000L
            runCatching {
                val now = System.currentTimeMillis()
                val gap = if (lastTickAt > 0L) now - lastTickAt else 0L
                lastTickAt = now
                // After deep sleep or OEM freeze gap, trigger Root-backed daemon CSV ingestion
                // so unplug / overnight stats sync even without opening the app UI.
                if (gap > 45_000L) {
                    dev.freezerx.app.root.RootFreezerController.get(this@PowerMonitorService).ingestDaemonPowerAsync()
                }
                val sample = monitor.sampleNow()
                if (lastTickCharging != null && lastTickCharging != sample.charging) {
                    dev.freezerx.app.root.RootFreezerController.get(this@PowerMonitorService).ingestDaemonPowerAsync()
                }
                lastTickCharging = sample.charging
                val st = monitor.state.value
                val frozen = ClientChannel.get().snapshot.value?.stats?.frozen ?: 0
                if (shouldPostNotify(now, st, frozen)) {
                    lastNotifyAt = now
                    lastNotifyPowerW = st.powerW
                    lastNotifyFrozen = frozen
                    lastNotifyCharging = st.charging
                    lastNotifyScreenOn = st.screenOn
                    nm.notify(NOTIFY_ID, buildNotification(st))
                }
                delay = if (sample.screenOn) 3_000L else 30_000L
            }
            handler.postDelayed(this, delay)
        }
    }

    override fun onCreate() {
        super.onCreate()
        workerThread = HandlerThread("freezerx-power-ticker").apply { start() }
        handler = Handler(workerThread.looper)
        monitor = PowerMonitor.get(this)
        nm = getSystemService(NotificationManager::class.java)
        ensureChannel()
        monitor.addSyncListener(syncCallback)
        ClientChannel.get().addSnapshotListener(syncCallback)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (android.os.Build.VERSION.SDK_INT >= 34) {
            startForeground(
                NOTIFY_ID,
                buildNotification(monitor.state.value),
                android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
            )
        } else {
            startForeground(NOTIFY_ID, buildNotification(monitor.state.value))
        }
        // Ensure RootFreezerController is alive whenever the service is revived in a fresh process,
        // so the micro-capsule & notification never get stuck showing ❄0 with a null snapshot.
        dev.freezerx.app.root.RootFreezerController.get(this).startAsync()
        if (monitor.state.value.overlayEnabled && !FloatingPowerOverlay.isShowing) {
            FloatingPowerOverlay.show(this)
        }
        isRunning = true
        handler.removeCallbacks(ticker)
        handler.post(ticker)
        return START_STICKY
    }

    override fun onDestroy() {
        isRunning = false
        monitor.removeSyncListener(syncCallback)
        ClientChannel.get().removeSnapshotListener(syncCallback)
        handler.removeCallbacks(notifyRefresh)
        handler.removeCallbacks(ticker)
        workerThread.quitSafely()
        if (!monitor.state.value.overlayEnabled) {
            FloatingPowerOverlay.hide()
        }
        super.onDestroy()
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        // Android 15+ prohibits re-starting an FGS from background after timeout; stop cleanly.
        stopSelf(startId)
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Keep power telemetry & floating overlay alive when the user swipes the UI card away (pre-API 34).
        if (android.os.Build.VERSION.SDK_INT < 34 &&
            (monitor.state.value.notificationEnabled || FloatingPowerOverlay.isShowing)
        ) {
            runCatching { start(applicationContext) }
        }
        super.onTaskRemoved(rootIntent)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun ensureChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            "实时功耗与冻结监控",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "在通知栏实时显示整机功耗、温度与已冻结应用数"
            setShowBadge(false)
        }
        nm.createNotificationChannel(channel)
    }

    private fun buildNotification(st: PowerLiveState): Notification {
        val channel = ClientChannel.get()
        val snap = channel.snapshot.value
        val frozen = snap?.stats?.frozen ?: 0
        val masterOn = channel.config.value.global.masterEnabled

        val wattText = if (st.charging) {
            String.format(Locale.US, "+%.2fW", abs(st.powerW))
        } else {
            String.format(Locale.US, "%.2fW", abs(st.powerW))
        }
        val title = if (st.charging) {
            "⚡ 充电 $wattText · ${st.level}% · ${String.format(Locale.US, "%.1f°C", st.tempC)}"
        } else {
            "⚡ $wattText · ❄️ 已冻 $frozen · ${String.format(Locale.US, "%.1f°C", st.tempC)}"
        }
        val cycle = st.activeCycle
        val subtitle = if (cycle != null) {
            "亮屏 ${formatShortDuration(cycle.screenOnMs)} (${String.format(Locale.US, "%.2fW", cycle.avgScreenOnW)}) · " +
                "息屏 ${formatShortDuration(cycle.screenOffMs)} (${String.format(Locale.US, "%.2fW", cycle.avgScreenOffW)})"
        } else {
            "电流 ${st.currentMa}mA · 电压 ${String.format(Locale.US, "%.2fV", st.voltageV)}"
        }

        val openApp = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val toggleMaster = PendingIntent.getBroadcast(
            this,
            1,
            Intent(this, NotificationActionReceiver::class.java).setAction(NotificationActionReceiver.ACTION_TOGGLE_MASTER),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val syncNow = PendingIntent.getBroadcast(
            this,
            2,
            Intent(this, NotificationActionReceiver::class.java).setAction(NotificationActionReceiver.ACTION_SYNC),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        val builder = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_lock_idle_charging)
            .setContentTitle(title)
            .setContentText(st.abnormalStandbyMessage ?: subtitle)
            .setCategory(Notification.CATEGORY_SERVICE)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openApp)
        if (android.os.Build.VERSION.SDK_INT >= 31) {
            builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        }
        builder
            .addAction(
                Notification.Action.Builder(
                    null,
                    if (masterOn) "暂停冻结" else "恢复冻结",
                    toggleMaster,
                ).build(),
            )
            .addAction(
                Notification.Action.Builder(null, "刷新状态", syncNow).build(),
            )
        return builder.build()
    }

    companion object {
        private const val CHANNEL_ID = "freezerx_power_live"
        private const val NOTIFY_ID = 1007
        const val ACTION_STOP = "dev.freezerx.app.STOP_MONITOR"

        @Volatile
        var isRunning: Boolean = false
            internal set

        fun start(context: Context) {
            context.startForegroundService(Intent(context, PowerMonitorService::class.java))
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, PowerMonitorService::class.java))
        }
    }
}

private val receiverExecutor = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
    Thread(r, "freezerx-receiver").apply { isDaemon = true }
}

class NotificationActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action
        val pending = goAsync()
        receiverExecutor.execute {
            try {
                val ctrl = dev.freezerx.app.root.RootFreezerController.get(context)
                ctrl.startAsync()
                val channel = ClientChannel.get()
                when (action) {
                    ACTION_TOGGLE_MASTER -> {
                        val nextEnabled = !channel.config.value.global.masterEnabled
                        channel.updateConfig { it.copy(global = it.global.copy(masterEnabled = nextEnabled)) }
                        if (!nextEnabled) ctrl.thawAll()
                        PowerMonitor.get(context).sampleNow(force = true)
                    }
                    ACTION_SYNC -> {
                        channel.send(ControlCommand(CommandType.SYNC))
                        ctrl.ingestDaemonPowerAsync()
                        PowerMonitor.get(context).sampleNow(force = true)
                    }
                }
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        const val ACTION_TOGGLE_MASTER = "dev.freezerx.app.ACTION_TOGGLE_MASTER"
        const val ACTION_SYNC = "dev.freezerx.app.ACTION_SYNC"
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val act = intent.action
        if (act != Intent.ACTION_BOOT_COMPLETED &&
            act != Intent.ACTION_MY_PACKAGE_REPLACED &&
            act != "android.intent.action.QUICKBOOT_POWERON"
        ) return
        // Start FGS synchronously inside onReceive while the broadcast FGS exemption is active on Android 14-16
        val st = PowerMonitor.get(context).state.value
        if (st.notificationEnabled || st.overlayEnabled) {
            runCatching { PowerMonitorService.start(context) }
        }
        dev.freezerx.app.root.RootFreezerController.get(context).startAsync()
    }
}

internal fun formatShortDuration(ms: Long): String {
    val totalMin = (ms / 60_000L).coerceAtLeast(0L)
    val h = totalMin / 60
    val m = totalMin % 60
    return if (h > 0) "${h}h${m}m" else "${m}m"
}
