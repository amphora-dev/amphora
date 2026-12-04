package app.amphora.shell

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.currentStateAsState
import app.amphora.LaunchTransition
import app.amphora.LocalAppGraph
import app.amphora.R
import app.amphora.ReturnFlood
import app.amphora.findActivity
import app.amphora.sdk.session.LaunchStep
import app.amphora.sdk.session.SessionPhase
import app.amphora.sdk.session.SessionState
import app.amphora.ui.components.AmphoraMark
import app.amphora.ui.components.rememberAnimatorScale
import app.amphora.ui.components.rememberFilmGrain
import app.amphora.ui.components.scaledMs
import app.amphora.ui.theme.Amphora
import kotlin.math.PI
import kotlin.math.sin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch

/** Scale applied to the host UI behind the expanding launch flood for subtle depth. */
internal fun launchSinkScale(progress: Float): Float = 1f - SINK_DEPTH * progress.coerceIn(0f, 1f)

private const val SINK_DEPTH = 0.04f

/** The near edges wait up to this long, so all four sides arrive together. */
private const val EDGE_LEAD_MS = 80
private const val RETURN_HOLD_MS = 40
private const val RETURN_ENDING_WAIT_MS = 800L
private const val RETURN_ENDING_POLL_MS = 20L
private const val RETURN_FADE_MS = 200
private const val RETURN_LIVE_FADE_MS = 150
private const val SWELL = 0.38f
private val RimWidth = 1.5.dp

/**
 * Pure-Canvas liquid flood expanding from the tapped Start button to fill the screen
 * in [Amphora.colors.accent], enabling a zero-seam handoff into the session, where the
 * same color gathers into the game's cover. When the library comes back from the
 * session, the flood it left with flows back into the button.
 */
@Composable
fun LaunchRevealOverlay(onProgress: (Float) -> Unit) {
    val graph = LocalAppGraph.current
    val launcher = graph.launcher
    // Not lifecycle-bound: the frame the library comes back with must already show the return flood.
    val transition by launcher.transition.collectAsState()
    val returning by launcher.returning.collectAsState()
    val session by graph.sdk.sessions.state.collectAsStateWithLifecycle()
    val lifecycleOwner = LocalLifecycleOwner.current
    val lifecycleState by lifecycleOwner.lifecycle.currentStateAsState()
    val progressCallback by rememberUpdatedState(onProgress)

    // Once MainActivity stops (the session has covered the display), the launch flood becomes the return flood.
    DisposableEffect(lifecycleOwner, launcher) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) launcher.onHostStopped()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    HideSystemBarsWhile(transition != null || returning != null)

    LaunchedEffect(transition, returning) {
        if (transition == null && returning == null) progressCallback(0f)
    }

    val current = transition
    val back = returning
    when {
        current != null ->
            LaunchFloodCanvas(
                transition = current,
                step = (session as? SessionState.Launching)?.step,
                onProgress = progressCallback,
            )
        back != null ->
            ReturnFloodCanvas(
                flood = back,
                started = lifecycleState.isAtLeast(Lifecycle.State.STARTED),
                onProgress = progressCallback,
            )
    }
}

/**
 * The session hides every system bar; the library hides only the status bar. While a
 * flood is up the library hides the navigation bar too, so the hand-over and the
 * return never change which bars are shown.
 */
@Composable
private fun HideSystemBarsWhile(active: Boolean) {
    val view = LocalView.current
    DisposableEffect(active, view) {
        val window = view.context.findActivity()?.window
        if (!active || window == null) return@DisposableEffect onDispose {}
        val controller = WindowCompat.getInsetsController(window, view)
        controller.hide(WindowInsetsCompat.Type.systemBars())
        onDispose { controller.show(WindowInsetsCompat.Type.navigationBars()) }
    }
}

private fun fallbackOrigin(size: Size): Rect = Rect(
    left = size.width * 0.44f,
    top = size.height * 0.46f,
    right = size.width * 0.56f,
    bottom = size.height * 0.54f,
)

