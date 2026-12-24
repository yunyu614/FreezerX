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
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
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
import io.github.neoruaa.glasmio.core.GlasmioTheme
import io.github.neoruaa.glasmio.core.IosCardGroupSpacing
import io.github.neoruaa.glasmio.core.IosPageHorizontalPadding
import io.github.neoruaa.glasmio.core.IosTypography
import io.github.neoruaa.glasmio.glass.GlassEmphasis
import io.github.neoruaa.glasmio.glass.NavigationGlassMaterial
import io.github.neoruaa.glasmio.icons.SfIcon
import io.github.neoruaa.glasmio.scaffold.GlasmioVerticalScrollBar
import io.github.neoruaa.glasmio.scaffold.rememberGlasmioFlingBehavior
import io.github.neoruaa.glasmio.ui.GlasmioButton
import io.github.neoruaa.glasmio.ui.GlasmioButtonSize
import io.github.neoruaa.glasmio.ui.GlasmioSwitch
import io.github.neoruaa.glasmio.ui.GlasmioTextField
import java.util.Locale
import kotlin.math.abs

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
    val colors = GlasmioTheme.colors
    Column(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 2.dp)) {
        Text(
            text = title,
            style = IosTypography.largeTitle,
            fontWeight = FontWeight.Bold,
            color = colors.content,
        )
        if (subtitle != null) {
            Spacer(Modifier.height(2.dp))
            Text(
                text = subtitle,
                style = IosTypography.subheadline,
                color = colors.secondaryContent,
            )
        }
    }
}

