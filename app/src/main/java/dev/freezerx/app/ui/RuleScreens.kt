package dev.freezerx.app.ui

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.kyant.capsule.ContinuousRoundedRectangle
import dev.freezerx.app.channel.ClientChannel
import dev.freezerx.app.license.LicenseManager
import dev.freezerx.app.license.LicenseState
import dev.freezerx.app.power.FloatingPowerOverlay
import dev.freezerx.app.power.PowerLiveState
import dev.freezerx.app.power.PowerMonitor
import dev.freezerx.app.power.PowerMonitorService
import dev.freezerx.app.root.RootFreezerController
import dev.freezerx.common.config.ModuleConfig
import dev.freezerx.common.ipc.CommandType
import dev.freezerx.common.ipc.ControlCommand
import dev.freezerx.common.log.LogLevel
import dev.freezerx.common.log.LogRecord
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
import io.github.neoruaa.glasmio.ui.GlasmioSlider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private enum class SettingsSheetTarget {
    NONE,
    HELPER_MODULE,
    MONITORING,
    SCENE_SAFETY,
    PERMISSIONS,
    ADVANCED_TUNING,
    BACKUP_RESTORE,
    RUNTIME_LOGS,
    TUTORIAL,
    ACTIVATION,
    ABOUT,
    LEGAL,
}

/**
 * Completely reorganized Preferences Screen:
 *  - Zero mixed accordion/sheet patterns — every section consistently opens its own dedicated GlasmioBottomSheet!
 *  - Appearance & Wallpaper preset gallery right at top with live glass refraction preview
 *  - Clean 4-group architecture: 外观与壁纸 / 守护与监控 / 高级与维护（拆分微调、备份、日志）/ 授权与关于
 */
