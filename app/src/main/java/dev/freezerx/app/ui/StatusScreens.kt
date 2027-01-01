package dev.freezerx.app.ui

import android.os.UserHandle
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateIntAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.capsule.ContinuousRoundedRectangle
import dev.freezerx.app.channel.LinkState
import dev.freezerx.app.power.PowerLiveState
import dev.freezerx.app.power.formatShortDuration
import dev.freezerx.common.config.AppRule
import dev.freezerx.common.config.FreezeMode
import dev.freezerx.common.config.GlobalPreset
import dev.freezerx.common.config.HostingProfile
import dev.freezerx.common.config.ModuleConfig
import dev.freezerx.common.ipc.CommandType
import dev.freezerx.common.ipc.ControlCommand
import dev.freezerx.common.runtime.AppRuntime
import dev.freezerx.common.runtime.EngineState
import dev.freezerx.common.runtime.RuntimeSnapshot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import kotlin.math.abs

private data class MemorySnapshot(
    val ramTotalKb: Long = 0L,
    val ramAvailableKb: Long = 0L,
    val swapTotalKb: Long = 0L,
    val swapFreeKb: Long = 0L,
) {
    val ramUsedKb: Long get() = (ramTotalKb - ramAvailableKb).coerceAtLeast(0L)
    val ramRatio: Float get() = if (ramTotalKb > 0L) (ramUsedKb.toFloat() / ramTotalKb.toFloat()).coerceIn(0f, 1f) else 0f
    val swapUsedKb: Long get() = (swapTotalKb - swapFreeKb).coerceAtLeast(0L)
    val swapRatio: Float get() = if (swapTotalKb > 0L) (swapUsedKb.toFloat() / swapTotalKb.toFloat()).coerceIn(0f, 1f) else 0f
}

private fun readProcMemInfo(): MemorySnapshot = runCatching {
    var memTotal = 0L
    var memAvail = 0L
    var memFree = 0L
    var buffers = 0L
    var cached = 0L
    var swapTotal = 0L
    var swapFree = 0L
    File("/proc/meminfo").forEachLine { line ->
        when {
            line.startsWith("MemTotal:") -> memTotal = line.substringAfter(':').trim().substringBefore(' ').toLongOrNull() ?: 0L
            line.startsWith("MemAvailable:") -> memAvail = line.substringAfter(':').trim().substringBefore(' ').toLongOrNull() ?: 0L
            line.startsWith("MemFree:") -> memFree = line.substringAfter(':').trim().substringBefore(' ').toLongOrNull() ?: 0L
            line.startsWith("Buffers:") -> buffers = line.substringAfter(':').trim().substringBefore(' ').toLongOrNull() ?: 0L
            line.startsWith("Cached:") -> cached = line.substringAfter(':').trim().substringBefore(' ').toLongOrNull() ?: 0L
            line.startsWith("SwapTotal:") -> swapTotal = line.substringAfter(':').trim().substringBefore(' ').toLongOrNull() ?: 0L
            line.startsWith("SwapFree:") -> swapFree = line.substringAfter(':').trim().substringBefore(' ').toLongOrNull() ?: 0L
        }
    }
    if (memAvail <= 0L && memTotal > 0L) {
        memAvail = (memFree + buffers + cached).coerceAtMost(memTotal)
    }
    MemorySnapshot(memTotal, memAvail, swapTotal, swapFree)
}.getOrDefault(MemorySnapshot())

private fun formatGb(kib: Long): String = when {
    kib <= 0L -> "0 MB"
    kib < 1024L * 1024L -> String.format(Locale.US, "%.0f MB", kib / 1024.0)
    else -> String.format(Locale.US, "%.1f GB", kib / (1024.0 * 1024.0))
}

internal fun formatMemory(kib: Long): String = when {
    kib < 0 -> "—"
    kib < 1024 -> "${kib}K"
    else -> String.format(Locale.US, "%.0fM", kib / 1024.0)
}

internal fun stateLabel(state: EngineState): String = when (state) {
    EngineState.ACTIVE -> "活动中"
    EngineState.PENDING_FREEZE -> "即将冻结"
    EngineState.EXEMPTED -> "自动保活"
    EngineState.FROZEN -> "已冻结"
    EngineState.TEMP_THAWED -> "临时唤醒"
}

internal fun freezeModeLabel(mode: FreezeMode): String = when (mode) {
    FreezeMode.AUTO -> "自动择优"
    FreezeMode.CACHED_APP_OPTIMIZER -> "系统冻结器"
    FreezeMode.PROCESS_API -> "进程接口"
    FreezeMode.CGROUP_V2 -> "Cgroup v2"
}

private fun profileColor(profile: HostingProfile): Color = when (profile) {
    HostingProfile.FREE -> Color(0xFF10B981)
    HostingProfile.SMART -> Color(0xFF0A84FF)
    HostingProfile.AGGRESSIVE -> Color(0xFFF59E0B)
    HostingProfile.ISOLATED -> Color(0xFFFF453A)
}

@Composable
internal fun PageLargeTitle(title: String, subtitle: String? = null) {
    val palette = LocalFreezerPalette.current
    Column(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 2.dp)) {
        Text(
            text = title,
            fontSize = 32.sp,
            fontWeight = FontWeight.Bold,
            color = palette.content,
            letterSpacing = (-0.5).sp,
        )
        if (subtitle != null) {
            Spacer(Modifier.height(2.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = palette.secondaryContent,
            )
        }
    }
}

@Composable
internal fun FreezerSwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val palette = LocalFreezerPalette.current
    Switch(
        checked = checked,
        onCheckedChange = onCheckedChange,
        colors = SwitchDefaults.colors(
            checkedThumbColor = Color.White,
            checkedTrackColor = palette.success,
            uncheckedThumbColor = Color.White,
            uncheckedTrackColor = palette.secondaryContent.copy(alpha = 0.28f),
            uncheckedBorderColor = Color.Transparent,
        ),
    )
}

/**
 * Tab 1 — FreezerX Overview Dashboard (Kyant0 Liquid Glass + 120fps translucent cards).
 */
