package dev.freezerx.app.ui

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.kyant.capsule.ContinuousRoundedRectangle
import dev.freezerx.app.R
import dev.freezerx.app.license.LicenseManager
import dev.freezerx.app.license.LicenseState
import dev.freezerx.app.root.RootFreezerController
import dev.freezerx.common.config.GlobalPreset
import io.github.neoruaa.glasmio.core.GlasmioTheme
import io.github.neoruaa.glasmio.core.IosTypography
import io.github.neoruaa.glasmio.glass.GlassEmphasis
import io.github.neoruaa.glasmio.glass.GlasmioBackdropHost
import io.github.neoruaa.glasmio.glass.NavigationGlassMaterial
import io.github.neoruaa.glasmio.icons.SfIcon
import io.github.neoruaa.glasmio.scaffold.rememberGlasmioHeaderScrollEdge
import io.github.neoruaa.glasmio.ui.GlasmioBottomSheet
import io.github.neoruaa.glasmio.ui.GlasmioButton
import io.github.neoruaa.glasmio.ui.GlasmioButtonSize
import io.github.neoruaa.glasmio.ui.GlasmioGroupedList
import io.github.neoruaa.glasmio.ui.GlasmioSheetCardList
import io.github.neoruaa.glasmio.ui.GlasmioSheetToolbarButton
import io.github.neoruaa.glasmio.ui.GlasmioSheetTopToolbar
import io.github.neoruaa.glasmio.ui.GlasmioTextField
import io.github.neoruaa.glasmio.ui.LocalGlasmioSheetContentPadding
import io.github.neoruaa.glasmio.ui.rememberGlasmioSheetState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

const val AUTHOR_NAME = "yunyu614 (liancan)"
const val AUTHOR_QQ = "13928487"
const val GITHUB_URL = "https://github.com/yunyu614/FreezerX"
const val AFDIAN_URL = "https://afdian.com/a/liancan"
const val GLASMIO_URL = "https://github.com/NEORUAA/Glasmio"
const val APP_VERSION = "1.0.3"

const val COPYRIGHT_TEXT =
    "Copyright © 2026 $AUTHOR_NAME. All Rights Reserved.\n" +
        "FreezerX 全部源代码、交互设计、图标资源与内置 eBPF 守护进程均为作者原创作品，受著作权法保护。" +
        "未经作者书面许可，严禁反编译、二次打包、去除或绕过授权校验、冒充原作者发布或用于任何商业倒卖；" +
        "请仅通过作者官方渠道获取与个人合法使用。"

const val DISCLAIMER_TEXT =
    "FreezerX 是一款基于 Linux cgroup v2 与原生 eBPF 的后台托管与功耗监测工具。\n\n" +
        "【版权声明】\n$COPYRIGHT_TEXT\n\n" +
        "【免责声明】\n" +
        "1. 本软件需要 Root 权限运行底层守护进程，不会修改系统分区文件，卸载软件并重启设备即可完全恢复系统原状。\n" +
        "2. 核心系统组件与高优先级进程已在底层硬编码保护，但不同 ROM 与内核存在差异，若出现应用消息延迟或异常，请将对应应用调整为「自由运行」或点击「一键全部解冻」。\n" +
        "3. 本软件仅在本地采集功耗与进程状态，不上传任何个人隐私数据。使用本软件即表示您已阅读并同意以上版权与免责声明，并自行承担 Root 操作的潜在风险。"

object OnboardingPrefs {
    private const val PREF = "freezerx_onboarding"
    private const val KEY_DONE = "completed_v2"

    fun isCompleted(context: Context): Boolean =
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE).getBoolean(KEY_DONE, false)

    fun markCompleted(context: Context) {
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().putBoolean(KEY_DONE, true).apply()
    }
}

/**
 * First-launch 3-step onboarding wizard with Glasmio wallpaper backdrop & Liquid Glass cards.
 */
