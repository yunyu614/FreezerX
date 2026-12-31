package dev.freezerx.app.ui

import android.content.Context
import android.view.HapticFeedbackConstants
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.zIndex
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import kotlin.math.abs
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.effects.vibrancy
import com.kyant.capsule.ContinuousRoundedRectangle
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.roundToInt

/** Simple 3-way appearance mode: Follow System / Light / Dark. */
enum class AppearanceMode(val label: String) {
    SYSTEM("跟随系统"),
    LIGHT("浅色"),
    DARK("深色"),
}

/** Curated organic Liquid Glass wallpaper presets. */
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
        runCatching { AppearanceMode.valueOf(prefs.getString(KEY_MODE, AppearanceMode.SYSTEM.name) ?: AppearanceMode.SYSTEM.name) }
            .getOrDefault(AppearanceMode.SYSTEM)

    private fun loadWallpaper(): WallpaperPreset =
        runCatching { WallpaperPreset.valueOf(prefs.getString(KEY_WALLPAPER, WallpaperPreset.SILK_SAND.name) ?: WallpaperPreset.SILK_SAND.name) }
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

data class FreezerPalette(
    val isDark: Boolean,
    val accent: Color,
    val content: Color,
    val secondaryContent: Color,
    val groupedBackground: Color,
    val elevatedBackground: Color,
    val separator: Color,
    val destructive: Color,
    val success: Color,
    val warning: Color,
)

private val LightPalette = FreezerPalette(
    isDark = false,
    accent = Color(0xFF007AFF),
    content = Color(0xFF0F172A),
    secondaryContent = Color(0xFF5A6577),
    groupedBackground = Color(0xFFF2F2F7),
    elevatedBackground = Color(0xFFFFFFFF),
    separator = Color(0x1F3C3C43),
    destructive = Color(0xFFFF3B30),
    success = Color(0xFF10B981),
    warning = Color(0xFFF59E0B),
)

private val DarkPalette = FreezerPalette(
    isDark = true,
    accent = Color(0xFF0A84FF),
    content = Color(0xFFF8FAFC),
    secondaryContent = Color(0xFF9AA4B2),
    groupedBackground = Color(0xFF000000),
    elevatedBackground = Color(0xFF1C1C1E),
    separator = Color(0x33545458),
    destructive = Color(0xFFFF453A),
    success = Color(0xFF34D399),
    warning = Color(0xFFFBBF24),
)

val LocalFreezerDark = compositionLocalOf { false }
val LocalFreezerWallpaper = compositionLocalOf { WallpaperPreset.SILK_SAND }
val LocalInsideSheet = compositionLocalOf { false }
val LocalFreezerPalette = compositionLocalOf { LightPalette }
val LocalPageBackdrop = compositionLocalOf<Backdrop?> { null }

private val M3LightScheme = lightColorScheme(
    primary = Color(0xFF007AFF),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFDCEEFF),
    onPrimaryContainer = Color(0xFF00325B),
    secondary = Color(0xFF10B981),
    background = Color(0xFFF2F2F7),
    onBackground = Color(0xFF0F172A),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF0F172A),
    surfaceContainer = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF7F7FA),
    surfaceContainerHigh = Color(0xFFECECF2),
    surfaceContainerHighest = Color(0xFFE5E5EC),
    onSurfaceVariant = Color(0xFF5A6577),
    outlineVariant = Color(0xFFD6DBE4),
    error = Color(0xFFFF3B30),
)

private val M3DarkScheme = darkColorScheme(
    primary = Color(0xFF0A84FF),
    onPrimary = Color.White,
    primaryContainer = Color(0xFF003B73),
    onPrimaryContainer = Color(0xFFD6E9FF),
    secondary = Color(0xFF34D399),
    background = Color(0xFF000000),
    onBackground = Color(0xFFF8FAFC),
    surface = Color(0xFF1C1C1E),
    onSurface = Color(0xFFF8FAFC),
    surfaceContainer = Color(0xFF1C1C1E),
    surfaceContainerLow = Color(0xFF141416),
    surfaceContainerHigh = Color(0xFF262629),
    surfaceContainerHighest = Color(0xFF2C2C2E),
    onSurfaceVariant = Color(0xFF9AA4B2),
    outlineVariant = Color(0xFF32343A),
    error = Color(0xFFFF453A),
)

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
    val palette = if (dark) DarkPalette else LightPalette
    MaterialTheme(colorScheme = if (dark) M3DarkScheme else M3LightScheme) {
        CompositionLocalProvider(
            LocalFreezerDark provides dark,
            LocalFreezerWallpaper provides wallpaperPreset,
            LocalFreezerPalette provides palette,
            content = content,
        )
    }
}