@Composable
fun OverviewScreen(
    snapshot: RuntimeSnapshot?,
    link: LinkState,
    config: ModuleConfig,
    power: PowerLiveState,
    rootEnv: dev.freezerx.app.root.RootEnvInfo = dev.freezerx.app.root.RootEnvInfo(),
    wakeLeaderboard: List<dev.freezerx.app.root.WakeLeaderboardItem> = emptyList(),
    isActive: Boolean = true,
    chargingRelax: Boolean = false,
    dryRun: Boolean = false,
    availableUpdate: dev.freezerx.app.update.UpdateInfo? = null,
    scrollToTopEpoch: Int = 0,
    bottomPadding: Dp = 112.dp,
    onToggleMaster: (Boolean) -> Unit,
    onRequestRoot: () -> Unit,
    onThawAll: () -> Unit,
    onFreezePackage: (String, Int) -> Unit = { _, _ -> },
    onSetStrictPackage: (String, Int) -> Unit = { _, _ -> },
    onOpenUpdate: () -> Unit = {},
    onOpenPower: () -> Unit,
    onOpenApps: () -> Unit,
    onOpenFrozenApps: () -> Unit = onOpenApps,
) {
    val palette = LocalFreezerPalette.current
    val isConnected = link == LinkState.CONNECTED
    val isRunning = isConnected && config.global.masterEnabled
    val frozenAnim by animateIntAsState(snapshot?.stats?.frozen ?: 0, tween(320), label = "frozenAnim")
    val savedMemMb = remember(snapshot) {
        val kb = snapshot?.apps?.filter { it.state == EngineState.FROZEN }
            ?.sumOf { a -> a.processes.sumOf { it.rssKb.coerceAtLeast(0L) } } ?: 0L
        String.format(Locale.US, "%.0f MB", kb / 1024.0)
    }

    var memInfo by remember { mutableStateOf(MemorySnapshot()) }
    var showMemTopSheet by remember { mutableStateOf(false) }
    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(isActive, lifecycleOwner) {
        if (!isActive) return@LaunchedEffect
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                memInfo = withContext(Dispatchers.IO) { readProcMemInfo() }
                delay(4_000L)
            }
        }
    }

    var pinnedTopKeys by remember { mutableStateOf<List<Pair<Int, String>>>(emptyList()) }
    LaunchedEffect(showMemTopSheet) {
        if (showMemTopSheet) {
            pinnedTopKeys = snapshot?.apps.orEmpty()
                .distinctBy { it.uid to it.packageName }
                .map { app -> app to app.processes.sumOf { it.rssKb.coerceAtLeast(0L) } }
                .filter { it.second > 0L }
                .sortedByDescending { it.second }
                .take(10)
                .map { it.first.uid to it.first.packageName }
        } else {
            pinnedTopKeys = emptyList()
        }
    }

    val topMemApps = remember(snapshot, showMemTopSheet, pinnedTopKeys) {
        if (!showMemTopSheet) emptyList()
        else {
            val appMap = snapshot?.apps.orEmpty()
                .distinctBy { it.uid to it.packageName }
                .associateBy { it.uid to it.packageName }
            if (pinnedTopKeys.isNotEmpty()) {
                pinnedTopKeys.mapNotNull { key ->
                    val app = appMap[key] ?: return@mapNotNull null
                    app to app.processes.sumOf { it.rssKb.coerceAtLeast(0L) }
                }
            } else {
                appMap.values
                    .map { app -> app to app.processes.sumOf { it.rssKb.coerceAtLeast(0L) } }
                    .filter { it.second > 0L }
                    .sortedByDescending { it.second }
                    .take(10)
            }
        }
    }

    val overviewCtx = androidx.compose.ui.platform.LocalContext.current

    FreezerModalSheet(
        visible = showMemTopSheet,
        title = "内存占用 Top 10",
        fullHeight = true,
        onDismiss = { showMemTopSheet = false },
    ) {
        if (topMemApps.isEmpty()) {
            item {
                LiquidGlassCard(radius = 22.dp, contentPadding = 16.dp) {
                    Text(
                        if (isConnected) "暂无运行中应用内存数据" else "授权 Root 后即可查看各应用实时内存占用",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.secondaryContent,
                    )
                }
            }
        } else {
            item(key = "memtop-header") {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                ) {
                    Text(
                        "列表已锁定排序防跳动 · 共 ${topMemApps.size} 项",
                        style = MaterialTheme.typography.labelSmall,
                        color = palette.secondaryContent,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        "重新排序",
                        style = MaterialTheme.typography.labelSmall,
                        color = palette.accent,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .clip(CircleShape)
                            .clickable {
                                pinnedTopKeys = snapshot?.apps.orEmpty()
                                    .distinctBy { it.uid to it.packageName }
                                    .map { app -> app to app.processes.sumOf { it.rssKb.coerceAtLeast(0L) } }
                                    .filter { it.second > 0L }
                                    .sortedByDescending { it.second }
                                    .take(10)
                                    .map { it.first.uid to it.first.packageName }
                            }
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
            }
            itemsIndexed(topMemApps, key = { idx, (app, _) -> "memtop:$idx:${app.uid}:${app.packageName}" }) { _, (app, rssKb) ->
                val rawLabel = rememberAppLabel(app.packageName)
                val appLabel = if (app.userId > 0) "$rawLabel (分身)" else rawLabel
                val isFrozen = app.state == EngineState.FROZEN
                val isExempted = app.state == EngineState.EXEMPTED
                LiquidGlassCard(radius = 20.dp, contentPadding = 14.dp) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        AppIconBadge(app.packageName, appLabel, size = 38.dp)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(appLabel, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, color = palette.content, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                "${formatMemory(rssKb)} · ${stateLabel(app.state)}",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (isFrozen) palette.success else palette.secondaryContent,
                            )
                        }
                        if (isFrozen) {
                            Surface(shape = CircleShape, color = palette.success.copy(alpha = 0.14f)) {
                                Text("已冻结", style = MaterialTheme.typography.labelSmall, color = palette.success, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp))
                            }
                        } else if (isExempted) {
                            Surface(shape = CircleShape, color = palette.accent.copy(alpha = 0.12f)) {
                                Text("已保活", style = MaterialTheme.typography.labelSmall, color = palette.accent, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp))
                            }
                        } else if (isConnected) {
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                LiquidActionButton(
                                    compact = true,
                                    onClick = { onSetStrictPackage(app.packageName, app.userId) },
                                ) { Text("强力", fontSize = 12.sp, fontWeight = FontWeight.SemiBold) }
                                LiquidActionButton(
                                    compact = true,
                                    prominent = true,
                                    onClick = { onFreezePackage(app.packageName, app.userId) },
                                ) { Text("冻结", fontSize = 12.sp, fontWeight = FontWeight.SemiBold) }
                            }
                        }
                    }
                }
            }
        }
    }

    val listState = rememberLazyListState()
    LaunchedEffect(scrollToTopEpoch) {
        if (scrollToTopEpoch > 0) listState.animateScrollToItem(0)
    }
    val topInset = WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + 62.dp

    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = topInset, bottom = bottomPadding),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item(key = "overview-title") {
            val kState = snapshot?.kernel?.state
            val engineLabel = when {
                kState == "STALE" -> "守护心跳异常"
                kState == "EBPF_MISSING" || (isConnected && snapshot?.kernel?.connected != true && !rootEnv.ebpfAttached) -> "冻结已停用 (无 eBPF)"
                else -> "原生 eBPF 唤醒"
            }
            PageLargeTitle(
                title = "FreezerX",
                subtitle = if (isConnected) {
                    "$engineLabel · ${power.level}% · ${String.format(Locale.US, "%.1f°C", power.tempC)}"
                } else {
                    "授权 Root 后 1 秒激活，无需重启"
                },
            )
        }

        if (availableUpdate != null) {
            item(key = "overview-update-pill") {
                LiquidGlassCard(radius = 20.dp, contentPadding = 12.dp, onClick = onOpenUpdate) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        Surface(shape = CircleShape, color = palette.accent.copy(alpha = 0.16f)) {
                            Text(
                                "新版",
                                style = MaterialTheme.typography.labelSmall,
                                color = palette.accent,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                            )
                        }
                        Spacer(Modifier.width(10.dp))
                        Text(
                            "发现新版本 v${availableUpdate.versionName} · 点击查看并直链更新",
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.SemiBold,
                            color = palette.content,
                            modifier = Modifier.weight(1f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Icon(Icons.Rounded.ChevronRight, null, tint = palette.secondaryContent, modifier = Modifier.size(18.dp))
                    }
                }
            }
        }

        // 1. Clean 3-Metric Hero Status Card (no button clutter)
        item(key = "overview-hero") {
            LiquidGlassCard(radius = 30.dp, contentPadding = 20.dp) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.weight(1f)) {
                        val kState = snapshot?.kernel?.state
                        val ebpfReady = snapshot?.kernel?.connected == true || rootEnv.ebpfAttached
                        Text(
                            text = when {
                                !isConnected -> "等待 Root 授权"
                                kState == "STALE" -> "守护进程心跳异常"
                                kState == "EBPF_MISSING" || !ebpfReady -> "冻结已停用（无 eBPF）"
                                dryRun -> "演练模式（仅观察）"
                                isRunning && power.charging && chargingRelax -> "充电暂缓冻结中"
                                isRunning -> "智冻守护中"
                                else -> "后台冻结已暂停"
                            },
                            fontSize = 21.sp,
                            fontWeight = FontWeight.Bold,
                            color = palette.content,
                        )
                        Spacer(Modifier.height(3.dp))
                        val envSubtitle = if (isConnected) {
                            val prov = rootEnv.rootProvider.ifBlank { "Root" }
                            val engine = when {
                                kState == "STALE" -> "心跳超时 · 正在尝试自动重启"
                                ebpfReady -> "eBPF 已挂载 · 同步唤醒保护中"
                                else -> "内核未挂载 eBPF · 仅记录功耗（防死锁保护）"
                            }
                            "$prov · $engine"
                        } else {
                            "授权 Root 后 1 秒在线生效"
                        }
                        Text(
                            text = envSubtitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.secondaryContent,
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    FreezerSwitch(
                        checked = config.global.masterEnabled,
                        onCheckedChange = onToggleMaster,
                    )
                }

                Spacer(Modifier.height(16.dp))

                if (!isConnected) {
                    LiquidActionButton(
                        onClick = onRequestRoot,
                        prominent = true,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("立即授权 Root 并启动", fontWeight = FontWeight.SemiBold)
                    }
                } else {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                        GlassMetricPill("已冻结", "$frozenAnim", Modifier.weight(1f), onOpenFrozenApps)
                        GlassMetricPill("冻结占用", savedMemMb, Modifier.weight(1f), onOpenApps)
                        GlassMetricPill(
                            if (power.charging) "充电功率" else "实时功耗",
                            String.format(Locale.US, "%s%.1fW", if (power.charging) "+" else "", abs(power.powerW)),
                            Modifier.weight(1f),
                            onOpenPower,
                        )
                    }
                    if (frozenAnim > 0) {
                        Spacer(Modifier.height(14.dp))
                        LiquidActionButton(
                            compact = true,
                            onClick = onThawAll,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("一键全部解冻", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
        }

        // 2. Real-time RAM & Virtual Memory (Swap / ZRAM) Card
        item(key = "overview-memory") {
            MemoryOverviewCard(mem = memInfo, onClick = { showMemTopSheet = true })
        }

        // 3. Live Power, Standby & Battery Health Card
        item(key = "overview-power") {
            val cycle = power.activeCycle
            val healthText = buildString {
                power.healthPercent?.let { append("电池健康度 $it%") }
                if (power.cycleCount >= 0) {
                    if (isNotEmpty()) append(" · ")
                    append("充放电循环 ${power.cycleCount} 次")
                }
            }
            LiquidGlassCard(radius = 28.dp, contentPadding = 18.dp, onClick = onOpenPower) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.weight(1f)) {
                        Text("能效与电池状态", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = palette.content)
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = String.format(
                                Locale.US,
                                "亮屏 %s (%.2fW) · 息屏 %s (%.2fW)",
                                formatShortDuration(cycle?.screenOnMs ?: 0L),
                                cycle?.avgScreenOnW ?: 0.0,
                                formatShortDuration(cycle?.screenOffMs ?: 0L),
                                cycle?.avgScreenOffW ?: 0.0,
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.secondaryContent,
                        )
                        if (healthText.isNotEmpty()) {
                            Spacer(Modifier.height(2.dp))
                            Text(healthText, style = MaterialTheme.typography.labelSmall, color = palette.secondaryContent)
                        }
                    }
                    Column(horizontalAlignment = Alignment.End) {
                        Text(
                            text = String.format(Locale.US, "%s%.2f W", if (power.charging) "+" else "", abs(power.powerW)),
                            fontSize = 20.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (power.charging) palette.success else palette.accent,
                        )
                        Text(
                            "${power.level}% · ${String.format(Locale.US, "%.1f°C", power.tempC)}",
                            style = MaterialTheme.typography.labelSmall,
                            color = palette.secondaryContent,
                        )
                    }
                }
                Spacer(Modifier.height(12.dp))
                MiniPowerSparkline(
                    samples = power.recentSamples,
                    modifier = Modifier.fillMaxWidth().height(48.dp),
                )
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "查看完整功耗曲线、唤醒溯源与历史周期",
                        style = MaterialTheme.typography.labelMedium,
                        color = palette.accent,
                        modifier = Modifier.weight(1f),
                    )
                    Icon(Icons.Rounded.ChevronRight, null, tint = palette.accent, modifier = Modifier.size(18.dp))
                }
            }
        }

        // 3 cards fit cleanly in one viewport above the floating bottom dock!

        // 4. Offline Quick Guide
        if (!isConnected) {
            item(key = "overview-guide") {
                LiquidGlassCard(radius = 28.dp, contentPadding = 18.dp) {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text("快速上手", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = palette.content)
                        CheckStepRow("1", "在 KernelSU / Magisk 中授予 Root", "授权后点击上方按钮，1 秒在线生效，无需重启")
                        CheckStepRow("2", "自动启用原生 eBPF 唤醒", "内置 eBPF 守护进程，实现同步 Binder 秒解冻")
                        CheckStepRow("3", "辅助模块（可选）", "如需开机自启守护与息屏记录，可在偏好设置一键刷入")
                    }
                }
            }
        }
    }
}

