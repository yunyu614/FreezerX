package dev.freezerx.app.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.PowerManager
import android.provider.MediaStore
import android.provider.Settings
import android.widget.Toast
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
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.Security
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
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
import dev.freezerx.app.license.OrderStatusResult
import dev.freezerx.app.root.RootFreezerController
import dev.freezerx.common.config.GlobalPreset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

const val AUTHOR_NAME = "yunyu614 (liancan)"
const val AUTHOR_QQ = "13928487"
const val GITHUB_URL = "https://github.com/yunyu614/FreezerX"
const val AFDIAN_URL = "https://afdian.com/a/liancan"
const val BACKDROP_URL = "https://github.com/Kyant0/AndroidLiquidGlass"
val APP_VERSION: String = dev.freezerx.app.BuildConfig.VERSION_NAME

private val CURRENT_VERSION_CHANGELOG = """
v2.4.1-beta.1（二次审计修复测试版）更新内容：
• 修复严格隔离 AppOps 生命周期：移除 AOSP 不存在的 BOOT_COMPLETED，持久化受管 RUN_ANY_IN_BACKGROUND 列表至 /data/adb/freezerx/isolated_appops.txt，切回非隔离、彻底清除数据或卸载模块时自动恢复 allow
• 修复快捷方式空调用方绕过：当调用方为空或非受信任桌面时，弹出确认框由用户点击确认后再执行；Widget 与快捷方式的一键全部解冻统一走带 cgroup 直接回退的 thawAll()
• 修复守护可靠性边界：eBPF ringbuf 溢出丢包时自动触发安全全量解冻；心跳超时按亮屏 20s / 息屏 60s 区分并在超时时强制重启僵死守护进程；修复无 eBPF / 心跳异常时主界面与顶栏状态展示
• 修复 UI 与备份细节：修复横竖屏/折叠屏切换后非首页空白、修复全量备份主题/壁纸 prefs key 错配、修复微胶囊首次加载字号 fallback 仍为 7dp、修复 PowerScreen 3 秒重查 SQLite 与近 7 日中位数自然日窗口
• 对齐自动化策略：游戏专注进入时尊重充电放松开关并按 UID 去重；daemon 高温自动极致阈值对齐为 40.0°C（36.5°C 回滞）；刷机免码恢复态访问云备份/解绑提供清晰引导提示
""".trimIndent()
private const val SITE_HOME_URL = "https://liancan.top"
private const val SITE_PROJECT_URL = "https://freezerx.liancan.top"
private const val COOLAPK_URL = "https://www.coolapk.com/u/39429613"
private const val PERM_GET_INSTALLED_APPS = "com.android.permission.GET_INSTALLED_APPS"

const val COPYRIGHT_TEXT =
    "Copyright © 2026 $AUTHOR_NAME. All Rights Reserved.\n" +
        "FreezerX 应用程序核心逻辑、后台冻结策略引擎、功耗分析模块、原生 eBPF 守护进程与品牌图标均为作者原创作品，受著作权法保护。\n" +
        "未经作者书面许可，严禁反编译、二次打包、去除或绕过授权校验、冒充原作者发布或用于任何商业倒卖。"

const val DISCLAIMER_TEXT =
    "FreezerX 是一款基于 Linux cgroup v2 与原生 eBPF 的 Android 后台托管与能效监测工具。\n\n" +
        "1. Root 与系统安全：本软件仅通过 Root 驱动独立守护进程，不修改任何系统分区文件；卸载辅助模块并重启即可完全恢复原状。\n" +
        "2. 兼容性与兜底：若内核不支持 eBPF，守护进程将自动安全停用冻结以防死锁；如遇个别应用消息延迟，可设为「自由运行」或一键全部解冻。\n" +
        "3. 隐私与网络透明：功耗曲线、进程与唤醒统计完全在本地处理，不收集用户行为画像；仅在授权 Root 后未激活时自动查询云端授权恢复、启动时按 12 小时节流检查更新，以及你主动激活/提交订单/使用云端规则备份时与服务器通信。\n" +
        "4. 开源组件声明：本软件界面动效与液态玻璃折射基于 Apache-2.0 许可的第三方开源组件构建，详见「关于 → 开源致谢」。"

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
 * Multi-OEM permission & power-policy navigator covering HyperOS/MIUI, ColorOS/OnePlus/Realme,
 * OriginOS/vivo/iQOO, HarmonyOS/MagicOS/Huawei/Honor, OneUI/Samsung, Meizu, Lenovo, and AOSP.
 */
object OemPermissionNavigator {
    private fun tryStart(context: Context, vararg intents: Intent): Boolean {
        for (intent in intents) {
            val ok = runCatching {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(intent)
                true
            }.getOrDefault(false)
            if (ok) return true
        }
        return false
    }

    fun openAppDetails(context: Context) {
        tryStart(
            context,
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")),
        )
    }