@Composable
fun OnboardingFlow(
    rootController: RootFreezerController,
    onSelectPreset: (GlobalPreset) -> Unit,
    onFinish: () -> Unit,
) {
    val colors = GlasmioTheme.colors
    val dark = LocalFreezerDark.current
    val wallpaper = LocalFreezerWallpaper.current
    val context = LocalContext.current
    var step by rememberSaveable { mutableStateOf(0) }
    var agreed by rememberSaveable { mutableStateOf(false) }
    var selectedPreset by rememberSaveable { mutableStateOf(GlobalPreset.BALANCED) }
    var wechatSpecial by rememberSaveable { mutableStateOf(true) }
    var qqSpecial by rememberSaveable { mutableStateOf(true) }
    val hasRoot by rootController.hasRootFlow.collectAsStateWithLifecycle()
    var notifyGranted by remember {
        mutableStateOf(
            Build.VERSION.SDK_INT < 33 ||
                context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED,
        )
    }
    var overlayOk by remember { mutableStateOf(Settings.canDrawOverlays(context)) }
    var appListChecked by remember {
        mutableStateOf(runCatching { context.packageManager.getInstalledApplications(0).size > 5 }.getOrDefault(false))
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                notifyGranted = Build.VERSION.SDK_INT < 33 ||
                    context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
                overlayOk = Settings.canDrawOverlays(context)
                appListChecked = runCatching { context.packageManager.getInstalledApplications(0).size > 5 }.getOrDefault(false)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val reqNotify = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        notifyGranted = granted
    }

    GlasmioBackdropHost(
        modifier = Modifier.fillMaxSize(),
        sampledContentClipped = true,
        sampledContent = { source ->
            FreezerWallpaperCanvas(
                preset = wallpaper,
                dark = dark,
                modifier = Modifier
                    .fillMaxSize()
                    .drawWithContent {
                        if (drawContext.graphicsLayer === source.graphicsLayer) drawContent()
                    }
                    .graphicsLayer(),
            )
        },
        overlayContent = { source ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .drawWithContent {
                        drawLayer(source.graphicsLayer)
                        drawContent()
                    },
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .statusBarsPadding()
                        .navigationBarsPadding()
                        .padding(20.dp),
                ) {
                    Text("欢迎使用 FreezerX", style = IosTypography.largeTitle, fontWeight = FontWeight.Bold, color = colors.content)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "第 ${step + 1} / 3 步 · ${when (step) { 0 -> "免责声明与安全须知"; 1 -> "一站式权限授权"; else -> "快速初始化" }}",
                        style = IosTypography.subheadline,
                        color = colors.secondaryContent,
                    )
                    Spacer(Modifier.height(16.dp))

                    AnimatedContent(targetState = step, modifier = Modifier.weight(1f), label = "onboardingStep") { current ->
                        when (current) {
                            0 -> Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                LiquidGlassCard(radius = 26.dp, contentPadding = 18.dp, material = NavigationGlassMaterial.RegularMedium) {
                                    Text("免责声明", style = IosTypography.headline, fontWeight = FontWeight.SemiBold, color = colors.content)
                                    Spacer(Modifier.height(10.dp))
                                    Text(DISCLAIMER_TEXT, style = IosTypography.subheadline, color = colors.secondaryContent)
                                }
                                LiquidGlassCard(radius = 20.dp, contentPadding = 12.dp, material = NavigationGlassMaterial.RegularSmall, onClick = { agreed = !agreed }) {
                                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                                        Checkbox(checked = agreed, onCheckedChange = { agreed = it })
                                        Spacer(Modifier.width(6.dp))
                                        Text("我已阅读并同意上述免责声明", style = IosTypography.subheadline, fontWeight = FontWeight.Medium, color = colors.content)
                                    }
                                }
                            }

                            1 -> Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                PermissionSetupCard(
                                    title = "Root 权限（必选）",
                                    subtitle = "用于运行独立 eBPF 守护进程、冻结后台应用与读取底层电池健康",
                                    status = if (hasRoot) "已就绪" else "待授权",
                                    done = hasRoot,
                                    actionLabel = "请求 Root",
                                    onAction = { rootController.requestRootAndStart() },
                                )
                                PermissionSetupCard(
                                    title = "读取应用列表（必选）",
                                    subtitle = "用于识别已安装的第三方应用与图标（提前授权，进主页不再弹窗）",
                                    status = if (appListChecked) "已授权" else "待授权",
                                    done = appListChecked,
                                    actionLabel = "授予应用列表权限",
                                    onAction = {
                                        val count = runCatching { context.packageManager.getInstalledApplications(0).size }.getOrDefault(0)
                                        appListChecked = count > 5
                                    },
                                )
                                PermissionSetupCard(
                                    title = "通知权限（推荐）",
                                    subtitle = "用于通知栏实时功耗监控与息屏异常耗电告警",
                                    status = if (notifyGranted) "已授权" else "未授权",
                                    done = notifyGranted,
                                    actionLabel = "授予通知权限",
                                    onAction = {
                                        if (Build.VERSION.SDK_INT >= 33) reqNotify.launch(Manifest.permission.POST_NOTIFICATIONS)
                                    },
                                )
                                PermissionSetupCard(
                                    title = "悬浮窗权限（可选）",
                                    subtitle = "用于在前摄镜头上方显示超小磨砂功耗微胶囊",
                                    status = if (overlayOk) "已授权" else "可选",
                                    done = overlayOk,
                                    actionLabel = "前往开启",
                                    onAction = {
                                        runCatching {
                                            context.startActivity(
                                                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}"))
                                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                                            )
                                        }
                                    },
                                )
                            }

                            else -> Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                LiquidGlassCard(radius = 26.dp, contentPadding = 18.dp, material = NavigationGlassMaterial.RegularMedium) {
                                    Text("选择默认省电方案", style = IosTypography.headline, fontWeight = FontWeight.SemiBold, color = colors.content)
                                    Spacer(Modifier.height(10.dp))
                                    LiquidSegmentedControl(
                                        items = GlobalPreset.entries,
                                        selected = selectedPreset,
                                        labelOf = { it.label },
                                        onSelect = { selectedPreset = it },
                                    )
                                    Spacer(Modifier.height(8.dp))
                                    Text(selectedPreset.subtitle, style = IosTypography.footnote, color = colors.secondaryContent)
                                }

                                LiquidGlassCard(radius = 26.dp, contentPadding = 18.dp, material = NavigationGlassMaterial.RegularMedium) {
                                    GlassSwitchLine(
                                        title = "微信保通知专项",
                                        subtitle = "仅放行 :push 推送进程，退后台冻结小程序",
                                        checked = wechatSpecial,
                                        onCheckedChange = { wechatSpecial = it },
                                    )
                                    HorizontalDivider(color = colors.separator, modifier = Modifier.padding(vertical = 10.dp))
                                    GlassSwitchLine(
                                        title = "QQ 保通知专项",
                                        subtitle = "仅放行 :MSF 通道，退后台冻结冗余子进程",
                                        checked = qqSpecial,
                                        onCheckedChange = { qqSpecial = it },
                                    )
                                }

                                var helperDone by remember { mutableStateOf(false) }
                                var helperBusy by remember { mutableStateOf(false) }
                                var helperMsg by remember { mutableStateOf<String?>(null) }
                                val obScope = rememberCoroutineScope()
                                LiquidGlassCard(radius = 26.dp, contentPadding = 18.dp, material = NavigationGlassMaterial.RegularMedium) {
                                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                                        Text("开机自启与防掉辅助模块（推荐）", style = IosTypography.headline, fontWeight = FontWeight.SemiBold, color = colors.content, modifier = Modifier.weight(1f))
                                        Text(
                                            if (helperDone) "已安装" else "已内置",
                                            style = IosTypography.caption1,
                                            color = if (helperDone) Color(0xFF10B981) else colors.accent,
                                            fontWeight = FontWeight.SemiBold,
                                        )
                                    }
                                    Spacer(Modifier.height(4.dp))
                                    Text(
                                        "APK 已内置开机自启模块，点此一键刷入 KernelSU / APatch / Magisk，防止划掉后台后功耗记录与微胶囊停止。",
                                        style = IosTypography.footnote,
                                        color = colors.secondaryContent,
                                    )
                                    Spacer(Modifier.height(10.dp))
                                    GlasmioButton(
                                        enabled = !helperBusy && !helperDone,
                                        emphasis = GlassEmphasis.Prominent,
                                        size = GlasmioButtonSize.Medium,
                                        onClick = {
                                            helperBusy = true
                                            obScope.launch {
                                                val res = withContext(Dispatchers.IO) {
                                                    rootController.installBundledHelperModule()
                                                }
                                                res.onSuccess {
                                                    helperDone = true
                                                    helperMsg = it
                                                }.onFailure {
                                                    helperMsg = it.message ?: "请先授予 Root 权限"
                                                }
                                                helperBusy = false
                                            }
                                        },
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        Text(
                                            when {
                                                helperBusy -> "正在刷入内置模块…"
                                                helperDone -> "已安装（重启生效）"
                                                else -> "一键安装内置辅助模块"
                                            },
                                        )
                                    }
                                    helperMsg?.let {
                                        Spacer(Modifier.height(6.dp))
                                        Text(it, style = IosTypography.footnote, color = colors.accent)
                                    }
                                }
                            }
                        }
                    }

                    Spacer(Modifier.height(12.dp))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        if (step > 0) {
                            GlasmioButton(
                                onClick = { step-- },
                                size = GlasmioButtonSize.Large,
                                modifier = Modifier.weight(1f),
                            ) { Text("上一步") }
                        }
                        GlasmioButton(
                            enabled = step != 0 || agreed,
                            emphasis = GlassEmphasis.Prominent,
                            size = GlasmioButtonSize.Large,
                            onClick = {
                                if (step < 2) {
                                    step++
                                } else {
                                    onSelectPreset(selectedPreset)
                                    rootController.setSocialPushMode(RootFreezerController.PKG_WECHAT, wechatSpecial)
                                    rootController.setSocialPushMode(RootFreezerController.PKG_QQ, qqSpecial)
                                    OnboardingPrefs.markCompleted(context)
                                    rootController.startAsync()
                                    onFinish()
                                }
                            },
                            modifier = Modifier.weight(1.4f),
                        ) {
                            Text(if (step < 2) "下一步" else "进入 FreezerX")
                        }
                    }
                }
            }
        },
    )
}

