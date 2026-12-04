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
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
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
 * Layer 1 — Strictly non-interactive in-session overlay (hosted inside a touch-passthrough
 * wrapper so zero touch events are ever intercepted):
 * 1. Amphora Instrument Performance HUD (Bar / Graph, anchored inside the actual game surface rect).
 * 2. First-launch back-gesture menu hint pill (top-center, auto-fades after 3s).
 * 3. Trackpad virtual cursor projected cleanly through [SurfaceTransform].
 */
@Composable
internal fun SessionHudLayer(
    ui: SessionUi,
    presentMetrics: () -> PresentMetrics,
    transform: SurfaceTransform?,
    cursor: TrackpadCursorState,
) {
    if (ui.stage != Stage.Running) return

    BoxWithConstraints(Modifier.fillMaxSize()) {
        if (ui.touchMode == TouchMode.Trackpad && transform != null) {
            TrackpadCursorIndicator(cursor = cursor, transform = transform)
        }

        if (ui.hud != HudMode.Off) {
            val density = LocalDensity.current
            val layoutDir = LocalLayoutDirection.current
            val safe = WindowInsets.safeDrawing.asPaddingValues()
            val screenW = constraints.maxWidth.toFloat()
            val screenH = constraints.maxHeight.toFloat()
            val (startDp, topDp, endDp, bottomDp) =
                with(density) {
                    val safeLeft = safe.calculateLeftPadding(layoutDir).toPx()
                    val safeTop = safe.calculateTopPadding().toPx()
                    val safeRight = safe.calculateRightPadding(layoutDir).toPx()
                    val safeBottom = safe.calculateBottomPadding().toPx()
                    if (transform != null && screenW > 0f && screenH > 0f) {
                        val gameLeft = transform.offsetX
                        val gameTop = transform.offsetY
                        val gameRight = transform.offsetX + ui.desktop.width * transform.scaleX
                        val gameBottom = transform.offsetY + ui.desktop.height * transform.scaleY
                        val left = maxOf(safeLeft, gameLeft).coerceIn(0f, screenW)
                        val top = maxOf(safeTop, gameTop).coerceIn(0f, screenH)
                        val right = minOf(screenW - safeRight, gameRight).coerceIn(left, screenW)
                        val bottom = minOf(screenH - safeBottom, gameBottom).coerceIn(top, screenH)
                        HudBoundsPadding(
                            start = left.toDp(),
                            top = top.toDp(),
                            end = (screenW - right).coerceAtLeast(0f).toDp(),
                            bottom = (screenH - bottom).coerceAtLeast(0f).toDp(),
                        )
                    } else {
                        HudBoundsPadding(
                            start = safeLeft.toDp(),
                            top = safeTop.toDp(),
                            end = safeRight.toDp(),
                            bottom = safeBottom.toDp(),
                        )
                    }
                }

            // Mirror right-docked HUD to the left while the right-side SessionMenu is open
            // so the user can see live HUD mode/corner changes unobstructed.
            val effectiveCorner =
                if (ui.menuOpen) {
                    when (ui.hudCorner) {
                        HudCorner.TopRight -> HudCorner.TopLeft
                        HudCorner.BottomRight -> HudCorner.BottomLeft
                        else -> ui.hudCorner
                    }
                } else {
                    ui.hudCorner
                }
            val alignment =
                if (ui.virtualGamepadVisible && ui.hud == HudMode.Detail && !ui.menuOpen) {
                    Alignment.TopCenter
                } else {
                    when (effectiveCorner) {
                        HudCorner.TopLeft -> Alignment.TopStart
                        HudCorner.TopRight -> Alignment.TopEnd
                        HudCorner.BottomLeft -> Alignment.BottomStart
                        HudCorner.BottomRight -> Alignment.BottomEnd
                    }
                }

            Box(
                Modifier
                    .fillMaxSize()
                    .padding(start = startDp, top = topDp, end = endDp, bottom = bottomDp)
                    .padding(12.dp),
            ) {
                PerformanceHud(
                    ui = ui,
                    presentMetrics = presentMetrics,
                    modifier = Modifier.align(alignment),
                )
            }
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

private data class HudBoundsPadding(
    val start: androidx.compose.ui.unit.Dp,
    val top: androidx.compose.ui.unit.Dp,
    val end: androidx.compose.ui.unit.Dp,
    val bottom: androidx.compose.ui.unit.Dp,
)

internal data class BatteryTelemetry(
    val percent: Int? = null,
    val tempC: Float? = null,
    val powerWatts: Float? = null,
    val onAc: Boolean = false,
)

private data class HudSample(
    val metrics: PresentMetrics = PresentMetrics.Idle,
    val battery: BatteryTelemetry = BatteryTelemetry(),
    val rssMiB: Long? = null,
    val clock: String = "",
)

@Composable
private fun PerformanceHud(ui: SessionUi, presentMetrics: () -> PresentMetrics, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val detail = ui.hud == HudMode.Detail
    val sample by produceState(HudSample(), ui.hud) {
        val pkg = context.packageName
        while (isActive) {
            val metrics = presentMetrics()
            val battery = withContext(Dispatchers.IO) { readBatteryTelemetry(context) }
            val rss = if (detail) withContext(Dispatchers.IO) { readWineRssMiB(hostPackage = pkg) } else null
            val clock = if (detail) DateFormat.getTimeFormat(context).format(Date()) else ""
            value = HudSample(metrics = metrics, battery = battery, rssMiB = rss, clock = clock)
            delay(HUD_POLL_MS)
        }
    }

    if (detail) {
        GraphHudCard(sample = sample, modifier = modifier)
    } else {
        BarHudPill(sample = sample, modifier = modifier)
    }
}

/**
 * Compact 28dp horizontal bar (`display.hud = fps`):
 * Quiet instrument style — pure white FPS, muted hairlined telemetry, color only on alerts.
 */
@Composable
private fun BarHudPill(sample: HudSample, modifier: Modifier = Modifier) {
    val colors = Amphora.colors
    val hasFps = sample.metrics.active && sample.metrics.fps >= 0.5f
    val segments = buildList {
        sample.battery.tempC?.let { temp ->
            add(String.format(Locale.US, "%.0f°C", temp) to tempColor(temp))
        }
        when {
            sample.battery.onAc -> add("AC" to colors.textMuted)
            sample.battery.powerWatts != null ->
                add(String.format(Locale.US, "%.1f W", sample.battery.powerWatts) to colors.textMuted)
        }
        sample.battery.percent?.let { pct ->
            add("$pct%" to batteryColor(pct, sample.battery.onAc))
        }
    }
    if (!hasFps && segments.isEmpty()) return

    val shape = RoundedCornerShape(7.dp)
    Row(
        modifier = modifier
            .height(28.dp)
            .clip(shape)
            .background(colors.canvas.copy(alpha = 0.80f))
            .border(1.dp, colors.hairlineStrong, shape)
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (hasFps) {
            val fpsInt = sample.metrics.fps.roundToInt()
            val msText = String.format(Locale.US, "%.1f ms", sample.metrics.frameTimeMs)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Box(Modifier.size(6.dp).clip(CircleShape).background(colors.accent))
                Text(
                    text = "$fpsInt FPS",
                    style = Amphora.type.monoLarge.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.text,
                    maxLines = 1,
                )
                Text(
                    text = "· $msText",
                    style = Amphora.type.monoSmall,
                    color = colors.textMuted,
                    maxLines = 1,
                )
            }
        }
        segments.forEachIndexed { index, (text, color) ->
            if (hasFps || index > 0) {
                Box(Modifier.width(1.dp).height(12.dp).background(colors.hairlineStrong))
            }
            Text(
                text = text,
                style = Amphora.type.monoSmall,
                color = color,
                maxLines = 1,
            )
        }
    }
}

/**
 * Expanded instrument HUD (`display.hud = detail`):
 * Displays large 28sp FPS + 90-frame frametime sparkline + 1% low when host frame data is live,
 * and always shows quiet device telemetry (temp, power/AC, battery, Wine RSS, clock).
 */
@Composable
private fun GraphHudCard(sample: HudSample, modifier: Modifier = Modifier) {
    val colors = Amphora.colors
    val hasLiveFps = sample.metrics.active && sample.metrics.fps >= 0.5f
    var lastFpsAt by remember { mutableLongStateOf(0L) }
    val nowMs = System.currentTimeMillis()
    if (hasLiveFps) lastFpsAt = nowMs
    val showFpsSection = hasLiveFps || (lastFpsAt > 0L && nowMs - lastFpsAt < FPS_HOLD_MS)
    val shape = RoundedCornerShape(9.dp)
    val footerParts = buildList {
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
        sample.rssMiB?.let { add("$it MiB" to colors.textMuted) }
        if (sample.clock.isNotEmpty()) add(sample.clock to colors.textFaint)
    }
    if (!showFpsSection && footerParts.isEmpty()) return

    Column(
        modifier = modifier
            .widthIn(min = if (showFpsSection) 224.dp else 0.dp)
            .clip(shape)
            .background(colors.canvas.copy(alpha = 0.82f))
            .border(1.dp, colors.hairlineStrong, shape)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        if (showFpsSection) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column {
                    Text(
                        text = if (hasLiveFps) "${sample.metrics.fps.roundToInt()}" else "—",
                        style = Amphora.type.monoDisplay.copy(fontSize = 26.sp, lineHeight = 28.sp),
                        color = if (hasLiveFps) colors.text else colors.textFaint,
                        maxLines = 1,
                    )
                    Text(
                        text = "FPS",
                        style = Amphora.type.overline,
                        color = colors.textFaint,
                        maxLines = 1,
                    )
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    FrametimeSparkline(
                        framesMs = sample.metrics.recentFrameTimesMs,
                        modifier = Modifier.fillMaxWidth().height(26.dp),
                    )
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        val lowText =
                            if (hasLiveFps && sample.metrics.low1Fps >= 0.5f) {
                                "1% ${sample.metrics.low1Fps.roundToInt()}"
                            } else {
                                ""
                            }
                        Text(
                            text = lowText,
                            style = Amphora.type.monoSmall.copy(fontSize = 10.sp),
                            color = colors.textFaint,
                            maxLines = 1,
                        )
                        Text(
                            text = if (hasLiveFps) {
                                String.format(
                                    Locale.US,
                                    "%.1f ms",
                                    sample.metrics.frameTimeMs,
                                )
                            } else {
                                "—"
                            },
                            style = Amphora.type.monoSmall.copy(fontSize = 10.sp),
                            color = colors.textMuted,
                            maxLines = 1,
                        )
                    }
                }
            }
            Box(Modifier.fillMaxWidth().height(1.dp).background(colors.hairline))
        }
        if (footerParts.isNotEmpty()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (!showFpsSection) {
                    Box(Modifier.size(5.dp).clip(CircleShape).background(colors.accent))
                }
                footerParts.forEachIndexed { index, (text, color) ->
                    if (index > 0) {
                        Text(
                            text = "·",
                            style = Amphora.type.monoSmall.copy(fontSize = 10.5.sp),
                            color = colors.textFaint,
                        )
                    }
                    Text(
                        text = text,
                        style = Amphora.type.monoSmall.copy(fontSize = 10.5.sp),
                        color = color,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

/** 90-frame frametime sparkline with 16.7ms / 33.3ms hairline guides; spikes above 25ms light up terracotta. */
@Composable
private fun FrametimeSparkline(framesMs: List<Float>, modifier: Modifier = Modifier) {
    val colors = Amphora.colors
    Canvas(modifier) {
        val maxMs = 40f
        val dash = PathEffect.dashPathEffect(floatArrayOf(4f, 4f))
        fun yFor(ms: Float): Float = size.height - (ms.coerceIn(0f, maxMs) / maxMs) * size.height

        // 16.7ms (60 FPS) & 33.3ms (30 FPS) hairline references
        drawLine(
            color = colors.hairlineStrong,
            start = Offset(0f, yFor(16.67f)),
            end = Offset(size.width, yFor(16.67f)),
            strokeWidth = 1f,
            pathEffect = dash,
        )
        drawLine(
            color = colors.hairline,
            start = Offset(0f, yFor(33.33f)),
            end = Offset(size.width, yFor(33.33f)),
            strokeWidth = 1f,
            pathEffect = dash,
        )

        if (framesMs.size < 2) return@Canvas
        val n = framesMs.size
        val strokePx = 1.25.dp.toPx()
        for (i in 1 until n) {
            val prevMs = framesMs[i - 1]
            val currMs = framesMs[i]
            val x0 = (i - 1).toFloat() / (n - 1) * size.width
            val x1 = i.toFloat() / (n - 1) * size.width
            val y0 = yFor(prevMs)
            val y1 = yFor(currMs)
            val spike = currMs > 25f || prevMs > 25f
            drawLine(
                color = if (spike) colors.accent else colors.text,
                start = Offset(x0, y0),
                end = Offset(x1, y1),
                strokeWidth = strokePx,
                cap = StrokeCap.Round,
            )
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

private const val HUD_POLL_MS = 500L
private const val FPS_HOLD_MS = 3_000L
private const val MENU_HINT_DURATION_MS = 3_000L
private const val MAX_MENU_HINT_SESSIONS = 3
private const val MODE_RECEIPT_MS = 1_200L
private const val CURSOR_IDLE_MS = 2_400L
private const val UX_PREFS = "amphora_session_ux"
private const val KEY_MENU_HINT_COUNT = "menu_hint_count"