    /** Opens OEM-specific app permission editor (for "读取应用列表") with guaranteed App Details fallback. */
    fun openAppListPermission(context: Context) {
        val pkg = context.packageName
        val mfr = "${Build.MANUFACTURER} ${Build.BRAND}".lowercase()
        val candidates = buildList {
            if (mfr.contains("xiaomi") || mfr.contains("redmi") || mfr.contains("poco")) {
                add(
                    Intent("miui.intent.action.APP_PERM_EDITOR").apply {
                        setClassName("com.miui.securitycenter", "com.miui.permcenter.permissions.PermissionsEditorActivity")
                        putExtra("extra_pkgname", pkg)
                    },
                )
                add(
                    Intent("miui.intent.action.APP_PERM_EDITOR").apply {
                        putExtra("extra_pkgname", pkg)
                    },
                )
            }
            if (mfr.contains("oppo") || mfr.contains("oneplus") || mfr.contains("realme")) {
                add(
                    Intent().setComponent(
                        ComponentName("com.oplus.securitypermission", "com.oplus.securitypermission.permission.PermissionAppAllPermissionActivity"),
                    ).putExtra("packageName", pkg),
                )
                add(
                    Intent().setComponent(
                        ComponentName("com.coloros.securitypermission", "com.coloros.securitypermission.permission.PermissionAppAllPermissionActivity"),
                    ).putExtra("packageName", pkg),
                )
            }
            if (mfr.contains("vivo") || mfr.contains("iqoo")) {
                add(
                    Intent().setComponent(
                        ComponentName("com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.SoftPermissionDetailActivity"),
                    ).putExtra("packagename", pkg),
                )
                add(
                    Intent().setComponent(
                        ComponentName("com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.PurviewTabActivity"),
                    ),
                )
            }
            if (mfr.contains("meizu") || mfr.contains("flyme")) {
                add(
                    Intent().setComponent(
                        ComponentName("com.meizu.safe", "com.meizu.safe.security.AppSecActivity"),
                    ).putExtra("packageName", pkg),
                )
            }
            add(
                Intent("android.intent.action.MANAGE_APP_PERMISSIONS").apply {
                    putExtra(Intent.EXTRA_PACKAGE_NAME, pkg)
                },
            )
            add(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$pkg")))
        }
        if (!tryStart(context, *candidates.toTypedArray())) {
            Toast.makeText(context, "请在系统设置 → 应用管理中手动允许读取应用列表", Toast.LENGTH_LONG).show()
        }
    }

    /** Opens OEM-specific Auto-Start settings with safe fallback to App Details. */
    fun openAutoStartSettings(context: Context) {
        val pkg = context.packageName
        val mfr = "${Build.MANUFACTURER} ${Build.BRAND}".lowercase()
        val candidates = buildList {
            if (mfr.contains("xiaomi") || mfr.contains("redmi") || mfr.contains("poco")) {
                add(Intent().setComponent(ComponentName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity")))
            }
            if (mfr.contains("oppo") || mfr.contains("oneplus") || mfr.contains("realme")) {
                add(Intent().setComponent(ComponentName("com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity")))
                add(Intent().setComponent(ComponentName("com.oplus.safecenter", "com.oplus.safecenter.startupapp.StartupAppListActivity")))
                add(Intent().setComponent(ComponentName("com.coloros.safecenter", "com.coloros.safecenter.startupapp.StartupAppListActivity")))
                add(Intent().setComponent(ComponentName("com.oplus.battery", "com.oplus.powermanager.fuelgaue.PowerControlActivity")).putExtra("packageName", pkg))
            }
            if (mfr.contains("vivo") || mfr.contains("iqoo")) {
                add(Intent().setComponent(ComponentName("com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.BgStartUpManagerActivity")))
                add(Intent().setComponent(ComponentName("com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.BgStartUpManager")))
                add(Intent().setComponent(ComponentName("com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.PurviewTabActivity")))
            }
            if (mfr.contains("huawei") || mfr.contains("honor")) {
                add(Intent().setComponent(ComponentName("com.hihonor.systemmanager", "com.hihonor.systemmanager.appcontrol.activity.StartupAppControlActivity")))
                add(Intent().setComponent(ComponentName("com.huawei.systemmanager", "com.huawei.systemmanager.appcontrol.activity.StartupAppControlActivity")))
                add(Intent().setComponent(ComponentName("com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity")))
                add(Intent().setComponent(ComponentName("com.hihonor.systemmanager", "com.hihonor.systemmanager.startupmgr.ui.StartupNormalAppListActivity")))
            }
            if (mfr.contains("meizu") || mfr.contains("flyme")) {
                add(Intent().setComponent(ComponentName("com.meizu.safe", "com.meizu.safe.permission.SmartBGActivity")))
                add(Intent().setComponent(ComponentName("com.meizu.safe", "com.meizu.safe.permission.PermissionMainActivity")))
            }
            if (mfr.contains("samsung")) {
                add(Intent().setComponent(ComponentName("com.samsung.android.sm_cn", "com.samsung.android.sm.ui.ram.AutoRunActivity")))
                add(Intent().setComponent(ComponentName("com.samsung.android.sm_cn", "com.samsung.android.sm.ui.app.SmartManagerDashBoardActivity")))
                add(Intent().setComponent(ComponentName("com.samsung.android.lool", "com.samsung.android.sm.battery.ui.BatteryActivity")))
            }
            add(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$pkg")))
        }
        tryStart(context, *candidates.toTypedArray())
    }

    fun isIgnoringBatteryOptimizations(context: Context): Boolean {
        val pm = context.getSystemService(PowerManager::class.java)
        return runCatching { pm?.isIgnoringBatteryOptimizations(context.packageName) == true }.getOrDefault(false)
    }

    /** Opens system battery optimization / unrestricted background policy across all OEMs. */
    @SuppressLint("BatteryLife")
    fun openBatteryOptimization(context: Context) {
        val pkg = context.packageName
        val mfr = "${Build.MANUFACTURER} ${Build.BRAND}".lowercase()
        val candidates = buildList {
            if (!isIgnoringBatteryOptimizations(context)) {
                add(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$pkg")))
            }
            if (mfr.contains("xiaomi") || mfr.contains("redmi") || mfr.contains("poco")) {
                add(
                    Intent().setComponent(
                        ComponentName("com.miui.powerkeeper", "com.miui.powerkeeper.ui.HiddenAppsConfigActivity"),
                    ).putExtra("package_name", pkg).putExtra("package_label", "FreezerX"),
                )
            }
            if (mfr.contains("oppo") || mfr.contains("oneplus") || mfr.contains("realme")) {
                add(Intent().setComponent(ComponentName("com.oplus.battery", "com.oplus.powermanager.fuelgaue.PowerControlActivity")).putExtra("packageName", pkg))
            }
            if (mfr.contains("vivo") || mfr.contains("iqoo")) {
                add(Intent().setComponent(ComponentName("com.iqoo.powersaving", "com.iqoo.powersaving.PowerSavingManagerActivity")))
            }
            if (mfr.contains("huawei") || mfr.contains("honor")) {
                add(Intent().setComponent(ComponentName("com.hihonor.systemmanager", "com.hihonor.systemmanager.power.ui.HwPowerManagerActivity")))
                add(Intent().setComponent(ComponentName("com.huawei.systemmanager", "com.huawei.systemmanager.power.ui.HwPowerManagerActivity")))
            }
            if (mfr.contains("samsung")) {
                add(Intent().setComponent(ComponentName("com.samsung.android.sm_cn", "com.samsung.android.sm.ui.battery.BatteryActivity")))
                add(Intent().setComponent(ComponentName("com.samsung.android.lool", "com.samsung.android.sm.battery.ui.BatteryActivity")))
            }
            add(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            add(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$pkg")))
        }
        tryStart(context, *candidates.toTypedArray())
    }
}

/**
 * Shared clean Material 3 ModalBottomSheet container (crisp surface, zero wallpaper bleed!).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FreezerModalSheet(
    visible: Boolean,
    title: String,
    onDismiss: () -> Unit,
    fullHeight: Boolean = false,
    disableDragToDismiss: Boolean = false,
    footer: (@Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit)? = null,
    content: LazyListScope.() -> Unit,
) {
    if (!visible) return
    val palette = LocalFreezerPalette.current
    val dark = LocalFreezerDark.current
    val sheetState = rememberModalBottomSheetState(
        skipPartiallyExpanded = true,
        confirmValueChange = { target ->
            if (disableDragToDismiss && target == androidx.compose.material3.SheetValue.Hidden) false else true
        },
    )
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        modifier = Modifier.statusBarsPadding(),
        sheetGesturesEnabled = false,
        dragHandle = null,
        containerColor = if (dark) Color(0xFF16181D) else Color(0xFFF4F5F8),
        contentColor = palette.content,
        shape = ContinuousRoundedRectangle(28.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .then(if (fullHeight) Modifier.fillMaxHeight(0.88f) else Modifier)
                .navigationBarsPadding()
                .imePadding(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(
                        start = 20.dp,
                        end = 12.dp,
                        top = 14.dp,
                        bottom = 10.dp,
                    ),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    color = palette.content,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Rounded.Close, "关闭", tint = palette.secondaryContent)
                }
            }
            CompositionLocalProvider(LocalInsideSheet provides true) {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .then(if (fullHeight) Modifier.weight(1f) else Modifier.weight(1f, fill = false)),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = if (footer != null) 12.dp else 28.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    content = content,
                )
                if (footer != null) {
                    HorizontalDivider(color = palette.separator)
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        content = footer,
                    )
                }
            }
        }
    }
}

/**
 * First-launch 3-step onboarding wizard with full multi-OEM permission setup.
 */
@Composable
fun OnboardingFlow(
    rootController: RootFreezerController,
    onSelectPreset: (GlobalPreset) -> Unit,
    onFinish: () -> Unit,
) {
    val palette = LocalFreezerPalette.current
    val dark = LocalFreezerDark.current
    val wallpaper = LocalFreezerWallpaper.current
    val context = LocalContext.current
    var step by rememberSaveable { mutableStateOf(0) }
    var agreed by rememberSaveable { mutableStateOf(false) }
    var selectedPreset by rememberSaveable { mutableStateOf(GlobalPreset.BALANCED) }
    var startInDryRun by rememberSaveable { mutableStateOf(false) }
    var wechatSpecial by rememberSaveable { mutableStateOf(false) }
    var qqSpecial by rememberSaveable { mutableStateOf(false) }
    var helperDone by rememberSaveable { mutableStateOf(false) }
    val hasRoot by rootController.hasRootFlow.collectAsStateWithLifecycle()
    val thirdPartyCount = remember(context) {
        runCatching {
            context.packageManager.getInstalledApplications(0).count { info ->
                (info.flags and (android.content.pm.ApplicationInfo.FLAG_SYSTEM or android.content.pm.ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) == 0 &&
                    info.packageName != context.packageName
            }
        }.getOrDefault(0)
    }
    var notifyGranted by remember {
        mutableStateOf(
            Build.VERSION.SDK_INT < 33 ||
                context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED,
        )
    }
    var overlayOk by remember { mutableStateOf(Settings.canDrawOverlays(context)) }
    var batteryOk by remember { mutableStateOf(OemPermissionNavigator.isIgnoringBatteryOptimizations(context)) }
    var autoStartVisited by rememberSaveable { mutableStateOf(false) }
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
                batteryOk = OemPermissionNavigator.isIgnoringBatteryOptimizations(context)
                appListChecked = runCatching { context.packageManager.getInstalledApplications(0).size > 5 }.getOrDefault(false)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val reqNotify = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        notifyGranted = granted
    }
    val reqAppList = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val count = runCatching { context.packageManager.getInstalledApplications(0).size }.getOrDefault(0)
        if (granted || count > 5) {
            appListChecked = true
        } else {
            OemPermissionNavigator.openAppListPermission(context)
        }
    }

    Box(Modifier.fillMaxSize()) {
        FreezerWallpaperCanvas(preset = wallpaper, dark = dark)
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(20.dp),
        ) {
            PageLargeTitle(
                title = "欢迎使用 FreezerX",
                subtitle = "第 ${step + 1} / 3 步 · ${when (step) { 0 -> "安全原理与隐私透明说明"; 1 -> "权限授权与系统防杀放行"; else -> "托管方案确认与启程" }}",
            )
            Spacer(Modifier.height(16.dp))

            AnimatedContent(targetState = step, modifier = Modifier.weight(1f), label = "onboardingStep") { current ->
                when (current) {
                    0 -> Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        LiquidGlassCard(radius = 24.dp, contentPadding = 18.dp) {
                            Text("版权与免责声明", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = palette.content)
                            Spacer(Modifier.height(10.dp))
                            Text(DISCLAIMER_TEXT, style = MaterialTheme.typography.bodyMedium, color = palette.secondaryContent)
                        }
                        LiquidGlassCard(radius = 20.dp, contentPadding = 12.dp, onClick = { agreed = !agreed }) {
                            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                                Checkbox(checked = agreed, onCheckedChange = { agreed = it })
                                Spacer(Modifier.width(6.dp))
                                Text("我已阅读并同意上述声明", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, color = palette.content)
                            }
                        }
                    }

                    1 -> Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                        PermissionGroupCard(title = "核心权限（推荐授予）") {
                            PermissionCompactRow(
                                icon = Icons.Rounded.Security,
                                title = "Root 权限",
                                subtitle = "仅做通道探测，完成第 3 步后才启动托管",
                                granted = hasRoot,
                                actionLabel = "授权",
                                showDivider = true,
                                onAction = { rootController.probeRootOnly() },
                            )
                            PermissionCompactRow(
                                icon = Icons.Rounded.Apps,
                                title = "读取应用列表",
                                subtitle = "识别已安装应用与图标",
                                granted = appListChecked,
                                actionLabel = "授权",
                                showDivider = false,
                                onAction = {
                                    val count = runCatching { context.packageManager.getInstalledApplications(0).size }.getOrDefault(0)
                                    if (count > 5) {
                                        appListChecked = true
                                    } else {
                                        reqAppList.launch(PERM_GET_INSTALLED_APPS)
                                    }
                                },
                            )
                        }

                        PermissionGroupCard(title = "保活与增强（推荐）") {
                            PermissionCompactRow(
                                icon = Icons.Rounded.BatteryChargingFull,
                                title = "电池无限制",
                                subtitle = "防止息屏采样被系统清理",
                                granted = batteryOk,
                                actionLabel = "去开启",
                                showDivider = true,
                                onAction = { OemPermissionNavigator.openBatteryOptimization(context) },
                            )
                            PermissionCompactRow(
                                icon = Icons.Rounded.PowerSettingsNew,
                                title = "允许自启动",
                                subtitle = "各厂商请自行前往开启",
                                granted = false,
                                actionLabel = if (autoStartVisited) "已前往" else "去设置",
                                mutedAction = autoStartVisited,
                                showDivider = true,
                                onAction = {
                                    autoStartVisited = true
                                    OemPermissionNavigator.openAutoStartSettings(context)
                                },
                            )
                            PermissionCompactRow(
                                icon = Icons.Rounded.Notifications,
                                title = "通知权限",
                                subtitle = "实时功耗通知栏与异常告警",
                                granted = notifyGranted,
                                actionLabel = "去开启",
                                showDivider = true,
                                onAction = {
                                    if (Build.VERSION.SDK_INT >= 33) reqNotify.launch(Manifest.permission.POST_NOTIFICATIONS)
                                },
                            )
                            PermissionCompactRow(
                                icon = Icons.Rounded.Layers,
                                title = "悬浮窗权限",
                                subtitle = "顶部极简磨砂功耗微胶囊",
                                granted = overlayOk,
                                actionLabel = "去开启",
                                showDivider = false,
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

                    else -> Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        LiquidGlassCard(radius = 24.dp, contentPadding = 18.dp) {
                            Text("默认托管范围说明", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = palette.content)
                            Spacer(Modifier.height(6.dp))
                            Text(
                                "完成引导后，FreezerX 将默认以「智能托管」接管约 $thirdPartyCount 款第三方应用（退后台保留音乐/导航/下载等前台服务）；系统核心、四大厂商推送、默认输入法/桌面/VPN 与 Root 管理器会自动受保护，不会误冻。",
                                style = MaterialTheme.typography.bodySmall,
                                lineHeight = 19.sp,
                                color = palette.secondaryContent,
                            )
                            HorizontalDivider(color = palette.separator, modifier = Modifier.padding(vertical = 10.dp))
                            GlassSwitchLine(
                                title = "先仅演练观察（只记录不冻结）",
                                subtitle = "初次使用若想先观察后台与功耗表现，可开启此项，随时可在偏好页关闭",
                                checked = startInDryRun,
                                onCheckedChange = { startInDryRun = it },
                            )
                        }

                        LiquidGlassCard(radius = 24.dp, contentPadding = 18.dp) {
                            Text("选择默认省电方案", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = palette.content)
                            Spacer(Modifier.height(10.dp))
                            LiquidSegmentedControl(
                                items = GlobalPreset.entries,
                                selected = selectedPreset,
                                labelOf = { it.label },
                                onSelect = { selectedPreset = it },
                            )
                            Spacer(Modifier.height(8.dp))
                            Text(selectedPreset.subtitle, style = MaterialTheme.typography.bodySmall, color = palette.secondaryContent)
                        }

                        LiquidGlassCard(radius = 24.dp, contentPadding = 18.dp) {
                            GlassSwitchLine(
                                title = "微信保通知专项（Pro / 7 天试用）",
                                subtitle = "默认关闭 · 开启后仅放行 :push 推送进程，退后台冻结小程序",
                                checked = wechatSpecial,
                                onCheckedChange = { wechatSpecial = it },
                            )
                            HorizontalDivider(color = palette.separator, modifier = Modifier.padding(vertical = 10.dp))
                            GlassSwitchLine(
                                title = "QQ 保通知专项（Pro / 7 天试用）",
                                subtitle = "默认关闭 · 开启后仅放行 :MSF 通道，退后台冻结冗余子进程",
                                checked = qqSpecial,
                                onCheckedChange = { qqSpecial = it },
                            )
                        }

                        var helperBusy by remember { mutableStateOf(false) }
                        var helperMsg by remember { mutableStateOf<String?>(null) }
                        val obScope = rememberCoroutineScope()
                        LiquidGlassCard(radius = 24.dp, contentPadding = 18.dp) {
                            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                                Text("开机自启与毫秒崩溃守护模块（推荐）", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = palette.content, modifier = Modifier.weight(1f))
                                Text(
                                    if (helperDone) "待重启" else "已内置 v${RootFreezerController.BUNDLED_HELPER_VERSION_NAME}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (helperDone) palette.success else palette.accent,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                            Spacer(Modifier.height(4.dp))
                            Text(
                                "一键刷入 KernelSU / APatch / Magisk：提供零轮询阻塞式守护进程监管（异常退出毫秒级自动解冻防卡死）、开机自启与卸载清理，刷入后重启生效。",
                                style = MaterialTheme.typography.bodySmall,
                                color = palette.secondaryContent,
                            )
                            Spacer(Modifier.height(10.dp))
                            LiquidActionButton(
                                enabled = !helperBusy && !helperDone,
                                prominent = true,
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
                                            helperMsg = it.message ?: "请先在第 2 步授予 Root 权限"
                                        }
                                        helperBusy = false
                                    }
                                },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(
                                    when {
                                        helperBusy -> "正在刷入内置模块…"
                                        helperDone -> "已安装（重启手机后生效）"
                                        else -> "一键安装内置辅助模块"
                                    },
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                            helperMsg?.let {
                                Spacer(Modifier.height(6.dp))
                                Text(it, style = MaterialTheme.typography.bodySmall, color = palette.accent)
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(12.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (step > 0) {
                    LiquidActionButton(onClick = { step-- }, modifier = Modifier.weight(1f)) {
                        Text("上一步", fontWeight = FontWeight.SemiBold)
                    }
                }
                LiquidActionButton(
                    enabled = step != 0 || agreed,
                    prominent = true,
                    onClick = {
                        if (step < 2) {
                            step++
                        } else {
                            onSelectPreset(selectedPreset)
                            rootController.setDryRun(startInDryRun)
                            rootController.setSocialPushMode(RootFreezerController.PKG_WECHAT, wechatSpecial)
                            rootController.setSocialPushMode(RootFreezerController.PKG_QQ, qqSpecial)
                            OnboardingPrefs.markCompleted(context)
                            onFinish()
                        }
                    },
                    modifier = Modifier.weight(1.4f),
                ) {
                    Text(if (step < 2) "下一步" else "进入 FreezerX", fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

@Composable
private fun PermissionGroupCard(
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
            modifier = Modifier.padding(start = 10.dp, bottom = 6.dp),
        )
        LiquidGlassCard(radius = 24.dp, contentPadding = 6.dp) {
            content()
        }
    }
}

@Composable
private fun PermissionCompactRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    granted: Boolean,
    actionLabel: String,
    mutedAction: Boolean = false,
    showDivider: Boolean,
    onAction: () -> Unit,
) {
    val palette = LocalFreezerPalette.current
    Column {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 11.dp),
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
                    color = (if (granted) palette.success else palette.accent).copy(alpha = 0.14f),
                    modifier = Modifier.fillMaxSize(),
                ) {}
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = if (granted) palette.success else palette.accent,
                    modifier = Modifier.size(18.dp),
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium, color = palette.content)
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = palette.secondaryContent)
            }
            Spacer(Modifier.width(10.dp))
            if (granted) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Icon(Icons.Rounded.CheckCircle, null, tint = palette.success, modifier = Modifier.size(16.dp))
                    Text("已开启", style = MaterialTheme.typography.labelMedium, color = palette.success, fontWeight = FontWeight.SemiBold)
                }
            } else {
                LiquidActionButton(
                    onClick = onAction,
                    prominent = !mutedAction,
                    compact = true,
                ) {
                    Text(actionLabel, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
        if (showDivider) {
            HorizontalDivider(
                color = palette.separator,
                modifier = Modifier.padding(start = 56.dp, end = 10.dp),
            )
        }
    }
}

@Composable
fun PermissionsSheet(visible: Boolean, rootController: RootFreezerController, onDismiss: () -> Unit) {
    if (!visible) return
    val context = LocalContext.current
    val hasRoot by rootController.hasRootFlow.collectAsStateWithLifecycle()
    var notifyOk by remember {
        mutableStateOf(
            Build.VERSION.SDK_INT < 33 ||
                context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED,
        )
    }
    var overlayOk by remember { mutableStateOf(Settings.canDrawOverlays(context)) }
    var batteryOk by remember { mutableStateOf(OemPermissionNavigator.isIgnoringBatteryOptimizations(context)) }
    var autoStartVisited by rememberSaveable { mutableStateOf(false) }
    var appListCount by remember { mutableIntStateOf(0) }
    var refreshEpoch by remember { mutableIntStateOf(0) }
    LaunchedEffect(refreshEpoch) {
        appListCount = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            runCatching { context.packageManager.getInstalledApplications(0).size }.getOrDefault(0)
        }
    }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                notifyOk = Build.VERSION.SDK_INT < 33 ||
                    context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
                overlayOk = Settings.canDrawOverlays(context)
                batteryOk = OemPermissionNavigator.isIgnoringBatteryOptimizations(context)
                refreshEpoch++
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val reqNotify = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { notifyOk = it }
    val reqAppList = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val count = runCatching { context.packageManager.getInstalledApplications(0).size }.getOrDefault(0)
        appListCount = count
        if (!granted && count <= 5) {
            OemPermissionNavigator.openAppListPermission(context)
        }
    }

    FreezerModalSheet(visible = visible, title = "权限管理中心", onDismiss = onDismiss) {
        item {
            PermissionGroupCard(title = "核心权限（必选）") {
                PermissionCompactRow(
                    icon = Icons.Rounded.Security,
                    title = "Root 权限",
                    subtitle = "驱动原生 eBPF 与 cgroup v2 冻结",
                    granted = hasRoot,
                    actionLabel = "授权",
                    showDivider = true,
                    onAction = { rootController.requestRootAndStart() },
                )
                PermissionCompactRow(
                    icon = Icons.Rounded.Apps,
                    title = "读取应用列表",
                    subtitle = "当前可见 $appListCount 个应用",
                    granted = appListCount > 5,
                    actionLabel = "授权",
                    showDivider = false,
                    onAction = { reqAppList.launch(PERM_GET_INSTALLED_APPS) },
                )
            }
        }
        item {
            PermissionGroupCard(title = "保活与增强（推荐）") {
                PermissionCompactRow(
                    icon = Icons.Rounded.BatteryChargingFull,
                    title = "电池无限制",
                    subtitle = "防止息屏采样被系统清理",
                    granted = batteryOk,
                    actionLabel = "去开启",
                    showDivider = true,
                    onAction = { OemPermissionNavigator.openBatteryOptimization(context) },
                )
                PermissionCompactRow(
                    icon = Icons.Rounded.PowerSettingsNew,
                    title = "允许自启动",
                    subtitle = "各厂商入口不同，请自行开启",
                    granted = false,
                    actionLabel = if (autoStartVisited) "已前往" else "去设置",
                    mutedAction = autoStartVisited,
                    showDivider = true,
                    onAction = {
                        autoStartVisited = true
                        OemPermissionNavigator.openAutoStartSettings(context)
                    },
                )
                PermissionCompactRow(
                    icon = Icons.Rounded.Notifications,
                    title = "通知权限",
                    subtitle = "实时功耗通知栏与异常告警",
                    granted = notifyOk,
                    actionLabel = "去开启",
                    showDivider = true,
                    onAction = { if (Build.VERSION.SDK_INT >= 33) reqNotify.launch(Manifest.permission.POST_NOTIFICATIONS) },
                )
                PermissionCompactRow(
                    icon = Icons.Rounded.Layers,
                    title = "悬浮窗权限",
                    subtitle = "顶部极简磨砂功耗微胶囊",
                    granted = overlayOk,
                    actionLabel = "去开启",
                    showDivider = false,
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
}

/** Rewritten accordion FAQ Tutorial Sheet: concise, practical, tap to expand each item. */
@Composable
fun TutorialBottomSheet(visible: Boolean, onDismiss: () -> Unit) {
    val palette = LocalFreezerPalette.current
    var expandedId by rememberSaveable { mutableStateOf<String?>(null) }

    val faqs = remember {
        listOf(
            "quickstart" to ("快速上手（3 步生效）" to
                "1. 主页点「立即授权 Root」，1 秒挂载原生 eBPF 守护，无需重启。\n" +
                "2. 到「权限管理」放行读取应用列表、电池无限制与自启动，并安装内置防掉模块（支持 Magisk / KernelSU / APatch）。\n" +
                "3. 省电方案默认「均衡省电」即可；追求更长续航可免费切「极致续航」。"),
            "strategies" to ("应用托管 4 档策略、一键推荐与双开分身" to
                "• 自由运行：不冻结。适合输入法、VPN/代理、闹钟、短信、NFC 支付与 GKD/HMA 等工具。\n" +
                "• 智能托管（默认）：退后台自动冻结，听歌、语音/视频通话、导航与下载自动豁免。\n" +
                "• 强力省电：退后台快速冻结，适合购物、短视频、资讯与游戏。\n" +
                "• 严格隔离：拦截自启与链式互拉唤醒，仅手动打开运行。\n" +
                "• 快捷操作：托管页右上角「批量 → 一键推荐」可自动匹配常用方案；双开/分身支持独立设策略，主号与分身互不干扰。"),
            "social" to ("微信 / QQ 如何兼顾省电与不漏消息？" to
                "• 在「偏好 → 冻结策略 → 微信/QQ 保通知专项」（Pro）或单应用面板开启后，系统保留微信 :push 与 QQ :MSF 通道，退后台仅冻结主进程、小程序与冗余子进程。\n" +
                "• 守护进程内置 oom_adj ≥ 250 保护，语音/视频通话与后台音乐播放期间不会误冻。"),
            "capsule_power" to ("微胶囊悬浮窗、游戏性能条与功耗校准" to
                "• 在「偏好 → 通知栏与微胶囊监控」开启，通过轻量系统前台服务持续同步功耗、温度与已冻数。\n" +
                "• 免费版支持基础功耗/温度/已冻数微胶囊；Pro 解锁高温/高耗预警变色、电流/内存显示及「游戏性能悬浮条」（进游戏自动展示功耗·温度·CPU主频·内存·已冻数）。\n" +
                "• 活跃 VPN（如 AdGuard/Clash）与输入法自动免冻保护；双电芯串联快充机型可开启「双电芯校准 ×2」。"),
            "deep_power" to ("能效中心、息屏偷跑榜与链式唤醒图谱" to
                "• 偏好页「场景联动与安全保护」可独立开关：eBPF 互拉拦截、息屏深度低耗、ZRAM 冷页回写、≥40°C 高温控温及移动数据收紧。\n" +
                "• 息屏偷跑与唤醒图谱：能效页「唤醒榜」顶部展示息屏平均功耗、待机时长与高频链式唤醒关系（谁拉起了谁），支持一键将源头应用设为「严格隔离」。\n" +
                "• 周期与趋势：支持跨 ROM 夜间 Deep Doze 完整息屏统计与 15 秒拔线防抖；7 日趋势对比每日亮/息屏均耗，历史周期保留近 30 个周期明细。"),
            "game_widget" to ("游戏专注模式（Pro）、一键体检与桌面微件" to
                "• 游戏专注模式（Pro · 7 天试用可用）：在「偏好 → 冻结策略 → 游戏专注模式」直接进入，点「选择 / 自定义游戏名单」可搜索勾选任意游戏；进游戏瞬间冻结其余后台并联动顶部性能悬浮条。\n" +
                "• 一键环境体检：在「偏好 → 守护与监控 → 一键环境体检与守护诊断」一键核验 Root、守护心跳、eBPF、cgroup 可写性、模块版本与守护响应延迟，并支持复制脱敏诊断报告。\n" +
                "• 桌面微件 & 长按快捷方式：桌面添加「FreezerX 实时状态」微件或长按图标，冷启动也可一键冻结全部后台/全部解冻/切换极致省电。"),
            "free_vs_pro" to ("免费版与 Pro 的功能区别" to
                "• 永久免费：原生 eBPF 冻结引擎、双开分身独立策略、互拉拦截/息屏低耗/ZRAM 回写/高温控温、三大省电方案、基础微胶囊、实时功耗图表、近 3 天历史周期、本地 JSON 导入导出。\n" +
                "• Pro 专属（新设备 7 天试用）：微信/QQ 保通知专项、云端一键推荐、高级微调、低电量/夜间/流量自动切极致、唤醒溯源明细、7 日趋势、完整 30 天历史周期、微胶囊进阶定制、4 款进阶液态玻璃壁纸（基础 2 款永久免费）；云端 3 日备份为正式 Pro 专属。"),
            "activate_backup" to ("激活 Pro、刷机恢复、换机解绑与云备份" to
                "• 开通 Pro：在激活页复制设备码，付款备注粘贴设备码，提交订单号后 6 位，核实后自动解锁并下发激活码。\n" +
                "• 刷机免输码：采用硬件级设备码，重装授权 Root 联网即可自动恢复，或点「刷机恢复授权」。\n" +
                "• 换机解绑：旧机激活页点「解绑激活码」（每 30 天自助 1 次，首次绑定 24 小时内误绑不计冷却），再在新机输入激活码。\n" +
                "• 云备份：Pro 支持每日自动备份，单条上限 128 KB，按最近 3 个有备份日期滚动保留，卸载不会自动清空，可手动删单条或清空。"),
            "troubleshoot" to ("漏通知、杀后台与异常自救" to
                "• 某软件漏通知：在托管页设为「自由运行」，或点主页「一键全部解冻」临时放行 60 秒。\n" +
                "• 小米/一加/OPPO/vivo 后台被杀：放行自启动与电池无限制，并安装内置防掉模块（守护进程会主动解冻 FreezerX 自身）。\n" +
                "• 内存显示略低于标称（如 16G 显示 14.7G）为 GPU/基带硬件预留，属内核真实值。"),
        )
    }

    FreezerModalSheet(visible = visible, title = "新手使用教程", onDismiss = onDismiss) {
        item {
            Text(
                "点击下方问题展开查看解答",
                style = MaterialTheme.typography.bodySmall,
                color = palette.secondaryContent,
                modifier = Modifier.padding(start = 4.dp, bottom = 2.dp),
            )
        }
        item {
            LiquidGlassCard(radius = 22.dp, contentPadding = 6.dp) {
                faqs.forEachIndexed { idx, (id, pair) ->
                    val (question, answer) = pair
                    val expanded = expandedId == id
                    Column {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(ContinuousRoundedRectangle(16.dp))
                                .clickable { expandedId = if (expanded) null else id }
                                .padding(horizontal = 12.dp, vertical = 13.dp),
                        ) {
                            Text(
                                "${idx + 1}. $question",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = if (expanded) palette.accent else palette.content,
                                modifier = Modifier.weight(1f),
                            )
                            Icon(
                                imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                                contentDescription = if (expanded) "收起" else "展开",
                                tint = if (expanded) palette.accent else palette.secondaryContent,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                        AnimatedVisibility(visible = expanded) {
                            Text(
                                answer,
                                style = MaterialTheme.typography.bodySmall,
                                lineHeight = 21.sp,
                                color = palette.secondaryContent,
                                modifier = Modifier.padding(start = 12.dp, end = 12.dp, bottom = 12.dp),
                            )
                        }
                        if (idx < faqs.lastIndex) {
                            HorizontalDivider(
                                color = palette.separator,
                                modifier = Modifier.padding(horizontal = 12.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun saveAlipayQrToGallery(context: Context, customBitmap: android.graphics.Bitmap? = null): Boolean = runCatching {
    val bmp = customBitmap ?: BitmapFactory.decodeResource(context.resources, R.drawable.alipay_qr_5) ?: return false
    val values = ContentValues().apply {
        put(MediaStore.Images.Media.DISPLAY_NAME, "FreezerX_Alipay_QR_5yuan.png")
        put(MediaStore.Images.Media.MIME_TYPE, "image/png")
        put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/FreezerX")
        put(MediaStore.Images.Media.IS_PENDING, 1)
    }
    val resolver = context.contentResolver
    val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return false
    resolver.openOutputStream(uri)?.use { out ->
        bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
    } ?: return false
    values.clear()
    values.put(MediaStore.Images.Media.IS_PENDING, 0)
    resolver.update(uri, values, null, null)
    true
}.getOrDefault(false)

@Composable
fun ActivationSheet(
    visible: Boolean,
    licenseState: LicenseState,
    licenseManager: LicenseManager,
    onDismiss: () -> Unit,
) {
    val palette = LocalFreezerPalette.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var codeInput by rememberSaveable { mutableStateOf("") }
    var orderRefInput by rememberSaveable { mutableStateOf("") }
    var contactInput by rememberSaveable { mutableStateOf("") }
    var orderStatus by remember { mutableStateOf<OrderStatusResult?>(null) }
    var orderFeedback by remember { mutableStateOf<String?>(null) }
    var orderLoading by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(false) }
    var feedback by remember { mutableStateOf<String?>(null) }
    var expandAlipay by rememberSaveable { mutableStateOf(false) }
    var confirmUnbind by remember { mutableStateOf(false) }
    var payConfig by remember { mutableStateOf(dev.freezerx.app.license.PayConfig()) }
    var remoteQrBitmap by remember { mutableStateOf<Bitmap?>(null) }
    val displayLicenseCode = licenseState.licenseId.takeIf { licenseState.isPro && it.isNotBlank() }
        ?: orderStatus?.issuedCode.orEmpty()

    // Fetch dynamic cloud price & QR (falls back to built-in ¥9.90) + check pending order
    LaunchedEffect(visible, licenseState.isPro) {
        if (visible) {
            val cfg = licenseManager.fetchDynamicPayConfig()
            payConfig = cfg
            if (dev.freezerx.app.update.UpdateChecker.isAllowedPayAssetUrl(cfg.qrUrl)) {
                remoteQrBitmap = withContext(Dispatchers.IO) {
                    runCatching {
                        val conn = (java.net.URL(cfg.qrUrl).openConnection() as java.net.HttpURLConnection).apply {
                            connectTimeout = 5_000
                            readTimeout = 5_000
                        }
                        val bmp = if (conn.responseCode in 200..299) {
                            conn.inputStream.use { BitmapFactory.decodeStream(it) }
                        } else null
                        conn.disconnect()
                        bmp
                    }.getOrNull()
                }
            }
        }
        if (visible && !licenseState.isPro) {
            licenseManager.checkOrderStatus().onSuccess { st ->
                if (st.found) {
                    orderStatus = st
                    if (st.status == "approved" && st.autoActivated) {
                        feedback = "打赏订单已通过审核！本机已自动解锁 Pro。"
                    }
                }
            }
        }
    }

    if (confirmUnbind) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { confirmUnbind = false },
            title = { Text("确认解绑本机激活码？", fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    "解绑后本机将恢复为未激活状态，可使用原激活码在新设备上重新绑定。每 30 天仅限自助换机解绑一次（首次绑定 24 小时内误绑除外）。",
                    style = MaterialTheme.typography.bodyMedium,
                )
            },
            confirmButton = {
                androidx.compose.material3.Button(
                    onClick = {
                        confirmUnbind = false
                        loading = true
                        scope.launch {
                            licenseManager.unbindCurrentDevice()
                                .onSuccess { feedback = it }
                                .onFailure { feedback = it.message ?: "解绑失败" }
                            loading = false
                        }
                    },
                ) { Text("确认解绑") }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(onClick = { confirmUnbind = false }) {
                    Text("取消")
                }
            },
        )
    }

    FreezerModalSheet(visible = visible, title = "激活与 Pro 授权", onDismiss = onDismiss) {
        item {
            LiquidGlassCard(radius = 22.dp, contentPadding = 16.dp) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Text("当前授权", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = palette.content, modifier = Modifier.weight(1f))
                    Text(
                        licenseState.displayStatus,
                        style = MaterialTheme.typography.labelMedium,
                        color = if (licenseState.hasProAccess) palette.success else palette.warning,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    if (licenseState.isPro) {
                        "已激活一机一码永久授权，全功能无限制使用。"
                    } else {
                        "新设备免费畅享 7 天 Pro 试用（含微信/QQ专项、云端一键推荐、高级微调、低电量/夜间/流量联动、唤醒溯源、7日趋势、30天历史周期、微胶囊进阶定制与全套流光壁纸）；云端 3 日快照备份为正式 Pro 专属，核心冻结、双开独立策略、基础微胶囊、3天历史周期与本地备份永久免费。"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.secondaryContent,
                )
                HorizontalDivider(color = palette.separator, modifier = Modifier.padding(vertical = 12.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            if (licenseState.isHardwareBound) "本机设备码（硬件级 · 刷机不变）" else "本机设备码",
                            style = MaterialTheme.typography.labelSmall,
                            color = palette.secondaryContent,
                        )
                        Text(
                            licenseState.deviceCode,
                            style = MaterialTheme.typography.bodyMedium,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Medium,
                            color = palette.content,
                        )
                    }
                    LiquidActionButton(
                        compact = true,
                        onClick = {
                            val cm = context.getSystemService(ClipboardManager::class.java)
                            cm?.setPrimaryClip(ClipData.newPlainText("deviceCode", licenseState.deviceCode))
                            Toast.makeText(context, "设备码已复制", Toast.LENGTH_SHORT).show()
                        },
                    ) { Text("复制", fontSize = 13.sp, fontWeight = FontWeight.SemiBold) }
                }
                HorizontalDivider(color = palette.separator, modifier = Modifier.padding(vertical = 12.dp))
                if (licenseState.isPro && displayLicenseCode.isNotBlank()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                "本机激活码（换机凭证）",
                                style = MaterialTheme.typography.labelSmall,
                                color = palette.secondaryContent,
                            )
                            Text(
                                displayLicenseCode,
                                style = MaterialTheme.typography.bodyMedium,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.SemiBold,
                                color = palette.content,
                            )
                        }
                        LiquidActionButton(
                            compact = true,
                            onClick = {
                                val cm = context.getSystemService(ClipboardManager::class.java)
                                cm?.setPrimaryClip(ClipData.newPlainText("licenseCode", displayLicenseCode))
                                Toast.makeText(context, "激活码已复制", Toast.LENGTH_SHORT).show()
                            },
                        ) { Text("复制", fontSize = 13.sp, fontWeight = FontWeight.SemiBold) }
                    }
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            "输入激活码",
                            style = MaterialTheme.typography.labelSmall,
                            color = palette.secondaryContent,
                        )
                        OutlinedTextField(
                            value = codeInput,
                            onValueChange = { codeInput = it },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true,
                            shape = ContinuousRoundedRectangle(14.dp),
                            placeholder = { Text("输入激活码 FX-XXXX-XXXX-XXXX") },
                        )
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            LiquidActionButton(
                                enabled = codeInput.isNotBlank() && !loading,
                                prominent = true,
                                onClick = {
                                    loading = true
                                    scope.launch {
                                        licenseManager.activateAuto(codeInput)
                                            .onSuccess {
                                                codeInput = ""
                                                feedback = "激活成功：${it.tier}"
                                            }
                                            .onFailure { feedback = it.message ?: "激活失败" }
                                        loading = false
                                    }
                                },
                                modifier = Modifier.weight(1.1f),
                            ) { Text(if (loading) "验证中…" else "验证并激活", fontSize = 13.sp, fontWeight = FontWeight.SemiBold) }
                            LiquidActionButton(
                                enabled = !loading,
                                onClick = {
                                    loading = true
                                    scope.launch {
                                        licenseManager.restoreFromCloud()
                                            .onSuccess { restored ->
                                                feedback = if (restored != null) {
                                                    "已自动恢复本机授权：${restored.tier}"
                                                } else {
                                                    "未检测到本机云端授权，请先激活或提交打赏订单"
                                                }
                                            }
                                            .onFailure { feedback = it.message ?: "云端检测失败，请检查网络" }
                                        loading = false
                                    }
                                },
                                modifier = Modifier.weight(1f),
                            ) { Text("刷机恢复授权", fontSize = 13.sp, fontWeight = FontWeight.SemiBold) }
                        }
                    }
                }
                HorizontalDivider(color = palette.separator, modifier = Modifier.padding(vertical = 12.dp))
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            "解绑激活码",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = if (licenseState.isPro) palette.content else palette.secondaryContent,
                        )
                        Text(
                            if (licenseState.isPro) "换机前自助解绑本机（每 30 天限 1 次）" else "绑定激活码后可用",
                            style = MaterialTheme.typography.labelSmall,
                            color = palette.secondaryContent,
                        )
                    }
                    LiquidActionButton(
                        compact = true,
                        destructive = licenseState.isPro,
                        enabled = licenseState.isPro && !loading,
                        onClick = { confirmUnbind = true },
                    ) { Text("解绑", fontSize = 13.sp, fontWeight = FontWeight.SemiBold) }
                }
                feedback?.let {
                    Spacer(Modifier.height(8.dp))
                    Text(it, style = MaterialTheme.typography.bodySmall, color = palette.accent)
                }
            }
        }

        item {
            LiquidGlassCard(radius = 22.dp, contentPadding = 16.dp) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { expandAlipay = !expandAlipay },
                    ) {
                        Column(Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(
                                    "通道一：支付宝打赏申请",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = palette.content,
                                )
                                Text(
                                    if (licenseState.isPro) "已激活" else payConfig.priceTag,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (licenseState.isPro) palette.success else palette.accent,
                                    fontWeight = FontWeight.Bold,
                                )
                            }
                            Text(
                                "扫码打赏并备注设备码，核实后自动解锁并下发激活码",
                                style = MaterialTheme.typography.bodySmall,
                                color = palette.secondaryContent,
                            )
                        }
                        Icon(
                            imageVector = if (expandAlipay) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                            contentDescription = if (expandAlipay) "收起" else "展开",
                            tint = palette.secondaryContent,
                        )
                    }
                    AnimatedVisibility(visible = expandAlipay) {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(top = 4.dp)) {
                            HorizontalDivider(color = palette.separator)
                            Text(
                                "1. 先复制本机设备码（${licenseState.deviceCode}），保存下方收款码。\n" +
                                    "2. 支付宝扫码打赏 ${payConfig.priceText}，付款时务必在「添加备注」粘贴本机设备码，用于双重核验防冒领。\n" +
                                    "3. 付款后填写支付宝订单号（后 6 位即可）提交申请，核实通过后本机将自动解锁 Pro 并下发专属激活码。" +
                                    if (payConfig.notice.isNotBlank()) "\n\n说明：${payConfig.notice}" else "",
                                style = MaterialTheme.typography.bodySmall,
                                lineHeight = 20.sp,
                                color = palette.secondaryContent,
                            )
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Surface(
                                    shape = ContinuousRoundedRectangle(18.dp),
                                    color = Color.White,
                                    border = BorderStroke(1.dp, palette.separator),
                                ) {
                                    val dynQr = remoteQrBitmap
                                    if (dynQr != null) {
                                        Image(
                                            bitmap = dynQr.asImageBitmap(),
                                            contentDescription = "支付宝打赏收款码 ${payConfig.priceText}",
                                            contentScale = ContentScale.Fit,
                                            modifier = Modifier
                                                .width(188.dp)
                                                .padding(10.dp)
                                                .clip(RoundedCornerShape(10.dp)),
                                        )
                                    } else {
                                        Image(
                                            painter = painterResource(id = R.drawable.alipay_qr_5),
                                            contentDescription = "支付宝打赏收款码 ${payConfig.priceText}",
                                            contentScale = ContentScale.Fit,
                                            modifier = Modifier
                                                .width(188.dp)
                                                .padding(10.dp)
                                                .clip(RoundedCornerShape(10.dp)),
                                        )
                                    }
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    LiquidActionButton(
                                        compact = true,
                                        onClick = {
                                            val cm = context.getSystemService(ClipboardManager::class.java)
                                            cm?.setPrimaryClip(ClipData.newPlainText("deviceCode", licenseState.deviceCode))
                                            orderFeedback = "已复制设备码 ${licenseState.deviceCode}，请在支付宝付款备注中粘贴"
                                        },
                                        modifier = Modifier.weight(1f),
                                    ) { Text("复制设备码", fontSize = 13.sp, fontWeight = FontWeight.SemiBold) }
                                    LiquidActionButton(
                                        compact = true,
                                        onClick = {
                                            scope.launch {
                                                val ok = withContext(Dispatchers.IO) { saveAlipayQrToGallery(context, remoteQrBitmap) }
                                                orderFeedback = if (ok) {
                                                    "收款码已保存到相册（Pictures/FreezerX），请打开支付宝扫一扫选取"
                                                } else {
                                                    "保存失败，请直接截屏后在支付宝扫码"
                                                }
                                            }
                                        },
                                        modifier = Modifier.weight(1f),
                                    ) { Text("保存收款码", fontSize = 13.sp, fontWeight = FontWeight.SemiBold) }
                                }
                            }

                            OutlinedTextField(
                                value = orderRefInput,
                                onValueChange = { orderRefInput = it },
                                modifier = Modifier.fillMaxWidth(),
                                singleLine = true,
                                shape = ContinuousRoundedRectangle(14.dp),
                                placeholder = { Text("填写支付宝订单号（后 6 位即可）") },
                            )
                            OutlinedTextField(
                                value = contactInput,
                                onValueChange = { contactInput = it },
                                modifier = Modifier.fillMaxWidth(),
                                singleLine = true,
                                shape = ContinuousRoundedRectangle(14.dp),
                                placeholder = { Text("联系方式（选填：QQ 或酷安 ID）") },
                            )
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                LiquidActionButton(
                                    enabled = orderRefInput.isNotBlank() && !orderLoading,
                                    prominent = true,
                                    onClick = {
                                        orderLoading = true
                                        scope.launch {
                                            licenseManager.submitOrder(orderRefInput, contactInput)
                                                .onSuccess { orderFeedback = it }
                                                .onFailure { orderFeedback = it.message ?: "提交失败" }
                                            orderLoading = false
                                        }
                                    },
                                    modifier = Modifier.weight(1.1f),
                                ) { Text(if (orderLoading) "提交中…" else "提交订单申请", fontSize = 13.sp, maxLines = 1, softWrap = false, fontWeight = FontWeight.SemiBold) }
                                LiquidActionButton(
                                    enabled = !orderLoading,
                                    onClick = {
                                        orderLoading = true
                                        scope.launch {
                                            licenseManager.checkOrderStatus()
                                                .onSuccess { st ->
                                                    orderStatus = st
                                                    orderFeedback = when {
                                                        !st.found -> "暂未查到本机提交的订单记录"
                                                        st.status == "pending" -> "订单 #${st.orderId} 审核中（${st.orderRef}），请耐心等待作者核实"
                                                        st.status == "approved" -> if (st.autoActivated) {
                                                            "审核已通过！本机已自动解锁 Pro，激活码已同步显示在顶部卡片。"
                                                        } else {
                                                            "审核已通过，已下发激活码：${st.issuedCode}"
                                                        }
                                                        st.status == "rejected" -> "订单未通过：${st.adminNote.ifBlank { "未核实到收款记录" }}"
                                                        else -> "当前状态：${st.status}"
                                                    }
                                                }
                                                .onFailure { orderFeedback = it.message ?: "查询失败，请检查网络" }
                                            orderLoading = false
                                        }
                                    },
                                    modifier = Modifier.weight(1f),
                                ) { Text("查询审核状态", fontSize = 13.sp, maxLines = 1, softWrap = false, fontWeight = FontWeight.SemiBold) }
                            }

                            orderFeedback?.let {
                                Text(it, style = MaterialTheme.typography.bodySmall, color = palette.accent)
                            }
                        }
                    }
                }
            }
        }

        item {
            LiquidGlassCard(radius = 22.dp, contentPadding = 16.dp) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth().alpha(0.55f),
                ) {
                    Column(Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                "通道二：前往爱发电",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = palette.secondaryContent,
                            )
                            Text(
                                "暂不可用",
                                style = MaterialTheme.typography.labelSmall,
                                color = palette.secondaryContent,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                        Text(
                            "爱发电发卡通道暂不可用，请优先使用上方通道一获取授权",
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.secondaryContent,
                        )
                    }
                }
            }
        }

        item {
            LiquidGlassCard(radius = 22.dp, contentPadding = 16.dp) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        "授权简明说明",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = palette.content,
                    )
                    Text(
                        "• 硬件级一机一码永久有效，离线验签；卸载重装或刷机双清后自动恢复，免重复输码。\n" +
                            "• 支持每 30 天自助解绑换机一次，请妥善保存专属激活码。\n" +
                            "• 详细规则（刷机恢复、换机解绑、云备份等）请前往「偏好 → 新手使用教程」查看。",
                        style = MaterialTheme.typography.bodySmall,
                        lineHeight = 20.sp,
                        color = palette.secondaryContent,
                    )
                }
            }
        }
    }
}