@Composable
private fun PermissionSetupCard(
    title: String,
    subtitle: String,
    status: String,
    done: Boolean,
    actionLabel: String,
    onAction: () -> Unit,
) {
    val colors = GlasmioTheme.colors
    LiquidGlassCard(radius = 22.dp, contentPadding = 16.dp, material = NavigationGlassMaterial.RegularSmall) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Text(title, style = IosTypography.headline, fontWeight = FontWeight.SemiBold, color = colors.content, modifier = Modifier.weight(1f))
            Text(
                status,
                style = IosTypography.caption1,
                color = if (done) Color(0xFF10B981) else colors.accent,
                fontWeight = FontWeight.SemiBold,
            )
        }
        Spacer(Modifier.height(4.dp))
        Text(subtitle, style = IosTypography.footnote, color = colors.secondaryContent)
        if (!done) {
            Spacer(Modifier.height(10.dp))
            GlasmioButton(onClick = onAction, size = GlasmioButtonSize.Small) {
                Text(actionLabel)
            }
        }
    }
}

/** Shared native Glasmio Bottom Sheet scaffold with blur top toolbar & close button. */
@Composable
internal fun FreezerGlasmioSheet(
    visible: Boolean,
    title: String,
    onDismiss: () -> Unit,
    content: LazyListScope.() -> Unit,
) {
    val listState = rememberLazyListState()
    val edge = rememberGlasmioHeaderScrollEdge(listState)
    GlasmioBottomSheet(
        visible = visible,
        skipPartiallyExpanded = true,
        sheetState = rememberGlasmioSheetState(skipPartiallyExpanded = true),
        onDismissRequest = onDismiss,
        title = title,
        topBarBlurProgress = edge,
        topBar = {
            GlasmioSheetTopToolbar(
                title = title,
                actions = {
                    GlasmioSheetToolbarButton(onClick = onDismiss) {
                        SfIcon("xmark", "关闭")
                    }
                },
            )
        },
    ) {
        val sheetPadding = LocalGlasmioSheetContentPadding.current
        CompositionLocalProvider(LocalInsideSheet provides true) {
            GlasmioSheetCardList(
                modifier = Modifier.fillMaxWidth().weight(1f),
                state = listState,
                contentPadding = PaddingValues(
                    start = 16.dp,
                    end = 16.dp,
                    top = sheetPadding.calculateTopPadding() + 8.dp,
                    bottom = sheetPadding.calculateBottomPadding() + 24.dp,
                ),
                content = content,
            )
        }
    }
}

