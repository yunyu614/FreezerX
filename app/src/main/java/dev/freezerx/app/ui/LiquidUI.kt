package dev.freezerx.app.ui

import android.content.Context
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.kyant.capsule.ContinuousRoundedRectangle
import io.github.neoruaa.glasmio.core.GlasmioTheme
import io.github.neoruaa.glasmio.glass.GlassSurface
import io.github.neoruaa.glasmio.glass.NavigationGlassMaterial
import io.github.neoruaa.glasmio.icons.GlasmioIconProvider
import io.github.neoruaa.glasmio.ui.GlasmioCard
import io.github.neoruaa.glasmio.ui.GlasmioSegmentedControl
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Simple 3-way appearance mode: Follow System / Light / Dark. */
enum class AppearanceMode(val label: String) {
    SYSTEM("跟随系统"),
    LIGHT("浅色"),
    DARK("深色"),
}

/** Curated organic Liquid Glass wallpaper presets (matching iOS 27 Materials showcase). */
enum class WallpaperPreset(
    val label: String,
    val lightPalette: List<Color>,
    val darkPalette: List<Color>,
) {
    SILK_SAND(
        label = "流光沙金",
        lightPalette = listOf(Color(0xFFE7D7C1), Color(0xFFF6EFE6), Color(0xFFD2B89A), Color(0xFF9E7F61)),
        darkPalette = listOf(Color(0xFF2B221A), Color(0xFF171310), Color(0xFF4D3B2B), Color(0xFF7A5D41)),
    ),
    AURORA_MIST(
        label = "极光青蓝",
        lightPalette = listOf(Color(0xFFCDE7F8), Color(0xFFECF6FE), Color(0xFF9ACCF2), Color(0xFF6BA6DE)),
        darkPalette = listOf(Color(0xFF10253A), Color(0xFF0A1422), Color(0xFF1A4366), Color(0xFF28638E)),
    ),
    TWILIGHT_SILK(
        label = "暮光霞紫",
        lightPalette = listOf(Color(0xFFE8D5F2), Color(0xFFF9EFF5), Color(0xFFDAB6DF), Color(0xFFB388C8)),
        darkPalette = listOf(Color(0xFF2A1835), Color(0xFF150E1D), Color(0xFF4E2A63), Color(0xFF7A448E)),
    ),
    FOREST_JADE(
        label = "翠玉青岚",
        lightPalette = listOf(Color(0xFFCDE9DD), Color(0xFFEFF8F3), Color(0xFF9AD1BB), Color(0xFF67A892)),
        darkPalette = listOf(Color(0xFF112A22), Color(0xFF0A1713), Color(0xFF1E4C3E), Color(0xFF2D6F5B)),
    ),
    SILVER_GRAPHITE(
        label = "霜银流影",
        lightPalette = listOf(Color(0xFFDDE3EC), Color(0xFFF3F5F9), Color(0xFFBFC9D8), Color(0xFF8C9BB0)),
        darkPalette = listOf(Color(0xFF1D222B), Color(0xFF101319), Color(0xFF333D4D), Color(0xFF516075)),
    ),
    CLASSIC_SOLID(
        label = "纯净分组",
        lightPalette = listOf(Color(0xFFF2F2F7), Color(0xFFF2F2F7), Color(0xFFE5E5EA), Color(0xFFD1D1D6)),
        darkPalette = listOf(Color(0xFF000000), Color(0xFF000000), Color(0xFF1C1C1E), Color(0xFF2C2C2E)),
    ),
}

class AppearanceStore private constructor(context: Context) {
    private val prefs = context.getSharedPreferences("freezerx_appearance", Context.MODE_PRIVATE)
    private val _mode = MutableStateFlow(loadMode())
    val mode: StateFlow<AppearanceMode> = _mode.asStateFlow()

    private val _wallpaper = MutableStateFlow(loadWallpaper())
    val wallpaper: StateFlow<WallpaperPreset> = _wallpaper.asStateFlow()

    private fun loadMode(): AppearanceMode =
        runCatching { AppearanceMode.valueOf(prefs.getString(KEY_MODE, AppearanceMode.SYSTEM.name)!!) }
            .getOrDefault(AppearanceMode.SYSTEM)

    private fun loadWallpaper(): WallpaperPreset =
        runCatching { WallpaperPreset.valueOf(prefs.getString(KEY_WALLPAPER, WallpaperPreset.SILK_SAND.name)!!) }
            .getOrDefault(WallpaperPreset.SILK_SAND)

    fun set(mode: AppearanceMode) {
        prefs.edit().putString(KEY_MODE, mode.name).apply()
        _mode.value = mode
    }

    fun setMode(mode: AppearanceMode) = set(mode)

    fun setWallpaper(preset: WallpaperPreset) {
        prefs.edit().putString(KEY_WALLPAPER, preset.name).apply()
        _wallpaper.value = preset
    }

