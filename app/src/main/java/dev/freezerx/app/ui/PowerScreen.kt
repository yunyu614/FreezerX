package dev.freezerx.app.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.freezerx.app.power.AppPowerSummary
import dev.freezerx.app.power.ChargeCycleRecord
import dev.freezerx.app.power.DailyPowerTrend
import dev.freezerx.app.power.PowerLiveState
import dev.freezerx.app.power.PowerMonitor
import dev.freezerx.app.power.formatShortDuration
import dev.freezerx.app.root.WakeLeaderboardItem
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Date
import java.util.Locale
import kotlin.math.abs

private enum class PowerRange(val label: String, val durationMs: Long) {
    LIVE_5M("实时 5分", 5L * 60_000L),
    HOUR_1("1 小时", 3_600_000L),
    CYCLE("本次拔电", 0L),
    TODAY("今天", 24L * 3_600_000L),
}

private enum class PowerSubTab(val label: String) {
    APP_POWER("耗电榜"),
    WAKES("偷跑·唤醒"),
    TREND("7日趋势"),
    CYCLES("历史周期"),
}

@Composable
fun PowerScreen(
    power: PowerLiveState,
    monitor: PowerMonitor,
    wakeLeaderboard: List<WakeLeaderboardItem> = emptyList(),
    blockedWakesToday: Long = 0L,
    hasProAccess: Boolean = false,
    isActive: Boolean = true,
    scrollToTopEpoch: Int = 0,
    bottomPadding: Dp = 112.dp,
    onOpenActivation: () -> Unit = {},
    onSetIsolatedPackage: (String) -> Unit = {},
) {
    val palette = LocalFreezerPalette.current
    var range by rememberSaveable { mutableStateOf(PowerRange.HOUR_1) }
    var subTab by rememberSaveable { mutableStateOf(PowerSubTab.APP_POWER) }
    var inspectedCycle by remember { mutableStateOf<ChargeCycleRecord?>(null) }

    var samples by remember { mutableStateOf<List<dev.freezerx.app.power.PowerSample>>(emptyList()) }
    var slices by remember { mutableStateOf<List<dev.freezerx.app.power.AppUsageSlice>>(emptyList()) }
    var appRanking by remember { mutableStateOf<List<dev.freezerx.app.power.AppPowerSummary>>(emptyList()) }
    var fallbackTodayRanking by remember { mutableStateOf<List<dev.freezerx.app.power.AppPowerSummary>>(emptyList()) }

    // Query SQLite only on tab/range activation or every 15s (never every 3s sample tick)
    LaunchedEffect(isActive, range, power.activeCycle?.startTs) {
        if (!isActive) return@LaunchedEffect
        while (true) {
            val nowTs = System.currentTimeMillis()
            val result = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                val (qSamples, qSlices) = when (range) {
                    PowerRange.CYCLE -> {
                        val from = power.activeCycle?.startTs ?: (nowTs - 6L * 3_600_000L)
                        monitor.queryWindow(from, nowTs)
                    }
                    else -> monitor.queryWindow(nowTs - range.durationMs, nowTs)
                }
                val ranking = monitor.summarizeApps(qSlices)
                val fallback = if (ranking.isNotEmpty() || range == PowerRange.TODAY) {
                    emptyList()
                } else {
                    val (_, daySlices) = monitor.queryWindow(nowTs - 24L * 3_600_000L, nowTs)
                    monitor.summarizeApps(daySlices)
                }
                Triple(qSamples to qSlices, ranking, fallback)
            }
            samples = result.first.first
            slices = result.first.second
            appRanking = result.second
            fallbackTodayRanking = result.third
            kotlinx.coroutines.delay(15_000L)
        }
    }

    val activeCycleSheet = inspectedCycle
    var sheetSamples by remember { mutableStateOf<List<dev.freezerx.app.power.PowerSample>>(emptyList()) }
    var sheetSlices by remember { mutableStateOf<List<dev.freezerx.app.power.AppUsageSlice>>(emptyList()) }
    var sheetApps by remember { mutableStateOf<List<dev.freezerx.app.power.AppPowerSummary>>(emptyList()) }
    LaunchedEffect(activeCycleSheet?.id) {
        val c = activeCycleSheet
        if (c == null) {
            sheetSamples = emptyList()
            sheetSlices = emptyList()
            sheetApps = emptyList()
            return@LaunchedEffect
        }
        val (s, sl, apps) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            val (qs, qsl) = monitor.queryWindow(c.startTs, c.endTs)
            Triple(qs, qsl, monitor.summarizeApps(qsl))
        }
        sheetSamples = s
        sheetSlices = sl
        sheetApps = apps
    }
    FreezerModalSheet(
        visible = activeCycleSheet != null,
        title = activeCycleSheet?.let { "${formatCycleTime(it.startTs)} (${it.startLevel}%→${it.endLevel}%)" } ?: "",
        onDismiss = { inspectedCycle = null },
    ) {
        val cycle = activeCycleSheet ?: return@FreezerModalSheet
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                CycleStatTile("亮屏均耗", String.format(Locale.US, "%.2f W", cycle.avgScreenOnW), formatShortDuration(cycle.screenOnMs), palette.accent, Modifier.weight(1f))
                CycleStatTile("息屏均耗", String.format(Locale.US, "%.2f W", cycle.avgScreenOffW), formatShortDuration(cycle.screenOffMs), palette.success, Modifier.weight(1f))
            }
        }
        if (sheetSamples.size >= 2) {
            item {
                LiquidGlassCard(radius = 24.dp, contentPadding = 16.dp) {
                    PowerTimelineChart(samples = sheetSamples, slices = sheetSlices)
                }
            }
        }
        if (sheetApps.isNotEmpty()) {
            item {
                Text("该周期耗电应用明细（共 ${sheetApps.size} 个）", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = palette.content)
            }
            val topE = sheetApps.first().energyMwh.coerceAtLeast(0.01)
            items(sheetApps, key = { "sheet:${it.packageName}" }) { a ->
                AppPowerRow(a, (a.energyMwh / topE).toFloat().coerceIn(0.05f, 1f))
            }
        } else {
            item {
                EmptyPowerHint("该周期暂无逐应用前台耗电明细（应用明细保留 30 天，逐点曲线保留 48 小时）。")
            }
        }
    }

    val animWatts by animateFloatAsState(
        targetValue = abs(power.powerW).toFloat(),
        animationSpec = tween(350),
        label = "liveWatts",
    )

    val listState = rememberLazyListState()
    androidx.compose.runtime.LaunchedEffect(scrollToTopEpoch) {
        if (scrollToTopEpoch > 0) listState.animateScrollToItem(0)
    }
    val topInset = WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + 62.dp

    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = topInset, bottom = bottomPadding),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item(key = "power-title") {
            PageLargeTitle(
                title = "能效中心",
                subtitle = if (power.screenOn) "系统权威周期 · Daemon 单源采样" else "息屏低耗采样 · 系统权威周期",
            )
        }

        // 1. Live Power Hero Card (Primary focal point)
        item(key = "power-hero") {
            val accent = if (power.charging) palette.success else palette.accent
            LiquidGlassCard(radius = 30.dp, contentPadding = 20.dp) {
                Row(verticalAlignment = Alignment.Bottom, modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = if (power.charging) "实时充电功率" else "实时整机功耗",
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.secondaryContent,
                        )
                        Row(verticalAlignment = Alignment.Bottom) {
                            Text(
                                text = String.format(Locale.US, "%s%.2f", if (power.charging) "+" else "", animWatts),
                                fontSize = 34.sp,
                                fontWeight = FontWeight.Bold,
                                color = accent,
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(
                                "W",
                                style = MaterialTheme.typography.titleMedium,
                                color = accent.copy(alpha = 0.85f),
                                modifier = Modifier.padding(bottom = 5.dp),
                            )
                        }
                    }
                    Column(horizontalAlignment = Alignment.End) {
                        Text(
                            "${power.level}%",
                            fontSize = 22.sp,
                            fontWeight = FontWeight.Bold,
                            color = palette.content,
                        )
                        Text(
                            String.format(Locale.US, "%.1f°C · %.2fV", power.tempC, power.voltageV),
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.secondaryContent,
                        )
                    }
                }
                Spacer(Modifier.height(12.dp))
                LinearProgressIndicator(
                    progress = { (power.level / 100f).coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth().height(6.dp).clip(CircleShape),
                    color = accent,
                    trackColor = palette.secondaryContent.copy(alpha = 0.16f),
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    if (power.charging && power.peakChargeW > 0.5) {
                        String.format(Locale.US, "快充峰值 +%.1fW · 电流 %d mA", power.peakChargeW, power.currentMa)
                    } else {
                        "实时电流 ${power.currentMa} mA${if (power.dualCellEnabled && power.voltageV < 6.0) "（双电芯 ×2）" else ""}"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.secondaryContent,
                )
            }
        }

        // 2. Unified Screen-On/Off Average Power + Guard & Wake Summary (deduplicated)
        item(key = "power-guard-summary") {
            val cycle = power.activeCycle
            val totalWakes = remember(wakeLeaderboard) { wakeLeaderboard.sumOf { it.wakeCount } }
            val ctx = androidx.compose.ui.platform.LocalContext.current
            val topWakeNames = remember(wakeLeaderboard) {
                wakeLeaderboard.take(3).map { item ->
                    val lbl = runCatching {
                        ctx.packageManager.getApplicationLabel(ctx.packageManager.getApplicationInfo(item.packageName, 0)).toString()
                    }.getOrDefault(item.packageName.substringAfterLast('.'))
                    "$lbl(${item.wakeCount})"
                }
            }
            LiquidGlassCard(radius = 26.dp, contentPadding = 16.dp) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Text("待机均耗与守护战报", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = palette.content, modifier = Modifier.weight(1f))
                    Text(
                        when {
                            power.autoExtremeActive -> power.autoExtremeReason.ifBlank { "自动极致生效中" }
                            blockedWakesToday > 0L -> "已拦截 $blockedWakesToday 次 · 唤醒 $totalWakes 次"
                            else -> "今日唤醒 $totalWakes 次"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = if (power.autoExtremeActive) palette.warning else palette.accent,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                    CycleStatTile(
                        title = "亮屏均耗",
                        primary = String.format(Locale.US, "%.2f W", cycle?.avgScreenOnW ?: 0.0),
                        secondary = "时长 ${formatShortDuration(cycle?.screenOnMs ?: 0L)}",
                        accent = palette.accent,
                        modifier = Modifier.weight(1f),
                    )
                    val offMs = cycle?.screenOffMs ?: 0L
                    val offDurLabel = when {
                        offMs <= 0L -> "时长 0m"
                        offMs < 60_000L -> "时长 <1m"
                        else -> "时长 ${formatShortDuration(offMs)}"
                    }
                    CycleStatTile(
                        title = "息屏待机",
                        primary = if (offMs >= 30_000L) String.format(Locale.US, "%.2f W", cycle?.avgScreenOffW ?: 0.0) else "统计中",
                        secondary = offDurLabel,
                        accent = palette.success,
                        modifier = Modifier.weight(1f),
                    )
                }
                if (topWakeNames.isNotEmpty()) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "高频唤醒 Top 3：${topWakeNames.joinToString(" · ")}",
                        style = MaterialTheme.typography.labelSmall,
                        color = palette.secondaryContent,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        // 3. Battery Health & Cycle Count
        if (power.healthPercent != null || power.cycleCount >= 0) {
            item(key = "power-health") {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
                    CycleStatTile(
                        title = "电池健康度",
                        primary = power.healthPercent?.let { "$it%" } ?: "—",
                        secondary = if (power.chargeFullMah > 0 && power.chargeDesignMah > 0) "${power.chargeFullMah} / ${power.chargeDesignMah} mAh" else "底层 sysfs",
                        accent = palette.success,
                        modifier = Modifier.weight(1f),
                    )
                    CycleStatTile(
                        title = "充放电循环",
                        primary = if (power.cycleCount >= 0) "${power.cycleCount} 次" else "—",
                        secondary = "硬件循环计数",
                        accent = palette.content,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }

        // 4. Interactive Dual-Track Chart Card
        item(key = "power-chart") {
            LiquidGlassCard(radius = 28.dp, contentPadding = 18.dp) {
                Text(
                    text = "功耗与应用时间轴",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = palette.content,
                )
                Spacer(Modifier.height(10.dp))
                LiquidSegmentedControl(
                    items = PowerRange.entries,
                    selected = range,
                    labelOf = { it.label },
                    onSelect = { range = it },
                )
                Spacer(Modifier.height(10.dp))
                PowerTimelineChart(samples = samples, slices = slices)
            }
        }

        // 5. Sub-tab Switcher
        item(key = "power-subtabs") {
            LiquidSegmentedControl(
                items = PowerSubTab.entries,
                selected = subTab,
                labelOf = { it.label },
                onSelect = { subTab = it },
            )
        }

        when (subTab) {
            PowerSubTab.APP_POWER -> {
                val displayed = if (appRanking.isNotEmpty()) appRanking else fallbackTodayRanking
                if (displayed.isEmpty()) {
                    item {
                        EmptyPowerHint(
                            if (power.charging) {
                                "充电期间电池处于净充入状态，暂无法分离单个应用放电功耗；拔掉充电器使用后将自动生成耗电排行。"
                            } else {
                                "正常使用并切换应用后，将自动按前台时段归属统计各应用估算耗电。"
                            },
                        )
                    }
                } else {
                    if (appRanking.isEmpty() && fallbackTodayRanking.isNotEmpty()) {
                        item { EmptyPowerHint("当前时段处于充电中，已自动展示今日最近放电排行。") }
                    }
                    val topEnergy = displayed.first().energyMwh.coerceAtLeast(0.01)
                    items(displayed.take(12), key = { it.packageName }) { item ->
                        AppPowerRow(item, (item.energyMwh / topEnergy).toFloat().coerceIn(0.05f, 1f))
                    }
                }
            }
            PowerSubTab.WAKES -> {
                // Screen-off standby drain summary card (adaptive 7-day median baseline)
                item(key = "screen-off-drain-card") {
                    val cycle = power.activeCycle
                    val offW = cycle?.avgScreenOffW ?: 0.0
                    val offMs = cycle?.screenOffMs ?: 0L
                    val offMwh = cycle?.screenOffMwh ?: 0.0
                    val medianW = remember(power.dailyTrends) { monitor.medianStandbyW() }
                    val warnThreshold = if (medianW != null) maxOf(0.28, medianW * 1.45) else 0.35
                    val greatThreshold = if (medianW != null) minOf(0.18, medianW * 0.90) else 0.15
                    val statusLabel = when {
                        offMs < 60_000L -> "统计中"
                        offW <= greatThreshold -> "极佳待机"
                        offW <= warnThreshold -> "待机正常"
                        else -> "高于本机基线"
                    }
                    val statusColor = when {
                        offMs < 60_000L -> palette.secondaryContent
                        offW <= greatThreshold -> palette.success
                        offW <= warnThreshold -> palette.accent
                        else -> palette.warning
                    }
                    LiquidGlassCard(radius = 22.dp, contentPadding = 16.dp) {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                            Text("息屏偷跑诊断", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = palette.content, modifier = Modifier.weight(1f))
                            Surface(shape = CircleShape, color = statusColor.copy(alpha = 0.15f)) {
                                Text(
                                    statusLabel,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = statusColor,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                )
                            }
                        }
                        Spacer(Modifier.height(10.dp))
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Column(Modifier.weight(1f)) {
                                Text("息屏均耗", style = MaterialTheme.typography.labelSmall, color = palette.secondaryContent)
                                Text(String.format(Locale.US, "%.2f W", offW), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = statusColor)
                            }
                            Column(Modifier.weight(1f)) {
                                Text("息屏时长", style = MaterialTheme.typography.labelSmall, color = palette.secondaryContent)
                                Text(formatShortDuration(offMs), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = palette.content)
                            }
                            Column(Modifier.weight(1f)) {
                                Text("拦截单向唤醒", style = MaterialTheme.typography.labelSmall, color = palette.secondaryContent)
                                Text("${blockedWakesToday} 次", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = palette.accent)
                            }
                        }
                        val baselineNote = if (medianW != null) {
                            String.format(Locale.US, "本机近 7 日待机中位数 %.2fW · 累计 %.0f mWh（估算）", medianW, offMwh)
                        } else if (offMwh > 1.0) {
                            String.format(Locale.US, "本周期息屏累计耗能约 %.0f mWh（估算）", offMwh)
                        } else {
                            ""
                        }
                        if (baselineNote.isNotEmpty()) {
                            Spacer(Modifier.height(6.dp))
                            Text(
                                baselineNote,
                                style = MaterialTheme.typography.labelSmall,
                                color = palette.secondaryContent,
                            )
                        }
                    }
                }

                // Wake source leaderboard: Who woke whom (A -> B, count)
                val chainEdges = wakeLeaderboard
                    .flatMap { target ->
                        target.sources.map { (src, cnt) -> Triple(src, target.packageName, cnt) }
                    }
                    .sortedByDescending { it.third }
                    .take(8)
                if (chainEdges.isNotEmpty()) {
                    item(key = "chain-wake-graph") {
                        LiquidGlassCard(radius = 22.dp, contentPadding = 16.dp) {
                            Text("唤醒来源追踪（谁拉起了谁）", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = palette.content)
                            Spacer(Modifier.height(4.dp))
                            Text(
                                "基于 eBPF Binder 探针追踪后台唤醒来源，可将非受保护源头设为严格隔离（原生 AppOps 禁自启 + 拦截链式唤醒）。",
                                style = MaterialTheme.typography.labelSmall,
                                color = palette.secondaryContent,
                            )
                            Spacer(Modifier.height(10.dp))
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                chainEdges.forEach { (src, targetPkg, cnt) ->
                                    val srcLabel = if (src.contains('.')) rememberAppLabel(src) else src
                                    val dstLabel = rememberAppLabel(targetPkg)
                                    val canIsolate = src.contains('.') &&
                                        src != "android" &&
                                        src != "dev.freezerx.app" &&
                                        !dev.freezerx.app.root.RootFreezerController.isCoreProtected(src)
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        Text(
                                            "$srcLabel  →  $dstLabel",
                                            style = MaterialTheme.typography.bodySmall,
                                            fontWeight = FontWeight.Medium,
                                            color = palette.content,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f),
                                        )
                                        Text(
                                            "${cnt}次",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = palette.warning,
                                            fontWeight = FontWeight.Bold,
                                            modifier = Modifier.padding(horizontal = 8.dp),
                                        )
                                        if (canIsolate) {
                                            LiquidActionButton(
                                                compact = true,
                                                onClick = { onSetIsolatedPackage(src) },
                                            ) { Text("隔离源头", fontSize = 11.sp, fontWeight = FontWeight.SemiBold) }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                if (wakeLeaderboard.isEmpty()) {
                    item { EmptyPowerHint("暂无 eBPF 同步 Binder 唤醒记录，应用被冻结并触发唤醒后将显示。") }
                } else {
                    items(wakeLeaderboard.distinctBy { it.packageName }.take(20), key = { "wake:${it.packageName}" }) { item ->
                        WakeLeaderboardRow(
                            item = item,
                            hasProAccess = hasProAccess,
                            onOpenActivation = onOpenActivation,
                            onSetIsolated = { onSetIsolatedPackage(item.packageName) },
                        )
                    }
                }
            }
            PowerSubTab.TREND -> {
                if (!hasProAccess) {
                    item {
                        LiquidGlassCard(radius = 22.dp, contentPadding = 16.dp) {
                            Text("7 日续航均耗趋势对比 · Pro", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = palette.content)
                            Spacer(Modifier.height(6.dp))
                            Text(
                                "可视化对比最近 7 天亮屏与息屏待机均耗变化，精准检验冻结策略省电收益（新设备免费试用 7 天）。",
                                style = MaterialTheme.typography.bodySmall,
                                color = palette.secondaryContent,
                            )
                            Spacer(Modifier.height(12.dp))
                            LiquidActionButton(
                                compact = true,
                                prominent = true,
                                onClick = onOpenActivation,
                                modifier = Modifier.fillMaxWidth(),
                            ) { Text("解锁 Pro 授权", fontSize = 13.sp, fontWeight = FontWeight.SemiBold) }
                        }
                    }
                } else if (power.dailyTrends.isEmpty()) {
                    item { EmptyPowerHint("完成首个充放电周期后，将在此生成 7 日续航趋势对比柱状图。") }
                } else {
                    item { DailyTrendCard(power.dailyTrends) }
                }
            }
            PowerSubTab.CYCLES -> {
                val threeDaysAgo = System.currentTimeMillis() - 3L * 86_400_000L
                val cleanCycles = PowerMonitor.filterDisplayCycles(power.historyCycles, power.activeCycle?.id)
                val visibleCycles = if (hasProAccess) {
                    cleanCycles
                } else {
                    cleanCycles.filter { it.endTs >= threeDaysAgo }
                }
                if (visibleCycles.isEmpty()) {
                    item { EmptyPowerHint("拔掉充电器后会自动开始记录本次充放电周期（充电期间不计入放电续航）。") }
                } else {
                    items(visibleCycles, key = { "cycle:${it.id}:${it.startTs}" }) { cycle ->
                        LiquidGlassCard(radius = 22.dp, contentPadding = 16.dp, onClick = { inspectedCycle = cycle }) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        "${formatCycleTime(cycle.startTs)} · ${cycle.startLevel}% → ${cycle.endLevel}%",
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = palette.content,
                                    )
                                    Spacer(Modifier.height(3.dp))
                                    Text(
                                        "亮屏 ${formatShortDuration(cycle.screenOnMs)} (${String.format(Locale.US, "%.2fW", cycle.avgScreenOnW)}) · " +
                                            "息屏 ${formatShortDuration(cycle.screenOffMs)} (${String.format(Locale.US, "%.2fW", cycle.avgScreenOffW)})",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = palette.secondaryContent,
                                    )
                                }
                                Icon(Icons.Rounded.ChevronRight, null, tint = palette.accent, modifier = Modifier.size(18.dp))
                            }
                        }
                    }
                    if (!hasProAccess) {
                        item {
                            LiquidGlassCard(radius = 20.dp, contentPadding = 14.dp, onClick = onOpenActivation) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        "免费版可复盘最近 3 天 · Pro 解锁完整 30 天历史周期",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = palette.accent,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Icon(Icons.Rounded.ChevronRight, null, tint = palette.accent, modifier = Modifier.size(18.dp))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CycleStatTile(
    title: String,
    primary: String,
    secondary: String,
    accent: Color,
    modifier: Modifier = Modifier,
) {
    val palette = LocalFreezerPalette.current
    LiquidGlassCard(modifier = modifier, radius = 24.dp, contentPadding = 16.dp) {
        Text(title, style = MaterialTheme.typography.bodySmall, color = palette.secondaryContent)
        Spacer(Modifier.height(6.dp))
        Text(primary, fontSize = 21.sp, fontWeight = FontWeight.Bold, color = accent)
        Spacer(Modifier.height(2.dp))
        Text(secondary, style = MaterialTheme.typography.labelSmall, color = palette.secondaryContent)
    }
}

@Composable
private fun AppPowerRow(summary: AppPowerSummary, fraction: Float) {
    val palette = LocalFreezerPalette.current
    val name = rememberAppLabel(summary.packageName)
    LiquidGlassCard(radius = 22.dp, contentPadding = 14.dp) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            AppIconBadge(summary.packageName, name, size = 38.dp)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Medium, color = palette.content, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    "使用 ${formatShortDuration(summary.durationMs)} · 均温 ${String.format(Locale.US, "%.1f°C", summary.avgTempC)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.secondaryContent,
                )
            }
            Column(horizontalAlignment = Alignment.End) {
                Text(
                    String.format(Locale.US, "%.2f W", summary.avgPowerW),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = palette.accent,
                )
                Text(
                    String.format(Locale.US, "%.0f mWh", summary.energyMwh),
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.secondaryContent,
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        LinearProgressIndicator(
            progress = { fraction },
            modifier = Modifier.fillMaxWidth().height(4.dp).clip(CircleShape),
            color = palette.accent,
            trackColor = palette.secondaryContent.copy(alpha = 0.16f),
        )
    }
}

private val CYCLE_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("MM-dd HH:mm")
private fun formatCycleTime(epochMs: Long): String =
    Instant.ofEpochMilli(epochMs).atZone(ZoneId.systemDefault()).format(CYCLE_FORMATTER)

@Composable
private fun EmptyPowerHint(text: String) {
    val palette = LocalFreezerPalette.current
    LiquidGlassCard(radius = 22.dp, contentPadding = 16.dp) {
        Text(text, style = MaterialTheme.typography.bodySmall, color = palette.secondaryContent)
    }
}

@Composable
private fun DailyTrendCard(trends: List<DailyPowerTrend>) {
    val palette = LocalFreezerPalette.current
    val maxW = trends.maxOfOrNull { maxOf(it.avgScreenOnW, it.avgScreenOffW) }?.coerceAtLeast(1.0) ?: 2.0
    var selectedIdx by remember(trends.size) { mutableStateOf(trends.lastIndex.coerceAtLeast(0)) }
    val selected = trends.getOrNull(selectedIdx) ?: trends.lastOrNull()

    LiquidGlassCard(radius = 24.dp, contentPadding = 16.dp) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("7 日续航均耗对比", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = palette.content, modifier = Modifier.weight(1f))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Surface(shape = CircleShape, color = palette.accent, modifier = Modifier.size(8.dp)) {}
                    Text("亮屏均耗", style = MaterialTheme.typography.labelSmall, color = palette.secondaryContent)
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Surface(shape = CircleShape, color = palette.success, modifier = Modifier.size(8.dp)) {}
                    Text("息屏待机", style = MaterialTheme.typography.labelSmall, color = palette.secondaryContent)
                }
            }
        }
        if (selected != null) {
            Spacer(Modifier.height(10.dp))
            Surface(
                shape = CircleShape,
                color = palette.accent.copy(alpha = 0.10f),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = String.format(
                        Locale.US,
                        "%s · 亮屏 %.2fW (%s) · 息屏 %.2fW",
                        selected.dayLabel,
                        selected.avgScreenOnW,
                        formatShortDuration(selected.screenOnMs),
                        selected.avgScreenOffW,
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Medium,
                    color = palette.content,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Spacer(Modifier.height(14.dp))
        Row(
            modifier = Modifier.fillMaxWidth().height(126.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.Bottom,
        ) {
            trends.forEachIndexed { idx, t ->
                val isSel = idx == selectedIdx
                val hOnDp = ((t.avgScreenOnW / maxW).toFloat().coerceIn(0.08f, 1f) * 76f).dp
                val hOffDp = ((t.avgScreenOffW / maxW).toFloat().coerceIn(0.06f, 1f) * 76f).dp
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Bottom,
                    modifier = Modifier
                        .weight(1f)
                        .clip(androidx.compose.foundation.shape.RoundedCornerShape(12.dp))
                        .clickable { selectedIdx = idx }
                        .padding(vertical = 4.dp),
                ) {
                    Text(
                        text = String.format(Locale.US, "%.1f", t.avgScreenOnW),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = if (isSel) FontWeight.Bold else FontWeight.Normal,
                        color = if (isSel) palette.accent else palette.secondaryContent,
                    )
                    Spacer(Modifier.height(4.dp))
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.Bottom,
                        modifier = Modifier.height(78.dp),
                    ) {
                        Surface(
                            shape = androidx.compose.foundation.shape.RoundedCornerShape(6.dp),
                            color = palette.accent.copy(alpha = if (isSel) 1f else 0.55f),
                            modifier = Modifier.width(12.dp).height(hOnDp),
                        ) {}
                        Surface(
                            shape = androidx.compose.foundation.shape.RoundedCornerShape(6.dp),
                            color = palette.success.copy(alpha = if (isSel) 1f else 0.55f),
                            modifier = Modifier.width(12.dp).height(hOffDp),
                        ) {}
                    }
                    Spacer(Modifier.height(5.dp))
                    Text(
                        text = t.dayLabel,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = if (isSel) FontWeight.Bold else FontWeight.Normal,
                        color = if (isSel) palette.content else palette.secondaryContent,
                    )
                }
            }
        }
    }
}

@Composable
private fun WakeLeaderboardRow(
    item: WakeLeaderboardItem,
    hasProAccess: Boolean = false,
    onOpenActivation: () -> Unit = {},
    onSetIsolated: () -> Unit = {},
) {
    val palette = LocalFreezerPalette.current
    val name = rememberAppLabel(item.packageName)
    val fromPkg = item.lastFromPackage
    val fromName = if (fromPkg != null && fromPkg.contains('.')) rememberAppLabel(fromPkg) else fromPkg
    var expanded by remember(item.packageName) { mutableStateOf(false) }
    LiquidGlassCard(
        radius = 22.dp,
        contentPadding = 14.dp,
        onClick = {
            if (hasProAccess) expanded = !expanded else onOpenActivation()
        },
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            AppIconBadge(item.packageName, name, size = 36.dp)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Medium, color = palette.content, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    fromName?.let {
                        if (hasProAccess) "最近唤醒源：$it · 点开溯源" else "最近唤醒源：$it · Pro 看完整溯源"
                    } ?: if (hasProAccess) "内核同步 Binder 唤醒 · 点开详情" else "内核同步 Binder 唤醒 · Pro 看溯源",
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.secondaryContent,
                )
            }
            Surface(shape = CircleShape, color = Color(0xFFF59E0B).copy(alpha = 0.16f)) {
                Text(
                    "唤醒 ${item.wakeCount} 次",
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.warning,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                )
            }
        }
        if (expanded) {
            Spacer(Modifier.height(10.dp))
            if (item.sources.isNotEmpty()) {
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    for ((src, cnt) in item.sources) {
                        val label = if (src.contains('.')) rememberAppLabel(src) else src
                        Surface(shape = CircleShape, color = palette.secondaryContent.copy(alpha = 0.12f)) {
                            Text(
                                "← $label ×$cnt",
                                style = MaterialTheme.typography.labelSmall,
                                color = palette.content,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                            )
                        }
                    }
                }
            } else {
                Text(
                    "来源：${fromName ?: "系统同步唤醒"}（包名：${item.packageName}）",
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.secondaryContent,
                )
            }
            Spacer(Modifier.height(8.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                LiquidActionButton(
                    compact = true,
                    onClick = onSetIsolated,
                ) {
                    Text("设为严格隔离", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}