/**
 * Organic flowing silk/glass wallpaper renderer used as the static sampled backdrop
 * for Kyant0 AndroidLiquidGlass floating elements.
 */
@Composable
fun FreezerWallpaperCanvas(
    preset: WallpaperPreset,
    dark: Boolean,
    modifier: Modifier = Modifier,
) {
    if (preset == WallpaperPreset.CLASSIC_SOLID) {
        Box(modifier.fillMaxSize().background(LocalFreezerPalette.current.groupedBackground))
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

        drawRect(
            brush = Brush.linearGradient(
                colors = listOf(c0, c1, c2, c0),
                start = Offset(0f, 0f),
                end = Offset(w, h),
            ),
        )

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
 * Real Kyant0/AndroidLiquidGlass optical refraction surface for floating chrome
 * (Bottom Dock, Top Status Pill, Top Icon Button).
 */
@Composable
fun KyantGlassPill(
    backdrop: Backdrop?,
    shape: Shape,
    modifier: Modifier = Modifier,
    blurRadius: Dp = 4.dp,
    refractionHeight: Dp = 10.dp,
    refractionAmount: Dp = 20.dp,
    onClick: (() -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    val dark = LocalFreezerDark.current
    val surfaceTint = if (dark) Color(0xFF1F222A).copy(alpha = 0.42f) else Color.White.copy(alpha = 0.42f)
    val rimColor = Color.White.copy(alpha = if (dark) 0.22f else 0.72f)

    if (backdrop != null && android.os.Build.VERSION.SDK_INT >= 33) {
        Box(
            modifier = modifier
                .drawBackdrop(
                    backdrop = backdrop,
                    shape = { shape },
                    effects = {
                        vibrancy()
                        blur(blurRadius.toPx())
                        lens(refractionHeight.toPx(), refractionAmount.toPx())
                    },
                    onDrawSurface = {
                        drawRect(surfaceTint)
                    },
                )
                .then(if (onClick != null) Modifier.clip(shape).clickable(onClick = onClick) else Modifier),
            contentAlignment = Alignment.Center,
        ) {
            content()
        }
    } else {
        Surface(
            modifier = modifier.then(if (onClick != null) Modifier.clip(shape).clickable(onClick = onClick) else Modifier),
            shape = shape,
            color = if (dark) Color(0xFF1F222A).copy(alpha = 0.84f) else Color.White.copy(alpha = 0.86f),
            border = BorderStroke(0.8.dp, rimColor),
        ) {
            Box(contentAlignment = Alignment.Center) { content() }
        }
    }
}

/**
 * High-performance translucent card (120fps locked, low GPU power):
 *  - Inside ModalBottomSheet or Classic Solid mode: clean native elevated surface (zero wallpaper bleed!)
 *  - On main tabs over wallpaper: crisp translucent frosted glass panel with vertical specular rim.
 */
@Composable
fun LiquidGlassCard(
    modifier: Modifier = Modifier,
    radius: Dp = 26.dp,
    contentPadding: Dp = 18.dp,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val wallpaper = LocalFreezerWallpaper.current
    val insideSheet = LocalInsideSheet.current
    val dark = LocalFreezerDark.current
    val palette = LocalFreezerPalette.current
    val shape = ContinuousRoundedRectangle(radius)

    val bgColor = when {
        insideSheet -> if (dark) Color(0xFF24262B) else Color.White
        wallpaper == WallpaperPreset.CLASSIC_SOLID -> palette.elevatedBackground
        dark -> Color(0xFF1C1E24).copy(alpha = 0.58f)
        else -> Color.White.copy(alpha = 0.72f)
    }

    val border = if (insideSheet || wallpaper == WallpaperPreset.CLASSIC_SOLID) {
        BorderStroke(0.6.dp, palette.separator)
    } else {
        BorderStroke(
            0.85.dp,
            Brush.verticalGradient(
                if (dark) {
                    listOf(Color.White.copy(alpha = 0.20f), Color.White.copy(alpha = 0.06f))
                } else {
                    listOf(Color.White.copy(alpha = 0.92f), Color.White.copy(alpha = 0.36f))
                },
            ),
        )
    }

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clip(shape).clickable(onClick = onClick) else Modifier),
        shape = shape,
        color = bgColor,
        contentColor = palette.content,
        border = border,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(contentPadding),
            content = content,
        )
    }
}

