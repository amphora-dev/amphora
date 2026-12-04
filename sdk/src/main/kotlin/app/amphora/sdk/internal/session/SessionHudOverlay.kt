package app.amphora.sdk.internal.session

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Process
import android.system.Os
import android.system.OsConstants
import android.text.format.DateFormat
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.edit
import app.amphora.sdk.R
import app.amphora.sdk.internal.window.PresentMetrics
import app.amphora.sdk.internal.window.ScaleMode
import app.amphora.sdk.internal.window.SurfaceTransform
import app.amphora.sdk.internal.window.TouchMode
import app.amphora.sdk.internal.window.TrackpadCursorState
import app.amphora.ui.theme.Amphora
import java.io.File
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

/**
 * Layer 1 — Strictly non-interactive full-screen in-session overlay (hosted inside a
 * touch-passthrough wrapper so zero touch events are ever intercepted):
 * 1. Trackpad virtual cursor projected cleanly through [SurfaceTransform].
 * 2. First-launch back-gesture menu hint pill (top-center, auto-fades after 3s).
 * 3. Brief receipt pill when switching scaling or touch mode.
 */
@Composable
internal fun SessionHudLayer(ui: SessionUi, transform: SurfaceTransform?, cursor: TrackpadCursorState) {
    if (ui.stage != Stage.Running) return

    Box(Modifier.fillMaxSize()) {
        if (ui.touchMode == TouchMode.Trackpad && transform != null) {
            TrackpadCursorIndicator(cursor = cursor, transform = transform)
        }

        Box(
            Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(horizontal = 14.dp, vertical = 12.dp),
        ) {
            FirstLaunchMenuHint(
                runningSince = ui.runningSince,
                menuOpen = ui.menuOpen,
                modifier = Modifier.align(Alignment.TopCenter).padding(top = 22.dp),
            )

            ModeChangeReceipt(
                scale = ui.scale,
                touchMode = ui.touchMode,
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 12.dp),
            )
        }
    }
}

internal data class BatteryTelemetry(
    val percent: Int? = null,
    val tempC: Float? = null,
    val powerWatts: Float? = null,
    val onAc: Boolean = false,
)

private data class HudSample(
    val metrics: PresentMetrics = PresentMetrics.Idle,
    val fpsHistory: List<Float> = emptyList(),
    val battery: BatteryTelemetry = BatteryTelemetry(),
    val rssMiB: Long? = null,
    val clock: String = "",
)

/**
 * Layer 1.5 — Self-sized floating performance HUD hosted in [SessionActivity]'s draggable,
 * lockable container so the rest of the game surface remains 100% touch-passthrough.
 */
@Composable
internal fun PerformanceHudFloat(ui: SessionUi, presentMetrics: () -> PresentMetrics, modifier: Modifier = Modifier) {
    if (ui.stage != Stage.Running || ui.hud == HudMode.Off) return
    val context = LocalContext.current
    val detail = ui.hud == HudMode.Detail
    val needBattery = ui.hud != HudMode.Mini
    val pollMs = if (detail) HUD_DETAIL_POLL_MS else HUD_BAR_POLL_MS
    val history = remember { mutableStateListOf<Float>() }
    val sample by produceState(HudSample(), ui.hud) {
        val pkg = context.packageName
        var lastSlowAt = 0L
        var cachedBattery = BatteryTelemetry()
        var cachedRss: Long? = null
        while (isActive) {
            val metrics = presentMetrics()
            if (metrics.active && metrics.fps >= 0.5f) {
                history.add(metrics.fps)
                if (history.size > FPS_HISTORY_POINTS) history.removeAt(0)
            }
            val nowMs = System.currentTimeMillis()
            if (lastSlowAt == 0L || nowMs - lastSlowAt >= SLOW_TELEMETRY_MS) {
                lastSlowAt = nowMs
                cachedBattery =
                    if (needBattery) {
                        withContext(Dispatchers.IO) {
                            readBatteryTelemetry(context)
                        }
                    } else {
                        BatteryTelemetry()
                    }
                cachedRss = if (detail) withContext(Dispatchers.IO) { readWineRssMiB(hostPackage = pkg) } else null
            }
            val clock = if (detail) DateFormat.getTimeFormat(context).format(Date()) else ""
            value = HudSample(
                metrics = metrics,
                fpsHistory = history.toList(),
                battery = cachedBattery,
                rssMiB = cachedRss,
                clock = clock,
            )
            delay(pollMs)
        }
    }

    when (ui.hud) {
        HudMode.Off -> Unit
        HudMode.Mini -> MiniFpsBadge(sample = sample, opacity = ui.hudOpacity, modifier = modifier)
        HudMode.Fps -> BarHudPill(sample = sample, opacity = ui.hudOpacity, modifier = modifier)
        HudMode.Detail -> GraphHudCard(sample = sample, opacity = ui.hudOpacity, modifier = modifier)
    }
}

