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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoStories
import androidx.compose.material.icons.rounded.Backup
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.ChatBubbleOutline
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.capsule.ContinuousRoundedRectangle
import dev.freezerx.app.channel.ClientChannel
import dev.freezerx.app.license.LicenseManager
import dev.freezerx.app.license.LicenseState
import dev.freezerx.app.power.CapsuleConfig
import dev.freezerx.app.power.FloatingPowerOverlay
import dev.freezerx.app.power.PowerLiveState
import dev.freezerx.app.power.PowerMonitor
import dev.freezerx.app.power.PowerMonitorService
import dev.freezerx.app.root.RootFreezerController
import dev.freezerx.common.config.GlobalPreset
import dev.freezerx.common.config.ModuleConfig
import dev.freezerx.common.ipc.CommandType
import dev.freezerx.common.ipc.ControlCommand
import dev.freezerx.common.log.LogLevel
import dev.freezerx.common.log.LogRecord
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Date
import java.util.Locale

private enum class SettingsSheetTarget {
    NONE,
    POWER_PRESET,
    SOCIAL_PUSH,
    GAME_FOCUS,
    APPEARANCE,
    HELPER_MODULE,
    DIAGNOSTICS,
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
 * Reorganized Preferences Screen (100% consistent dedicated modal sheets, zero mixed accordions).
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
    socialPushPackages: Set<String> = emptySet(),
    openActivationEpoch: Int = 0,
    scrollToTopEpoch: Int = 0,
    bottomPadding: Dp = 112.dp,
    onSelectPreset: (GlobalPreset) -> Unit = {},
    onToggleSocialPush: (String, Boolean) -> Unit = { _, _ -> },
    onToggleChargingRelax: (Boolean) -> Unit,
    onToggleDryRun: (Boolean) -> Unit,
    onThawAll: () -> Unit,
    channel: ClientChannel,
) {
    val palette = LocalFreezerPalette.current
    val dark = LocalFreezerDark.current
    val context = LocalContext.current
    val global = config.global

    var activeSheet by remember { mutableStateOf(SettingsSheetTarget.NONE) }
    LaunchedEffect(openActivationEpoch) {
        if (openActivationEpoch > 0) activeSheet = SettingsSheetTarget.ACTIVATION
    }
    var message by remember { mutableStateOf<String?>(null) }
    var minLevel by rememberSaveable { mutableStateOf(LogLevel.INFO) }
    var overlayOn by remember(power.overlayEnabled) { mutableStateOf(FloatingPowerOverlay.isShowing || power.overlayEnabled) }
    LaunchedEffect(activeSheet) { message = null }

    val rootEnv by rootController.rootEnv.collectAsStateWithLifecycle()
    var helperInstalled by remember { mutableStateOf(false) }
    var helperVersionCode by remember { mutableIntStateOf(0) }
    var helperInstalling by remember { mutableStateOf(false) }
    val helperScope = rememberCoroutineScope()
    LaunchedEffect(rootEnv.rootProvider, rootEnv.helperVersionCode) {
        val ver = withContext(Dispatchers.IO) {
            rootController.getInstalledHelperVersionCode()
        }
        helperVersionCode = ver
        helperInstalled = ver > 0
    }

    val requestNotifyPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            monitor.setNotificationEnabled(true)
            runCatching { PowerMonitorService.start(context) }
        } else {
            message = "未授予通知权限"
        }
    }

    var localBackupMsg by remember { mutableStateOf<String?>(null) }

    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri: Uri? ->
        if (uri == null) {
            localBackupMsg = "已取消导出"
            return@rememberLauncherForActivityResult
        }
        helperScope.launch {
            val saved = withContext(Dispatchers.IO) {
                val text = channel.exportConfig()
                runCatching {
                    context.contentResolver.openOutputStream(uri)?.use { it.write(text.toByteArray(Charsets.UTF_8)) } != null
                }.getOrDefault(false)
            }
            localBackupMsg = if (saved) "配置已导出至本地 JSON" else "导出失败：无法写入目标文件"
        }
    }
    val import = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        helperScope.launch {
            val result = withContext(Dispatchers.IO) {
                val maxBytes = 2 * 1024 * 1024
                val text = runCatching {
                    context.contentResolver.openInputStream(uri)?.use { stream ->
                        val buf = java.io.ByteArrayOutputStream()
                        val chunk = ByteArray(8192)
                        var total = 0
                        while (true) {
                            val n = stream.read(chunk)
                            if (n <= 0) break
                            total += n
                            if (total > maxBytes) throw IllegalArgumentException("文件超过 2 MB 上限")
                            buf.write(chunk, 0, n)
                        }
                        buf.toString(Charsets.UTF_8.name())
                    }
                }
                text.fold(
                    onSuccess = { raw ->
                        if (raw == null) "无法读取文件"
                        else channel.importConfig(raw).fold({ "配置已导入并生效" }, { "导入失败：${it.message}" })
                    },
                    onFailure = { "导入失败：${it.message}" },
                )
            }
            localBackupMsg = result
        }
    }

    // ---- Dedicated Sheets ----
    PermissionsSheet(visible = activeSheet == SettingsSheetTarget.PERMISSIONS, rootController = rootController) { activeSheet = SettingsSheetTarget.NONE }
    TutorialBottomSheet(visible = activeSheet == SettingsSheetTarget.TUTORIAL) { activeSheet = SettingsSheetTarget.NONE }
    ActivationSheet(visible = activeSheet == SettingsSheetTarget.ACTIVATION, licenseState = licenseState, licenseManager = licenseManager) { activeSheet = SettingsSheetTarget.NONE }
    AboutSheet(visible = activeSheet == SettingsSheetTarget.ABOUT) { activeSheet = SettingsSheetTarget.NONE }
    LegalSheet(visible = activeSheet == SettingsSheetTarget.LEGAL) { activeSheet = SettingsSheetTarget.NONE }

    val activePreset = remember(config.global) {
        GlobalPreset.entries.firstOrNull { preset ->
            val applied = preset.applyTo(config.global)
            applied.backgroundDelayMs == config.global.backgroundDelayMs &&
                applied.screenOffDelayMs == config.global.screenOffDelayMs &&
                applied.tempThawMs == config.global.tempThawMs
        }
    }

    // Sheet: One-Tap Power Preset
    FreezerModalSheet(
        visible = activeSheet == SettingsSheetTarget.POWER_PRESET,
        title = "一键省电方案",
        onDismiss = { activeSheet = SettingsSheetTarget.NONE },
    ) {
        item {
            LiquidGlassCard(radius = 22.dp, contentPadding = 16.dp) {
                Text(
                    activePreset?.subtitle ?: "当前已通过高级微调自定义延迟参数，点下方可恢复预设",
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.secondaryContent,
                )
                Spacer(Modifier.height(14.dp))
                LiquidSegmentedControl(
                    items = GlobalPreset.entries,
                    selected = activePreset ?: GlobalPreset.BALANCED,
                    labelOf = { it.label },
                    onSelect = { preset -> onSelectPreset(preset) },
                )
            }
        }
    }

    // Sheet: WeChat / QQ Push-Preserving Optimization
    FreezerModalSheet(
        visible = activeSheet == SettingsSheetTarget.SOCIAL_PUSH,
        title = "微信 / QQ 保通知专项",
        onDismiss = { activeSheet = SettingsSheetTarget.NONE },
    ) {
        item {
            val wxOn = RootFreezerController.PKG_WECHAT in socialPushPackages
            val qqOn = RootFreezerController.PKG_QQ in socialPushPackages
            LiquidGlassCard(radius = 22.dp, contentPadding = 16.dp) {
                GlassSwitchLine(
                    title = "微信专项压制",
                    subtitle = if (licenseState.hasProAccess) "保留 :push 推送，退后台冻结小程序与冗余进程" else "Pro 功能（点击前往激活）",
                    checked = wxOn && licenseState.hasProAccess,
                    onCheckedChange = { on ->
                        if (on && !licenseState.hasProAccess) {
                            activeSheet = SettingsSheetTarget.ACTIVATION
                        } else {
                            onToggleSocialPush(RootFreezerController.PKG_WECHAT, on)
                        }
                    },
                )
                HorizontalDivider(color = palette.separator, modifier = Modifier.padding(vertical = 10.dp))
                GlassSwitchLine(
                    title = "QQ 专项压制",
                    subtitle = if (licenseState.hasProAccess) "保留 :MSF 通道，退后台自动冻结多余子进程" else "Pro 功能（点击前往激活）",
                    checked = qqOn && licenseState.hasProAccess,
                    onCheckedChange = { on ->
                        if (on && !licenseState.hasProAccess) {
                            activeSheet = SettingsSheetTarget.ACTIVATION
                        } else {
                            onToggleSocialPush(RootFreezerController.PKG_QQ, on)
                        }
                    },
                )
            }
        }
    }

    // Sheet: Appearance & Liquid Glass Wallpapers
    FreezerModalSheet(
        visible = activeSheet == SettingsSheetTarget.APPEARANCE,
        title = "外观与背景主题",
        onDismiss = { activeSheet = SettingsSheetTarget.NONE },
    ) {
        item {
            LiquidGlassCard(radius = 22.dp, contentPadding = 16.dp) {
                Text("深浅外观模式", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = palette.content)
                Spacer(Modifier.height(10.dp))
                LiquidSegmentedControl(
                    items = AppearanceMode.entries,
                    selected = appearanceMode,
                    labelOf = { it.label },
                    onSelect = { appearanceStore.setMode(it) },
                )
                Spacer(Modifier.height(16.dp))
                Text("液态玻璃背景壁纸（实时折射）", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = palette.content)
                Spacer(Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    for (preset in WallpaperPreset.entries) {
                        val selected = preset == wallpaperPreset
                        val isFreePreset = preset == WallpaperPreset.SILK_SAND || preset == WallpaperPreset.CLASSIC_SOLID
                        val locked = !isFreePreset && !licenseState.hasProAccess
                        val shape = ContinuousRoundedRectangle(16.dp)
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier.clickable {
                                if (locked) activeSheet = SettingsSheetTarget.ACTIVATION
                                else appearanceStore.setWallpaper(preset)
                            },
                        ) {
                            Surface(
                                shape = shape,
                                border = BorderStroke(
                                    width = if (selected) 2.5.dp else 1.dp,
                                    color = if (selected) palette.accent else Color.White.copy(alpha = if (dark) 0.22f else 0.7f),
                                ),
                                modifier = Modifier.size(width = 66.dp, height = 84.dp),
                            ) {
                                FreezerWallpaperCanvas(preset = preset, dark = dark)
                            }
                            Spacer(Modifier.height(5.dp))
                            Text(
                                if (locked) "${preset.label}·Pro" else preset.label,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (selected) palette.accent else palette.secondaryContent,
                            )
                        }
                    }
                }
            }
        }
    }

    // Sheet: Built-in Helper Module
    FreezerModalSheet(
        visible = activeSheet == SettingsSheetTarget.HELPER_MODULE,
        title = "开机自启与防掉模块",
        onDismiss = { activeSheet = SettingsSheetTarget.NONE },
    ) {
        item {
            LiquidGlassCard(radius = 22.dp, contentPadding = 16.dp) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.weight(1f)) {
                        Text("内置辅助模块 v${RootFreezerController.BUNDLED_HELPER_VERSION_NAME}", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = palette.content)
                        Spacer(Modifier.height(4.dp))
                        Text(
                            when {
                                helperInstalled && helperVersionCode < RootFreezerController.BUNDLED_HELPER_VERSION_CODE ->
                                    "检测到旧版模块 · 建议更新至 v${RootFreezerController.BUNDLED_HELPER_VERSION_NAME}（全面适配 Magisk / KernelSU / SukiSU / 杂鱼 KSU / APatch）"
                                helperInstalled ->
                                    "已安装最新 v${RootFreezerController.BUNDLED_HELPER_VERSION_NAME} · 开机自动拉起守护进程，划掉后台自动恢复监控与微胶囊"
                                else ->
                                    "APK 已内置，无需外部下载 zip，全面适配 Magisk / KernelSU / SukiSU / 杂鱼 KSU / APatch"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.secondaryContent,
                        )
                    }
                    val needsHelperUpgrade = helperInstalled && helperVersionCode < RootFreezerController.BUNDLED_HELPER_VERSION_CODE
                    Surface(
                        shape = CircleShape,
                        color = (if (helperInstalled && !needsHelperUpgrade) palette.success else palette.accent).copy(alpha = 0.16f),
                    ) {
                        Text(
                            when {
                                needsHelperUpgrade -> "可更新"
                                helperInstalled -> "已就绪"
                                else -> "未安装"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = if (helperInstalled && !needsHelperUpgrade) palette.success else palette.accent,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        )
                    }
                }
                Spacer(Modifier.height(14.dp))
                LiquidActionButton(
                    enabled = !helperInstalling,
                    prominent = true,
                    onClick = {
                        helperInstalling = true
                        helperScope.launch {
                            val res = withContext(Dispatchers.IO) { rootController.installBundledHelperModule() }
                            res.onSuccess { msg ->
                                helperInstalled = true
                                helperVersionCode = RootFreezerController.BUNDLED_HELPER_VERSION_CODE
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
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                Spacer(Modifier.height(8.dp))
                LiquidActionButton(
                    enabled = !helperInstalling,
                    compact = true,
                    onClick = {
                        helperInstalling = true
                        helperScope.launch {
                            val res = withContext(Dispatchers.IO) { rootController.exportBundledHelperZipToDownloads() }
                            res.onSuccess { msg -> message = msg }
                                .onFailure { err -> message = "导出失败：${err.message}" }
                            helperInstalling = false
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("导出模块 ZIP 至 Download（手动刷入）", fontSize = 13.sp, fontWeight = FontWeight.Medium)
                }
                message?.let {
                    Spacer(Modifier.height(10.dp))
                    Text(it, style = MaterialTheme.typography.bodySmall, color = palette.accent)
                }
            }
        }
    }

    // Sheet: Monitoring & Micro-Capsule Overlay
    FreezerModalSheet(
        visible = activeSheet == SettingsSheetTarget.MONITORING,
        title = "监控、通知栏与微胶囊",
        onDismiss = { activeSheet = SettingsSheetTarget.NONE },
    ) {
        item {
            LiquidGlassCard(radius = 22.dp, contentPadding = 16.dp) {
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
                            if (!monitor.state.value.overlayEnabled) {
                                runCatching { PowerMonitorService.stop(context) }
                            }
                        }
                    },
                )
                HorizontalDivider(color = palette.separator, modifier = Modifier.padding(vertical = 10.dp))
                GlassSwitchLine(
                    title = "顶部极简磨砂微胶囊",
                    subtitle = "固定置顶显示实时功耗、温度与已冻应用数",
                    checked = overlayOn,
                    onCheckedChange = { on ->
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
                            if (!monitor.state.value.notificationEnabled) {
                                runCatching { PowerMonitorService.stop(context) }
                            }
                        }
                    },
                )
                HorizontalDivider(color = palette.separator, modifier = Modifier.padding(vertical = 10.dp))
                GlassSwitchLine(
                    title = "息屏异常耗电提醒",
                    subtitle = "息屏连续 3 分钟高于 0.85W 时提示未冻结后台",
                    checked = power.standbyAlertEnabled,
                    onCheckedChange = { monitor.setStandbyAlertEnabled(it) },
                )
                HorizontalDivider(color = palette.separator, modifier = Modifier.padding(vertical = 10.dp))
                GlassSwitchLine(
                    title = "双电芯串联电池校准 (×2)",
                    subtitle = "快充双电芯机型若亮屏功率偏小一半请开启",
                    checked = power.dualCellEnabled,
                    onCheckedChange = { monitor.setDualCell(it) },
                )
            }
        }
        item {
            var capCfg by remember { mutableStateOf(FloatingPowerOverlay.loadConfig(context)) }
            fun updateCap(next: CapsuleConfig, requirePro: Boolean = true) {
                if (requirePro && !licenseState.hasProAccess) {
                    activeSheet = SettingsSheetTarget.ACTIVATION
                    return
                }
                capCfg = next
                FloatingPowerOverlay.saveAndApplyConfig(context, next)
            }
            LiquidGlassCard(radius = 22.dp, contentPadding = 16.dp) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Text("微胶囊 2.0 进阶定制", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = palette.content, modifier = Modifier.weight(1f))
                    if (!licenseState.hasProAccess) {
                        Surface(shape = CircleShape, color = palette.accent.copy(alpha = 0.14f)) {
                            Text("Pro", style = MaterialTheme.typography.labelSmall, color = palette.accent, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp))
                        }
                        Spacer(Modifier.width(6.dp))
                    }
                    IosPillChip(
                        label = "恢复默认",
                        selected = false,
                        onClick = { updateCap(CapsuleConfig(), requirePro = false) },
                    )
                }
                Spacer(Modifier.height(10.dp))
                Text("显示项（点按开关）", style = MaterialTheme.typography.labelMedium, color = palette.secondaryContent)
                Spacer(Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    IosPillChip("功耗", selected = capCfg.showPower, onClick = { updateCap(capCfg.copy(showPower = !capCfg.showPower)) })
                    IosPillChip("电流", selected = capCfg.showCurrent, onClick = { updateCap(capCfg.copy(showCurrent = !capCfg.showCurrent)) })
                    IosPillChip("温度", selected = capCfg.showTemp, onClick = { updateCap(capCfg.copy(showTemp = !capCfg.showTemp)) })
                    IosPillChip("内存%", selected = capCfg.showRamPct, onClick = { updateCap(capCfg.copy(showRamPct = !capCfg.showRamPct)) })
                    IosPillChip("冻结数", selected = capCfg.showFrozen, onClick = { updateCap(capCfg.copy(showFrozen = !capCfg.showFrozen)) })
                }
                Spacer(Modifier.height(10.dp))
                Text("位置预设（一键贴合）", style = MaterialTheme.typography.labelMedium, color = palette.secondaryContent)
                Spacer(Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    IosPillChip("居中挖孔贴合", selected = capCfg.offsetX == 0 && capCfg.offsetY <= 10, onClick = { updateCap(capCfg.copy(offsetX = 0, offsetY = 6)) })
                    IosPillChip("左上角", selected = capCfg.offsetX <= -90, onClick = { updateCap(capCfg.copy(offsetX = -115, offsetY = 6)) })
                    IosPillChip("右上角", selected = capCfg.offsetX >= 90, onClick = { updateCap(capCfg.copy(offsetX = 115, offsetY = 6)) })
                }
                Spacer(Modifier.height(10.dp))
                GlassSwitchLine(
                    title = "高温 / 高耗动态变色预警",
                    subtitle = "电池 ≥ 42°C 变红 · 放电 ≥ 6W 变橙提醒",
                    checked = capCfg.thermalColorAlert,
                    onCheckedChange = { updateCap(capCfg.copy(thermalColorAlert = it)) },
                )
                Spacer(Modifier.height(8.dp))
                GlassSwitchLine(
                    title = "横屏时自动隐藏",
                    subtitle = "看视频、玩横屏游戏时自动隐藏胶囊不遮挡画面（免费）",
                    checked = capCfg.hideInLandscape,
                    onCheckedChange = { updateCap(capCfg.copy(hideInLandscape = it), requirePro = false) },
                )
                HorizontalDivider(color = palette.separator, modifier = Modifier.padding(vertical = 10.dp))
                Text("水平偏移：${capCfg.offsetX} dp", style = MaterialTheme.typography.labelMedium, color = palette.secondaryContent)
                Slider(
                    value = capCfg.offsetX.toFloat(),
                    onValueChange = { updateCap(capCfg.copy(offsetX = it.toInt())) },
                    valueRange = -160f..160f,
                    colors = SliderDefaults.colors(thumbColor = palette.accent, activeTrackColor = palette.accent),
                )
                Text("垂直偏移：${capCfg.offsetY} dp", style = MaterialTheme.typography.labelMedium, color = palette.secondaryContent)
                Slider(
                    value = capCfg.offsetY.toFloat(),
                    onValueChange = { updateCap(capCfg.copy(offsetY = it.toInt())) },
                    valueRange = 0f..60f,
                    colors = SliderDefaults.colors(thumbColor = palette.accent, activeTrackColor = palette.accent),
                )
                Text("字号：${String.format(Locale.US, "%.1f", capCfg.fontSizeDp)} dp · 透明度：${capCfg.alphaPct}%", style = MaterialTheme.typography.labelMedium, color = palette.secondaryContent)
                Slider(
                    value = capCfg.fontSizeDp,
                    onValueChange = { updateCap(capCfg.copy(fontSizeDp = (it * 2f).toInt() / 2f)) },
                    valueRange = 6.0f..11.0f,
                    colors = SliderDefaults.colors(thumbColor = palette.accent, activeTrackColor = palette.accent),
                )
                Slider(
                    value = capCfg.alphaPct.toFloat(),
                    onValueChange = { updateCap(capCfg.copy(alphaPct = it.toInt())) },
                    valueRange = 25f..95f,
                    colors = SliderDefaults.colors(thumbColor = palette.accent, activeTrackColor = palette.accent),
                )
            }
        }
    }

    // Sheet: Scene & Safety (Kernel deep-power switches + scene linkage)
    val blockChainWake by rootController.blockChainWake.collectAsStateWithLifecycle()
    val screenOffDeepSleep by rootController.screenOffDeepSleep.collectAsStateWithLifecycle()
    val zramReclaim by rootController.zramReclaim.collectAsStateWithLifecycle()
    val dualAppSync by rootController.dualAppSync.collectAsStateWithLifecycle()
    val gameFocusEnabled by rootController.gameFocusEnabled.collectAsStateWithLifecycle()
    val gameFocusPackages by rootController.gameFocusPackages.collectAsStateWithLifecycle()
    val gameFocusActive by rootController.gameFocusActive.collectAsStateWithLifecycle()
    val reclaimSupported by rootController.reclaimSupported.collectAsStateWithLifecycle()
    var showGamePickerSheet by remember { mutableStateOf(false) }
    var gamePickerQuery by remember { mutableStateOf("") }
    var allSelectableApps by remember { mutableStateOf<List<Triple<String, String, Boolean>>>(emptyList()) }

    LaunchedEffect(showGamePickerSheet) {
        if (showGamePickerSheet) {
            allSelectableApps = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                rootController.listSelectableUserApps()
            }
        } else {
            gamePickerQuery = ""
        }
    }

    FreezerModalSheet(
        visible = showGamePickerSheet,
        title = "选择游戏专注名单",
        fullHeight = true,
        onDismiss = { showGamePickerSheet = false },
    ) {
        item(key = "game-picker-search") {
            OutlinedTextField(
                value = gamePickerQuery,
                onValueChange = { gamePickerQuery = it },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                shape = ContinuousRoundedRectangle(16.dp),
                placeholder = { Text("搜索游戏或应用名称 / 包名…") },
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = palette.accent,
                    unfocusedBorderColor = palette.separator,
                ),
            )
        }
        item(key = "game-picker-hint") {
            Text(
                if (gameFocusPackages.isEmpty()) {
                    "当前未指定应用：开启后将自动识别常见游戏；勾选任意应用后仅对已选名单生效。"
                } else {
                    "已选择 ${gameFocusPackages.size} 个应用（已选项目置顶显示），进入前台自动冻结其余后台。"
                },
                style = MaterialTheme.typography.labelSmall,
                color = palette.secondaryContent,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
        }
        val filteredGames = allSelectableApps
            .filter { (pkg, lbl, _) ->
                val q = gamePickerQuery.trim().lowercase()
                q.isEmpty() || lbl.lowercase().contains(q) || pkg.lowercase().contains(q)
            }
            .sortedWith(
                compareByDescending<Triple<String, String, Boolean>> { it.first in gameFocusPackages }
                    .thenByDescending { it.third }
                    .thenBy { it.second.lowercase() },
            )
        items(filteredGames, key = { "gamepick:${it.first}" }) { (pkg, lbl, isGame) ->
            val checked = pkg in gameFocusPackages
            LiquidGlassCard(
                radius = 18.dp,
                contentPadding = 12.dp,
                onClick = { rootController.toggleGameFocusPackage(pkg) },
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    AppIconBadge(pkg, lbl, size = 36.dp)
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(lbl, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, color = palette.content, maxLines = 1)
                            if (isGame) {
                                Surface(shape = CircleShape, color = palette.accent.copy(alpha = 0.14f)) {
                                    Text("游戏", style = MaterialTheme.typography.labelSmall, color = palette.accent, modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp))
                                }
                            }
                        }
                        Text(pkg, style = MaterialTheme.typography.labelSmall, color = palette.secondaryContent, maxLines = 1)
                    }
                    Checkbox(checked = checked, onCheckedChange = { rootController.toggleGameFocusPackage(pkg) })
                }
            }
        }
    }

    // Sheet: One-Tap Environment & Daemon Diagnostics
    var diagItems by remember { mutableStateOf<List<dev.freezerx.app.root.DiagCheckItem>>(emptyList()) }
    var diagRunning by remember { mutableStateOf(false) }
    LaunchedEffect(activeSheet) {
        if (activeSheet == SettingsSheetTarget.DIAGNOSTICS) {
            diagRunning = true
            diagItems = withContext(Dispatchers.IO) {
                rootController.runEnvironmentDiagnostics(includeLatencyTest = licenseState.hasProAccess)
            }
            diagRunning = false
        }
    }
    FreezerModalSheet(
        visible = activeSheet == SettingsSheetTarget.DIAGNOSTICS,
        title = "一键墓碑体检与诊断",
        fullHeight = true,
        onDismiss = { activeSheet = SettingsSheetTarget.NONE },
    ) {
        item(key = "diag-banner") {
            val okCount = diagItems.count { it.ok }
            LiquidGlassCard(radius = 22.dp, contentPadding = 16.dp) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            if (diagRunning) "正在全面体检…" else "通过 $okCount / ${diagItems.size} 项核心检测",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = palette.content,
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            if (licenseState.hasProAccess) {
                                "包含 Pro 守护进程指令往返延迟实测，全 ROM 通用。"
                            } else {
                                "免费版覆盖 5 项基础环境体检；激活 Pro 解锁守护响应延迟实测。"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.secondaryContent,
                        )
                    }
                    LiquidActionButton(
                        compact = true,
                        enabled = !diagRunning,
                        prominent = true,
                        onClick = {
                            diagRunning = true
                            helperScope.launch {
                                diagItems = withContext(Dispatchers.IO) {
                                    rootController.runEnvironmentDiagnostics(includeLatencyTest = licenseState.hasProAccess)
                                }
                                diagRunning = false
                            }
                        },
                    ) { Text(if (diagRunning) "检测中" else "重新检测", fontSize = 12.sp, fontWeight = FontWeight.SemiBold) }
                }
            }
        }
        items(diagItems, key = { "diag:${it.title}" }) { item ->
            LiquidGlassCard(radius = 20.dp, contentPadding = 14.dp) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.weight(1f)) {
                        Text(item.title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, color = palette.content)
                        Spacer(Modifier.height(2.dp))
                        Text(item.detail, style = MaterialTheme.typography.labelSmall, color = palette.secondaryContent)
                    }
                    Spacer(Modifier.width(8.dp))
                    val c = if (item.ok) palette.success else palette.warning
                    Surface(shape = CircleShape, color = c.copy(alpha = 0.16f)) {
                        Text(
                            item.status,
                            style = MaterialTheme.typography.labelSmall,
                            color = c,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 3.dp),
                        )
                    }
                }
            }
        }
    }

    // Sheet: Dedicated Game Focus Mode (Pro, 7-day trial supported)
    FreezerModalSheet(
        visible = activeSheet == SettingsSheetTarget.GAME_FOCUS,
        title = "游戏专注模式",
        onDismiss = { activeSheet = SettingsSheetTarget.NONE },
    ) {
        item {
            LiquidGlassCard(radius = 22.dp, contentPadding = 16.dp) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Text("自动加压 & 游戏性能悬浮条", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = palette.content)
                    Spacer(Modifier.width(6.dp))
                    Surface(shape = CircleShape, color = palette.accent.copy(alpha = 0.14f)) {
                        Text("Pro", style = MaterialTheme.typography.labelSmall, color = palette.accent, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp))
                    }
                    Spacer(Modifier.weight(1f))
                    if (gameFocusActive && licenseState.hasProAccess) {
                        Surface(shape = CircleShape, color = palette.success.copy(alpha = 0.16f)) {
                            Text("加压中", style = MaterialTheme.typography.labelSmall, color = palette.success, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp))
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
                GlassSwitchLine(
                    title = "进游戏自动冻结全部后台",
                    subtitle = when {
                        !licenseState.hasProAccess -> "Pro 专属功能（7 天试用可用）· 进游戏瞬间冻结其余后台释放内存，并联动顶部游戏性能条"
                        gameFocusPackages.isEmpty() -> "未手动指定时自动识别游戏；开启微胶囊后进游戏自动切换为「功耗·温度·CPU主频·内存」游戏性能条"
                        else -> "已指定 ${gameFocusPackages.size} 款游戏，进入前台自动冻结其余非白名单后台并联动性能条"
                    },
                    checked = gameFocusEnabled && licenseState.hasProAccess,
                    onCheckedChange = { on ->
                        if (on && !licenseState.hasProAccess) {
                            activeSheet = SettingsSheetTarget.ACTIVATION
                        } else {
                            rootController.setGameFocusEnabled(on)
                        }
                    },
                )
                if (gameFocusPackages.isNotEmpty() && licenseState.hasProAccess) {
                    Spacer(Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        for (gPkg in gameFocusPackages.sorted()) {
                            val gName = rememberAppLabel(gPkg)
                            Surface(
                                shape = CircleShape,
                                color = palette.accent.copy(alpha = 0.15f),
                                border = BorderStroke(0.8.dp, palette.accent.copy(alpha = 0.5f)),
                                modifier = Modifier.clip(CircleShape).clickable { rootController.toggleGameFocusPackage(gPkg) },
                            ) {
                                Text(
                                    "$gName ×",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = palette.accent,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                )
                            }
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
                LiquidActionButton(
                    compact = true,
                    prominent = gameFocusEnabled && licenseState.hasProAccess,
                    onClick = {
                        if (!licenseState.hasProAccess) {
                            activeSheet = SettingsSheetTarget.ACTIVATION
                        } else {
                            showGamePickerSheet = true
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        if (gameFocusPackages.isEmpty()) "选择 / 自定义游戏名单" else "管理游戏名单（已选 ${gameFocusPackages.size} 款）",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }
    }

    FreezerModalSheet(
        visible = activeSheet == SettingsSheetTarget.SCENE_SAFETY,
        title = "场景联动与安全保护",
        onDismiss = { activeSheet = SettingsSheetTarget.NONE },
    ) {
        item {
            LiquidGlassCard(radius = 22.dp, contentPadding = 16.dp) {
                Text("内核深度省电（默认开启 · 可独立关闭）", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = palette.content)
                Spacer(Modifier.height(10.dp))
                GlassSwitchLine(
                    title = "拦截异步与全家桶互拉",
                    subtitle = "eBPF 屏蔽无效异步唤醒及后台第三方链式互拉（前台跳转正常放行）",
                    checked = blockChainWake,
                    onCheckedChange = { rootController.setBlockChainWake(it) },
                )
                HorizontalDivider(color = palette.separator, modifier = Modifier.padding(vertical = 10.dp))
                GlassSwitchLine(
                    title = "息屏守护进程深度低耗",
                    subtitle = "息屏冻稳后自动降频并挂起等待 eBPF 事件，几乎零自身耗电",
                    checked = screenOffDeepSleep,
                    onCheckedChange = { rootController.setScreenOffDeepSleep(it) },
                )
                HorizontalDivider(color = palette.separator, modifier = Modifier.padding(vertical = 10.dp))
                GlassSwitchLine(
                    title = "冻结后冷页温和回写 ZRAM",
                    subtitle = if (reclaimSupported) {
                        "已生效 · 冻结 30 秒且大内存应用自动压缩冷页，省内存防杀后台"
                    } else {
                        "自动探测内核 memory.reclaim 支持（不支持的内核将静默跳过）"
                    },
                    checked = zramReclaim,
                    onCheckedChange = { rootController.setZramReclaim(it) },
                )
                HorizontalDivider(color = palette.separator, modifier = Modifier.padding(vertical = 10.dp))
                GlassSwitchLine(
                    title = "原生同步双开 / 分身应用",
                    subtitle = "自动纳管多用户分身 UID（如微信/QQ 双开），同步继承托管与保通知策略",
                    checked = dualAppSync,
                    onCheckedChange = { rootController.setDualAppSync(it) },
                )
            }
        }
        item {
            LiquidGlassCard(radius = 22.dp, contentPadding = 16.dp) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Text("游戏专注模式（自动加压）", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = palette.content)
                    Spacer(Modifier.width(6.dp))
                    Surface(shape = CircleShape, color = palette.accent.copy(alpha = 0.14f)) {
                        Text("Pro", style = MaterialTheme.typography.labelSmall, color = palette.accent, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp))
                    }
                    Spacer(Modifier.weight(1f))
                    if (gameFocusActive && licenseState.hasProAccess) {
                        Surface(shape = CircleShape, color = palette.success.copy(alpha = 0.16f)) {
                            Text("游戏加压中", style = MaterialTheme.typography.labelSmall, color = palette.success, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp))
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
                GlassSwitchLine(
                    title = "进游戏自动冻结全部后台",
                    subtitle = when {
                        !licenseState.hasProAccess -> "Pro 专属功能（7 天试用可用）· 进游戏瞬间冻结其余后台释放内存"
                        gameFocusPackages.isEmpty() -> "未手动指定时自动识别游戏；也可点击下方按钮自定义任意游戏名单"
                        else -> "已指定 ${gameFocusPackages.size} 款游戏，进入前台自动冻结其余非白名单后台"
                    },
                    checked = gameFocusEnabled && licenseState.hasProAccess,
                    onCheckedChange = { on ->
                        if (on && !licenseState.hasProAccess) {
                            activeSheet = SettingsSheetTarget.ACTIVATION
                        } else {
                            rootController.setGameFocusEnabled(on)
                        }
                    },
                )
                if (gameFocusPackages.isNotEmpty() && licenseState.hasProAccess) {
                    Spacer(Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        for (gPkg in gameFocusPackages.sorted()) {
                            val gName = rememberAppLabel(gPkg)
                            Surface(
                                shape = CircleShape,
                                color = palette.accent.copy(alpha = 0.15f),
                                border = BorderStroke(0.8.dp, palette.accent.copy(alpha = 0.5f)),
                                modifier = Modifier.clip(CircleShape).clickable { rootController.toggleGameFocusPackage(gPkg) },
                            ) {
                                Text(
                                    "$gName ×",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = palette.accent,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                )
                            }
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
                LiquidActionButton(
                    compact = true,
                    prominent = gameFocusEnabled && licenseState.hasProAccess,
                    onClick = {
                        if (!licenseState.hasProAccess) {
                            activeSheet = SettingsSheetTarget.ACTIVATION
                        } else {
                            showGamePickerSheet = true
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        if (gameFocusPackages.isEmpty()) "选择 / 自定义游戏名单" else "管理游戏名单（已选 ${gameFocusPackages.size} 款）",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }
        item {
            LiquidGlassCard(radius = 22.dp, contentPadding = 16.dp) {
                Text("场景自动联动与安全", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = palette.content)
                Spacer(Modifier.height(10.dp))
                GlassSwitchLine(
                    title = "高温自动切极致省电",
                    subtitle = "电池温度 ≥ 40°C 自动收紧后台压制控温，降回 36.5°C 自动还原",
                    checked = power.highTempAutoExtreme,
                    onCheckedChange = { monitor.setHighTempAutoExtreme(it) },
                )
                HorizontalDivider(color = palette.separator, modifier = Modifier.padding(vertical = 10.dp))
                GlassSwitchLine(
                    title = "移动数据自动收紧后台",
                    subtitle = if (licenseState.hasProAccess) {
                        "切换 4G/5G 流量且未充电时自动切极致，连回 Wi-Fi 自动还原"
                    } else {
                        "Pro 功能 · 4G/5G 流量期间自动收紧后台（点击前往激活）"
                    },
                    checked = power.mobileDataAutoTighten && licenseState.hasProAccess,
                    onCheckedChange = { on ->
                        if (on && !licenseState.hasProAccess) activeSheet = SettingsSheetTarget.ACTIVATION
                        else monitor.setMobileDataAutoTighten(on)
                    },
                )
                HorizontalDivider(color = palette.separator, modifier = Modifier.padding(vertical = 10.dp))
                GlassSwitchLine(
                    title = "充电时自动放宽冻结",
                    subtitle = "插电期间暂停冻结，避免备份、同步或更新中断",
                    checked = chargingRelax,
                    onCheckedChange = onToggleChargingRelax,
                )
                HorizontalDivider(color = palette.separator, modifier = Modifier.padding(vertical = 10.dp))
                GlassSwitchLine(
                    title = "安全演练模式（试运行）",
                    subtitle = "仅扫描展示目标应用，不执行实际冻结",
                    checked = dryRun,
                    onCheckedChange = onToggleDryRun,
                )
                HorizontalDivider(color = palette.separator, modifier = Modifier.padding(vertical = 10.dp))
                GlassSwitchLine(
                    title = "低电量自动切极致省电（Pro）",
                    subtitle = "电量 ≤ ${power.lowBatteryThreshold}% 自动切极致，充电或恢复后自动还原",
                    checked = power.lowBatteryAutoExtreme && licenseState.hasProAccess,
                    onCheckedChange = { on ->
                        if (on && !licenseState.hasProAccess) {
                            activeSheet = SettingsSheetTarget.ACTIVATION
                        } else {
                            monitor.setLowBatteryAutoExtreme(on)
                        }
                    },
                )
                HorizontalDivider(color = palette.separator, modifier = Modifier.padding(vertical = 10.dp))
                GlassSwitchLine(
                    title = "夜间自动切极致省电（Pro）",
                    subtitle = "23:00 – 07:00 自动切极致强化息屏待机，天亮自动还原",
                    checked = power.nightAutoExtreme && licenseState.hasProAccess,
                    onCheckedChange = { on ->
                        if (on && !licenseState.hasProAccess) {
                            activeSheet = SettingsSheetTarget.ACTIVATION
                        } else {
                            monitor.setNightAutoExtreme(on)
                        }
                    },
                )
                Spacer(Modifier.height(14.dp))
                LiquidActionButton(
                    onClick = onThawAll,
                    prominent = true,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("紧急一键全部解冻", fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }

    // Sheet: Advanced Timing Tuning (Pro)
    FreezerModalSheet(
        visible = activeSheet == SettingsSheetTarget.ADVANCED_TUNING,
        title = "高级微调",
        onDismiss = { activeSheet = SettingsSheetTarget.NONE },
    ) {
        item {
            LiquidGlassCard(radius = 22.dp, contentPadding = 16.dp) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                ) {
                    Text(
                        "精细调节冻结与回冻窗口（Pro）",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.secondaryContent,
                        modifier = Modifier.weight(1f),
                    )
                    LiquidActionButton(
                        compact = true,
                        onClick = {
                            if (!licenseState.hasProAccess) {
                                activeSheet = SettingsSheetTarget.ACTIVATION
                                return@LiquidActionButton
                            }
                            channel.updateConfig {
                                it.copy(
                                    global = it.global.copy(
                                        backgroundDelayMs = 3_000L,
                                        screenOffDelayMs = 1_000L,
                                        tempThawMs = 3_000L,
                                    ),
                                )
                            }
                        },
                    ) { Text("恢复默认", fontSize = 12.sp, fontWeight = FontWeight.SemiBold) }
                }
                DelaySlider(
                    title = "切后台冻结延迟",
                    valueMs = global.backgroundDelayMs,
                    minMs = 1_000L,
                    maxMs = 15_000L,
                    stepMs = 500L,
                    defaultMs = 3_000L,
                ) { v ->
                    if (!licenseState.hasProAccess) activeSheet = SettingsSheetTarget.ACTIVATION
                    else channel.updateConfig { it.copy(global = it.global.copy(backgroundDelayMs = v)) }
                }
                Spacer(Modifier.height(10.dp))
                DelaySlider(
                    title = "熄屏加速冻结延迟",
                    valueMs = global.screenOffDelayMs,
                    minMs = 500L,
                    maxMs = 10_000L,
                    stepMs = 500L,
                    defaultMs = 1_000L,
                ) { v ->
                    if (!licenseState.hasProAccess) activeSheet = SettingsSheetTarget.ACTIVATION
                    else channel.updateConfig { it.copy(global = it.global.copy(screenOffDelayMs = v)) }
                }
                Spacer(Modifier.height(10.dp))
                DelaySlider(
                    title = "唤醒后回冻窗口",
                    valueMs = global.tempThawMs,
                    minMs = 1_000L,
                    maxMs = 15_000L,
                    stepMs = 1_000L,
                    defaultMs = 3_000L,
                ) { v ->
                    if (!licenseState.hasProAccess) activeSheet = SettingsSheetTarget.ACTIVATION
                    else channel.updateConfig { it.copy(global = it.global.copy(tempThawMs = v)) }
                }
            }
        }
    }

    // Sheet: Backup & Restore (Pro 3-Day Cloud Backup Card + Free Local JSON Card)
    val autoCloudBackup by licenseManager.autoCloudBackupEnabled.collectAsStateWithLifecycle()
    var confirmClearCloud by remember { mutableStateOf(false) }
    var cloudBusy by remember { mutableStateOf(false) }
    var cloudBackups by remember { mutableStateOf<List<dev.freezerx.app.license.CloudBackupEntry>>(emptyList()) }
    var backupsLoaded by remember { mutableStateOf(false) }

    LaunchedEffect(activeSheet, licenseState.isPro) {
        if (activeSheet == SettingsSheetTarget.BACKUP_RESTORE && licenseState.isPro) {
            licenseManager.listCloudBackups()
                .onSuccess {
                    cloudBackups = it
                    backupsLoaded = true
                }
                .onFailure { err ->
                    message = err.message ?: "获取云备份列表失败"
                    backupsLoaded = true
                }
        }
    }

    if (confirmClearCloud) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { confirmClearCloud = false },
            title = { Text("清空全部云端备份？", fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    "将删除当前激活码在云端保存的全部备份快照（不影响本地配置）。",
                    style = MaterialTheme.typography.bodyMedium,
                )
            },
            confirmButton = {
                androidx.compose.material3.Button(
                    onClick = {
                        confirmClearCloud = false
                        cloudBusy = true
                        helperScope.launch {
                            licenseManager.deleteCloudBackup("")
                                .onSuccess { msg ->
                                    message = msg
                                    cloudBackups = emptyList()
                                }
                                .onFailure { message = it.message ?: "清空失败" }
                            cloudBusy = false
                        }
                    },
                ) { Text("确认清空") }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(onClick = { confirmClearCloud = false }) { Text("取消") }
            },
        )
    }

    FreezerModalSheet(
        visible = activeSheet == SettingsSheetTarget.BACKUP_RESTORE,
        title = "配置备份与恢复",
        onDismiss = {
            activeSheet = SettingsSheetTarget.NONE
            message = null
            localBackupMsg = null
        },
    ) {
        item {
            LiquidGlassCard(radius = 22.dp, contentPadding = 16.dp) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Text("Pro 云端备份", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = palette.content)
                    Spacer(Modifier.width(8.dp))
                    Surface(shape = CircleShape, color = palette.accent.copy(alpha = 0.14f)) {
                        Text(
                            "3日 · ≤128KB",
                            style = MaterialTheme.typography.labelSmall,
                            color = palette.accent,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                        )
                    }
                    Spacer(Modifier.weight(1f))
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    "按最近 3 个有备份的日期滚动保留，久未操作或卸载永不自动清空。",
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.secondaryContent,
                )
                HorizontalDivider(color = palette.separator, modifier = Modifier.padding(vertical = 10.dp))
                GlassSwitchLine(
                    title = "每日自动云备份",
                    subtitle = if (autoCloudBackup && licenseState.isPro) "已开启 · Pro 每日静默备份 1 次托管规则" else if (!licenseState.isPro) "需激活 Pro 授权后开启" else "已关闭 · 仅在你手动点击时上传",
                    checked = autoCloudBackup && licenseState.isPro,
                    onCheckedChange = { on ->
                        if (on && !licenseState.isPro) {
                            activeSheet = SettingsSheetTarget.ACTIVATION
                        } else {
                            licenseManager.setAutoCloudBackupEnabled(on)
                        }
                    },
                )
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                    LiquidActionButton(
                        enabled = !cloudBusy,
                        prominent = true,
                        onClick = {
                            if (!licenseState.isPro) {
                                activeSheet = SettingsSheetTarget.ACTIVATION
                                return@LiquidActionButton
                            }
                            cloudBusy = true
                            helperScope.launch {
                                licenseManager.saveCloudBackup(channel.exportConfig())
                                    .onSuccess { msg ->
                                        message = msg
                                        licenseManager.listCloudBackups().onSuccess { cloudBackups = it }
                                    }
                                    .onFailure { message = it.message ?: "云备份失败" }
                                cloudBusy = false
                            }
                        },
                        modifier = Modifier.weight(1f),
                    ) { Text(if (cloudBusy) "处理中…" else "立即云备份", fontSize = 14.sp, maxLines = 1, fontWeight = FontWeight.SemiBold) }
                    LiquidActionButton(
                        enabled = !cloudBusy,
                        onClick = {
                            if (!licenseState.isPro) {
                                activeSheet = SettingsSheetTarget.ACTIVATION
                                return@LiquidActionButton
                            }
                            cloudBusy = true
                            helperScope.launch {
                                licenseManager.loadCloudBackup()
                                    .onSuccess { jsonText ->
                                        message = channel.importConfig(jsonText).fold(
                                            { "已从云端恢复最新托管规则并生效" },
                                            { "云端规则解析失败：${it.message}" },
                                        )
                                    }
                                    .onFailure { message = it.message ?: "云恢复失败" }
                                cloudBusy = false
                            }
                        },
                        modifier = Modifier.weight(1f),
                    ) { Text("恢复最新", fontSize = 14.sp, maxLines = 1, fontWeight = FontWeight.SemiBold) }
                }

                if (licenseState.isPro && cloudBackups.isNotEmpty()) {
                    Spacer(Modifier.height(14.dp))
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        Text(
                            "云端快照（最近 ${cloudBackups.size} 日）",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = palette.secondaryContent,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            "清空全部",
                            style = MaterialTheme.typography.labelSmall,
                            color = palette.destructive,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier
                                .clip(CircleShape)
                                .clickable(enabled = !cloudBusy) { confirmClearCloud = true }
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        cloudBackups.forEach { entry ->
                            Surface(
                                shape = ContinuousRoundedRectangle(14.dp),
                                color = if (dark) Color.White.copy(alpha = 0.06f) else Color(0xFF0F172A).copy(alpha = 0.04f),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                                ) {
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            entry.backupDate,
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = FontWeight.SemiBold,
                                            color = palette.content,
                                        )
                                        Text(
                                            "${formatHms(entry.updatedAt)} · ${String.format(Locale.US, "%.1f KB", entry.bytes / 1024.0)}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = palette.secondaryContent,
                                        )
                                    }
                                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        LiquidActionButton(
                                            compact = true,
                                            enabled = !cloudBusy,
                                            onClick = {
                                                cloudBusy = true
                                                helperScope.launch {
                                                    licenseManager.loadCloudBackup(entry.backupDate)
                                                        .onSuccess { jsonText ->
                                                            message = channel.importConfig(jsonText).fold(
                                                                { "已恢复 ${entry.backupDate} 的云端规则并生效" },
                                                                { "云端规则解析失败：${it.message}" },
                                                            )
                                                        }
                                                        .onFailure { message = it.message ?: "云恢复失败" }
                                                    cloudBusy = false
                                                }
                                            },
                                        ) { Text("恢复", fontSize = 12.sp, fontWeight = FontWeight.SemiBold) }
                                        LiquidActionButton(
                                            compact = true,
                                            destructive = true,
                                            enabled = !cloudBusy,
                                            onClick = {
                                                cloudBusy = true
                                                helperScope.launch {
                                                    licenseManager.deleteCloudBackup(entry.backupDate)
                                                        .onSuccess { msg ->
                                                            message = msg
                                                            cloudBackups = cloudBackups.filterNot { it.backupDate == entry.backupDate }
                                                        }
                                                        .onFailure { message = it.message ?: "删除失败" }
                                                    cloudBusy = false
                                                }
                                            },
                                        ) { Text("删", fontSize = 12.sp, fontWeight = FontWeight.SemiBold) }
                                    }
                                }
                            }
                        }
                    }
                } else if (licenseState.isPro && backupsLoaded) {
                    Spacer(Modifier.height(10.dp))
                    Text("云端暂无快照，点「立即云备份」保存今日规则。", style = MaterialTheme.typography.labelSmall, color = palette.secondaryContent)
                }

                message?.let {
                    Spacer(Modifier.height(10.dp))
                    Text(it, style = MaterialTheme.typography.bodySmall, color = palette.accent)
                }
            }
        }

        item {
            LiquidGlassCard(radius = 22.dp, contentPadding = 16.dp) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Text("本地 JSON 备份", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = palette.content)
                    Spacer(Modifier.width(8.dp))
                    Surface(shape = CircleShape, color = palette.success.copy(alpha = 0.14f)) {
                        Text(
                            "永久免费",
                            style = MaterialTheme.typography.labelSmall,
                            color = palette.success,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                        )
                    }
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    "将所有应用托管策略与延迟参数导出为本地文件，离线随时导入。",
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.secondaryContent,
                )
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                    LiquidActionButton(
                        onClick = { export.launch("freezerx-config.json") },
                        modifier = Modifier.weight(1f),
                    ) { Text("导出 JSON", fontSize = 14.sp, maxLines = 1, fontWeight = FontWeight.SemiBold) }
                    LiquidActionButton(
                        onClick = { import.launch(arrayOf("application/json", "text/plain", "*/*")) },
                        modifier = Modifier.weight(1f),
                    ) { Text("导入 JSON", fontSize = 14.sp, maxLines = 1, fontWeight = FontWeight.SemiBold) }
                }
                localBackupMsg?.let {
                    Spacer(Modifier.height(10.dp))
                    Text(it, style = MaterialTheme.typography.bodySmall, color = palette.accent)
                }
            }
        }
    }

    // Sheet: Real-time Runtime Logs
    FreezerModalSheet(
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
                LiquidActionButton(
                    onClick = { channel.send(ControlCommand(CommandType.SYNC)) },
                    compact = true,
                ) { Text("刷新", fontSize = 13.sp, fontWeight = FontWeight.SemiBold) }
            }
        }
        item {
            val visibleLogs = logs.filter { it.level.ordinal >= minLevel.ordinal }.takeLast(100).reversed()
            Surface(shape = ContinuousRoundedRectangle(18.dp), color = Color(0xFF0B1018), modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                    if (visibleLogs.isEmpty()) {
                        Text("暂无日志。", style = MaterialTheme.typography.bodySmall, color = Color(0xFF94A3B8))
                    } else {
                        for (record in visibleLogs) {
                            Column {
                                Text(
                                    "${formatHms(record.time)} [${record.level}] ${record.tag}",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontFamily = FontFamily.Monospace,
                                    color = terminalColor(record.level),
                                )
                                Text(record.message, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace, color = Color(0xFFE2E8F0))
                            }
                        }
                    }
                }
            }
        }
    }

    // ---- Main Preferences List ----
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
        item(key = "settings-title") {
            PageLargeTitle("偏好设置")
        }

        // Top Liquid Glass Pro Pass Card
        item(key = "settings-pro-pass") {
            val codeTail = licenseState.deviceCode.takeLast(6).ifBlank { "------" }
            LiquidGlassCard(
                radius = 26.dp,
                contentPadding = 18.dp,
                onClick = { activeSheet = SettingsSheetTarget.ACTIVATION },
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                if (licenseState.isPro) "FreezerX Pro 通行证" else "FreezerX 授权中心",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = palette.content,
                            )
                            Surface(
                                shape = CircleShape,
                                color = (if (licenseState.isPro) palette.success else palette.accent).copy(alpha = 0.16f),
                            ) {
                                Text(
                                    licenseState.displayStatus,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (licenseState.isPro) palette.success else palette.accent,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                )
                            }
                        }
                        Spacer(Modifier.height(4.dp))
                        Text(
                            if (licenseState.isPro) {
                                "硬件级绑定 · 设备尾号 $codeTail · 刷机自动恢复"
                            } else {
                                "设备尾号 $codeTail · 点此激活 Pro、查看订单或刷机恢复"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.secondaryContent,
                        )
                    }
                    Icon(Icons.Rounded.ChevronRight, null, tint = palette.accent, modifier = Modifier.size(20.dp))
                }
            }
        }

        // Group 1: Freezing Strategy
        item(key = "settings-strategy") {
            val wxOn = RootFreezerController.PKG_WECHAT in socialPushPackages
            val qqOn = RootFreezerController.PKG_QQ in socialPushPackages
            val socialSub = when {
                wxOn && qqOn -> "微信已开 · QQ 已开"
                wxOn -> "微信已开 · QQ 未开"
                qqOn -> "微信未开 · QQ 已开"
                else -> "均未开启 · 保留消息推送同时压制后台"
            }
            SettingsGlassSection(title = "冻结策略") {
                SettingsNavLine(
                    icon = Icons.Rounded.Bolt,
                    title = "一键省电方案",
                    subtitle = "${activePreset?.label ?: "自定义微调"} · 切后台 ${formatDelaySec(global.backgroundDelayMs)} / 熄屏 ${formatDelaySec(global.screenOffDelayMs)}",
                    showDivider = true,
                    onClick = { activeSheet = SettingsSheetTarget.POWER_PRESET },
                )
                SettingsNavLine(
                    icon = Icons.Rounded.ChatBubbleOutline,
                    title = "微信 / QQ 保通知专项",
                    subtitle = if (licenseState.hasProAccess) socialSub else "Pro 功能 · 保留推送通道同时冻结小程序与冗余进程",
                    showDivider = true,
                    onClick = { activeSheet = SettingsSheetTarget.SOCIAL_PUSH },
                )
                SettingsNavLine(
                    icon = Icons.Rounded.Bolt,
                    title = "游戏专注模式（自动加压）",
                    subtitle = when {
                        !licenseState.hasProAccess -> "Pro 功能（7 天试用可用）· 进游戏一键压制后台 + 性能悬浮条"
                        gameFocusEnabled -> if (gameFocusPackages.isEmpty()) "已开启 · 自动识别游戏并联动性能悬浮条" else "已开启 · 已指定 ${gameFocusPackages.size} 款游戏"
                        else -> "未开启 · 进游戏瞬间冻结其余后台释放内存"
                    },
                    badge = if (gameFocusActive && licenseState.hasProAccess) "加压中" else "Pro",
                    badgeColor = if (gameFocusActive && licenseState.hasProAccess) palette.success else palette.accent,
                    showDivider = true,
                    onClick = { activeSheet = SettingsSheetTarget.GAME_FOCUS },
                )
                SettingsNavLine(
                    icon = Icons.Rounded.Tune,
                    title = "高级微调",
                    subtitle = if (licenseState.hasProAccess) {
                        "切后台 ${formatDelaySec(global.backgroundDelayMs)} · 熄屏 ${formatDelaySec(global.screenOffDelayMs)} · 回冻 ${formatDelaySec(global.tempThawMs)}"
                    } else {
                        "Pro 功能 · 自定义冻结与回冻延迟（点击前往激活）"
                    },
                    showDivider = true,
                    onClick = {
                        activeSheet = if (licenseState.hasProAccess) {
                            SettingsSheetTarget.ADVANCED_TUNING
                        } else {
                            SettingsSheetTarget.ACTIVATION
                        }
                    },
                )
                SettingsNavLine(
                    icon = Icons.Rounded.Security,
                    title = "场景联动与安全保护",
                    subtitle = "互拉拦截、ZRAM 冷页回写、双开同步、高温/流量联动",
                    showDivider = false,
                    onClick = { activeSheet = SettingsSheetTarget.SCENE_SAFETY },
                )
            }
        }

        // Group 2: Daemon & Monitoring
        item(key = "settings-guard") {
            SettingsGlassSection(title = "守护与监控") {
                SettingsNavLine(
                    icon = Icons.Rounded.Shield,
                    title = "开机自启与防掉模块",
                    subtitle = if (helperInstalled) "已安装 · 看门狗防掉与卸载清理" else "APK 已内置 v${RootFreezerController.BUNDLED_HELPER_VERSION_NAME} · 一键刷入",
                    badge = if (helperInstalled) "已就绪" else "推荐",
                    badgeColor = if (helperInstalled) palette.success else palette.accent,
                    showDivider = true,
                    onClick = { activeSheet = SettingsSheetTarget.HELPER_MODULE },
                )
                SettingsNavLine(
                    icon = Icons.Rounded.VerifiedUser,
                    title = "一键墓碑体检与诊断",
                    subtitle = "检测 Root、eBPF、cgroup v2、白名单与守护响应延迟",
                    showDivider = true,
                    onClick = { activeSheet = SettingsSheetTarget.DIAGNOSTICS },
                )
                SettingsNavLine(
                    icon = Icons.Rounded.NotificationsActive,
                    title = "通知栏与微胶囊监控",
                    subtitle = "常驻功耗通知、微胶囊与游戏性能条、息屏告警、双电芯校准",
                    showDivider = true,
                    onClick = { activeSheet = SettingsSheetTarget.MONITORING },
                )
                SettingsNavLine(
                    icon = Icons.Rounded.Security,
                    title = "权限管理中心",
                    subtitle = "Root、应用列表、通知与悬浮窗状态",
                    showDivider = false,
                    onClick = { activeSheet = SettingsSheetTarget.PERMISSIONS },
                )
            }
        }

        // Group 3: Appearance & Data
        item(key = "settings-appearance-data") {
            SettingsGlassSection(title = "外观与数据") {
                SettingsNavLine(
                    icon = Icons.Rounded.Palette,
                    title = "外观与背景主题",
                    subtitle = "${appearanceMode.label} · ${wallpaperPreset.label}",
                    showDivider = true,
                    onClick = { activeSheet = SettingsSheetTarget.APPEARANCE },
                )
                SettingsNavLine(
                    icon = Icons.Rounded.Backup,
                    title = "配置备份与恢复",
                    subtitle = "Pro 每日自动云备份（3 日快照）· 本地 JSON 免费",
                    showDivider = true,
                    onClick = { activeSheet = SettingsSheetTarget.BACKUP_RESTORE },
                )
                SettingsNavLine(
                    icon = Icons.Rounded.Terminal,
                    title = "实时运行日志",
                    subtitle = "查看守护进程、eBPF 唤醒与冻结流水",
                    showDivider = false,
                    onClick = { activeSheet = SettingsSheetTarget.RUNTIME_LOGS },
                )
            }
        }

        // Group 4: Guide & About (Pro activation is already promoted to the top Pass card)
        item(key = "settings-about") {
            SettingsGlassSection(title = "指南与关于") {
                SettingsNavLine(
                    icon = Icons.Rounded.AutoStories,
                    title = "新手使用教程",
                    subtitle = "省电方案、游戏专注、体检诊断与 2.3 新功能说明",
                    showDivider = true,
                    onClick = { activeSheet = SettingsSheetTarget.TUTORIAL },
                )
                SettingsNavLine(
                    icon = Icons.Rounded.Info,
                    title = "关于 FreezerX 与更新内容",
                    subtitle = "v$APP_VERSION · 更新内容 · 检查更新 · 致谢",
                    showDivider = true,
                    onClick = { activeSheet = SettingsSheetTarget.ABOUT },
                )
                SettingsNavLine(
                    icon = Icons.Rounded.Description,
                    title = "版权与免责声明",
                    subtitle = "原创著作权保护与 Root 使用安全说明",
                    showDivider = false,
                    onClick = { activeSheet = SettingsSheetTarget.LEGAL },
                )
            }
        }
    }
}