/** Dedicated Permissions Management Sheet powered by GlasmioBottomSheet. */
@Composable
fun PermissionsSheet(visible: Boolean, rootController: RootFreezerController, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val hasRoot by rootController.hasRootFlow.collectAsStateWithLifecycle()
    var notifyOk by remember {
        mutableStateOf(
            Build.VERSION.SDK_INT < 33 ||
                context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED,
        )
    }
    var overlayOk by remember { mutableStateOf(Settings.canDrawOverlays(context)) }
    var appListCount by remember {
        mutableIntStateOf(runCatching { context.packageManager.getInstalledApplications(0).size }.getOrDefault(0))
    }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                notifyOk = Build.VERSION.SDK_INT < 33 ||
                    context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
                overlayOk = Settings.canDrawOverlays(context)
                appListCount = runCatching { context.packageManager.getInstalledApplications(0).size }.getOrDefault(0)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val reqNotify = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { notifyOk = it }

    FreezerGlasmioSheet(visible = visible, title = "权限管理中心", onDismiss = onDismiss) {
        item {
            PermissionSetupCard(
                title = "Root 权限",
                subtitle = "驱动独立 eBPF 守护进程与 cgroup v2 冻结",
                status = if (hasRoot) "已授权" else "未授权",
                done = hasRoot,
                actionLabel = "重新请求 Root",
                onAction = { rootController.requestRootAndStart() },
            )
        }
        item {
            PermissionSetupCard(
                title = "读取应用列表",
                subtitle = "当前可见应用数：$appListCount（若数量异常偏少请前往系统应用权限放行）",
                status = if (appListCount > 5) "正常" else "受限",
                done = appListCount > 5,
                actionLabel = "前往应用权限设置",
                onAction = {
                    runCatching {
                        context.startActivity(
                            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                        )
                    }
                },
            )
        }
        item {
            PermissionSetupCard(
                title = "通知权限",
                subtitle = "常驻通知栏监控与息屏异常耗电告警",
                status = if (notifyOk) "已授权" else "未授权",
                done = notifyOk,
                actionLabel = "授予通知权限",
                onAction = { if (Build.VERSION.SDK_INT >= 33) reqNotify.launch(Manifest.permission.POST_NOTIFICATIONS) },
            )
        }
        item {
            PermissionSetupCard(
                title = "悬浮窗权限",
                subtitle = "镜头上方极简磨砂微胶囊",
                status = if (overlayOk) "已授权" else "未授权",
                done = overlayOk,
                actionLabel = "前往开启",
                onAction = {
                    runCatching {
                        context.startActivity(
                            Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}"))
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                        )
                    }
                },
            )
        }
    }
}

