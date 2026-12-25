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
    /** Aligns kernel MemTotal (which excludes GPU/TEE/modem reserved RAM) to standard hardware tiers across all OEMs. */
    val nominalRamTotalKb: Long
        get() {
            if (ramTotalKb <= 0L) return 0L
            val gib = ramTotalKb / (1024.0 * 1024.0)
            val standardGb = listOf(2, 3, 4, 6, 8, 12, 16, 18, 24, 32, 48, 64)
            val matched = standardGb.firstOrNull { it >= gib && (it - gib) <= 3.5 }
                ?: kotlin.math.ceil(gib).toInt().coerceAtLeast(1)
            return matched.toLong() * 1024L * 1024L
        }

    val ramUsedKb: Long
        get() {
            val total = nominalRamTotalKb
            return if (total > 0L) (total - ramAvailableKb).coerceIn(0L, total) else 0L
        }

    val ramRatio: Float
        get() {
            val total = nominalRamTotalKb
            return if (total > 0L) (ramUsedKb.toFloat() / total.toFloat()).coerceIn(0f, 1f) else 0f
        }

    val swapUsedKb: Long get() = (swapTotalKb - swapFreeKb).coerceAtLeast(0L)
    val swapRatio: Float get() = if (swapTotalKb > 0L) (swapUsedKb.toFloat() / swapTotalKb.toFloat()).coerceIn(0f, 1f) else 0f
}

private fun readProcMemInfo(): MemorySnapshot = runCatching {
    var memTotal = 0L
    var memAvail = 0L
    var swapTotal = 0L
    var swapFree = 0L
    File("/proc/meminfo").forEachLine { line ->
        when {
            line.startsWith("MemTotal:") -> memTotal = line.substringAfter(':').trim().substringBefore(' ').toLongOrNull() ?: 0L
            line.startsWith("MemAvailable:") -> memAvail = line.substringAfter(':').trim().substringBefore(' ').toLongOrNull() ?: 0L
            line.startsWith("SwapTotal:") -> swapTotal = line.substringAfter(':').trim().substringBefore(' ').toLongOrNull() ?: 0L
            line.startsWith("SwapFree:") -> swapFree = line.substringAfter(':').trim().substringBefore(' ').toLongOrNull() ?: 0L
        }
    }
    MemorySnapshot(memTotal, memAvail, swapTotal, swapFree)
}.getOrDefault(MemorySnapshot())