@Composable
private fun SettingsGlassSection(
    title: String,
    content: @Composable () -> Unit,
) {
    val palette = LocalFreezerPalette.current
    Column {
        Text(
            text = title,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            color = palette.secondaryContent,
            modifier = Modifier.padding(start = 12.dp, bottom = 6.dp),
        )
        LiquidGlassCard(radius = 28.dp, contentPadding = 6.dp) {
            content()
        }
    }
}

@Composable
private fun SettingsNavLine(
    icon: ImageVector,
    title: String,
    subtitle: String,
    badge: String? = null,
    badgeColor: Color = LocalFreezerPalette.current.accent,
    showDivider: Boolean,
    onClick: () -> Unit,
) {
    val palette = LocalFreezerPalette.current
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
                    .clip(ContinuousRoundedRectangle(10.dp)),
                contentAlignment = Alignment.Center,
            ) {
                Surface(
                    shape = ContinuousRoundedRectangle(10.dp),
                    color = palette.accent.copy(alpha = 0.14f),
                    modifier = Modifier.fillMaxSize(),
                ) {}
                Icon(icon, null, tint = palette.accent, modifier = Modifier.size(19.dp))
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium, color = palette.content)
                Spacer(Modifier.height(1.dp))
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = palette.secondaryContent)
            }
            if (badge != null) {
                Spacer(Modifier.width(8.dp))
                Surface(shape = CircleShape, color = badgeColor.copy(alpha = 0.16f)) {
                    Text(
                        badge,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = badgeColor,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                    )
                }
            }
            Spacer(Modifier.width(6.dp))
            Icon(Icons.Rounded.ChevronRight, null, tint = palette.secondaryContent, modifier = Modifier.size(18.dp))
        }
        if (showDivider) {
            HorizontalDivider(
                color = palette.separator,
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

private fun formatDelaySec(ms: Long): String =
    if (ms % 1000L == 0L) "${ms / 1000L}s" else String.format(Locale.US, "%.1fs", ms / 1000.0)

@Composable
private fun DelaySlider(
    title: String,
    valueMs: Long,
    minMs: Long,
    maxMs: Long,
    stepMs: Long,
    defaultMs: Long,
    onChange: (Long) -> Unit,
) {
    val palette = LocalFreezerPalette.current
    val view = androidx.compose.ui.platform.LocalView.current
    val clamped = valueMs.coerceIn(minMs, maxMs)
    var draftMs by remember(valueMs) { mutableLongStateOf(clamped) }
    val stepsCount = (((maxMs - minMs) / stepMs) - 1L).toInt().coerceAtLeast(0)
    val isDefault = draftMs == defaultMs
    val labelText = buildString {
        if (draftMs % 1000L == 0L) append("${draftMs / 1000L} 秒")
        else append(String.format(Locale.US, "%.1f 秒", draftMs / 1000.0))
        if (isDefault) append("（默认）")
    }
    Column(Modifier.padding(vertical = 4.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = palette.content, modifier = Modifier.weight(1f))
            Surface(
                shape = CircleShape,
                color = if (isDefault) palette.success.copy(alpha = 0.16f) else palette.accent.copy(alpha = 0.16f),
            ) {
                Text(
                    labelText,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (isDefault) palette.success else palette.accent,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp),
                )
            }
        }
        Slider(
            value = draftMs.toFloat(),
            onValueChange = { raw ->
                val snapped = (Math.round((raw - minMs) / stepMs.toDouble()) * stepMs + minMs).coerceIn(minMs, maxMs)
                if (snapped != draftMs) {
                    if (snapped == defaultMs) {
                        view.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
                    }
                    draftMs = snapped
                }
            },
            onValueChangeFinished = { onChange(draftMs) },
            valueRange = minMs.toFloat()..maxMs.toFloat(),
            steps = stepsCount,
            colors = SliderDefaults.colors(
                thumbColor = if (isDefault) palette.success else palette.accent,
                activeTrackColor = if (isDefault) palette.success else palette.accent,
            ),
        )
    }
}

private val TIME_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss")
private fun formatHms(epochMs: Long): String =
    Instant.ofEpochMilli(epochMs).atZone(ZoneId.systemDefault()).format(TIME_FORMATTER)
