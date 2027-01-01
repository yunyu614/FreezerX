package dev.freezerx.app.ui

import android.app.Activity
import android.content.Context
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
import android.util.LruCache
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
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.DarkMode
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material.icons.outlined.LightMode
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.kyant.capsule.ContinuousRoundedRectangle
import dev.freezerx.app.channel.ClientChannel
import dev.freezerx.app.channel.LinkState
import dev.freezerx.app.power.PowerMonitor
import dev.freezerx.app.power.PowerMonitorService
import dev.freezerx.app.root.RootFreezerController
import dev.freezerx.app.update.UpdateChecker
import dev.freezerx.app.update.UpdateInfo
import dev.freezerx.common.config.HostingProfile
import dev.freezerx.common.ipc.CommandType
import dev.freezerx.common.ipc.ControlCommand
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.runtime.rememberCoroutineScope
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
    private val icons = LruCache<String, ImageBitmap>(160)
    private val labels = ConcurrentHashMap<String, String>()

    fun peekLabel(packageName: String): String? = labels[packageName]

    fun labelOf(pm: PackageManager, packageName: String): String = labels.getOrPut(packageName) {
        runCatching {
            val info = pm.getApplicationInfo(packageName, 0)
            pm.getApplicationLabel(info).toString()
        }.getOrDefault(packageName)
    }

    fun peekIcon(packageName: String): ImageBitmap? = synchronized(icons) { icons.get(packageName) }

    fun iconOf(pm: PackageManager, packageName: String): ImageBitmap? {
        peekIcon(packageName)?.let { return it }
        return runCatching {
            val drawable = pm.getApplicationIcon(packageName)
            drawableToBitmap(drawable, 96).asImageBitmap().also { bmp ->
                synchronized(icons) { icons.put(packageName, bmp) }
            }
        }.getOrNull()
    }

    fun clearIcons() {
        synchronized(icons) { icons.evictAll() }
    }

    private fun drawableToBitmap(drawable: Drawable, sizePx: Int): Bitmap {
        if (drawable is BitmapDrawable) {
            val src = drawable.bitmap
            if (src != null && !src.isRecycled && src.config != Bitmap.Config.HARDWARE && src.width > 0 && src.height > 0) {
                return Bitmap.createScaledBitmap(src, sizePx, sizePx, true)
            }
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
    val palette = LocalFreezerPalette.current
    var bitmap by remember(packageName) { mutableStateOf(AppVisualCache.peekIcon(packageName)) }
    if (bitmap == null) {
        LaunchedEffect(packageName) {
            bitmap = withContext(Dispatchers.IO) { AppVisualCache.iconOf(context.packageManager, packageName) }
        }
    }
    val shape = remember(size) { ContinuousRoundedRectangle((size.value * 0.26f).dp) }
    val loaded = bitmap
    if (loaded != null) {
        Image(bitmap = loaded, contentDescription = label, modifier = Modifier.size(size).clip(shape))
    } else {
        Box(
            modifier = Modifier
                .size(size)
                .clip(shape)
                .background(palette.accent.copy(alpha = 0.16f)),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = label.firstOrNull()?.uppercase() ?: "?",
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                color = palette.accent,
            )
        }
    }
}

@Composable
fun rememberAppLabel(packageName: String): String {
    val context = LocalContext.current
    var label by remember(packageName) {
        mutableStateOf(AppVisualCache.peekLabel(packageName) ?: packageName)
    }
    LaunchedEffect(packageName) {
        if (AppVisualCache.peekLabel(packageName) == null) {
            label = withContext(Dispatchers.IO) {
                AppVisualCache.labelOf(context.packageManager, packageName)
            }
        }
    }
    return label
}

class AppListSource(context: Context) {
    private val appContext = context.applicationContext
    private val launcherApps = appContext.getSystemService(LauncherApps::class.java)

    fun profiles(): List<UserHandle> {
        val userManager = appContext.getSystemService(UserManager::class.java)
        return launcherApps.profiles.sortedBy { userManager.getSerialNumberForUser(it) }
    }

