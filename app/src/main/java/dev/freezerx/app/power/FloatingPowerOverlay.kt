package dev.freezerx.app.power

import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.hardware.input.InputManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.util.TypedValue
import android.view.Display
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import dev.freezerx.app.channel.ClientChannel
import java.io.File
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.roundToInt

data class CapsuleConfig(
    val offsetX: Int = 0,
    val offsetY: Int = 6,
    val fontSizeDp: Float = 10.5f,
    val alphaPct: Int = 64,
    val showPower: Boolean = true,
    val showTemp: Boolean = true,
    val showFrozen: Boolean = true,
    val showCurrent: Boolean = false,
    val showRamPct: Boolean = false,
    val hideInLandscape: Boolean = true,
    val thermalColorAlert: Boolean = true,
)

/**
 * Ultra-compact customizable frosted-glass micro-capsule positioned near the top status bar.
 */
object FloatingPowerOverlay {
    private val handler = Handler(Looper.getMainLooper())
    private var wm: WindowManager? = null
    private var view: TextView? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private var appContext: Context? = null
    private var displayListener: DisplayManager.DisplayListener? = null
    private val ramExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "freezerx-overlay-ram").apply { isDaemon = true }
    }

    @Volatile
    private var cachedConfig: CapsuleConfig? = null
    @Volatile
    private var lastRamPct: Int = 0
    @Volatile
    private var lastRamReadAt: Long = 0L
    @Volatile
    private var lastCpuMaxGhz: Double = 0.0
    @Volatile
    private var lastCpuReadAt: Long = 0L

    private const val PREF_OVERLAY = "freezerx_overlay_pos"
    private const val KEY_X = "pos_x"
    private const val KEY_Y = "pos_y"
    private const val KEY_FONT = "font_dp"
    private const val KEY_ALPHA = "alpha_pct"
    private const val KEY_SHOW_POWER = "show_power"
    private const val KEY_SHOW_TEMP = "show_temp"
    private const val KEY_SHOW_FROZEN = "show_frozen"
    private const val KEY_SHOW_CURRENT = "show_current"
    private const val KEY_SHOW_RAM = "show_ram"
    private const val KEY_HIDE_LANDSCAPE = "hide_landscape"
    private const val KEY_THERMAL_ALERT = "thermal_color_alert"

    val isShowing: Boolean get() = view != null

    fun loadConfig(context: Context): CapsuleConfig {
        cachedConfig?.let { return it }
        val p = context.applicationContext.getSharedPreferences(PREF_OVERLAY, Context.MODE_PRIVATE)
        return CapsuleConfig(
            offsetX = p.getInt(KEY_X, 0).coerceIn(-240, 240),
            offsetY = p.getInt(KEY_Y, 6).coerceIn(0, 120),
            fontSizeDp = p.getFloat(KEY_FONT, 10.5f).coerceIn(5.5f, 14.0f),
            alphaPct = p.getInt(KEY_ALPHA, 64).coerceIn(20, 95),
            showPower = p.getBoolean(KEY_SHOW_POWER, true),
            showTemp = p.getBoolean(KEY_SHOW_TEMP, true),
            showFrozen = p.getBoolean(KEY_SHOW_FROZEN, true),
            showCurrent = p.getBoolean(KEY_SHOW_CURRENT, false),
            showRamPct = p.getBoolean(KEY_SHOW_RAM, false),
            hideInLandscape = p.getBoolean(KEY_HIDE_LANDSCAPE, true),
            thermalColorAlert = p.getBoolean(KEY_THERMAL_ALERT, true),
        ).also { cachedConfig = it }
    }

    fun saveAndApplyConfig(context: Context, cfg: CapsuleConfig) {
        val clamped = cfg.copy(
            offsetX = cfg.offsetX.coerceIn(-240, 240),
            offsetY = cfg.offsetY.coerceIn(0, 120),
            fontSizeDp = cfg.fontSizeDp.coerceIn(5.5f, 12.0f),
            alphaPct = cfg.alphaPct.coerceIn(20, 95),
        )
        cachedConfig = clamped
        context.applicationContext.getSharedPreferences(PREF_OVERLAY, Context.MODE_PRIVATE).edit()
            .putInt(KEY_X, clamped.offsetX)
            .putInt(KEY_Y, clamped.offsetY)
            .putFloat(KEY_FONT, clamped.fontSizeDp)
            .putInt(KEY_ALPHA, clamped.alphaPct)
            .putBoolean(KEY_SHOW_POWER, clamped.showPower)
            .putBoolean(KEY_SHOW_TEMP, clamped.showTemp)
            .putBoolean(KEY_SHOW_FROZEN, clamped.showFrozen)
            .putBoolean(KEY_SHOW_CURRENT, clamped.showCurrent)
            .putBoolean(KEY_SHOW_RAM, clamped.showRamPct)
            .putBoolean(KEY_HIDE_LANDSCAPE, clamped.hideInLandscape)
            .putBoolean(KEY_THERMAL_ALERT, clamped.thermalColorAlert)
            .apply()

        handler.post {
            val tv = view ?: return@post
            val lp = layoutParams ?: return@post
            val manager = wm ?: return@post
            val density = context.resources.displayMetrics.density
            lp.x = (clamped.offsetX * density).roundToInt()
            lp.y = (clamped.offsetY * density).roundToInt()
            tv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, clamped.fontSizeDp)
            tv.background = buildBackground(clamped.alphaPct)
            runCatching { manager.updateViewLayout(tv, lp) }
            handler.removeCallbacks(updater)
            handler.post(updater)
        }
    }

    private fun buildBackground(alphaPct: Int): GradientDrawable {
        val bgAlpha = ((alphaPct.coerceIn(20, 95) / 100.0) * 255).roundToInt()
        val strokeAlpha = (bgAlpha * 0.42).roundToInt().coerceIn(24, 120)
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 999f
            setColor(Color.argb(bgAlpha, 15, 23, 42))
            setStroke(1, Color.argb(strokeAlpha, 255, 255, 255))
        }
    }

    private fun readRamPercent(): Int {
        val now = System.currentTimeMillis()
        if (now - lastRamReadAt >= 6_000L) {
            lastRamReadAt = now
            ramExecutor.execute {
                var total = 0L
                var avail = 0L
                runCatching {
                    File("/proc/meminfo").forEachLine { line ->
                        when {
                            line.startsWith("MemTotal:") -> total = line.substringAfter(':').trim().substringBefore(' ').toLongOrNull() ?: 0L
                            line.startsWith("MemAvailable:") -> avail = line.substringAfter(':').trim().substringBefore(' ').toLongOrNull() ?: 0L
                        }
                    }
                }
                if (total > 0L) {
                    lastRamPct = (((total - avail).coerceAtLeast(0L) * 100.0) / total).roundToInt().coerceIn(0, 100)
                }
            }
        }
        return lastRamPct
    }

    private fun readMaxCpuGhz(): Double {
        val now = System.currentTimeMillis()
        if (now - lastCpuReadAt >= 3_000L) {
            lastCpuReadAt = now
            ramExecutor.execute {
                var maxKhz = 0L
                runCatching {
                    val cpuDir = File("/sys/devices/system/cpu")
                    cpuDir.listFiles()?.forEach { f ->
                        if (f.name.startsWith("cpu") && f.name.drop(3).all { it.isDigit() }) {
                            val freqFile = File(f, "cpufreq/scaling_cur_freq")
                            if (freqFile.canRead()) {
                                val khz = freqFile.readText().trim().toLongOrNull() ?: 0L
                                if (khz > maxKhz) maxKhz = khz
                            }
                        }
                    }
                }
                if (maxKhz > 0L) lastCpuMaxGhz = maxKhz / 1_000_000.0
            }
        }
        return lastCpuMaxGhz
    }

    private fun safeOverlayAlpha(ctx: Context): Float {
        val maxOpacity = if (Build.VERSION.SDK_INT >= 31) {
            runCatching {
                ctx.getSystemService(InputManager::class.java)?.maximumObscuringOpacityForTouch ?: 0.8f
            }.getOrDefault(0.8f)
        } else {
            0.8f
        }
        return minOf(0.78f, (maxOpacity - 0.02f).coerceAtLeast(0.1f))
    }

    private fun isDisplayLandscape(ctx: Context): Boolean {
        if (Build.VERSION.SDK_INT >= 30) {
            runCatching {
                val bounds = (wm ?: ctx.getSystemService(WindowManager::class.java))?.currentWindowMetrics?.bounds
                if (bounds != null && bounds.width() > 0 && bounds.height() > 0) {
                    return bounds.width() > bounds.height()
                }
            }
        }
        val m = ctx.resources.displayMetrics
        return m.widthPixels > m.heightPixels
    }

    private val updater = object : Runnable {
        override fun run() {
            val tv = view ?: return
            val ctx = appContext ?: return
            if (!Settings.canDrawOverlays(ctx)) {
                hide()
                return
            }
            val pm = ctx.getSystemService(PowerManager::class.java)
            if (pm != null && !pm.isInteractive) {
                // Pause periodic timer while screen is off; syncCallback / screen-on will wake updater
                return
            }
            val cfg = loadConfig(ctx)
            val rootCtrl = dev.freezerx.app.root.RootFreezerController.get(ctx)
            val hasPro = dev.freezerx.app.license.LicenseManager.get(ctx).state.value.hasProAccess
            val gameBarActive = hasPro && rootCtrl.gameFocusActive.value
            val isLandscape = isDisplayLandscape(ctx)
            if (cfg.hideInLandscape && isLandscape && !gameBarActive) {
                // Set BOTH View visibility/alpha AND WindowManager.LayoutParams.alpha=0f so Android 12-17
                // InputDispatcher never counts an invisible overlay toward maximumObscuringOpacityForTouch.
                if (tv.visibility != View.INVISIBLE) tv.visibility = View.INVISIBLE
                if (tv.alpha != 0f) tv.alpha = 0f
                layoutParams?.let { lp ->
                    if (lp.alpha != 0f) {
                        lp.alpha = 0f
                        runCatching { wm?.updateViewLayout(tv, lp) }
                    }
                }
                handler.postDelayed(this, 2_000L)
                return
            }
            if (!tv.isAttachedToWindow || tv.parent == null) {
                layoutParams?.let { lp ->
                    lp.alpha = safeOverlayAlpha(ctx)
                    runCatching { wm?.addView(tv, lp) }
                }
            }
            val targetAlpha = safeOverlayAlpha(ctx)
            val wasHidden = tv.visibility != View.VISIBLE || tv.alpha < 0.99f || (layoutParams?.alpha ?: 0f) < 0.01f
            if (tv.visibility != View.VISIBLE) tv.visibility = View.VISIBLE
            if (tv.alpha != 1f) tv.alpha = 1f
            if (wasHidden) {
                layoutParams?.let { lp ->
                    lp.alpha = targetAlpha
                    runCatching { wm?.updateViewLayout(tv, lp) }
                }
            }

            val st = PowerMonitor.get(ctx).state.value
            val snap = ClientChannel.get().snapshot.value
            val parts = ArrayList<String>(6)
            if (gameBarActive) {
                parts += "🎮"
                parts += String.format(Locale.US, "%s%.1fW", if (st.charging) "+" else "", abs(st.powerW))
                parts += String.format(Locale.US, "%.0f°", st.tempC)
                val ghz = readMaxCpuGhz()
                if (ghz > 0.1) parts += String.format(Locale.US, "%.1fG", ghz)
                parts += "R${readRamPercent()}%"
                parts += "❄${snap?.stats?.frozen ?: 0}"
            } else {
                if (cfg.showPower) {
                    parts += String.format(Locale.US, "%s%.1fW", if (st.charging) "+" else "", abs(st.powerW))
                }
                if (hasPro && cfg.showCurrent) {
                    parts += "${abs(st.currentMa)}mA"
                }
                if (cfg.showTemp) {
                    parts += String.format(Locale.US, "%.0f°", st.tempC)
                }
                if (hasPro && cfg.showRamPct) {
                    parts += "R${readRamPercent()}%"
                }
                if (cfg.showFrozen || parts.isEmpty()) {
                    val chargingRelax = rootCtrl.chargingRelax.value
                    parts += when {
                        snap == null -> "❄-"
                        st.charging && chargingRelax && snap.stats.frozen == 0 -> "❄缓"
                        else -> "❄${snap.stats.frozen}"
                    }
                }
            }
            tv.text = parts.joinToString("·")
            val textColor = if (hasPro && (cfg.thermalColorAlert || gameBarActive)) {
                when {
                    st.tempC >= 42.0 -> Color.argb(250, 255, 107, 107)
                    !st.charging && abs(st.powerW) >= 6.0 -> Color.argb(250, 251, 191, 36)
                    else -> Color.argb(242, 248, 250, 252)
                }
            } else {
                Color.argb(242, 248, 250, 252)
            }
            tv.setTextColor(textColor)
            handler.postDelayed(this, 2_000L)
        }
    }

    private val syncCallback: () -> Unit = { refreshNow() }

    /** Immediately refreshes micro-capsule text on the main thread when PowerMonitor or ClientChannel updates. */
    fun refreshNow() {
        if (view == null) return
        handler.removeCallbacks(updater)
        handler.post(updater)
    }

    fun show(context: Context): Boolean {
        if (!Settings.canDrawOverlays(context)) return false
        val ctx = context.applicationContext
        if (Looper.myLooper() != Looper.getMainLooper()) {
            handler.post { show(ctx) }
            return true
        }
        if (view != null) return true
        appContext = ctx
        val manager = ctx.getSystemService(WindowManager::class.java) ?: return false
        wm = manager
        val cfg = loadConfig(ctx)
        val density = ctx.resources.displayMetrics.density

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
            x = (cfg.offsetX * density).roundToInt()
            y = (cfg.offsetY * density).roundToInt()
            // Stay below Android 12+ InputManager.getMaximumObscuringOpacityForTouch()
            // so untrusted-touch protection NEVER blocks clicks on underlying apps or dialogs.
            alpha = safeOverlayAlpha(ctx)
            if (Build.VERSION.SDK_INT >= 30) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            } else if (Build.VERSION.SDK_INT >= 28) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        layoutParams = lp

        val padH = (4f * density).roundToInt().coerceAtLeast(6)
        val padV = (1f * density).roundToInt().coerceAtLeast(2)
        val tv = TextView(ctx).apply {
            text = "--W·--°·❄-"
            setTextColor(Color.argb(242, 248, 250, 252))
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, cfg.fontSizeDp)
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            setPadding(padH, padV, padH, padV)
            background = buildBackground(cfg.alphaPct)
        }
        view = tv
        return runCatching {
            manager.addView(tv, lp)
            PowerMonitor.get(ctx).addSyncListener(syncCallback)
            ClientChannel.get().addSnapshotListener(syncCallback)
            val dm = ctx.getSystemService(DisplayManager::class.java)
            if (dm != null && displayListener == null) {
                val listener = object : DisplayManager.DisplayListener {
                    override fun onDisplayAdded(displayId: Int) = Unit
                    override fun onDisplayRemoved(displayId: Int) = Unit
                    override fun onDisplayChanged(displayId: Int) {
                        if (displayId == Display.DEFAULT_DISPLAY) refreshNow()
                    }
                }
                displayListener = listener
                dm.registerDisplayListener(listener, handler)
            }
            handler.post(updater)
            true
        }.getOrElse {
            view = null
            layoutParams = null
            false
        }
    }

    fun hide() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            handler.post { hide() }
            return
        }
        appContext?.let { ctx ->
            runCatching { PowerMonitor.get(ctx).removeSyncListener(syncCallback) }
            runCatching { ClientChannel.get().removeSnapshotListener(syncCallback) }
            displayListener?.let { l ->
                runCatching { ctx.getSystemService(DisplayManager::class.java)?.unregisterDisplayListener(l) }
            }
            displayListener = null
        }
        handler.removeCallbacks(updater)
        val tv = view ?: return
        runCatching { wm?.removeView(tv) }
        view = null
        layoutParams = null
    }
}