@Composable
private fun MemoryOverviewCard(mem: MemorySnapshot, onClick: () -> Unit = {}) {
    val palette = LocalFreezerPalette.current
    val ramPct = (mem.ramRatio * 100f).toInt()
    val swapPct = (mem.swapRatio * 100f).toInt()
    LiquidGlassCard(radius = 28.dp, contentPadding = 18.dp, onClick = onClick) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Text("内存与虚拟内存", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = palette.content, modifier = Modifier.weight(1f))
            Text("Top 10", style = MaterialTheme.typography.labelMedium, color = palette.accent)
            Icon(Icons.Rounded.ChevronRight, null, tint = palette.accent, modifier = Modifier.size(18.dp))
        }
        Spacer(Modifier.height(12.dp))
        MemoryUsageBarRow(
            label = "物理内存 (RAM)",
            detail = if (mem.ramTotalKb > 0L) {
                "${formatGb(mem.ramUsedKb)} / ${formatGb(mem.ramTotalKb)} · $ramPct%"
            } else {
                "读取中…"
            },
            ratio = mem.ramRatio,
            barColor = when {
                ramPct >= 85 -> Color(0xFFFF453A)
                ramPct >= 70 -> palette.warning
                else -> palette.accent
            },
        )
        Spacer(Modifier.height(12.dp))
        MemoryUsageBarRow(
            label = "虚拟内存 (Swap / ZRAM)",
            detail = if (mem.swapTotalKb > 0L) {
                "${formatGb(mem.swapUsedKb)} / ${formatGb(mem.swapTotalKb)} · $swapPct%"
            } else {
                "未启用"
            },
            ratio = mem.swapRatio,
            barColor = when {
                swapPct >= 85 -> palette.warning
                else -> palette.success
            },
        )
    }
}

@Composable
private fun MemoryUsageBarRow(
    label: String,
    detail: String,
    ratio: Float,
    barColor: Color,
) {
    val palette = LocalFreezerPalette.current
    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Text(label, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, color = palette.content, modifier = Modifier.weight(1f))
            Text(detail, style = MaterialTheme.typography.labelMedium, color = palette.secondaryContent)
        }
        Spacer(Modifier.height(6.dp))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(7.dp)
                .clip(CircleShape)
                .background(palette.secondaryContent.copy(alpha = 0.16f)),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(ratio.coerceIn(0f, 1f))
                    .height(7.dp)
                    .clip(CircleShape)
                    .background(barColor),
            )
        }
    }
}