    fun apps(profile: UserHandle): List<InstalledApp> {
        val pm = appContext.packageManager
        val uid = userIdOf(profile)
        val fromHidden = installedApplications(pm, uid)
        if (fromHidden.isNotEmpty()) {
            return fromHidden.map { info ->
                InstalledApp(
                    packageName = info.packageName,
                    label = runCatching { pm.getApplicationLabel(info).toString() }.getOrDefault(info.packageName),
                    userId = uid,
                    isSystem = info.flags and ApplicationInfo.FLAG_SYSTEM != 0,
                    isEnabled = info.enabled,
                )
            }.sortedBy { it.label.lowercase() }
        }
        // Secondary user / dual-app (e.g. User 999 / Work Profile): getInstalledApplicationsAsUser
        // throws SecurityException without INTERACT_ACROSS_USERS_FULL on Android 12+.
        // Use official LauncherApps.getActivityList(null, profile) as public non-root fallback.
        if (uid != 0) {
            val activities = runCatching { launcherApps.getActivityList(null, profile) }.getOrDefault(emptyList())
            val seen = HashSet<String>()
            return activities.mapNotNull { act ->
                val info = act.applicationInfo
                if (!seen.add(info.packageName)) return@mapNotNull null
                val label = runCatching { act.label.toString() }
                    .getOrNull()?.takeIf { it.isNotBlank() }
                    ?: runCatching { pm.getApplicationLabel(info).toString() }.getOrDefault(info.packageName)
                InstalledApp(
                    packageName = info.packageName,
                    label = label,
                    userId = uid,
                    isSystem = info.flags and ApplicationInfo.FLAG_SYSTEM != 0,
                    isEnabled = info.enabled,
                )
            }.sortedBy { it.label.lowercase() }
        }
        return emptyList()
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
        val systemBarStyle = SystemBarStyle.auto(
            android.graphics.Color.TRANSPARENT,
            android.graphics.Color.TRANSPARENT,
        )
        enableEdgeToEdge(statusBarStyle = systemBarStyle, navigationBarStyle = systemBarStyle)
        val monitor = PowerMonitor.get(this)
        val rootController = RootFreezerController.get(this)
        val appearanceStore = AppearanceStore.get(this)
        val appListSource = AppListSource(this)
        if (OnboardingPrefs.isCompleted(this)) {
            rootController.startAsync()
        }
        handleShortcutIntent(intent, rootController)
        if (monitor.state.value.notificationEnabled || monitor.state.value.overlayEnabled) {
            runCatching { PowerMonitorService.start(this) }
        }
        setContent {
            val appearanceMode by appearanceStore.mode.collectAsStateWithLifecycle()
            val wallpaperPreset by appearanceStore.wallpaper.collectAsStateWithLifecycle()
            FreezerXTheme(appearanceMode, wallpaperPreset) {
                AppRoot(appListSource, monitor, rootController, appearanceStore, appearanceMode, wallpaperPreset)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleShortcutIntent(intent, RootFreezerController.get(this))
    }

    private fun handleShortcutIntent(intent: Intent?, rootController: RootFreezerController) {
        val action = intent?.action ?: return
        if (!action.startsWith("dev.freezerx.app.ACTION_SHORTCUT_")) return
        // Only allow silent execution when the caller is explicitly verified as self/home/system;
        // if caller is null or an untrusted third-party app, require explicit user confirmation dialog.
        val caller = if (Build.VERSION.SDK_INT >= 34) {
            runCatching { launchedFromPackage }.getOrNull()
        } else {
            callingPackage
        }
        val homePkg = runCatching {
            val hi = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            packageManager.resolveActivity(hi, 0)?.activityInfo?.packageName
        }.getOrNull()
        val trustedCaller = !caller.isNullOrBlank() &&
            (caller == packageName || caller == homePkg || caller == "android" || caller == "com.android.systemui")
        if (!trustedCaller) {
            pendingShortcutAction.value = action
            return
        }
        executeShortcutAction(this, action, rootController)
    }

    companion object {
        internal val pendingShortcutAction = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)

        internal fun executeShortcutAction(context: Context, action: String, rootController: RootFreezerController) {
            when (action) {
                "dev.freezerx.app.ACTION_SHORTCUT_FREEZE_BG" -> {
                    rootController.freezeAllBackgroundNow()
                    Toast.makeText(context, "正在冻结全部非白名单后台", Toast.LENGTH_SHORT).show()
                }
                "dev.freezerx.app.ACTION_SHORTCUT_THAW_ALL" -> {
                    rootController.thawAll()
                    Toast.makeText(context, "已触发一键全部解冻", Toast.LENGTH_SHORT).show()
                }
                "dev.freezerx.app.ACTION_SHORTCUT_EXTREME" -> {
                    ClientChannel.get().updateConfig { it.copy(global = dev.freezerx.common.config.GlobalPreset.EXTREME.applyTo(it.global)) }
                    Toast.makeText(context, "已切换为「极致续航」省电方案", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= TRIM_MEMORY_UI_HIDDEN) {
            AppVisualCache.clearIcons()
        }
    }
}

private enum class Page(val title: String) {
    Overview("中枢"),
    Power("能效"),
    Apps("托管"),
    Settings("偏好"),
}

private fun pageIcon(page: Page, selected: Boolean): ImageVector = when (page) {
    Page.Overview -> if (selected) Icons.Rounded.GridView else Icons.Outlined.GridView
    Page.Power -> if (selected) Icons.Rounded.Bolt else Icons.Outlined.Bolt
    Page.Apps -> if (selected) Icons.Rounded.Layers else Icons.Outlined.Layers
    Page.Settings -> if (selected) Icons.Rounded.Settings else Icons.Outlined.Settings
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
    var page by rememberSaveable { mutableStateOf(Page.Overview) }
    var visitedPages by remember { mutableStateOf(setOf(Page.Overview, page)) }
    LaunchedEffect(page) {
        if (page !in visitedPages) visitedPages = visitedPages + page
    }
    val pendingShortcut by MainActivity.pendingShortcutAction.collectAsStateWithLifecycle()
    val snapshot by channel.snapshot.collectAsStateWithLifecycle()
    val logs by channel.logs.collectAsStateWithLifecycle()
    val link by channel.link.collectAsStateWithLifecycle()
    val config by channel.config.collectAsStateWithLifecycle()
    val power by monitor.state.collectAsStateWithLifecycle()
    val wakeLeaderboard by rootController.wakeLeaderboard.collectAsStateWithLifecycle()
    val blockedWakesToday by rootController.blockedWakesToday.collectAsStateWithLifecycle()
    val rootEnv by rootController.rootEnv.collectAsStateWithLifecycle()
    val dualUserApps by rootController.dualUserApps.collectAsStateWithLifecycle()
    val chargingRelax by rootController.chargingRelax.collectAsStateWithLifecycle()
    val dryRun by rootController.dryRun.collectAsStateWithLifecycle()
    val socialPushPackages by rootController.socialPushPackages.collectAsStateWithLifecycle()
    var availableUpdate by remember { mutableStateOf<UpdateInfo?>(null) }
    var showUpdateDialog by remember { mutableStateOf(false) }
    var showHelperUpdatePrompt by remember { mutableStateOf(false) }
    var confirmThawAll by remember { mutableStateOf(false) }
    var scrollToTopEpochs by remember { mutableStateOf<Map<Page, Int>>(emptyMap()) }
    var appsFilterSignal by remember { mutableStateOf<Pair<Int, AppCategoryFilter?>>(0 to null) }
    var openActivationEpoch by remember { mutableIntStateOf(0) }
    var lastBackPressTs by remember { mutableLongStateOf(0L) }

    // Preload installed apps asynchronously on Dispatchers.IO and auto-reload after onboarding or returning from system permission settings
    val profiles = remember { apps.profiles() }
    var cachedAppsByProfile by remember { mutableStateOf<Map<Int, List<InstalledApp>>>(emptyMap()) }
    var appReloadEpoch by remember { mutableIntStateOf(0) }

    LaunchedEffect(profiles, onboardingDone, appReloadEpoch) {
        val loaded = withContext(Dispatchers.IO) {
            val pm = context.packageManager
            profiles.associate { handle ->
                val uid = userIdOf(handle)
                val safeList = apps.apps(handle).filter { app ->
                    if (!app.isSystem) true
                    else !RootFreezerController.isCoreProtected(app.packageName) &&
                        (uid != 0 || pm.getLaunchIntentForPackage(app.packageName) != null)
                }
                uid to safeList
            }
        }
        cachedAppsByProfile = loaded
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                rootController.uiForeground = true
                val total = cachedAppsByProfile.values.sumOf { it.size }
                if (total <= 5) appReloadEpoch++
            } else if (event == Lifecycle.Event.ON_PAUSE) {
                rootController.uiForeground = false
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val dark = LocalFreezerDark.current
    val palette = LocalFreezerPalette.current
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

    fun reselectPage(target: Page) {
        val next = (scrollToTopEpochs[target] ?: 0) + 1
        scrollToTopEpochs = scrollToTopEpochs + (target to next)
    }

    fun requestThawAll() {
        confirmThawAll = true
    }

    fun executeThawAll() {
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

    LaunchedEffect(appReloadEpoch) {
        UpdateChecker.check(context, force = false).onSuccess { info ->
            if (info != null) {
                // Non-intrusive: show update banner on Overview; open dialog only when user taps it
                availableUpdate = info
            }
        }
    }

    // Automatically check for new versions (throttled to 12h inside UpdateChecker) without popup interruption
    val foregroundUpdateScope = rememberCoroutineScope()
    DisposableEffect(lifecycle) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                licenseManager.refreshState()
                foregroundUpdateScope.launch {
                    UpdateChecker.check(context, force = false).onSuccess { info ->
                        if (info != null) {
                            availableUpdate = info
                        }
                    }
                }
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(onboardingDone, rootEnv.rootProvider, rootEnv.helperVersionCode) {
        if (!onboardingDone || rootEnv.rootProvider == "未授权") return@LaunchedEffect
        val uiPrefs = context.getSharedPreferences("freezerx_ui_prefs", Context.MODE_PRIVATE)
        val promptKey = "helper_module_update_prompted_v${RootFreezerController.BUNDLED_HELPER_VERSION_CODE}"
        if (!uiPrefs.getBoolean(promptKey, false) &&
            rootEnv.helperVersionCode < RootFreezerController.BUNDLED_HELPER_VERSION_CODE
        ) {
            uiPrefs.edit().putBoolean(promptKey, true).apply()
            showHelperUpdatePrompt = true
        }
    }

    LaunchedEffect(licenseState.isProActive, onboardingDone) {
        if (onboardingDone && licenseState.isProActive) {
            delay(4_000L)
            licenseManager.maybeRunDailyAutoBackup { monitor.exportFullBackupJson() }
        }
    }

    if (!onboardingDone) {
        OnboardingFlow(
            rootController = rootController,
            onSelectPreset = { preset ->
                channel.updateConfig { it.copy(global = preset.applyTo(it.global)) }
            },
            onFinish = {
                onboardingDone = true
                rootController.startAsync()
            },
        )
        return
    }

    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                channel.send(ControlCommand(CommandType.SYNC))
                channel.refreshLink()
                // Avoid duplicate sampling when PowerMonitorService FGS is already ticking
                if (!dev.freezerx.app.power.PowerMonitorService.isRunning) {
                    withContext(Dispatchers.IO) { monitor.sampleNow() }
                }
                delay(3_000)
            }
        }
    }

    // Single lightweight Kyant0 LayerBackdrop recording the opaque wallpaper + scrolled pages
    val pageBackdrop = rememberLayerBackdrop()
    val bottomContentPadding = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() + 98.dp
    val effectiveBackdrop = if (wallpaperPreset == WallpaperPreset.CLASSIC_SOLID) null else pageBackdrop

    CompositionLocalProvider(LocalPageBackdrop provides effectiveBackdrop) {
        Box(Modifier.fillMaxSize()) {
            // Recorded layer: skip offscreen recording in CLASSIC_SOLID mode to save GPU power
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .then(if (effectiveBackdrop != null) Modifier.layerBackdrop(effectiveBackdrop) else Modifier),
            ) {
                FreezerWallpaperCanvas(preset = wallpaperPreset, dark = dark)

                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.TopCenter,
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxHeight()
                            .fillMaxWidth()
                            .widthIn(max = 640.dp),
                    ) {
                        if (Page.Overview in visitedPages) {
                            val active = page == Page.Overview
                            Box(Modifier.fillMaxSize().activeTabSlot(active)) {
                                OverviewScreen(
                                    snapshot = snapshot,
                                    link = link,
                                    config = config,
                                    power = power,
                                    rootEnv = rootEnv,
                                    wakeLeaderboard = wakeLeaderboard,
                                    isActive = active,
                                    chargingRelax = chargingRelax,
                                    dryRun = dryRun,
                                    availableUpdate = availableUpdate,
                                    scrollToTopEpoch = scrollToTopEpochs[Page.Overview] ?: 0,
                                    bottomPadding = bottomContentPadding,
                                    onToggleMaster = { enabled ->
                                        channel.updateConfig { it.copy(global = it.global.copy(masterEnabled = enabled)) }
                                    },
                                    onRequestRoot = { rootController.requestRootAndStart() },
                                    onThawAll = ::requestThawAll,
                                    onFreezePackage = { pkg, uid -> rootController.freezePackageNow(pkg, uid) },
                                    onSetStrictPackage = { pkg, uid ->
                                        val rKey = if (uid > 0) "$pkg@$uid" else pkg
                                        channel.updateConfig { cur ->
                                            val next = cur.rules.toMutableMap()
                                            next[rKey] = HostingProfile.AGGRESSIVE.toAppRule(rKey)
                                            cur.copy(rules = next)
                                        }
                                        rootController.freezePackageNow(pkg, uid)
                                        Toast.makeText(context, "已设为强力省电并立即冻结", Toast.LENGTH_SHORT).show()
                                    },
                                    onOpenUpdate = { showUpdateDialog = true },
                                    onOpenPower = { selectPage(Page.Power) },
                                    onOpenApps = { selectPage(Page.Apps) },
                                    onOpenFrozenApps = {
                                        appsFilterSignal = (appsFilterSignal.first + 1) to AppCategoryFilter.FROZEN
                                        selectPage(Page.Apps)
                                    },
                                )
                            }
                        }

                        if (Page.Power in visitedPages) {
                            val active = page == Page.Power
                            Box(Modifier.fillMaxSize().activeTabSlot(active)) {
                                PowerScreen(
                                    power = power,
                                    monitor = monitor,
                                    wakeLeaderboard = wakeLeaderboard,
                                    blockedWakesToday = blockedWakesToday,
                                    hasProAccess = licenseState.hasProAccess,
                                    isActive = active,
                                    scrollToTopEpoch = scrollToTopEpochs[Page.Power] ?: 0,
                                    bottomPadding = bottomContentPadding,
                                    onOpenActivation = {
                                        openActivationEpoch++
                                        selectPage(Page.Settings)
                                    },
                                    onSetIsolatedPackage = { pkg ->
                                        channel.updateConfig { cur ->
                                            val next = cur.rules.toMutableMap()
                                            next[pkg] = HostingProfile.ISOLATED.toAppRule(pkg)
                                            cur.copy(rules = next)
                                        }
                                        rootController.freezePackageNow(pkg)
                                        Toast.makeText(context, "已设为严格隔离并冻结", Toast.LENGTH_SHORT).show()
                                    },
                                )
                            }
                        }

                        if (Page.Apps in visitedPages) {
                            val active = page == Page.Apps
                            Box(Modifier.fillMaxSize().activeTabSlot(active)) {
                                AppsScreen(
                                    profiles = profiles,
                                    cachedAppsByProfile = cachedAppsByProfile,
                                    snapshot = snapshot,
                                    config = config,
                                    wakeLeaderboard = wakeLeaderboard,
                                    dualUserApps = dualUserApps,
                                    socialPushPackages = socialPushPackages,
                                    hasProAccess = licenseState.hasProAccess,
                                    externalFilterSignal = appsFilterSignal,
                                    scrollToTopEpoch = scrollToTopEpochs[Page.Apps] ?: 0,
                                    bottomPadding = bottomContentPadding,
                                    onReloadApps = {
                                        rootController.rescanDualApps()
                                        appReloadEpoch++
                                    },
                                    onOpenActivation = {
                                        openActivationEpoch++
                                        selectPage(Page.Settings)
                                    },
                                    onToggleSocialPush = { pkgKey, on -> rootController.setSocialPushMode(pkgKey, on) },
                                    onApplySmartPreset = { rulesMap ->
                                        channel.updateConfig { cur ->
                                            val merged = cur.rules.toMutableMap()
                                            merged.putAll(rulesMap)
                                            cur.copy(rules = merged)
                                        }
                                        rootController.syncConfigNow()
                                        Toast.makeText(context, "已套用推荐托管方案（${rulesMap.size} 个应用）", Toast.LENGTH_SHORT).show()
                                    },
                                    update = { transform -> channel.updateConfig(transform) },
                                    send = { cmd -> channel.send(cmd) },
                                )
                            }
                        }

                        if (Page.Settings in visitedPages) {
                            val active = page == Page.Settings
                            Box(Modifier.fillMaxSize().activeTabSlot(active)) {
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
                                    socialPushPackages = socialPushPackages,
                                    openActivationEpoch = openActivationEpoch,
                                    scrollToTopEpoch = scrollToTopEpochs[Page.Settings] ?: 0,
                                    bottomPadding = bottomContentPadding,
                                    onSelectPreset = { preset ->
                                        channel.updateConfig { it.copy(global = preset.applyTo(it.global)) }
                                    },
                                    onToggleSocialPush = { pkg, on ->
                                        rootController.setSocialPushMode(pkg, on)
                                    },
                                    onToggleChargingRelax = { rootController.setChargingRelax(it) },
                                    onToggleDryRun = { rootController.setDryRun(it) },
                                    onThawAll = ::requestThawAll,
                                    channel = channel,
                                )
                            }
                        }
                    }
                }
            }

            // Soft top status-bar gradient scrim so scrolled content fades cleanly under the clock & icons
            val scrimColor = if (dark) {
                if (wallpaperPreset == WallpaperPreset.CLASSIC_SOLID) Color(0xFF000000) else Color(0xFF0E1014)
            } else {
                wallpaperPreset.lightPalette.first()
            }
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

            // Floating Kyant0 Liquid Glass Top Controls
            Row(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .widthIn(max = 640.dp)
                    .statusBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                LiveStatusPill(
                    link = link,
                    active = config.global.masterEnabled,
                    ebpf = snapshot?.kernel?.connected == true,
                    backdrop = effectiveBackdrop,
                    onClick = { if (link != LinkState.CONNECTED) rootController.requestRootAndStart() },
                )
                KyantGlassPill(
                    backdrop = effectiveBackdrop,
                    shape = CircleShape,
                    modifier = Modifier.size(40.dp),
                    onClick = {
                        appearanceStore.setMode(if (dark) AppearanceMode.LIGHT else AppearanceMode.DARK)
                    },
                ) {
                    Icon(
                        imageVector = if (dark) Icons.Outlined.LightMode else Icons.Outlined.DarkMode,
                        contentDescription = if (dark) "浅色模式" else "深色模式",
                        tint = palette.content,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }

            // Floating 4-Tab Kyant0 Liquid Glass Bottom Navigation Dock
            LiquidBottomDock(
                items = Page.entries,
                selected = page,
                titleOf = { it.title },
                iconOf = ::pageIcon,
                backdrop = effectiveBackdrop,
                onSelect = ::selectPage,
                onReselect = ::reselectPage,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .widthIn(max = 420.dp)
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp, vertical = 12.dp),
            )

            val pendingAct = pendingShortcut
            if (pendingAct != null) {
                val actLabel = when (pendingAct) {
                    "dev.freezerx.app.ACTION_SHORTCUT_FREEZE_BG" -> "立即冻结全部非白名单后台"
                    "dev.freezerx.app.ACTION_SHORTCUT_THAW_ALL" -> "一键全部解冻"
                    "dev.freezerx.app.ACTION_SHORTCUT_EXTREME" -> "切换为「极致续航」方案"
                    else -> "执行快捷操作"
                }
                AlertDialog(
                    onDismissRequest = { MainActivity.pendingShortcutAction.value = null },
                    title = { Text("确认执行快捷操作", fontWeight = FontWeight.Bold) },
                    text = { Text("检测到快捷方式请求「$actLabel」，为防止第三方应用静默触发 Root 级动作，请点击确认执行。") },
                    confirmButton = {
                        TextButton(onClick = {
                            MainActivity.pendingShortcutAction.value = null
                            MainActivity.executeShortcutAction(context, pendingAct, rootController)
                        }) { Text("确认执行") }
                    },
                    dismissButton = {
                        TextButton(onClick = { MainActivity.pendingShortcutAction.value = null }) { Text("取消") }
                    },
                )
            }

            // One-time bundled helper module update prompt
            if (showHelperUpdatePrompt) {
                var updatingHelper by remember { mutableStateOf(false) }
                var helperPromptMsg by remember { mutableStateOf<String?>(null) }
                var helperPromptDone by remember { mutableStateOf(false) }
                val helperPromptScope = rememberCoroutineScope()
                val alreadyInstalled = rootEnv.helperInstalled

                AlertDialog(
                    onDismissRequest = { if (!updatingHelper) showHelperUpdatePrompt = false },
                    title = {
                        Text(
                            if (alreadyInstalled) "内置防掉模块有新版 v${RootFreezerController.BUNDLED_HELPER_VERSION_NAME}" else "建议安装内置防掉模块 v${RootFreezerController.BUNDLED_HELPER_VERSION_NAME}",
                            fontWeight = FontWeight.Bold,
                        )
                    },
                    text = {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                if (alreadyInstalled) {
                                    "FreezerX 已更新内置防掉/开机自启模块（v${RootFreezerController.BUNDLED_HELPER_VERSION_NAME}），新增卸载自动还原 AppOps 与崩溃自解冻守护，建议更新并重启生效。"
                                } else {
                                    "FreezerX 内置防掉/开机自启模块（v${RootFreezerController.BUNDLED_HELPER_VERSION_NAME}）支持 Magisk / KernelSU / SukiSU / APatch，一键安装后可实现开机自启、崩溃解冻与卸载清理。"
                                },
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            Text(
                                "此提醒仅弹出一次，后续也可随时在「偏好 → 开机自启与防掉模块」中更新或导出 ZIP 手动刷入。",
                                style = MaterialTheme.typography.bodySmall,
                                color = palette.secondaryContent,
                            )
                            helperPromptMsg?.let { msg ->
                                Text(
                                    msg,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (helperPromptDone) palette.success else Color(0xFFFF453A),
                                )
                            }
                        }
                    },
                    confirmButton = {
                        Button(
                            enabled = !updatingHelper,
                            onClick = {
                                if (helperPromptDone) {
                                    showHelperUpdatePrompt = false
                                } else {
                                    updatingHelper = true
                                    helperPromptMsg = null
                                    helperPromptScope.launch {
                                        val res = withContext(Dispatchers.IO) {
                                            rootController.installBundledHelperModule()
                                        }
                                        res.onSuccess { msg ->
                                            helperPromptDone = true
                                            helperPromptMsg = msg
                                        }.onFailure { err ->
                                            helperPromptMsg = "自动刷入失败：${err.message ?: "请检查 Root 授权"}，可点下方导出 ZIP 手动刷入"
                                        }
                                        updatingHelper = false
                                    }
                                }
                            },
                        ) {
                            Text(
                                when {
                                    updatingHelper -> "正在刷入…"
                                    helperPromptDone -> "完成"
                                    alreadyInstalled -> "立即更新模块"
                                    else -> "立即一键安装"
                                },
                            )
                        }
                    },
                    dismissButton = {
                        if (!updatingHelper && !helperPromptDone) {
                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                if (helperPromptMsg != null) {
                                    TextButton(onClick = {
                                        updatingHelper = true
                                        helperPromptScope.launch {
                                            val exp = withContext(Dispatchers.IO) {
                                                rootController.exportBundledHelperZipToDownloads()
                                            }
                                            exp.onSuccess { msg ->
                                                helperPromptDone = true
                                                helperPromptMsg = msg
                                            }.onFailure { err ->
                                                helperPromptMsg = "导出失败：${err.message}"
                                            }
                                            updatingHelper = false
                                        }
                                    }) { Text("导出 ZIP") }
                                }
                                TextButton(onClick = { showHelperUpdatePrompt = false }) { Text("稍后再说") }
                            }
                        }
                    },
                )
            }