/** Comprehensive Tutorial Sheet powered by GlasmioBottomSheet. */
@Composable
fun TutorialBottomSheet(visible: Boolean, onDismiss: () -> Unit) {
    val colors = GlasmioTheme.colors
    FreezerGlasmioSheet(visible = visible, title = "新手使用教程", onDismiss = onDismiss) {
        item {
            Text(
                "3 分钟看懂 FreezerX 的一键方案、4 种应用托管策略与核心特色功能",
                style = IosTypography.footnote,
                color = colors.secondaryContent,
            )
        }
        item {
            TutorialSection(
                "一、三个「一键省电方案」怎么选？",
                "• 均衡省电（推荐日常）：切后台 3 秒冻结、息屏 1 秒加速、临时唤醒后 3 秒回冻。流畅与续航最平衡。\n" +
                    "• 极致续航（重度省电）：切后台 1 秒立即冻结、息屏 1 秒、唤醒后 2 秒回冻。适合追求极限待机与低发热。\n" +
                    "• 消息优先（稳收通知）：切后台 8 秒、息屏 3 秒、唤醒后 6 秒回冻。适合频繁切换多任务或担心通知延迟的场景。",
            )
        }
        item {
            LiquidGlassCard(radius = 22.dp, contentPadding = 16.dp, material = NavigationGlassMaterial.RegularMedium) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("二、四个「应用托管策略」区别", style = IosTypography.headline, fontWeight = FontWeight.Bold, color = colors.content)
                    StrategyExplainRow("自由运行", Color(0xFF10B981), "完全不管控、永不冻结。适合代理/VPN、输入法、无障碍插件、闹钟与极关键通讯软件。")
                    StrategyExplainRow("智能托管", Color(0xFF0A84FF), "默认推荐。退后台自动冻结，但正在听歌、导航、下载或有前台服务时会自动豁免不打断。")
                    StrategyExplainRow("强力省电", Color(0xFFF59E0B), "退后台无视音频与常驻通知直接快速冻结，仅保留推送与前台点开。适合电商、短视频、资讯、游戏等后台大户。")
                    StrategyExplainRow("严格隔离", Color(0xFFFF453A), "彻底锁死，拦截后台自启与非同步唤醒，只有手动点开才运行。适合清理工具、检测软件、极少使用的工具应用。")
                }
            }
        }
        item {
            TutorialSection(
                "三、微信 / QQ 保通知专项",
                "在中枢页一键开启后，底层守护进程仅放行微信 :push 与 QQ :MSF 消息推送进程，退后台自动冻结小程序（:appbrand）、浏览器核（:tools）与冗余子进程，实现「收消息不漏 + 后台零偷跑」。",
            )
        }
        item {
            TutorialSection(
                "四、内置开机自启辅助模块",
                "无需再去网盘或外部下载 zip！在偏好设置点击「开机自启与防掉模块」，会自动适配 KernelSU / Magisk / APatch 刷入；重启后即可实现开机自动拉起守护进程，且划掉后台卡片后 2–4 秒自动恢复通知栏与微胶囊。",
            )
        }
        item {
            TutorialSection(
                "五、如何确认压制真的生效 & 功耗说明",
                "• 中枢页「已冻结」大于 0、托管页「运行中」标签变为「已冻结」，即代表进程已被内核 cgroup v2 真正暂停调度。\n" +
                    "• 能效页「唤醒榜」有数字说明原生 eBPF 正在内核态拦截同步 Binder 并毫秒解冻。\n" +
                    "• 充电时电池处于净充入状态，耗电榜会自动隐藏 0W 充电记录并回退显示今日真实放电排行。\n" +
                    "• 双电芯快充机型（小米/OPPO/vivo 等）若亮屏功耗显示偏小一半，请在「偏好 → 通知栏与微胶囊监控」开启「双电芯校准 ×2」。",
            )
        }
    }
}