private fun hudTextShadow(opacity: HudOpacity): Shadow? = if (opacity == HudOpacity.Ghost) {
    Shadow(color = Color.Black.copy(alpha = 0.72f), offset = Offset(0f, 1f), blurRadius = 4f)
} else {
    null
}

/**
 * Minimal FPS-only badge (`display.hud = mini`):
 * 24dp tall, tabular min-width so 2-digit / 3-digit FPS never jitters horizontally.
 */
@Composable
private fun MiniFpsBadge(sample: HudSample, opacity: HudOpacity, modifier: Modifier = Modifier) {
    val colors = Amphora.colors
    val hasFps = sample.metrics.active && sample.metrics.fps >= 0.5f
    val shape = RoundedCornerShape(6.dp)
    val shadow = hudTextShadow(opacity)
    Row(
        modifier = modifier
            .height(24.dp)
            .clip(shape)
            .background(colors.canvas.copy(alpha = opacity.bgAlpha))
            .border(0.75.dp, colors.hairlineStrong.copy(alpha = opacity.borderAlpha), shape)
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Box(Modifier.size(5.dp).clip(CircleShape).background(if (hasFps) colors.accent else colors.textFaint))
        Text(
            text = if (hasFps) "${sample.metrics.fps.roundToInt()}" else "—",
            style = Amphora.type.monoLarge.copy(fontSize = 13.sp, fontWeight = FontWeight.SemiBold, shadow = shadow),
            color = if (hasFps) colors.text else colors.textFaint,
            textAlign = TextAlign.End,
            maxLines = 1,
            modifier = Modifier.widthIn(min = 24.dp),
        )
        Text(
            text = "FPS",
            style = Amphora.type.monoSmall.copy(fontSize = 10.sp, shadow = shadow),
            color = colors.textMuted,
            maxLines = 1,
        )
    }
}

/**
 * Compact 24dp horizontal telemetry bar (`display.hud = fps`):
 * Quiet instrument style — pure white tabular FPS, muted hairlined telemetry, color only on alerts.
 */
@Composable
private fun BarHudPill(sample: HudSample, opacity: HudOpacity, modifier: Modifier = Modifier) {
    val colors = Amphora.colors
    val hasFps = sample.metrics.active && sample.metrics.fps >= 0.5f
    val shadow = hudTextShadow(opacity)
    val segments = buildList {
        sample.battery.tempC?.let { temp ->
            add(String.format(Locale.US, "%.0f°C", temp) to tempColor(temp))
        }
        when {
            sample.battery.onAc -> add("AC" to colors.textMuted)
            sample.battery.powerWatts != null ->
                add(String.format(Locale.US, "%.1fW", sample.battery.powerWatts) to colors.textMuted)
        }
        sample.battery.percent?.let { pct ->
            add("$pct%" to batteryColor(pct, sample.battery.onAc))
        }
    }
    if (!hasFps && segments.isEmpty()) return

    val shape = RoundedCornerShape(6.dp)
    Row(
        modifier = modifier
            .height(24.dp)
            .clip(shape)
            .background(colors.canvas.copy(alpha = opacity.bgAlpha))
            .border(0.75.dp, colors.hairlineStrong.copy(alpha = opacity.borderAlpha), shape)
            .padding(horizontal = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        if (hasFps) {
            val fpsInt = sample.metrics.fps.roundToInt()
            val msText = String.format(Locale.US, "%.1fms", sample.metrics.frameTimeMs)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                Box(Modifier.size(5.dp).clip(CircleShape).background(colors.accent))
                Text(
                    text = "$fpsInt",
                    style = Amphora.type.monoLarge.copy(
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        shadow = shadow,
                    ),
                    color = colors.text,
                    textAlign = TextAlign.End,
                    maxLines = 1,
                    modifier = Modifier.widthIn(min = 24.dp),
                )
                Text(
                    text = "FPS · $msText",
                    style = Amphora.type.monoSmall.copy(fontSize = 10.5.sp, shadow = shadow),
                    color = colors.textMuted,
                    maxLines = 1,
                )
            }
        }
        segments.forEachIndexed { index, (text, color) ->
            if (hasFps || index > 0) {
                Box(Modifier.width(1.dp).height(10.dp).background(colors.hairlineStrong))
            }
            Text(
                text = text,
                style = Amphora.type.monoSmall.copy(fontSize = 10.5.sp, shadow = shadow),
                color = color,
                maxLines = 1,
            )
        }
    }
}