/** Distance from each side of [origin] to the same side of the screen: left, top, right, bottom. */
private fun edgeTravel(origin: Rect, viewport: Size): List<Float> = listOf(
    origin.left,
    origin.top,
    viewport.width - origin.right,
    viewport.height - origin.bottom,
).map { it.coerceAtLeast(0f) }

@Composable
private fun LaunchFloodCanvas(transition: LaunchTransition, step: LaunchStep?, onProgress: (Float) -> Unit) {
    val colors = Amphora.colors
    val compact = Amphora.compact
    val motionScale = rememberAnimatorScale()
    val grain = rememberFilmGrain()
    val startCorner = if (compact) 10.dp else 12.dp
    val startColors = floodStartColors(transition.accentMorph)
    val targetColor = transition.floodColor

    val edges = remember(transition.startedAt) { List(4) { Animatable(0f) } }
    val reached = remember(transition.startedAt) { BooleanArray(4) }
    var viewport by remember { mutableStateOf(Size.Zero) }
    var covered by remember(transition.startedAt) { mutableStateOf(false) }
    var showSlowHint by remember(transition.startedAt) { mutableStateOf(false) }
    val latestOnProgress by rememberUpdatedState(onProgress)

    fun edgeValue(i: Int): Float = edges[i].value.let { if (reached[i]) maxOf(it, 1f) else it }

    LaunchedEffect(transition.startedAt, viewport != Size.Zero) {
        if (viewport == Size.Zero) return@LaunchedEffect
        if (motionScale == 0f) {
            edges.forEach { it.snapTo(1f) }
            reached.fill(true)
        } else {
            val origin = transition.origin?.takeIf { it.width > 1f && it.height > 1f } ?: fallbackOrigin(viewport)
            val distances = edgeTravel(origin, viewport)
            val maxDistance = distances.max().coerceAtLeast(1f)
            coroutineScope {
                val jobs =
                    edges.mapIndexed { idx, anim ->
                        val ratio = distances[idx] / maxDistance
                        launch {
                            // Farther edges lead slightly so all four sides arrive smoothly together.
                            delay(scaledMs(((1f - ratio) * EDGE_LEAD_MS).toInt(), motionScale))
                            anim.animateTo(
                                targetValue = 1f,
                                animationSpec = spring(dampingRatio = 0.66f, stiffness = lerp(190f, 280f, ratio)),
                            ) {
                                if (value >= 1f) reached[idx] = true
                                val mean =
                                    (0 until 4).sumOf { edgeValue(it).coerceIn(0f, 1f).toDouble() }.toFloat() / 4f
                                latestOnProgress(mean)
                            }
                        }
                    }
                snapshotFlow { (0 until 4).all { edgeValue(it) >= 1f } }.first { it }
                latestOnProgress(1f)
                covered = true
                transition.onCovered()
                jobs.joinAll()
            }
            return@LaunchedEffect
        }
        latestOnProgress(1f)
        covered = true
        transition.onCovered()
    }

    // Surface preparation text on the solid flood if pre-launch work keeps us here past a brief beat.
    LaunchedEffect(covered, step) {
        if (covered && step != null) {
            delay(260)
            showSlowHint = true
        } else if (!covered) {
            showSlowHint = false
        }
    }

    Box(
        modifier =
        Modifier
            .fillMaxSize()
            .onSizeChanged { viewport = Size(it.width.toFloat(), it.height.toFloat()) }
            .consumeAllTouches(),
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val origin = transition.origin?.takeIf { it.width > 1f && it.height > 1f } ?: fallbackOrigin(size)
            drawLiquidFlood(
                origin = origin,
                edgeProgress = List(4) { edgeValue(it) },
                startColors = startColors,
                targetColor = targetColor,
                rimColor = colors.accent,
                restCornerPx = startCorner.toPx(),
                grain = grain,
            )
        }

        AnimatedVisibility(
            visible = showSlowHint && step != null,
            enter = fadeIn(tween(240)),
            exit = fadeOut(tween(140)),
            modifier = Modifier.align(Alignment.Center),
        ) {
            val activeStep = step ?: return@AnimatedVisibility
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
                modifier = Modifier.padding(horizontal = 32.dp).widthIn(max = 420.dp),
            ) {
                AmphoraMark(Modifier.width(34.dp), color = colors.accent)
                Spacer(Modifier.height(16.dp))
                Text(
                    text = stringResource(activeStep.labelRes),
                    style = MaterialTheme.typography.titleMedium,
                    color = colors.text,
                    textAlign = TextAlign.Center,
                )
                if (activeStep == LaunchStep.Template) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = stringResource(R.string.session_template_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textMuted,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }
    }
}