            // Confirmation dialog for "一键全部解冻"
            if (confirmThawAll) {
                AlertDialog(
                    onDismissRequest = { confirmThawAll = false },
                    title = { Text("确认全部解冻？", fontWeight = FontWeight.Bold) },
                    text = {
                        Text(
                            "将立即解冻当前所有已冻结的后台应用，并在 60 秒内暂缓重新冻结。",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    },
                    confirmButton = {
                        Button(onClick = {
                            confirmThawAll = false
                            executeThawAll()
                        }) { Text("确认解冻") }
                    },
                    dismissButton = {
                        TextButton(onClick = { confirmThawAll = false }) { Text("取消") }
                    },
                )
            }

            // Update AlertDialog (only opened when user taps the non-intrusive update pill on Overview)
            if (showUpdateDialog) availableUpdate?.let { upd ->
                var dlActive by remember(upd.versionName) { mutableStateOf(false) }
                var dlBytes by remember(upd.versionName) { mutableLongStateOf(0L) }
                var dlTotal by remember(upd.versionName) { mutableLongStateOf(0L) }
                var dlError by remember(upd.versionName) { mutableStateOf<String?>(null) }
                val dlScope = rememberCoroutineScope()

                AlertDialog(
                    onDismissRequest = { if (!dlActive) showUpdateDialog = false },
                    title = { Text("发现新版本 v${upd.versionName}", fontWeight = FontWeight.Bold) },
                    text = {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                "当前版本 v${UpdateChecker.currentVersionName(context)}，支持国内直链应用内下载并拉起系统安装器更新。",
                                style = MaterialTheme.typography.bodySmall,
                                color = palette.secondaryContent,
                            )
                            Text("更新内容", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold, color = palette.accent)
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(max = 240.dp)
                                    .verticalScroll(rememberScrollState()),
                            ) {
                                Text(upd.changelog, style = MaterialTheme.typography.bodyMedium)
                            }
                            if (dlActive) {
                                val pct = if (dlTotal > 0L) ((dlBytes * 100f) / dlTotal).coerceIn(0f, 100f) else 0f
                                androidx.compose.material3.LinearProgressIndicator(
                                    progress = { pct / 100f },
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                Text(
                                    if (dlTotal > 0L) {
                                        String.format(java.util.Locale.US, "正在下载 %.1f / %.1f MB (%.0f%%)…", dlBytes / 1_048_576.0, dlTotal / 1_048_576.0, pct)
                                    } else {
                                        String.format(java.util.Locale.US, "正在下载 %.1f MB…", dlBytes / 1_048_576.0)
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = palette.accent,
                                )
                            }
                            dlError?.let {
                                Text(it, style = MaterialTheme.typography.labelSmall, color = Color(0xFFFF453A))
                            }
                        }
                    },
                    confirmButton = {
                        Button(
                            enabled = !dlActive,
                            onClick = {
                                dlActive = true
                                dlError = null
                                dlScope.launch {
                                    UpdateChecker.downloadApk(context, upd.downloadUrl) { done, total ->
                                        dlBytes = done
                                        dlTotal = total
                                    }.onSuccess { apkFile ->
                                        dlActive = false
                                        UpdateChecker.installApk(context, apkFile).onFailure { err ->
                                            dlError = "拉起安装器失败：${err.message}"
                                        }
                                    }.onFailure { err ->
                                        dlActive = false
                                        dlError = "${err.message ?: "下载失败"}，可点浏览器下载"
                                    }
                                }
                            },
                        ) { Text(if (dlActive) "下载中…" else "立即下载更新") }
                    },
                    dismissButton = {
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            if (dlError != null) {
                                TextButton(onClick = {
                                    val safeUrl = if (UpdateChecker.isAllowedDownloadUrl(upd.downloadUrl)) {
                                        upd.downloadUrl
                                    } else {
                                        "https://freezerx.liancan.top/"
                                    }
                                    runCatching {
                                        context.startActivity(
                                            Intent(Intent.ACTION_VIEW, Uri.parse(safeUrl)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                                        )
                                    }
                                }) { Text("浏览器下载") }
                            } else if (!dlActive) {
                                TextButton(onClick = {
                                    UpdateChecker.ignoreVersion(context, upd.versionName)
                                    showUpdateDialog = false
                                    availableUpdate = null
                                }) { Text("忽略此版") }
                                TextButton(onClick = {
                                    UpdateChecker.dismissForSession(upd.versionName)
                                    showUpdateDialog = false
                                    availableUpdate = null
                                }) { Text("暂不更新") }
                            }
                        }
                    },
                )
            }
        }
    }
}