@Composable
fun AboutSheet(visible: Boolean, onDismiss: () -> Unit) {
    val palette = LocalFreezerPalette.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var checking by remember { mutableStateOf(false) }
    var checkMsg by remember { mutableStateOf<String?>(null) }
    var foundUpdate by remember { mutableStateOf<dev.freezerx.app.update.UpdateInfo?>(null) }
    var downloading by remember { mutableStateOf(false) }
    var downloadProgress by remember { mutableStateOf(-1f) }
    var showQr by remember { mutableStateOf(false) }
    var qqCopied by remember { mutableStateOf(false) }

    FreezerModalSheet(visible = visible, title = "关于 FreezerX", onDismiss = onDismiss) {
        // Card 1: Version Hero & Update Check
        item {
            LiquidGlassCard(radius = 22.dp, contentPadding = 16.dp) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("FreezerX", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = palette.content)
                            Surface(shape = androidx.compose.foundation.shape.CircleShape, color = palette.accent.copy(alpha = 0.14f)) {
                                Text(
                                    "v$APP_VERSION",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = palette.accent,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                )
                            }
                        }
                        Spacer(Modifier.height(2.dp))
                        Text("作者：$AUTHOR_NAME", style = MaterialTheme.typography.labelMedium, color = palette.secondaryContent)
                    }
                    LiquidActionButton(
                        compact = true,
                        enabled = !checking,
                        prominent = true,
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
                    ) { Text(if (checking) "检查中…" else "检查更新", fontSize = 13.sp, fontWeight = FontWeight.SemiBold) }
                }
                Spacer(Modifier.height(10.dp))
                Text(
                    "面向 Android 12–17 的原生 eBPF + cgroup v2 后台智冻与全链路能效分析中心。",
                    style = MaterialTheme.typography.bodySmall,
                    lineHeight = 19.sp,
                    color = palette.secondaryContent,
                )
                checkMsg?.let { msg ->
                    Spacer(Modifier.height(10.dp))
                    Text(msg, style = MaterialTheme.typography.bodySmall, color = palette.accent)
                }
                foundUpdate?.let { upd ->
                    Spacer(Modifier.height(10.dp))
                    if (downloading) {
                        if (downloadProgress in 0f..1f) {
                            LinearProgressIndicator(
                                progress = { downloadProgress },
                                modifier = Modifier.fillMaxWidth().height(6.dp).clip(CircleShape),
                                color = palette.accent,
                            )
                        } else {
                            LinearProgressIndicator(
                                modifier = Modifier.fillMaxWidth().height(6.dp).clip(CircleShape),
                                color = palette.accent,
                            )
                        }
                        Spacer(Modifier.height(8.dp))
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        LiquidActionButton(
                            enabled = !downloading,
                            prominent = true,
                            onClick = {
                                if (!upd.downloadUrl.endsWith(".apk", ignoreCase = true)) {
                                    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(upd.downloadUrl))) }
                                    return@LiquidActionButton
                                }
                                downloading = true
                                downloadProgress = -1f
                                checkMsg = "正在下载 v${upd.versionName}…"
                                scope.launch {
                                    dev.freezerx.app.update.UpdateChecker.downloadApk(context, upd.downloadUrl) { done, total ->
                                        downloadProgress = if (total > 0L) (done.toFloat() / total.toFloat()).coerceIn(0f, 1f) else -1f
                                    }.onSuccess { apk ->
                                        downloading = false
                                        checkMsg = "下载完成，正在拉起安装…"
                                        dev.freezerx.app.update.UpdateChecker.installApk(context, apk).onFailure {
                                            checkMsg = "拉起安装失败，请检查「安装未知应用」权限"
                                        }
                                    }.onFailure { err ->
                                        downloading = false
                                        checkMsg = err.message ?: "下载失败，可点右侧浏览器下载"
                                    }
                                }
                            },
                            modifier = Modifier.weight(1f),
                        ) { Text(if (downloading) "下载中…" else "立即更新 v${upd.versionName}", fontWeight = FontWeight.SemiBold) }
                        LiquidActionButton(
                            compact = true,
                            onClick = {
                                runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(upd.downloadUrl))) }
                            },
                        ) { Text("浏览器", fontSize = 12.sp, fontWeight = FontWeight.SemiBold) }
                    }
                }
            }
        }

        // Card 1.5: Dedicated Changelog Card
        item {
            LiquidGlassCard(radius = 22.dp, contentPadding = 16.dp) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Text("更新内容", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = palette.content, modifier = Modifier.weight(1f))
                    Text("v$APP_VERSION", style = MaterialTheme.typography.labelSmall, color = palette.accent, fontWeight = FontWeight.SemiBold)
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    CURRENT_VERSION_CHANGELOG,
                    style = MaterialTheme.typography.bodySmall,
                    lineHeight = 20.sp,
                    color = palette.secondaryContent,
                )
            }
        }

        // Card 2: Author & Project Links
        item {
            LiquidGlassCard(radius = 22.dp, contentPadding = 6.dp) {
                AboutLinkRow(title = "个人网站", subtitle = "liancan.top", url = SITE_HOME_URL, showDivider = true)
                AboutLinkRow(title = "项目网页", subtitle = "freezerx.liancan.top", url = SITE_PROJECT_URL, showDivider = true)
                AboutLinkRow(title = "酷安主页", subtitle = "coolapk.com/u/39429613", url = COOLAPK_URL, showDivider = true)
                AboutLinkRow(title = "GitHub 仓库", subtitle = "github.com/yunyu614/FreezerX", url = GITHUB_URL, showDivider = false)
            }
        }

        // Card 3: Contact Author (QQ)
        item {
            LiquidGlassCard(radius = 22.dp, contentPadding = 16.dp) {
                Row(
                    modifier = Modifier.fillMaxWidth().clickable { showQr = !showQr },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("联系作者 · QQ $AUTHOR_QQ", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = palette.content)
                        Text(
                            if (qqCopied) "已复制 QQ 号 $AUTHOR_QQ" else "点击展开二维码，或复制 QQ 反馈问题",
                            style = MaterialTheme.typography.bodySmall,
                            color = if (qqCopied) palette.success else palette.secondaryContent,
                        )
                    }
                    LiquidActionButton(
                        compact = true,
                        onClick = {
                            val cm = context.getSystemService(ClipboardManager::class.java)
                            cm?.setPrimaryClip(ClipData.newPlainText("author_qq", AUTHOR_QQ))
                            qqCopied = true
                        },
                    ) { Text("复制", fontSize = 13.sp, fontWeight = FontWeight.SemiBold) }
                    Spacer(Modifier.width(8.dp))
                    Icon(
                        imageVector = if (showQr) Icons.Rounded.ExpandLess else Icons.Rounded.QrCode2,
                        contentDescription = "二维码",
                        tint = palette.accent,
                        modifier = Modifier.size(22.dp),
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
                            border = BorderStroke(1.dp, palette.separator),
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
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.secondaryContent,
                        )
                    }
                }
            }
        }

        // Card 4: Open-Source Acknowledgements
        item {
            LiquidGlassCard(radius = 22.dp, contentPadding = 16.dp) {
                Text("开源致谢", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = palette.content)
                Spacer(Modifier.height(4.dp))
                Text(
                    "FreezerX v$APP_VERSION 的轻量液态玻璃体验与底层能力离不开以下开源项目与社区生态，特此致谢：",
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.secondaryContent,
                )
                Spacer(Modifier.height(12.dp))
                CreditRow(
                    name = "AndroidLiquidGlass / Backdrop (Kyant0)",
                    license = "Apache-2.0",
                    desc = "轻量低功耗 Compose Liquid Glass 实时光学折射特效库",
                    url = BACKDROP_URL,
                )
                HorizontalDivider(color = palette.separator, modifier = Modifier.padding(vertical = 10.dp))
                CreditRow(
                    name = "Capsule (Kyant0)",
                    license = "Apache-2.0",
                    desc = "连续曲率超椭圆圆角（ContinuousRoundedRectangle）",
                    url = "https://github.com/Kyant0/Capsule",
                )
                HorizontalDivider(color = palette.separator, modifier = Modifier.padding(vertical = 10.dp))
                CreditRow(
                    name = "AndroidX Jetpack Compose & Material 3",
                    license = "Apache-2.0",
                    desc = "现代 Android 声明式 UI、动效与无障碍框架",
                    url = "https://developer.android.com/jetpack/compose",
                )
                HorizontalDivider(color = palette.separator, modifier = Modifier.padding(vertical = 10.dp))
                CreditRow(
                    name = "Linux eBPF / libbpf & Root 生态",
                    license = "LGPL / BSD",
                    desc = "感谢 libbpf 及 KernelSU / APatch / Magisk 社区基础设施",
                    url = "https://github.com/libbpf/libbpf",
                )
            }
        }
    }
}