@Composable
fun SettingsScreen(
    config: ModuleConfig,
    logs: List<LogRecord>,
    power: PowerLiveState,
    monitor: PowerMonitor,
    appearanceMode: AppearanceMode,
    wallpaperPreset: WallpaperPreset,
    appearanceStore: AppearanceStore,
    rootController: RootFreezerController,
    licenseState: LicenseState,
    licenseManager: LicenseManager,
    chargingRelax: Boolean,
    dryRun: Boolean,
    bottomPadding: Dp = 112.dp,
    onToggleChargingRelax: (Boolean) -> Unit,
    onToggleDryRun: (Boolean) -> Unit,
    onThawAll: () -> Unit,
    channel: ClientChannel,
) {
    val colors = GlasmioTheme.colors
    val dark = LocalFreezerDark.current
    val context = LocalContext.current
    val global = config.global

    var activeSheet by remember { mutableStateOf(SettingsSheetTarget.NONE) }
    var message by remember { mutableStateOf<String?>(null) }
    var minLevel by rememberSaveable { mutableStateOf(LogLevel.INFO) }
    var overlayOn by remember { mutableStateOf(FloatingPowerOverlay.isShowing || power.overlayEnabled) }

    var helperInstalled by remember { mutableStateOf(false) }
    var helperInstalling by remember { mutableStateOf(false) }
    val helperScope = rememberCoroutineScope()
    LaunchedEffect(Unit) {
        helperInstalled = withContext(Dispatchers.IO) {
            rootController.isHelperModuleInstalled()
        }
    }

    val requestNotifyPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            monitor.setNotificationEnabled(true)
            runCatching { PowerMonitorService.start(context) }
        } else {
            message = "未授予通知权限"
        }
    }

    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri: Uri? ->
        val text = channel.exportConfig()
        val saved = uri != null && context.contentResolver.openOutputStream(uri)?.use { it.write(text.toByteArray()) } != null
        message = if (saved) "配置已导出" else "导出取消"
    }
    val import = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        val text = runCatching { context.contentResolver.openInputStream(uri)?.use { it.bufferedReader().readText() } }.getOrNull()
        message = if (text == null) "无法读取文件" else channel.importConfig(text).fold({ "配置已导入并生效" }, { "导入失败：${it.message}" })
    }

    // ---- Dedicated Sheets (100% consistent navigation across every preference item) ----
    PermissionsSheet(visible = activeSheet == SettingsSheetTarget.PERMISSIONS, rootController = rootController) { activeSheet = SettingsSheetTarget.NONE }
    TutorialBottomSheet(visible = activeSheet == SettingsSheetTarget.TUTORIAL) { activeSheet = SettingsSheetTarget.NONE }
    ActivationSheet(visible = activeSheet == SettingsSheetTarget.ACTIVATION, licenseState = licenseState, licenseManager = licenseManager) { activeSheet = SettingsSheetTarget.NONE }
    AboutSheet(visible = activeSheet == SettingsSheetTarget.ABOUT) { activeSheet = SettingsSheetTarget.NONE }
    LegalSheet(visible = activeSheet == SettingsSheetTarget.LEGAL) { activeSheet = SettingsSheetTarget.NONE }

    // Sheet: Built-in Helper Module
    FreezerGlasmioSheet(
        visible = activeSheet == SettingsSheetTarget.HELPER_MODULE,
        title = "开机自启与防掉模块",
        onDismiss = { activeSheet = SettingsSheetTarget.NONE },
    ) {
        item {
            LiquidGlassCard(radius = 24.dp, contentPadding = 18.dp, material = NavigationGlassMaterial.RegularMedium) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.weight(1f)) {
                        Text("内置辅助模块", style = IosTypography.title3, fontWeight = FontWeight.SemiBold, color = colors.content)
                        Spacer(Modifier.height(4.dp))
                        Text(
                            if (helperInstalled) "已安装 · 开机自动拉起守护进程，划掉后台自动恢复监控与微胶囊"
                            else "APK 已内置，无需外部下载 zip，一键刷入 KernelSU / Magisk / APatch",
                            style = IosTypography.footnote,
                            color = colors.secondaryContent,
                        )
                    }
                    Surface(
                        shape = CircleShape,
                        color = (if (helperInstalled) Color(0xFF10B981) else colors.accent).copy(alpha = 0.16f),
                    ) {
                        Text(
                            if (helperInstalled) "已安装" else "未安装",
                            style = IosTypography.caption1,
                            fontWeight = FontWeight.SemiBold,
                            color = if (helperInstalled) Color(0xFF10B981) else colors.accent,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        )
                    }
                }
                Spacer(Modifier.height(16.dp))
                GlasmioButton(
                    enabled = !helperInstalling,
                    emphasis = GlassEmphasis.Prominent,
                    size = GlasmioButtonSize.Large,
                    onClick = {
                        helperInstalling = true
                        helperScope.launch {
                            val res = withContext(Dispatchers.IO) { rootController.installBundledHelperModule() }
                            res.onSuccess { msg ->
                                helperInstalled = true
                                message = msg
                            }.onFailure { err ->
                                message = "模块安装失败：${err.message ?: "请确认已授予 Root"}"
                            }
                            helperInstalling = false
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        when {
                            helperInstalling -> "正在刷入内置模块…"
                            helperInstalled -> "重新安装 / 更新内置模块"
                            else -> "一键直接安装内置辅助模块"
                        },
                    )
                }
                message?.let {
                    Spacer(Modifier.height(10.dp))
                    Text(it, style = IosTypography.footnote, color = colors.accent)
                }
            }
        }
    }

    // Sheet: Monitoring & Micro-Capsule Overlay
    FreezerGlasmioSheet(
        visible = activeSheet == SettingsSheetTarget.MONITORING,
        title = "监控、通知栏与微胶囊",
        onDismiss = { activeSheet = SettingsSheetTarget.NONE },
    ) {
        item {
            LiquidGlassCard(radius = 24.dp, contentPadding = 18.dp, material = NavigationGlassMaterial.RegularMedium) {
                GlassSwitchLine(
                    title = "通知栏实时功耗与冻结监控",
                    subtitle = "下拉随时查看实时功率、亮/息屏均耗与快捷开关",
                    checked = power.notificationEnabled,
                    onCheckedChange = { on ->
                        if (on) {
                            if (Build.VERSION.SDK_INT >= 33) {
                                requestNotifyPerm.launch(Manifest.permission.POST_NOTIFICATIONS)
                            } else {
                                monitor.setNotificationEnabled(true)
                                runCatching { PowerMonitorService.start(context) }
                            }
                        } else {
                            monitor.setNotificationEnabled(false)
                            runCatching { PowerMonitorService.stop(context) }
                        }
                    },
                )
                HorizontalDivider(color = colors.separator, modifier = Modifier.padding(vertical = 12.dp))
                GlassSwitchLine(
                    title = "顶部极简磨砂微胶囊",
                    subtitle = if (licenseState.hasProAccess) "固定置顶显示功耗、温度与已冻数，穿透触控不挡下拉" else "Pro 功能（点击前往激活）",
                    checked = overlayOn,
                    onCheckedChange = { on ->
                        if (on && !licenseState.hasProAccess) {
                            activeSheet = SettingsSheetTarget.ACTIVATION
                            return@GlassSwitchLine
                        }
                        if (on) {
                            if (!Settings.canDrawOverlays(context)) {
                                message = "请先授予「悬浮窗」权限后再次开启"
                                runCatching {
                                    context.startActivity(
                                        Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}"))
                                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                                    )
                                }
                            } else {
                                overlayOn = FloatingPowerOverlay.show(context)
                                monitor.setOverlayEnabled(overlayOn)
                                if (overlayOn) runCatching { PowerMonitorService.start(context) }
                            }
                        } else {
                            FloatingPowerOverlay.hide()
                            monitor.setOverlayEnabled(false)
                            overlayOn = false
                        }
                    },
                )
                HorizontalDivider(color = colors.separator, modifier = Modifier.padding(vertical = 12.dp))
                GlassSwitchLine(
                    title = "息屏异常耗电提醒",
                    subtitle = "息屏连续 3 分钟高于 0.85W 时提示未冻结后台",
                    checked = power.standbyAlertEnabled,
                    onCheckedChange = { monitor.setStandbyAlertEnabled(it) },
                )
                HorizontalDivider(color = colors.separator, modifier = Modifier.padding(vertical = 12.dp))
                GlassSwitchLine(
                    title = "双电芯串联电池校准 (×2)",
                    subtitle = "快充双电芯机型若亮屏功率偏小一半请开启",
                    checked = power.dualCellEnabled,
                    onCheckedChange = { monitor.setDualCell(it) },
                )
            }
        }
    }

    // Sheet: Scene & Safety
    FreezerGlasmioSheet(
        visible = activeSheet == SettingsSheetTarget.SCENE_SAFETY,
        title = "场景联动与安全保护",
        onDismiss = { activeSheet = SettingsSheetTarget.NONE },
    ) {
        item {
            LiquidGlassCard(radius = 24.dp, contentPadding = 18.dp, material = NavigationGlassMaterial.RegularMedium) {
                GlassSwitchLine(
                    title = "充电时自动放宽冻结",
                    subtitle = "插电期间暂停冻结，避免备份、同步或更新中断",
                    checked = chargingRelax,
                    onCheckedChange = onToggleChargingRelax,
                )
                HorizontalDivider(color = colors.separator, modifier = Modifier.padding(vertical = 12.dp))
                GlassSwitchLine(
                    title = "安全演练模式（试运行）",
                    subtitle = "仅扫描展示目标应用，不执行实际冻结",
                    checked = dryRun,
                    onCheckedChange = onToggleDryRun,
                )
                Spacer(Modifier.height(16.dp))
                GlasmioButton(
                    onClick = onThawAll,
                    emphasis = GlassEmphasis.Prominent,
                    size = GlasmioButtonSize.Large,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("紧急一键全部解冻")
                }
            }
        }
    }

    // Sheet: Advanced Timing Tuning (split cleanly from backup & logs!)
    FreezerGlasmioSheet(
        visible = activeSheet == SettingsSheetTarget.ADVANCED_TUNING,
        title = "高级微调",
        onDismiss = { activeSheet = SettingsSheetTarget.NONE },
    ) {
        item {
            LiquidGlassCard(radius = 24.dp, contentPadding = 18.dp, material = NavigationGlassMaterial.RegularMedium) {
                DelaySlider("切后台冻结延迟", global.backgroundDelayMs) { v ->
                    channel.updateConfig { it.copy(global = it.global.copy(backgroundDelayMs = v)) }
                }
                Spacer(Modifier.height(10.dp))
                DelaySlider("熄屏加速冻结延迟", global.screenOffDelayMs) { v ->
                    channel.updateConfig { it.copy(global = it.global.copy(screenOffDelayMs = v)) }
                }
                Spacer(Modifier.height(10.dp))
                DelaySlider("唤醒后回冻窗口", global.tempThawMs) { v ->
                    channel.updateConfig { it.copy(global = it.global.copy(tempThawMs = v)) }
                }
            }
        }
    }

    // Sheet: Backup & Restore (split cleanly!)
    FreezerGlasmioSheet(
        visible = activeSheet == SettingsSheetTarget.BACKUP_RESTORE,
        title = "配置备份与恢复",
        onDismiss = { activeSheet = SettingsSheetTarget.NONE },
    ) {
        item {
            LiquidGlassCard(radius = 24.dp, contentPadding = 18.dp, material = NavigationGlassMaterial.RegularMedium) {
                Text(
                    "导出全部应用托管规则与全局延迟参数为 JSON 文件，换机或刷机后可一键恢复。",
                    style = IosTypography.subheadline,
                    color = colors.secondaryContent,
                )
                Spacer(Modifier.height(16.dp))
                GlasmioButton(
                    onClick = {
                        if (licenseState.hasProAccess) export.launch("freezerx-config.json")
                        else activeSheet = SettingsSheetTarget.ACTIVATION
                    },
                    emphasis = GlassEmphasis.Prominent,
                    size = GlasmioButtonSize.Large,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("导出配置到 JSON") }
                Spacer(Modifier.height(10.dp))
                GlasmioButton(
                    onClick = {
                        if (licenseState.hasProAccess) import.launch(arrayOf("application/json", "text/plain", "*/*"))
                        else activeSheet = SettingsSheetTarget.ACTIVATION
                    },
                    size = GlasmioButtonSize.Large,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("从 JSON 导入配置") }
                message?.let {
                    Spacer(Modifier.height(10.dp))
                    Text(it, style = IosTypography.footnote, color = colors.accent)
                }
            }
        }
    }

    // Sheet: Real-time Runtime Logs (split cleanly!)
    FreezerGlasmioSheet(
        visible = activeSheet == SettingsSheetTarget.RUNTIME_LOGS,
        title = "实时运行日志",
        onDismiss = { activeSheet = SettingsSheetTarget.NONE },
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IosPillChip("全部", selected = minLevel == LogLevel.DEBUG, onClick = { minLevel = LogLevel.DEBUG })
                IosPillChip("信息", selected = minLevel == LogLevel.INFO, onClick = { minLevel = LogLevel.INFO })
                IosPillChip("警告", selected = minLevel == LogLevel.WARN, onClick = { minLevel = LogLevel.WARN })
                Spacer(Modifier.weight(1f))
                GlasmioButton(
                    onClick = { channel.send(ControlCommand(CommandType.SYNC)) },
                    size = GlasmioButtonSize.Small,
                ) { Text("刷新") }
            }
        }
        item {
            val visibleLogs = logs.filter { it.level.ordinal >= minLevel.ordinal }.takeLast(100).reversed()
            Surface(shape = ContinuousRoundedRectangle(20.dp), color = Color(0xFF0B1018), modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                    if (visibleLogs.isEmpty()) {
                        Text("暂无日志。", style = IosTypography.footnote, color = Color(0xFF94A3B8))
                    } else {
                        for (record in visibleLogs) {
                            Column {
                                Text(
                                    "${TIME_FORMAT.format(Date(record.time))} [${record.level}] ${record.tag}",
                                    style = IosTypography.caption1,
                                    fontFamily = FontFamily.Monospace,
                                    color = terminalColor(record.level),
                                )
                                Text(record.message, style = IosTypography.footnote, fontFamily = FontFamily.Monospace, color = Color(0xFFE2E8F0))
                            }
                        }
                    }
                }
            }
        }
    }

    // ---- Main Preferences List ----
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
            item(key = "settings-title") {
                PageLargeTitle("偏好设置")
            }

            // Group 1: Appearance & Liquid Glass Wallpapers
            item(key = "settings-appearance") {
                LiquidGlassCard(radius = 28.dp, contentPadding = 18.dp, material = NavigationGlassMaterial.RegularMedium) {
                    Text("外观与液态玻璃背景", style = IosTypography.title3, fontWeight = FontWeight.SemiBold, color = colors.content)
                    Spacer(Modifier.height(12.dp))
                    LiquidSegmentedControl(
                        items = AppearanceMode.entries,
                        selected = appearanceMode,
                        labelOf = { it.label },
                        onSelect = { appearanceStore.setMode(it) },
                    )
                    Spacer(Modifier.height(14.dp))
                    Text("背景壁纸（实时折射）", style = IosTypography.footnote, color = colors.secondaryContent)
                    Spacer(Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        for (preset in WallpaperPreset.entries) {
                            val selected = preset == wallpaperPreset
                            val shape = ContinuousRoundedRectangle(16.dp)
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                modifier = Modifier.clickable { appearanceStore.setWallpaper(preset) },
                            ) {
                                Surface(
                                    shape = shape,
                                    border = BorderStroke(
                                        width = if (selected) 2.5.dp else 1.dp,
                                        color = if (selected) colors.accent else Color.White.copy(alpha = if (dark) 0.22f else 0.7f),
                                    ),
                                    modifier = Modifier.size(width = 66.dp, height = 84.dp),
                                ) {
                                    FreezerWallpaperCanvas(preset = preset, dark = dark)
                                }
                                Spacer(Modifier.height(5.dp))
                                Text(
                                    preset.label,
                                    style = IosTypography.caption1,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                    color = if (selected) colors.accent else colors.secondaryContent,
                                )
                            }
                        }
                    }
                }
            }

            // Group 2: Daemon & Monitoring (all open dedicated sheets)
            item(key = "settings-guard") {
                SettingsGlassSection(title = "守护与监控") {
                    SettingsNavLine(
                        icon = "bolt.shield",
                        title = "开机自启与防掉模块",
                        subtitle = if (helperInstalled) "已安装 · 自动守护" else "APK 已内置 · 一键刷入",
                        badge = if (helperInstalled) "已就绪" else "推荐",
                        badgeColor = if (helperInstalled) Color(0xFF10B981) else colors.accent,
                        showDivider = true,
                        onClick = { activeSheet = SettingsSheetTarget.HELPER_MODULE },
                    )
                    SettingsNavLine(
                        icon = "bell.badge",
                        title = "通知栏与微胶囊监控",
                        subtitle = "常驻功耗通知、镜头微胶囊、息屏告警、双电芯校准",
                        showDivider = true,
                        onClick = { activeSheet = SettingsSheetTarget.MONITORING },
                    )
                    SettingsNavLine(
                        icon = "shield.lefthalf.filled",
                        title = "场景联动与安全保护",
                        subtitle = "充电放宽、安全演练与紧急全解冻",
                        showDivider = true,
                        onClick = { activeSheet = SettingsSheetTarget.SCENE_SAFETY },
                    )
                    SettingsNavLine(
                        icon = "checkmark.shield",
                        title = "权限管理中心",
                        subtitle = "Root、应用列表、通知与悬浮窗状态",
                        showDivider = false,
                        onClick = { activeSheet = SettingsSheetTarget.PERMISSIONS },
                    )
                }
            }

            // Group 3: Advanced & Maintenance (split cleanly into 3 independent pages!)
            item(key = "settings-advanced") {
                SettingsGlassSection(title = "高级与维护") {
                    SettingsNavLine(
                        icon = "slider.horizontal.3",
                        title = "高级微调",
                        subtitle = "切后台 ${global.backgroundDelayMs / 1000}s · 熄屏 ${global.screenOffDelayMs / 1000}s · 回冻 ${global.tempThawMs / 1000}s",
                        showDivider = true,
                        onClick = { activeSheet = SettingsSheetTarget.ADVANCED_TUNING },
                    )
                    SettingsNavLine(
                        icon = "externaldrive",
                        title = "配置备份与恢复",
                        subtitle = "导出或导入 JSON 托管规则配置",
                        showDivider = true,
                        onClick = { activeSheet = SettingsSheetTarget.BACKUP_RESTORE },
                    )
                    SettingsNavLine(
                        icon = "terminal",
                        title = "实时运行日志",
                        subtitle = "查看守护进程、eBPF 唤醒与冻结流水",
                        showDivider = false,
                        onClick = { activeSheet = SettingsSheetTarget.RUNTIME_LOGS },
                    )
                }
            }

            // Group 4: Pro, Guide & About (with Open-Source Credits inside About)
            item(key = "settings-about") {
                SettingsGlassSection(title = "授权与关于") {
                    SettingsNavLine(
                        icon = "key",
                        title = "激活与 Pro 授权",
                        subtitle = licenseState.displayStatus,
                        showDivider = true,
                        onClick = { activeSheet = SettingsSheetTarget.ACTIVATION },
                    )
                    SettingsNavLine(
                        icon = "book",
                        title = "新手使用教程",
                        subtitle = "省电方案、托管策略与微信/QQ 专项说明",
                        showDivider = true,
                        onClick = { activeSheet = SettingsSheetTarget.TUTORIAL },
                    )
                    SettingsNavLine(
                        icon = "info.circle",
                        title = "关于 FreezerX 与致谢",
                        subtitle = "v$APP_VERSION · 检查更新 · 开源项目致谢",
                        showDivider = true,
                        onClick = { activeSheet = SettingsSheetTarget.ABOUT },
                    )
                    SettingsNavLine(
                        icon = "doc.text",
                        title = "版权与免责声明",
                        subtitle = "原创著作权保护与 Root 使用安全说明",
                        showDivider = false,
                        onClick = { activeSheet = SettingsSheetTarget.LEGAL },
                    )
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
private fun SettingsGlassSection(
    title: String,
    content: @Composable () -> Unit,
) {
    val colors = GlasmioTheme.colors
    Column {
        Text(
            text = title,
            style = IosTypography.footnote,
            fontWeight = FontWeight.SemiBold,
            color = colors.secondaryContent,
            modifier = Modifier.padding(start = 12.dp, bottom = 6.dp),
        )
        LiquidGlassCard(
            radius = 28.dp,
            contentPadding = 6.dp,
            material = NavigationGlassMaterial.RegularMedium,
        ) {
            content()
        }
    }
}

@Composable
private fun SettingsNavLine(
    icon: String,
    title: String,
    subtitle: String,
    badge: String? = null,
    badgeColor: Color = GlasmioTheme.colors.accent,
    showDivider: Boolean,
    onClick: () -> Unit,
) {
    val colors = GlasmioTheme.colors
    Column {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(ContinuousRoundedRectangle(20.dp))
                .clickable(onClick = onClick)
                .padding(horizontal = 12.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clip(ContinuousRoundedRectangle(10.dp))
                    .let { m -> m },
                contentAlignment = Alignment.Center,
            ) {
                Surface(
                    shape = ContinuousRoundedRectangle(10.dp),
                    color = colors.accent.copy(alpha = 0.14f),
                    modifier = Modifier.fillMaxSize(),
                ) {}
                SfIcon(icon, null, size = 18.dp, tint = colors.accent)
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(title, style = IosTypography.headline, fontWeight = FontWeight.Medium, color = colors.content)
                Spacer(Modifier.height(1.dp))
                Text(subtitle, style = IosTypography.footnote, color = colors.secondaryContent)
            }
            if (badge != null) {
                Spacer(Modifier.width(8.dp))
                Surface(shape = CircleShape, color = badgeColor.copy(alpha = 0.16f)) {
                    Text(
                        badge,
                        style = IosTypography.caption1,
                        fontWeight = FontWeight.SemiBold,
                        color = badgeColor,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
            SfIcon("chevron.right", null, size = 13.dp, tint = colors.secondaryContent)
        }
        if (showDivider) {
            HorizontalDivider(
                color = colors.separator,
                modifier = Modifier.padding(start = 58.dp, end = 12.dp),
            )
        }
    }
}

private fun terminalColor(level: LogLevel): Color = when (level) {
    LogLevel.DEBUG -> Color(0xFF94A3B8)
    LogLevel.INFO -> Color(0xFF38BDF8)
    LogLevel.WARN -> Color(0xFFFBBF24)
    LogLevel.ERROR -> Color(0xFFF87171)
}

@Composable
private fun DelaySlider(title: String, value: Long, onChange: (Long) -> Unit) {
    val colors = GlasmioTheme.colors
    val seconds = (value / 1000).coerceIn(1, 60).toFloat()
    var draft by remember(value) { mutableFloatStateOf(seconds) }
    Column(Modifier.padding(vertical = 4.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(title, style = IosTypography.headline, color = colors.content, modifier = Modifier.weight(1f))
            Surface(shape = CircleShape, color = colors.accent.copy(alpha = 0.16f)) {
                Text(
                    "${draft.toInt()} 秒",
                    style = IosTypography.caption1,
                    color = colors.accent,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp),
                )
            }
        }
        Spacer(Modifier.height(6.dp))
        GlasmioSlider(
            value = draft,
            onValueChange = { draft = it },
            onValueChangeFinished = { onChange(draft.toInt() * 1000L) },
            valueRange = 1f..60f,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

private val TIME_FORMAT = SimpleDateFormat("HH:mm:ss", Locale.getDefault())