    companion object {
        private const val KEY_MODE = "appearance_mode"
        private const val KEY_WALLPAPER = "wallpaper_preset"

        @Volatile
        private var instance: AppearanceStore? = null

        fun get(context: Context): AppearanceStore = instance ?: synchronized(this) {
            instance ?: AppearanceStore(context.applicationContext).also { instance = it }
        }
    }
}

val LocalFreezerDark = compositionLocalOf { false }
val LocalFreezerWallpaper = compositionLocalOf { WallpaperPreset.SILK_SAND }
val LocalInsideSheet = compositionLocalOf { false }

/**
 * Root FreezerX theme powered by Glasmio (iOS 27 Liquid Glass design system + SFCompose icons).
 */
@Composable
fun FreezerXTheme(
    appearanceMode: AppearanceMode = AppearanceMode.SYSTEM,
    wallpaperPreset: WallpaperPreset = WallpaperPreset.SILK_SAND,
    content: @Composable () -> Unit,
) {
    val dark = when (appearanceMode) {
        AppearanceMode.SYSTEM -> isSystemInDarkTheme()
        AppearanceMode.LIGHT -> false
        AppearanceMode.DARK -> true
    }
    GlasmioIconProvider {
        GlasmioTheme(isDark = dark) {
            CompositionLocalProvider(
                LocalFreezerDark provides dark,
                LocalFreezerWallpaper provides wallpaperPreset,
            ) {
                content()
            }
        }
    }
}

/**
 * Organic flowing silk/glass wallpaper renderer used as the static sampled backdrop
 * so every GlassSurface card refracts warm, luminous curves just like iOS 27 Materials.
 */
@Composable
fun FreezerWallpaperCanvas(
    preset: WallpaperPreset,
    dark: Boolean,
    modifier: Modifier = Modifier,
) {
    if (preset == WallpaperPreset.CLASSIC_SOLID) {
        Box(modifier.fillMaxSize().background(GlasmioTheme.colors.groupedBackground))
        return
    }
    val palette = if (dark) preset.darkPalette else preset.lightPalette
    val c0 = palette[0]
    val c1 = palette[1]
    val c2 = palette[2]
    val c3 = palette[3]

    Canvas(modifier = modifier.fillMaxSize()) {
        val w = size.width
        val h = size.height

        // Base atmospheric gradient
        drawRect(
            brush = Brush.linearGradient(
                colors = listOf(c0, c1, c2, c0),
                start = Offset(0f, 0f),
                end = Offset(w, h),
            ),
        )

        // Sweeping luminous silk ribbon 1 (upper left fold)
        val ribbon1 = Path().apply {
            moveTo(-w * 0.1f, h * 0.08f)
            cubicTo(w * 0.35f, -h * 0.05f, w * 0.65f, h * 0.24f, w * 0.18f, h * 0.42f)
            cubicTo(-w * 0.08f, h * 0.50f, w * 0.25f, h * 0.68f, -w * 0.12f, h * 0.72f)
            close()
        }
        drawPath(
            path = ribbon1,
            brush = Brush.radialGradient(
                colors = listOf(c1.copy(alpha = 0.92f), c2.copy(alpha = 0.75f), c3.copy(alpha = 0.48f)),
                center = Offset(w * 0.22f, h * 0.22f),
                radius = w * 0.85f,
            ),
        )

        // Sweeping silk ribbon 2 (center-right organic wave)
        val ribbon2 = Path().apply {
            moveTo(w * 1.12f, h * 0.12f)
            cubicTo(w * 0.62f, h * 0.18f, w * 0.48f, h * 0.52f, w * 0.92f, h * 0.64f)
            cubicTo(w * 1.15f, h * 0.70f, w * 1.18f, h * 0.35f, w * 1.12f, h * 0.12f)
            close()
        }
        drawPath(
            path = ribbon2,
            brush = Brush.linearGradient(
                colors = listOf(c3.copy(alpha = 0.55f), c1.copy(alpha = 0.85f), c2.copy(alpha = 0.70f)),
                start = Offset(w * 0.45f, h * 0.15f),
                end = Offset(w * 1.05f, h * 0.65f),
            ),
        )

        // Soft bottom caustic fold (gives the bottom navigation bar rich refraction!)
        val ribbon3 = Path().apply {
            moveTo(-w * 0.1f, h * 0.76f)
            cubicTo(w * 0.28f, h * 0.60f, w * 0.72f, h * 0.92f, w * 1.15f, h * 0.74f)
            lineTo(w * 1.15f, h * 1.05f)
            lineTo(-w * 0.1f, h * 1.05f)
            close()
        }
        drawPath(
            path = ribbon3,
            brush = Brush.linearGradient(
                colors = listOf(c2.copy(alpha = 0.82f), c3.copy(alpha = 0.65f), c0.copy(alpha = 0.88f)),
                start = Offset(0f, h * 0.68f),
                end = Offset(w, h),
            ),
        )

        // Specular soft light orbs for depth & glass highlights
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(Color.White.copy(alpha = if (dark) 0.12f else 0.52f), Color.Transparent),
                center = Offset(w * 0.78f, h * 0.26f),
                radius = w * 0.55f,
            ),
            radius = w * 0.55f,
            center = Offset(w * 0.78f, h * 0.26f),
        )
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(c3.copy(alpha = if (dark) 0.35f else 0.32f), Color.Transparent),
                center = Offset(w * 0.24f, h * 0.62f),
                radius = w * 0.62f,
            ),
            radius = w * 0.62f,
            center = Offset(w * 0.24f, h * 0.62f),
        )
    }
}