@Composable
private fun AboutLinkRow(title: String, subtitle: String, url: String, showDivider: Boolean) {
    val palette = LocalFreezerPalette.current
    val context = LocalContext.current
    Column {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(ContinuousRoundedRectangle(16.dp))
                .clickable { runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) } }
                .padding(horizontal = 12.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, color = palette.content)
                Text(subtitle, style = MaterialTheme.typography.labelSmall, color = palette.secondaryContent)
            }
            Icon(Icons.AutoMirrored.Rounded.OpenInNew, null, tint = palette.accent, modifier = Modifier.size(16.dp))
        }
        if (showDivider) {
            HorizontalDivider(color = palette.separator, modifier = Modifier.padding(horizontal = 12.dp))
        }
    }
}

@Composable
private fun CreditRow(name: String, license: String, desc: String, url: String) {
    val palette = LocalFreezerPalette.current
    val context = LocalContext.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) } },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = palette.content)
                Text(license, style = MaterialTheme.typography.labelSmall, color = palette.accent, fontWeight = FontWeight.Medium)
            }
            Spacer(Modifier.height(2.dp))
            Text(desc, style = MaterialTheme.typography.bodySmall, color = palette.secondaryContent)
        }
        Spacer(Modifier.width(8.dp))
        Icon(Icons.AutoMirrored.Rounded.OpenInNew, null, tint = palette.accent, modifier = Modifier.size(16.dp))
    }
}

