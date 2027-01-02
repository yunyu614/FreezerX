package dev.freezerx.app.root

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import android.view.accessibility.AccessibilityManager
import dev.freezerx.app.channel.ClientChannel
import dev.freezerx.app.power.PowerMonitor
import dev.freezerx.common.config.FreezeMode
import dev.freezerx.common.config.HostingProfile
import dev.freezerx.common.log.LogLevel
import dev.freezerx.common.log.LogRecord
import dev.freezerx.common.runtime.AppRuntime
import dev.freezerx.common.runtime.EngineState
import dev.freezerx.common.runtime.KernelChannelStatus
import dev.freezerx.common.runtime.ProcessInfo
import dev.freezerx.common.runtime.RuntimeSnapshot
import dev.freezerx.common.runtime.SnapshotStats
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.ZipInputStream

/** One row in the eBPF background wake leaderboard (with per-caller breakdown). */
data class DiagCheckItem(
    val title: String,
    val status: String,
    val detail: String,
    val ok: Boolean,
)

data class WakeLeaderboardItem(
    val packageName: String,
    val wakeCount: Int,
    val lastFromPackage: String?,
    val sources: List<Pair<String, Int>> = emptyList(),
)

/** Detected Root provider & kernel environment shown on the Overview dashboard. */
data class RootEnvInfo(
    val rootProvider: String = "未授权",
    val rootVersion: String = "",
    val kernelRelease: String = "",
    val cgroupV2: Boolean = false,
    val ebpfAttached: Boolean = false,
    val reclaimSupported: Boolean = false,
    val helperInstalled: Boolean = false,
    val helperVersionCode: Int = 0,
)

/**
 * Thin, safety-first controller for the standalone `freezerx-daemon` (C + native eBPF).
 *
 * All freezing, unfreezing, `oom_score_adj` guarding, and millisecond eBPF Binder wake-ups run
 * inside `freezerx-daemon` independently of this UI process. This controller only:
 *  1. Deploys and starts `freezerx-daemon` via Root.
 *  2. Exports ONLY verified third-party non-system apps (`!FLAG_SYSTEM && !FLAG_UPDATED_SYSTEM_APP
 *     && !FLAG_PERSISTENT`) to `/data/adb/freezerx/managed_uids.txt`.
 *  3. Reads `/data/adb/freezerx/status.json` to update the UI, battery health, and wake leaderboard.
 */
class RootFreezerController private constructor(private val context: Context) {
    private val pm = context.packageManager
    private val prefs = context.getSharedPreferences("freezerx_daemon_prefs", Context.MODE_PRIVATE)
    private val running = AtomicBoolean(false)

    @Volatile
    var hasRoot: Boolean = false
        private set

    private val _hasRootFlow = MutableStateFlow(false)
    val hasRootFlow: StateFlow<Boolean> = _hasRootFlow.asStateFlow()

    @Volatile
    var ebpfAttached: Boolean = false
        private set

    @Volatile
    var uiForeground: Boolean = true

    @Volatile
    private var optimisticThawUntilMs: Long = 0L

    private val _chargingRelax = MutableStateFlow(prefs.getBoolean(KEY_CHARGING_RELAX, false))
    val chargingRelax: StateFlow<Boolean> = _chargingRelax.asStateFlow()

    private val _dryRun = MutableStateFlow(prefs.getBoolean(KEY_DRY_RUN, false))
    val dryRun: StateFlow<Boolean> = _dryRun.asStateFlow()

    private val _socialPushPackages = MutableStateFlow(
        prefs.getStringSet(KEY_SOCIAL_PUSH, emptySet())?.toSet().orEmpty(),
    )
    val socialPushPackages: StateFlow<Set<String>> = _socialPushPackages.asStateFlow()

    /** Packages explicitly pinned as permanently exempt (never overwritten by batch/cloud presets). */
    private val _pinnedExemptPackages = MutableStateFlow(
        prefs.getStringSet(KEY_PINNED_EXEMPT, emptySet())?.toSet().orEmpty(),
    )
    val pinnedExemptPackages: StateFlow<Set<String>> = _pinnedExemptPackages.asStateFlow()

    /** Dynamic OS protected role packages (default IME, launcher, dialer, SMS, accessibility, VPN, Root mgrs). */
    private val _protectedRoles = MutableStateFlow<Set<String>>(emptySet())
    val protectedRoles: StateFlow<Set<String>> = _protectedRoles.asStateFlow()

    private val _daemonStale = MutableStateFlow(false)
    val daemonStale: StateFlow<Boolean> = _daemonStale.asStateFlow()

    private val _ebpfError = MutableStateFlow("")
    val ebpfError: StateFlow<String> = _ebpfError.asStateFlow()

    private val _ringbufDrops = MutableStateFlow(0L)
    val ringbufDrops: StateFlow<Long> = _ringbufDrops.asStateFlow()

    private val appliedIsolatedAppOps = HashSet<String>(
        prefs.getStringSet(KEY_ISOLATED_APPOPS, emptySet()).orEmpty(),
    )
    private var lastAutoRestartAttemptAt = 0L

    private val _blockChainWake = MutableStateFlow(prefs.getBoolean(KEY_BLOCK_CHAIN_WAKE, true))
    val blockChainWake: StateFlow<Boolean> = _blockChainWake.asStateFlow()

    private val _screenOffDeepSleep = MutableStateFlow(prefs.getBoolean(KEY_SCREEN_OFF_DEEP_SLEEP, true))
    val screenOffDeepSleep: StateFlow<Boolean> = _screenOffDeepSleep.asStateFlow()

    private val _zramReclaim = MutableStateFlow(prefs.getBoolean(KEY_ZRAM_RECLAIM, true))
    val zramReclaim: StateFlow<Boolean> = _zramReclaim.asStateFlow()

    private val _dualAppSync = MutableStateFlow(prefs.getBoolean(KEY_DUAL_APP_SYNC, true))
    val dualAppSync: StateFlow<Boolean> = _dualAppSync.asStateFlow()

    private val _gameFocusEnabled = MutableStateFlow(prefs.getBoolean(KEY_GAME_FOCUS_ENABLED, false))
    val gameFocusEnabled: StateFlow<Boolean> = _gameFocusEnabled.asStateFlow()

    private val _gameFocusPackages = MutableStateFlow(
        prefs.getStringSet(KEY_GAME_FOCUS_PKGS, emptySet())?.toSet().orEmpty(),
    )
    val gameFocusPackages: StateFlow<Set<String>> = _gameFocusPackages.asStateFlow()

    private val _gameFocusActive = MutableStateFlow(false)
    val gameFocusActive: StateFlow<Boolean> = _gameFocusActive.asStateFlow()

    private val _blockedWakesToday = MutableStateFlow(0L)
    val blockedWakesToday: StateFlow<Long> = _blockedWakesToday.asStateFlow()

    private val _reclaimSupported = MutableStateFlow(false)
    val reclaimSupported: StateFlow<Boolean> = _reclaimSupported.asStateFlow()

    private val _wakeLeaderboard = MutableStateFlow<List<WakeLeaderboardItem>>(emptyList())
    val wakeLeaderboard: StateFlow<List<WakeLeaderboardItem>> = _wakeLeaderboard.asStateFlow()

    private val _rootEnv = MutableStateFlow(RootEnvInfo())
    val rootEnv: StateFlow<RootEnvInfo> = _rootEnv.asStateFlow()

    private val _dualUserApps = MutableStateFlow<List<Pair<Int, String>>>(emptyList())
    val dualUserApps: StateFlow<List<Pair<Int, String>>> = _dualUserApps.asStateFlow()

    private var rootProcess: Process? = null
    private var rootIn: BufferedWriter? = null
    private var rootOut: BufferedReader? = null
    private val shellLock = Any()
    private val logsBuffer = ArrayList<LogRecord>()
    @Volatile private var lastConfigSyncAt = 0L
    @Volatile private var lastDualScanAt = 0L
    @Volatile private var hasScannedDualOnce = false
    private var cachedDualUserApps: List<Pair<Int, String>> = emptyList()
    private var lastPowerIngestAt = 0L
    private var lastFgPollAt = 0L
    private var lastFgPkg: String? = null
    private var lastAppStates = HashMap<String, EngineState>()
    private val localWakeCounts = HashMap<String, Int>()
    private val localWakeSources = HashMap<String, String>()
    private val wakeBreakdownByPkg = HashMap<String, MutableMap<String, Int>>()
    private val lastDaemonWakeRaw = HashMap<String, Int>()
    private var wakeDayKey: String = todayDayKey()
    private var lastWakePersistAt = 0L
    private var lastDaemonBlockedRaw = 0L
    private var daemonLogSeeded = false

    init {
        loadPersistedWakes()
    }

    private fun todayDayKey(): String = java.time.LocalDate.now().toString()

    private fun loadPersistedWakes() {
        val today = todayDayKey()
        wakeDayKey = today
        lastDaemonBlockedRaw = prefs.getLong(KEY_LAST_DAEMON_BLOCKED_RAW, 0L).coerceAtLeast(0L)
        if (prefs.getString(KEY_WAKE_DAY, null) != today) return
        _blockedWakesToday.value = prefs.getLong(KEY_BLOCKED_TODAY, 0L).coerceAtLeast(0L)
        val raw = prefs.getString(KEY_WAKE_JSON, null) ?: return
        runCatching {
            val obj = JSONObject(raw)
            val keys = obj.keys()
            val list = ArrayList<WakeLeaderboardItem>()
            while (keys.hasNext()) {
                val pkg = keys.next()
                val item = obj.optJSONObject(pkg) ?: continue
                val cnt = item.optInt("c", 0)
                val src = item.optString("s", "").takeIf { it.isNotBlank() }
                val bdObj = item.optJSONObject("b")
                val bdList = ArrayList<Pair<String, Int>>()
                if (bdObj != null) {
                    val bdMap = LinkedHashMap<String, Int>()
                    val bKeys = bdObj.keys()
                    while (bKeys.hasNext()) {
                        val k = bKeys.next()
                        val v = bdObj.optInt(k, 0)
                        if (v > 0) {
                            bdMap[k] = v
                            bdList += k to v
                        }
                    }
                    if (bdMap.isNotEmpty()) wakeBreakdownByPkg[pkg] = bdMap
                }
                if (cnt > 0) {
                    localWakeCounts[pkg] = cnt
                    if (src != null) localWakeSources[pkg] = src
                    list += WakeLeaderboardItem(pkg, cnt, src, bdList.sortedByDescending { it.second }.take(4))
                }
            }
            if (list.isNotEmpty()) {
                _wakeLeaderboard.value = list.sortedByDescending { it.wakeCount }
            }
        }
    }

