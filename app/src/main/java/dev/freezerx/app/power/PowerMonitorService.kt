package dev.freezerx.app.power

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.Icon
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import dev.freezerx.app.channel.ClientChannel
import dev.freezerx.app.ui.MainActivity
import dev.freezerx.common.ipc.CommandType
import dev.freezerx.common.ipc.ControlCommand
import java.util.Locale
import kotlin.math.abs

/**
 * Foreground service that samples real-time power at low overhead and updates the persistent
 * status-bar notification (with optional dynamic live-watt status bar icon and quick actions).
 */
class PowerMonitorService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var monitor: PowerMonitor
    private lateinit var nm: NotificationManager

    private val ticker = object : Runnable {
        override fun run() {
            val sample = monitor.sampleNow()
            val st = monitor.state.value
            nm.notify(NOTIFY_ID, buildNotification(st))
            val delay = if (sample.screenOn) 3_000L else 30_000L
            handler.postDelayed(this, delay)
        }
    }

    override fun onCreate() {
        super.onCreate()
        monitor = PowerMonitor.get(this)
        nm = getSystemService(NotificationManager::class.java)
        ensureChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        startForeground(NOTIFY_ID, buildNotification(monitor.state.value))
        // Ensure RootFreezerController is alive whenever the service is revived in a fresh process,
        // so the micro-capsule & notification never get stuck showing ❄0 with a null snapshot.
        dev.freezerx.app.root.RootFreezerController.get(this).startAsync()
        if (monitor.state.value.overlayEnabled && !FloatingPowerOverlay.isShowing) {
            FloatingPowerOverlay.show(this)
        }
        handler.removeCallbacks(ticker)
        handler.post(ticker)
        return START_STICKY
    }

    override fun onDestroy() {
        handler.removeCallbacks(ticker)
        if (!monitor.state.value.overlayEnabled) {
            FloatingPowerOverlay.hide()
        }
        super.onDestroy()
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        // Defensive fallback on OEM ROMs: cleanly stop and re-start if a foreground timeout ever fires.
        stopSelf(startId)
        if (monitor.state.value.notificationEnabled || monitor.state.value.overlayEnabled) {
            runCatching { start(applicationContext) }
        }
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Keep power telemetry & floating overlay alive when the user swipes the UI card away.
        if (monitor.state.value.notificationEnabled || FloatingPowerOverlay.isShowing) {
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
            Intent(this, MainActivity::class.java),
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
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openApp)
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

    private fun renderWattIcon(watts: Double): Icon {
        val text = if (watts >= 10.0) String.format(Locale.US, "%.0fW", watts) else String.format(Locale.US, "%.1f", watts)
        val size = 72
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textSize = if (text.length <= 3) 40f else 32f
        }
        val y = (size / 2f) - ((paint.descent() + paint.ascent()) / 2f)
        canvas.drawText(text, size / 2f, y, paint)
        return Icon.createWithBitmap(bmp)
    }

    companion object {
        private const val CHANNEL_ID = "freezerx_power_live"
        private const val NOTIFY_ID = 1007
        const val ACTION_STOP = "dev.freezerx.app.STOP_MONITOR"

        fun start(context: Context) {
            context.startForegroundService(Intent(context, PowerMonitorService::class.java))
        }

        fun stop(context: Context) {
            context.startService(Intent(context, PowerMonitorService::class.java).setAction(ACTION_STOP))
        }
    }
}

class NotificationActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        dev.freezerx.app.root.RootFreezerController.get(context).startAsync()
        val channel = ClientChannel.get()
        when (intent.action) {
            ACTION_TOGGLE_MASTER -> {
                channel.updateConfig { it.copy(global = it.global.copy(masterEnabled = !it.global.masterEnabled)) }
            }
            ACTION_SYNC -> {
                channel.send(ControlCommand(CommandType.SYNC))
                PowerMonitor.get(context).sampleNow()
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
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        dev.freezerx.app.root.RootFreezerController.get(context).startAsync()
        val st = PowerMonitor.get(context).state.value
        if (st.notificationEnabled || st.overlayEnabled) {
            runCatching { PowerMonitorService.start(context) }
        }
    }
}

internal fun formatShortDuration(ms: Long): String {
    val totalMin = (ms / 60_000L).coerceAtLeast(0L)
    val h = totalMin / 60
    val m = totalMin % 60
    return if (h > 0) "${h}h${m}m" else "${m}m"
}