/**
 * Compact 204dp narrow instrument card (`display.hud = detail`):
 * Strictly width-bounded so it tucks cleanly into any corner — never stretches across the display.
 */
@Composable
private fun GraphHudCard(sample: HudSample, opacity: HudOpacity, modifier: Modifier = Modifier) {
    val colors = Amphora.colors
    val shadow = hudTextShadow(opacity)
    val hasLiveFps = sample.metrics.active && sample.metrics.fps >= 0.5f
    var lastFpsAt by remember { mutableLongStateOf(0L) }
    val nowMs = System.currentTimeMillis()
    if (hasLiveFps) lastFpsAt = nowMs
    val showFpsSection = hasLiveFps || (lastFpsAt > 0L && nowMs - lastFpsAt < FPS_HOLD_MS)
    val shape = RoundedCornerShape(8.dp)
    val deviceParts = buildList {
        sample.battery.tempC?.let { temp ->
            add(String.format(Locale.US, "%.1f°C", temp) to tempColor(temp))
        }
        when {
            sample.battery.onAc -> add("AC" to colors.textMuted)
            sample.battery.powerWatts != null ->
                add(String.format(Locale.US, "%.1fW", sample.battery.powerWatts) to colors.textMuted)
        }
        sample.battery.percent?.let { pct ->
            add("$pct%" to batteryColor(pct, sample.battery.onAc))
        }
    }
    val hasMetaRow = sample.rssMiB != null || sample.clock.isNotEmpty()
    if (!showFpsSection && deviceParts.isEmpty() && !hasMetaRow) return

    Column(
        modifier = modifier
            .width(DetailCardWidth)
            .clip(shape)
            .background(colors.canvas.copy(alpha = opacity.bgAlpha))
            .border(0.75.dp, colors.hairlineStrong.copy(alpha = opacity.borderAlpha), shape)
            .padding(horizontal = 10.dp, vertical = 7.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        if (showFpsSection) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.Bottom,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = if (hasLiveFps) "${sample.metrics.fps.roundToInt()}" else "—",
                        style = Amphora.type.monoDisplay.copy(
                            fontSize = 20.sp,
                            lineHeight = 22.sp,
                            shadow = shadow,
                        ),
                        color = if (hasLiveFps) colors.text else colors.textFaint,
                        maxLines = 1,
                    )
                    Text(
                        text = "FPS",
                        style = Amphora.type.overline.copy(fontSize = 9.sp, shadow = shadow),
                        color = colors.textFaint,
                        maxLines = 1,
                        modifier = Modifier.padding(bottom = 2.dp),
                    )
                }
                val statsText =
                    if (hasLiveFps) {
                        val ms = String.format(Locale.US, "%.1fms", sample.metrics.frameTimeMs)
                        if (sample.metrics.low1Fps >= 0.5f) {
                            "1% ${sample.metrics.low1Fps.roundToInt()} · $ms"
                        } else {
                            ms
                        }
                    } else {
                        "—"
                    }
                Text(
                    text = statsText,
                    style = Amphora.type.monoSmall.copy(fontSize = 9.5.sp, shadow = shadow),
                    color = colors.textMuted,
                    maxLines = 1,
                    modifier = Modifier.padding(bottom = 2.dp),
                )
            }
            FpsHistoryGraph(
                samples = sample.fpsHistory,
                shadow = shadow,
                modifier = Modifier.fillMaxWidth().height(38.dp),
            )
            Box(Modifier.fillMaxWidth().height(1.dp).background(colors.hairline.copy(alpha = opacity.borderAlpha)))
        }
        if (deviceParts.isNotEmpty()) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                if (!showFpsSection) {
                    Box(Modifier.size(5.dp).clip(CircleShape).background(colors.accent))
                }
                deviceParts.forEachIndexed { index, (text, color) ->
                    if (index > 0) {
                        Text(
                            text = "·",
                            style = Amphora.type.monoSmall.copy(fontSize = 10.sp, shadow = shadow),
                            color = colors.textFaint,
                        )
                    }
                    Text(
                        text = text,
                        style = Amphora.type.monoSmall.copy(fontSize = 10.sp, shadow = shadow),
                        color = color,
                        maxLines = 1,
                    )
                }
            }
        }
        if (hasMetaRow) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = sample.rssMiB?.let { "$it MiB" }.orEmpty(),
                    style = Amphora.type.monoSmall.copy(fontSize = 9.5.sp, shadow = shadow),
                    color = colors.textFaint,
                    maxLines = 1,
                )
                Text(
                    text = sample.clock,
                    style = Amphora.type.monoSmall.copy(fontSize = 9.5.sp, shadow = shadow),
                    color = colors.textFaint,
                    maxLines = 1,
                )
            }
        }
    }
}