@Composable
internal fun GlassSwitchLine(
    title: String,
    subtitle: String? = null,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val palette = LocalFreezerPalette.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium, color = palette.content)
            if (subtitle != null) {
                Spacer(Modifier.height(2.dp))
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = palette.secondaryContent)
            }
        }
        Spacer(Modifier.width(12.dp))
        FreezerSwitch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun GlassMetricPill(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val palette = LocalFreezerPalette.current
    val dark = LocalFreezerDark.current
    val shape = ContinuousRoundedRectangle(18.dp)
    Surface(
        modifier = modifier.clip(shape).clickable(onClick = onClick),
        shape = shape,
        color = if (dark) Color.White.copy(alpha = 0.08f) else Color.White.copy(alpha = 0.50f),
        contentColor = palette.content,
        border = BorderStroke(0.75.dp, Color.White.copy(alpha = if (dark) 0.14f else 0.65f)),
    ) {
        Column(Modifier.padding(horizontal = 11.dp, vertical = 10.dp)) {
            Text(
                value,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = palette.content,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(1.dp))
            Text(label, style = MaterialTheme.typography.labelSmall, color = palette.secondaryContent)
        }
    }
}

@Composable
private fun CheckStepRow(step: String, title: String, desc: String) {
    val palette = LocalFreezerPalette.current
    Row(verticalAlignment = Alignment.Top) {
        Box(
            modifier = Modifier
                .size(22.dp)
                .clip(CircleShape)
                .background(palette.accent.copy(alpha = 0.16f)),
            contentAlignment = Alignment.Center,
        ) {
            Text(step, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold, color = palette.accent)
        }
        Spacer(Modifier.width(10.dp))
        Column {
            Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, color = palette.content)
            Text(desc, style = MaterialTheme.typography.bodySmall, color = palette.secondaryContent)
        }
    }
}

private enum class AppTabMode(val label: String) {
    RUNNING("运行中"),
    ALL_APPS("全部应用"),
}

enum class AppCategoryFilter(val label: String) {
    ALL("全部"),
    FROZEN("已冻结"),
    USER("用户"),
    PREINSTALLED("预装"),
}

/**
 * Tab 3 — Apps & 4-Tier Hosting Profiles (preloaded IO app list, 0-lag switching).
 */
private enum class AppSortMode(val label: String) {
    DEFAULT("默认排序"),
    MEMORY("内存占用"),
    WAKES("今日唤醒"),
}

