package dev.freezerx.app.ui

import android.app.Activity
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.UserHandle
import android.os.UserManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.kyant.capsule.ContinuousRoundedRectangle
import dev.freezerx.app.channel.ClientChannel
import dev.freezerx.app.channel.LinkState
import dev.freezerx.app.power.PowerMonitor
import dev.freezerx.app.power.PowerMonitorService
import dev.freezerx.app.root.RootFreezerController
import dev.freezerx.app.update.UpdateChecker
import dev.freezerx.app.update.UpdateInfo
import dev.freezerx.common.ipc.CommandType
import dev.freezerx.common.ipc.ControlCommand
import io.github.neoruaa.glasmio.core.GlasmioTheme
import io.github.neoruaa.glasmio.core.IosTypography
import io.github.neoruaa.glasmio.glass.GlassSurface
import io.github.neoruaa.glasmio.glass.GlasmioBackdropHost
import io.github.neoruaa.glasmio.glass.LocalBlurBackdrop
import io.github.neoruaa.glasmio.glass.NavigationGlassMaterial
import io.github.neoruaa.glasmio.glass.glassBackdropSource
import io.github.neoruaa.glasmio.glass.rememberDetachedSharedGlassBackdrop
import io.github.neoruaa.glasmio.glass.rememberSharedGlassBackdrop
import io.github.neoruaa.glasmio.glass.render.Backdrop
import io.github.neoruaa.glasmio.glass.render.backdrops.rememberLayerBackdrop
import io.github.neoruaa.glasmio.glass.render.configureGlassDynamicRange
import io.github.neoruaa.glasmio.glass.trackBackdropPosition
import io.github.neoruaa.glasmio.icons.SfIcon
import io.github.neoruaa.glasmio.icons.SfSymbol
import io.github.neoruaa.glasmio.scaffold.GlasmioAdaptiveNavigationDefaults
import io.github.neoruaa.glasmio.scaffold.glasmioNavigationBarStyle
import io.github.neoruaa.glasmio.ui.GlasmioAlertButtonRole
import io.github.neoruaa.glasmio.ui.GlasmioAlertButtonSpec
import io.github.neoruaa.glasmio.ui.GlasmioAlertDialog
import io.github.neoruaa.glasmio.ui.GlasmioIconButton
import io.github.neoruaa.glasmio.ui.GlasmioNavigationBar
import io.github.neoruaa.glasmio.ui.GlasmioNavigationBarStyle
import io.github.neoruaa.glasmio.ui.GlasmioTabItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

/** One entry of the app list: a package as installed for one Android user. */
data class InstalledApp(
    val packageName: String,
    val label: String,
    val userId: Int,
    val isSystem: Boolean,
    val isEnabled: Boolean,
)

/** In-memory cache of app icons and labels so scrolling lists stays smooth. */
object AppVisualCache {
    private val icons = ConcurrentHashMap<String, ImageBitmap>()
    private val labels = ConcurrentHashMap<String, String>()

    fun labelOf(pm: PackageManager, packageName: String): String = labels.getOrPut(packageName) {
        runCatching {
            val info = pm.getApplicationInfo(packageName, 0)
            pm.getApplicationLabel(info).toString()
        }.getOrDefault(packageName)
    }

    fun iconOf(pm: PackageManager, packageName: String): ImageBitmap? {
        icons[packageName]?.let { return it }
        return runCatching {
            val drawable = pm.getApplicationIcon(packageName)
            drawableToBitmap(drawable, 96).asImageBitmap().also { icons[packageName] = it }
        }.getOrNull()
    }

    private fun drawableToBitmap(drawable: Drawable, sizePx: Int): Bitmap {
        if (drawable is BitmapDrawable && drawable.bitmap != null) {
            return Bitmap.createScaledBitmap(drawable.bitmap, sizePx, sizePx, true)
        }
        val bitmap = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        drawable.setBounds(0, 0, canvas.width, canvas.height)
        drawable.draw(canvas)
        return bitmap
    }
}