private fun formatGb(kib: Long, trimWhole: Boolean = false): String = when {
    kib <= 0L -> "0 MB"
    kib < 1024L * 1024L -> String.format(Locale.US, "%.0f MB", kib / 1024.0)
    else -> {
        val gb = kib / (1024.0 * 1024.0)
        if (trimWhole && abs(gb - kotlin.math.round(gb)) < 0.08) {
            String.format(Locale.US, "%.0f GB", kotlin.math.round(gb))
        } else {
            String.format(Locale.US, "%.1f GB", gb)
        }
    }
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
    chargingRelax: Boolean = false,
    bottomPadding: Dp = 112.dp,
    onToggleMaster: (Boolean) -> Unit,
    onSelectPreset: (GlobalPreset) -> Unit,
    socialPushPackages: Set<String> = emptySet(),
    onToggleSocialPush: (String, Boolean) -> Unit = { _, _ -> },
    onRequestRoot: () -> Unit,
    onThawAll: () -> Unit,
    onOpenPower: () -> Unit,
    onOpenApps: () -> Unit,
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
    LaunchedEffect(Unit) {
        while (true) {
            memInfo = withContext(Dispatchers.IO) { readProcMemInfo() }
            delay(2_500L)
        }
    }

    val listState = rememberLazyListState()
    val topInset = WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + 62.dp

    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = topInset, bottom = bottomPadding),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item(key = "overview-title") {
            PageLargeTitle(
                title = "FreezerX",
                subtitle = if (isConnected) {
                    "${if (snapshot?.kernel?.connected == true) "原生 eBPF 唤醒" else "Root 直控"} · ${power.level}% · ${String.format(Locale.US, "%.1f°C", power.tempC)}"
                } else {
                    "授权 Root 后 1 秒激活，无需重启"
                },
            )
        }

        // 1. Hero Status Card
        item(key = "overview-hero") {
            LiquidGlassCard(radius = 30.dp, contentPadding = 20.dp) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = when {
                                isRunning && power.charging && chargingRelax -> "充电暂缓冻结中"
                                isRunning -> "智冻守护中"
                                isConnected -> "后台冻结已暂停"
                                else -> "等待 Root 授权"
                            },
                            fontSize = 21.sp,
                            fontWeight = FontWeight.Bold,
                            color = palette.content,
                        )
                        Spacer(Modifier.height(3.dp))
                        Text(
                            text = when {
                                isRunning -> "内核 cgroup v2 实时守护后台进程"
                                isConnected -> "打开右侧总开关即可恢复后台压制"
                                else -> "点击下方按钮请求 Root 权限"
                            },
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
                        GlassMetricPill("已冻结", "$frozenAnim", Modifier.weight(1f), onOpenApps)
                        GlassMetricPill("省内存", savedMemMb, Modifier.weight(1f), onOpenApps)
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
                            onClick = onThawAll,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("一键全部解冻", fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
        }

        // 2. Real-time RAM & Virtual Memory (Swap / ZRAM) Card
        item(key = "overview-memory") {
            MemoryOverviewCard(mem = memInfo)
        }

        // 3. Live Power Card
        item(key = "overview-power") {
            val cycle = power.activeCycle
            LiquidGlassCard(radius = 28.dp, contentPadding = 18.dp, onClick = onOpenPower) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.weight(1f)) {
                        Text("实时功耗与续航", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = palette.content)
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
                    modifier = Modifier.fillMaxWidth().height(50.dp),
                )
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "查看完整功耗曲线与历史周期",
                        style = MaterialTheme.typography.labelMedium,
                        color = palette.accent,
                        modifier = Modifier.weight(1f),
                    )
                    Icon(Icons.Rounded.ChevronRight, null, tint = palette.accent, modifier = Modifier.size(18.dp))
                }
            }
        }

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
private fun MemoryOverviewCard(mem: MemorySnapshot) {
    val palette = LocalFreezerPalette.current
    val ramPct = (mem.ramRatio * 100f).toInt()
    val swapPct = (mem.swapRatio * 100f).toInt()
    LiquidGlassCard(radius = 28.dp, contentPadding = 18.dp) {
        Text("内存与虚拟内存", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = palette.content)
        Spacer(Modifier.height(12.dp))
        MemoryUsageBarRow(
            label = "运行内存 (RAM)",
            detail = if (mem.nominalRamTotalKb > 0L) {
                "${formatGb(mem.ramUsedKb)} / ${formatGb(mem.nominalRamTotalKb, trimWhole = true)} · $ramPct%"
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
            label = "虚拟内存 (ZRAM / 扩展)",
            detail = if (mem.swapTotalKb > 0L) {
                "${formatGb(mem.swapUsedKb)} / ${formatGb(mem.swapTotalKb, trimWhole = true)} · $swapPct%"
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

private enum class AppCategoryFilter(val label: String) {
    ALL("全部"),
    USER("第三方"),
    PREINSTALLED("可管预装"),
    FROZEN("已冻结"),
    FREE("自由运行"),
    STRICT("强力/隔离"),
}

/**
 * Tab 3 — Apps & 4-Tier Hosting Profiles (preloaded IO app list, 0-lag switching).
 */
@Composable
fun AppsScreen(
    profiles: List<UserHandle>,
    cachedAppsByProfile: Map<Int, List<InstalledApp>>,
    snapshot: RuntimeSnapshot?,
    config: ModuleConfig,
    bottomPadding: Dp = 112.dp,
    onReloadApps: () -> Unit = {},
    update: ((ModuleConfig) -> ModuleConfig) -> Boolean,
    send: (ControlCommand) -> Unit,
) {
    val palette = LocalFreezerPalette.current
    val dark = LocalFreezerDark.current
    var mode by rememberSaveable { mutableStateOf(AppTabMode.ALL_APPS) }
    var filter by rememberSaveable { mutableStateOf(AppCategoryFilter.ALL) }
    var query by rememberSaveable { mutableStateOf("") }

    var profileIndex by rememberSaveable { mutableStateOf(0) }
    val profile = profiles.getOrNull(profileIndex) ?: return
    val profileUid = remember(profile) { userIdOf(profile) }
    val safeInstalled = cachedAppsByProfile[profileUid].orEmpty()
    LaunchedEffect(profiles.size) { if (profiles.size <= profileIndex) profileIndex = 0 }

    val runtimeByPkg = remember(snapshot) {
        snapshot?.apps?.associateBy { it.packageName }.orEmpty()
    }
    val needle = query.trim().lowercase()

    val displayed = remember(mode, filter, needle, safeInstalled, runtimeByPkg, config.rules) {
        val base = if (mode == AppTabMode.RUNNING) {
            safeInstalled.filter { it.packageName in runtimeByPkg }
        } else {
            safeInstalled
        }
        base.filter { app ->
            val rt = runtimeByPkg[app.packageName]
            val isSysOrOem = dev.freezerx.app.root.RootFreezerController.isOemOrSystemPackage(app.packageName, app.isSystem)
            val hp = if (isSysOrOem && app.packageName !in config.rules) {
                HostingProfile.FREE
            } else {
                config.ruleFor(app.packageName).toHostingProfile()
            }
            val matchFilter = when (filter) {
                AppCategoryFilter.ALL -> true
                AppCategoryFilter.USER -> !isSysOrOem
                AppCategoryFilter.PREINSTALLED -> isSysOrOem
                AppCategoryFilter.FROZEN -> rt?.state == EngineState.FROZEN
                AppCategoryFilter.FREE -> hp == HostingProfile.FREE
                AppCategoryFilter.STRICT -> hp == HostingProfile.AGGRESSIVE || hp == HostingProfile.ISOLATED
            }
            val matchQuery = needle.isEmpty() ||
                app.label.lowercase().contains(needle) ||
                app.packageName.lowercase().contains(needle)
            matchFilter && matchQuery
        }.sortedWith(
            compareByDescending<InstalledApp> { runtimeByPkg[it.packageName]?.state == EngineState.FROZEN }
                .thenByDescending { it.packageName in runtimeByPkg }
                .thenBy { it.label.lowercase() },
        )
    }

    val topInset = WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + 62.dp

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(top = topInset, start = 16.dp, end = 16.dp),
    ) {
        PageLargeTitle("应用托管")
        Spacer(Modifier.height(10.dp))

        LiquidSegmentedControl(
            items = AppTabMode.entries,
            selected = mode,
            labelOf = { item ->
                val count = if (item == AppTabMode.RUNNING) runtimeByPkg.size else safeInstalled.count { !it.isSystem }
                "${item.label} ($count)"
            },
            onSelect = { mode = it },
            modifier = Modifier.padding(bottom = 10.dp),
        )

        if (profiles.size > 1) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(bottom = 8.dp)) {
                profiles.forEachIndexed { idx, handle ->
                    IosPillChip(
                        label = if (idx == 0) "主用户" else "工作资料 ${userIdOf(handle)}",
                        selected = idx == profileIndex,
                        onClick = { profileIndex = idx },
                    )
                }
            }
        }

        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            modifier = Modifier.fillMaxWidth(),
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

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            for (f in AppCategoryFilter.entries) {
                IosPillChip(
                    label = f.label,
                    selected = filter == f,
                    onClick = { filter = f },
                )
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
        ) { _ ->
            if (displayed.isEmpty() || (safeInstalled.size <= 3 && query.isEmpty())) {
                val ctx = androidx.compose.ui.platform.LocalContext.current
                Box(Modifier.fillMaxSize().padding(bottom = bottomPadding), contentAlignment = Alignment.Center) {
                    if (safeInstalled.size <= 3) {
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
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(bottom = bottomPadding),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    items(displayed, key = { "${it.userId}:${it.packageName}" }) { app ->
                        val isSysOrOem = dev.freezerx.app.root.RootFreezerController.isOemOrSystemPackage(app.packageName, app.isSystem)
                        val effectiveRule = if (isSysOrOem && app.packageName !in config.rules) {
                            HostingProfile.FREE.toAppRule(app.packageName)
                        } else {
                            config.ruleFor(app.packageName)
                        }
                        UnifiedAppCard(
                            app = app,
                            runtime = runtimeByPkg[app.packageName],
                            rule = effectiveRule,
                            onUpdateRule = { newRule ->
                                update { current ->
                                    val defaultRule = if (isSysOrOem) HostingProfile.FREE.toAppRule(app.packageName) else AppRule(app.packageName)
                                    val rules = if (newRule == defaultRule) {
                                        current.rules - app.packageName
                                    } else {
                                        current.rules + (app.packageName to newRule)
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
    onUpdateRule: (AppRule) -> Unit,
    onCommand: (ControlCommand) -> Unit,
) {
    val palette = LocalFreezerPalette.current
    val activeProfile = rule.toHostingProfile()
    val accent = profileColor(activeProfile)
    var expanded by rememberSaveable(app.packageName) { mutableStateOf(false) }

    LiquidGlassCard(radius = 22.dp, contentPadding = 14.dp, onClick = { expanded = !expanded }) {
        Row(verticalAlignment = Alignment.CenterVertically) {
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
            Surface(shape = CircleShape, color = accent.copy(alpha = 0.16f)) {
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

                if (runtime != null) {
                    Spacer(Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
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
                }
            }
        }
    }
}
