package dev.freezerx.app.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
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
import dev.freezerx.app.power.AppPowerSummary
import dev.freezerx.app.power.ChargeCycleRecord
import dev.freezerx.app.power.DailyPowerTrend
import dev.freezerx.app.power.PowerLiveState
import dev.freezerx.app.power.PowerMonitor
import dev.freezerx.app.power.formatShortDuration
import dev.freezerx.app.root.WakeLeaderboardItem
import io.github.neoruaa.glasmio.core.GlasmioTheme
import io.github.neoruaa.glasmio.core.IosCardGroupSpacing
import io.github.neoruaa.glasmio.core.IosPageHorizontalPadding
import io.github.neoruaa.glasmio.core.IosTypography
import io.github.neoruaa.glasmio.glass.NavigationGlassMaterial
import io.github.neoruaa.glasmio.icons.SfIcon
import io.github.neoruaa.glasmio.scaffold.GlasmioVerticalScrollBar
import io.github.neoruaa.glasmio.scaffold.rememberGlasmioFlingBehavior
import io.github.neoruaa.glasmio.scaffold.rememberGlasmioHeaderScrollEdge
import io.github.neoruaa.glasmio.ui.GlasmioBottomSheet
import io.github.neoruaa.glasmio.ui.GlasmioSheetCardList
import io.github.neoruaa.glasmio.ui.GlasmioSheetToolbarButton
import io.github.neoruaa.glasmio.ui.GlasmioSheetTopToolbar
import io.github.neoruaa.glasmio.ui.LocalGlasmioSheetContentPadding
import io.github.neoruaa.glasmio.ui.rememberGlasmioSheetState
import java.text.SimpleDateFormat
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
    WAKES("唤醒榜"),
    TREND("7日趋势"),
    CYCLES("历史周期"),
}