@Composable
fun AppIconBadge(packageName: String, label: String, size: Dp = 40.dp) {
    val context = LocalContext.current
    var bitmap by remember(packageName) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(packageName) {
        bitmap = withContext(Dispatchers.IO) { AppVisualCache.iconOf(context.packageManager, packageName) }
    }
    val shape = ContinuousRoundedRectangle((size.value * 0.26f).dp)
    val loaded = bitmap
    if (loaded != null) {
        Image(bitmap = loaded, contentDescription = label, modifier = Modifier.size(size).clip(shape))
    } else {
        Box(
            modifier = Modifier
                .size(size)
                .clip(shape)
                .background(GlasmioTheme.colors.accent.copy(alpha = 0.16f)),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = label.firstOrNull()?.uppercase() ?: "?",
                style = IosTypography.footnote,
                fontWeight = FontWeight.SemiBold,
                color = GlasmioTheme.colors.accent,
            )
        }
    }
}

class AppListSource(private val activity: Activity) {
    private val launcherApps = activity.getSystemService(LauncherApps::class.java)

    fun profiles(): List<UserHandle> {
        val userManager = activity.getSystemService(UserManager::class.java)
        return launcherApps.profiles.sortedBy { userManager.getSerialNumberForUser(it) }
    }

    fun apps(profile: UserHandle): List<InstalledApp> {
        val pm = activity.packageManager
        val uid = userIdOf(profile)
        return installedApplications(pm, uid).map { info ->
            InstalledApp(
                packageName = info.packageName,
                label = runCatching { pm.getApplicationLabel(info).toString() }.getOrDefault(info.packageName),
                userId = uid,
                isSystem = info.flags and ApplicationInfo.FLAG_SYSTEM != 0,
                isEnabled = info.enabled,
            )
        }.sortedBy { it.label.lowercase() }
    }

    private fun installedApplications(pm: PackageManager, userId: Int): List<ApplicationInfo> {
        val arguments: Array<Any?> = if (Build.VERSION.SDK_INT >= 33) {
            arrayOf(PackageManager.ApplicationInfoFlags.of(0), userId)
        } else {
            arrayOf(0, userId)
        }
        val method = pm.javaClass.methods.firstOrNull {
            it.name == "getInstalledApplicationsAsUser" && it.parameterTypes.size == 2 &&
                it.parameterTypes[1] == Int::class.javaPrimitiveType
        }
        val hidden = method?.let {
            @Suppress("UNCHECKED_CAST")
            runCatching { it.invoke(pm, *arguments) as? List<ApplicationInfo> }.getOrNull()
        }
        if (hidden != null) return hidden
        return if (userId == 0) pm.getInstalledApplications(0) else emptyList()
    }
}

internal fun userIdOf(handle: UserHandle): Int =
    runCatching { UserHandle::class.java.getMethod("getIdentifier").invoke(handle) as Int }.getOrElse { handle.hashCode() }

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        configureGlassDynamicRange(window, false)
        val systemBarStyle = SystemBarStyle.auto(
            android.graphics.Color.TRANSPARENT,
            android.graphics.Color.TRANSPARENT,
        )
        enableEdgeToEdge(statusBarStyle = systemBarStyle, navigationBarStyle = systemBarStyle)
        val monitor = PowerMonitor.get(this)
        val rootController = RootFreezerController.get(this)
        val appearanceStore = AppearanceStore.get(this)
        if (OnboardingPrefs.isCompleted(this)) {
            rootController.startAsync()
        }
        if (monitor.state.value.notificationEnabled) {
            runCatching { PowerMonitorService.start(this) }
        }
        setContent {
            val appearanceMode by appearanceStore.mode.collectAsStateWithLifecycle()
            val wallpaperPreset by appearanceStore.wallpaper.collectAsStateWithLifecycle()
            FreezerXTheme(appearanceMode, wallpaperPreset) {
                AppRoot(AppListSource(this), monitor, rootController, appearanceStore, appearanceMode, wallpaperPreset)
            }
        }
    }
}