@Composable
private fun LiveStatusPill(
    link: LinkState,
    active: Boolean,
    ebpf: Boolean,
    backdrop: Backdrop?,
    onClick: () -> Unit,
) {
    val palette = LocalFreezerPalette.current
    val (color, label) = when {
        link == LinkState.STALE -> palette.warning to "守护异常"
        link == LinkState.CONNECTED && active && ebpf -> palette.success to "eBPF 运行中"
        link == LinkState.CONNECTED && active -> palette.warning to "无 eBPF · 停冻"
        link == LinkState.CONNECTED -> palette.warning to "已暂停"
        else -> palette.accent to "授权 Root"
    }
    KyantGlassPill(
        backdrop = backdrop,
        shape = CircleShape,
        onClick = onClick,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 13.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(color),
            )
            Spacer(Modifier.width(7.dp))
            Text(
                text = label,
                fontSize = 13.sp,
                color = color,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

/**
 * Keeps retained tab composition & scroll state alive in memory while giving inactive tabs
 * a 0x0 layout box so ZERO draw work and ZERO touch events can ever bleed through.
 */
private fun Modifier.activeTabSlot(active: Boolean): Modifier =
    if (active) {
        this.zIndex(1f)
    } else {
        this.zIndex(0f).layout { measurable, constraints ->
            measurable.measure(constraints)
            layout(0, 0) {}
        }
    }