/**
 * The library's first frame after the session: the full flood, as in the task
 * snapshot the system just showed. After a beat it flows back into the button it
 * left from (re-measured: the screen may have changed), or fades if the button is
 * gone or the session is still running (the user came back through recents).
 */
@Composable
private fun ReturnFloodCanvas(flood: ReturnFlood, started: Boolean, onProgress: (Float) -> Unit) {
    val graph = LocalAppGraph.current
    val colors = Amphora.colors
    val compact = Amphora.compact
    val motionScale = rememberAnimatorScale()
    val grain = rememberFilmGrain()
    val startColors = floodStartColors(flood.accentMorph)
    val restCorner = if (compact) 10.dp else 12.dp
    val edges = remember(flood) { List(4) { Animatable(1f) } }
    val fade = remember(flood) { Animatable(1f) }
    var target by remember(flood) { mutableStateOf<Rect?>(null) }
    var viewport by remember { mutableStateOf(Size.Zero) }
    val latestOnProgress by rememberUpdatedState(onProgress)

    LaunchedEffect(flood, started, viewport != Size.Zero) {
        if (!started || viewport == Size.Zero) return@LaunchedEffect
        latestOnProgress(1f)
        // Re-check the session lock right away instead of waiting up to 1s for the polling ticker.
        // If :wine is finishing its quick background wineserver -k teardown right after
        // SessionActivity.finish(), stay on solid orange until the lock drops so Start re-mounts
        // cleanly without flashing SessionBanner.
        graph.sdk.sessions.refresh()
        var waitedMs = 0L
        while (waitedMs < RETURN_ENDING_WAIT_MS) {
            val st = graph.sdk.sessions.state.value
            if (st !is SessionState.Live || st.session.phase != SessionPhase.Ending) break
            delay(RETURN_ENDING_POLL_MS)
            waitedMs += RETURN_ENDING_POLL_MS
            graph.sdk.sessions.refresh()
        }
        if (waitedMs > 0L) {
            withFrameNanos { }
        } else {
            delay(scaledMs(RETURN_HOLD_MS, motionScale))
        }
        val live = graph.sdk.sessions.state.value is SessionState.Live
        val to =
            if (live || motionScale == 0f) {
                null
            } else {
                graph.launcher.anchors.boundsOf(flood.anchorKey)?.let { unsink(it, viewport) }
            }
        if (to == null) {
            fade.animateTo(
                0f,
                tween(if (live) RETURN_LIVE_FADE_MS else RETURN_FADE_MS, easing = FastOutSlowInEasing),
            ) { latestOnProgress(value) }
        } else {
            target = to
            val distances = edgeTravel(to, viewport)
            val maxDistance = distances.max().coerceAtLeast(1f)
            coroutineScope {
                edges.mapIndexed { idx, anim ->
                    val ratio = distances[idx] / maxDistance
                    launch {
                        delay(scaledMs(((1f - ratio) * EDGE_LEAD_MS).toInt(), motionScale))
                        anim.animateTo(0f, spring(dampingRatio = 0.92f, stiffness = lerp(180f, 280f, ratio))) {
                            latestOnProgress(edges.sumOf { it.value.coerceIn(0f, 1f).toDouble() }.toFloat() / 4f)
                        }
                    }
                }.joinAll()
            }
        }
        latestOnProgress(0f)
        graph.launcher.clearReturn()
    }

    Box(
        Modifier
            .fillMaxSize()
            .onSizeChanged { viewport = Size(it.width.toFloat(), it.height.toFloat()) }
            .consumeAllTouches(),
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val to = target
            if (to == null) {
                drawRect(flood.floodColor, alpha = fade.value)
                drawRect(grain, alpha = fade.value)
            } else {
                drawLiquidFlood(
                    origin = to,
                    edgeProgress = edges.map { it.value },
                    startColors = startColors,
                    targetColor = flood.floodColor,
                    rimColor = colors.accent,
                    restCornerPx = restCorner.toPx(),
                    grain = grain,
                )
            }
        }
    }
}

