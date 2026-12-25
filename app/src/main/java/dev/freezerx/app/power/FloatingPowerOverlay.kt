package dev.freezerx.app.power

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import dev.freezerx.app.channel.ClientChannel
import java.util.Locale
import kotlin.math.abs

/**
 * Ultra-compact frosted-glass micro-capsule positioned near the top punch-hole camera area.
 *
 * Uses a subtle translucent dark-frosted pill (`rgba(15,23,42,0.62)` + delicate `1px` light edge)
 * so the crisp `8sp` white monospace readout stays legible over ANY light or dark app/wallpaper
 * without jarring visual contrast. Tap to toggle compact (`1.4W · 32° · ❄6`) vs detailed
 * (`1.4W · 350mA · 32° · 46% · ❄6`); drag to reposition freely.
 */
object FloatingPowerOverlay {
    private val handler = Handler(Looper.getMainLooper())
    private var wm: WindowManager? = null
    private var view: TextView? = null
    private var appContext: Context? = null

    private const val PREF_OVERLAY = "freezerx_overlay_pos"
    private const val KEY_X = "pos_x"
    private const val KEY_Y = "pos_y"

    val isShowing: Boolean get() = view != null

    private val updater = object : Runnable {
        override fun run() {
            val tv = view ?: return
            val ctx = appContext ?: return
            val st = PowerMonitor.get(ctx).state.value
            val snap = ClientChannel.get().snapshot.value
            val w = String.format(Locale.US, "%s%.1fW", if (st.charging) "+" else "", abs(st.powerW))
            val chargingRelax = dev.freezerx.app.root.RootFreezerController.get(ctx).chargingRelax.value
            val frozenPart = when {
                snap == null -> "❄-"
                st.charging && chargingRelax && snap.stats.frozen == 0 -> "❄缓"
                else -> "❄${snap.stats.frozen}"
            }
            // Ultra-compact format (no extra spaces) so it fits cleanly between status-bar icons
            tv.text = String.format(Locale.US, "%s·%.0f°·%s", w, st.tempC, frozenPart)
            handler.postDelayed(this, 2_000L)
        }
    }

    fun show(context: Context): Boolean {
        if (!Settings.canDrawOverlays(context)) return false
        if (view != null) return true
        val ctx = context.applicationContext
        appContext = ctx
        val manager = ctx.getSystemService(WindowManager::class.java) ?: return false
        wm = manager

        // Fixed top-pinned, touch-transparent adaptive capsule (never blocks status bar pull-down)
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            x = 0
            y = 6
            if (Build.VERSION.SDK_INT >= 28) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

        val frostedBg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 999f
            setColor(Color.argb(162, 15, 23, 42))
            setStroke(1, Color.argb(68, 255, 255, 255))
        }

        val tv = TextView(ctx).apply {
            text = "--W·--°·❄-"
            setTextColor(Color.argb(242, 248, 250, 252))
            // Fixed adaptive DP font size & tight padding (~30% narrower to avoid speed-meter overlap)
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 7.0f)
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            setPadding(12, 3, 12, 3)
            background = frostedBg
        }
        view = tv
        return runCatching {
            manager.addView(tv, lp)
            handler.post(updater)
            true
        }.getOrElse {
            view = null
            false
        }
    }

    fun hide() {
        handler.removeCallbacks(updater)
        val tv = view ?: return
        runCatching { wm?.removeView(tv) }
        view = null
    }
}