/**
 * Clean iOS-style pill action button (Prominent / Regular / Destructive).
 */
@Composable
fun LiquidActionButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    prominent: Boolean = false,
    destructive: Boolean = false,
    compact: Boolean = false,
    content: @Composable RowScope.() -> Unit,
) {
    val palette = LocalFreezerPalette.current
    val dark = LocalFreezerDark.current
    val shape = CircleShape
    val height = if (compact) 36.dp else 48.dp

    val containerColor = when {
        !enabled -> palette.secondaryContent.copy(alpha = 0.14f)
        destructive && prominent -> palette.destructive
        destructive -> palette.destructive.copy(alpha = 0.14f)
        prominent -> palette.accent
        dark -> Color.White.copy(alpha = 0.12f)
        else -> Color(0xFF0F172A).copy(alpha = 0.06f)
    }
    val contentColor = when {
        !enabled -> palette.secondaryContent.copy(alpha = 0.6f)
        destructive && prominent -> Color.White
        destructive -> palette.destructive
        prominent -> Color.White
        else -> palette.content
    }
    val border = if (!prominent && enabled) {
        BorderStroke(
            0.75.dp,
            if (destructive) palette.destructive.copy(alpha = 0.35f)
            else if (dark) Color.White.copy(alpha = 0.16f)
            else Color(0xFF0F172A).copy(alpha = 0.10f),
        )
    } else null

    Surface(
        modifier = modifier
            .height(height)
            .clip(shape)
            .then(if (enabled) Modifier.clickable(onClick = onClick) else Modifier),
        shape = shape,
        color = containerColor,
        contentColor = contentColor,
        border = border,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = if (compact) 14.dp else 20.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
            content = content,
        )
    }
}

/**
 * Silky 120fps spring-sliding segmented control.
 */