@Composable
private fun StrategyExplainRow(badge: String, color: Color, desc: String) {
    val colors = GlasmioTheme.colors
    Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Surface(
            shape = ContinuousRoundedRectangle(8.dp),
            color = color.copy(alpha = 0.16f),
            contentColor = color,
        ) {
            Text(
                badge,
                style = IosTypography.caption1,
                fontWeight = FontWeight.Bold,
                color = color,
                modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
            )
        }
        Text(
            desc,
            style = IosTypography.subheadline,
            lineHeight = 21.sp,
            color = colors.secondaryContent,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun TutorialSection(title: String, body: String) {
    val colors = GlasmioTheme.colors
    LiquidGlassCard(radius = 22.dp, contentPadding = 16.dp, material = NavigationGlassMaterial.RegularMedium) {
        Text(title, style = IosTypography.headline, fontWeight = FontWeight.Bold, color = colors.content)
        Spacer(Modifier.height(6.dp))
        Text(
            body,
            style = IosTypography.subheadline,
            lineHeight = 21.sp,
            color = colors.secondaryContent,
        )
    }
}

/** Activation & Pro License Sheet powered by GlasmioBottomSheet. */
@Composable
fun ActivationSheet(
    visible: Boolean,
    licenseState: LicenseState,
    licenseManager: LicenseManager,
    onDismiss: () -> Unit,
) {
    val colors = GlasmioTheme.colors
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var codeInput by rememberSaveable { mutableStateOf("") }
    var loading by remember { mutableStateOf(false) }
    var feedback by remember { mutableStateOf<String?>(null) }

    FreezerGlasmioSheet(visible = visible, title = "激活与 Pro 授权", onDismiss = onDismiss) {
        // Card 1: Clean Status & Device Code
        item {
            LiquidGlassCard(radius = 22.dp, contentPadding = 16.dp) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Text("当前授权", style = IosTypography.headline, fontWeight = FontWeight.SemiBold, color = colors.content, modifier = Modifier.weight(1f))
                    Text(
                        licenseState.displayStatus,
                        style = IosTypography.footnote,
                        color = if (licenseState.hasProAccess) Color(0xFF10B981) else Color(0xFFF59E0B),
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    if (licenseState.isPro) {
                        "已激活一机一码永久授权，全功能无限制使用。"
                    } else {
                        "新设备免费畅享 7 天全功能体验；7 天后微信/QQ专项、微胶囊悬浮窗、配置备份与高级微调需输入激活码解锁。"
                    },
                    style = IosTypography.footnote,
                    color = colors.secondaryContent,
                )
                HorizontalDivider(color = colors.separator, modifier = Modifier.padding(vertical = 12.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("本机设备码", style = IosTypography.caption1, color = colors.secondaryContent)
                        Text(
                            licenseState.deviceCode,
                            style = IosTypography.subheadline,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Medium,
                            color = colors.content,
                        )
                    }
                    GlasmioButton(
                        size = GlasmioButtonSize.Small,
                        onClick = {
                            val cm = context.getSystemService(ClipboardManager::class.java)
                            cm?.setPrimaryClip(ClipData.newPlainText("deviceCode", licenseState.deviceCode))
                            feedback = "设备码已复制"
                        },
                    ) { Text("复制") }
                }
            }
        }

        // Card 2: Activation Input & Actions
        item {
            LiquidGlassCard(radius = 22.dp, contentPadding = 16.dp) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    GlasmioTextField(
                        value = codeInput,
                        onValueChange = { codeInput = it },
                        placeholder = "输入激活码 FX-XXXX-XXXX-XXXX",
                    )
                    GlasmioButton(
                        enabled = codeInput.isNotBlank() && !loading,
                        emphasis = GlassEmphasis.Prominent,
                        size = GlasmioButtonSize.Large,
                        onClick = {
                            loading = true
                            scope.launch {
                                licenseManager.activateAuto(codeInput)
                                    .onSuccess { feedback = "激活成功：${it.tier}" }
                                    .onFailure { feedback = it.message ?: "激活失败" }
                                loading = false
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text(if (loading) "正在验证并绑定本机…" else "验证并激活") }
                    GlasmioButton(
                        size = GlasmioButtonSize.Medium,
                        onClick = {
                            runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(AFDIAN_URL))) }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("前往爱发电获取激活码") }
                    if (licenseState.isPro) {
                        GlasmioButton(
                            enabled = !loading,
                            destructive = true,
                            size = GlasmioButtonSize.Medium,
                            onClick = {
                                loading = true
                                scope.launch {
                                    licenseManager.unbindCurrentDevice()
                                        .onSuccess { feedback = it }
                                        .onFailure { feedback = it.message ?: "解绑失败" }
                                    loading = false
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text("自助解绑本机（30 天/次）") }
                    }
                    feedback?.let {
                        Text(it, style = IosTypography.footnote, color = colors.accent)
                    }
                }
            }
        }
    }
}

/** About & Open-Source Credits Sheet powered by GlasmioBottomSheet. */
@Composable
fun AboutSheet(visible: Boolean, onDismiss: () -> Unit) {
    val colors = GlasmioTheme.colors
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var checking by remember { mutableStateOf(false) }
    var checkMsg by remember { mutableStateOf<String?>(null) }
    var foundUpdate by remember { mutableStateOf<dev.freezerx.app.update.UpdateInfo?>(null) }
    var showQr by remember { mutableStateOf(false) }
    var qqCopied by remember { mutableStateOf(false) }

    FreezerGlasmioSheet(visible = visible, title = "关于 FreezerX", onDismiss = onDismiss) {
        item {
            LiquidGlassCard(radius = 24.dp, contentPadding = 18.dp, material = NavigationGlassMaterial.RegularMedium) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("版本：v$APP_VERSION", style = IosTypography.headline, fontWeight = FontWeight.SemiBold, color = colors.content)
                    Text("作者：$AUTHOR_NAME", style = IosTypography.subheadline, color = colors.content)
                    Text(
                        "GitHub：$GITHUB_URL",
                        style = IosTypography.subheadline,
                        color = colors.accent,
                        modifier = Modifier.clickable {
                            runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(GITHUB_URL))) }
                        },
                    )
                    Spacer(Modifier.height(4.dp))
                    GlasmioButton(
                        enabled = !checking,
                        emphasis = GlassEmphasis.Prominent,
                        size = GlasmioButtonSize.Medium,
                        onClick = {
                            checking = true
                            checkMsg = null
                            foundUpdate = null
                            scope.launch {
                                dev.freezerx.app.update.UpdateChecker.check(context, force = true)
                                    .onSuccess { upd ->
                                        if (upd == null) {
                                            checkMsg = "当前已是最新版本 (v$APP_VERSION)"
                                        } else {
                                            foundUpdate = upd
                                            checkMsg = "发现新版本 v${upd.versionName}：${upd.changelog}"
                                        }
                                    }
                                    .onFailure { err -> checkMsg = err.message ?: "检查更新失败" }
                                checking = false
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text(if (checking) "正在检查更新…" else "检查更新") }
                    checkMsg?.let { msg ->
                        Text(msg, style = IosTypography.footnote, color = colors.accent)
                    }
                    foundUpdate?.let { upd ->
                        GlasmioButton(
                            emphasis = GlassEmphasis.Prominent,
                            size = GlasmioButtonSize.Medium,
                            onClick = {
                                runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(upd.downloadUrl))) }
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text("前往下载 v${upd.versionName}") }
                    }
                }
            }
        }

        // Open-Source Acknowledgements / Credits
        item {
            LiquidGlassCard(radius = 24.dp, contentPadding = 18.dp, material = NavigationGlassMaterial.RegularMedium) {
                Text("开源致谢", style = IosTypography.title3, fontWeight = FontWeight.Bold, color = colors.content)
                Spacer(Modifier.height(4.dp))
                Text(
                    "FreezerX 的液态玻璃视觉与交互体验基于以下优秀开源项目构建，特此致谢：",
                    style = IosTypography.footnote,
                    color = colors.secondaryContent,
                )
                Spacer(Modifier.height(12.dp))
                CreditRow(
                    name = "Glasmio (NEORUAA)",
                    license = "Apache-2.0",
                    desc = "Jetpack Compose iOS 27 Liquid Glass 材质渲染、控件与动效框架",
                    url = GLASMIO_URL,
                )
                HorizontalDivider(color = colors.separator, modifier = Modifier.padding(vertical = 10.dp))
                CreditRow(
                    name = "Kyant Capsule & Shapes",
                    license = "Apache-2.0",
                    desc = "苹果连续曲率超椭圆圆角（ContinuousRoundedRectangle）",
                    url = "https://github.com/Kyant0/Capsule",
                )
                HorizontalDivider(color = colors.separator, modifier = Modifier.padding(vertical = 10.dp))
                CreditRow(
                    name = "SFCompose & AndroidX Compose",
                    license = "Apache-2.0",
                    desc = "SF Symbols 矢量符号渲染与 Jetpack Compose 现代声明式 UI 引擎",
                    url = "https://developer.android.com/jetpack/compose",
                )
            }
        }

        item {
            LiquidGlassCard(radius = 24.dp, contentPadding = 18.dp, material = NavigationGlassMaterial.RegularMedium) {
                Row(
                    modifier = Modifier.fillMaxWidth().clickable { showQr = !showQr },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("联系作者 · QQ $AUTHOR_QQ", style = IosTypography.headline, fontWeight = FontWeight.SemiBold, color = colors.content)
                        Text(
                            if (qqCopied) "已复制 QQ 号 $AUTHOR_QQ" else "点击展开二维码，或复制 QQ 反馈问题",
                            style = IosTypography.footnote,
                            color = if (qqCopied) Color(0xFF10B981) else colors.secondaryContent,
                        )
                    }
                    GlasmioButton(
                        size = GlasmioButtonSize.Small,
                        onClick = {
                            val cm = context.getSystemService(ClipboardManager::class.java)
                            cm?.setPrimaryClip(ClipData.newPlainText("author_qq", AUTHOR_QQ))
                            qqCopied = true
                        },
                    ) { Text("复制") }
                    Spacer(Modifier.width(8.dp))
                    SfIcon(
                        systemName = if (showQr) "chevron.up" else "qrcode",
                        contentDescription = "二维码",
                        size = 18.dp,
                        tint = colors.accent,
                    )
                }
                AnimatedVisibility(visible = showQr) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(top = 14.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Surface(
                            shape = ContinuousRoundedRectangle(18.dp),
                            color = Color.White,
                            border = BorderStroke(1.dp, colors.separator),
                        ) {
                            Image(
                                painter = painterResource(id = R.drawable.qq_contact_qr),
                                contentDescription = "作者 QQ 二维码",
                                contentScale = ContentScale.Fit,
                                modifier = Modifier.size(196.dp).padding(10.dp).clip(RoundedCornerShape(12.dp)),
                            )
                        }
                        Spacer(Modifier.height(8.dp))
                        Text(
                            "QQ 扫一扫添加作者（$AUTHOR_QQ）",
                            style = IosTypography.footnote,
                            color = colors.secondaryContent,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CreditRow(name: String, license: String, desc: String, url: String) {
    val colors = GlasmioTheme.colors
    val context = LocalContext.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) } },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(name, style = IosTypography.headline, fontWeight = FontWeight.SemiBold, color = colors.content)
                Text(license, style = IosTypography.caption1, color = colors.accent, fontWeight = FontWeight.Medium)
            }
            Spacer(Modifier.height(2.dp))
            Text(desc, style = IosTypography.footnote, color = colors.secondaryContent)
        }
        Spacer(Modifier.width(8.dp))
        SfIcon("arrow.up.right", null, size = 13.dp, tint = colors.accent)
    }
}

