package app.amphora.sdk.internal.session

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Process
import android.system.Os
import android.system.OsConstants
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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.amphora.sdk.R
import app.amphora.sdk.internal.window.PresentMetrics
import app.amphora.sdk.internal.window.ScaleMode
import app.amphora.sdk.internal.window.SurfaceTransform
import app.amphora.sdk.internal.window.TouchMode
import app.amphora.sdk.internal.window.TrackpadCursorState
import app.amphora.ui.theme.Amphora
import java.io.File
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

/**
 * Layer 1 — Strictly non-interactive in-session overlay (hosted inside a touch-passthrough
 * wrapper so zero touch events are ever intercepted):
 * 1. Amphora Performance HUD pill (top-right, `fps` / `detail`, clear of `DXVK_HUD`).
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
            if (ui.hud != HudMode.Off) {
                PerformanceHudPill(
                    ui = ui,
                    presentMetrics = presentMetrics,
                    modifier = Modifier.align(Alignment.TopEnd),
                )
            }

            FirstLaunchMenuHint(
                runningSince = ui.runningSince,
                menuOpen = ui.menuOpen,
                modifier = Modifier.align(Alignment.TopCenter),
            )
        }
    }
}

private data class HudSample(
    val metrics: PresentMetrics = PresentMetrics.Idle,
    val batteryTempC: Float? = null,
    val rssMiB: Long? = null,
)

@Composable
private fun PerformanceHudPill(ui: SessionUi, presentMetrics: () -> PresentMetrics, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val colors = Amphora.colors
    val detail = ui.hud == HudMode.Detail
    val sample by produceState(HudSample(), ui.hud) {
        while (isActive) {
            val metrics = presentMetrics()
            value =
                if (detail) {
                    val temp = readBatteryTempC(context)
                    val pkg = context.packageName
                    val rss = withContext(Dispatchers.IO) { readWineRssMiB(hostPackage = pkg) }
                    HudSample(metrics = metrics, batteryTempC = temp, rssMiB = rss)
                } else {
                    HudSample(metrics = metrics)
                }
            delay(HUD_POLL_MS)
        }
    }

    val shape = RoundedCornerShape(8.dp)
    val scaleText = hudScaleLabel(ui.scale)
    val hasFps = sample.metrics.active && sample.metrics.fps >= 0.5f
    Column(
        modifier =
        modifier
            .clip(shape)
            .background(colors.surface.copy(alpha = 0.78f))
            .border(1.dp, colors.hairlineStrong, shape)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(colors.accent),
            )
            Spacer(Modifier.width(7.dp))
            if (hasFps) {
                val fpsInt = sample.metrics.fps.roundToInt()
                val msText = String.format(Locale.US, "%.1f", sample.metrics.frameTimeMs)
                Text(
                    text = "$fpsInt FPS",
                    style = Amphora.type.monoSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.text,
                )
                Text(
                    text = " · $msText ms",
                    style = Amphora.type.monoSmall,
                    color = colors.textMuted,
                )
            } else {
                val sizeText = "${ui.desktop.width}×${ui.desktop.height}"
                Text(
                    text = if (detail) "$sizeText · $scaleText" else sizeText,
                    style = Amphora.type.monoSmall.copy(fontWeight = FontWeight.Medium),
                    color = colors.text,
                )
            }
        }
        if (detail) {
            val parts =
                buildList {
                    if (hasFps) add("${ui.desktop.width}×${ui.desktop.height} · $scaleText")
                    sample.batteryTempC?.let { add(String.format(Locale.US, "%.1f°C", it)) }
                    sample.rssMiB?.let { add("$it MiB") }
                }
            if (parts.isNotEmpty()) {
                Text(
                    text = parts.joinToString(" · "),
                    style = Amphora.type.monoSmall.copy(fontSize = 10.sp, lineHeight = 14.sp),
                    color = colors.textMuted,
                )
            }
        }
    }
}

@Composable
private fun FirstLaunchMenuHint(runningSince: Long?, menuOpen: Boolean, modifier: Modifier = Modifier) {
    val colors = Amphora.colors
    var visible by remember(runningSince) { mutableStateOf(runningSince != null) }
    LaunchedEffect(runningSince) {
        if (runningSince != null) {
            visible = true
            delay(MENU_HINT_DURATION_MS)
            visible = false
        }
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

@Composable
private fun hudScaleLabel(mode: ScaleMode): String = stringResource(
    when (mode) {
        ScaleMode.Fit -> R.string.amphora_scale_fit
        ScaleMode.Stretch -> R.string.amphora_scale_stretch
        ScaleMode.Integer -> R.string.amphora_scale_integer
    },
)

internal fun readBatteryTempC(context: Context): Float? {
    val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return null
    val tenths = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
    return if (tenths > 0) tenths / 10f else null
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
private const val MENU_HINT_DURATION_MS = 3_000L
private const val CURSOR_IDLE_MS = 2_400L