/**
 * Dense 96-point real FPS history curve (~9.6s at 10 Hz): micro-step scrolling without a
 * continuous 120/144Hz Choreographer animation so the host window stays quiet for the game.
 */
@Composable
private fun FpsHistoryGraph(samples: List<Float>, shadow: Shadow?, modifier: Modifier = Modifier) {
    val colors = Amphora.colors
    val peak = samples.maxOrNull() ?: 60f
    val maxFps =
        when {
            peak <= 62f -> 60f
            peak <= 92f -> 90f
            peak <= 124f -> 120f
            else -> (((peak / 30f).toInt() + 1) * 30f)
        }
    val midFps = maxFps / 2f

    Box(modifier) {
        Canvas(Modifier.fillMaxSize().padding(end = 22.dp)) {
            val padY = 4.dp.toPx()
            val usableH = (size.height - padY * 2f).coerceAtLeast(1f)
            val dash = PathEffect.dashPathEffect(floatArrayOf(3f, 4f))
            fun yFor(fps: Float): Float = padY + usableH * (1f - (fps.coerceIn(0f, maxFps) / maxFps))

            drawLine(
                color = colors.hairlineStrong.copy(alpha = 0.45f),
                start = Offset(0f, yFor(maxFps)),
                end = Offset(size.width, yFor(maxFps)),
                strokeWidth = 1f,
                pathEffect = dash,
            )
            drawLine(
                color = colors.hairline.copy(alpha = 0.55f),
                start = Offset(0f, yFor(midFps)),
                end = Offset(size.width, yFor(midFps)),
                strokeWidth = 1f,
                pathEffect = dash,
            )

            if (samples.isEmpty()) return@Canvas
            val n = samples.size
            val stepX = size.width / (FPS_HISTORY_POINTS - 1).toFloat()
            val startX = size.width - (n - 1) * stepX
            val strokePx = 1.6.dp.toPx()
            val lineColor = androidx.compose.ui.graphics.lerp(colors.accent, Color.White, 0.28f)

            if (n == 1) {
                val y = yFor(samples[0])
                drawCircle(
                    color = colors.accent.copy(alpha = 0.35f),
                    radius = 4.2.dp.toPx(),
                    center = Offset(size.width, y),
                )
                drawCircle(color = Color.White, radius = 2.0.dp.toPx(), center = Offset(size.width, y))
                return@Canvas
            }

            // Light 3-point weighted smoothing (0.2 / 0.6 / 0.2) + quadratic midpoint Bézier.
            val pts = Array(n) { i ->
                val v =
                    when (i) {
                        0, n - 1 -> samples[i]
                        else -> samples[i - 1] * 0.2f + samples[i] * 0.6f + samples[i + 1] * 0.2f
                    }
                Offset(startX + i * stepX, yFor(v))
            }

            val linePath = Path().apply {
                moveTo(pts[0].x, pts[0].y)
                for (i in 1 until n - 1) {
                    val midX = (pts[i].x + pts[i + 1].x) * 0.5f
                    val midY = (pts[i].y + pts[i + 1].y) * 0.5f
                    quadraticTo(pts[i].x, pts[i].y, midX, midY)
                }
                lineTo(pts[n - 1].x, pts[n - 1].y)
            }
            val fillPath = Path().apply {
                addPath(linePath)
                lineTo(pts[n - 1].x, size.height)
                lineTo(pts[0].x, size.height)
                close()
            }

            drawPath(
                path = fillPath,
                brush = Brush.verticalGradient(
                    colors = listOf(colors.accent.copy(alpha = 0.36f), colors.accent.copy(alpha = 0.02f)),
                    startY = 0f,
                    endY = size.height,
                ),
            )
            drawPath(
                path = linePath,
                color = lineColor,
                style = Stroke(width = strokePx, cap = StrokeCap.Round, join = StrokeJoin.Round),
            )
            val tip = pts[n - 1]
            drawCircle(color = colors.accent.copy(alpha = 0.35f), radius = 4.2.dp.toPx(), center = tip)
            drawCircle(color = Color.White, radius = 2.0.dp.toPx(), center = tip)
        }

        Column(
            modifier = Modifier.fillMaxHeight().align(Alignment.CenterEnd).padding(vertical = 1.dp),
            horizontalAlignment = Alignment.End,
        ) {
            Text(
                text = "${maxFps.roundToInt()}",
                style = Amphora.type.monoSmall.copy(fontSize = 8.sp, lineHeight = 9.sp, shadow = shadow),
                color = colors.textFaint,
                maxLines = 1,
            )
            Spacer(Modifier.weight(1f))
            Text(
                text = "${midFps.roundToInt()}",
                style = Amphora.type.monoSmall.copy(fontSize = 8.sp, lineHeight = 9.sp, shadow = shadow),
                color = colors.textFaint,
                maxLines = 1,
            )
            Spacer(Modifier.weight(1f))
        }
    }
}

