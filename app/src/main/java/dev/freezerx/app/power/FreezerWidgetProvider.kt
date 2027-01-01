package dev.freezerx.app.power

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import android.widget.Toast
import dev.freezerx.app.R
import dev.freezerx.app.channel.ClientChannel
import dev.freezerx.app.root.RootFreezerController
import dev.freezerx.app.ui.MainActivity
import java.util.Locale
import kotlin.math.abs

/**
 * Cross-ROM Home Screen AppWidget showing live frozen app count, power/temp, screen-on/off duration,
 * and one-tap Freeze Background / Thaw All actions.
 */
class FreezerWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        updateAll(context, appWidgetManager, appWidgetIds)
    }

    companion object {
        const val ACTION_WIDGET_FREEZE_BG = "dev.freezerx.app.ACTION_WIDGET_FREEZE_BG"
        const val ACTION_WIDGET_THAW_ALL = "dev.freezerx.app.ACTION_WIDGET_THAW_ALL"

        @Volatile
        private var lastUpdateTs = 0L

        fun requestUpdate(context: Context, force: Boolean = false) {
            val now = System.currentTimeMillis()
            if (!force && now - lastUpdateTs < 15_000L) return
            lastUpdateTs = now
            runCatching {
                val mgr = AppWidgetManager.getInstance(context)
                val ids = mgr.getAppWidgetIds(ComponentName(context, FreezerWidgetProvider::class.java))
                if (ids.isNotEmpty()) updateAll(context, mgr, ids)
            }
        }

        private fun updateAll(context: Context, mgr: AppWidgetManager, ids: IntArray) {
            val st = PowerMonitor.get(context).state.value
            val frozen = ClientChannel.get().snapshot.value?.stats?.frozen ?: 0
            val cycle = st.activeCycle
            val wattStr = if (st.charging) {
                String.format(Locale.US, "+%.2fW", abs(st.powerW))
            } else {
                String.format(Locale.US, "%.2fW", abs(st.powerW))
            }
            val powerLine = String.format(Locale.US, "%s · %.1f°C · %d%%", wattStr, st.tempC, st.level)
            val subLine = "亮屏 ${fmtShort(cycle?.screenOnMs ?: 0L)} · 息屏 ${fmtShort(cycle?.screenOffMs ?: 0L)}"

            val openIntent = PendingIntent.getActivity(
                context,
                100,
                Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val freezeIntent = PendingIntent.getBroadcast(
                context,
                101,
                Intent(context, WidgetActionReceiver::class.java).setAction(ACTION_WIDGET_FREEZE_BG),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val thawIntent = PendingIntent.getBroadcast(
                context,
                102,
                Intent(context, WidgetActionReceiver::class.java).setAction(ACTION_WIDGET_THAW_ALL),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )

            for (id in ids) {
                val rv = RemoteViews(context.packageName, R.layout.widget_freezer_status).apply {
                    setTextViewText(R.id.widget_title, "FreezerX · ❄️ $frozen")
                    setTextViewText(R.id.widget_power, powerLine)
                    setTextViewText(R.id.widget_subtitle, subLine)
                    setOnClickPendingIntent(R.id.widget_root, openIntent)
                    setOnClickPendingIntent(R.id.widget_btn_freeze, freezeIntent)
                    setOnClickPendingIntent(R.id.widget_btn_thaw, thawIntent)
                }
                mgr.updateAppWidget(id, rv)
            }
        }

        private fun fmtShort(ms: Long): String {
            val mins = (ms / 60_000L).coerceAtLeast(0L)
            val h = mins / 60L
            val m = mins % 60L
            return if (h > 0L) "${h}h${m}m" else "${m}m"
        }
    }
}

/** Non-exported receiver that handles privileged widget button PendingIntents safely. */
class WidgetActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            FreezerWidgetProvider.ACTION_WIDGET_FREEZE_BG -> {
                val pending = goAsync()
                Toast.makeText(context, "FreezerX：正在冻结全部后台", Toast.LENGTH_SHORT).show()
                Thread({
                    try {
                        val ctrl = RootFreezerController.get(context)
                        ctrl.startAsync()
                        ctrl.freezeAllBackgroundNow()
                        FreezerWidgetProvider.requestUpdate(context, force = true)
                    } finally {
                        pending.finish()
                    }
                }, "freezerx-widget-freeze").apply { isDaemon = true; start() }
            }
            FreezerWidgetProvider.ACTION_WIDGET_THAW_ALL -> {
                val pending = goAsync()
                Toast.makeText(context, "FreezerX：已触发一键全部解冻", Toast.LENGTH_SHORT).show()
                Thread({
                    try {
                        val ctrl = RootFreezerController.get(context)
                        ctrl.startAsync()
                        ctrl.sendDirectDaemonCmd("THAW_ALL")
                        FreezerWidgetProvider.requestUpdate(context, force = true)
                    } finally {
                        pending.finish()
                    }
                }, "freezerx-widget-thaw").apply { isDaemon = true; start() }
            }
        }
    }
}
