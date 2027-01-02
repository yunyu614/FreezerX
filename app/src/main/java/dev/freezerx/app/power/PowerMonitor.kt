package dev.freezerx.app.power

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.display.DisplayManager
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.view.Display
import dev.freezerx.app.channel.ClientChannel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.abs
import kotlin.math.roundToInt

/** Daily aggregated screen-on / screen-off average drain for the 7-day trend bar chart. */
data class DailyPowerTrend(
    val dayLabel: String,
    val avgScreenOnW: Double,
    val avgScreenOffW: Double,
    val screenOnMs: Long,
)

/** Live telemetry state observed by the UI and the persistent notification bar. */
data class PowerLiveState(
    val powerW: Double = 0.0,
    val peakChargeW: Double = 0.0,
    val currentMa: Int = 0,
    val voltageV: Double = 0.0,
    val tempC: Double = 0.0,
    val level: Int = 0,
    val charging: Boolean = false,
    val screenOn: Boolean = true,
    val cycleCount: Int = -1,
    val chargeFullMah: Int = -1,
    val chargeDesignMah: Int = -1,
    val activeCycle: ChargeCycleRecord? = null,
    val recentSamples: List<PowerSample> = emptyList(),
    val recentSlices: List<AppUsageSlice> = emptyList(),
    val historyCycles: List<ChargeCycleRecord> = emptyList(),
    val dailyTrends: List<DailyPowerTrend> = emptyList(),
    val dualCellEnabled: Boolean = false,
    val notificationEnabled: Boolean = false,
    val overlayEnabled: Boolean = false,
    val statusBarWattIcon: Boolean = false,
    val standbyAlertEnabled: Boolean = true,
    val abnormalStandbyMessage: String? = null,
    val lowBatteryAutoExtreme: Boolean = false,
    val lowBatteryThreshold: Int = 20,
    val nightAutoExtreme: Boolean = false,
    val highTempAutoExtreme: Boolean = true,
    val mobileDataAutoTighten: Boolean = false,
    val autoExtremeActive: Boolean = false,
    val autoExtremeReason: String = "",
) {
    val healthPercent: Int?
        get() = if (chargeFullMah > 0 && chargeDesignMah > 0) {
            ((chargeFullMah * 100.0) / chargeDesignMah).roundToInt().coerceIn(1, 105)
        } else null
}

/**
 * Samples real-time battery power, integrates energy into discharge cycles and per-app foreground
 * slices, and exposes live + historical power telemetry for charts and notifications.
 */
class PowerMonitor private constructor(private val context: Context) {
    private val prefs = context.getSharedPreferences("freezerx_power_prefs", Context.MODE_PRIVATE)
    private val db = PowerDatabase(context)
    private val batteryManager = context.getSystemService(BatteryManager::class.java)
    private val powerManager = context.getSystemService(PowerManager::class.java)
    private val displayManager = context.getSystemService(DisplayManager::class.java)

    private val _state = MutableStateFlow(
        PowerLiveState(
            dualCellEnabled = prefs.getBoolean(KEY_DUAL_CELL, false),
            notificationEnabled = prefs.getBoolean(KEY_NOTIFY, false),
            overlayEnabled = prefs.getBoolean(KEY_OVERLAY, false),
            statusBarWattIcon = false,
            standbyAlertEnabled = prefs.getBoolean(KEY_STANDBY_ALERT, true),
            lowBatteryAutoExtreme = prefs.getBoolean(KEY_LOW_BATT_AUTO, false),
            lowBatteryThreshold = prefs.getInt(KEY_LOW_BATT_THRESH, 20).coerceIn(10, 40),
            nightAutoExtreme = prefs.getBoolean(KEY_NIGHT_AUTO, false),
            highTempAutoExtreme = prefs.getBoolean(KEY_HIGH_TEMP_AUTO, true),
            mobileDataAutoTighten = prefs.getBoolean(KEY_MOBILE_DATA_AUTO, false),
            autoExtremeActive = prefs.getBoolean(KEY_AUTO_EXTREME_ACTIVE, false),
        ),
    )
    val state: StateFlow<PowerLiveState> = _state.asStateFlow()

    @Volatile
    private var lastSampleTs = 0L

    @Volatile
    private var lastSampleScreenOn: Boolean? = null

    @Volatile
    private var lastSamplePowerMw: Int = 0

    @Volatile
    private var lastSampleChargeUah: Long = 0L

    @Volatile
    private var lastSampleBootMs: Long = 0L

    @Volatile
    private var lastSampleCharging: Boolean? = null

    @Volatile
    private var unplugPendingSince: Long = 0L

    @Volatile
    private var unplugPendingLevel: Int = -1

    @Volatile
    private var lastScreenStateSyncTs: Long = 0L

    @Volatile
    private var cycleLoaded = false

    @Volatile
    private var lastSample: PowerSample? = null

    /** Exact [start, end] intervals already credited by live sampleNow(), persisted across restarts so Deep Doze gaps are never swallowed. */
    private val liveCoveredIntervals = ArrayDeque<Pair<Long, Long>>()
    private var lastIntervalsPersistTs = 0L

    private fun recordLiveCoveredInterval(startTs: Long, endTs: Long, forcePersist: Boolean = false) {
        if (endTs <= startTs) return
        val cutoff = endTs - 48L * 3_600_000L
        while (liveCoveredIntervals.isNotEmpty() && liveCoveredIntervals.first().second < cutoff) {
            liveCoveredIntervals.removeFirst()
        }
        val lastInterval = liveCoveredIntervals.lastOrNull()
        if (lastInterval != null && startTs <= lastInterval.second + 5_000L) {
            liveCoveredIntervals[liveCoveredIntervals.lastIndex] = lastInterval.first to maxOf(lastInterval.second, endTs)
        } else {
            liveCoveredIntervals.addLast(startTs to endTs)
            while (liveCoveredIntervals.size > MAX_COVERED_INTERVALS) {
                liveCoveredIntervals.removeFirst()
            }
        }
        if (forcePersist || endTs - lastIntervalsPersistTs >= 30_000L) {
            lastIntervalsPersistTs = endTs
            prefs.edit().putString(KEY_LIVE_COVERED_INTERVALS, serializeIntervals(liveCoveredIntervals)).apply()
        }
    }

    /** Authoritative screen-on detection: respects DisplayManager (DOZE/AOD = off) + PowerManager. */
    private fun queryCurrentScreenOn(): Boolean {
        val displayState = runCatching {
            displayManager?.getDisplay(Display.DEFAULT_DISPLAY)?.state
        }.getOrNull()
        if (displayState != null) {
            return when (displayState) {
                Display.STATE_ON, Display.STATE_VR -> true
                Display.STATE_OFF, Display.STATE_DOZE, Display.STATE_DOZE_SUSPEND, Display.STATE_ON_SUSPEND -> false
                else -> powerManager?.isInteractive != false
            }
        }
        return powerManager?.isInteractive != false
    }

    private val syncListeners = java.util.concurrent.CopyOnWriteArrayList<() -> Unit>()

    fun addSyncListener(listener: () -> Unit) {
        if (!syncListeners.contains(listener)) syncListeners += listener
    }

    fun removeSyncListener(listener: () -> Unit) {
        syncListeners.remove(listener)
    }

    private fun notifySyncListeners() {
        for (l in syncListeners) runCatching { l() }
    }

    @Volatile
    private var currentCycle: ChargeCycleRecord? = null

    @Volatile
    private var activeSlicePkg: String? = null
    private var activeSliceStartTs = 0L
    private var activeSliceEnergyMwh = 0.0
    private var activeSlicePowerSum = 0L
    private var activeSliceTempSum = 0L
    private var activeSliceCount = 0

    private var highStandbySince = 0L
    private var lastPruneTs = 0L
    private var lastSceneCheckTs = 0L
    private var lastCyclesQueryTs = 0L
    private var lastSlicesRefreshTs = 0L
    private var cachedCycles: List<ChargeCycleRecord> = emptyList()
    private var cachedTrends: List<DailyPowerTrend> = emptyList()
    /** In-memory ring buffer for live samples so 3s sampleNow() never scans 6h SQLite rows. */
    private val memSamples = ArrayDeque<PowerSample>(256)
    @Volatile
    private var memSamplesBootstrapped = false