@Composable
private fun tempColor(tempC: Float): Color {
    val colors = Amphora.colors
    return when {
        tempC >= 46f -> colors.danger
        tempC >= 42f -> colors.warn
        else -> colors.textMuted
    }
}

@Composable
private fun batteryColor(percent: Int, onAc: Boolean): Color {
    val colors = Amphora.colors
    if (onAc) return colors.textMuted
    return when {
        percent <= 10 -> colors.danger
        percent <= 20 -> colors.warn
        else -> colors.textMuted
    }
}

@Composable
private fun FirstLaunchMenuHint(runningSince: Long?, menuOpen: Boolean, modifier: Modifier = Modifier) {
    val colors = Amphora.colors
    val context = LocalContext.current
    var visible by remember(runningSince) { mutableStateOf(false) }
    LaunchedEffect(runningSince) {
        if (runningSince == null) return@LaunchedEffect
        val prefs = context.getSharedPreferences(UX_PREFS, Context.MODE_PRIVATE)
        val shownCount = prefs.getInt(KEY_MENU_HINT_COUNT, 0)
        if (shownCount >= MAX_MENU_HINT_SESSIONS) return@LaunchedEffect
        prefs.edit { putInt(KEY_MENU_HINT_COUNT, shownCount + 1) }
        visible = true
        delay(MENU_HINT_DURATION_MS)
        visible = false
    }
    AnimatedVisibility(
        visible = visible && !menuOpen,
        enter = fadeIn(tween(240)),
        exit = fadeOut(tween(420)),
        modifier = modifier,
    ) {
        val shape = RoundedCornerShape(50)
        Row(
            modifier =
            Modifier
                .clip(shape)
                .background(colors.surface.copy(alpha = 0.82f))
                .border(1.dp, colors.hairlineStrong, shape)
                .padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(colors.accent),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = stringResource(R.string.amphora_hud_menu_hint),
                style = Amphora.type.monoSmall,
                color = colors.text,
            )
        }
    }
}