@Composable
fun AppsScreen(
    profiles: List<UserHandle>,
    cachedAppsByProfile: Map<Int, List<InstalledApp>>,
    snapshot: RuntimeSnapshot?,
    config: ModuleConfig,
    wakeLeaderboard: List<dev.freezerx.app.root.WakeLeaderboardItem> = emptyList(),
    dualUserApps: List<Pair<Int, String>> = emptyList(),
    socialPushPackages: Set<String> = emptySet(),
    hasProAccess: Boolean = false,
    externalFilterSignal: Pair<Int, AppCategoryFilter?> = 0 to null,
    scrollToTopEpoch: Int = 0,
    bottomPadding: Dp = 112.dp,
    onReloadApps: () -> Unit = {},
    onOpenActivation: () -> Unit = {},
    onToggleSocialPush: (String, Boolean) -> Unit = { _, _ -> },
    onApplySmartPreset: (Map<String, AppRule>) -> Unit = {},
    update: ((ModuleConfig) -> ModuleConfig) -> Boolean,
    send: (ControlCommand) -> Unit,
) {
    val palette = LocalFreezerPalette.current
    val dark = LocalFreezerDark.current
    val appsCtx = androidx.compose.ui.platform.LocalContext.current
    var mode by rememberSaveable { mutableStateOf(AppTabMode.ALL_APPS) }
    var filter by rememberSaveable { mutableStateOf(AppCategoryFilter.ALL) }
    var sortMode by rememberSaveable { mutableStateOf(AppSortMode.DEFAULT) }
    var strategyFilter by remember { mutableStateOf<HostingProfile?>(null) }
    var strategySheetOpen by remember { mutableStateOf(false) }
    var sortSheetOpen by remember { mutableStateOf(false) }
    var searchOpen by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var batchMode by remember { mutableStateOf(false) }
    var selectedPkgs by remember { mutableStateOf(emptySet<String>()) }
    var inspectedApp by remember { mutableStateOf<InstalledApp?>(null) }
    var smartPresetPreview by remember { mutableStateOf<dev.freezerx.app.root.SmartPresetCatalog.PresetMatchSummary?>(null) }
    var presetLoading by remember { mutableStateOf(false) }
    val appsScope = androidx.compose.runtime.rememberCoroutineScope()
    val appsListState = rememberLazyListState()

    fun ruleKeyOf(app: InstalledApp): String =
        if (app.userId > 0) "${app.packageName}@${app.userId}" else app.packageName

    LaunchedEffect(externalFilterSignal.first) {
        val target = externalFilterSignal.second
        if (externalFilterSignal.first > 0 && target != null) {
            mode = AppTabMode.ALL_APPS
            filter = target
            strategyFilter = null
        }
    }
    LaunchedEffect(scrollToTopEpoch) {
        if (scrollToTopEpoch > 0) appsListState.animateScrollToItem(0)
    }

    var profileIndex by rememberSaveable { mutableStateOf(0) }
    val profile = profiles.getOrNull(profileIndex) ?: return
    val profileUid = remember(profile) { userIdOf(profile) }
    val baseInstalled = cachedAppsByProfile[profileUid].orEmpty()
    val primaryByPkg = remember(cachedAppsByProfile) {
        cachedAppsByProfile[0].orEmpty().associateBy { it.packageName }
    }
    // Primary profile appends independent dual-app entries; secondary profile merges LauncherApps + Root dualUserApps.
    val safeInstalled = remember(baseInstalled, dualUserApps, profileUid, primaryByPkg) {
        if (profileUid == 0) {
            if (dualUserApps.isEmpty()) {
                baseInstalled
            } else {
                val dualExtras = dualUserApps.mapNotNull { (uid, pkg) ->
                    val userId = uid / 100_000
                    if (userId <= 0) return@mapNotNull null
                    val baseApp = primaryByPkg[pkg] ?: return@mapNotNull null
                    baseApp.copy(
                        label = "${baseApp.label} · 分身",
                        userId = userId,
                    )
                }.distinctBy { "${it.userId}:${it.packageName}" }
                baseInstalled + dualExtras
            }
        } else {
            val merged = LinkedHashMap<String, InstalledApp>()
            for (app in baseInstalled) {
                merged[app.packageName] = app
            }
            for ((uid, pkg) in dualUserApps) {
                if (uid / 100_000 != profileUid) continue
                if (pkg in merged) continue
                if (dev.freezerx.app.root.RootFreezerController.isCoreProtected(pkg) || pkg == appsCtx.packageName) continue
                val primary = primaryByPkg[pkg]
                if (primary != null) {
                    merged[pkg] = primary.copy(userId = profileUid)
                }
            }
            merged.values.sortedBy { it.label.lowercase() }
        }
    }
    LaunchedEffect(profiles.size) { if (profiles.size <= profileIndex) profileIndex = 0 }

    val runtimeByKey = remember(snapshot) {
        val map = HashMap<String, AppRuntime>()
        snapshot?.apps?.forEach { rt ->
            val key = if (rt.userId > 0) "${rt.packageName}@${rt.userId}" else rt.packageName
            map[key] = rt
        }
        map
    }
    val wakeByPkg = remember(wakeLeaderboard) { wakeLeaderboard.associateBy { it.packageName } }
    val needle = query.trim().lowercase()

    val displayed = remember(mode, filter, strategyFilter, sortMode, needle, safeInstalled, runtimeByKey, wakeByPkg, config.rules) {
        val base = if (mode == AppTabMode.RUNNING) {
            safeInstalled.filter { ruleKeyOf(it) in runtimeByKey }
        } else {
            safeInstalled
        }
        val filtered = base.filter { app ->
            val rKey = ruleKeyOf(app)
            val rt = runtimeByKey[rKey]
            val isSysOrOem = dev.freezerx.app.root.RootFreezerController.isOemOrSystemPackage(app.packageName, app.isSystem)
            val hp = when {
                rKey in config.rules -> config.ruleFor(rKey).toHostingProfile()
                app.packageName in config.rules -> config.ruleFor(app.packageName).toHostingProfile()
                isSysOrOem -> HostingProfile.FREE
                else -> config.ruleFor(app.packageName).toHostingProfile()
            }
            val matchFilter = if (mode == AppTabMode.RUNNING) {
                true
            } else {
                val catOk = when (filter) {
                    AppCategoryFilter.ALL -> true
                    AppCategoryFilter.USER -> !isSysOrOem
                    AppCategoryFilter.PREINSTALLED -> isSysOrOem
                    AppCategoryFilter.FROZEN -> rt?.state == EngineState.FROZEN
                }
                val stratOk = strategyFilter == null || hp == strategyFilter
                catOk && stratOk
            }
            val matchQuery = needle.isEmpty() ||
                app.label.lowercase().contains(needle) ||
                app.packageName.lowercase().contains(needle)
            matchFilter && matchQuery
        }
        when (sortMode) {
            AppSortMode.MEMORY -> filtered.sortedWith(
                compareByDescending<InstalledApp> { app ->
                    runtimeByKey[ruleKeyOf(app)]?.processes?.sumOf { it.rssKb.coerceAtLeast(0L) } ?: -1L
                }.thenBy { it.label.lowercase() },
            )
            AppSortMode.WAKES -> filtered.sortedWith(
                compareByDescending<InstalledApp> { wakeByPkg[it.packageName]?.wakeCount ?: 0 }
                    .thenBy { it.label.lowercase() },
            )
            AppSortMode.DEFAULT -> filtered.sortedWith(
                compareByDescending<InstalledApp> { runtimeByKey[ruleKeyOf(it)]?.state == EngineState.FROZEN }
                    .thenByDescending { ruleKeyOf(it) in runtimeByKey }
                    .thenBy { it.label.lowercase() },
            )
        }
    }

    smartPresetPreview?.let { summary ->
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { smartPresetPreview = null },
            title = { Text("一键套用云端推荐配置", fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    if (summary.totalMatched == 0) {
                        "本机暂未匹配到可优化的常见第三方应用（${summary.sourceLabel}）。"
                    } else {
                        "数据来源：${summary.sourceLabel}\n\n" +
                            "已为本机匹配 ${summary.totalMatched} 个应用：\n" +
                            "• 强力省电：${summary.aggressiveCount} 个\n" +
                            "• 智能托管：${summary.smartCount} 个\n" +
                            "• 自由运行：${summary.freeCount} 个（含短信、银联、输入法、GKD 等）" +
                            if (summary.isolatedCount > 0) "\n• 严格隔离：${summary.isolatedCount} 个" else ""
                    },
                    style = MaterialTheme.typography.bodyMedium,
                )
            },
            confirmButton = {
                if (summary.totalMatched > 0) {
                    androidx.compose.material3.Button(
                        onClick = {
                            onApplySmartPreset(summary.rules)
                            smartPresetPreview = null
                        },
                    ) { Text("立即套用") }
                }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(onClick = { smartPresetPreview = null }) { Text("取消") }
            },
        )
    }

    // One-stop Single-App Control Panel Sheet
    val detailApp = inspectedApp
    FreezerModalSheet(
        visible = detailApp != null,
        title = detailApp?.label ?: "",
        onDismiss = { inspectedApp = null },
    ) {
        val app = detailApp ?: return@FreezerModalSheet
        val rKey = ruleKeyOf(app)
        val rt = runtimeByKey[rKey]
        val isSysOrOem = dev.freezerx.app.root.RootFreezerController.isOemOrSystemPackage(app.packageName, app.isSystem)
        val curRule = when {
            rKey in config.rules -> config.ruleFor(rKey)
            app.packageName in config.rules -> config.ruleFor(app.packageName)
            isSysOrOem -> HostingProfile.FREE.toAppRule(rKey)
            else -> config.ruleFor(app.packageName)
        }
        val curProfile = curRule.toHostingProfile()
        val rssKb = rt?.processes?.sumOf { it.rssKb.coerceAtLeast(0L) } ?: 0L
        val wakeInfo = wakeByPkg[app.packageName]
        val isSocialEligible = app.packageName == dev.freezerx.app.root.RootFreezerController.PKG_WECHAT ||
            app.packageName == dev.freezerx.app.root.RootFreezerController.PKG_QQ
        val socialOn = rKey in socialPushPackages || (app.userId == 0 && app.packageName in socialPushPackages)

        item {
            LiquidGlassCard(radius = 22.dp, contentPadding = 16.dp) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    AppIconBadge(app.packageName, app.label, size = 44.dp)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(app.label, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = palette.content)
                        Text(
                            if (app.userId > 0) "${app.packageName} · 分身用户 ${app.userId}" else app.packageName,
                            style = MaterialTheme.typography.labelSmall,
                            color = palette.secondaryContent,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Surface(
                        shape = CircleShape,
                        color = (if (rt?.state == EngineState.FROZEN) palette.success else palette.accent).copy(alpha = 0.16f),
                    ) {
                        Text(
                            rt?.let { stateLabel(it.state) } ?: "未运行",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = if (rt?.state == EngineState.FROZEN) palette.success else palette.accent,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        )
                    }
                }
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    GlassMetricPill("进程数", "${rt?.processes?.size ?: 0}", Modifier.weight(1f)) {}
                    GlassMetricPill("内存", if (rssKb > 0L) formatMemory(rssKb) else "—", Modifier.weight(1f)) {}
                    GlassMetricPill("今日唤醒", "${wakeInfo?.wakeCount ?: 0} 次", Modifier.weight(1f)) {}
                }
                if (rt != null) {
                    Spacer(Modifier.height(12.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        LiquidActionButton(
                            compact = true,
                            prominent = rt.state != EngineState.FROZEN,
                            onClick = {
                                send(ControlCommand(CommandType.FREEZE_NOW, app.packageName, app.userId))
                                inspectedApp = null
                            },
                            modifier = Modifier.weight(1f),
                        ) { Text("立即冻结", fontSize = 13.sp, fontWeight = FontWeight.SemiBold) }
                        LiquidActionButton(
                            compact = true,
                            onClick = {
                                send(ControlCommand(CommandType.THAW, app.packageName, app.userId))
                                inspectedApp = null
                            },
                            modifier = Modifier.weight(1f),
                        ) { Text("临时解冻", fontSize = 13.sp, fontWeight = FontWeight.SemiBold) }
                    }
                }
            }
        }

        item {
            val detailCtx = androidx.compose.ui.platform.LocalContext.current
            val detailRoot = remember { dev.freezerx.app.root.RootFreezerController.get(detailCtx) }
            val pinnedSet by detailRoot.pinnedExemptPackages.collectAsState()
            val protectedSet by detailRoot.protectedRoles.collectAsState()
            val isPinned = app.packageName in pinnedSet
            val isRoleProtected = app.packageName in protectedSet || dev.freezerx.app.root.RootFreezerController.isCoreProtected(app.packageName)
            LiquidGlassCard(radius = 22.dp, contentPadding = 16.dp) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Text(
                        if (app.userId > 0) "分身独立托管策略（互不影响主号）" else "托管策略",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = palette.content,
                        modifier = Modifier.weight(1f),
                    )
                    if (isRoleProtected) {
                        Surface(shape = CircleShape, color = palette.success.copy(alpha = 0.16f)) {
                            Text(
                                "系统角色保护",
                                style = MaterialTheme.typography.labelSmall,
                                color = palette.success,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                            )
                        }
                    }
                }
                if (isRoleProtected) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "该应用当前承担默认输入法/桌面/VPN/无障碍或系统核心角色，底层已自动保护免冻。",
                        style = MaterialTheme.typography.labelSmall,
                        color = palette.secondaryContent,
                    )
                }
                Spacer(Modifier.height(10.dp))
                GlassSwitchLine(
                    title = "永久固定免冻锁",
                    subtitle = "开启后永不冻结，且批量修改或应用云端推荐也不会覆盖（适合隐藏包名的 Root 管理器）",
                    checked = isPinned,
                    onCheckedChange = { detailRoot.togglePinnedExempt(app.packageName) },
                )
                HorizontalDivider(color = palette.separator, modifier = Modifier.padding(vertical = 10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    for (hp in HostingProfile.entries) {
                        IosPillChip(
                            label = hp.label,
                            selected = curProfile == hp,
                            accent = profileColor(hp),
                            onClick = {
                                val nextRule = hp.toAppRule(rKey)
                                update { cur ->
                                    cur.copy(rules = cur.rules + (rKey to nextRule))
                                }
                            },
                        )
                    }
                }
                if (isSocialEligible) {
                    HorizontalDivider(color = palette.separator, modifier = Modifier.padding(vertical = 12.dp))
                    GlassSwitchLine(
                        title = "微信 / QQ 保通知专项",
                        subtitle = if (hasProAccess) "保留 :push / :MSF 推送进程，冻结小程序与冗余进程" else "Pro 专属功能",
                        checked = socialOn && hasProAccess,
                        onCheckedChange = { on ->
                            if (hasProAccess) onToggleSocialPush(rKey, on) else onOpenActivation()
                        },
                    )
                }
            }
        }

        if (wakeInfo != null && wakeInfo.sources.isNotEmpty()) {
            item {
                LiquidGlassCard(radius = 22.dp, contentPadding = 16.dp) {
                    Text("今日 eBPF 唤醒溯源", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = palette.content)
                    Spacer(Modifier.height(8.dp))
                    val pm = appsCtx.packageManager
                    for ((src, cnt) in wakeInfo.sources) {
                        val srcLabel = if (src.contains('.')) rememberAppLabel(src) else src
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp),
                        ) {
                            Text("← $srcLabel", style = MaterialTheme.typography.bodySmall, color = palette.content, modifier = Modifier.weight(1f))
                            Text("$cnt 次", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold, color = palette.warning)
                        }
                    }
                }
            }
        }
    }

    // Liquid Glass Sort Picker Sheet (replaces ugly default white DropdownMenu)
    FreezerModalSheet(
        visible = sortSheetOpen,
        title = "应用排序方式",
        onDismiss = { sortSheetOpen = false },
    ) {
        item {
            LiquidGlassCard(radius = 22.dp, contentPadding = 12.dp) {
                for ((idx, sm) in AppSortMode.entries.withIndex()) {
                    val isSel = sortMode == sm
                    val desc = when (sm) {
                        AppSortMode.DEFAULT -> "已冻结优先 · 运行中次之 · 其余按名称"
                        AppSortMode.MEMORY -> "按实时物理内存 (RSS) 从高到低"
                        AppSortMode.WAKES -> "按今日 eBPF 唤醒次数从高到低"
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(ContinuousRoundedRectangle(14.dp))
                            .clickable {
                                sortMode = sm
                                sortSheetOpen = false
                            }
                            .padding(horizontal = 12.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                sm.label,
                                style = MaterialTheme.typography.bodyLarge,
                                fontWeight = if (isSel) FontWeight.Bold else FontWeight.Medium,
                                color = if (isSel) palette.accent else palette.content,
                            )
                            Text(desc, style = MaterialTheme.typography.bodySmall, color = palette.secondaryContent)
                        }
                        if (isSel) {
                            Text("当前", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold, color = palette.accent)
                        }
                    }
                    if (idx < AppSortMode.entries.lastIndex) {
                        HorizontalDivider(color = palette.separator, modifier = Modifier.padding(horizontal = 8.dp))
                    }
                }
            }
        }
    }

    // Liquid Glass Strategy Filter Sheet (replaces ugly default white DropdownMenu)
    FreezerModalSheet(
        visible = strategySheetOpen,
        title = "按托管策略筛选",
        onDismiss = { strategySheetOpen = false },
    ) {
        item {
            LiquidGlassCard(radius = 22.dp, contentPadding = 12.dp) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(ContinuousRoundedRectangle(14.dp))
                        .clickable {
                            strategyFilter = null
                            strategySheetOpen = false
                        }
                        .padding(horizontal = 12.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "全部策略",
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = if (strategyFilter == null) FontWeight.Bold else FontWeight.Medium,
                        color = if (strategyFilter == null) palette.accent else palette.content,
                        modifier = Modifier.weight(1f),
                    )
                    if (strategyFilter == null) {
                        Text("当前", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold, color = palette.accent)
                    }
                }
                for (hp in HostingProfile.entries) {
                    HorizontalDivider(color = palette.separator, modifier = Modifier.padding(horizontal = 8.dp))
                    val isSel = strategyFilter == hp
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(ContinuousRoundedRectangle(14.dp))
                            .clickable {
                                strategyFilter = hp
                                strategySheetOpen = false
                            }
                            .padding(horizontal = 12.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                hp.label,
                                style = MaterialTheme.typography.bodyLarge,
                                fontWeight = if (isSel) FontWeight.Bold else FontWeight.Medium,
                                color = profileColor(hp),
                            )
                            Text(hp.summary, style = MaterialTheme.typography.bodySmall, color = palette.secondaryContent)
                        }
                        if (isSel) {
                            Text("当前", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold, color = profileColor(hp))
                        }
                    }
                }
            }
        }
    }

    val topInset = WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + 62.dp

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(top = topInset, start = 16.dp, end = 16.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Box(Modifier.weight(1f)) {
                PageLargeTitle("应用托管")
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                if (mode == AppTabMode.ALL_APPS) {
                    LiquidActionButton(
                        compact = true,
                        prominent = searchOpen || query.isNotEmpty(),
                        onClick = {
                            searchOpen = !searchOpen
                            if (!searchOpen) query = ""
                        },
                    ) {
                        Icon(
                            Icons.Rounded.Search,
                            contentDescription = "搜索",
                            modifier = Modifier.size(16.dp),
                        )
                    }
                    LiquidActionButton(
                        compact = true,
                        prominent = sortMode != AppSortMode.DEFAULT,
                        onClick = { sortSheetOpen = true },
                    ) {
                        Text("⇅", fontSize = 14.sp, fontWeight = FontWeight.Bold)
                    }
                }
                LiquidActionButton(
                    compact = true,
                    prominent = batchMode,
                    onClick = {
                        batchMode = !batchMode
                        if (!batchMode) selectedPkgs = emptySet()
                    },
                ) {
                    Text(if (batchMode) "完成" else "批量", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
        Spacer(Modifier.height(10.dp))

        LiquidSegmentedControl(
            items = AppTabMode.entries,
            selected = mode,
            labelOf = { item ->
                val count = if (item == AppTabMode.RUNNING) {
                    safeInstalled.count { ruleKeyOf(it) in runtimeByKey }
                } else {
                    safeInstalled.size
                }
                "${item.label} ($count)"
            },
            onSelect = { next ->
                mode = next
                if (next == AppTabMode.RUNNING) {
                    searchOpen = false
                    query = ""
                }
            },
            modifier = Modifier.padding(bottom = 10.dp),
        )

        if (profiles.size > 1) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(bottom = 8.dp)) {
                profiles.forEachIndexed { idx, handle ->
                    val uid = userIdOf(handle)
                    IosPillChip(
                        label = when {
                            idx == 0 -> "主用户"
                            uid == 999 || uid == 95 || uid >= 128 -> "应用分身 $uid"
                            else -> "工作资料 $uid"
                        },
                        selected = idx == profileIndex,
                        onClick = {
                            if (profileIndex != idx) {
                                profileIndex = idx
                                selectedPkgs = emptySet()
                            }
                        },
                    )
                }
            }
        }

        // Expandable search bar only when user taps 🔍 in "全部应用" mode
        AnimatedVisibility(visible = mode == AppTabMode.ALL_APPS && searchOpen) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                singleLine = true,
                shape = ContinuousRoundedRectangle(18.dp),
                placeholder = { Text("搜索应用名称或包名…", color = palette.secondaryContent) },
                leadingIcon = { Icon(Icons.Rounded.Search, null, tint = palette.secondaryContent, modifier = Modifier.size(20.dp)) },
                trailingIcon = {
                    if (query.isNotEmpty()) {
                        IconButton(onClick = { query = "" }) {
                            Icon(Icons.Rounded.Close, "清除", tint = palette.secondaryContent, modifier = Modifier.size(18.dp))
                        }
                    }
                },
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = if (dark) Color(0xFF1C1E24).copy(alpha = 0.65f) else Color.White.copy(alpha = 0.78f),
                    unfocusedContainerColor = if (dark) Color(0xFF1C1E24).copy(alpha = 0.55f) else Color.White.copy(alpha = 0.68f),
                    focusedBorderColor = palette.accent,
                    unfocusedBorderColor = Color.White.copy(alpha = if (dark) 0.16f else 0.75f),
                ),
            )
        }

        if (mode == AppTabMode.ALL_APPS) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    for (f in AppCategoryFilter.entries) {
                        IosPillChip(
                            label = f.label,
                            selected = filter == f,
                            onClick = { filter = f },
                        )
                    }
                }
                val curStrat = strategyFilter
                IosPillChip(
                    label = if (curStrat != null) "${curStrat.label} ▾" else "策略 ▾",
                    selected = curStrat != null,
                    accent = curStrat?.let { profileColor(it) } ?: palette.accent,
                    onClick = { strategySheetOpen = true },
                )
            }
        } else {
            Spacer(Modifier.height(4.dp))
        }

        AnimatedVisibility(visible = batchMode) {
            LiquidGlassCard(radius = 20.dp, contentPadding = 12.dp, modifier = Modifier.padding(bottom = 10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Text(
                        "已选 ${selectedPkgs.size} 项",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = palette.content,
                        modifier = Modifier.weight(1f),
                    )
                    IosPillChip(
                        label = if (presetLoading) "拉取中…" else if (hasProAccess) "云端推荐" else "云端推荐 · Pro",
                        selected = false,
                        accent = palette.accent,
                        onClick = {
                            if (presetLoading) return@IosPillChip
                            if (!hasProAccess) {
                                onOpenActivation()
                                return@IosPillChip
                            }
                            presetLoading = true
                            appsScope.launch {
                                smartPresetPreview = dev.freezerx.app.root.SmartPresetCatalog.fetchAndBuildForDevice(appsCtx)
                                presetLoading = false
                            }
                        },
                    )
                    Spacer(Modifier.width(6.dp))
                    IosPillChip(
                        label = "全选",
                        selected = false,
                        onClick = { selectedPkgs = selectedPkgs + displayed.map { ruleKeyOf(it) } },
                    )
                    Spacer(Modifier.width(6.dp))
                    IosPillChip(
                        label = "清空",
                        selected = false,
                        onClick = { selectedPkgs = emptySet() },
                    )
                }
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    for (hp in HostingProfile.entries) {
                        IosPillChip(
                            label = "设为${hp.label}",
                            selected = selectedPkgs.isNotEmpty(),
                            accent = profileColor(hp),
                            onClick = {
                                if (selectedPkgs.isEmpty()) return@IosPillChip
                                val targets = selectedPkgs.toSet()
                                update { current ->
                                    val nextRules = current.rules.toMutableMap()
                                    for (pkg in targets) {
                                        nextRules[pkg] = hp.toAppRule(pkg)
                                    }
                                    current.copy(rules = nextRules)
                                }
                                selectedPkgs = emptySet()
                                batchMode = false
                            },
                        )
                    }
                }
            }
        }

        AnimatedContent(
            targetState = mode,
            transitionSpec = {
                val dir = if (targetState == AppTabMode.ALL_APPS) 1 else -1
                (slideInHorizontally(tween(200)) { it / 4 * dir } + fadeIn(tween(160)))
                    .togetherWith(slideOutHorizontally(tween(160)) { -it / 4 * dir } + fadeOut(tween(130)))
            },
            label = "appsTabAnim",
            modifier = Modifier.fillMaxSize(),
        ) { currentTab ->
            val isPrimaryPermissionBlocked = currentTab == AppTabMode.ALL_APPS && profileUid == 0 && safeInstalled.size <= 3 && query.isEmpty()
            if (displayed.isEmpty() || isPrimaryPermissionBlocked) {
                val ctx = androidx.compose.ui.platform.LocalContext.current
                Box(Modifier.fillMaxSize().padding(bottom = bottomPadding), contentAlignment = Alignment.Center) {
                    if (isPrimaryPermissionBlocked) {
                        LiquidGlassCard(radius = 24.dp, contentPadding = 20.dp) {
                            Text("应用列表权限受限", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = palette.content)
                            Spacer(Modifier.height(6.dp))
                            Text(
                                "当前系统仅返回了 ${safeInstalled.size} 个应用。请在系统权限设置中允许 FreezerX「读取应用列表」，返回后将自动刷新。",
                                style = MaterialTheme.typography.bodySmall,
                                color = palette.secondaryContent,
                            )
                            Spacer(Modifier.height(14.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                                LiquidActionButton(
                                    onClick = { OemPermissionNavigator.openAppListPermission(ctx) },
                                    prominent = true,
                                    compact = true,
                                    modifier = Modifier.weight(1f),
                                ) { Text("前往授权", fontSize = 13.sp, fontWeight = FontWeight.SemiBold) }
                                LiquidActionButton(
                                    onClick = onReloadApps,
                                    compact = true,
                                    modifier = Modifier.weight(1f),
                                ) { Text("重新扫描", fontSize = 13.sp, fontWeight = FontWeight.SemiBold) }
                            }
                        }
                    } else if (profileUid != 0 && safeInstalled.isEmpty()) {
                        LiquidGlassCard(radius = 24.dp, contentPadding = 20.dp) {
                            Text(
                                if (profileUid == 999 || profileUid == 95) "暂无已检测到的分身应用" else "工作资料暂无应用",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = palette.content,
                            )
                            Spacer(Modifier.height(6.dp))
                            Text(
                                "未检测到用户 $profileUid 下的已托管应用。若刚创建分身或刚授予 Root 权限，请点击下方重新扫描。",
                                style = MaterialTheme.typography.bodySmall,
                                color = palette.secondaryContent,
                            )
                            Spacer(Modifier.height(14.dp))
                            LiquidActionButton(
                                onClick = onReloadApps,
                                prominent = true,
                                compact = true,
                                modifier = Modifier.fillMaxWidth(),
                            ) { Text("重新扫描", fontSize = 13.sp, fontWeight = FontWeight.SemiBold) }
                        }
                    } else {
                        Text(
                            "当前筛选下暂无应用",
                            style = MaterialTheme.typography.bodyMedium,
                            color = palette.secondaryContent,
                        )
                    }
                }
            } else {
                LazyColumn(
                    state = appsListState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(bottom = bottomPadding),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    items(displayed, key = { "${it.userId}:${it.packageName}" }) { app ->
                        val rKey = ruleKeyOf(app)
                        val isSysOrOem = dev.freezerx.app.root.RootFreezerController.isOemOrSystemPackage(app.packageName, app.isSystem)
                        val effectiveRule = when {
                            rKey in config.rules -> config.ruleFor(rKey)
                            app.packageName in config.rules -> config.ruleFor(app.packageName)
                            isSysOrOem -> HostingProfile.FREE.toAppRule(rKey)
                            else -> config.ruleFor(app.packageName)
                        }
                        UnifiedAppCard(
                            app = app,
                            runtime = runtimeByKey[rKey],
                            rule = effectiveRule,
                            batchMode = batchMode,
                            batchSelected = rKey in selectedPkgs,
                            onToggleBatchSelect = {
                                selectedPkgs = if (rKey in selectedPkgs) {
                                    selectedPkgs - rKey
                                } else {
                                    selectedPkgs + rKey
                                }
                            },
                            onOpenDetail = { inspectedApp = app },
                            onUpdateRule = { newRule ->
                                update { current ->
                                    val ruleWithKey = newRule.copy(packageName = rKey)
                                    val defaultRule = if (isSysOrOem) HostingProfile.FREE.toAppRule(rKey) else AppRule(rKey)
                                    val mustKeepOverride = app.userId > 0 && app.packageName in current.rules
                                    val rules = if (ruleWithKey == defaultRule && !mustKeepOverride) {
                                        current.rules - rKey
                                    } else {
                                        current.rules + (rKey to ruleWithKey)
                                    }
                                    current.copy(rules = rules)
                                }
                            },
                            onCommand = send,
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun IosPillChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    accent: Color = LocalFreezerPalette.current.accent,
) {
    val palette = LocalFreezerPalette.current
    val dark = LocalFreezerDark.current
    val shape = CircleShape
    Surface(
        shape = shape,
        color = if (selected) accent.copy(alpha = 0.20f) else if (dark) Color.White.copy(alpha = 0.10f) else Color.White.copy(alpha = 0.62f),
        contentColor = if (selected) accent else palette.content,
        border = BorderStroke(
            width = if (selected) 1.dp else 0.6.dp,
            color = if (selected) accent.copy(alpha = 0.65f) else Color.White.copy(alpha = if (dark) 0.16f else 0.78f),
        ),
        modifier = Modifier.clip(shape).clickable(onClick = onClick),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = if (selected) accent else palette.content,
            modifier = Modifier.padding(horizontal = 13.dp, vertical = 7.dp),
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun UnifiedAppCard(
    app: InstalledApp,
    runtime: AppRuntime?,
    rule: AppRule,
    batchMode: Boolean = false,
    batchSelected: Boolean = false,
    onToggleBatchSelect: () -> Unit = {},
    onOpenDetail: () -> Unit = {},
    onUpdateRule: (AppRule) -> Unit,
    onCommand: (ControlCommand) -> Unit,
) {
    val palette = LocalFreezerPalette.current
    val activeProfile = rule.toHostingProfile()
    val accent = profileColor(activeProfile)
    var expanded by rememberSaveable(app.userId, app.packageName) { mutableStateOf(false) }

    LiquidGlassCard(
        radius = 22.dp,
        contentPadding = 14.dp,
        onClick = { if (batchMode) onToggleBatchSelect() else expanded = !expanded },
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (batchMode) {
                Box(
                    modifier = Modifier
                        .size(22.dp)
                        .clip(CircleShape)
                        .background(if (batchSelected) palette.accent else palette.secondaryContent.copy(alpha = 0.22f)),
                    contentAlignment = Alignment.Center,
                ) {
                    if (batchSelected) {
                        Text("✓", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                }
                Spacer(Modifier.width(10.dp))
            }
            AppIconBadge(app.packageName, app.label, size = 42.dp)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    app.label,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = palette.content,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val subtitle = if (runtime != null) {
                    val rss = formatMemory(runtime.processes.sumOf { it.rssKb })
                    "${stateLabel(runtime.state)} · ${runtime.processes.size}进程 · $rss"
                } else {
                    app.packageName
                }
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.secondaryContent,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(8.dp))
            Surface(
                shape = CircleShape,
                color = accent.copy(alpha = 0.16f),
                modifier = Modifier.clip(CircleShape).clickable(enabled = !batchMode) { onOpenDetail() },
            ) {
                Text(
                    activeProfile.label,
                    style = MaterialTheme.typography.labelSmall,
                    color = accent,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                )
            }
        }

        AnimatedVisibility(visible = expanded) {
            Column {
                Spacer(Modifier.height(10.dp))
                HorizontalDivider(color = palette.separator)
                Spacer(Modifier.height(10.dp))
                Text("托管策略（点选即刻生效）", style = MaterialTheme.typography.labelMedium, color = palette.secondaryContent)
                Spacer(Modifier.height(8.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    for (hp in HostingProfile.entries) {
                        IosPillChip(
                            label = hp.label,
                            selected = hp == activeProfile,
                            accent = profileColor(hp),
                            onClick = { onUpdateRule(hp.toAppRule(app.packageName)) },
                        )
                    }
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    activeProfile.summary,
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.secondaryContent,
                )

                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (runtime != null) {
                        LiquidActionButton(
                            onClick = { onCommand(ControlCommand(CommandType.THAW, app.packageName, app.userId)) },
                            enabled = runtime.state == EngineState.FROZEN || runtime.state == EngineState.TEMP_THAWED,
                            prominent = true,
                            compact = true,
                            modifier = Modifier.weight(1f),
                        ) { Text("临时解冻", fontSize = 13.sp, fontWeight = FontWeight.SemiBold) }
                        LiquidActionButton(
                            onClick = { onCommand(ControlCommand(CommandType.FREEZE_NOW, app.packageName, app.userId)) },
                            enabled = runtime.state != EngineState.FROZEN,
                            compact = true,
                            modifier = Modifier.weight(1f),
                        ) { Text("立即冻结", fontSize = 13.sp, fontWeight = FontWeight.SemiBold) }
                    }
                    LiquidActionButton(
                        onClick = onOpenDetail,
                        compact = true,
                        modifier = Modifier.weight(1f),
                    ) { Text("详情", fontSize = 13.sp, fontWeight = FontWeight.SemiBold) }
                }
            }
        }
    }
}