/**
 * Tab 1 — Redesigned FreezerX Overview Dashboard:
 *  - Bold iOS 27 large title
 *  - Pure refracting Liquid Glass cards (RegularLarge / RegularMedium) over the chosen wallpaper
 *  - No water wave clutter; crisp visual hierarchy & working One-Tap Thaw All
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
    val colors = GlasmioTheme.colors
    val isConnected = link == LinkState.CONNECTED
    val isRunning = isConnected && config.global.masterEnabled
    val frozenAnim by animateIntAsState(snapshot?.stats?.frozen ?: 0, tween(350), label = "frozenAnim")
    val savedMemMb = remember(snapshot) {
        val kb = snapshot?.apps?.filter { it.state == EngineState.FROZEN }
            ?.sumOf { a -> a.processes.sumOf { it.rssKb.coerceAtLeast(0L) } } ?: 0L
        String.format(Locale.US, "%.0f MB", kb / 1024.0)
    }

    val activePreset = remember(config.global) {
        GlobalPreset.entries.firstOrNull { preset ->
            val applied = preset.applyTo(config.global)
            applied.backgroundDelayMs == config.global.backgroundDelayMs &&
                applied.screenOffDelayMs == config.global.screenOffDelayMs
        }
    }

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

            // 1. Pure Liquid Glass Status Hero Card (RegularLarge, zero water wave!)
            item(key = "overview-hero") {
                LiquidGlassCard(
                    radius = 32.dp,
                    contentPadding = 22.dp,
                    material = NavigationGlassMaterial.RegularLarge,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = when {
                                    isRunning && power.charging && chargingRelax -> "充电暂缓冻结中"
                                    isRunning -> "智冻守护中"
                                    isConnected -> "后台冻结已暂停"
                                    else -> "等待 Root 授权"
                                },
                                style = IosTypography.title2,
                                fontWeight = FontWeight.Bold,
                                color = colors.content,
                            )
                            Spacer(Modifier.height(3.dp))
                            Text(
                                text = when {
                                    isRunning -> "内核 cgroup v2 实时守护后台进程"
                                    isConnected -> "打开右侧总开关即可恢复后台压制"
                                    else -> "点击下方按钮请求 Root 权限"
                                },
                                style = IosTypography.footnote,
                                color = colors.secondaryContent,
                            )
                        }
                        Spacer(Modifier.width(12.dp))
                        GlasmioSwitch(
                            checked = config.global.masterEnabled,
                            onCheckedChange = onToggleMaster,
                        )
                    }

                    Spacer(Modifier.height(18.dp))

                    if (!isConnected) {
                        GlasmioButton(
                            onClick = onRequestRoot,
                            emphasis = GlassEmphasis.Prominent,
                            size = GlasmioButtonSize.Large,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("立即授权 Root 并启动")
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
                            GlasmioButton(
                                onClick = onThawAll,
                                size = GlasmioButtonSize.Large,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text("一键全部解冻")
                            }
                        }
                    }
                }
            }

            // 2. Live Power Card (RegularMedium)
            item(key = "overview-power") {
                val cycle = power.activeCycle
                LiquidGlassCard(
                    radius = 28.dp,
                    contentPadding = 20.dp,
                    material = NavigationGlassMaterial.RegularMedium,
                    onClick = onOpenPower,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.weight(1f)) {
                            Text("实时功耗与续航", style = IosTypography.title3, fontWeight = FontWeight.SemiBold, color = colors.content)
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
                                style = IosTypography.footnote,
                                color = colors.secondaryContent,
                            )
                        }
                        Column(horizontalAlignment = Alignment.End) {
                            Text(
                                text = String.format(Locale.US, "%s%.2f W", if (power.charging) "+" else "", abs(power.powerW)),
                                style = IosTypography.title2,
                                fontWeight = FontWeight.Bold,
                                color = if (power.charging) Color(0xFF10B981) else colors.accent,
                            )
                            Text(
                                "${power.level}% · ${String.format(Locale.US, "%.1f°C", power.tempC)}",
                                style = IosTypography.caption1,
                                color = colors.secondaryContent,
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
                            style = IosTypography.footnote,
                            color = colors.accent,
                            modifier = Modifier.weight(1f),
                        )
                        SfIcon("chevron.right", null, size = 13.dp, tint = colors.accent)
                    }
                }
            }

            // 3. One-Tap Power Presets (RegularMedium)
            item(key = "overview-presets") {
                LiquidGlassCard(
                    radius = 28.dp,
                    contentPadding = 20.dp,
                    material = NavigationGlassMaterial.RegularMedium,
                ) {
                    Text("一键省电方案", style = IosTypography.title3, fontWeight = FontWeight.SemiBold, color = colors.content)
                    Spacer(Modifier.height(3.dp))
                    Text(
                        (activePreset ?: GlobalPreset.BALANCED).subtitle,
                        style = IosTypography.footnote,
                        color = colors.secondaryContent,
                    )
                    Spacer(Modifier.height(14.dp))
                    LiquidSegmentedControl(
                        items = GlobalPreset.entries,
                        selected = activePreset ?: GlobalPreset.BALANCED,
                        labelOf = { it.label },
                        onSelect = onSelectPreset,
                    )
                }
            }

            // 4. WeChat / QQ Push-Preserving Optimization (RegularMedium Glass Card)
            item(key = "overview-social") {
                val wxOn = dev.freezerx.app.root.RootFreezerController.PKG_WECHAT in socialPushPackages
                val qqOn = dev.freezerx.app.root.RootFreezerController.PKG_QQ in socialPushPackages
                LiquidGlassCard(
                    radius = 28.dp,
                    contentPadding = 20.dp,
                    material = NavigationGlassMaterial.RegularMedium,
                ) {
                    Text("微信 / QQ 保通知专项", style = IosTypography.title3, fontWeight = FontWeight.SemiBold, color = colors.content)
                    Spacer(Modifier.height(12.dp))
                    GlassSwitchLine(
                        title = "微信专项压制",
                        subtitle = "保留 :push 推送，退后台冻结小程序与冗余进程",
                        checked = wxOn,
                        onCheckedChange = { onToggleSocialPush(dev.freezerx.app.root.RootFreezerController.PKG_WECHAT, it) },
                    )
                    HorizontalDivider(color = colors.separator, modifier = Modifier.padding(vertical = 10.dp))
                    GlassSwitchLine(
                        title = "QQ 专项压制",
                        subtitle = "保留 :MSF 通道，退后台自动冻结多余子进程",
                        checked = qqOn,
                        onCheckedChange = { onToggleSocialPush(dev.freezerx.app.root.RootFreezerController.PKG_QQ, it) },
                    )
                }
            }

            // 5. Offline Quick Guide
            if (!isConnected) {
                item(key = "overview-guide") {
                    LiquidGlassCard(
                        radius = 28.dp,
                        contentPadding = 20.dp,
                        material = NavigationGlassMaterial.RegularMedium,
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text("快速上手", style = IosTypography.title3, fontWeight = FontWeight.SemiBold, color = colors.content)
                            CheckStepRow("1", "在 KernelSU / Magisk 中授予 Root", "授权后点击上方按钮，1 秒在线生效，无需重启")
                            CheckStepRow("2", "自动启用原生 eBPF 唤醒", "内置 eBPF 守护进程，实现同步 Binder 秒解冻")
                            CheckStepRow("3", "辅助模块（可选）", "如需开机自启守护与息屏记录，可在偏好设置一键刷入")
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
internal fun GlassSwitchLine(
    title: String,
    subtitle: String? = null,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val colors = GlasmioTheme.colors
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = IosTypography.headline, fontWeight = FontWeight.Medium, color = colors.content)
            if (subtitle != null) {
                Spacer(Modifier.height(2.dp))
                Text(subtitle, style = IosTypography.footnote, color = colors.secondaryContent)
            }
        }
        Spacer(Modifier.width(12.dp))
        GlasmioSwitch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun GlassMetricPill(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val colors = GlasmioTheme.colors
    val dark = LocalFreezerDark.current
    val shape = ContinuousRoundedRectangle(18.dp)
    Surface(
        modifier = modifier.clip(shape).clickable(onClick = onClick),
        shape = shape,
        color = if (dark) Color.White.copy(alpha = 0.08f) else Color.White.copy(alpha = 0.42f),
        contentColor = colors.content,
        border = BorderStroke(0.75.dp, Color.White.copy(alpha = if (dark) 0.14f else 0.55f)),
    ) {
        Column(Modifier.padding(horizontal = 11.dp, vertical = 10.dp)) {
            Text(
                value,
                style = IosTypography.headline,
                fontWeight = FontWeight.Bold,
                color = colors.content,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(1.dp))
            Text(label, style = IosTypography.caption1, color = colors.secondaryContent)
        }
    }
}

@Composable
private fun CheckStepRow(step: String, title: String, desc: String) {
    val colors = GlasmioTheme.colors
    Row(verticalAlignment = Alignment.Top) {
        Box(
            modifier = Modifier
                .size(22.dp)
                .clip(CircleShape)
                .background(colors.accent.copy(alpha = 0.16f)),
            contentAlignment = Alignment.Center,
        ) {
            Text(step, style = IosTypography.caption1, fontWeight = FontWeight.Bold, color = colors.accent)
        }
        Spacer(Modifier.width(10.dp))
        Column {
            Text(title, style = IosTypography.subheadline, fontWeight = FontWeight.Medium, color = colors.content)
            Text(desc, style = IosTypography.footnote, color = colors.secondaryContent)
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
 * Tab 3 — Apps & 4-Tier Hosting Profiles (uses preloaded IO app list for 0-lag tab switching!).
 */
