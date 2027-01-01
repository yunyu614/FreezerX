package dev.freezerx.app.ui

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.kyant.capsule.ContinuousRoundedRectangle
import dev.freezerx.app.power.AppUsageSlice
import dev.freezerx.app.power.PowerSample
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Date
import java.util.Locale
import kotlin.math.abs

enum class ChartMetric(val label: String, val unit: String) {
    POWER("功耗", "W"),
    BATTERY("电量", "%"),
    TEMP("温度", "°C"),
}

/**
 * Interactive dual-track power chart:
 *  - Upper track: animated smooth cubic Bezier curve with gradient fill + screen-on/off shading
 *    + touch-to-scrub crosshair.
 *  - Lower track: synchronized foreground app timeline with real app icons positioned on the
 *    dominant segments so users immediately see which app caused each power spike.
 */
@Composable
fun PowerTimelineChart(
    samples: List<PowerSample>,
    slices: List<AppUsageSlice>,
    modifier: Modifier = Modifier,
) {
    var selectedIdx by remember { mutableStateOf<Int?>(null) }
    val safeSelectedIdx = selectedIdx?.takeIf { it in samples.indices }
    var targetReveal by remember { mutableStateOf(0f) }
    LaunchedEffect(Unit) { targetReveal = 1f }
    val reveal by animateFloatAsState(
        targetValue = targetReveal,
        animationSpec = tween(durationMillis = 550, easing = FastOutSlowInEasing),
        label = "curveReveal",
    )

    val colors = LocalFreezerPalette.current
    val dark = LocalFreezerDark.current
    val powerColor = colors.accent
    val batteryColor = Color(0xFF10B981)
    val tempColor = Color(0xFFF59E0B)
    val screenOnBand = colors.accent.copy(alpha = 0.06f)
    val chargingBand = Color(0xFF10B981).copy(alpha = 0.09f)
    val gridColor = colors.separator.copy(alpha = 0.55f)
    val pm = LocalContext.current.packageManager

    Column(modifier = modifier) {
        // Scrubbing tooltip header
        val activeSample = safeSelectedIdx?.let { samples.getOrNull(it) } ?: samples.lastOrNull()
        if (activeSample != null) {
            val fgPkg = activeSample.foregroundPackage
            val fgName = fgPkg?.let { rememberAppLabel(it) }
            Surface(
                shape = ContinuousRoundedRectangle(16.dp),
                color = if (dark) Color.White.copy(alpha = 0.08f) else Color.White.copy(alpha = 0.62f),
                contentColor = colors.content,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (activeSample.foregroundPackage != null) {
                        AppIconBadge(activeSample.foregroundPackage, fgName ?: "", size = 24.dp)
                    }
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = buildString {
                                append(formatChartTime(activeSample.timestamp))
                                append(" · ")
                                append(if (activeSample.screenOn) (fgName ?: "亮屏") else "息屏待机")
                            },
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.content,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = String.format(
                                Locale.US,
                                "%.2fW · %d%% · %.1f°C · 已冻 %d",
                                abs(activeSample.powerMw) / 1000.0,
                                activeSample.level,
                                activeSample.tempDeciC / 10.0,
                                activeSample.frozenCount,
                            ),
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.secondaryContent,
                        )
                    }
                    if (selectedIdx != null) {
                        Text(
                            "拖动查看中",
                            style = MaterialTheme.typography.labelSmall,
                            color = powerColor,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
        }

        if (samples.size < 2) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(170.dp)
                    .clip(ContinuousRoundedRectangle(16.dp))
                    .background(if (dark) Color.White.copy(alpha = 0.06f) else Color.White.copy(alpha = 0.45f)),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    "正在采集实时曲线数据（约 5 秒后呈现）…",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.secondaryContent,
                )
            }
            return
        }

        val rawPowerVals = remember(samples) {
            samples.map { s ->
                val w = abs(s.powerMw) / 1000f
                if (!s.charging) w.coerceAtMost(25f) else w.coerceAtMost(120f)
            }
        }
        val maxPower = remember(rawPowerVals) {
            val sorted = rawPowerVals.sorted()
            val p95 = sorted[((sorted.size - 1) * 0.95).toInt().coerceIn(0, sorted.lastIndex)]
            (p95 * 1.25f).coerceAtLeast(1.5f)
        }
        val powerVals = remember(rawPowerVals, maxPower) { rawPowerVals.map { it.coerceAtMost(maxPower) } }
        val battVals = remember(samples) { samples.map { it.level.toFloat() } }
        val tempVals = remember(samples) { samples.map { it.tempDeciC / 10f } }
        val minTemp = (tempVals.min() - 2f).coerceAtLeast(15f)
        val maxTemp = (tempVals.max() + 2f).coerceAtLeast(minTemp + 5f)

        val minTs = samples.first().timestamp
        val maxTs = samples.last().timestamp
        val timeSpanMs = (maxTs - minTs).coerceAtLeast(1L)
        fun xRatioFor(ts: Long): Float = ((ts - minTs).toFloat() / timeSpanMs.toFloat()).coerceIn(0f, 1f)
        fun nearestIdxForRatio(ratio: Float): Int {
            val targetTs = minTs + (ratio.coerceIn(0f, 1f) * timeSpanMs).toLong()
            var best = 0
            var bestDiff = Long.MAX_VALUE
            for (i in samples.indices) {
                val d = kotlin.math.abs(samples[i].timestamp - targetTs)
                if (d < bestDiff) {
                    bestDiff = d
                    best = i
                }
            }
            return best
        }

        // Upper track: unified multi-metric chart (real timestamp X-axis aligned with AppIconTimelineStrip)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(175.dp)
                .pointerInput(samples) {
                    detectTapGestures { offset ->
                        val ratio = (offset.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                        selectedIdx = nearestIdxForRatio(ratio)
                    }
                }
                .pointerInput(samples) {
                    detectHorizontalDragGestures(
                        onDragEnd = { selectedIdx = null },
                        onDragCancel = { selectedIdx = null },
                    ) { change, _ ->
                        val ratio = (change.position.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                        selectedIdx = nearestIdxForRatio(ratio)
                    }
                },
        ) {
            Canvas(Modifier.fillMaxSize()) {
                val w = size.width
                val h = size.height
                val topPad = 14.dp.toPx()
                val botPad = 12.dp.toPx()
                val usableH = (h - topPad - botPad).coerceAtLeast(1f)
                fun xAt(i: Int): Float = xRatioFor(samples[i].timestamp) * w

                for (i in 0 until samples.lastIndex) {
                    val s = samples[i]
                    val x0 = xAt(i)
                    val x1 = xAt(i + 1)
                    val segW = (x1 - x0).coerceAtLeast(1f)
                    if (s.charging) {
                        drawRect(chargingBand, Offset(x0, 0f), Size(segW + 1f, h))
                    } else if (s.screenOn) {
                        drawRect(screenOnBand, Offset(x0, 0f), Size(segW + 1f, h))
                    }
                }

                val dash = PathEffect.dashPathEffect(floatArrayOf(8f, 8f), 0f)
                for (g in 0..3) {
                    val y = topPad + usableH * (g / 3f)
                    drawLine(gridColor, Offset(0f, y), Offset(w, y), strokeWidth = 1f, pathEffect = dash)
                }

                fun smoothPath(pts: List<Offset>): Path = Path().apply {
                    moveTo(pts.first().x, pts.first().y)
                    for (i in 1 until pts.size) {
                        val prev = pts[i - 1]
                        val curr = pts[i]
                        val cx = (prev.x + curr.x) / 2f
                        cubicTo(cx, prev.y, cx, curr.y, curr.x, curr.y)
                    }
                }

                val powerPts = List(powerVals.size) { i ->
                    val norm = (powerVals[i] / maxPower).coerceIn(0f, 1f)
                    Offset(xAt(i), topPad + usableH * (1f - norm))
                }
                val battPts = List(battVals.size) { i ->
                    val norm = (battVals[i] / 100f).coerceIn(0f, 1f)
                    Offset(xAt(i), topPad + usableH * (1f - norm))
                }
                val tempPts = List(tempVals.size) { i ->
                    val norm = ((tempVals[i] - minTemp) / (maxTemp - minTemp)).coerceIn(0f, 1f)
                    Offset(xAt(i), topPad + usableH * (1f - norm))
                }

                val powerLine = smoothPath(powerPts)
                val powerFill = Path().apply {
                    addPath(powerLine)
                    lineTo(powerPts.last().x, h)
                    lineTo(powerPts.first().x, h)
                    close()
                }
                val battLine = smoothPath(battPts)
                val tempLine = smoothPath(tempPts)

                clipRect(right = w * reveal) {
                    // 1. Power area fill + primary curve
                    drawPath(
                        path = powerFill,
                        brush = Brush.verticalGradient(
                            colors = listOf(powerColor.copy(alpha = 0.24f), powerColor.copy(alpha = 0.01f)),
                            startY = topPad,
                            endY = h,
                        ),
                    )
                    drawPath(powerLine, powerColor, style = Stroke(width = 2.5.dp.toPx(), cap = StrokeCap.Round))
                    // 2. Battery dashed overlay (0..100%)
                    drawPath(battLine, batteryColor.copy(alpha = 0.8f), style = Stroke(width = 1.6.dp.toPx(), pathEffect = dash, cap = StrokeCap.Round))
                    // 3. Temperature subtle overlay
                    drawPath(tempLine, tempColor.copy(alpha = 0.75f), style = Stroke(width = 1.5.dp.toPx(), cap = StrokeCap.Round))
                }

                val idx = selectedIdx
                if (idx != null && idx in powerPts.indices) {
                    val pt = powerPts[idx]
                    drawLine(powerColor.copy(alpha = 0.6f), Offset(pt.x, 0f), Offset(pt.x, h), strokeWidth = 1.5.dp.toPx(), pathEffect = dash)
                    drawCircle(powerColor.copy(alpha = 0.25f), 10.dp.toPx(), pt)
                    drawCircle(Color.White, 5.dp.toPx(), pt)
                    drawCircle(powerColor, 3.2.dp.toPx(), pt)
                }
            }

            Text(
                text = String.format(Locale.US, "%.1fW", maxPower),
                style = MaterialTheme.typography.labelSmall,
                color = powerColor,
                modifier = Modifier.align(Alignment.TopStart).padding(4.dp),
            )
            Text(
                text = "100%",
                style = MaterialTheme.typography.labelSmall,
                color = batteryColor,
                modifier = Modifier.align(Alignment.TopEnd).padding(4.dp),
            )
        }

        // Lower track: Foreground App Icon Timeline!
        Spacer(Modifier.height(8.dp))
        AppIconTimelineStrip(
            samples = samples,
            slices = slices,
        )

        Spacer(Modifier.height(4.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(
                formatChartTime(samples.first().timestamp),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                "实线=功耗 · 绿虚=电量 · 橙=温度",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.85f),
            )
            Text(
                formatChartTime(samples.last().timestamp),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * Displays proportional colored segments with real app icons underneath the power curve so each
 * time range visibly shows which app was in the foreground.
 */
@Composable
private fun AppIconTimelineStrip(
    samples: List<PowerSample>,
    slices: List<AppUsageSlice>,
) {
    val startTs = samples.first().timestamp
    val endTs = samples.last().timestamp
    val totalMs = (endTs - startTs).coerceAtLeast(1L)

    // Merge consecutive slices of the same package and pick top visible segments
    val merged = remember(slices, startTs, endTs) {
        val clipped = slices.mapNotNull { s ->
            val a = s.startTs.coerceAtLeast(startTs)
            val b = s.endTs.coerceAtMost(endTs)
            if (b - a > 1_000L) s.copy(startTs = a, endTs = b) else null
        }
        val out = ArrayList<AppUsageSlice>()
        for (s in clipped) {
            val prev = out.lastOrNull()
            if (prev != null && prev.packageName == s.packageName && s.startTs - prev.endTs < 15_000L) {
                out[out.lastIndex] = prev.copy(endTs = s.endTs, energyMwh = prev.energyMwh + s.energyMwh)
            } else {
                out += s
            }
        }
        out
    }

    // Fallback to foreground packages recorded directly on samples if slices haven't flushed yet
    val segments = remember(merged, samples) {
        if (merged.isNotEmpty()) {
            merged.map { Triple(it.packageName, it.startTs, it.endTs) }
        } else {
            val out = ArrayList<Triple<String, Long, Long>>()
            var curPkg: String? = null
            var curStart = 0L
            for (s in samples) {
                val pkg = if (s.screenOn) s.foregroundPackage else null
                if (pkg != curPkg) {
                    if (curPkg != null) out += Triple(curPkg, curStart, s.timestamp)
                    curPkg = pkg
                    curStart = s.timestamp
                }
            }
            if (curPkg != null) out += Triple(curPkg, curStart, samples.last().timestamp)
            out
        }
    }

    if (segments.isEmpty()) return

    val palette = listOf(
        Color(0xFF0EA5E9),
        Color(0xFF6366F1),
        Color(0xFF10B981),
        Color(0xFFF59E0B),
        Color(0xFFEC4899),
        Color(0xFF8B5CF6),
    )
    val pm = LocalContext.current.packageManager

    Column(Modifier.fillMaxWidth()) {
        // Proportional color bar
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(6.dp)
                .clip(RoundedCornerShape(50))
                .background(MaterialTheme.colorScheme.surfaceContainerHighest),
        ) {
            for ((pkg, a, b) in segments) {
                val x0 = ((a - startTs).toFloat() / totalMs) * size.width
                val x1 = ((b - startTs).toFloat() / totalMs) * size.width
                val color = palette[(pkg.hashCode() and 0x7fffffff) % palette.size]
                drawRect(color, Offset(x0, 0f), Size((x1 - x0).coerceAtLeast(3f), size.height))
            }
        }
        Spacer(Modifier.height(6.dp))
        // Row of top distinct app icons along the timeline
        val distinctTop = segments
            .sortedByDescending { it.third - it.second }
            .distinctBy { it.first }
            .take(6)
            .sortedBy { it.second }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            for ((pkg, a, b) in distinctTop) {
                val label = rememberAppLabel(pkg)
                Surface(
                    shape = RoundedCornerShape(50),
                    color = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.65f),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        AppIconBadge(pkg, label, size = 18.dp)
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text = formatShortSpan(b - a),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

/** Compact sparkline for the Overview dashboard card. */
@Composable
fun MiniPowerSparkline(samples: List<PowerSample>, modifier: Modifier = Modifier) {
    val lineColor = Color(0xFF0EA5E9)
    if (samples.size < 2) {
        Box(modifier, contentAlignment = Alignment.Center) {
            Text("采样中…", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        return
    }
    val values = samples.takeLast(40).map { abs(it.powerMw) / 1000f }
    val maxVal = (values.max() * 1.15f).coerceAtLeast(1.2f)
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        val step = w / (values.size - 1).coerceAtLeast(1)
        val pts = List(values.size) { i ->
            Offset(i * step, h * (1f - (values[i] / maxVal).coerceIn(0f, 1f)))
        }
        val path = Path().apply {
            moveTo(pts.first().x, pts.first().y)
            for (i in 1 until pts.size) {
                val prev = pts[i - 1]
                val curr = pts[i]
                val cx = (prev.x + curr.x) / 2f
                cubicTo(cx, prev.y, cx, curr.y, curr.x, curr.y)
            }
        }
        val fill = Path().apply {
            addPath(path)
            lineTo(pts.last().x, h)
            lineTo(pts.first().x, h)
            close()
        }
        drawPath(
            fill,
            Brush.verticalGradient(listOf(lineColor.copy(alpha = 0.25f), Color.Transparent)),
        )
        drawPath(path, lineColor, style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round))
    }
}

private fun formatShortSpan(ms: Long): String {
    val sec = (ms / 1000L).coerceAtLeast(1L)
    return when {
        sec < 60 -> "${sec}s"
        sec < 3600 -> "${sec / 60}m"
        else -> "${sec / 3600}h${(sec % 3600) / 60}m"
    }
}

private val CHART_TIME_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")
private fun formatChartTime(epochMs: Long): String =
    Instant.ofEpochMilli(epochMs).atZone(ZoneId.systemDefault()).format(CHART_TIME_FORMATTER)