/** Copyright & Disclaimer Sheet powered by GlasmioBottomSheet. */
@Composable
fun LegalSheet(visible: Boolean, onDismiss: () -> Unit) {
    val colors = GlasmioTheme.colors
    FreezerGlasmioSheet(visible = visible, title = "版权与免责声明", onDismiss = onDismiss) {
        item {
            LiquidGlassCard(radius = 24.dp, contentPadding = 18.dp, material = NavigationGlassMaterial.RegularMedium) {
                Text("版权声明", style = IosTypography.headline, fontWeight = FontWeight.Bold, color = colors.content)
                Spacer(Modifier.height(6.dp))
                Text(COPYRIGHT_TEXT, style = IosTypography.subheadline, lineHeight = 21.sp, color = colors.secondaryContent)
            }
        }
        item {
            LiquidGlassCard(radius = 24.dp, contentPadding = 18.dp, material = NavigationGlassMaterial.RegularMedium) {
                Text("免责声明", style = IosTypography.headline, fontWeight = FontWeight.Bold, color = colors.content)
                Spacer(Modifier.height(6.dp))
                Text(
                    "1. 本软件需要 Root 权限运行底层守护进程，不会修改系统分区文件，卸载软件并重启设备即可完全恢复系统原状。\n\n" +
                        "2. 核心系统组件与高优先级进程已在底层硬编码保护，但不同 ROM 与内核存在差异，若出现应用消息延迟或异常，请将对应应用调整为「自由运行」或点击「一键全部解冻」。\n\n" +
                        "3. 本软件仅在本地采集功耗与进程状态，不上传任何个人隐私数据。使用本软件即表示您已阅读并同意以上条款并自行承担 Root 操作风险。",
                    style = IosTypography.subheadline,
                    lineHeight = 21.sp,
                    color = colors.secondaryContent,
                )
            }
        }
    }
}