@Composable
fun AppsScreen(
    profiles: List<UserHandle>,
    cachedAppsByProfile: Map<Int, List<InstalledApp>>,
    snapshot: RuntimeSnapshot?,
    config: ModuleConfig,
    bottomPadding: Dp = 112.dp,
    update: ((ModuleConfig) -> ModuleConfig) -> Boolean,
    send: (ControlCommand) -> Unit,
) {
    val colors = GlasmioTheme.colors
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
            .padding(top = topInset, start = IosPageHorizontalPadding, end = IosPageHorizontalPadding),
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

        LiquidGlassCard(radius = 20.dp, contentPadding = 4.dp, material = NavigationGlassMaterial.RegularSmall) {
            GlasmioTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = "搜索应用名称或包名…",
            )
        }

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
                (slideInHorizontally(tween(220)) { it / 4 * dir } + fadeIn(tween(180)))
                    .togetherWith(slideOutHorizontally(tween(180)) { -it / 4 * dir } + fadeOut(tween(150)))
            },
            label = "appsTabAnim",
            modifier = Modifier.fillMaxSize(),
        ) { _ ->
            if (displayed.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        if (safeInstalled.isEmpty()) "正在加载应用列表…" else "当前筛选下暂无应用",
                        style = IosTypography.subheadline,
                        color = colors.secondaryContent,
                    )
                }
            } else {
                val listState = rememberLazyListState()
                Box(Modifier.fillMaxSize()) {
                    LazyColumn(
                        state = listState,
                        flingBehavior = rememberGlasmioFlingBehavior(),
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
                    GlasmioVerticalScrollBar(
                        state = listState,
                        modifier = Modifier.align(Alignment.CenterEnd),
                        trackPadding = PaddingValues(bottom = bottomPadding),
                    )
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
    accent: Color = GlasmioTheme.colors.accent,
) {
    val colors = GlasmioTheme.colors
    val dark = LocalFreezerDark.current
    val shape = CircleShape
    Surface(
        shape = shape,
        color = if (selected) accent.copy(alpha = 0.20f) else if (dark) Color.White.copy(alpha = 0.10f) else Color.White.copy(alpha = 0.56f),
        contentColor = if (selected) accent else colors.content,
        border = BorderStroke(
            width = if (selected) 1.dp else 0.6.dp,
            color = if (selected) accent.copy(alpha = 0.65f) else Color.White.copy(alpha = if (dark) 0.16f else 0.72f),
        ),
        modifier = Modifier.clip(shape).clickable(onClick = onClick),
    ) {
        Text(
            text = label,
            style = IosTypography.footnote,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = if (selected) accent else colors.content,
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
    val colors = GlasmioTheme.colors
    val activeProfile = rule.toHostingProfile()
    val accent = profileColor(activeProfile)
    var expanded by rememberSaveable(app.packageName) { mutableStateOf(false) }

    LiquidGlassCard(
        radius = 24.dp,
        contentPadding = 15.dp,
        material = NavigationGlassMaterial.RegularSmall,
        onClick = { expanded = !expanded },
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            AppIconBadge(app.packageName, app.label, size = 42.dp)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    app.label,
                    style = IosTypography.headline,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.content,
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
                    style = IosTypography.footnote,
                    color = colors.secondaryContent,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(8.dp))
            Surface(shape = CircleShape, color = accent.copy(alpha = 0.16f)) {
                Text(
                    activeProfile.label,
                    style = IosTypography.caption1,
                    color = accent,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                )
            }
        }

        AnimatedVisibility(visible = expanded) {
            Column {
                Spacer(Modifier.height(10.dp))
                HorizontalDivider(color = colors.separator)
                Spacer(Modifier.height(10.dp))
                Text("托管策略（点选即刻生效）", style = IosTypography.footnote, color = colors.secondaryContent)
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
                    style = IosTypography.footnote,
                    color = colors.secondaryContent,
                )

                if (runtime != null) {
                    Spacer(Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        GlasmioButton(
                            onClick = { onCommand(ControlCommand(CommandType.THAW, app.packageName, app.userId)) },
                            enabled = runtime.state == EngineState.FROZEN || runtime.state == EngineState.TEMP_THAWED,
                            emphasis = GlassEmphasis.Prominent,
                            size = GlasmioButtonSize.Medium,
                            modifier = Modifier.weight(1f),
                        ) { Text("临时解冻") }
                        GlasmioButton(
                            onClick = { onCommand(ControlCommand(CommandType.FREEZE_NOW, app.packageName, app.userId)) },
                            enabled = runtime.state != EngineState.FROZEN,
                            size = GlasmioButtonSize.Medium,
                            modifier = Modifier.weight(1f),
                        ) { Text("立即冻结") }
                    }
                }
            }
        }
    }
}