private enum class Page(val title: String, val header: String, val symbol: SfSymbol, val selectedSymbol: SfSymbol) {
    Overview("中枢", "FreezerX", SfSymbol.House, SfSymbol.HouseFilled),
    Power("能效", "能效中心", SfSymbol.Waveform, SfSymbol.Sparkles),
    Apps("托管", "应用托管", SfSymbol.SquareStack, SfSymbol.SquareStackFilled),
    Settings("偏好", "偏好设置", SfSymbol.Gearshape, SfSymbol.Settings),
}

@Composable
fun AppRoot(
    apps: AppListSource,
    monitor: PowerMonitor,
    rootController: RootFreezerController,
    appearanceStore: AppearanceStore,
    appearanceMode: AppearanceMode,
    wallpaperPreset: WallpaperPreset,
) {
    val context = LocalContext.current
    val licenseManager = remember { dev.freezerx.app.license.LicenseManager.get(context) }
    val licenseState by licenseManager.state.collectAsStateWithLifecycle()
    var onboardingDone by remember { mutableStateOf(OnboardingPrefs.isCompleted(context)) }
    val channel = remember { ClientChannel.get() }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var page by remember { mutableStateOf(Page.Overview) }
    var visitedPages by remember { mutableStateOf(setOf(Page.Overview)) }
    val snapshot by channel.snapshot.collectAsStateWithLifecycle()
    val logs by channel.logs.collectAsStateWithLifecycle()
    val link by channel.link.collectAsStateWithLifecycle()
    val config by channel.config.collectAsStateWithLifecycle()
    val power by monitor.state.collectAsStateWithLifecycle()
    val wakeLeaderboard by rootController.wakeLeaderboard.collectAsStateWithLifecycle()
    val chargingRelax by rootController.chargingRelax.collectAsStateWithLifecycle()
    val dryRun by rootController.dryRun.collectAsStateWithLifecycle()
    val socialPushPackages by rootController.socialPushPackages.collectAsStateWithLifecycle()
    var availableUpdate by remember { mutableStateOf<UpdateInfo?>(null) }
    var lastBackPressTs by remember { mutableLongStateOf(0L) }

    // Preload installed apps asynchronously on Dispatchers.IO so switching to the Apps tab NEVER stutters!
    val profiles = remember { apps.profiles() }
    var cachedAppsByProfile by remember { mutableStateOf<Map<Int, List<InstalledApp>>>(emptyMap()) }
    LaunchedEffect(profiles) {
        val loaded = withContext(Dispatchers.IO) {
            val pm = context.packageManager
            profiles.associate { handle ->
                val uid = userIdOf(handle)
                val safeList = apps.apps(handle).filter { app ->
                    if (!app.isSystem) true
                    else !RootFreezerController.isCoreProtected(app.packageName) &&
                        pm.getLaunchIntentForPackage(app.packageName) != null
                }
                uid to safeList
            }
        }
        cachedAppsByProfile = loaded
    }

    val dark = LocalFreezerDark.current
    val view = LocalView.current
    SideEffect {
        val window = (view.context as? Activity)?.window ?: return@SideEffect
        val insets = WindowCompat.getInsetsController(window, view)
        insets.isAppearanceLightStatusBars = !dark
        insets.isAppearanceLightNavigationBars = !dark
    }

    fun selectPage(target: Page) {
        visitedPages = visitedPages + target
        page = target
    }

    fun triggerThawAll() {
        rootController.thawAll()
        Toast.makeText(context, "已一键全部解冻（60 秒内暂缓回冻）", Toast.LENGTH_SHORT).show()
    }

    BackHandler {
        if (page != Page.Overview) {
            selectPage(Page.Overview)
        } else {
            val now = System.currentTimeMillis()
            if (now - lastBackPressTs <= 2_000L) {
                (context as? Activity)?.finish()
            } else {
                lastBackPressTs = now
                Toast.makeText(context, "再按一次返回退出 FreezerX", Toast.LENGTH_SHORT).show()
            }
        }
    }

    LaunchedEffect(Unit) {
        UpdateChecker.check(context, force = false).onSuccess { info ->
            if (info != null) availableUpdate = info
        }
    }

    if (!onboardingDone) {
        OnboardingFlow(
            rootController = rootController,
            onSelectPreset = { preset ->
                channel.updateConfig { it.copy(global = preset.applyTo(it.global)) }
            },
            onFinish = { onboardingDone = true },
        )
        return
    }

    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                channel.send(ControlCommand(CommandType.SYNC))
                channel.refreshLink()
                monitor.sampleNow()
                delay(3_000)
            }
        }
    }

    val navigationBackdrop = rememberLayerBackdrop()
    val compactProgress = remember { mutableFloatStateOf(0f) }

    val bottomBarStyle = glasmioNavigationBarStyle()
    val bottomSafeInsets = WindowInsets.navigationBars.union(WindowInsets.displayCutout.only(WindowInsetsSides.Bottom))
    val bottomBarInsets = if (bottomBarStyle == GlasmioNavigationBarStyle.Horizontal) {
        bottomSafeInsets.only(WindowInsetsSides.Bottom)
    } else {
        bottomSafeInsets
    }
    val bottomBarMargin = 10.dp
    val bottomContentPadding = bottomBarInsets.asPaddingValues().calculateBottomPadding() +
        bottomBarStyle.surfaceHeight + bottomBarMargin + 22.dp
    val horizontalMargin = if (bottomBarStyle == GlasmioNavigationBarStyle.Horizontal) {
        GlasmioAdaptiveNavigationDefaults.HorizontalLayoutSideMargin
    } else {
        GlasmioAdaptiveNavigationDefaults.PortraitLayoutSideMargin
    }

    val tabItems = remember(page) {
        Page.entries.map { p ->
            GlasmioTabItem(
                key = p,
                label = p.title,
                symbol = if (p == page) p.selectedSymbol else p.symbol,
            )
        }
    }

    GlasmioBackdropHost(
        modifier = Modifier.fillMaxSize(),
        sampledContentClipped = true,
        sampledContent = { source ->
            // Static organic silk/glass wallpaper recorded into `source` so every GlassSurface
            // card across the entire app refracts the wallpaper at locked 120fps!
            FreezerWallpaperCanvas(
                preset = wallpaperPreset,
                dark = dark,
                modifier = Modifier
                    .fillMaxSize()
                    .drawWithContent {
                        if (drawContext.graphicsLayer === source.graphicsLayer) drawContent()
                    }
                    .graphicsLayer(),
            )
        },
        overlayContent = { wallpaperSource ->
            val bottomBackdrop = rememberSharedGlassBackdrop(navigationBackdrop, navigationBackdrop)
            val modalBackdrop = rememberDetachedSharedGlassBackdrop(bottomBackdrop) { true }

            CompositionLocalProvider(LocalBlurBackdrop provides modalBackdrop) {
                Box(Modifier.fillMaxSize()) {
                    // CRITICAL: glassBackdropSource MUST come BEFORE drawLayer(wallpaperSource)
                    // so navigationBackdrop records the FULL opaque wallpaper + scrolled cards,
                    // preventing transparent-black (#00000000) dark patches on the top pill and bottom dock!
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .glassBackdropSource(navigationBackdrop)
                            .trackBackdropPosition(navigationBackdrop)
                            .drawWithContent {
                                drawLayer(wallpaperSource.graphicsLayer)
                                drawContent()
                            },
                    ) {
                        // Retained tabs: once visited, keep alive with alpha/zIndex so tab switching is instant & 0-lag
                        if (Page.Overview in visitedPages) {
                            val active = page == Page.Overview
                            Box(
                                Modifier
                                    .fillMaxSize()
                                    .zIndex(if (active) 1f else 0f)
                                    .graphicsLayer { alpha = if (active) 1f else 0f },
                            ) {
                                OverviewScreen(
                                    snapshot = snapshot,
                                    link = link,
                                    config = config,
                                    power = power,
                                    chargingRelax = chargingRelax,
                                    bottomPadding = bottomContentPadding,
                                    onToggleMaster = { enabled ->
                                        channel.updateConfig { it.copy(global = it.global.copy(masterEnabled = enabled)) }
                                    },
                                    onSelectPreset = { preset ->
                                        if (!licenseState.hasProAccess && preset == dev.freezerx.common.config.GlobalPreset.EXTREME) {
                                            selectPage(Page.Settings)
                                        } else {
                                            channel.updateConfig { it.copy(global = preset.applyTo(it.global)) }
                                        }
                                    },
                                    socialPushPackages = socialPushPackages,
                                    onToggleSocialPush = { pkg, on ->
                                        if (on && !licenseState.hasProAccess) {
                                            selectPage(Page.Settings)
                                        } else {
                                            rootController.setSocialPushMode(pkg, on)
                                        }
                                    },
                                    onRequestRoot = { rootController.requestRootAndStart() },
                                    onThawAll = ::triggerThawAll,
                                    onOpenPower = { selectPage(Page.Power) },
                                    onOpenApps = { selectPage(Page.Apps) },
                                )
                            }
                        }

                        if (Page.Power in visitedPages) {
                            val active = page == Page.Power
                            Box(
                                Modifier
                                    .fillMaxSize()
                                    .zIndex(if (active) 1f else 0f)
                                    .graphicsLayer { alpha = if (active) 1f else 0f },
                            ) {
                                PowerScreen(
                                    power = power,
                                    monitor = monitor,
                                    wakeLeaderboard = wakeLeaderboard,
                                    bottomPadding = bottomContentPadding,
                                )
                            }
                        }

                        if (Page.Apps in visitedPages) {
                            val active = page == Page.Apps
                            Box(
                                Modifier
                                    .fillMaxSize()
                                    .zIndex(if (active) 1f else 0f)
                                    .graphicsLayer { alpha = if (active) 1f else 0f },
                            ) {
                                AppsScreen(
                                    profiles = profiles,
                                    cachedAppsByProfile = cachedAppsByProfile,
                                    snapshot = snapshot,
                                    config = config,
                                    bottomPadding = bottomContentPadding,
                                    update = { transform -> channel.updateConfig(transform) },
                                    send = { cmd -> channel.send(cmd) },
                                )
                            }
                        }

                        if (Page.Settings in visitedPages) {
                            val active = page == Page.Settings
                            Box(
                                Modifier
                                    .fillMaxSize()
                                    .zIndex(if (active) 1f else 0f)
                                    .graphicsLayer { alpha = if (active) 1f else 0f },
                            ) {
                                SettingsScreen(
                                    config = config,
                                    logs = logs,
                                    power = power,
                                    monitor = monitor,
                                    appearanceMode = appearanceMode,
                                    wallpaperPreset = wallpaperPreset,
                                    appearanceStore = appearanceStore,
                                    rootController = rootController,
                                    licenseState = licenseState,
                                    licenseManager = licenseManager,
                                    chargingRelax = chargingRelax,
                                    dryRun = dryRun,
                                    bottomPadding = bottomContentPadding,
                                    onToggleChargingRelax = { rootController.setChargingRelax(it) },
                                    onToggleDryRun = { rootController.setDryRun(it) },
                                    onThawAll = ::triggerThawAll,
                                    channel = channel,
                                )
                            }
                        }
                    }

                    // Soft top status-bar gradient scrim so scrolled card text fades cleanly under the clock & icons
                    val scrimColor = if (dark) Color(0xFF0E1014) else wallpaperPreset.lightPalette.first()
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .fillMaxWidth()
                            .height(104.dp)
                            .background(
                                Brush.verticalGradient(
                                    colors = listOf(
                                        scrimColor.copy(alpha = if (dark) 0.88f else 0.90f),
                                        scrimColor.copy(alpha = if (dark) 0.45f else 0.48f),
                                        Color.Transparent,
                                    ),
                                ),
                            ),
                    )

                    // Minimalist iOS 27 Floating Top Controls (Status pill + quick Day/Night glass button)
                    Row(
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .fillMaxWidth()
                            .statusBarsPadding()
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        LiveStatusPill(
                            link = link,
                            active = config.global.masterEnabled,
                            ebpf = snapshot?.kernel?.connected == true,
                            backdrop = bottomBackdrop,
                            onClick = { if (link != LinkState.CONNECTED) rootController.requestRootAndStart() },
                        )
                        GlasmioIconButton(
                            onClick = {
                                appearanceStore.setMode(if (dark) AppearanceMode.LIGHT else AppearanceMode.DARK)
                            },
                        ) {
                            SfIcon(if (dark) "sun.max" else "moon", if (dark) "浅色模式" else "深色模式")
                        }
                    }

                    // Native iOS 27 Liquid Glass Floating Bottom Navigation Bar
                    GlasmioNavigationBar(
                        items = tabItems,
                        selectedKey = page,
                        onSelected = ::selectPage,
                        onReselect = {},
                        onExpand = {},
                        compactProgress = compactProgress,
                        compactSize = 48.dp,
                        backdrop = bottomBackdrop,
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .padding(horizontal = horizontalMargin)
                            .padding(bottom = bottomBarMargin)
                            .windowInsetsPadding(bottomBarInsets),
                    )

                    // Native Glasmio Alert Dialog for App Updates
                    val upd = availableUpdate
                    GlasmioAlertDialog(
                        visible = upd != null,
                        onDismissRequest = { availableUpdate = null },
                        title = upd?.let { "发现新版本 v${it.versionName}" } ?: "",
                        message = upd?.let {
                            "当前版本 v${UpdateChecker.currentVersionName(context)}\n\n${it.changelog}"
                        },
                        buttons = listOf(
                            GlasmioAlertButtonSpec("暂不更新", { availableUpdate = null }, GlasmioAlertButtonRole.Cancel),
                            GlasmioAlertButtonSpec("忽略此版", {
                                upd?.let { UpdateChecker.ignoreVersion(context, it.versionName) }
                                availableUpdate = null
                            }),
                            GlasmioAlertButtonSpec("前往下载", {
                                val url = upd?.downloadUrl
                                availableUpdate = null
                                if (url != null) {
                                    runCatching {
                                        context.startActivity(
                                            Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                                        )
                                    }
                                }
                            }),
                        ),
                    )
                }
            }
        },
    )
}