/**
 * High-performance translucent iOS 27 card:
 *  - Inside GlasmioBottomSheet or Classic Solid mode: clean native GlasmioCard (zero green/wallpaper bleed!)
 *  - Over wallpaper on main tabs: lightweight frosted translucent surface with specular rim (locked 120fps!),
 *    while floating chrome (NavigationBar, TopBar pill, Switches, SegmentedControls, Sliders, Buttons)
 *    uses real AGSL Liquid Glass shaders.
 */
@Composable
fun LiquidGlassCard(
    modifier: Modifier = Modifier,
    radius: Dp = 26.dp,
    contentPadding: Dp = 18.dp,
    material: NavigationGlassMaterial = NavigationGlassMaterial.RegularMedium,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val wallpaper = LocalFreezerWallpaper.current
    val insideSheet = LocalInsideSheet.current
    val dark = LocalFreezerDark.current
    val colors = GlasmioTheme.colors
    val shape = ContinuousRoundedRectangle(radius)

    if (insideSheet || wallpaper == WallpaperPreset.CLASSIC_SOLID) {
        GlasmioCard(
            modifier = modifier
                .fillMaxWidth()
                .then(if (onClick != null) Modifier.clip(shape).clickable(onClick = onClick) else Modifier),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(contentPadding),
                content = content,
            )
        }
    } else {
        val fillAlpha = when (material) {
            NavigationGlassMaterial.RegularLarge -> if (dark) 0.56f else 0.72f
            NavigationGlassMaterial.RegularMedium -> if (dark) 0.52f else 0.68f
            NavigationGlassMaterial.RegularSmall -> if (dark) 0.48f else 0.64f
            NavigationGlassMaterial.Clear -> if (dark) 0.36f else 0.50f
        }
        val bgColor = if (dark) {
            Color(0xFF1C1E24).copy(alpha = fillAlpha)
        } else {
            Color.White.copy(alpha = fillAlpha)
        }
        val rimBrush = Brush.verticalGradient(
            if (dark) {
                listOf(Color.White.copy(alpha = 0.20f), Color.White.copy(alpha = 0.06f))
            } else {
                listOf(Color.White.copy(alpha = 0.92f), Color.White.copy(alpha = 0.35f))
            },
        )
        Surface(
            modifier = modifier
                .fillMaxWidth()
                .then(if (onClick != null) Modifier.clip(shape).clickable(onClick = onClick) else Modifier),
            shape = shape,
            color = bgColor,
            contentColor = colors.content,
            border = BorderStroke(0.85.dp, rimBrush),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(contentPadding),
                content = content,
            )
        }
    }
}

/**
 * Native Glasmio optical-lens segmented control adapter.
 */
@Composable
fun <T> LiquidSegmentedControl(
    items: List<T>,
    selected: T,
    labelOf: (T) -> String,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
) {
    val pairs = remember(items) { items.map { it to labelOf(it) } }
    GlasmioSegmentedControl(
        items = pairs,
        selected = selected,
        onSelected = onSelect,
        modifier = modifier.fillMaxWidth(),
    )
}

/**
 * Subtle staggered spring entrance for hero & dashboard cards.
 */
@Composable
fun SpringEntrance(
    index: Int,
    content: @Composable () -> Unit,
) {
    var visible by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay((index * 28L).coerceAtMost(140L))
        visible = true
    }
    val alpha by animateFloatAsState(
        targetValue = if (visible) 1f else 0f,
        animationSpec = tween(220),
        label = "springAlpha",
    )
    val offsetY by animateFloatAsState(
        targetValue = if (visible) 0f else 14f,
        animationSpec = spring(dampingRatio = Spring.DampingRatioLowBouncy, stiffness = Spring.StiffnessMediumLow),
        label = "springOffset",
    )
    Box(
        modifier = Modifier
            .alpha(alpha)
            .graphicsLayer { translationY = offsetY },
    ) {
        content()
    }
}