    private val workerExecutor = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
        Thread(r, "freezerx-power-io").apply { isDaemon = true }
    }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent) {
            val action = intent.action
            val pending = goAsync()
            workerExecutor.execute {
                try {
                    when (action) {
                        Intent.ACTION_POWER_DISCONNECTED -> {
                            finalizeCurrentSlice(System.currentTimeMillis())
                            // Route through unified 15s unplug debounce in sampleNow() instead of wiping immediately
                            sampleNow(force = true)
                        }
                        Intent.ACTION_POWER_CONNECTED -> {
                            finalizeCurrentSlice(System.currentTimeMillis())
                            sampleNow(force = true)
                        }
                        Intent.ACTION_SCREEN_OFF -> {
                            finalizeCurrentSlice(System.currentTimeMillis())
                            highStandbySince = 0L
                            dev.freezerx.app.root.RootFreezerController.get(context).notifyScreenState(false)
                            sampleNow(force = true, overrideScreenOn = false)
                        }
                        Intent.ACTION_SCREEN_ON -> {
                            highStandbySince = 0L
                            dev.freezerx.app.root.RootFreezerController.get(context).notifyScreenState(true)
                            sampleNow(force = true, overrideScreenOn = true)
                        }
                        else -> sampleNow()
                    }
                } finally {
                    pending.finish()
                }
            }
        }
    }

    init {
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_POWER_CONNECTED)
            addAction(Intent.ACTION_POWER_DISCONNECTED)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
        }
        runCatching {
            if (Build.VERSION.SDK_INT >= 33) {
                context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("UnspecifiedRegisterReceiverFlag")
                context.registerReceiver(receiver, filter)
            }
        }
        workerExecutor.execute {
            val latestCycles = db.queryCycles(30)
            val restoredIntervals = deserializeIntervals(prefs.getString(KEY_LIVE_COVERED_INTERVALS, null))
            val cutoff = System.currentTimeMillis() - 48L * 3_600_000L
            synchronized(this) {
                currentCycle = latestCycles.firstOrNull()
                cycleLoaded = true
                liveCoveredIntervals.clear()
                restoredIntervals.filter { it.second >= cutoff }.takeLast(MAX_COVERED_INTERVALS).forEach {
                    liveCoveredIntervals.addLast(it)
                }
            }
            _state.value = _state.value.copy(
                activeCycle = currentCycle,
                historyCycles = latestCycles,
                dailyTrends = buildDailyTrends(latestCycles),
            )
            val screenOn = queryCurrentScreenOn()
            dev.freezerx.app.root.RootFreezerController.get(context).notifyScreenState(screenOn)
            sampleNow()
        }
    }

    private fun ensureCycleLoaded() {
        if (!cycleLoaded) {
            currentCycle = db.queryCycles(1).firstOrNull()
            cycleLoaded = true
        }
    }

    fun setDualCell(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_DUAL_CELL, enabled).apply()
        _state.value = _state.value.copy(dualCellEnabled = enabled)
        dev.freezerx.app.root.RootFreezerController.get(context).syncConfigNow()
        workerExecutor.execute { sampleNow(force = true) }
    }

    fun setNotificationEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_NOTIFY, enabled).apply()
        _state.value = _state.value.copy(notificationEnabled = enabled)
        dev.freezerx.app.root.RootFreezerController.get(context).syncConfigNow()
    }

    fun setOverlayEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_OVERLAY, enabled).apply()
        _state.value = _state.value.copy(overlayEnabled = enabled)
        dev.freezerx.app.root.RootFreezerController.get(context).syncConfigNow()
    }

    /** Ingests continuous power samples recorded by freezerx-daemon while the app was closed. */
    fun ingestDaemonPowerLog() {
        val file = java.io.File("/data/adb/freezerx/power_samples.csv")
        if (!file.canRead()) return
        runCatching {
            file.useLines { lines -> ingestDaemonPowerLines(lines) }
        }
    }

    /** Ingests daemon CSV lines read via Root and integrates missed screen-off / Deep Doze periods into activeCycle. */
    @Synchronized
    fun ingestDaemonPowerLines(lines: Sequence<String>) {
        val lastIngested = prefs.getLong(KEY_LAST_DAEMON_TS, 0L)
        var maxTs = lastIngested
        var prevTs = lastIngested
        var prevCharging = prefs.getBoolean(KEY_LAST_DAEMON_CHARGING, false)
        var prevPowerMw = prefs.getInt(KEY_LAST_DAEMON_POWER_MW, 0)
        var prevChargeUah = prefs.getLong(KEY_LAST_DAEMON_CHARGE_UAH, 0L)
        var prevBootMs = prefs.getLong(KEY_LAST_DAEMON_BOOT_MS, 0L)
        var unplugCandidateTs = 0L
        var unplugCandidateLevel = -1
        val bootWallMs = System.currentTimeMillis() - android.os.SystemClock.elapsedRealtime()
        var prevScreenOn: Boolean? = if (prefs.contains(KEY_LAST_DAEMON_SCREEN_ON)) {
            prefs.getBoolean(KEY_LAST_DAEMON_SCREEN_ON, true)
        } else {
            null
        }
        var cycle = currentCycle
        var cycleChanged = false
        // Use exact persisted [start, end] live-covered intervals (NEVER a 0..now scalar watermark!)
        val coveredSnapshot = liveCoveredIntervals.toList()
        val uidPkgCache = HashMap<Int, String?>()
        val pm = context.packageManager

        var slicePkg: String? = null
        var sliceStartTs = 0L
        var sliceEndTs = 0L
        var sliceEnergyMwh = 0.0
        var slicePowerSum = 0L
        var sliceTempSum = 0L
        var sliceCount = 0

        fun flushDaemonSlice() {
            val pkg = slicePkg
            if (pkg != null && sliceCount > 0 && sliceEndTs > sliceStartTs) {
                db.insertSlice(
                    AppUsageSlice(
                        startTs = sliceStartTs,
                        endTs = sliceEndTs,
                        packageName = pkg,
                        avgPowerMw = (slicePowerSum / sliceCount).toInt(),
                        energyMwh = sliceEnergyMwh,
                        avgTempDeciC = (sliceTempSum / sliceCount).toInt(),
                    ),
                )
            }
            slicePkg = null
            sliceStartTs = 0L
            sliceEndTs = 0L
            sliceEnergyMwh = 0.0
            slicePowerSum = 0L
            sliceTempSum = 0L
            sliceCount = 0
        }

        val txOk = runCatching {
            db.runInTransaction {
                for (line in lines) {
                    val p = line.split(',')
                    if (p.size < 9) continue
                    val ts = p[0].toLongOrNull() ?: continue
                    if (ts <= lastIngested) continue
                    val level = p[1].toIntOrNull() ?: 0
                    val powerMw = p[2].toIntOrNull() ?: 0
                    val currentMa = p[3].toIntOrNull() ?: 0
                    val voltageMv = p[4].toIntOrNull() ?: 3850
                    val tempDeciC = p[5].toIntOrNull() ?: 300
                    val screenOn = p[6] == "1"
                    val charging = p[7] == "1"
                    val frozenCount = p[8].toIntOrNull() ?: 0
                    val fgUid = p.getOrNull(9)?.toIntOrNull() ?: -1
                    val chargeUah = p.getOrNull(10)?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L
                    val bootMs = p.getOrNull(11)?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L
                    val fgPkg = if (screenOn && fgUid >= 10_000) {
                        uidPkgCache.getOrPut(fgUid) {
                            runCatching { pm.getPackagesForUid(fgUid % 100_000)?.firstOrNull() }.getOrNull()
                        }
                    } else {
                        null
                    }

                    // Compute net uncovered duration for [prevTs, ts] against live-covered intervals so a
                    // post-wake daemon sample landing within ±3s of sampleNow() NEVER swallows an 8h Deep Doze gap!
                    val pointOverlapped = coveredSnapshot.any { (s, e) ->
                        ts in (s - 3_000L)..(e + 3_000L)
                    }
                    val uncoveredMs = if (prevTs in 1 until ts) {
                        uncoveredDurationMs(prevTs, ts, coveredSnapshot)
                    } else {
                        0L
                    }
                    if (!pointOverlapped) {
                        db.insertSample(
                            PowerSample(
                                timestamp = ts,
                                level = level,
                                powerMw = powerMw,
                                currentMa = currentMa,
                                voltageMv = voltageMv,
                                tempDeciC = tempDeciC,
                                screenOn = screenOn,
                                charging = charging,
                                foregroundPackage = fgPkg,
                                frozenCount = frozenCount,
                            ),
                        )
                    }
                    if (!pointOverlapped || uncoveredMs > 5_000L) {
                        val debouncedUnplug = if (charging) {
                            unplugCandidateTs = 0L
                            unplugCandidateLevel = -1
                            false
                        } else if (prevCharging) {
                            unplugCandidateTs = ts
                            unplugCandidateLevel = level
                            false
                        } else if (unplugCandidateTs > 0L) {
                            val elapsed = ts - unplugCandidateTs
                            val dropped = unplugCandidateLevel > 0 && level < unplugCandidateLevel
                            if (elapsed >= 15_000L || dropped) {
                                unplugCandidateTs = 0L
                                unplugCandidateLevel = -1
                                true
                            } else {
                                false
                            }
                        } else {
                            false
                        }

                        if (debouncedUnplug) {
                            flushDaemonSlice()
                            val existing = cycle
                            val alreadyFresh = existing != null && kotlin.math.abs(ts - existing.startTs) < 120_000L
                            if (!alreadyFresh) {
                                val reuseId = if (existing != null && (existing.screenOnMs + existing.screenOffMs) < 60_000L) {
                                    existing.id
                                } else {
                                    0L
                                }
                                val fresh = ChargeCycleRecord(
                                    id = reuseId,
                                    startTs = ts,
                                    endTs = ts,
                                    startLevel = level,
                                    endLevel = level,
                                    screenOnMs = 0,
                                    screenOffMs = 0,
                                    screenOnMwh = 0.0,
                                    screenOffMwh = 0.0,
                                    maxTempDeciC = tempDeciC,
                                )
                                val newId = db.saveCycle(fresh)
                                cycle = fresh.copy(id = newId)
                                cycleChanged = true
                            }
                        } else if (!charging && prevTs in 1 until ts && uncoveredMs > 0L) {
                            val intervalScreenOn = prevScreenOn ?: screenOn
                            // Never credit powered-off duration across a reboot into screenOffMs
                            val crossedRebootByBoot = prevBootMs > 0L && bootMs > 0L && bootMs < prevBootMs
                            val crossedRebootByWall = prevTs < bootWallMs && ts >= bootWallMs
                            val crossedReboot = crossedRebootByBoot || crossedRebootByWall
                            // Guard against NTP wall-clock jumps using monotonic boot_ms delta when on same boot
                            val ntpGuardedUncovered = if (!crossedReboot && prevBootMs > 0L && bootMs > prevBootMs) {
                                val bootDelta = bootMs - prevBootMs
                                uncoveredMs.coerceAtMost(bootDelta + 2_000L)
                            } else {
                                uncoveredMs
                            }
                            val effectiveUncovered = if (crossedReboot) {
                                if (crossedRebootByBoot) 0L else (ts - bootWallMs).coerceAtMost(ntpGuardedUncovered)
                            } else {
                                ntpGuardedUncovered
                            }
                            // During deep hardware sleep (screen OFF), the SoC suspends all processes for 30m..hours;
                            // NEVER truncate real screen-off deep-sleep gaps to 3-10 minutes!
                            val maxGap = if (intervalScreenOn) 300_000L else 12L * 3_600_000L
                            val gapMs = effectiveUncovered.coerceAtMost(maxGap)
                            if (gapMs > 0L) {
                                val base = cycle ?: run {
                                    val fresh = ChargeCycleRecord(
                                        id = 0,
                                        startTs = prevTs,
                                        endTs = prevTs,
                                        startLevel = level,
                                        endLevel = level,
                                        screenOnMs = 0,
                                        screenOffMs = 0,
                                        screenOnMwh = 0.0,
                                        screenOffMwh = 0.0,
                                        maxTempDeciC = tempDeciC,
                                    )
                                    val newId = db.saveCycle(fresh)
                                    fresh.copy(id = newId)
                                }
                                val effVoltageMv = if (_state.value.dualCellEnabled && voltageMv < 6_000) voltageMv * 2 else voltageMv
                                val energyMwh = computeIntervalEnergyMwh(
                                    intervalScreenOn = intervalScreenOn,
                                    currentScreenOn = screenOn,
                                    prevPowerMw = prevPowerMw,
                                    currentPowerMw = powerMw.coerceAtLeast(0),
                                    prevChargeUah = if (crossedReboot) 0L else prevChargeUah,
                                    currentChargeUah = chargeUah,
                                    effectiveVoltageMv = effVoltageMv,
                                    gapMs = gapMs,
                                )
                                val effPowerMw = if (gapMs > 0L) {
                                    (energyMwh / (gapMs / 3_600_000.0)).roundToInt().coerceAtLeast(0)
                                } else {
                                    0
                                }
                                cycle = base.copy(
                                    endTs = maxOf(base.endTs, ts),
                                    endLevel = level,
                                    screenOnMs = base.screenOnMs + if (intervalScreenOn) gapMs else 0L,
                                    screenOffMs = base.screenOffMs + if (!intervalScreenOn) gapMs else 0L,
                                    screenOnMwh = base.screenOnMwh + if (intervalScreenOn) energyMwh else 0.0,
                                    screenOffMwh = base.screenOffMwh + if (!intervalScreenOn) energyMwh else 0.0,
                                    maxTempDeciC = maxOf(base.maxTempDeciC, tempDeciC),
                                )
                                cycleChanged = true

                                if (intervalScreenOn && !fgPkg.isNullOrBlank()) {
                                    if (slicePkg != fgPkg || (sliceEndTs > 0L && ts - sliceEndTs > 120_000L)) {
                                        flushDaemonSlice()
                                        slicePkg = fgPkg
                                        sliceStartTs = prevTs
                                    }
                                    sliceEndTs = ts
                                    sliceEnergyMwh += energyMwh
                                    slicePowerSum += effPowerMw
                                    sliceTempSum += tempDeciC
                                    sliceCount++
                                } else {
                                    flushDaemonSlice()
                                }
                            }
                        }
                    } else {
                        flushDaemonSlice()
                    }

                    prevTs = ts
                    prevPowerMw = powerMw.coerceAtLeast(0)
                    prevChargeUah = chargeUah
                    prevBootMs = bootMs
                    prevCharging = charging
                    prevScreenOn = screenOn
                    if (ts > maxTs) maxTs = ts
                }
                flushDaemonSlice()
                val committedCycle = cycle
                if (cycleChanged && committedCycle != null) {
                    db.saveCycle(committedCycle)
                }
            }
        }.isSuccess
        if (!txOk) return
        if (cycleChanged && cycle != null) {
            currentCycle = cycle
            val cycles = db.queryCycles(30)
            val trends = buildDailyTrends(cycles)
            cachedCycles = cycles
            cachedTrends = trends
            lastCyclesQueryTs = System.currentTimeMillis()
            _state.value = _state.value.copy(
                activeCycle = currentCycle,
                historyCycles = cycles,
                dailyTrends = trends,
            )
            notifySyncListeners()
        }
        if (maxTs > lastIngested) {
            prefs.edit()
                .putLong(KEY_LAST_DAEMON_TS, maxTs)
                .putLong(KEY_LAST_DAEMON_INGEST_WALL, System.currentTimeMillis())
                .putInt(KEY_LAST_DAEMON_POWER_MW, prevPowerMw)
                .putLong(KEY_LAST_DAEMON_CHARGE_UAH, prevChargeUah)
                .putLong(KEY_LAST_DAEMON_BOOT_MS, prevBootMs)
                .putBoolean(KEY_LAST_DAEMON_CHARGING, prevCharging)
                .putBoolean(KEY_LAST_DAEMON_SCREEN_ON, prevScreenOn ?: true)
                .apply()
        }
    }

    fun setStatusBarWattIcon(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_WATT_ICON, enabled).apply()
        _state.value = _state.value.copy(statusBarWattIcon = enabled)
    }

    fun setStandbyAlertEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_STANDBY_ALERT, enabled).apply()
        _state.value = _state.value.copy(standbyAlertEnabled = enabled)
    }

    fun setLowBatteryAutoExtreme(enabled: Boolean, threshold: Int = _state.value.lowBatteryThreshold) {
        val clamped = threshold.coerceIn(10, 40)
        prefs.edit().putBoolean(KEY_LOW_BATT_AUTO, enabled).putInt(KEY_LOW_BATT_THRESH, clamped).apply()
        _state.value = _state.value.copy(lowBatteryAutoExtreme = enabled, lowBatteryThreshold = clamped)
        lastSceneCheckTs = 0L
        evaluateAutoScene(System.currentTimeMillis(), _state.value.level, _state.value.charging, _state.value.tempC)
    }

    fun setNightAutoExtreme(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_NIGHT_AUTO, enabled).apply()
        _state.value = _state.value.copy(nightAutoExtreme = enabled)
        lastSceneCheckTs = 0L
        evaluateAutoScene(System.currentTimeMillis(), _state.value.level, _state.value.charging, _state.value.tempC)
    }

    fun setHighTempAutoExtreme(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_HIGH_TEMP_AUTO, enabled).apply()
        _state.value = _state.value.copy(highTempAutoExtreme = enabled)
        lastSceneCheckTs = 0L
        evaluateAutoScene(System.currentTimeMillis(), _state.value.level, _state.value.charging, _state.value.tempC)
    }

    fun setMobileDataAutoTighten(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_MOBILE_DATA_AUTO, enabled).apply()
        _state.value = _state.value.copy(mobileDataAutoTighten = enabled)
        lastSceneCheckTs = 0L
        evaluateAutoScene(System.currentTimeMillis(), _state.value.level, _state.value.charging, _state.value.tempC)
    }

    private fun isOnCellularData(): Boolean = runCatching {
        val cm = context.getSystemService(android.net.ConnectivityManager::class.java) ?: return false
        val caps = cm.getNetworkCapabilities(cm.activeNetwork ?: return false) ?: return false
        caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_CELLULAR) &&
            !caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI)
    }.getOrDefault(false)

    private fun evaluateAutoScene(now: Long, level: Int, charging: Boolean, tempC: Double = _state.value.tempC) {
        if (now - lastSceneCheckTs < 60_000L) return
        lastSceneCheckTs = now
        val st = _state.value
        val hasPro = dev.freezerx.app.license.LicenseManager.get(context).state.value.hasProAccess
        val hour = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)
        val nightNow = hasPro && st.nightAutoExtreme && (hour >= 23 || hour < 7)
        val lowBattNow = hasPro && st.lowBatteryAutoExtreme && !charging && level in 1..st.lowBatteryThreshold
        val highTempNow = st.highTempAutoExtreme && tempC >= 40.0
        val highTempStillHot = st.highTempAutoExtreme && tempC > 36.5
        val cellularNow = hasPro && st.mobileDataAutoTighten && !charging && isOnCellularData()

        val shouldActivate = nightNow || lowBattNow || highTempNow || cellularNow
        val activeReason = when {
            highTempNow -> "高温控温极致中"
            lowBattNow -> "低电量极致中"
            nightNow -> "夜间待机极致中"
            cellularNow -> "流量省电极致中"
            else -> ""
        }
        val shouldRelease = !nightNow &&
            (!hasPro || !st.lowBatteryAutoExtreme || charging || level >= st.lowBatteryThreshold + 5) &&
            !highTempStillHot &&
            !cellularNow

        val channel = ClientChannel.get()
        if (shouldActivate && !st.autoExtremeActive) {
            val g = channel.config.value.global
            prefs.edit()
                .putLong(KEY_PREV_BG_DELAY, g.backgroundDelayMs)
                .putLong(KEY_PREV_OFF_DELAY, g.screenOffDelayMs)
                .putLong(KEY_PREV_THAW_DELAY, g.tempThawMs)
                .putLong(KEY_PREV_PUSH_THAW_DELAY, g.pushThawMs)
                .putLong(KEY_PREV_NET_THAW_DELAY, g.networkThawMs)
                .putBoolean(KEY_AUTO_EXTREME_ACTIVE, true)
                .apply()
            channel.updateConfig { it.copy(global = dev.freezerx.common.config.GlobalPreset.EXTREME.applyTo(it.global)) }
            _state.value = _state.value.copy(autoExtremeActive = true, autoExtremeReason = activeReason)
        } else if (shouldActivate && st.autoExtremeActive && activeReason.isNotBlank() && st.autoExtremeReason != activeReason) {
            _state.value = _state.value.copy(autoExtremeReason = activeReason)
        } else if (shouldRelease && st.autoExtremeActive) {
            val prevBg = prefs.getLong(KEY_PREV_BG_DELAY, 3_000L)
            val prevOff = prefs.getLong(KEY_PREV_OFF_DELAY, 1_000L)
            val prevThaw = prefs.getLong(KEY_PREV_THAW_DELAY, 3_000L)
            val prevPush = prefs.getLong(KEY_PREV_PUSH_THAW_DELAY, 2_000L)
            val prevNet = prefs.getLong(KEY_PREV_NET_THAW_DELAY, 2_500L)
            val extremeRef = dev.freezerx.common.config.GlobalPreset.EXTREME.applyTo(channel.config.value.global)
            prefs.edit().putBoolean(KEY_AUTO_EXTREME_ACTIVE, false).apply()
            // Compare-and-set restore: only restore if user did not manually change preset during auto-extreme
            channel.updateConfig { cur ->
                val cg = cur.global
                val stillExtreme = cg.backgroundDelayMs == extremeRef.backgroundDelayMs &&
                    cg.screenOffDelayMs == extremeRef.screenOffDelayMs &&
                    cg.tempThawMs == extremeRef.tempThawMs
                if (!stillExtreme) {
                    cur
                } else {
                    cur.copy(
                        global = cg.copy(
                            backgroundDelayMs = prevBg,
                            screenOffDelayMs = prevOff,
                            tempThawMs = prevThaw,
                            pushThawMs = prevPush,
                            networkThawMs = prevNet,
                        ),
                    )
                }
            }
            _state.value = _state.value.copy(autoExtremeActive = false, autoExtremeReason = "")
        }
    }

    /** Updates hardware battery health metrics read by the root daemon from sysfs. */
    fun updateBatteryHealth(cycleCount: Int, chargeFullUah: Int, chargeDesignUah: Int) {
        val fullMah = if (chargeFullUah >= 100_000) chargeFullUah / 1000 else chargeFullUah
        val designMah = if (chargeDesignUah >= 100_000) chargeDesignUah / 1000 else chargeDesignUah
        val cur = _state.value
        if (cur.cycleCount != cycleCount || cur.chargeFullMah != fullMah || cur.chargeDesignMah != designMah) {
            _state.value = cur.copy(
                cycleCount = cycleCount,
                chargeFullMah = fullMah,
                chargeDesignMah = designMah,
            )
        }
    }

    /**
     * Device-sticky universal current unit detector across all Android OEMs:
     *  - Xiaomi / Pixel / most AOSP kernels report microamps (uA, e.g. 800,000 = 800 mA).
     *  - OPPO / OnePlus / Realme / some Huawei / Honor / Samsung kernels report milliamps (mA, e.g. 800).
     *  - Once any reading >= 15,000 is seen, permanently locks to uA (preventing 1000x spikes on idle).
     *  - If screen is on and 3 consecutive samples stay in 80..12,000 without ever seeing >= 15,000,
     *    auto-switches to mA so any OEM reporting mA works out of the box.
     */
    private val brandPrefersMa: Boolean = run {
        val brand = "${Build.BRAND} ${Build.MANUFACTURER}".lowercase()
        brand.contains("oppo") || brand.contains("oneplus") || brand.contains("realme") ||
            brand.contains("oplus") || brand.contains("huawei") || brand.contains("honor")
    }
    private var detectedMicroAmps: Boolean = prefs.getBoolean(KEY_UNIT_UA, !brandPrefersMa)
    private var everSawUa: Boolean = prefs.getBoolean(KEY_UNIT_UA_LOCKED, false)
    private var highUaStreak: Int = 0
    private var lowScreenOnStreak: Int = 0

    private fun toMilliAmps(rawCurrent: Int, screenOn: Boolean, charging: Boolean): Double {
        if (rawCurrent == Int.MIN_VALUE || rawCurrent == Int.MAX_VALUE) return 0.0
        val absRaw = abs(rawCurrent.toLong())
        val uaThreshold = if (brandPrefersMa) 50_000L else 35_000L
        val neededUaStreak = if (brandPrefersMa) 2 else 1
        if (absRaw >= uaThreshold || (!charging && absRaw > 20_000L)) {
            highUaStreak++
            lowScreenOnStreak = 0
            if ((highUaStreak >= neededUaStreak || absRaw > 45_000L) && (!detectedMicroAmps || !everSawUa)) {
                detectedMicroAmps = true
                everSawUa = true
                prefs.edit().putBoolean(KEY_UNIT_UA, true).putBoolean(KEY_UNIT_UA_LOCKED, true).apply()
            }
        } else {
            highUaStreak = 0
            // Gate low-current mA healing strictly on DISCHARGING + screen ON (never flip during bypass/trickle charge)
            if (detectedMicroAmps && !charging && screenOn && absRaw in 80L..12_000L) {
                lowScreenOnStreak++
                val neededLowStreak = if (everSawUa) 10 else 3
                if (lowScreenOnStreak >= neededLowStreak) {
                    detectedMicroAmps = false
                    everSawUa = false
                    lowScreenOnStreak = 0
                    prefs.edit().putBoolean(KEY_UNIT_UA, false).putBoolean(KEY_UNIT_UA_LOCKED, false).apply()
                }
            } else {
                lowScreenOnStreak = 0
            }
        }
        return if (detectedMicroAmps) absRaw / 1000.0 else absRaw.toDouble()
    }

    /** Takes one battery measurement, updates cycle & app slice integrals, and refreshes state. */
    @Synchronized
    fun sampleNow(force: Boolean = false, overrideScreenOn: Boolean? = null): PowerSample {
        val now = System.currentTimeMillis()
        val cached = lastSample
        if (!force && cached != null && now - lastSampleTs in 0 until 1_200L) {
            return cached
        }
        val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: 0
        val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100)?.takeIf { it > 0 } ?: 100
        val pct = ((level * 100f) / scale).roundToInt().coerceIn(0, 100)
        val rawVoltage = intent?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 3850) ?: 3850
        val voltageMv = when {
            rawVoltage > 100_000 -> rawVoltage / 1000
            rawVoltage in 1..20 -> rawVoltage * 1000
            else -> rawVoltage
        }
        val rawTemp = intent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 300) ?: 300
        val tempDeciC = when {
            rawTemp > 1500 -> rawTemp / 100
            rawTemp < -200 -> 300
            else -> rawTemp
        }
        val status = intent?.getIntExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_DISCHARGING)
            ?: BatteryManager.BATTERY_STATUS_DISCHARGING
        val plugged = intent?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0
        // Include EXTRA_PLUGGED != 0 so 80% charge-limit / bypass charging stays "charging"
        // while plugged in, and transitions cleanly true -> false the instant the cable is unplugged.
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL ||
            plugged != 0

        val snap = ClientChannel.get().snapshot.value
        val screenOn = overrideScreenOn ?: queryCurrentScreenOn()
        // Keep daemon's timestamped screen_state fresh (10s when ON to stay well inside 20s daemon freshness)
        val syncIntervalMs = if (screenOn) 10_000L else 30_000L
        if (now - lastScreenStateSyncTs >= syncIntervalMs) {
            lastScreenStateSyncTs = now
            dev.freezerx.app.root.RootFreezerController.get(context).notifyScreenState(screenOn)
        }
        // Android 14+ standard battery cycle count fallback when sysfs nodes are unavailable
        if (Build.VERSION.SDK_INT >= 34 && _state.value.cycleCount < 0 && intent != null) {
            val stdCycle = intent.getIntExtra("android.os.extra.CYCLE_COUNT", -1)
            if (stdCycle >= 0) {
                _state.value = _state.value.copy(cycleCount = stdCycle)
            }
        }
        val rawCurrent = batteryManager?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW) ?: 0
        val currentChargeUah = (batteryManager?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER) ?: 0)
            .toLong().coerceAtLeast(0L)
        val nowBootMs = android.os.SystemClock.elapsedRealtime()
        val magnitudeMa = toMilliAmps(rawCurrent, screenOn, charging)
        val signedMa = (if (charging) -magnitudeMa else magnitudeMa).roundToInt()
        // For dual-cell 2S batteries: if kernel reports single-cell voltage (< 6.0V), double voltage;
        // if kernel already reports 2S pack voltage (~7.6-9.0V), do NOT double again!
        val effectiveVoltageMv = if (_state.value.dualCellEnabled && voltageMv < 6_000) voltageMv * 2 else voltageMv
        val powerMw = ((signedMa * (effectiveVoltageMv / 1000.0))).roundToInt()

        val fgPkg = if (screenOn) snap?.foregroundPackage else null
        val frozenCount = snap?.stats?.frozen ?: 0

        val sample = PowerSample(
            timestamp = now,
            level = pct,
            powerMw = powerMw,
            currentMa = signedMa,
            voltageMv = voltageMv,
            tempDeciC = tempDeciC,
            screenOn = screenOn,
            charging = charging,
            foregroundPackage = fgPkg,
            frozenCount = frozenCount,
        )
        db.insertSample(sample)

        val prevTs = lastSampleTs
        val prevBoot = lastSampleBootMs
        val wallGapMs = if (prevTs in 1 until now) now - prevTs else 0L
        val bootGapMs = if (prevBoot in 1 until nowBootMs) nowBootMs - prevBoot else wallGapMs
        // Guard against NTP wall-clock jumps by preferring monotonic elapsedRealtime delta when available
        val rawGapMs = if (prevTs > 0L) minOf(wallGapMs, bootGapMs + 2_000L).coerceAtLeast(0L) else 0L
        val intervalScreenOn = lastSampleScreenOn ?: screenOn
        val prevPowerMw = lastSamplePowerMw
        val prevChargeUah = lastSampleChargeUah
        val prevKnownCharging = lastSampleCharging
            ?: if (prefs.contains(KEY_LAST_LIVE_CHARGING)) prefs.getBoolean(KEY_LAST_LIVE_CHARGING, charging) else charging
        val intervalCharging = prevKnownCharging
        // Debounce unplug for 15s (or 1% level drop) so 80% bypass / wireless charging flickers never wipe cycles
        val unpluggedNow = if (charging) {
            unplugPendingSince = 0L
            unplugPendingLevel = -1
            false
        } else if (prevKnownCharging) {
            unplugPendingSince = now
            unplugPendingLevel = pct
            false
        } else if (unplugPendingSince > 0L) {
            val elapsed = now - unplugPendingSince
            val dropped = unplugPendingLevel > 0 && pct < unplugPendingLevel
            if (elapsed >= 15_000L || dropped) {
                unplugPendingSince = 0L
                unplugPendingLevel = -1
                true
            } else {
                false
            }
        } else {
            false
        }
        if (lastSampleCharging != charging) {
            prefs.edit().putBoolean(KEY_LAST_LIVE_CHARGING, charging).apply()
        }
        lastSampleTs = now
        lastSampleBootMs = nowBootMs
        lastSampleScreenOn = screenOn
        lastSamplePowerMw = powerMw.coerceAtLeast(0)
        lastSampleChargeUah = currentChargeUah
        lastSampleCharging = charging
        lastSample = sample
        ensureCycleLoaded()

        if (unpluggedNow) {
            // Proactively reset discharge cycle on debounced unplug even if OEM (vivo PEM / ColorOS Athena)
            // delayed or dropped ACTION_POWER_DISCONNECTED while the UI app was closed.
            finalizeCurrentSlice(now)
            startNewCycle(pct, tempDeciC, now)
            // Also sync cachedCycles head immediately so notification & UI reflect 0m at once.
            cachedCycles = currentCycle?.let { listOf(it) + cachedCycles.filter { c -> c.id != it.id } } ?: cachedCycles
        } else if (rawGapMs in 1..120_000L) {
            // Normal contiguous sampling: credit to the state that held during [prevTs, now]
            // and mark this exact interval as live-covered (persisted across process restarts).
            recordLiveCoveredInterval(prevTs, now, forcePersist = (screenOn != intervalScreenOn))
            val energyMwh = computeIntervalEnergyMwh(
                intervalScreenOn = intervalScreenOn,
                currentScreenOn = screenOn,
                prevPowerMw = prevPowerMw,
                currentPowerMw = powerMw.coerceAtLeast(0),
                prevChargeUah = prevChargeUah,
                currentChargeUah = currentChargeUah,
                effectiveVoltageMv = effectiveVoltageMv,
                gapMs = rawGapMs,
            )
            val intervalPowerMw = (energyMwh / (rawGapMs / 3_600_000.0)).roundToInt().coerceAtLeast(0)
            updateCycleWithEnergy(now, pct, energyMwh, tempDeciC, intervalScreenOn, intervalCharging, rawGapMs)
            updateAppSlice(now, fgPkg, intervalPowerMw, tempDeciC, intervalScreenOn, intervalCharging, rawGapMs)
            checkStandbyAnomaly(now, powerMw, screenOn, charging, snap)
        } else if (rawGapMs > 120_000L) {
            // Deep Doze / app suspension gap: if root daemon CSV has been active (within 24h), leave [prevTs, now]
            // UNCOVERED and trigger daemon CSV ingestion so exact screen/charging transitions are credited!
            finalizeCurrentSlice(now)
            val lastDaemonIngest = prefs.getLong(KEY_LAST_DAEMON_INGEST_WALL, 0L)
            val daemonActive = lastDaemonIngest > 0L && (now - lastDaemonIngest) < 24L * 3_600_000L
            if (daemonActive) {
                dev.freezerx.app.root.RootFreezerController.get(context).ingestDaemonPowerAsync()
            } else if (!intervalCharging) {
                val bootWallMs = now - nowBootMs
                val crossedReboot = prevTs < bootWallMs && now >= bootWallMs
                val effectiveGap = if (crossedReboot) (now - bootWallMs).coerceAtLeast(0L) else rawGapMs
                val maxFallback = if (intervalScreenOn) 1_800_000L else 12L * 3_600_000L
                val safeGap = effectiveGap.coerceAtMost(maxFallback)
                if (safeGap > 0L) {
                    val energyMwh = computeIntervalEnergyMwh(
                        intervalScreenOn = intervalScreenOn,
                        currentScreenOn = screenOn,
                        prevPowerMw = prevPowerMw,
                        currentPowerMw = powerMw.coerceAtLeast(0),
                        prevChargeUah = if (crossedReboot) 0L else prevChargeUah,
                        currentChargeUah = currentChargeUah,
                        effectiveVoltageMv = effectiveVoltageMv,
                        gapMs = safeGap,
                    )
                    recordLiveCoveredInterval(now - safeGap, now, forcePersist = true)
                    updateCycleWithEnergy(now, pct, energyMwh, tempDeciC, intervalScreenOn, false, safeGap)
                }
            }
        } else if (currentCycle == null) {
            startNewCycle(pct, tempDeciC, now)
        }
        evaluateAutoScene(now, pct, charging, tempDeciC / 10.0)

        if (now - lastPruneTs > 3_600_000L) {
            lastPruneTs = now
            db.pruneOld(now)
        }

        val windowStart = now - 6L * 3_600_000L
        // Cache history cycles & 7-day trends (refresh full DB every 5m, but keep active head cycle synced live)
        if (cachedCycles.isEmpty() || now - lastCyclesQueryTs >= 300_000L) {
            lastCyclesQueryTs = now
            cachedCycles = db.queryCycles(30)
            cachedTrends = buildDailyTrends(cachedCycles)
        } else {
            val active = currentCycle
            if (active != null && cachedCycles.isNotEmpty() && cachedCycles[0].id == active.id) {
                cachedCycles = listOf(active) + cachedCycles.drop(1)
            }
        }
        val liveW = powerMw / 1000.0
        val nextPeakCharge = if (charging) maxOf(_state.value.peakChargeW, abs(liveW)) else 0.0
        // Use in-memory ring buffer instead of querying 6h SQLite rows on every 3s sample
        if (!memSamplesBootstrapped) {
            memSamplesBootstrapped = true
            memSamples.clear()
            memSamples.addAll(db.querySamples(windowStart, now, 240))
        }
        memSamples.addLast(sample)
        while (memSamples.size > 240) memSamples.removeFirst()
        val nextSamples = if (screenOn) memSamples.toList() else _state.value.recentSamples
        val nextSlices = if (screenOn && (lastSlicesRefreshTs == 0L || now - lastSlicesRefreshTs >= 60_000L)) {
            lastSlicesRefreshTs = now
            db.querySlices(windowStart, now)
        } else {
            _state.value.recentSlices
        }
        _state.value = _state.value.copy(
            powerW = liveW,
            peakChargeW = nextPeakCharge,
            currentMa = signedMa,
            voltageV = voltageMv / 1000.0,
            tempC = tempDeciC / 10.0,
            level = pct,
            charging = charging,
            screenOn = screenOn,
            activeCycle = currentCycle,
            recentSamples = nextSamples,
            recentSlices = nextSlices,
            historyCycles = cachedCycles,
            dailyTrends = cachedTrends,
        )
        notifySyncListeners()
        return sample
    }

    private fun buildDailyTrends(cycles: List<ChargeCycleRecord>): List<DailyPowerTrend> {
        val fmt = java.time.format.DateTimeFormatter.ofPattern("MM/dd")
        val zone = java.time.ZoneId.systemDefault()
        val cutoff7d = System.currentTimeMillis() - 7L * 86_400_000L
        return cycles
            .filter { (it.screenOnMs + it.screenOffMs) >= 60_000L && it.startTs >= cutoff7d }
            .groupBy { java.time.Instant.ofEpochMilli(it.startTs).atZone(zone).format(fmt) }
            .entries
            .take(7)
            .map { (day, list) ->
                val onMs = list.sumOf { it.screenOnMs }
                val offMs = list.sumOf { it.screenOffMs }
                val onMwh = list.sumOf { it.screenOnMwh }
                val offMwh = list.sumOf { it.screenOffMwh }
                val onW = if (onMs > 10_000) (onMwh / (onMs / 3_600_000.0)) / 1000.0 else 0.0
                val offW = if (offMs > 10_000) (offMwh / (offMs / 3_600_000.0)) / 1000.0 else 0.0
                DailyPowerTrend(day, onW, offW, onMs)
            }
            .reversed()
    }

    /** Adaptive 7-day median standby power (W) for this device; null when insufficient history. */
    fun medianStandbyW(): Double? {
        val vals = _state.value.dailyTrends
            .map { it.avgScreenOffW }
            .filter { it > 0.01 && it < 5.0 }
            .sorted()
        if (vals.size < 2) return null
        val mid = vals.size / 2
        return if (vals.size % 2 == 1) vals[mid] else (vals[mid - 1] + vals[mid]) / 2.0
    }

    /** Full configuration bundle export (ModuleConfig + root/power/capsule preferences; backward compatible). */
    fun exportFullBackupJson(): String {
        val channel = ClientChannel.get()
        val rootCtrl = dev.freezerx.app.root.RootFreezerController.get(context)
        val cap = FloatingPowerOverlay.loadConfig(context)
        val appearPrefs = context.getSharedPreferences("freezerx_appearance", Context.MODE_PRIVATE)
        val rootObj = org.json.JSONObject().apply {
            put("bundleVersion", 2)
            put("exportedAt", System.currentTimeMillis())
            put("moduleConfig", org.json.JSONObject(channel.exportConfig()))
            put("root", org.json.JSONObject().apply {
                put("chargingRelax", rootCtrl.chargingRelax.value)
                put("dryRun", rootCtrl.dryRun.value)
                put("blockChainWake", rootCtrl.blockChainWake.value)
                put("screenOffDeepSleep", rootCtrl.screenOffDeepSleep.value)
                put("zramReclaim", rootCtrl.zramReclaim.value)
                put("dualAppSync", rootCtrl.dualAppSync.value)
                put("socialPushPackages", org.json.JSONArray(rootCtrl.socialPushPackages.value.toList()))
                put("pinnedExemptPackages", org.json.JSONArray(rootCtrl.pinnedExemptPackages.value.toList()))
                put("gameFocusEnabled", rootCtrl.gameFocusEnabled.value)
                put("gameFocusPackages", org.json.JSONArray(rootCtrl.gameFocusPackages.value.toList()))
            })
            put("power", org.json.JSONObject().apply {
                val st = _state.value
                put("dualCellEnabled", st.dualCellEnabled)
                put("standbyAlertEnabled", st.standbyAlertEnabled)
                put("lowBatteryAutoExtreme", st.lowBatteryAutoExtreme)
                put("lowBatteryThreshold", st.lowBatteryThreshold)
                put("nightAutoExtreme", st.nightAutoExtreme)
                put("highTempAutoExtreme", st.highTempAutoExtreme)
                put("mobileDataAutoTighten", st.mobileDataAutoTighten)
            })
            put("capsule", org.json.JSONObject().apply {
                put("offsetX", cap.offsetX)
                put("offsetY", cap.offsetY)
                put("fontSizeDp", cap.fontSizeDp.toDouble())
                put("alphaPct", cap.alphaPct)
                put("showPower", cap.showPower)
                put("showTemp", cap.showTemp)
                put("showFrozen", cap.showFrozen)
                put("showCurrent", cap.showCurrent)
                put("showRamPct", cap.showRamPct)
                put("hideInLandscape", cap.hideInLandscape)
                put("thermalColorAlert", cap.thermalColorAlert)
            })
            put("ui", org.json.JSONObject().apply {
                put("appearance_mode", appearPrefs.getString("appearance_mode", "SYSTEM") ?: "SYSTEM")
                put("wallpaper_preset", appearPrefs.getString("wallpaper_preset", "SILK_SAND") ?: "SILK_SAND")
            })
        }
        return rootObj.toString(2)
    }

    /** Imports either v2 full bundle JSON or legacy v1 ModuleConfig JSON seamlessly. */
    fun importFullBackupJson(raw: String): Boolean = runCatching {
        val trimmed = raw.trim()
        val obj = org.json.JSONObject(trimmed)
        val channel = ClientChannel.get()
        if (!obj.has("bundleVersion") || !obj.has("moduleConfig")) {
            return channel.importConfig(trimmed).isSuccess
        }
        val ok = channel.importConfig(obj.getJSONObject("moduleConfig").toString()).isSuccess
        if (!ok) return false
        val rootCtrl = dev.freezerx.app.root.RootFreezerController.get(context)
        obj.optJSONObject("root")?.let { r ->
            if (r.has("chargingRelax")) rootCtrl.setChargingRelax(r.optBoolean("chargingRelax", true))
            if (r.has("dryRun")) rootCtrl.setDryRun(r.optBoolean("dryRun", false))
            if (r.has("blockChainWake")) rootCtrl.setBlockChainWake(r.optBoolean("blockChainWake", true))
            if (r.has("screenOffDeepSleep")) rootCtrl.setScreenOffDeepSleep(r.optBoolean("screenOffDeepSleep", true))
            if (r.has("zramReclaim")) rootCtrl.setZramReclaim(r.optBoolean("zramReclaim", true))
            if (r.has("dualAppSync")) rootCtrl.setDualAppSync(r.optBoolean("dualAppSync", true))
            if (r.has("gameFocusEnabled")) rootCtrl.setGameFocusEnabled(r.optBoolean("gameFocusEnabled", false))
            r.optJSONArray("socialPushPackages")?.let { arr ->
                val pkgs = (0 until arr.length()).mapNotNull { idx -> arr.optString(idx).takeIf { it.isNotBlank() } }.toSet()
                rootCtrl.setSocialPushPackages(pkgs)
            }
            r.optJSONArray("pinnedExemptPackages")?.let { arr ->
                val pkgs = (0 until arr.length()).mapNotNull { idx -> arr.optString(idx).takeIf { it.isNotBlank() } }.toSet()
                rootCtrl.setPinnedExemptPackages(pkgs)
            }
            r.optJSONArray("gameFocusPackages")?.let { arr ->
                val pkgs = (0 until arr.length()).mapNotNull { idx -> arr.optString(idx).takeIf { it.isNotBlank() } }.toSet()
                rootCtrl.setGameFocusPackages(pkgs)
            }
        }
        obj.optJSONObject("power")?.let { p ->
            if (p.has("dualCellEnabled")) setDualCell(p.optBoolean("dualCellEnabled", false))
            if (p.has("standbyAlertEnabled")) setStandbyAlertEnabled(p.optBoolean("standbyAlertEnabled", true))
            if (p.has("lowBatteryAutoExtreme") || p.has("lowBatteryThreshold")) {
                setLowBatteryAutoExtreme(
                    p.optBoolean("lowBatteryAutoExtreme", _state.value.lowBatteryAutoExtreme),
                    p.optInt("lowBatteryThreshold", _state.value.lowBatteryThreshold),
                )
            }
            if (p.has("nightAutoExtreme")) setNightAutoExtreme(p.optBoolean("nightAutoExtreme", false))
            if (p.has("highTempAutoExtreme")) setHighTempAutoExtreme(p.optBoolean("highTempAutoExtreme", true))
            if (p.has("mobileDataAutoTighten")) setMobileDataAutoTighten(p.optBoolean("mobileDataAutoTighten", false))
        }
        obj.optJSONObject("capsule")?.let { c ->
            val cur = FloatingPowerOverlay.loadConfig(context)
            FloatingPowerOverlay.saveAndApplyConfig(
                context,
                cur.copy(
                    offsetX = c.optInt("offsetX", cur.offsetX),
                    offsetY = c.optInt("offsetY", cur.offsetY),
                    fontSizeDp = c.optDouble("fontSizeDp", cur.fontSizeDp.toDouble()).toFloat(),
                    alphaPct = c.optInt("alphaPct", cur.alphaPct),
                    showPower = c.optBoolean("showPower", cur.showPower),
                    showTemp = c.optBoolean("showTemp", cur.showTemp),
                    showFrozen = c.optBoolean("showFrozen", cur.showFrozen),
                    showCurrent = c.optBoolean("showCurrent", cur.showCurrent),
                    showRamPct = c.optBoolean("showRamPct", cur.showRamPct),
                    hideInLandscape = c.optBoolean("hideInLandscape", cur.hideInLandscape),
                    thermalColorAlert = c.optBoolean("thermalColorAlert", cur.thermalColorAlert),
                ),
            )
        }
        obj.optJSONObject("ui")?.let { u ->
            val appearPrefs = context.getSharedPreferences("freezerx_appearance", Context.MODE_PRIVATE)
            val mode = u.optString("appearance_mode", u.optString("themeMode", "SYSTEM"))
            val wall = u.optString("wallpaper_preset", u.optString("wallpaper", "SILK_SAND"))
            appearPrefs.edit()
                .putString("appearance_mode", mode)
                .putString("wallpaper_preset", wall)
                .apply()
        }
        true
    }.getOrDefault(false)

    fun queryWindow(fromTs: Long, toTs: Long = System.currentTimeMillis()): Pair<List<PowerSample>, List<AppUsageSlice>> =
        db.querySamples(fromTs, toTs, 240) to db.querySlices(fromTs, toTs)

    fun summarizeApps(slices: List<AppUsageSlice>): List<AppPowerSummary> {
        // Only include real discharge slices (energyMwh > 0) so charging periods never pollute power ranking with 0W rows.
        val dischargeSlices = slices.filter { it.energyMwh > 0.01 && it.avgPowerMw > 0 }
        val grouped = dischargeSlices.groupBy { it.packageName }
        return grouped.map { (pkg, list) ->
            val dur = list.sumOf { (it.endTs - it.startTs).coerceAtLeast(0L) }
            val energy = list.sumOf { it.energyMwh }
            val avgW = if (dur > 1_000L) (energy / (dur / 3_600_000.0)) / 1000.0 else list.map { it.avgPowerMw / 1000.0 }.average()
            val avgTemp = list.map { it.avgTempDeciC / 10.0 }.average()
            AppPowerSummary(pkg, dur, energy, avgW, avgTemp)
        }.sortedByDescending { it.energyMwh }
    }

    @Synchronized
    private fun startNewCycle(level: Int = _state.value.level, tempDeciC: Int = (_state.value.tempC * 10).roundToInt(), now: Long = System.currentTimeMillis()) {
        ensureCycleLoaded()
        val existing = currentCycle
        if (existing != null && kotlin.math.abs(now - existing.startTs) < 120_000L) {
            return
        }
        // Overwrite an empty (<1m) ghost/flicker cycle row in-place instead of stranding 0m junk rows.
        val reuseId = if (existing != null && (existing.screenOnMs + existing.screenOffMs) < 60_000L) {
            existing.id
        } else {
            0L
        }
        val fresh = ChargeCycleRecord(
            id = reuseId,
            startTs = now,
            endTs = now,
            startLevel = level,
            endLevel = level,
            screenOnMs = 0,
            screenOffMs = 0,
            screenOnMwh = 0.0,
            screenOffMwh = 0.0,
            maxTempDeciC = tempDeciC,
        )
        val id = db.saveCycle(fresh)
        currentCycle = fresh.copy(id = id)
        lastCyclesQueryTs = 0L
    }

    private fun updateCycleWithEnergy(
        now: Long,
        level: Int,
        energyMwh: Double,
        tempDeciC: Int,
        screenOn: Boolean,
        charging: Boolean,
        deltaMs: Long,
    ) {
        val cycle = currentCycle ?: run {
            startNewCycle(level, tempDeciC, now)
            return
        }
        if (charging) return
        val safeEnergy = energyMwh.coerceAtLeast(0.0)
        val updated = cycle.copy(
            endTs = now,
            endLevel = level,
            screenOnMs = cycle.screenOnMs + if (screenOn) deltaMs else 0L,
            screenOffMs = cycle.screenOffMs + if (!screenOn) deltaMs else 0L,
            screenOnMwh = cycle.screenOnMwh + if (screenOn) safeEnergy else 0.0,
            screenOffMwh = cycle.screenOffMwh + if (!screenOn) safeEnergy else 0.0,
            maxTempDeciC = maxOf(cycle.maxTempDeciC, tempDeciC),
        )
        db.saveCycle(updated)
        currentCycle = updated
    }

    private fun updateAppSlice(now: Long, pkg: String?, powerMw: Int, tempDeciC: Int, screenOn: Boolean, charging: Boolean, deltaMs: Long) {
        if (!screenOn || charging || pkg.isNullOrBlank()) {
            finalizeCurrentSlice(now)
            return
        }
        if (activeSlicePkg != pkg) {
            finalizeCurrentSlice(now)
            activeSlicePkg = pkg
            activeSliceStartTs = now - deltaMs
            activeSliceEnergyMwh = 0.0
            activeSlicePowerSum = 0L
            activeSliceTempSum = 0L
            activeSliceCount = 0
        }
        val mwh = if (!charging) powerMw.coerceAtLeast(0) * (deltaMs / 3_600_000.0) else 0.0
        activeSliceEnergyMwh += mwh
        activeSlicePowerSum += powerMw.coerceAtLeast(0)
        activeSliceTempSum += tempDeciC
        activeSliceCount++
        // Flush periodically so live charts stay up to date even during long single-app sessions.
        if (now - activeSliceStartTs >= 60_000L) {
            finalizeCurrentSlice(now)
            activeSlicePkg = pkg
            activeSliceStartTs = now
        }
    }

    @Synchronized
    private fun finalizeCurrentSlice(now: Long) {
        val pkg = activeSlicePkg ?: return
        if (activeSliceCount > 0 && now - activeSliceStartTs >= 3_000L) {
            db.insertSlice(
                AppUsageSlice(
                    startTs = activeSliceStartTs,
                    endTs = now,
                    packageName = pkg,
                    energyMwh = activeSliceEnergyMwh,
                    avgPowerMw = (activeSlicePowerSum / activeSliceCount).toInt(),
                    avgTempDeciC = (activeSliceTempSum / activeSliceCount).toInt(),
                ),
            )
        }
        activeSlicePkg = null
        activeSliceEnergyMwh = 0.0
        activeSlicePowerSum = 0L
        activeSliceTempSum = 0L
        activeSliceCount = 0
    }

    private fun checkStandbyAnomaly(
        now: Long,
        powerMw: Int,
        screenOn: Boolean,
        charging: Boolean,
        snap: dev.freezerx.common.runtime.RuntimeSnapshot?,
    ) {
        if (screenOn || charging || !_state.value.standbyAlertEnabled) {
            highStandbySince = 0L
            if (_state.value.abnormalStandbyMessage != null) {
                _state.value = _state.value.copy(abnormalStandbyMessage = null)
            }
            return
        }
        if (powerMw >= STANDBY_ALERT_MW) {
            if (highStandbySince == 0L) highStandbySince = now
            if (now - highStandbySince >= STANDBY_ALERT_DURATION_MS) {
                val culprits = snap?.apps
                    ?.filter { it.state != dev.freezerx.common.runtime.EngineState.FROZEN }
                    ?.take(3)
                    ?.joinToString("、") { it.packageName.substringAfterLast('.') }
                val msg = if (!culprits.isNullOrBlank()) {
                    "息屏待机功耗偏高 (${String.format("%.2f", powerMw / 1000.0)}W)，未冻结后台：$culprits"
                } else {
                    "息屏待机功耗偏高 (${String.format("%.2f", powerMw / 1000.0)}W)"
                }
                _state.value = _state.value.copy(abnormalStandbyMessage = msg)
            }
        } else {
            highStandbySince = 0L
        }
    }

    companion object {
        private const val KEY_DUAL_CELL = "dual_cell_x2"
        private const val KEY_NOTIFY = "notify_enabled"
        private const val KEY_OVERLAY = "overlay_enabled"
        private const val KEY_WATT_ICON = "status_bar_watt_icon"
        private const val KEY_STANDBY_ALERT = "standby_alert"
        private const val KEY_LOW_BATT_AUTO = "low_batt_auto_extreme"
        private const val KEY_LOW_BATT_THRESH = "low_batt_threshold"
        private const val KEY_NIGHT_AUTO = "night_auto_extreme"
        private const val KEY_HIGH_TEMP_AUTO = "high_temp_auto_extreme"
        private const val KEY_MOBILE_DATA_AUTO = "mobile_data_auto_tighten"
        private const val KEY_AUTO_EXTREME_ACTIVE = "auto_extreme_active"
        private const val KEY_PREV_BG_DELAY = "prev_bg_delay_ms"
        private const val KEY_PREV_OFF_DELAY = "prev_off_delay_ms"
        private const val KEY_PREV_THAW_DELAY = "prev_thaw_delay_ms"
        private const val KEY_PREV_PUSH_THAW_DELAY = "prev_push_thaw_delay_ms"
        private const val KEY_PREV_NET_THAW_DELAY = "prev_net_thaw_delay_ms"
        private const val KEY_LAST_DAEMON_TS = "last_daemon_power_ts"
        private const val KEY_LAST_DAEMON_INGEST_WALL = "last_daemon_ingest_wall"
        private const val KEY_LAST_DAEMON_POWER_MW = "last_daemon_power_mw"
        private const val KEY_LAST_DAEMON_CHARGE_UAH = "last_daemon_charge_uah"
        private const val KEY_LAST_DAEMON_BOOT_MS = "last_daemon_boot_ms"
        private const val KEY_LIVE_COVERED_INTERVALS = "live_covered_intervals_v1"
        private const val KEY_LAST_DAEMON_CHARGING = "last_daemon_charging"
        private const val KEY_LAST_DAEMON_SCREEN_ON = "last_daemon_screen_on"
        private const val KEY_LAST_LIVE_CHARGING = "last_live_charging"
        private const val KEY_UNIT_UA = "current_unit_is_ua_v2"
        private const val KEY_UNIT_UA_LOCKED = "current_unit_ua_locked"
        private const val MAX_COVERED_INTERVALS = 96
        private const val STANDBY_ALERT_MW = 850
        private const val STANDBY_ALERT_DURATION_MS = 180_000L

        /**
         * Computes accurate effective power (mW) for an elapsed interval [prevTs, now]:
         * - When screen state flipped at the boundary (e.g. screen just woke ON), use [prevPowerMw]
         *   so the wake-up spike never pollutes screen-off energy (and vice versa).
         * - When state is unchanged, use trapezoidal average of prev and current power.
         * - For long screen-off Deep Doze gaps (>15m), clamp conservatively so wake spikes never inflate standby W.
         */
        internal fun computeIntervalPowerMw(
            intervalScreenOn: Boolean,
            currentScreenOn: Boolean,
            prevPowerMw: Int,
            currentPowerMw: Int,
            gapMs: Long,
        ): Int {
            val prev = prevPowerMw.coerceAtLeast(0)
            val cur = currentPowerMw.coerceAtLeast(0)
            val raw = when {
                currentScreenOn != intervalScreenOn -> if (prev > 0) prev else cur
                prev > 0 && cur > 0 -> (prev + cur) / 2
                else -> maxOf(prev, cur)
            }
            return when {
                !intervalScreenOn && gapMs > 900_000L -> {
                    val ref = if (prev > 0 && cur > 0) minOf(prev, cur) else raw
                    ref.coerceIn(0, 350)
                }
                !intervalScreenOn && gapMs > 600_000L -> raw.coerceIn(0, 1_500)
                !intervalScreenOn -> raw.coerceIn(0, 4_500)
                else -> raw
            }
        }

        /**
         * Hardware-calibrated energy integration (mWh) for [gapMs]:
         * - When hardware Coulomb counter (charge_counter in uAh) is valid and gap >= 60s,
         *   uses exact hardware charge delta * voltage (immune to Deep Sleep sampling gaps & wake spikes).
         * - Validates implied average power against physical bounds before accepting Coulomb delta;
         *   falls back cleanly to trapezoidal [computeIntervalPowerMw] on ROMs without charge_counter.
         */
        internal fun computeIntervalEnergyMwh(
            intervalScreenOn: Boolean,
            currentScreenOn: Boolean,
            prevPowerMw: Int,
            currentPowerMw: Int,
            prevChargeUah: Long,
            currentChargeUah: Long,
            effectiveVoltageMv: Int,
            gapMs: Long,
        ): Double {
            if (gapMs <= 0L) return 0.0
            val hours = gapMs / 3_600_000.0
            if (gapMs >= 60_000L && prevChargeUah > 0L && currentChargeUah > 0L && prevChargeUah > currentChargeUah) {
                val deltaMah = (prevChargeUah - currentChargeUah) / 1000.0
                val voltV = (effectiveVoltageMv.takeIf { it > 2_000 } ?: 3_850) / 1000.0
                val coulombMwh = deltaMah * voltV
                val impliedMw = coulombMwh / hours
                val plausible = if (intervalScreenOn) {
                    impliedMw in 100.0..25_000.0
                } else {
                    impliedMw in 5.0..4_500.0
                }
                if (plausible) return coulombMwh
            }
            val effMw = computeIntervalPowerMw(
                intervalScreenOn = intervalScreenOn,
                currentScreenOn = currentScreenOn,
                prevPowerMw = prevPowerMw,
                currentPowerMw = currentPowerMw,
                gapMs = gapMs,
            )
            return effMw * hours
        }

        internal fun serializeIntervals(intervals: Iterable<Pair<Long, Long>>): String =
            intervals.joinToString(",") { (s, e) -> "$s:$e" }

        internal fun deserializeIntervals(raw: String?): List<Pair<Long, Long>> {
            if (raw.isNullOrBlank()) return emptyList()
            return raw.split(',').mapNotNull { token ->
                val parts = token.split(':')
                if (parts.size != 2) return@mapNotNull null
                val s = parts[0].toLongOrNull() ?: return@mapNotNull null
                val e = parts[1].toLongOrNull() ?: return@mapNotNull null
                if (e > s) s to e else null
            }
        }

        /**
         * Returns the net duration in [startTs, endTs] NOT already covered by any interval in [covered].
         * Merges overlapping covered intervals so overnight Deep Doze gaps are never lost when a
         * post-wake sample overlaps only the trailing few seconds.
         */
        internal fun uncoveredDurationMs(
            startTs: Long,
            endTs: Long,
            covered: List<Pair<Long, Long>>,
        ): Long {
            if (endTs <= startTs) return 0L
            val clipped = covered.mapNotNull { (s, e) ->
                val cs = maxOf(startTs, s)
                val ce = minOf(endTs, e)
                if (ce > cs) cs to ce else null
            }.sortedBy { it.first }
            if (clipped.isEmpty()) return endTs - startTs
            var coveredSum = 0L
            var curS = clipped[0].first
            var curE = clipped[0].second
            for (i in 1 until clipped.size) {
                val (ns, ne) = clipped[i]
                if (ns <= curE) {
                    if (ne > curE) curE = ne
                } else {
                    coveredSum += (curE - curS)
                    curS = ns
                    curE = ne
                }
            }
            coveredSum += (curE - curS)
            return ((endTs - startTs) - coveredSum).coerceAtLeast(0L)
        }

        /** Filters out historical (<1 min) ghost/flicker cycles while keeping the active head cycle visible. */
        internal fun filterDisplayCycles(
            cycles: List<ChargeCycleRecord>,
            activeCycleId: Long?,
        ): List<ChargeCycleRecord> = cycles.filter { c ->
            (activeCycleId != null && c.id == activeCycleId) || (c.screenOnMs + c.screenOffMs) >= 60_000L
        }

        @Volatile
        private var instance: PowerMonitor? = null

        fun get(context: Context): PowerMonitor = instance ?: synchronized(this) {
            instance ?: PowerMonitor(context.applicationContext).also { instance = it }
        }
    }
}