@Composable
fun PowerScreen(
    power: PowerLiveState,
    monitor: PowerMonitor,
    wakeLeaderboard: List<WakeLeaderboardItem> = emptyList(),
    bottomPadding: Dp = 112.dp,
) {
    val colors = GlasmioTheme.colors
    var range by rememberSaveable { mutableStateOf(PowerRange.HOUR_1) }
    var subTab by rememberSaveable { mutableStateOf(PowerSubTab.APP_POWER) }
    var inspectedCycle by remember { mutableStateOf<ChargeCycleRecord?>(null) }

    val now = System.currentTimeMillis()
    val (samples, slices) = remember(power.recentSamples.size, range) {
        when (range) {
            PowerRange.CYCLE -> {
                val from = power.activeCycle?.startTs ?: (now - 6L * 3_600_000L)
                monitor.queryWindow(from, now)
            }
            else -> monitor.queryWindow(now - range.durationMs, now)
        }
    }
    val appRanking = remember(slices) { monitor.summarizeApps(slices) }
    val fallbackTodayRanking = remember(power.recentSamples.size, range, appRanking.isEmpty()) {
        if (appRanking.isNotEmpty() || range == PowerRange.TODAY) {
            emptyList()
        } else {
            val (_, daySlices) = monitor.queryWindow(now - 24L * 3_600_000L, now)
            monitor.summarizeApps(daySlices)
        }
    }

    val sheetListState = rememberLazyListState()
    val sheetEdge = rememberGlasmioHeaderScrollEdge(sheetListState)
    val activeCycleSheet = inspectedCycle
    GlasmioBottomSheet(
        visible = activeCycleSheet != null,
        skipPartiallyExpanded = true,
        sheetState = rememberGlasmioSheetState(skipPartiallyExpanded = true),
        onDismissRequest = { inspectedCycle = null },
        title = activeCycleSheet?.let { "周期详情 · ${CYCLE_FMT.format(Date(it.startTs))}" } ?: "",
        topBarBlurProgress = sheetEdge,
        topBar = {
            GlasmioSheetTopToolbar(
                title = activeCycleSheet?.let { "${CYCLE_FMT.format(Date(it.startTs))} (${it.startLevel}%→${it.endLevel}%)" } ?: "",
                actions = {
                    GlasmioSheetToolbarButton(onClick = { inspectedCycle = null }) {
                        SfIcon("xmark", "关闭")
                    }
                },
            )
        },
    ) {
        val cycle = activeCycleSheet ?: return@GlasmioBottomSheet
        val (cSamples, cSlices) = remember(cycle.id) { monitor.queryWindow(cycle.startTs, cycle.endTs) }
        val cApps = remember(cSlices) { monitor.summarizeApps(cSlices) }
        val sheetPadding = LocalGlasmioSheetContentPadding.current
        CompositionLocalProvider(LocalInsideSheet provides true) {
            GlasmioSheetCardList(
                modifier = Modifier.fillMaxWidth().weight(1f),
                state = sheetListState,
                contentPadding = PaddingValues(
                    start = 16.dp,
                    end = 16.dp,
                    top = sheetPadding.calculateTopPadding() + 8.dp,
                    bottom = sheetPadding.calculateBottomPadding() + 24.dp,
                ),
            ) {
                item {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                        CycleStatTile("亮屏均耗", String.format(Locale.US, "%.2f W", cycle.avgScreenOnW), formatShortDuration(cycle.screenOnMs), colors.accent, Modifier.weight(1f))
                        CycleStatTile("息屏均耗", String.format(Locale.US, "%.2f W", cycle.avgScreenOffW), formatShortDuration(cycle.screenOffMs), Color(0xFF10B981), Modifier.weight(1f))
                    }
                }
                item {
                    LiquidGlassCard(radius = 24.dp, contentPadding = 16.dp, material = NavigationGlassMaterial.RegularMedium) {
                        PowerTimelineChart(samples = cSamples, slices = cSlices)
                    }
                }
                if (cApps.isNotEmpty()) {
                    item {
                        Text("该周期耗电 Top 应用", style = IosTypography.headline, fontWeight = FontWeight.SemiBold, color = colors.content)
                    }
                    val topE = cApps.first().energyMwh.coerceAtLeast(0.01)
                    items(cApps.take(5), key = { "sheet:${it.packageName}" }) { a ->
                        AppPowerRow(a, (a.energyMwh / topE).toFloat().coerceIn(0.05f, 1f))
                    }
                }
            }
        }
    }

    val animWatts by animateFloatAsState(
        targetValue = abs(power.powerW).toFloat(),
        animationSpec = tween(350),
        label = "liveWatts",
    )

    val listState = rememberLazyListState()
    val topInset = WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + 62.dp

    Box(Modifier.fillMaxSize()) {
        LazyColumn(
            state = listState,
            flingBehavior = rememberGlasmioFlingBehavior(),
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = IosPageHorizontalPadding,
                end = IosPageHorizontalPadding,
                top = topInset,
                bottom = bottomPadding,
            ),
            verticalArrangement = Arrangement.spacedBy(IosCardGroupSpacing),
        ) {
            item(key = "power-title") {
                PageLargeTitle(
                    title = "能效中心",
                    subtitle = if (power.screenOn) "亮屏采样 · 3s 精度" else "息屏低耗采样 · 30s 精度",
                )
            }

            // 1. Live Power Hero Card (RegularLarge)
            item(key = "power-hero") {
                val accent = if (power.charging) Color(0xFF10B981) else colors.accent
                LiquidGlassCard(
                    radius = 32.dp,
                    contentPadding = 22.dp,
                    material = NavigationGlassMaterial.RegularLarge,
                ) {
                    Row(verticalAlignment = Alignment.Bottom, modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = if (power.charging) "实时充电功率" else "实时整机功耗",
                                style = IosTypography.footnote,
                                color = colors.secondaryContent,
                            )
                            Row(verticalAlignment = Alignment.Bottom) {
                                Text(
                                    text = String.format(Locale.US, "%s%.2f", if (power.charging) "+" else "", animWatts),
                                    style = IosTypography.largeTitle,
                                    fontWeight = FontWeight.Bold,
                                    color = accent,
                                )
                                Spacer(Modifier.width(4.dp))
                                Text(
                                    "W",
                                    style = IosTypography.headline,
                                    color = accent.copy(alpha = 0.85f),
                                    modifier = Modifier.padding(bottom = 5.dp),
                                )
                            }
                        }
                        Column(horizontalAlignment = Alignment.End) {
                            Text(
                                "${power.level}%",
                                style = IosTypography.title2,
                                fontWeight = FontWeight.Bold,
                                color = colors.content,
                            )
                            Text(
                                String.format(Locale.US, "%.1f°C · %.2fV", power.tempC, power.voltageV),
                                style = IosTypography.footnote,
                                color = colors.secondaryContent,
                            )
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    LinearProgressIndicator(
                        progress = { (power.level / 100f).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth().height(6.dp).clip(CircleShape),
                        color = accent,
                        trackColor = colors.secondaryContent.copy(alpha = 0.16f),
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        if (power.charging && power.peakChargeW > 0.5) {
                            String.format(Locale.US, "快充峰值 +%.1fW · 电流 %d mA", power.peakChargeW, power.currentMa)
                        } else {
                            "实时电流 ${power.currentMa} mA${if (power.dualCellEnabled) "（双电芯 ×2）" else ""}"
                        },
                        style = IosTypography.caption1,
                        color = colors.secondaryContent,
                    )
                }
            }

            // 2. Dual-Column Battery Health & Cycles (RegularSmall)
            if (power.healthPercent != null || power.cycleCount >= 0) {
                item(key = "power-health") {
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
                        CycleStatTile(
                            title = "电池健康度",
                            primary = power.healthPercent?.let { "$it%" } ?: "—",
                            secondary = if (power.chargeFullMah > 0 && power.chargeDesignMah > 0) "${power.chargeFullMah} / ${power.chargeDesignMah} mAh" else "底层 sysfs",
                            accent = Color(0xFF10B981),
                            modifier = Modifier.weight(1f),
                        )
                        CycleStatTile(
                            title = "充放电循环",
                            primary = if (power.cycleCount >= 0) "${power.cycleCount} 次" else "—",
                            secondary = "硬件循环计数",
                            accent = colors.content,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }

            // 3. Screen-on vs Screen-off Average Power (RegularSmall)
            item(key = "power-avg") {
                val cycle = power.activeCycle
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
                    CycleStatTile(
                        title = "亮屏使用与均耗",
                        primary = String.format(Locale.US, "%.2f W", cycle?.avgScreenOnW ?: 0.0),
                        secondary = "时长 ${formatShortDuration(cycle?.screenOnMs ?: 0L)}",
                        accent = colors.accent,
                        modifier = Modifier.weight(1f),
                    )
                    CycleStatTile(
                        title = "息屏待机与均耗",
                        primary = String.format(Locale.US, "%.2f W", cycle?.avgScreenOffW ?: 0.0),
                        secondary = "时长 ${formatShortDuration(cycle?.screenOffMs ?: 0L)}",
                        accent = Color(0xFF10B981),
                        modifier = Modifier.weight(1f),
                    )
                }
            }

            // 4. Interactive Dual-Track Chart Card (RegularLarge)
            item(key = "power-chart") {
                LiquidGlassCard(
                    radius = 28.dp,
                    contentPadding = 18.dp,
                    material = NavigationGlassMaterial.RegularMedium,
                ) {
                    Text(
                        text = "功耗与应用时间轴",
                        style = IosTypography.title3,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.content,
                    )
                    Spacer(Modifier.height(10.dp))
                    LiquidSegmentedControl(
                        items = PowerRange.entries,
                        selected = range,
                        labelOf = { it.label },
                        onSelect = { range = it },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(10.dp))
                    PowerTimelineChart(
                        samples = samples,
                        slices = slices,
                    )
                }
            }

            // 5. Sub-tab Switcher
            item(key = "power-subtabs") {
                LiquidSegmentedControl(
                    items = PowerSubTab.entries,
                    selected = subTab,
                    labelOf = { it.label },
                    onSelect = { subTab = it },
                    modifier = Modifier.fillMaxWidth(),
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
                                    "正常使用并切换应用后，将自动统计各应用真实耗电。"
                                },
                            )
                        }
                    } else {
                        if (appRanking.isEmpty() && fallbackTodayRanking.isNotEmpty()) {
                            item {
                                EmptyPowerHint("当前时段处于充电中，已自动展示今日最近放电排行。")
                            }
                        }
                        val topEnergy = displayed.first().energyMwh.coerceAtLeast(0.01)
                        items(displayed.take(12), key = { it.packageName }) { item ->
                            AppPowerRow(item, (item.energyMwh / topEnergy).toFloat().coerceIn(0.05f, 1f))
                        }
                    }
                }
                PowerSubTab.WAKES -> {
                    if (wakeLeaderboard.isEmpty()) {
                        item { EmptyPowerHint("暂无 eBPF 同步 Binder 唤醒记录，应用被冻结并触发唤醒后将显示。") }
                    } else {
                        items(wakeLeaderboard.take(12), key = { "wake:${it.packageName}" }) { item ->
                            WakeLeaderboardRow(item)
                        }
                    }
                }
                PowerSubTab.TREND -> {
                    if (power.dailyTrends.isEmpty()) {
                        item { EmptyPowerHint("完成首个充放电周期后，将在此生成 7 日续航趋势对比柱状图。") }
                    } else {
                        item { DailyTrendCard(power.dailyTrends) }
                    }
                }
                PowerSubTab.CYCLES -> {
                    if (power.historyCycles.isEmpty()) {
                        item { EmptyPowerHint("拔掉充电器后会自动开始记录本次充放电周期。") }
                    } else {
                        items(power.historyCycles, key = { it.id }) { cycle ->
                            LiquidGlassCard(
                                radius = 24.dp,
                                contentPadding = 16.dp,
                                material = NavigationGlassMaterial.RegularSmall,
                                onClick = { inspectedCycle = cycle },
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            "${CYCLE_FMT.format(Date(cycle.startTs))} · ${cycle.startLevel}% → ${cycle.endLevel}%",
                                            style = IosTypography.headline,
                                            fontWeight = FontWeight.SemiBold,
                                            color = colors.content,
                                        )
                                        Spacer(Modifier.height(3.dp))
                                        Text(
                                            "亮屏 ${formatShortDuration(cycle.screenOnMs)} (${String.format(Locale.US, "%.2fW", cycle.avgScreenOnW)}) · " +
                                                "息屏 ${formatShortDuration(cycle.screenOffMs)} (${String.format(Locale.US, "%.2fW", cycle.avgScreenOffW)})",
                                            style = IosTypography.footnote,
                                            color = colors.secondaryContent,
                                        )
                                    }
                                    SfIcon("chevron.right", null, size = 14.dp, tint = colors.accent)
                                }
                            }
                        }
                    }
                }
            }
        }

        GlasmioVerticalScrollBar(
            state = listState,
            modifier = Modifier.align(Alignment.CenterEnd),
            trackPadding = PaddingValues(top = topInset, bottom = bottomPadding),
        )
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
    val colors = GlasmioTheme.colors
    LiquidGlassCard(
        modifier = modifier,
        radius = 24.dp,
        contentPadding = 16.dp,
        material = NavigationGlassMaterial.RegularSmall,
    ) {
        Text(title, style = IosTypography.footnote, color = colors.secondaryContent)
        Spacer(Modifier.height(6.dp))
        Text(primary, style = IosTypography.title2, fontWeight = FontWeight.Bold, color = accent)
        Spacer(Modifier.height(2.dp))
        Text(secondary, style = IosTypography.caption1, color = colors.secondaryContent)
    }
}