@Composable
private fun LiveStatusPill(
    link: LinkState,
    active: Boolean,
    ebpf: Boolean,
    backdrop: Backdrop,
    onClick: () -> Unit,
) {
    val (color, label) = when {
        link == LinkState.CONNECTED && active && ebpf -> Color(0xFF10B981) to "eBPF 运行中"
        link == LinkState.CONNECTED && active -> Color(0xFF10B981) to "Root 运行中"
        link == LinkState.CONNECTED -> Color(0xFFF59E0B) to "已暂停"
        else -> GlasmioTheme.colors.accent to "授权 Root"
    }
    val pulse = rememberInfiniteTransition(label = "pulse")
    val alpha by pulse.animateFloat(
        initialValue = 0.45f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(950), RepeatMode.Reverse),
        label = "dotAlpha",
    )
    GlassSurface(
        backdrop = backdrop,
        shape = CircleShape,
        material = NavigationGlassMaterial.RegularSmall,
        onClick = onClick,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 13.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier
                    .size(7.dp)
                    .alpha(if (link == LinkState.CONNECTED && active) alpha else 1f)
                    .clip(CircleShape)
                    .background(color),
            )
            Spacer(Modifier.width(7.dp))
            Text(
                text = label,
                style = IosTypography.footnote,
                color = color,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}