@Composable
private fun ModeChangeReceipt(scale: ScaleMode, touchMode: TouchMode, modifier: Modifier = Modifier) {
    val colors = Amphora.colors
    val scaleLabel by rememberUpdatedState(
        stringResource(R.string.amphora_kv_scaling) +
            " · " +
            stringResource(
                when (scale) {
                    ScaleMode.Fit -> R.string.amphora_scale_fit
                    ScaleMode.Stretch -> R.string.amphora_scale_stretch
                    ScaleMode.Integer -> R.string.amphora_scale_integer
                },
            ),
    )
    val touchLabel by rememberUpdatedState(
        stringResource(R.string.amphora_menu_touch) +
            " · " +
            stringResource(
                when (touchMode) {
                    TouchMode.Direct -> R.string.amphora_touch_direct_short
                    TouchMode.Trackpad -> R.string.amphora_opt_touch_pad
                },
            ),
    )
    val initialScale = remember { arrayOf(scale) }
    val initialTouch = remember { arrayOf(touchMode) }
    var receipt by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(scale) {
        if (scale != initialScale[0]) {
            initialScale[0] = scale
            receipt = scaleLabel
            delay(MODE_RECEIPT_MS)
            receipt = null
        }
    }
    LaunchedEffect(touchMode) {
        if (touchMode != initialTouch[0]) {
            initialTouch[0] = touchMode
            receipt = touchLabel
            delay(MODE_RECEIPT_MS)
            receipt = null
        }
    }

    AnimatedVisibility(
        visible = receipt != null,
        enter = fadeIn(tween(150)),
        exit = fadeOut(tween(260)),
        modifier = modifier,
    ) {
        val text = receipt ?: return@AnimatedVisibility
        val shape = RoundedCornerShape(50)
        Box(
            Modifier
                .clip(shape)
                .background(colors.canvas.copy(alpha = 0.84f))
                .border(1.dp, colors.accent.copy(alpha = 0.45f), shape)
                .padding(horizontal = 12.dp, vertical = 5.dp),
        ) {
            Text(text = text, style = Amphora.type.monoSmall, color = colors.text)
        }
    }
}

@Composable
private fun TrackpadCursorIndicator(cursor: TrackpadCursorState, transform: SurfaceTransform) {
    val colors = Amphora.colors
    var idle by remember { mutableStateOf(false) }
    LaunchedEffect(cursor.lastMovedMs, cursor.dragging) {
        idle = false
        if (!cursor.dragging) {
            delay(CURSOR_IDLE_MS)
            idle = true
        }
    }
    val alpha by animateFloatAsState(
        targetValue = if (idle && !cursor.dragging) 0.48f else 1f,
        animationSpec = tween(260),
        label = "cursorAlpha",
    )

    val outlineColor = colors.canvas.copy(alpha = alpha)
    val fillColor = (if (cursor.dragging) colors.accent else colors.text).copy(alpha = alpha)
    val accentRingColor = colors.accent.copy(alpha = if (cursor.dragging) 0.85f * alpha else 0.35f * alpha)

    Canvas(Modifier.fillMaxSize()) {
        val sx = transform.offsetX + cursor.x * transform.scaleX
        val sy = transform.offsetY + cursor.y * transform.scaleY
        if (sx < -32f || sy < -32f || sx > size.width + 32f || sy > size.height + 32f) return@Canvas

        val scale = density
        if (cursor.dragging) {
            drawCircle(
                color = accentRingColor,
                radius = 12f * scale,
                center = Offset(sx, sy),
                style = Stroke(width = 1.6f * scale),
            )
        }

        val pointer =
            Path().apply {
                moveTo(sx, sy)
                lineTo(sx, sy + 18f * scale)
                lineTo(sx + 4.8f * scale, sy + 13.6f * scale)
                lineTo(sx + 8.6f * scale, sy + 20.4f * scale)
                lineTo(sx + 11.4f * scale, sy + 19f * scale)
                lineTo(sx + 7.6f * scale, sy + 12.2f * scale)
                lineTo(sx + 13.5f * scale, sy + 12.2f * scale)
                close()
            }
        drawPath(
            path = pointer,
            color = outlineColor,
            style = Stroke(width = 2.6f * scale, cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
        drawPath(path = pointer, color = fillColor)
    }
}

internal fun readBatteryTempC(context: Context): Float? = readBatteryTelemetry(context).tempC

internal fun readBatteryTelemetry(context: Context): BatteryTelemetry {
    val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        ?: return BatteryTelemetry()
    val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
    val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
    val percent = if (level >= 0 && scale > 0) ((level * 100f) / scale).roundToInt().coerceIn(0, 100) else null
    val tenths = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
    val tempC = if (tenths > 0) tenths / 10f else null
    val plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
    val voltageMv = intent.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0)

    val powerWatts =
        if (!plugged && voltageMv > 0) {
            val bm = context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
            val raw = bm?.getLongProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW) ?: Long.MIN_VALUE
            if (raw != Long.MIN_VALUE && raw != 0L) {
                val absCurrent = abs(raw)
                // Android standard is microamps (e.g. 1_500_000 uA); normalize devices that report milliamps.
                val microAmps = if (absCurrent in 100L..15_000L) absCurrent * 1000L else absCurrent
                val watts = (microAmps.toDouble() * voltageMv.toDouble() / 1_000_000_000.0).toFloat()
                watts.takeIf { it in 0.2f..45f }
            } else {
                null
            }
        } else {
            null
        }
    return BatteryTelemetry(percent = percent, tempC = tempC, powerWatts = powerWatts, onAc = plugged)
}