    private fun persistWakesIfNeeded(force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!force && now - lastWakePersistAt < 10_000L) return
        lastWakePersistAt = now
        val obj = JSONObject()
        for ((pkg, cnt) in localWakeCounts) {
            if (cnt > 0) {
                obj.put(
                    pkg,
                    JSONObject().apply {
                        put("c", cnt)
                        localWakeSources[pkg]?.let { put("s", it) }
                        wakeBreakdownByPkg[pkg]?.takeIf { it.isNotEmpty() }?.let { bd ->
                            put("b", JSONObject().apply { bd.forEach { (k, v) -> put(k, v) } })
                        }
                    },
                )
            }
        }
        prefs.edit()
            .putString(KEY_WAKE_DAY, wakeDayKey)
            .putString(KEY_WAKE_JSON, obj.toString())
            .putLong(KEY_BLOCKED_TODAY, _blockedWakesToday.value)
            .putLong(KEY_LAST_DAEMON_BLOCKED_RAW, lastDaemonBlockedRaw)
            .apply()
    }

    fun startAsync() {
        if (running.getAndSet(true)) return
        Thread({ loop() }, "freezerx-daemon-ctrl").apply { isDaemon = true; start() }
    }

    fun requestRootAndStart() {
        if (!running.get()) {
            startAsync()
        }
    }

    /** Probes Root authorization during onboarding WITHOUT starting background freezing prematurely. */
    fun probeRootOnly() {
        Thread({
            if (openRootShell()) {
                hasRoot = true
                _hasRootFlow.value = true
                detectRootEnvironment()
            }
        }, "freezerx-root-probe").apply { isDaemon = true; start() }
    }

    /** Writes authoritative screen state + app PID + wall timestamp so freezerx-daemon reads screen state with 0 forks and detects stale state. */
    fun notifyScreenState(screenOn: Boolean) {
        if (!hasRoot) return
        val stateVal = if (screenOn) 1 else 0
        val myPid = android.os.Process.myPid()
        val nowMs = System.currentTimeMillis()
        Thread({
            execRoot("printf '%d %d %d\\n' $stateVal $myPid $nowMs > /data/adb/freezerx/screen_state 2>/dev/null")
        }, "freezerx-screen-state").apply { isDaemon = true; start() }
    }

    fun setChargingRelax(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_CHARGING_RELAX, enabled).apply()
        _chargingRelax.value = enabled
        lastConfigSyncAt = 0L
    }

    fun setDryRun(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_DRY_RUN, enabled).apply()
        _dryRun.value = enabled
        lastConfigSyncAt = 0L
    }

    fun setSocialPushMode(packageName: String, enabled: Boolean) {
        val next = if (enabled) _socialPushPackages.value + packageName else _socialPushPackages.value - packageName
        prefs.edit().putStringSet(KEY_SOCIAL_PUSH, next).apply()
        _socialPushPackages.value = next
        lastConfigSyncAt = 0L
    }

    fun setBlockChainWake(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_BLOCK_CHAIN_WAKE, enabled).apply()
        _blockChainWake.value = enabled
        lastConfigSyncAt = 0L
    }

    fun setScreenOffDeepSleep(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_SCREEN_OFF_DEEP_SLEEP, enabled).apply()
        _screenOffDeepSleep.value = enabled
        lastConfigSyncAt = 0L
    }

    fun setZramReclaim(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_ZRAM_RECLAIM, enabled).apply()
        _zramReclaim.value = enabled
        lastConfigSyncAt = 0L
    }

    fun setDualAppSync(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_DUAL_APP_SYNC, enabled).apply()
        _dualAppSync.value = enabled
        hasScannedDualOnce = false
        lastDualScanAt = 0L
        lastConfigSyncAt = 0L
    }

    fun setGameFocusEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_GAME_FOCUS_ENABLED, enabled).apply()
        _gameFocusEnabled.value = enabled
        if (!enabled) _gameFocusActive.value = false
        lastConfigSyncAt = 0L
    }

    fun setGameFocusPackages(pkgs: Set<String>) {
        prefs.edit().putStringSet(KEY_GAME_FOCUS_PKGS, pkgs).apply()
        _gameFocusPackages.value = pkgs
        lastConfigSyncAt = 0L
    }

    fun toggleGameFocusPackage(packageName: String) {
        val cur = _gameFocusPackages.value
        val next = if (packageName in cur) cur - packageName else cur + packageName
        setGameFocusPackages(next)
    }

    fun listSelectableUserApps(): List<Triple<String, String, Boolean>> = runCatching {
        val gameHints = listOf(
            "tmgp", "mihoyo", "hypergryph", "kurogame", "netease", "lilithgame",
            "tencent.ig", "tencent.lolm", "tencent.jkchess", "tencent.mf", "tencent.kiyou",
            "pubg", "genshin", "yuanshen", "starrail", "zzz", "naraka", "wuthering",
        )
        pm.getInstalledApplications(0)
            .filter { info ->
                (info.flags and ApplicationInfo.FLAG_SYSTEM) == 0 && info.packageName != context.packageName
            }
            .map { info ->
                val pkg = info.packageName
                val lbl = runCatching { pm.getApplicationLabel(info).toString() }.getOrDefault(pkg)
                val isGame = info.category == ApplicationInfo.CATEGORY_GAME ||
                    gameHints.any { pkg.lowercase().contains(it) }
                Triple(pkg, lbl, isGame)
            }
            .sortedWith(compareByDescending<Triple<String, String, Boolean>> { it.third }.thenBy { it.second.lowercase() })
    }.getOrDefault(emptyList())

    fun detectInstalledGamePackages(): List<String> = listSelectableUserApps().filter { it.third }.map { it.first }

    private fun isGameTarget(pkg: String?): Boolean {
        if (pkg.isNullOrBlank()) return false
        val custom = _gameFocusPackages.value
        if (custom.isNotEmpty()) return pkg in custom
        return runCatching {
            val info = pm.getApplicationInfo(pkg, 0)
            (info.flags and ApplicationInfo.FLAG_SYSTEM) == 0 && info.category == ApplicationInfo.CATEGORY_GAME
        }.getOrDefault(false)
    }

    /** Opens Root shell on demand if needed and appends an atomic command to daemon cmd.txt (works even on cold-start Widget/Shortcuts). */
    fun sendDirectDaemonCmd(cmd: String) {
        Thread({
            if (!hasRoot) {
                if (openRootShell()) {
                    hasRoot = true
                    _hasRootFlow.value = true
                } else {
                    return@Thread
                }
            }
            val safe = cmd.replace("'", "").trim()
            if (safe.isNotBlank()) {
                execRoot("printf '%s\\n' '$safe' >> /data/adb/freezerx/cmd.txt 2>/dev/null")
            }
        }, "freezerx-direct-cmd").apply { isDaemon = true; start() }
    }

    /** Immediately freezes all non-exempt, non-foreground managed background apps via native daemon command (works on cold start). */
    fun freezeAllBackgroundNow(excludePkg: String? = null) {
        val excludeUid = if (!excludePkg.isNullOrBlank()) {
            runCatching { pm.getApplicationInfo(excludePkg, 0).uid }.getOrDefault(-1)
        } else {
            -1
        }
        val cmd = if (excludeUid > 0) "FREEZE_ALL_BG $excludeUid" else "FREEZE_ALL_BG"
        sendDirectDaemonCmd(cmd)
        addLog(LogLevel.INFO, "freeze", "已触发一键后台冻结（原生守护进程即时执行）")
    }

    fun setSocialPushPackages(pkgs: Set<String>) {
        prefs.edit().putStringSet(KEY_SOCIAL_PUSH, pkgs).apply()
        _socialPushPackages.value = pkgs
        lastConfigSyncAt = 0L
    }

    fun setPinnedExemptPackages(pkgs: Set<String>) {
        prefs.edit().putStringSet(KEY_PINNED_EXEMPT, pkgs).apply()
        _pinnedExemptPackages.value = pkgs
        lastConfigSyncAt = 0L
    }

    fun togglePinnedExempt(pkg: String): Boolean {
        val next = _pinnedExemptPackages.value.toMutableSet()
        val pinned = if (pkg in next) {
            next.remove(pkg)
            false
        } else {
            next.add(pkg)
            true
        }
        setPinnedExemptPackages(next)
        return pinned
    }

    fun wipeAllRootData(): Result<Unit> = runCatching {
        if (!hasRoot) openRootShell()
        thawAll()
        val restoreOps = buildString {
            for (pkg in appliedIsolatedAppOps) {
                append("cmd appops set ").append(pkg).append(" RUN_ANY_IN_BACKGROUND allow 2>/dev/null; ")
            }
            append(
                "if [ -f /data/adb/freezerx/isolated_appops.txt ]; then " +
                    "while IFS= read -r p; do [ -n \"\$p\" ] && cmd appops set \"\$p\" RUN_ANY_IN_BACKGROUND allow 2>/dev/null || true; done < /data/adb/freezerx/isolated_appops.txt; " +
                    "fi",
            )
        }
        execRoot("$restoreOps; pkill -TERM -f freezerx-daemon 2>/dev/null || true; sleep 1; rm -rf /data/adb/freezerx 2>/dev/null || true")
        appliedIsolatedAppOps.clear()
        prefs.edit().clear().apply()
        _socialPushPackages.value = emptySet()
        _pinnedExemptPackages.value = emptySet()
        _gameFocusPackages.value = emptySet()
        _gameFocusEnabled.value = false
    }

    fun exportDiagnosticReport(): String {
        val env = _rootEnv.value
        val snap = ClientChannel.get().snapshot.value
        val checks = runEnvironmentDiagnostics(includeLatencyTest = true)
        return buildString {
            appendLine("=== FreezerX v$BUNDLED_HELPER_VERSION_NAME 脱敏诊断报告 ===")
            appendLine("时间: ${java.time.Instant.now()}")
            appendLine("设备: ${Build.MANUFACTURER} ${Build.MODEL} (${Build.DEVICE})")
            appendLine("系统: Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
            appendLine("Root: ${env.rootProvider} (hasRoot=$hasRoot)")
            appendLine("eBPF: attached=$ebpfAttached, err=${_ebpfError.value.ifBlank { "none" }}, drops=${_ringbufDrops.value}")
            appendLine("守护状态: stale=${_daemonStale.value}, tracked=${snap?.stats?.tracked ?: 0}, frozen=${snap?.stats?.frozen ?: 0}")
            appendLine("动态保护数: ${_protectedRoles.value.size}, 永久免冻数: ${_pinnedExemptPackages.value.size}")
            appendLine("--- 环境体检明细 ---")
            checks.forEach { c ->
                appendLine("[${if (c.ok) "PASS" else "WARN"}] ${c.title}: ${c.status} | ${c.detail}")
            }
        }
    }

    /** Runs a comprehensive cross-ROM environment & daemon health diagnostic. */
    fun runEnvironmentDiagnostics(includeLatencyTest: Boolean): List<DiagCheckItem> {
        val out = ArrayList<DiagCheckItem>()
        if (!hasRoot && openRootShell()) {
            hasRoot = true
            _hasRootFlow.value = true
        }
        val env = _rootEnv.value
        out += DiagCheckItem(
            title = "Root 通道与管理器",
            status = if (hasRoot) "正常 (${env.rootProvider})" else "未授权",
            detail = if (hasRoot) "su 常驻通道已连通，可直接读写 cgroup v2 与守护进程" else "请先在主页授予 Magisk / KernelSU / APatch Root 权限",
            ok = hasRoot,
        )
        val daemonAlive = hasRoot && !_daemonStale.value && execRoot("pidof freezerx-daemon 2>/dev/null").trim().isNotBlank()
        out += DiagCheckItem(
            title = "守护进程心跳与存活",
            status = if (daemonAlive) "在线" else "异常/离线",
            detail = if (daemonAlive) "freezerx-daemon 进程存活且心跳新鲜（oom_score_adj=-900）" else "守护进程未运行或心跳超时，可尝试在主页重新开启或重刷辅助模块",
            ok = daemonAlive,
        )
        val btfExists = hasRoot && execRoot("[ -r /sys/kernel/btf/vmlinux ] && echo 1 || echo 0").trim() == "1"
        val ebpfErrStr = _ebpfError.value
        out += DiagCheckItem(
            title = "原生 eBPF Binder 唤醒探针",
            status = if (ebpfAttached) "已挂载" else "冻结已停用",
            detail = when {
                ebpfAttached -> "tracepoint/binder_transaction 正常运行（ringbuf 丢包：${_ringbufDrops.value}）"
                ebpfErrStr.isNotBlank() -> "eBPF 加载失败，已安全停用冻结。原因：$ebpfErrStr"
                !btfExists -> "内核缺少 /sys/kernel/btf/vmlinux，已安全停用冻结以防死锁"
                else -> "未挂载 eBPF 探针，守护进程已自动停用冻结以防同步 Binder 死锁"
            },
            ok = ebpfAttached,
        )
        val cg2Check = if (hasRoot) execRoot("grep -m1 ' cgroup2 ' /proc/mounts 2>/dev/null | awk '{print \$2}'").trim() else ""
        val cgWritable = if (hasRoot && cg2Check.isNotBlank()) {
            execRoot("find '$cg2Check' -maxdepth 3 -name cgroup.freeze 2>/dev/null | head -n 1").trim().isNotBlank()
        } else false
        out += DiagCheckItem(
            title = "内核 cgroup v2 冻结器",
            status = when {
                cg2Check.isNotBlank() && cgWritable -> "可写就绪"
                cg2Check.isNotBlank() -> "已挂载（无 freeze 节点）"
                else -> "未检测到"
            },
            detail = if (cg2Check.isNotBlank()) "挂载点：$cg2Check${if (cgWritable) " · cgroup.freeze 节点存在" else " · 未找到 cgroup.freeze 节点"}" else "未能读取 cgroup2 挂载路径",
            ok = cg2Check.isNotBlank() && cgWritable,
        )
        val pendingReboot = hasRoot && execRoot("[ -d /data/adb/modules_update/freezerx_helper ] && echo 1 || echo 0").trim() == "1"
        val helperOk = env.helperInstalled && env.helperVersionCode >= BUNDLED_HELPER_VERSION_CODE && !pendingReboot
        out += DiagCheckItem(
            title = "开机自启与阻塞看门狗模块",
            status = when {
                pendingReboot -> "已安装（待重启生效）"
                helperOk -> "最新 v$BUNDLED_HELPER_VERSION_NAME"
                env.helperInstalled -> "有新版可升"
                else -> "未安装"
            },
            detail = when {
                pendingReboot -> "模块已暂存于 modules_update，请重启手机以启用毫秒级崩溃解冻看门狗"
                helperOk -> "已安装最新零轮询阻塞式看门狗与卸载清理模块"
                else -> "建议在「开机自启与防掉模块」一键刷入 v$BUNDLED_HELPER_VERSION_NAME"
            },
            ok = helperOk,
        )
        val batteryOk = dev.freezerx.app.ui.OemPermissionNavigator.isIgnoringBatteryOptimizations(context)
        out += DiagCheckItem(
            title = "系统电池优化白名单",
            status = if (batteryOk) "已放行" else "受限",
            detail = if (batteryOk) "已忽略系统电池优化，息屏采样与微胶囊更稳定" else "建议前往「权限管理」放行电池无限制",
            ok = batteryOk,
        )
        if (hasRoot) {
            val pingId = System.currentTimeMillis()
            val t0 = android.os.SystemClock.elapsedRealtime()
            execRoot("rm -f /data/adb/freezerx/ping_ack; printf 'PING %d\\n' $pingId >> /data/adb/freezerx/cmd.txt 2>/dev/null")
            var rttMs = -1L
            for (attempt in 0 until 20) {
                Thread.sleep(25L)
                val ack = execRoot("cat /data/adb/freezerx/ping_ack 2>/dev/null").trim()
                if (ack.startsWith("$pingId ")) {
                    rttMs = android.os.SystemClock.elapsedRealtime() - t0
                    break
                }
            }
            out += DiagCheckItem(
                title = "守护进程往返响应延迟",
                status = if (rttMs >= 0L) "${rttMs} ms" else "超时",
                detail = if (rttMs >= 0L) "原生 C 守护进程在线且响应迅速，冻结/解冻通道健康" else "未收到守护进程回执，请重启守护进程后重试",
                ok = rttMs in 0L..600L,
            )
        }
        return out
    }

    fun syncConfigNow() {
        lastConfigSyncAt = 0L
    }

    fun rescanDualApps() {
        hasScannedDualOnce = false
        lastDualScanAt = 0L
        lastConfigSyncAt = 0L
    }

    /** Root-backed ingestion of daemon power_samples.csv + authoritative dumpsys batterystats sync. */
    fun ingestDaemonPowerAsync() {
        if (!hasRoot) return
        Thread({
            val csvFile = File("/data/adb/freezerx/power_samples.csv")
            if (csvFile.canRead()) {
                PowerMonitor.get(context).ingestDaemonPowerLog()
            } else {
                val csvTail = execRoot("tail -n 3000 /data/adb/freezerx/power_samples.csv 2>/dev/null")
                if (csvTail.isNotBlank()) {
                    PowerMonitor.get(context).ingestDaemonPowerLines(csvTail.lineSequence())
                }
            }
            syncSystemBatteryStatsInternal()
        }, "freezerx-pwr-sync").start()
    }

    private fun syncSystemBatteryStatsInternal() {
        if (!hasRoot) return
        runCatching {
            val raw = execRoot(
                "dumpsys batterystats 2>/dev/null | awk '/Statistics since last charge:/{f=1} f{print; if(++n>=50) exit}'",
            )
            if (raw.isNotBlank()) {
                val parsed = dev.freezerx.app.power.BatteryStatsParser.parseSinceLastCharge(raw)
                if (parsed != null) {
                    PowerMonitor.get(context).applySystemBatteryStats(parsed)
                }
            }
        }
    }

    /** Executes a command on the shared hardened Root shell. */
    fun runRootCommand(cmd: String): String = execRoot(cmd)

    /** Returns installed helper module versionCode (0 if not installed), checking both active and pending update dirs. */
    fun getInstalledHelperVersionCode(): Int {
        val out = execRoot(
            """
            PROP=""
            if [ -f /data/adb/modules_update/freezerx_helper/module.prop ]; then
              PROP=/data/adb/modules_update/freezerx_helper/module.prop
            elif [ -f /data/adb/modules/freezerx_helper/module.prop ] && [ ! -f /data/adb/modules/freezerx_helper/remove ]; then
              PROP=/data/adb/modules/freezerx_helper/module.prop
            fi
            if [ -n "${'$'}PROP" ]; then
              VC=$(grep '^versionCode=' "${'$'}PROP" 2>/dev/null | head -n 1 | cut -d= -f2 | tr -dc '0-9')
              echo "${'$'}{VC:-1}"
            else
              echo 0
            fi
            """.trimIndent(),
        )
        return out.trim().toIntOrNull() ?: 0
    }

    /** Checks whether the bundled FreezerX boot-helper module is installed in /data/adb/modules or modules_update. */
    fun isHelperModuleInstalled(): Boolean = getInstalledHelperVersionCode() > 0

    /**
     * Installs the built-in assets/helper/FreezerX-helper.zip directly via Root (no external zip download).
     * Supports all mainstream Root branches:
     *  - KernelSU / KernelSU-Next / SukiSU / Zayu KSU / MKSU / RKSU
     *  - APatch / APatch Next
     *  - Magisk / Magisk Alpha / Kitsune Mask
     * Falls back to zero-unzip direct module deployment (staged in Kotlin) if CLI is missing or blocked.
     */
    fun installBundledHelperModule(): Result<String> = runCatching {
        val tmpZip = File(context.cacheDir, "FreezerX-helper.zip")
        context.assets.open("helper/FreezerX-helper.zip").use { input ->
            tmpZip.outputStream().use { output -> input.copyTo(output) }
        }
        // Pre-extract module files on the JVM side so direct fallback never requires an external `unzip` binary.
        val stageDir = File(context.cacheDir, "freezerx_helper_stage").apply {
            deleteRecursively()
            mkdirs()
        }
        context.assets.open("helper/FreezerX-helper.zip").use { raw ->
            ZipInputStream(raw).use { zis ->
                while (true) {
                    val entry = zis.nextEntry ?: break
                    if (!entry.isDirectory && !entry.name.startsWith("META-INF/") && !entry.name.contains("..")) {
                        val target = File(stageDir, entry.name)
                        target.parentFile?.mkdirs()
                        target.outputStream().use { out -> zis.copyTo(out) }
                    }
                    zis.closeEntry()
                }
            }
        }

        val script = """
            ZIP=/data/local/tmp/FreezerX-helper.zip
            STAGE='${stageDir.absolutePath}'
            cp -f '${tmpZip.absolutePath}' "${'$'}ZIP" && chmod 644 "${'$'}ZIP"
            INSTALLED=""
            CLI_ERR=""

            # 1. KernelSU family (Official / KSU-Next / SukiSU / Zayu KSU / MKSU / RKSU)
            KSUD=""
            for cand in "$(command -v ksud 2>/dev/null)" /data/adb/ksud /data/adb/ksu/bin/ksud /data/adb/ksu/ksud /sbin/ksud /debug_ramdisk/ksud; do
              if [ -n "${'$'}cand" ] && [ -x "${'$'}cand" ]; then
                KSUD="${'$'}cand"
                break
              fi
            done
            if [ -n "${'$'}KSUD" ]; then
              if "${'$'}KSUD" module install "${'$'}ZIP" 2>&1; then
                INSTALLED="KernelSU"
              else
                CLI_ERR="ksud"
              fi
            fi

            # 2. APatch / APatch Next
            if [ -z "${'$'}INSTALLED" ]; then
              APD=""
              for cand in "$(command -v apd 2>/dev/null)" /data/adb/apd /data/adb/ap/apd /data/adb/ap/bin/apd; do
                if [ -n "${'$'}cand" ] && [ -x "${'$'}cand" ]; then
                  APD="${'$'}cand"
                  break
                fi
              done
              if [ -n "${'$'}APD" ]; then
                if "${'$'}APD" module install "${'$'}ZIP" 2>&1; then
                  INSTALLED="APatch"
                else
                  CLI_ERR="apd"
                fi
              fi
            fi

            # 3. Magisk family (Official / Alpha / Kitsune / Delta)
            if [ -z "${'$'}INSTALLED" ]; then
              MAGISK=""
              for cand in "$(command -v magisk 2>/dev/null)" /sbin/magisk /debug_ramdisk/magisk /system/bin/magisk; do
                if [ -n "${'$'}cand" ] && [ -x "${'$'}cand" ]; then
                  MAGISK="${'$'}cand"
                  break
                fi
              done
              if [ -n "${'$'}MAGISK" ]; then
                if "${'$'}MAGISK" --install-module "${'$'}ZIP" 2>&1; then
                  INSTALLED="Magisk"
                else
                  CLI_ERR="magisk"
                fi
              fi
            fi

            # 4. Zero-unzip direct fallback (works even on custom KSU forks with renamed CLI or missing unzip)
            if [ -z "${'$'}INSTALLED" ]; then
              MOD_DST="/data/adb/modules/freezerx_helper"
              rm -rf /data/adb/modules_update/freezerx_helper 2>/dev/null || true
              mkdir -p "${'$'}MOD_DST" && rm -f "${'$'}MOD_DST/remove" "${'$'}MOD_DST/disable" &&
                cp -f "${'$'}STAGE/module.prop" "${'$'}MOD_DST/module.prop" &&
                cp -f "${'$'}STAGE/service.sh" "${'$'}MOD_DST/service.sh" &&
                ( [ ! -f "${'$'}STAGE/customize.sh" ] || cp -f "${'$'}STAGE/customize.sh" "${'$'}MOD_DST/customize.sh" ) &&
                ( [ ! -f "${'$'}STAGE/uninstall.sh" ] || cp -f "${'$'}STAGE/uninstall.sh" "${'$'}MOD_DST/uninstall.sh" ) &&
                chmod 0755 "${'$'}MOD_DST" "${'$'}MOD_DST/service.sh" &&
                ( [ ! -f "${'$'}MOD_DST/uninstall.sh" ] || chmod 0755 "${'$'}MOD_DST/uninstall.sh" ) &&
                chmod 0644 "${'$'}MOD_DST/module.prop" &&
                (chcon -R u:object_r:adb_data_file:s0 "${'$'}MOD_DST" 2>/dev/null || true) &&
                INSTALLED="Direct"
            fi

            rm -f "${'$'}ZIP"
            if [ -n "${'$'}INSTALLED" ]; then
              echo "OK:${'$'}INSTALLED"
            fi
        """.trimIndent()
        val out = execRoot(script)
        stageDir.deleteRecursively()
        tmpZip.delete()
        if (out.isBlank()) error("Root 权限未就绪，请先在 Root 管理器中放行 FreezerX")
        val mode = out.lineSequence().lastOrNull { it.startsWith("OK:") }?.removePrefix("OK:")
            ?: error("安装未返回成功状态：$out")
        _rootEnv.value = _rootEnv.value.copy(
            helperInstalled = true,
            helperVersionCode = BUNDLED_HELPER_VERSION_CODE,
        )
        when (mode) {
            "KernelSU" -> "已通过 KernelSU 安装开机自启辅助模块 v$BUNDLED_HELPER_VERSION_NAME，重启后自动生效"
            "APatch" -> "已通过 APatch 安装开机自启辅助模块 v$BUNDLED_HELPER_VERSION_NAME，重启后自动生效"
            "Magisk" -> "已通过 Magisk 安装开机自启辅助模块 v$BUNDLED_HELPER_VERSION_NAME，重启后自动生效"
            else -> "已直接写入 /data/adb/modules/freezerx_helper (v$BUNDLED_HELPER_VERSION_NAME)，重启后自动生效"
        }
    }

    /** Exports the bundled helper zip to /sdcard/Download so users on exotic Root managers can flash manually. */
    fun exportBundledHelperZipToDownloads(): Result<String> = runCatching {
        val fileName = "FreezerX-helper-v$BUNDLED_HELPER_VERSION_NAME.zip"
        val tmpZip = File(context.cacheDir, fileName)
        context.assets.open("helper/FreezerX-helper.zip").use { input ->
            tmpZip.outputStream().use { output -> input.copyTo(output) }
        }
        val dst = "/sdcard/Download/$fileName"
        val out = execRoot("mkdir -p /sdcard/Download && cp -f '${tmpZip.absolutePath}' '$dst' && chmod 644 '$dst' && echo OK")
        tmpZip.delete()
        if (!out.contains("OK")) error("无法写入 $dst，请确认已授予 Root 权限")
        "已导出至 Download/$fileName，可在 Root 管理器中手动刷入"
    }

    private fun uidsForPackage(packageName: String, userId: Int? = null): List<Int> {
        val uids = LinkedHashSet<Int>()
        if (userId == null || userId == 0) {
            runCatching { pm.getApplicationInfo(packageName, 0).uid }.getOrNull()?.let { uids += it }
        }
        for ((uid, pkg) in cachedDualUserApps) {
            if (pkg == packageName && (userId == null || uid / 100_000 == userId)) {
                uids += uid
            }
        }
        return uids.toList()
    }

    fun thawPackage(packageName: String, userId: Int? = null) {
        if (!hasRoot) return
        applyOptimisticState(setOf(packageName), EngineState.TEMP_THAWED, userId)
        Thread({
            val uids = uidsForPackage(packageName, userId)
            if (uids.isEmpty()) return@Thread
            val script = buildString {
                for (uid in uids) {
                    appendLine("printf 'THAW %d\\n' $uid >> /data/adb/freezerx/cmd.txt")
                    appendLine("for f in /sys/fs/cgroup/uid_${uid}/pid_*/cgroup.freeze /sys/fs/cgroup/apps/uid_${uid}/pid_*/cgroup.freeze; do [ -f \"\$f\" ] && echo 0 > \"\$f\" 2>/dev/null; done")
                }
            }
            execRoot(script)
            val suffix = if (userId != null && userId > 0) " (用户 $userId)" else ""
            addLog(LogLevel.INFO, "daemon", "已解冻应用: $packageName$suffix")
        }, "freezerx-cmd").start()
    }

    fun freezePackageNow(packageName: String, userId: Int? = null) {
        if (!hasRoot) return
        Thread({
            val info = runCatching { pm.getApplicationInfo(packageName, 0) }.getOrNull()
            if (info != null) {
                if (!isSafeManageable(info)) {
                    addLog(LogLevel.WARN, "safety", "已拦截对核心系统组件的冻结请求: $packageName")
                    return@Thread
                }
            } else if (isCoreProtected(packageName) || packageName == context.packageName) {
                addLog(LogLevel.WARN, "safety", "已拦截对核心系统组件的冻结请求: $packageName")
                return@Thread
            }
            val uids = uidsForPackage(packageName, userId)
            if (uids.isEmpty()) return@Thread
            applyOptimisticState(setOf(packageName), EngineState.FROZEN, userId)
            val script = uids.joinToString("\n") { uid -> "printf 'FREEZE %d\\n' $uid >> /data/adb/freezerx/cmd.txt" }
            if (script.isNotEmpty()) execRoot(script)
            val suffix = if (userId != null && userId > 0) " (用户 $userId)" else ""
            addLog(LogLevel.INFO, "daemon", "已发送立即冻结指令: $packageName$suffix")
        }, "freezerx-cmd").start()
    }

    @Volatile private var pendingThawAll = false

    fun thawAll() {
        if (!hasRoot) {
            pendingThawAll = true
            return
        }
        pendingThawAll = false
        // Instant optimistic UI update (< 16ms) so both Overview & Apps tabs reflect thaw immediately
        optimisticThawUntilMs = System.currentTimeMillis() + 3_000L
        val currentSnap = ClientChannel.get().snapshot.value
        val frozenApps = currentSnap?.apps?.filter { it.state == EngineState.FROZEN }.orEmpty()
        val frozenPkgs = frozenApps.map { it.packageName }.toSet()
        if (frozenPkgs.isNotEmpty()) {
            applyOptimisticState(frozenPkgs, EngineState.TEMP_THAWED, null)
        }
        Thread({
            val frozenUids = frozenApps.map { it.uid }.distinct()
            val cmdScript = buildString {
                appendLine("printf 'THAW_ALL\\n' >> /data/adb/freezerx/cmd.txt")
                for (uid in frozenUids) {
                    appendLine("printf 'THAW %d\\n' $uid >> /data/adb/freezerx/cmd.txt")
                }
                appendLine("for f in /sys/fs/cgroup/uid_*/pid_*/cgroup.freeze /sys/fs/cgroup/apps/uid_*/pid_*/cgroup.freeze; do [ -f \"\$f\" ] && [ \"\$(cat \"\$f\" 2>/dev/null)\" = \"1\" ] && echo 0 > \"\$f\" 2>/dev/null; done")
            }
            execRoot(cmdScript)
            addLog(LogLevel.INFO, "daemon", "已执行全部解冻 (${frozenUids.size} 个应用，60 秒内暂缓回冻)")
        }, "freezerx-cmd").start()
    }

    private fun applyOptimisticState(packages: Set<String>, targetState: EngineState, targetUserId: Int? = null) {
        val snap = ClientChannel.get().snapshot.value ?: return
        val updatedApps = snap.apps.map { app ->
            val userMatches = targetUserId == null || app.userId == targetUserId
            if (app.packageName in packages && userMatches) app.copy(state = targetState) else app
        }
        val frozenCount = updatedApps.count { it.state == EngineState.FROZEN }
        val tempThawedCount = updatedApps.count { it.state == EngineState.TEMP_THAWED }
        val exemptedCount = updatedApps.count { it.state == EngineState.EXEMPTED }
        val pendingCount = updatedApps.count { it.state == EngineState.PENDING_FREEZE }
        val updatedSnap = snap.copy(
            generatedAt = System.currentTimeMillis(),
            apps = updatedApps,
            stats = snap.stats.copy(
                frozen = frozenCount,
                tempThawed = tempThawedCount,
                exempted = exemptedCount,
                pendingFreeze = pendingCount,
            ),
        )
        ClientChannel.get().publishLocalSnapshot(updatedSnap, emptyList())
    }

    private fun sendDaemonCmd(cmd: String) {
        execRoot("printf '%s\n' '$cmd' >> /data/adb/freezerx/cmd.txt")
    }

    private fun loop() {
        if (!openRootShell()) {
            hasRoot = false
            _hasRootFlow.value = false
            running.set(false)
            return
        }
        hasRoot = true
        _hasRootFlow.value = true
        addLog(LogLevel.INFO, "root", "Root 权限已就绪 (uid=0)")
        detectRootEnvironment()
        deployAndStartDaemon()
        syncConfigAndManagedUids()
        if (pendingThawAll) {
            thawAll()
        }

        while (running.get()) {
            try {
                val now = System.currentTimeMillis()
                if (now - lastConfigSyncAt >= 20_000L) {
                    syncConfigAndManagedUids()
                }
                pollDaemonStatus()
            } catch (t: Throwable) {
                addLog(LogLevel.WARN, "daemon", "状态同步异常: ${t.message}")
            }
            try {
                Thread.sleep(if (uiForeground) 3_000L else 10_000L)
            } catch (_: InterruptedException) {
                break
            }
        }
    }

    private fun openRootShell(): Boolean = synchronized(shellLock) {
        val candidates = listOf(
            listOf("su", "-mm"),
            listOf("su", "--mount-master"),
            listOf("su"),
        )
        for (cmd in candidates) {
            try {
                closeRootShellUnlocked()
                val proc = ProcessBuilder(cmd).redirectErrorStream(true).start()
                rootProcess = proc
                rootIn = BufferedWriter(OutputStreamWriter(proc.outputStream))
                rootOut = BufferedReader(InputStreamReader(proc.inputStream))
                val ok = execRootUnlocked("id").contains("uid=0")
                if (ok) {
                    execRootUnlocked(
                        "export PATH=\"/data/adb/ksu/bin:/data/adb/ap/bin:/data/adb/magisk:/sbin:/debug_ramdisk:/system/bin:/system/xbin:/vendor/bin:\$PATH\"",
                    )
                    return true
                }
                closeRootShellUnlocked()
            } catch (_: Throwable) {
                closeRootShellUnlocked()
            }
        }
        false
    }

    private fun execRoot(cmd: String): String = synchronized(shellLock) {
        if (rootIn == null || rootOut == null) {
            if (!openRootShell()) return ""
        }
        execRootUnlocked(cmd)
    }

    private fun closeRootShellUnlocked() {
        runCatching { rootIn?.close() }
        runCatching { rootOut?.close() }
        runCatching { rootProcess?.destroy() }
        rootIn = null
        rootOut = null
        rootProcess = null
    }

    private val shellWatchdog = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
        Thread(r, "freezerx-su-io").apply { isDaemon = true }
    }

    private fun execRootUnlocked(cmd: String, timeoutMs: Long = 15_000L): String {
        val writer = rootIn ?: return ""
        val reader = rootOut ?: return ""
        val marker = "__FX_END_${System.nanoTime()}__"
        val future = shellWatchdog.submit<String> {
            writer.write("${cmd.trimEnd()}\necho $marker\n")
            writer.flush()
            val sb = StringBuilder()
            var sawMarker = false
            while (true) {
                val line = reader.readLine() ?: break
                if (line.contains(marker)) {
                    val before = line.substringBefore(marker)
                    if (before.isNotEmpty()) sb.append(before)
                    sawMarker = true
                    break
                }
                if (sb.isNotEmpty()) sb.append('\n')
                sb.append(line)
            }
            if (!sawMarker) {
                throw java.io.EOFException("Root shell closed before end marker")
            }
            sb.toString().trim()
        }
        return try {
            future.get(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS)
        } catch (_: Throwable) {
            future.cancel(true)
            closeRootShellUnlocked()
            ""
        }
    }

    private fun detectRootEnvironment() {
        runCatching {
            val probe = execRoot(
                """
                KREL=$(uname -r 2>/dev/null)
                CG2=$([ -f /sys/fs/cgroup/cgroup.controllers ] && echo 1 || echo 0)
                PROP=""
                if [ -f /data/adb/modules_update/freezerx_helper/module.prop ]; then
                  PROP=/data/adb/modules_update/freezerx_helper/module.prop
                elif [ -f /data/adb/modules/freezerx_helper/module.prop ] && [ ! -f /data/adb/modules/freezerx_helper/remove ]; then
                  PROP=/data/adb/modules/freezerx_helper/module.prop
                fi
                if [ -n "${'$'}PROP" ]; then
                  HLP=1
                  HLP_VER=$(grep '^versionCode=' "${'$'}PROP" 2>/dev/null | head -n 1 | cut -d= -f2 | tr -dc '0-9')
                  [ -z "${'$'}HLP_VER" ] && HLP_VER=1
                else
                  HLP=0
                  HLP_VER=0
                fi
                PROV="Root (su)"
                VER=""
                SU_VER=$(su -v 2>/dev/null | head -n 1)
                APD=""
                for c in /data/adb/ap/apd /data/adb/apd /data/adb/ap/bin/apd "$(command -v apd 2>/dev/null)"; do
                  [ -n "${'$'}c" ] && [ -x "${'$'}c" ] && APD="${'$'}c" && break
                done
                KSUD=""
                for c in "$(command -v ksud 2>/dev/null)" /data/adb/ksud /data/adb/ksu/bin/ksud /data/adb/ksu/ksud /sbin/ksud /debug_ramdisk/ksud; do
                  [ -n "${'$'}c" ] && [ -x "${'$'}c" ] && KSUD="${'$'}c" && break
                done
                MAGISK=""
                for c in "$(command -v magisk 2>/dev/null)" /sbin/magisk /debug_ramdisk/magisk /system/bin/magisk; do
                  [ -n "${'$'}c" ] && [ -x "${'$'}c" ] && MAGISK="${'$'}c" && break
                done
                # Prioritize the actively running su provider before falling back to binary existence (avoids stale leftovers)
                case "${'$'}SU_VER" in
                  *MAGISK*|*Magisk*)
                    PROV="Magisk"
                    VER=$([ -n "${'$'}MAGISK" ] && "${'$'}MAGISK" -v 2>/dev/null | head -n 1 || echo "${'$'}SU_VER")
                    ;;
                  *KernelSU*|*KSU*|*SukiSU*|*Zayu*|*MKSU*|*RKSU*)
                    PROV="KernelSU"
                    VER=$([ -n "${'$'}KSUD" ] && "${'$'}KSUD" -V 2>/dev/null | head -n 1 || echo "${'$'}SU_VER")
                    ;;
                  *APatch*)
                    PROV="APatch"
                    VER=$([ -n "${'$'}APD" ] && "${'$'}APD" -V 2>/dev/null | head -n 1 || echo "${'$'}SU_VER")
                    ;;
                esac
                if [ "${'$'}PROV" = "Root (su)" ]; then
                  if [ -n "${'$'}APD" ]; then
                    PROV="APatch"
                    VER=$("${'$'}APD" -V 2>/dev/null | head -n 1)
                  elif [ -n "${'$'}KSUD" ]; then
                    PROV="KernelSU"
                    VER=$("${'$'}KSUD" -V 2>/dev/null | head -n 1)
                  elif [ -n "${'$'}MAGISK" ]; then
                    PROV="Magisk"
                    VER=$("${'$'}MAGISK" -v 2>/dev/null | head -n 1)
                  else
                    VER="${'$'}SU_VER"
                  fi
                fi
                printf 'PROV=%s\nVER=%s\nKREL=%s\nCG2=%s\nHLP=%s\nHLP_VER=%s\n' "${'$'}PROV" "${'$'}VER" "${'$'}KREL" "${'$'}CG2" "${'$'}HLP" "${'$'}HLP_VER"
                """.trimIndent(),
            )
            val map = probe.lineSequence()
                .filter { '=' in it }
                .associate { it.substringBefore('=') to it.substringAfter('=').trim() }
            var provider = map["PROV"].orEmpty().ifBlank { "Root (su)" }
            val ver = map["VER"].orEmpty().take(36)
            val verLower = ver.lowercase()
            fun hasPkg(pkg: String): Boolean = runCatching { pm.getPackageInfo(pkg, 0) != null }.getOrDefault(false)
            when (provider) {
                "KernelSU" -> {
                    provider = when {
                        hasPkg("com.sukisu.ultra") || hasPkg("com.shirkneko.ksu") || verLower.contains("sukisu") -> "SukiSU Ultra"
                        hasPkg("com.zayu.kernelsu") || hasPkg("me.weishu.kernelsu.zayu") || verLower.contains("zayu") || ver.contains("杂鱼") -> "杂鱼 KSU"
                        hasPkg("com.rifsxd.ksunext") || verLower.contains("next") -> "KernelSU Next"
                        verLower.contains("mksu") -> "MKSU"
                        verLower.contains("rksu") -> "RKSU"
                        else -> "KernelSU"
                    }
                }
                "APatch" -> {
                    if (hasPkg("me.garfieldhan.apatch.next") || verLower.contains("next")) provider = "APatch Next"
                }
                "Magisk" -> {
                    provider = when {
                        hasPkg("io.github.huskydg.magisk") || verLower.contains("kitsune") || verLower.contains("delta") -> "Kitsune Mask"
                        hasPkg("io.github.vvb2060.magisk") || verLower.contains("alpha") -> "Magisk Alpha"
                        else -> "Magisk"
                    }
                }
            }
            val krel = map["KREL"].orEmpty().substringBefore('-').ifBlank { map["KREL"].orEmpty() }
            val krelFull = map["KREL"].orEmpty().take(36)
            _rootEnv.value = _rootEnv.value.copy(
                rootProvider = provider,
                rootVersion = ver,
                kernelRelease = krelFull.ifBlank { krel },
                cgroupV2 = map["CG2"] == "1",
                helperInstalled = map["HLP"] == "1",
                helperVersionCode = map["HLP_VER"]?.toIntOrNull() ?: 0,
            )
        }
    }

    private fun deployAndStartDaemon(forceRestart: Boolean = false) {
        try {
            val dir = File(context.filesDir, "ebpf").apply { mkdirs() }
            val localBin = File(dir, "freezerx-daemon")
            val localBpf = File(dir, "freezerx_binder.bpf.o")
            context.assets.open("ebpf/freezerx-daemon").use { src -> localBin.outputStream().use { src.copyTo(it) } }
            context.assets.open("ebpf/freezerx_binder.bpf.o").use { src -> localBpf.outputStream().use { src.copyTo(it) } }
            val forceFlag = if (forceRestart) "1" else "0"

            val out = execRoot(
                """
                mkdir -p /data/adb/freezerx
                pkill -f '/data/adb/freezerx/freezerd$' 2>/dev/null || true
                is_running() {
                  if command -v pidof >/dev/null 2>&1; then
                    pidof freezerx-daemon >/dev/null 2>&1 && return 0
                  fi
                  for p in /proc/[0-9]*/comm; do
                    [ -r "${'$'}p" ] || continue
                    [ "$(cat "${'$'}p" 2>/dev/null)" = "freezerx-daemon" ] && return 0
                  done
                  return 1
                }
                same_file() {
                  [ -f "${'$'}1" ] && [ -f "${'$'}2" ] || return 1
                  if command -v cmp >/dev/null 2>&1; then
                    cmp -s "${'$'}1" "${'$'}2" && return 0
                    return 1
                  fi
                  if command -v sha256sum >/dev/null 2>&1; then
                    [ "$(sha256sum "${'$'}1" | cut -d' ' -f1)" = "$(sha256sum "${'$'}2" | cut -d' ' -f1)" ] && return 0
                    return 1
                  fi
                  return 1
                }
                if [ "$forceFlag" = "1" ] || ! is_running || ! same_file '${localBin.absolutePath}' /data/adb/freezerx/freezerx-daemon || ! same_file '${localBpf.absolutePath}' /data/adb/freezerx/freezerx_binder.bpf.o; then
                  if command -v pkill >/dev/null 2>&1; then
                    pkill -TERM -x freezerx-daemon 2>/dev/null || pkill -TERM -f freezerx-daemon 2>/dev/null || true
                    sleep 0.5
                    if [ "$forceFlag" = "1" ]; then
                      pkill -KILL -x freezerx-daemon 2>/dev/null || pkill -KILL -f freezerx-daemon 2>/dev/null || true
                    fi
                  else
                    for p in /proc/[0-9]*/comm; do
                      [ -r "${'$'}p" ] || continue
                      if [ "$(cat "${'$'}p" 2>/dev/null)" = "freezerx-daemon" ]; then
                        pid="${'$'}p"; pid="${'$'}{pid#/proc/}"; pid="${'$'}{pid%/comm}"
                        kill "${'$'}pid" 2>/dev/null || true
                        if [ "$forceFlag" = "1" ]; then
                          sleep 0.3
                          kill -9 "${'$'}pid" 2>/dev/null || true
                        fi
                      fi
                    done
                  fi
                  sleep 0.3
                  cp -f '${localBin.absolutePath}' /data/adb/freezerx/freezerx-daemon
                  cp -f '${localBpf.absolutePath}' /data/adb/freezerx/freezerx_binder.bpf.o
                  chmod 0755 /data/adb/freezerx/freezerx-daemon
                  if command -v setsid >/dev/null 2>&1; then
                    setsid /data/adb/freezerx/freezerx-daemon </dev/null >/data/adb/freezerx/daemon.log 2>&1 &
                  elif command -v nohup >/dev/null 2>&1; then
                    nohup /data/adb/freezerx/freezerx-daemon </dev/null >/data/adb/freezerx/daemon.log 2>&1 &
                  else
                    /data/adb/freezerx/freezerx-daemon </dev/null >/data/adb/freezerx/daemon.log 2>&1 &
                  fi
                  sleep 1
                fi
                cat /data/adb/freezerx/daemon.log 2>/dev/null | tail -n 3
                # Exempt FreezerX itself from aggressive OEM background throttling (OPPO ColorOS / vivo OriginOS)
                # so status-bar notification and micro-capsule stay live without needing manual refresh.
                dumpsys deviceidle whitelist +dev.freezerx.app >/dev/null 2>&1 || true
                am set-standby-bucket dev.freezerx.app active >/dev/null 2>&1 || true
                cmd appops set dev.freezerx.app RUN_IN_BACKGROUND allow >/dev/null 2>&1 || true
                cmd appops set dev.freezerx.app RUN_ANY_IN_BACKGROUND allow >/dev/null 2>&1 || true
                """.trimIndent(),
            )
            // Persist & sync 7-day trial anchor outside /data/data so uninstall+reinstall cannot reset trial.
            val lm = dev.freezerx.app.license.LicenseManager.get(context)
            val localFirst = lm.getFirstInstallTs()
            val anchorOut = execRoot(
                """
                F=/data/adb/freezerx/.fx_anchor
                if [ -f "${'$'}F" ]; then
                  cat "${'$'}F"
                else
                  echo "$localFirst" > "${'$'}F"
                  chmod 0600 "${'$'}F"
                  echo "$localFirst"
                fi
                """.trimIndent(),
            )
            anchorOut.trim().toLongOrNull()?.let { rootTs ->
                if (rootTs > 1_600_000_000_000L) lm.syncRootTrialAnchor(rootTs)
            }
            // Read persistent hardware serial (survives ROM flash / factory reset) and /data/adb ticket backup.
            val licenseScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            lm.setRootTokenWriter { token ->
                licenseScope.launch {
                    runCatching {
                        if (token.isNullOrBlank()) {
                            execRoot("rm -f /data/adb/freezerx/.fx_license")
                        } else {
                            val safe = token.replace("'", "")
                            execRoot("mkdir -p /data/adb/freezerx && printf '%s' '$safe' > /data/adb/freezerx/.fx_license && chmod 0600 /data/adb/freezerx/.fx_license")
                        }
                    }
                }
            }
            val hwAndTok = execRoot(
                """
                SERIAL=$(getprop ro.boot.serialno 2>/dev/null)
                [ -z "${'$'}SERIAL" ] && SERIAL=$(getprop ro.serialno 2>/dev/null)
                [ -z "${'$'}SERIAL" ] && [ -r /sys/devices/soc0/serial_number ] && SERIAL=$(cat /sys/devices/soc0/serial_number 2>/dev/null)
                [ -z "${'$'}SERIAL" ] && [ -r /sys/class/android_usb/android0/iSerial ] && SERIAL=$(cat /sys/class/android_usb/android0/iSerial 2>/dev/null)
                TOK=""
                [ -f /data/adb/freezerx/.fx_license ] && TOK=$(cat /data/adb/freezerx/.fx_license 2>/dev/null)
                printf 'SERIAL=%s\nTOKEN=%s\n' "${'$'}SERIAL" "${'$'}TOK"
                """.trimIndent(),
            )
            val hwSerial = hwAndTok.lineSequence().firstOrNull { it.startsWith("SERIAL=") }?.removePrefix("SERIAL=")?.trim()
            val rootToken = hwAndTok.lineSequence().firstOrNull { it.startsWith("TOKEN=") }?.removePrefix("TOKEN=")?.trim()
            licenseScope.launch {
                runCatching { lm.syncRootHardwareAndRestore(hwSerial, rootToken) }
            }
            addLog(LogLevel.INFO, "daemon", "独立守护进程已启动: ${out.ifBlank { "running" }}")
        } catch (t: Throwable) {
            addLog(LogLevel.ERROR, "daemon", "部署守护进程失败: ${t.message}")
        }
    }

    /**
     * Safety classifier:
     *  - Core system / persistent / non-launchable system services are HARD-BLOCKED forever.
     *  - Third-party apps are managed with SMART default.
     *  - Launchable preinstalled system apps (e.g., browser, weather, video, app store) are
     *    allowed to be managed ONLY if not in the core blocklist, and default to FREE until
     *    the user explicitly chooses a stricter hosting profile.
     */
    private fun isSafeManageable(info: ApplicationInfo): Boolean {
        if (info.uid < 10_000) return false
        if (info.flags and ApplicationInfo.FLAG_PERSISTENT != 0) return false
        val pkg = info.packageName
        if (pkg == context.packageName || pkg in CORE_SYSTEM_BLOCKLIST) return false
        if (CORE_SYSTEM_PREFIXES.any { pkg.startsWith(it) }) return false
        if (isCriticalOemSystemApp(pkg)) return false
        val isSystem = (info.flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0
        if (isSystem) {
            // Only allow preinstalled system apps that have a real user-facing launcher icon.
            return pm.getLaunchIntentForPackage(pkg) != null
        }
        return true
    }

    private fun protectedRolePackages(): Set<String> {
        val set = HashSet<String>()
        set += context.packageName
        runCatching {
            val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            pm.queryIntentActivities(home, PackageManager.MATCH_DEFAULT_ONLY)
                .forEach { it.activityInfo?.packageName?.let(set::add) }
        }
        runCatching {
            Settings.Secure.getString(context.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
                ?.substringBefore('/')?.let(set::add)
        }
        runCatching {
            context.getSystemService(AccessibilityManager::class.java)
                ?.getEnabledAccessibilityServiceList(-1)
                ?.forEach { it.resolveInfo.serviceInfo?.packageName?.let(set::add) }
        }
        runCatching {
            context.getSystemService(android.telecom.TelecomManager::class.java)
                ?.defaultDialerPackage?.takeIf { it.isNotBlank() }?.let(set::add)
        }
        runCatching {
            android.provider.Telephony.Sms.getDefaultSmsPackage(context)
                ?.takeIf { it.isNotBlank() }?.let(set::add)
        }
        // Protect active VPN app (cross-ROM: AdGuard, Clash, sing-box, Tailscale, etc.) so VPN never drops!
        runCatching {
            val cm = context.getSystemService(android.net.ConnectivityManager::class.java)
            val activeVpn = cm?.allNetworks?.any { net ->
                cm.getNetworkCapabilities(net)?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN) == true
            } == true
            if (activeVpn && hasRoot) {
                val vpnOut = execRoot("dumpsys connectivity 2>/dev/null | grep -iE 'VpnInfo|ownerUid|VPN' | head -n 12")
                val uidRegex = Regex("""ownerUid[=:](\d+)""")
                for (m in uidRegex.findAll(vpnOut)) {
                    val u = m.groupValues[1].toIntOrNull() ?: continue
                    if (u >= 10_000) {
                        pm.getPackagesForUid(u % 100_000)?.forEach { set += it }
                    }
                }
            }
        }
        // Protect hidden/random-package Root managers (Magisk stub, hidden KSU/SukiSU/APatch) by label heuristic
        runCatching {
            val rootKeywords = listOf("magisk", "kernelsu", "sukisu", "apatch", "kitsune")
            for (app in pm.getInstalledApplications(0)) {
                if ((app.flags and ApplicationInfo.FLAG_SYSTEM) != 0) continue
                val lbl = pm.getApplicationLabel(app).toString().lowercase()
                if (rootKeywords.any { lbl.contains(it) }) {
                    set += app.packageName
                }
            }
        }
        return set
    }

    private fun syncConfigAndManagedUids() {
        lastConfigSyncAt = System.currentTimeMillis()
        val config = ClientChannel.get().config.value
        val g = config.global
        val protectedRoles = protectedRolePackages()
        _protectedRoles.value = protectedRoles
        val pinnedExempt = _pinnedExemptPackages.value

        val powerState = PowerMonitor.get(context).state.value
        val keepAlive = powerState.notificationEnabled || powerState.overlayEnabled
        val hasPro = dev.freezerx.app.license.LicenseManager.get(context).state.value.hasProAccess
        val cfgText = buildString {
            appendLine("enabled=${if (g.masterEnabled) 1 else 0}")
            appendLine("dry_run=${if (_dryRun.value) 1 else 0}")
            appendLine("charging_relax=${if (_chargingRelax.value) 1 else 0}")
            appendLine("keep_service_alive=${if (keepAlive) 1 else 0}")
            appendLine("dual_cell=${if (powerState.dualCellEnabled) 1 else 0}")
            appendLine("power_unit_mode=${powerState.powerUnitMode}")
            appendLine("block_chain_wake=${if (_blockChainWake.value) 1 else 0}")
            appendLine("screen_off_deep_sleep=${if (_screenOffDeepSleep.value) 1 else 0}")
            appendLine("zram_reclaim=${if (_zramReclaim.value) 1 else 0}")
            appendLine("game_focus=${if (hasPro && _gameFocusEnabled.value) 1 else 0}")
            appendLine("high_temp_extreme=${if (powerState.highTempAutoExtreme) 1 else 0}")
            appendLine("low_batt_extreme=${if (hasPro && powerState.lowBatteryAutoExtreme) 1 else 0}")
            appendLine("low_batt_threshold=${powerState.lowBatteryThreshold}")
            appendLine("bg_delay_ms=${g.backgroundDelayMs}")
            appendLine("screen_off_delay_ms=${g.screenOffDelayMs}")
            appendLine("temp_thaw_ms=${g.tempThawMs}")
            appendLine("min_oom_adj=250")
        }

        val socialSet = if (hasPro) _socialPushPackages.value else emptySet()
        val uidsSb = StringBuilder()
        val gameUidsSb = StringBuilder()
        val seenUids = HashSet<Int>()
        val seenGameUids = HashSet<Int>()
        val installed = runCatching { pm.getInstalledApplications(0) }.getOrDefault(emptyList())
        val pkgToProfileCode = HashMap<String, Int>()
        val desiredIsolatedPkgs = HashSet<String>()
        for (info in installed) {
            if (!isSafeManageable(info)) continue
            val pkg = info.packageName
            val isSystem = (info.flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0
            val isOemOrSys = isOemOrSystemPackage(pkg, isSystem)
            val code = when {
                pkg in protectedRoles || pkg in pinnedExempt -> 0
                pkg in socialSet -> 4 // Social Push-Preserving: keep :push / :MSF alive, freeze main & child procs
                isOemOrSys && pkg !in config.rules -> 0
                else -> when (config.ruleFor(pkg).toHostingProfile()) {
                    HostingProfile.FREE -> 0
                    HostingProfile.SMART -> 1
                    HostingProfile.AGGRESSIVE -> 2
                    HostingProfile.ISOLATED -> 3
                }
            }
            pkgToProfileCode[pkg] = code
            if (code == 3) desiredIsolatedPkgs += pkg
            if (hasPro && _gameFocusEnabled.value && isGameTarget(pkg) && seenGameUids.add(info.uid)) {
                gameUidsSb.append(info.uid).append('\n')
            }
            if (seenUids.add(info.uid)) {
                uidsSb.append(info.uid).append(' ').append(code).append(' ').append(pkg).append('\n')
            }
        }

        // Sync secondary / dual-app (e.g. user 999 / work profile) UIDs (cached 10m; supports comma-separated UIDs on Android 13-16)
        if (_dualAppSync.value) {
            val nowMs = System.currentTimeMillis()
            if (!hasScannedDualOnce || nowMs - lastDualScanAt >= 600_000L) {
                hasScannedDualOnce = true
                lastDualScanAt = nowMs
                val uidRegex = Regex("""package:([^\s]+)\s+uid:([0-9,]+)""")
                val pkgOnlyRegex = Regex("""package:([^\s]+)""")
                val found = LinkedHashSet<Pair<Int, String>>()
                val allUsersOut = execRoot("pm list packages -U --user all 2>/dev/null")
                if (allUsersOut.isNotBlank()) {
                    for (m in uidRegex.findAll(allUsersOut)) {
                        val pkg = m.groupValues[1]
                        for (uidStr in m.groupValues[2].split(',')) {
                            val uid = uidStr.trim().toIntOrNull() ?: continue
                            if (uid >= 100_000) found.add(uid to pkg)
                        }
                    }
                }
                // Ensure all secondary/clone users reported by `pm list users` are scanned even if `--user all` omitted some (e.g. User 999/95)
                val coveredUsers = found.mapTo(HashSet()) { it.first / 100_000 }
                val usersOut = execRoot("pm list users 2>/dev/null")
                val secondaryUsers = Regex("""UserInfo\{(\d+):""")
                    .findAll(usersOut)
                    .mapNotNull { it.groupValues[1].toIntOrNull() }
                    .filter { it > 0 && it !in coveredUsers }
                    .toList()
                if (secondaryUsers.isNotEmpty()) {
                    val primaryAppIds = installed.associate { it.packageName to (it.uid % 100_000) }
                    for (userId in secondaryUsers) {
                        val perUserOut = execRoot("pm list packages -U --user $userId 2>/dev/null")
                        var matchedWithUid = false
                        for (m in uidRegex.findAll(perUserOut)) {
                            val pkg = m.groupValues[1]
                            for (uidStr in m.groupValues[2].split(',')) {
                                val uid = uidStr.trim().toIntOrNull() ?: continue
                                if (uid / 100_000 == userId) {
                                    found.add(uid to pkg)
                                    matchedWithUid = true
                                }
                            }
                        }
                        if (!matchedWithUid) {
                            val plainOut = execRoot("pm list packages --user $userId 2>/dev/null")
                            for (m in pkgOnlyRegex.findAll(plainOut)) {
                                val pkg = m.groupValues[1]
                                val appId = primaryAppIds[pkg] ?: continue
                                found.add((userId * 100_000 + appId) to pkg)
                            }
                        }
                    }
                }
                cachedDualUserApps = found.toList()
                _dualUserApps.value = cachedDualUserApps
            }
            for ((uid, pkg) in cachedDualUserApps) {
                if (!seenUids.add(uid)) continue
                if (isCoreProtected(pkg) || isCriticalOemSystemApp(pkg) || pkg == context.packageName || pkg in protectedRoles) continue
                val userId = uid / 100_000
                val dualKey = "$pkg@$userId"
                // Independent dual-app rule takes priority over user-0 rule!
                val code = when {
                    dualKey in socialSet -> 4
                    dualKey in config.rules -> when (config.ruleFor(dualKey).toHostingProfile()) {
                        HostingProfile.FREE -> 0
                        HostingProfile.SMART -> 1
                        HostingProfile.AGGRESSIVE -> 2
                        HostingProfile.ISOLATED -> 3
                    }
                    pkg in pkgToProfileCode -> pkgToProfileCode[pkg] ?: 1
                    pkg in socialSet -> 4
                    !isOemOrSystemPackage(pkg, false) -> when (config.ruleFor(pkg).toHostingProfile()) {
                        HostingProfile.FREE -> 0
                        HostingProfile.SMART -> 1
                        HostingProfile.AGGRESSIVE -> 2
                        HostingProfile.ISOLATED -> 3
                    }
                    else -> continue
                }
                uidsSb.append(uid).append(' ').append(code).append(' ').append(pkg).append('\n')
            }
        }

        val tmpCfg = File(context.filesDir, "daemon_config.txt").apply { writeText(cfgText) }
        val tmpUids = File(context.filesDir, "managed_uids.txt").apply { writeText(uidsSb.toString()) }
        val tmpGames = File(context.filesDir, "game_uids.txt").apply { writeText(gameUidsSb.toString()) }
        val appOpsCmd = buildString {
            // Apply & persist native AOSP AppOps RUN_ANY_IN_BACKGROUND restriction for ISOLATED (profile=3) apps.
            // Persisted both in prefs and /data/adb/freezerx/isolated_appops.txt so restart/wipe/uninstall always restores!
            val toRestrict = desiredIsolatedPkgs - appliedIsolatedAppOps
            val toRestore = appliedIsolatedAppOps - desiredIsolatedPkgs
            for (pkg in toRestrict) {
                append("cmd appops set ").append(pkg).append(" RUN_ANY_IN_BACKGROUND ignore 2>/dev/null; ")
                appliedIsolatedAppOps += pkg
            }
            for (pkg in toRestore) {
                append("cmd appops set ").append(pkg).append(" RUN_ANY_IN_BACKGROUND allow 2>/dev/null; ")
                appliedIsolatedAppOps -= pkg
            }
            if (toRestrict.isNotEmpty() || toRestore.isNotEmpty()) {
                prefs.edit().putStringSet(KEY_ISOLATED_APPOPS, appliedIsolatedAppOps.toSet()).apply()
            }
        }
        val tmpAppOps = File(context.filesDir, "isolated_appops.txt").apply {
            writeText(appliedIsolatedAppOps.sorted().joinToString("\n") + if (appliedIsolatedAppOps.isNotEmpty()) "\n" else "")
        }
        execRoot(
            "cp -f ${tmpCfg.absolutePath} /data/adb/freezerx/daemon_config.txt.tmp && " +
                "mv -f /data/adb/freezerx/daemon_config.txt.tmp /data/adb/freezerx/daemon_config.txt && " +
                "cp -f ${tmpUids.absolutePath} /data/adb/freezerx/managed_uids.txt.tmp && " +
                "mv -f /data/adb/freezerx/managed_uids.txt.tmp /data/adb/freezerx/managed_uids.txt && " +
                "cp -f ${tmpGames.absolutePath} /data/adb/freezerx/game_uids.txt.tmp && " +
                "mv -f /data/adb/freezerx/game_uids.txt.tmp /data/adb/freezerx/game_uids.txt && " +
                "cp -f ${tmpAppOps.absolutePath} /data/adb/freezerx/isolated_appops.txt.tmp && " +
                "mv -f /data/adb/freezerx/isolated_appops.txt.tmp /data/adb/freezerx/isolated_appops.txt" +
                if (appOpsCmd.isNotEmpty()) "; $appOpsCmd" else "",
        )
    }

    private fun detectForegroundPackage(): String? {
        val out = execRoot("dumpsys activity activities 2>/dev/null | grep -E 'topResumedActivity=ActivityRecord|mResumedActivity: ActivityRecord|ResumedActivity: ActivityRecord'")
        val preferred = out.lineSequence().firstOrNull { it.contains("topResumedActivity=ActivityRecord") }
            ?: out.lineSequence().firstOrNull()
            ?: return null
        return Regex("""u\d+\s+([a-zA-Z0-9_.]+)/""").find(preferred)?.groupValues?.getOrNull(1)
    }

    private fun pollDaemonStatus() {
        val file = File("/data/adb/freezerx/status.json")
        val raw = if (file.canRead()) {
            runCatching { file.readText() }.getOrNull()
        } else {
            execRoot("cat /data/adb/freezerx/status.json 2>/dev/null")
        }
        if (raw.isNullOrBlank()) return

        val root = JSONObject(raw)
        val daemonTs = root.optLong("ts", 0L)
        val screenOnHint = root.optBoolean("screenOn", true)
        val nowPollMs = System.currentTimeMillis()
        // Allow 60s heartbeat window when screen is off (deep idle tick is 15s), 20s when screen is on
        val staleThresholdMs = if (screenOnHint) 20_000L else 60_000L
        val isStale = daemonTs <= 0L || (nowPollMs - daemonTs) > staleThresholdMs
        _daemonStale.value = isStale
        if (isStale && hasRoot && (nowPollMs - lastAutoRestartAttemptAt) >= 30_000L) {
            lastAutoRestartAttemptAt = nowPollMs
            addLog(LogLevel.WARN, "daemon", "检测到守护进程心跳超时，正在解冻残留并强制重启守护进程…")
            runCatching {
                thawAll()
                deployAndStartDaemon(forceRestart = true)
            }
        }
        val ebpf = root.optBoolean("ebpf", false)
        val ebpfErr = root.optString("ebpfErr", "").trim()
        _ebpfError.value = ebpfErr
        _ringbufDrops.value = root.optLong("ringbufDrops", 0L).coerceAtLeast(0L)
        if (root.has("gameFocusActive")) {
            _gameFocusActive.value = root.optBoolean("gameFocusActive", false)
        }
        val dryRun = root.optBoolean("dryRun", false)
        val screenOn = root.optBoolean("screenOn", true)
        val cycleCount = root.optInt("cycleCount", -1)
        val chargeFull = root.optInt("chargeFull", -1)
        val chargeDesign = root.optInt("chargeDesign", -1)
        val daemonFgUid = root.optInt("fgUid", -1)
        val daemonBlocked = root.optLong("blockedWakes", 0L).coerceAtLeast(0L)
        if (root.has("reclaimSupported")) {
            val rec = root.optBoolean("reclaimSupported", false)
            _reclaimSupported.value = rec
            if (_rootEnv.value.reclaimSupported != rec || _rootEnv.value.ebpfAttached != ebpf) {
                _rootEnv.value = _rootEnv.value.copy(ebpfAttached = ebpf, reclaimSupported = rec)
            }
        } else if (_rootEnv.value.ebpfAttached != ebpf) {
            _rootEnv.value = _rootEnv.value.copy(ebpfAttached = ebpf)
        }
        val todayStr = todayDayKey()
        if (todayStr != wakeDayKey) {
            wakeDayKey = todayStr
            localWakeCounts.clear()
            localWakeSources.clear()
            wakeBreakdownByPkg.clear()
            _blockedWakesToday.value = 0L
            lastDaemonBlockedRaw = daemonBlocked
            persistWakesIfNeeded(force = true)
        } else {
            val delta = if (daemonBlocked >= lastDaemonBlockedRaw) daemonBlocked - lastDaemonBlockedRaw else daemonBlocked
            lastDaemonBlockedRaw = daemonBlocked
            if (delta > 0L) {
                _blockedWakesToday.value = _blockedWakesToday.value + delta
                persistWakesIfNeeded(force = false)
            }
        }
        if (daemonFgUid >= 10_000) {
            runCatching { pm.getPackagesForUid(daemonFgUid % 100_000)?.firstOrNull() }
                .getOrNull()?.let { fgPkg ->
                    lastFgPkg = fgPkg
                    lastFgPollAt = System.currentTimeMillis()
                    if (_gameFocusEnabled.value && dev.freezerx.app.license.LicenseManager.get(context).state.value.hasProAccess) {
                        val inGame = isGameTarget(fgPkg)
                        if (inGame && !_gameFocusActive.value) {
                            _gameFocusActive.value = true
                            addLog(LogLevel.INFO, "game", "游戏专注模式已激活 ($fgPkg)：立即冻结其余后台释放内存")
                            freezeAllBackgroundNow(excludePkg = fgPkg)
                        } else if (!inGame && _gameFocusActive.value) {
                            _gameFocusActive.value = false
                            addLog(LogLevel.INFO, "game", "已退出游戏专注模式，恢复常规智能托管")
                        }
                    }
                }
        }
        ebpfAttached = ebpf

        if (root.has("powerUnitUa")) {
            PowerMonitor.get(context).syncDaemonUnit(root.optBoolean("powerUnitUa", true))
        }
        PowerMonitor.get(context).updateBatteryHealth(cycleCount, chargeFull, chargeDesign)
        val nowMs = System.currentTimeMillis()
        val ingestIntervalMs = if (root.optBoolean("screenOn", true)) 10_000L else 60_000L
        if (lastPowerIngestAt == 0L || nowMs - lastPowerIngestAt >= ingestIntervalMs) {
            lastPowerIngestAt = nowMs
            val csvFile = File("/data/adb/freezerx/power_samples.csv")
            if (csvFile.canRead()) {
                PowerMonitor.get(context).ingestDaemonPowerLog()
            } else {
                val csvTail = execRoot("tail -n 3000 /data/adb/freezerx/power_samples.csv 2>/dev/null")
                if (csvTail.isNotBlank()) {
                    PowerMonitor.get(context).ingestDaemonPowerLines(csvTail.lineSequence())
                }
            }
            syncSystemBatteryStatsInternal()
        }

        if (!daemonLogSeeded) {
            daemonLogSeeded = true
            addLog(
                LogLevel.INFO,
                "system",
                "设备 ${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) · ${if (ebpf) "原生 eBPF 已挂载" else "Root cgroup v2 模式"}",
            )
            val dlog = execRoot("tail -n 15 /data/adb/freezerx/daemon.log 2>/dev/null")
            if (dlog.isNotBlank()) {
                dlog.lineSequence().filter { it.isNotBlank() }.forEach { line ->
                    addLog(LogLevel.DEBUG, "ebpf", line.trim())
                }
            }
        }

        val appsArr = root.optJSONArray("apps")
        val runtimeApps = ArrayList<AppRuntime>()
        val wakes = ArrayList<WakeLeaderboardItem>()
        var frozenTotal = 0
        var exemptedTotal = 0
        var pendingTotal = 0
        var tempThawTotal = 0
        val currentStates = HashMap<String, EngineState>()
        var fgPkgCached: String? = if (screenOn) lastFgPkg else null
        var fgPkgQueried = daemonFgUid >= 10_000 && (daemonFgUid % 100_000) >= 10_000
        if (screenOn && !fgPkgQueried && nowMs - lastFgPollAt >= 30_000L) {
            lastFgPollAt = nowMs
            fgPkgQueried = true
            fgPkgCached = detectForegroundPackage()
            lastFgPkg = fgPkgCached
        }
        fun lazyForegroundPackage(): String? {
            if (!screenOn) return null
            if (!fgPkgQueried) {
                fgPkgQueried = true
                lastFgPollAt = nowMs
                fgPkgCached = detectForegroundPackage()
                lastFgPkg = fgPkgCached
            }
            return fgPkgCached
        }

        if (appsArr != null) {
            for (i in 0 until appsArr.length()) {
                val o = appsArr.optJSONObject(i) ?: continue
                val uid = o.optInt("uid", -1)
                val pkg = o.optString("pkg", "")
                if (uid < 0 || pkg.isBlank()) continue
                val stateStr = o.optString("state", "ACTIVE")
                val procs = o.optInt("procs", 1)
                val frozenCnt = o.optInt("frozen", 0)
                val rssKb = o.optLong("rssKb", -1L)
                val minAdj = o.optInt("minAdj", 0)
                val daemonWakeCount = o.optInt("wakes", 0)
                val wakeFromUid = o.optInt("wakeFromUid", -1)

                val rawState = runCatching { EngineState.valueOf(stateStr) }.getOrDefault(EngineState.ACTIVE)
                val state = if (rawState == EngineState.FROZEN && System.currentTimeMillis() < optimisticThawUntilMs) {
                    EngineState.TEMP_THAWED
                } else {
                    rawState
                }
                val userId = uid / 100_000
                val appStateKey = "$userId:$pkg"
                currentStates[appStateKey] = state
                when (state) {
                    EngineState.FROZEN -> frozenTotal++
                    EngineState.EXEMPTED -> exemptedTotal++
                    EngineState.PENDING_FREEZE -> pendingTotal++
                    EngineState.TEMP_THAWED -> tempThawTotal++
                    EngineState.ACTIVE -> Unit
                }

                // Compute daemon wake delta first so we never double-count an eBPF wake with a state transition
                val daemonKey = "$uid:$pkg"
                val prevRaw = lastDaemonWakeRaw[daemonKey]
                lastDaemonWakeRaw[daemonKey] = daemonWakeCount
                val wakeDelta = when {
                    prevRaw == null -> if (localWakeCounts[pkg] == null) daemonWakeCount else 0
                    daemonWakeCount >= prevRaw -> daemonWakeCount - prevRaw
                    else -> daemonWakeCount
                }

                // Track live state transitions for rich runtime logs & cross-OEM wake leaderboard
                val prevState = lastAppStates[appStateKey]
                if (prevState != null && prevState != state) {
                    val appLabel = runCatching {
                        pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
                    }.getOrDefault(pkg)
                    when {
                        state == EngineState.FROZEN -> {
                            val memStr = if (rssKb >= 1024) "${rssKb / 1024}MB" else if (rssKb > 0) "${rssKb}KB" else ""
                            addLog(LogLevel.INFO, "freeze", "已冻结 $appLabel (${procs}进程${if (memStr.isNotEmpty()) " · $memStr" else ""})")
                        }
                        prevState == EngineState.FROZEN && System.currentTimeMillis() >= optimisticThawUntilMs -> {
                            val reason = when {
                                pkg == lazyForegroundPackage() -> "前台切回"
                                state == EngineState.TEMP_THAWED -> "同步 Binder / 系统唤醒"
                                state == EngineState.EXEMPTED -> "高优先级服务保活"
                                else -> "后台活动唤醒"
                            }
                            if (wakeDelta == 0) {
                                localWakeCounts[pkg] = (localWakeCounts[pkg] ?: 0) + 1
                                localWakeSources[pkg] = reason
                                persistWakesIfNeeded(force = false)
                            }
                            addLog(LogLevel.INFO, "wake", "已唤醒 $appLabel（$reason）")
                        }
                        state == EngineState.EXEMPTED && minAdj < 250 -> {
                            addLog(LogLevel.DEBUG, "exempt", "保活豁免 $appLabel (adj=$minAdj)")
                        }
                    }
                }

                val exemptions = if (state == EngineState.EXEMPTED && minAdj < 250) {
                    listOf("高优先级保活 (adj $minAdj)")
                } else {
                    emptyList()
                }
                runtimeApps += AppRuntime(
                    packageName = pkg,
                    uid = uid,
                    userId = uid / 100_000,
                    state = state,
                    processes = List(procs.coerceAtLeast(1)) { idx ->
                        ProcessInfo(
                            pid = idx + 1,
                            frozen = idx < frozenCnt,
                            rssKb = if (idx == 0) rssKb else 0L,
                        )
                    },
                    exemptions = exemptions,
                    since = root.optLong("ts", System.currentTimeMillis()),
                    frozenSince = if (state == EngineState.FROZEN) root.optLong("ts", 0L) else 0L,
                )

                val wakeSourcesArr = o.optJSONArray("wakeSources")
                if (wakeSourcesArr != null && wakeSourcesArr.length() > 0 && wakeDelta > 0) {
                    val bd = wakeBreakdownByPkg.getOrPut(pkg) { LinkedHashMap() }
                    for (k in 0 until wakeSourcesArr.length()) {
                        val so = wakeSourcesArr.optJSONObject(k) ?: continue
                        val sUid = so.optInt("u", -1)
                        val sCnt = so.optInt("c", 0)
                        if (sCnt <= 0) continue
                        val sName = when {
                            sUid >= 10_000 -> runCatching { pm.getPackagesForUid(sUid % 100_000)?.firstOrNull() }.getOrNull() ?: "UID $sUid"
                            sUid == 1000 -> "系统框架"
                            sUid >= 0 -> "系统服务 ($sUid)"
                            else -> "未知来源"
                        }
                        bd[sName] = maxOf(bd[sName] ?: 0, sCnt)
                    }
                }
                if (wakeDelta > 0) {
                    val fromPkg = if (wakeFromUid >= 10_000) {
                        runCatching { pm.getPackagesForUid(wakeFromUid % 100_000)?.firstOrNull() }.getOrNull()
                    } else if (wakeFromUid == 1000) {
                        "系统框架"
                    } else {
                        localWakeSources[pkg]
                    }
                    localWakeCounts[pkg] = (localWakeCounts[pkg] ?: 0) + wakeDelta
                    if (!fromPkg.isNullOrBlank()) localWakeSources[pkg] = fromPkg
                    persistWakesIfNeeded(force = false)
                }
            }
        }
        for ((pkg, cnt) in localWakeCounts) {
            if (cnt > 0) {
                val srcList = wakeBreakdownByPkg[pkg]
                    ?.entries
                    ?.sortedByDescending { it.value }
                    ?.take(4)
                    ?.map { it.key to it.value }
                    .orEmpty()
                wakes += WakeLeaderboardItem(pkg, cnt, localWakeSources[pkg], srcList)
            }
        }
        lastAppStates = currentStates
        _wakeLeaderboard.value = wakes.sortedByDescending { it.wakeCount }

        val fgPkg = fgPkgCached
        val modeLabel = buildString {
            when {
                isStale -> append("守护异常 (心跳超时)")
                ebpf -> append("Root + eBPF")
                else -> append("冻结已停用 (无 eBPF)")
            }
            if (dryRun) append(" (演练)")
        }

        val kernelStatus = when {
            isStale -> KernelChannelStatus(
                type = "daemon-stale",
                connected = false,
                state = "STALE",
                detail = "守护进程心跳超时，正在尝试自动解冻并重启守护进程",
            )
            ebpf -> KernelChannelStatus(
                type = "freezerx-ebpf",
                connected = true,
                state = "CONNECTED",
                detail = "独立守护进程 + 原生 eBPF 同步 Binder 唤醒",
            )
            else -> KernelChannelStatus(
                type = "ebpf-missing",
                connected = false,
                state = "EBPF_MISSING",
                detail = if (ebpfErr.isNotBlank()) "eBPF 不可用，已安全停用冻结（$ebpfErr）" else "当前内核未挂载 eBPF，为防死锁已自动停用冻结（仅记录功耗）",
            )
        }

        val snapshot = RuntimeSnapshot(
            generatedAt = if (daemonTs > 0L) daemonTs else System.currentTimeMillis(),
            androidSdk = Build.VERSION.SDK_INT,
            configuredMode = FreezeMode.CGROUP_V2,
            activeExecutor = modeLabel,
            screenOn = screenOn,
            kernel = kernelStatus,
            apps = runtimeApps,
            stats = SnapshotStats(
                tracked = runtimeApps.size,
                frozen = frozenTotal,
                exempted = exemptedTotal,
                pendingFreeze = pendingTotal,
                tempThawed = tempThawTotal,
            ),
            foregroundPackage = fgPkg,
        )
        ClientChannel.get().publishLocalSnapshot(snapshot, drainLogs())
    }

    @Synchronized
    private fun addLog(level: LogLevel, tag: String, message: String) {
        logsBuffer += LogRecord(System.currentTimeMillis(), level, tag, message)
        if (logsBuffer.size > 200) logsBuffer.removeAt(0)
    }

    @Synchronized
    private fun drainLogs(): List<LogRecord> {
        if (logsBuffer.isEmpty()) return emptyList()
        val out = logsBuffer.toList()
        logsBuffer.clear()
        return out
    }

    companion object {
        const val BUNDLED_HELPER_VERSION_CODE = 245
        const val BUNDLED_HELPER_VERSION_NAME = "2.4.3"

        private const val KEY_CHARGING_RELAX = "charging_relax_v2"
        private const val KEY_DRY_RUN = "dry_run_mode"
        private const val KEY_SOCIAL_PUSH = "social_push_packages"
        private const val KEY_PINNED_EXEMPT = "pinned_exempt_packages"
        private const val KEY_ISOLATED_APPOPS = "isolated_appops_packages"
        const val PKG_WECHAT = "com.tencent.mm"
        const val PKG_QQ = "com.tencent.mobileqq"

        val CORE_SYSTEM_BLOCKLIST = setOf(
            "android",
            "com.android.systemui",
            "com.android.settings",
            "com.android.phone",
            "com.android.telecom",
            "com.android.dialer",
            "com.google.android.dialer",
            "com.android.mms",
            "com.android.messaging",
            "com.google.android.apps.messaging",
            "com.android.contacts",
            "com.unionpay.tsmservice",
            "com.android.launcher3",
            "com.google.android.apps.nexuslauncher",
            "com.miui.home",
            "com.miui.securitycenter",
            "com.miui.powerkeeper",
            "com.miui.daemon",
            "com.miui.core",
            "com.miui.notification",
            "com.xiaomi.xmsf",
            "com.xiaomi.misettings",
            "com.google.android.gms",
            "com.google.android.gsf",
            "com.android.vending",
            "com.android.packageinstaller",
            "com.miui.packageinstaller",
            // All mainstream Root & Xposed managers (never freeze to avoid losing su prompt / daemon control)
            "me.weishu.kernelsu",
            "com.rifsxd.ksunext",
            "com.sukisu.ultra",
            "com.shirkneko.ksu",
            "com.zayu.kernelsu",
            "me.weishu.kernelsu.zayu",
            "com.monetcarlos.monetsu",
            "me.bmax.apatch",
            "me.garfieldhan.apatch.next",
            "com.topjohnwu.magisk",
            "io.github.vvb2060.magisk",
            "io.github.huskydg.magisk",
            "org.lsposed.manager",
            "io.github.lsposed.manager",
            "org.lsposed.lspatch",
            "moe.shizuku.privileged.api",
            "com.rsuntk.kernelsu",
            "io.github.a13e300.ksuwebui",
            // OPPO / OnePlus / Realme (ColorOS / OxygenOS / RealmeUI) critical system & clock apps
            "com.coloros.alarmclock",
            "com.oneplus.deskclock",
            "com.oplus.battery",
            "com.oplus.athena",
            "com.oplus.exsystemservice",
            "com.oplus.notificationmanager",
            "com.oplus.securitypermission",
            "com.oplus.safecenter",
            "com.coloros.phonemanager",
            "com.heytap.mcs",
            "com.coloros.mcs",
            "com.oppo.launcher",
            "com.android.launcher",
            // Other major OEM system clocks, push channels & managers (vivo/iQOO, Huawei/Honor, Samsung, Meizu, Nothing, Moto)
            "com.android.deskclock",
            "com.google.android.deskclock",
            "com.sec.android.app.clockpackage",
            "com.vivo.alarmclock",
            "com.vivo.pushservice",
            "com.vivo.abe",
            "com.vivo.pem",
            "com.vivo.daemonService",
            "com.vivo.upslide",
            "com.iqoo.secure",
            "com.huawei.deskclock",
            "com.huawei.android.pushagent",
            "com.huawei.systemmanager",
            "com.huawei.powergenie",
            "com.hihonor.deskclock",
            "com.hihonor.android.pushagent",
            "com.hihonor.systemmanager",
            "com.hihonor.powergenie",
            "com.samsung.android.lool",
            "com.samsung.android.incallui",
            "com.sec.spp.push",
            "com.meizu.flyme.alarmclock",
            "com.meizu.safe",
            "com.meizu.flyme.launcher",
            "com.meizu.cloud",
            "com.meizu.ups.push",
            "com.meizu.flyme.input",
            "com.meizu.dialer",
            "com.samsung.android.dialer",
            "com.samsung.android.messaging",
            "com.samsung.android.honeyboard",
            "com.samsung.android.biometrics.app.setting",
            "com.samsung.android.sm_cn",
            "com.samsung.android.da.daagent",
            "com.samsung.android.app.aodservice",
            "com.sec.imsservice",
            "com.miui.securityinputmethod",
            "com.miui.aod",
            "com.miui.face",
            "com.miui.biometric",
            "com.oplus.securitykeyboard",
            "com.oplus.aod",
            "com.oplus.biometrics",
            "com.oplus.faceunlock",
            "com.heytap.openid",
            "com.vivo.permissionmanager",
            "com.vivo.secime.service",
            "com.vivo.fingerprint",
            "com.vivo.fingerprintui",
            "com.vivo.faceui",
            "com.vivo.doubleinstance",
            "com.vivo.aod",
            "com.hihonor.ohos.inputmethod",
            "com.huawei.ohos.inputmethod",
            "com.hihonor.permissionmanager",
            "com.hihonor.aod",
            "com.hihonor.contacts",
            "com.hihonor.mms",
            "com.sohu.inputmethod.sogou.xiaomi",
            "com.baidu.input_mi",
            "com.baidu.input_oppo",
            "com.baidu.input_vivo",
            "com.baidu.input_huawei",
            "com.iflytek.inputmethod.miui",
            "com.bbk.launcher2",
            "com.sec.android.app.launcher",
            "com.huawei.android.launcher",
            "com.hihonor.android.launcher",
            "com.nothing.launcher",
            "com.motorola.launcher3",
        )

        /**
         * Returns true for Android system apps AND OEM-preinstalled apps (even when OEMs like
         * OPPO/OnePlus/Realme install them in /data/app without FLAG_SYSTEM).
         * All such apps default to FREE (自由运行) unless explicitly changed by the user.
         */
        fun isOemOrSystemPackage(pkg: String, isSystemFlag: Boolean): Boolean {
            if (isSystemFlag) return true
            val lower = pkg.lowercase()
            return lower.startsWith("com.coloros.") ||
                lower.startsWith("com.oplus.") ||
                lower.startsWith("com.oppo.") ||
                lower.startsWith("com.oneplus.") ||
                lower.startsWith("com.realme.") ||
                lower.startsWith("com.heytap.") ||
                lower.startsWith("com.miui.") ||
                lower.startsWith("com.xiaomi.") ||
                lower.startsWith("com.vivo.") ||
                lower.startsWith("com.iqoo.") ||
                lower.startsWith("com.bbk.") ||
                lower.startsWith("com.huawei.") ||
                lower.startsWith("com.hihonor.") ||
                lower.startsWith("com.sec.android.") ||
                lower.startsWith("com.samsung.") ||
                lower.startsWith("com.meizu.") ||
                lower.startsWith("com.flyme.") ||
                lower.startsWith("com.nothing.") ||
                lower.startsWith("com.nubia.") ||
                lower.startsWith("com.android.") ||
                lower.startsWith("com.google.android.")
        }

        /**
         * Universal OEM safeguard: protects system clocks, alarms, weather/calendar widgets,
         * launchers, push channels, dialers, and permission controllers even when OEMs preload
         * them in /data/app without FLAG_SYSTEM.
         */
        private fun isCriticalOemSystemApp(pkg: String): Boolean {
            val lower = pkg.lowercase()
            val isOemPrefix = lower.startsWith("com.coloros.") ||
                lower.startsWith("com.oplus.") ||
                lower.startsWith("com.oppo.") ||
                lower.startsWith("com.oneplus.") ||
                lower.startsWith("com.realme.") ||
                lower.startsWith("com.heytap.") ||
                lower.startsWith("com.miui.") ||
                lower.startsWith("com.xiaomi.") ||
                lower.startsWith("com.vivo.") ||
                lower.startsWith("com.iqoo.") ||
                lower.startsWith("com.bbk.") ||
                lower.startsWith("com.huawei.") ||
                lower.startsWith("com.hihonor.") ||
                lower.startsWith("com.sec.android.") ||
                lower.startsWith("com.samsung.") ||
                lower.startsWith("com.meizu.") ||
                lower.startsWith("com.flyme.") ||
                lower.startsWith("com.nothing.") ||
                lower.startsWith("com.nubia.") ||
                lower.startsWith("com.android.") ||
                lower.startsWith("com.google.android.")

            if (isOemPrefix && (
                    lower.contains("weather") ||
                    lower.contains("clock") ||
                    lower.contains("calendar") ||
                    lower.contains("biometric") ||
                    lower.contains("fingerprint") ||
                    lower.contains("faceunlock") ||
                    lower.contains("securitykeyboard") ||
                    lower.contains("secime") ||
                    lower.contains(".dialer") ||
                    lower.contains(".push")
                )
            ) {
                return true
            }

            return lower.contains("alarmclock") ||
                lower.contains("deskclock") ||
                lower.contains("clockpackage") ||
                lower == "com.sec.android.daemonapp" ||
                lower.endsWith(".mcs") ||
                lower.contains(".incallui") ||
                lower.contains(".permissioncontroller") ||
                lower.contains(".packageinstaller") ||
                lower.startsWith("com.oplus.athena") ||
                lower.startsWith("com.oplus.battery") ||
                lower.startsWith("com.oplus.notificationmanager") ||
                lower.startsWith("com.oplus.exsystemservice") ||
                lower.startsWith("com.coloros.safecenter") ||
                lower == "com.heytap.mcs" ||
                lower == "com.xiaomi.xmsf" ||
                lower == "com.vivo.pushservice" ||
                lower == "com.hihonor.push" ||
                lower == "com.huawei.android.pushagent"
        }

        private const val KEY_WAKE_DAY = "wake_day_key"
        private const val KEY_WAKE_JSON = "wake_day_json"
        private const val KEY_BLOCKED_TODAY = "blocked_wakes_today"
        private const val KEY_LAST_DAEMON_BLOCKED_RAW = "last_daemon_blocked_raw"
        private const val KEY_BLOCK_CHAIN_WAKE = "block_chain_wake"
        private const val KEY_SCREEN_OFF_DEEP_SLEEP = "screen_off_deep_sleep"
        private const val KEY_ZRAM_RECLAIM = "zram_reclaim"
        private const val KEY_DUAL_APP_SYNC = "dual_app_sync"
        private const val KEY_GAME_FOCUS_ENABLED = "game_focus_enabled"
        private const val KEY_GAME_FOCUS_PKGS = "game_focus_pkgs"

        val CORE_SYSTEM_PREFIXES = listOf(
            "com.android.providers.",
            "com.android.internal.",
            "com.android.server.",
            "com.qualcomm.",
            "com.qti.",
            "org.codeaurora.",
            "com.mediatek.",
        )

        fun isCoreProtected(packageName: String): Boolean =
            packageName in CORE_SYSTEM_BLOCKLIST ||
                CORE_SYSTEM_PREFIXES.any { packageName.startsWith(it) } ||
                isCriticalOemSystemApp(packageName)

        @Volatile
        private var instance: RootFreezerController? = null

        fun get(context: Context): RootFreezerController = instance ?: synchronized(this) {
            instance ?: RootFreezerController(context.applicationContext).also { instance = it }
        }
    }
}