/** The button's own two tones, which the flood carries out before it turns into the accent. */
@Composable
private fun floodStartColors(accentMorph: Boolean): Pair<Color, Color> {
    val colors = Amphora.colors
    return if (accentMorph) {
        colors.accent to lerp(colors.accent, Color.Black, 0.16f)
    } else {
        colors.surfaceRaised to colors.surface
    }
}

/** [bounds] measured under the sunk host UI, back in unscaled screen coordinates. */
private fun unsink(bounds: Rect, viewport: Size): Rect {
    val s = launchSinkScale(1f)
    val cx = viewport.width / 2f
    val cy = viewport.height / 2f
    return Rect(
        left = cx + (bounds.left - cx) / s,
        top = cy + (bounds.top - cy) / s,
        right = cx + (bounds.right - cx) / s,
        bottom = cy + (bounds.bottom - cy) / s,
    )
}

private fun Modifier.consumeAllTouches(): Modifier = pointerInput(Unit) {
    awaitEachGesture {
        while (true) {
            awaitPointerEvent().changes.forEach { it.consume() }
        }
    }
}

private fun DrawScope.drawLiquidFlood(
    origin: Rect,
    edgeProgress: List<Float>,
    startColors: Pair<Color, Color>,
    targetColor: Color,
    rimColor: Color,
    restCornerPx: Float,
    grain: ShaderBrush,
) {
    val (l, t, r, b) = edgeProgress
    val mean = edgeProgress.sumOf { it.coerceIn(0f, 1f).toDouble() }.toFloat() / 4f
    val sink = launchSinkScale(mean)
    val cx = size.width / 2f
    val cy = size.height / 2f
    val left = lerp(cx + (origin.left - cx) * sink, 0f, l)
    val top = lerp(cy + (origin.top - cy) * sink, 0f, t)
    val right = lerp(cx + (origin.right - cx) * sink, size.width, r)
    val bottom = lerp(cy + (origin.bottom - cy) * sink, size.height, b)
    val w = (right - left).coerceAtLeast(0f)
    val h = (bottom - top).coerceAtLeast(0f)
    val swell = sin(PI * mean).toFloat().coerceAtLeast(0f)
    val corner = CornerRadius(lerp(restCornerPx * (1f - mean), minOf(w, h) * SWELL, swell))
    val colorMix = (mean * 2.4f).coerceIn(0f, 1f)
    val brush =
        Brush.linearGradient(
            listOf(lerp(startColors.first, targetColor, colorMix), lerp(startColors.second, targetColor, colorMix)),
            start = Offset(left, top),
            end = Offset(right, bottom),
        )
    drawRoundRect(brush, topLeft = Offset(left, top), size = Size(w, h), cornerRadius = corner)
    drawRoundRect(grain, topLeft = Offset(left, top), size = Size(w, h), cornerRadius = corner, alpha = colorMix)
    val rimAlpha = ((mean / 0.12f).coerceIn(0f, 1f) * (1f - ((mean - 0.88f) / 0.12f).coerceIn(0f, 1f)) * 0.90f)
    if (rimAlpha > 0.01f) {
        drawRoundRect(
            color = rimColor.copy(alpha = rimAlpha),
            topLeft = Offset(left, top),
            size = Size(w, h),
            cornerRadius = corner,
            style = Stroke(width = RimWidth.toPx()),
        )
    }
}