/**
 * Sums resident memory (MiB) of the Wine session's own native processes visible under
 * our app UID (`hidepid=2`), excluding the Android JVM host processes (`hostPackage` and
 * `hostPackage:*`) and `selfPid`. Returns null if no Wine child processes are readable.
 */
internal fun readWineRssMiB(
    hostPackage: String,
    procDir: File = File("/proc"),
    selfPid: Int = Process.myPid(),
    pageSize: Long = runCatching { Os.sysconf(OsConstants._SC_PAGESIZE) }.getOrDefault(4096L).coerceAtLeast(4096L),
): Long? {
    val entries = procDir.listFiles() ?: return null
    val colonPrefix = "$hostPackage:"
    var totalPages = 0L
    var matched = 0
    for (entry in entries) {
        val pid = entry.name.toIntOrNull() ?: continue
        if (pid == selfPid) continue
        val cmdline =
            runCatching { File(entry, "cmdline").readBytes() }.getOrNull() ?: continue
        if (cmdline.isEmpty()) continue
        val arg0End = cmdline.indexOf(0.toByte()).let { if (it < 0) cmdline.size else it }
        val arg0 = String(cmdline, 0, arg0End, Charsets.UTF_8).trim()
        if (arg0.isEmpty() || arg0 == hostPackage || arg0.startsWith(colonPrefix)) continue
        val statm =
            runCatching { File(entry, "statm").readText().trim() }.getOrNull() ?: continue
        val residentPages = statm.split(' ').getOrNull(1)?.toLongOrNull() ?: continue
        if (residentPages > 0L) {
            totalPages += residentPages
            matched++
        }
    }
    if (matched == 0) return null
    return (totalPages * pageSize) / (1024L * 1024L)
}

private val DetailCardWidth = 204.dp
private const val FPS_HISTORY_POINTS = 96
private const val HUD_DETAIL_POLL_MS = 100L
private const val HUD_BAR_POLL_MS = 250L
private const val SLOW_TELEMETRY_MS = 1_000L
private const val FPS_HOLD_MS = 3_000L
private const val MENU_HINT_DURATION_MS = 3_000L
private const val MAX_MENU_HINT_SESSIONS = 3
private const val MODE_RECEIPT_MS = 1_200L
private const val CURSOR_IDLE_MS = 2_400L
private const val UX_PREFS = "amphora_session_ux"
private const val KEY_MENU_HINT_COUNT = "menu_hint_count"