@Composable
private fun AppPowerRow(summary: AppPowerSummary, fraction: Float) {
    val colors = GlasmioTheme.colors
    val pm = LocalContext.current.packageManager
    val name = remember(summary.packageName) { AppVisualCache.labelOf(pm, summary.packageName) }
    LiquidGlassCard(radius = 22.dp, contentPadding = 14.dp, material = NavigationGlassMaterial.RegularSmall) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            AppIconBadge(summary.packageName, name, size = 38.dp)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(name, style = IosTypography.headline, fontWeight = FontWeight.Medium, color = colors.content, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    "使用 ${formatShortDuration(summary.durationMs)} · 均温 ${String.format(Locale.US, "%.1f°C", summary.avgTempC)}",
                    style = IosTypography.footnote,
                    color = colors.secondaryContent,
                )
            }
            Column(horizontalAlignment = Alignment.End) {
                Text(
                    String.format(Locale.US, "%.2f W", summary.avgPowerW),
                    style = IosTypography.headline,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.accent,
                )
                Text(
                    String.format(Locale.US, "%.0f mWh", summary.energyMwh),
                    style = IosTypography.caption1,
                    color = colors.secondaryContent,
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        LinearProgressIndicator(
            progress = { fraction },
            modifier = Modifier.fillMaxWidth().height(4.dp).clip(CircleShape),
            color = colors.accent,
            trackColor = colors.secondaryContent.copy(alpha = 0.16f),
        )
    }
}