@Composable
fun LegalSheet(visible: Boolean, onDismiss: () -> Unit) {
    val palette = LocalFreezerPalette.current
    FreezerModalSheet(visible = visible, title = "版权与免责声明", onDismiss = onDismiss) {
        item {
            LiquidGlassCard(radius = 22.dp, contentPadding = 16.dp) {
                Text("原创版权声明", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = palette.content)
                Spacer(Modifier.height(6.dp))
                Text(COPYRIGHT_TEXT, style = MaterialTheme.typography.bodySmall, lineHeight = 21.sp, color = palette.secondaryContent)
            }
        }
        item {
            LiquidGlassCard(radius = 22.dp, contentPadding = 16.dp) {
                Text("第三方开源组件声明", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = palette.content)
                Spacer(Modifier.height(6.dp))
                Text(
                    "本应用使用了基于 Apache License 2.0 协议发布的开源库（包括 Kyant0/AndroidLiquidGlass、Kyant0/Capsule、AndroidX Jetpack Compose 等），相关组件保留其原作者版权与开源协议声明。",
                    style = MaterialTheme.typography.bodySmall,
                    lineHeight = 21.sp,
                    color = palette.secondaryContent,
                )
            }
        }
        item {
            LiquidGlassCard(radius = 22.dp, contentPadding = 16.dp) {
                Text("隐私承诺与免责条款", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = palette.content)
                Spacer(Modifier.height(6.dp))
                Text(
                    "1. 本地优先：所有功耗曲线、进程状态与日志仅保存在您的设备本地，绝不收集或上传个人隐私信息。\n\n" +
                        "2. 安全护栏：系统关键组件已在底层硬编码保护，不修改任何系统分区；如遇异常可一键全部解冻或卸载重启恢复。\n\n" +
                        "3. 风险提示：Root 操作具有系统级权限，请仅通过官方渠道下载并使用，您需自行承担因不当配置带来的潜在风险。",
                    style = MaterialTheme.typography.bodySmall,
                    lineHeight = 21.sp,
                    color = palette.secondaryContent,
                )
            }
        }
    }
}