@Composable
fun <T> LiquidSegmentedControl(
    items: List<T>,
    selected: T,
    labelOf: (T) -> String,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
) {
    val dark = LocalFreezerDark.current
    val palette = LocalFreezerPalette.current
    val view = LocalView.current
    val selectedIndex = items.indexOf(selected).coerceAtLeast(0)
    val trackShape = ContinuousRoundedRectangle(16.dp)
    val thumbShape = ContinuousRoundedRectangle(13.dp)

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .height(40.dp)
            .clip(trackShape)
            .background(if (dark) Color.White.copy(alpha = 0.08f) else Color.Black.copy(alpha = 0.06f))
            .padding(3.dp),
    ) {
        val count = items.size.coerceAtLeast(1)
        val slotW = maxWidth / count
        val offsetX by animateDpAsState(
            targetValue = slotW * selectedIndex,
            animationSpec = spring(dampingRatio = 0.82f, stiffness = Spring.StiffnessMediumLow),
            label = "segOffset",
        )

        Surface(
            modifier = Modifier
                .offset(x = offsetX)
                .width(slotW)
                .fillMaxHeight(),
            shape = thumbShape,
            color = if (dark) Color(0xFF32353E) else Color.White,
            shadowElevation = if (dark) 0.dp else 1.5.dp,
        ) {}

        Row(Modifier.fillMaxSize()) {
            items.forEachIndexed { idx, item ->
                val isSelected = idx == selectedIndex
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clip(thumbShape)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                        ) {
                            if (!isSelected) {
                                view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                onSelect(item)
                            }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = labelOf(item),
                        fontSize = 13.sp,
                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                        color = if (isSelected) palette.content else palette.secondaryContent,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

/**
 * Floating 4-Tab Kyant0 AndroidLiquidGlass Bottom Dock:
 *  - Real AGSL optical refraction + vibrancy + blur over the live page backdrop
 *  - Interactive liquid lens droplet that magnifies/refracts underlying icons & text while dragging
 *  - Single crisp haptic tick per tab boundary crossed + tap-again-to-scroll-top support
 */
@Composable
fun <T> LiquidBottomDock(
    items: List<T>,
    selected: T,
    titleOf: (T) -> String,
    iconOf: (T, Boolean) -> ImageVector,
    backdrop: Backdrop?,
    onSelect: (T) -> Unit,
    onReselect: (T) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val dark = LocalFreezerDark.current
    val palette = LocalFreezerPalette.current
    val view = LocalView.current
    val selectedIndex = items.indexOf(selected).coerceAtLeast(0)
    val currentSelectedIndex by rememberUpdatedState(selectedIndex)
    val currentOnSelect by rememberUpdatedState(onSelect)
    val dockShape = CircleShape
    val pillShape = CircleShape

    var dragging by remember { mutableStateOf(false) }
    var dragIndexFloat by remember { mutableFloatStateOf(selectedIndex.toFloat()) }
    var dragVelocity by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(selectedIndex) {
        if (!dragging) dragIndexFloat = selectedIndex.toFloat()
    }

    val lensProgress by animateFloatAsState(
        targetValue = if (dragging) 1f else 0f,
        animationSpec = spring(dampingRatio = 0.68f, stiffness = Spring.StiffnessMediumLow),
        label = "dockLensProgress",
    )
    val smoothVelocity by animateFloatAsState(
        targetValue = if (dragging) dragVelocity.coerceIn(-1f, 1f) else 0f,
        animationSpec = spring(dampingRatio = 0.72f, stiffness = Spring.StiffnessMedium),
        label = "dockDragVel",
    )

    val dockContentBackdrop = rememberLayerBackdrop()

    KyantGlassPill(
        backdrop = backdrop,
        shape = dockShape,
        blurRadius = 6.dp,
        refractionHeight = 14.dp,
        refractionAmount = 26.dp,
        modifier = modifier
            .fillMaxWidth()
            .height(64.dp),
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .padding(5.dp)
                .pointerInput(items) {
                    var lastHoveredIdx = currentSelectedIndex
                    detectHorizontalDragGestures(
                        onDragStart = {
                            dragging = true
                            lastHoveredIdx = currentSelectedIndex
                            dragIndexFloat = currentSelectedIndex.toFloat()
                            dragVelocity = 0f
                        },
                        onDragEnd = {
                            dragging = false
                            dragVelocity = 0f
                            val target = dragIndexFloat.roundToInt().coerceIn(0, items.lastIndex)
                            if (target != lastHoveredIdx) {
                                lastHoveredIdx = target
                                view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                currentOnSelect(items[target])
                            }
                        },
                        onDragCancel = {
                            dragging = false
                            dragVelocity = 0f
                        },
                        onHorizontalDrag = { _, dragAmount ->
                            val slotPx = (size.width.toFloat() / items.size.coerceAtLeast(1)).coerceAtLeast(1f)
                            dragIndexFloat = (dragIndexFloat + dragAmount / slotPx).coerceIn(0f, items.lastIndex.toFloat())
                            dragVelocity = (dragAmount / (slotPx * 0.28f)).coerceIn(-1f, 1f)
                            val hovered = dragIndexFloat.roundToInt().coerceIn(0, items.lastIndex)
                            if (hovered != lastHoveredIdx) {
                                lastHoveredIdx = hovered
                                view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                currentOnSelect(items[hovered])
                            }
                        },
                    )
                },
        ) {
            val count = items.size.coerceAtLeast(1)
            val slotW = maxWidth / count
            val targetX = if (dragging) slotW * dragIndexFloat else slotW * selectedIndex
            val animX by animateDpAsState(
                targetValue = targetX,
                animationSpec = spring(
                    dampingRatio = if (dragging) 0.86f else 0.72f,
                    stiffness = if (dragging) Spring.StiffnessHigh else Spring.StiffnessMediumLow,
                ),
                label = "dockPillX",
            )

            // Base layer recorded by dockContentBackdrop so the floating drag droplet can refract it
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .layerBackdrop(dockContentBackdrop),
            ) {
                // Resting active pill (fades out as the elevated liquid droplet rises during drag)
                if (lensProgress < 0.98f) {
                    Surface(
                        modifier = Modifier
                            .offset(x = animX)
                            .width(slotW)
                            .fillMaxHeight()
                            .alpha(1f - lensProgress * 0.85f),
                        shape = pillShape,
                        color = if (dark) Color.White.copy(alpha = 0.16f) else Color.White.copy(alpha = 0.76f),
                        border = BorderStroke(0.6.dp, Color.White.copy(alpha = if (dark) 0.22f else 0.88f)),
                    ) {}
                }

                Row(Modifier.fillMaxSize()) {
                    items.forEachIndexed { idx, item ->
                        val active = idx == selectedIndex
                        val iconScale by animateFloatAsState(
                            targetValue = if (active) 1.06f else 1f,
                            animationSpec = spring(dampingRatio = 0.62f, stiffness = Spring.StiffnessMedium),
                            label = "dockIconScale$idx",
                        )
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .clip(pillShape)
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                ) {
                                    if (!active) {
                                        view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                        onSelect(item)
                                    } else {
                                        view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                        onReselect(item)
                                    }
                                },
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center,
                        ) {
                            Icon(
                                imageVector = iconOf(item, active),
                                contentDescription = titleOf(item),
                                tint = if (active) palette.accent else palette.content.copy(alpha = 0.75f),
                                modifier = Modifier
                                    .size(22.dp)
                                    .graphicsLayer {
                                        scaleX = iconScale
                                        scaleY = iconScale
                                    },
                            )
                            Spacer(Modifier.height(2.dp))
                            Text(
                                text = titleOf(item),
                                fontSize = 11.sp,
                                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                                color = if (active) palette.accent else palette.content.copy(alpha = 0.75f),
                                maxLines = 1,
                            )
                        }
                    }
                }
            }

            // Elevated interactive Liquid Glass lens droplet while dragging across tabs
            if (lensProgress > 0.02f) {
                val stretch = abs(smoothVelocity) * 0.08f
                val dropletScaleX = 1f + 0.12f * lensProgress + stretch
                val dropletScaleY = 1f + 0.16f * lensProgress - stretch * 0.35f
                val lensMod = if (android.os.Build.VERSION.SDK_INT >= 33) {
                    Modifier.drawBackdrop(
                        backdrop = dockContentBackdrop,
                        shape = { pillShape },
                        effects = {
                            vibrancy()
                            lens(
                                refractionHeight = (14f * lensProgress).dp.toPx(),
                                refractionAmount = (26f * lensProgress).dp.toPx(),
                                chromaticAberration = true,
                            )
                        },
                        onDrawSurface = {
                            drawRect(
                                color = if (dark) Color.White.copy(alpha = 0.10f * lensProgress)
                                else Color.White.copy(alpha = 0.18f * lensProgress),
                            )
                        },
                    )
                } else {
                    Modifier.background(
                        if (dark) Color.White.copy(alpha = 0.18f * lensProgress)
                        else Color.White.copy(alpha = 0.36f * lensProgress),
                        pillShape,
                    )
                }
                Box(
                    modifier = Modifier
                        .zIndex(2f)
                        .offset(x = animX)
                        .width(slotW)
                        .fillMaxHeight()
                        .graphicsLayer {
                            scaleX = dropletScaleX
                            scaleY = dropletScaleY
                            alpha = lensProgress
                        }
                        .clip(pillShape)
                        .then(lensMod),
                ) {
                    Surface(
                        modifier = Modifier.fillMaxSize(),
                        shape = pillShape,
                        color = Color.Transparent,
                        border = BorderStroke(
                            width = 1.dp,
                            brush = Brush.verticalGradient(
                                listOf(
                                    Color.White.copy(alpha = if (dark) 0.55f else 0.95f),
                                    Color.White.copy(alpha = if (dark) 0.12f else 0.32f),
                                ),
                            ),
                        ),
                    ) {}
                }
            }
        }
    }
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