private val CYCLE_FMT = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault())

@Composable
private fun EmptyPowerHint(text: String) {
    val colors = GlasmioTheme.colors
    LiquidGlassCard(radius = 22.dp, contentPadding = 16.dp, material = NavigationGlassMaterial.RegularSmall) {
        Text(text, style = IosTypography.footnote, color = colors.secondaryContent)
    }
}

@Composable
private fun DailyTrendCard(trends: List<DailyPowerTrend>) {
    val colors = GlasmioTheme.colors
    val maxW = trends.maxOfOrNull { maxOf(it.avgScreenOnW, it.avgScreenOffW) }?.coerceAtLeast(1.0) ?: 2.0
    LiquidGlassCard(radius = 24.dp, contentPadding = 16.dp, material = NavigationGlassMaterial.RegularMedium) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("7 日续航均耗趋势", style = IosTypography.headline, fontWeight = FontWeight.SemiBold, color = colors.content, modifier = Modifier.weight(1f))
            Text("蓝=亮屏 · 绿=息屏", style = IosTypography.caption1, color = colors.secondaryContent)
        }
        Spacer(Modifier.height(12.dp))
        Canvas(Modifier.fillMaxWidth().height(92.dp)) {
            val count = trends.size.coerceAtLeast(1)
            val slotW = size.width / count
            val barW = (slotW * 0.28f).coerceAtMost(16.dp.toPx())
            val gap = 4.dp.toPx()
            trends.forEachIndexed { idx, t ->
                val cx = slotW * idx + slotW / 2f
                val hOn = ((t.avgScreenOnW / maxW).toFloat().coerceIn(0.05f, 1f)) * size.height
                val hOff = ((t.avgScreenOffW / maxW).toFloat().coerceIn(0.04f, 1f)) * size.height
                drawRoundRect(
                    color = colors.accent,
                    topLeft = Offset(cx - barW - gap / 2f, size.height - hOn),
                    size = Size(barW, hOn),
                    cornerRadius = CornerRadius(6f, 6f),
                )
                drawRoundRect(
                    color = Color(0xFF10B981),
                    topLeft = Offset(cx + gap / 2f, size.height - hOff),
                    size = Size(barW, hOff),
                    cornerRadius = CornerRadius(6f, 6f),
                )
            }
        }
        Spacer(Modifier.height(6.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceAround) {
            for (t in trends) {
                Text(t.dayLabel, style = IosTypography.caption1, color = colors.secondaryContent)
            }
        }
    }
}

@Composable
private fun WakeLeaderboardRow(item: WakeLeaderboardItem) {
    val colors = GlasmioTheme.colors
    val pm = LocalContext.current.packageManager
    val name = remember(item.packageName) { AppVisualCache.labelOf(pm, item.packageName) }
    val fromName = remember(item.lastFromPackage) {
        item.lastFromPackage?.let { if (it.contains('.')) AppVisualCache.labelOf(pm, it) else it }
    }
    LiquidGlassCard(radius = 22.dp, contentPadding = 14.dp, material = NavigationGlassMaterial.RegularSmall) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            AppIconBadge(item.packageName, name, size = 36.dp)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(name, style = IosTypography.headline, fontWeight = FontWeight.Medium, color = colors.content, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    fromName?.let { "最近唤醒源：$it" } ?: "内核同步 Binder 唤醒",
                    style = IosTypography.footnote,
                    color = colors.secondaryContent,
                )
            }
            Surface(shape = CircleShape, color = Color(0xFFF59E0B).copy(alpha = 0.16f)) {
                Text(
                    "唤醒 ${item.wakeCount} 次",
                    style = IosTypography.caption1,
                    color = Color(0xFFD97706),
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                )
            }
        }
    }
}
