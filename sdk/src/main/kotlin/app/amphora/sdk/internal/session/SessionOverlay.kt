package app.amphora.sdk.internal.session

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.BitmapFactory
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.lerp
import app.amphora.sdk.R
import app.amphora.sdk.internal.window.ScaleMode
import app.amphora.sdk.internal.window.TouchMode
import app.amphora.sdk.logs.LogStore
import app.amphora.ui.components.AmphoraButton
import app.amphora.ui.components.AmphoraMark
import app.amphora.ui.components.AmphoraSideSheet
import app.amphora.ui.components.AmphoraSwitch
import app.amphora.ui.components.Backdrop
import app.amphora.ui.components.ButtonKind
import app.amphora.ui.components.ButtonSize
import app.amphora.ui.components.CodeWell
import app.amphora.ui.components.CoverPalette
import app.amphora.ui.components.GameCover
import app.amphora.ui.components.Hairline
import app.amphora.ui.components.Panel
import app.amphora.ui.components.ProgressTrack
import app.amphora.ui.components.SectionLabel
import app.amphora.ui.components.Segmented
import app.amphora.ui.components.StatusDot
import app.amphora.ui.components.StatusPill
import app.amphora.ui.components.Tag
import app.amphora.ui.components.Tone
import app.amphora.ui.components.Wordmark
import app.amphora.ui.components.defaultCoverPalette
import app.amphora.ui.components.extractCoverPalette
import app.amphora.ui.components.loadLocalCoverBitmap
import app.amphora.ui.components.rememberAnimatorScale
import app.amphora.ui.components.rememberFilmGrain
import app.amphora.ui.components.scaledMs
import app.amphora.ui.components.verticalScrollEdgeFade
import app.amphora.ui.format.Formats
import app.amphora.ui.theme.Amphora
import java.io.File
import java.util.Locale
import kotlin.math.PI
import kotlin.math.hypot
import kotlin.math.sin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

internal interface OverlayActions {
    fun resume()

    fun keyboard()

    fun end()

    /** The ending screen has covered the game: Wine may go now. */
    fun endCovered()

    fun close()

    fun setScale(mode: ScaleMode)

    fun setHud(mode: HudMode)

    fun setHudCorner(corner: HudCorner)

    fun setHudOpacity(opacity: HudOpacity)

    fun setHudLocked(locked: Boolean)

    fun setMenuHandleVisible(visible: Boolean)

    fun setTouchMode(mode: TouchMode)

    fun setVirtualGamepad(enabled: Boolean)

    fun setGamepadScale(scale: GamepadScale)

    fun setGamepadOpacity(opacity: GamepadOpacity)

    fun sendShortcutKey(keyCode: Int, metaState: Int = 0)

    fun dismissTrackpadGuide()
}

/** Everything the session shows on top of (or instead of) the Wine desktop. */
@Composable
internal fun SessionOverlay(
    ui: SessionUi,
    actions: OverlayActions,
    gameRect: Rect? = null,
    floodColor: Color? = null,
    onFloodSettled: () -> Unit = {},
    onBootRevealed: () -> Unit = {},
) {
    var lastBootUi by remember { mutableStateOf<SessionUi?>(null) }
    if (ui.stage.booting || ui.stage == Stage.Failed) {
        lastBootUi = ui
    }

    var bootVisible by remember { mutableStateOf(ui.stage.booting || ui.stage == Stage.Failed) }
    // Whether the game has had the screen: ending then shrinks it back into the cover.
    var revealed by remember { mutableStateOf(!bootVisible) }
    LaunchedEffect(ui.stage) {
        when {
            ui.stage.booting || ui.stage == Stage.Failed -> bootVisible = true
            // Running: the boot screen opens onto the game itself and reports when it is done.
            ui.stage == Stage.Ending -> bootVisible = false
        }
    }

    Box(Modifier.fillMaxSize()) {
        AnimatedVisibility(
            visible = ui.stage == Stage.Running && ui.trackpadGuideVisible && !ui.menuOpen && floodColor == null,
            enter = fadeIn(tween(180)),
            exit = fadeOut(tween(150)),
        ) {
            TrackpadGuideOverlay(onDismiss = actions::dismissTrackpadGuide)
        }
        if (ui.stage == Stage.Running) {
            SessionMenu(ui, actions)
        }
        AnimatedVisibility(
            visible = bootVisible,
            enter = fadeIn(tween(1)),
            exit = if (ui.stage == Stage.Ending) fadeOut(tween(ENDING_FADE_MS)) else ExitTransition.None,
        ) {
            val bootSnapshot =
                if (ui.stage.booting || ui.stage == Stage.Failed) {
                    ui
                } else {
                    lastBootUi?.copy(stage = Stage.Running)
                }
            bootSnapshot?.let {
                BootScreen(
                    ui = it,
                    actions = actions,
                    gameRect = gameRect,
                    floodColor = floodColor,
                    onFloodSettled = onFloodSettled,
                    onRevealed = {
                        revealed = true
                        bootVisible = false
                        onBootRevealed()
                    },
                )
            }
        }
        AnimatedVisibility(
            visible = ui.stage == Stage.Ending,
            enter = fadeIn(tween(ENDING_FADE_MS)),
            exit = fadeOut(tween(150)),
        ) {
            EndingScreen(ui, gameRect = gameRect.takeIf { revealed }, onCovered = actions::endCovered)
        }
    }
}

private const val BOOT_READY_BEAT_MS = 80L
private const val REVEAL_CHROME_MS = 140L
private const val REVEAL_PORTAL_MS = 440L

/** From the Running stage to the overlay having nothing left to draw: ready beat, chrome fade, portal. */
internal const val BOOT_REVEAL_TOTAL_MS: Long = BOOT_READY_BEAT_MS + REVEAL_CHROME_MS + REVEAL_PORTAL_MS
private const val GATHER_HOLD_MS = 0
private const val GATHER_MS = 360

/** The last quarter of the gather: the flood thins out and leaves its edge behind as the ember. */
private const val GATHER_FADE_FROM = 0.72f
private const val STAGGER_ITEM_MS = 190f
private const val STAGGER_STEP_MS = 32f
private const val STAGGER_ITEMS = 5
private const val STAGGER_TOTAL_MS = STAGGER_ITEM_MS + STAGGER_STEP_MS * (STAGGER_ITEMS - 1)

/** The portal's last 180 ms turn what is left of the boot screen into letterbox black. */
private const val REVEAL_BLACK_FROM = 1f - 180f / REVEAL_PORTAL_MS
private const val ENDING_FADE_MS = 120
private const val ENDING_CLOSE_MS = 260
private const val ENDING_SPREAD_MS = 260
private const val COMET_MS = 1_600
private val GatherEasing = CubicBezierEasing(0.20f, 1.0f, 0.32f, 1.0f)
private val PortalEasing = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1f)
private val SpreadEasing = CubicBezierEasing(0.4f, 0f, 0.2f, 1f)
private val AnchorCorner = 12.dp
private val EmberGap = 3.dp
private val EmberWidth = 1.5.dp
private val StaggerRise = 8.dp

@Composable
private fun TrackpadGuideOverlay(onDismiss: () -> Unit) {
    val colors = Amphora.colors
    Box(
        Modifier
            .fillMaxSize()
            .background(colors.canvas.copy(alpha = 0.50f))
            .clickable(remember { MutableInteractionSource() }, indication = null, onClick = onDismiss),
        contentAlignment = Alignment.Center,
    ) {
        Panel(
            Modifier.widthIn(max = 360.dp).padding(24.dp),
            contentPadding = PaddingValues(20.dp),
        ) {
            SectionLabel(stringResource(R.string.amphora_menu_touch))
            Spacer(Modifier.height(4.dp))
            Text(
                stringResource(R.string.amphora_trackpad_guide_title),
                style = MaterialTheme.typography.titleLarge,
                color = colors.text,
            )
            Spacer(Modifier.height(12.dp))
            Hairline()
            Spacer(Modifier.height(10.dp))
            val tips = listOf(
                R.string.amphora_trackpad_guide_move,
                R.string.amphora_trackpad_guide_left,
                R.string.amphora_trackpad_guide_drag,
                R.string.amphora_trackpad_guide_right,
                R.string.amphora_trackpad_guide_scroll,
            )
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                tips.forEach { res ->
                    Text(
                        stringResource(res),
                        style = Amphora.type.monoSmall,
                        color = colors.text,
                    )
                }
            }
            Spacer(Modifier.height(14.dp))
            Text(
                stringResource(R.string.amphora_trackpad_guide_dismiss),
                style = MaterialTheme.typography.bodySmall,
                color = colors.accent,
            )
        }
    }
}

private data class BootArtwork(
    val icon: ImageBitmap? = null,
    val cover: ImageBitmap? = null,
    val palette: CoverPalette? = null,
)

@Composable
private fun rememberBootArtwork(ui: SessionUi): BootArtwork {
    val artwork by produceState(BootArtwork(), ui.iconPath, ui.exePath) {
        value =
            withContext(Dispatchers.IO) {
                val iconBitmap = ui.iconPath?.let { BitmapFactory.decodeFile(it) }
                val coverBitmap = ui.exePath?.let(::loadLocalCoverBitmap)
                val palette = (coverBitmap ?: iconBitmap)?.let(::extractCoverPalette)
                BootArtwork(
                    icon = iconBitmap?.asImageBitmap(),
                    cover = coverBitmap?.asImageBitmap(),
                    palette = palette,
                )
            }
    }
    return artwork
}

/** Drives the boot screen's entrance (after the flood lands) and its chrome fade (before the portal opens). */
@Stable
private class BootMotion(
    val stagger: Animatable<Float, AnimationVector1D>,
    val chrome: Animatable<Float, AnimationVector1D>,
)

/** One block of the boot screen: rises 8dp and fades in at its turn, and fades with the chrome. */
private fun Modifier.bootItem(motion: BootMotion, index: Int): Modifier = graphicsLayer {
    val local = ((motion.stagger.value - index * STAGGER_STEP_MS) / STAGGER_ITEM_MS).coerceIn(0f, 1f)
    val t = FastOutSlowInEasing.transform(local)
    alpha = t * motion.chrome.value
    translationY = (1f - t) * StaggerRise.toPx()
}

@Composable
private fun BootScreen(
    ui: SessionUi,
    actions: OverlayActions,
    gameRect: Rect?,
    floodColor: Color?,
    onFloodSettled: () -> Unit,
    onRevealed: () -> Unit,
) {
    val colors = Amphora.colors
    val motionScale = rememberAnimatorScale()
    val grain = rememberFilmGrain()
    val failed = ui.stage == Stage.Failed
    val ready = ui.stage == Stage.Running
    val seed = ui.gameId ?: ui.title
    var showLog by rememberSaveable { mutableStateOf(false) }
    val logVisible = failed || showLog
    val artwork = rememberBootArtwork(ui)
    val log =
        if (logVisible) {
            rememberLogTail(ui.logFile, lines = 48, pollMs = if (failed) 1_000L else 400L)
        } else {
            emptyList()
        }
    val ambientGlow =
        if (failed) {
            colors.danger
        } else {
            (artwork.palette ?: defaultCoverPalette(seed)).from
        }

    // The cover (or the mark, for tools) is the anchor: the flood lands on it, the ember
    // traces it while Wine starts, and the game opens out of it.
    var anchor by remember { mutableStateOf<Rect?>(null) }
    val flooded = remember { floodColor != null }
    val gather = remember { Animatable(if (flooded) 0f else 1f) }
    var landed by remember { mutableStateOf(!flooded) }
    val motion = remember { BootMotion(Animatable(0f), Animatable(1f)) }
    val portal = remember { Animatable(0f) }
    var revealing by remember { mutableStateOf(false) }
    val latestSettled by rememberUpdatedState(onFloodSettled)
    val latestRevealed by rememberUpdatedState(onRevealed)

    LaunchedEffect(Unit) {
        if (!flooded) return@LaunchedEffect
        // One frame so the anchor reports its bounds, then gather immediately without stalling on orange.
        withFrameNanos { }
        if (motionScale > 0f) {
            if (GATHER_HOLD_MS > 0) delay(scaledMs(GATHER_HOLD_MS, motionScale))
            gather.animateTo(1f, tween(GATHER_MS, easing = GatherEasing))
        } else {
            gather.snapTo(1f)
        }
        landed = true
        latestSettled()
    }
    LaunchedEffect(landed) {
        if (!landed) return@LaunchedEffect
        if (motionScale > 0f) {
            motion.stagger.animateTo(STAGGER_TOTAL_MS, tween(STAGGER_TOTAL_MS.toInt(), easing = LinearEasing))
        } else {
            motion.stagger.snapTo(STAGGER_TOTAL_MS)
        }
    }
    LaunchedEffect(ready, landed) {
        if (!ready || !landed) return@LaunchedEffect
        delay(scaledMs(BOOT_READY_BEAT_MS.toInt(), motionScale))
        revealing = true
        if (motionScale > 0f) {
            motion.chrome.animateTo(0f, tween(REVEAL_CHROME_MS.toInt(), easing = FastOutLinearInEasing))
            portal.animateTo(1f, tween(REVEAL_PORTAL_MS.toInt(), easing = PortalEasing))
        }
        latestRevealed()
    }

    val steps = bootSteps(ui.isGame)
    val reached = steps.indexOf(ui.stage).coerceAtLeast(0)
    val emberTarget =
        when {
            failed || revealing -> 1f
            ready -> 0.95f
            else -> reached.toFloat() / steps.size
        }
    val ember by animateFloatAsState(emberTarget, tween(600, easing = FastOutSlowInEasing), label = "ember")
    val comet =
        if (!failed && !ready && motionScale > 0f) {
            rememberInfiniteTransition(label = "comet")
                .animateFloat(0f, 1f, infiniteRepeatable(tween(COMET_MS, easing = LinearEasing)), label = "cometPhase")
        } else {
            null
        }
    val emberColor = if (failed) colors.danger else colors.accent

    Box(Modifier.fillMaxSize()) {
        // The boot screen as one offscreen layer, so the portal can cut the game's window out of it.
        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                .drawWithContent {
                    drawContent()
                    val p = portal.value
                    if (p <= 0f) return@drawWithContent
                    val black = ((p - REVEAL_BLACK_FROM) / (1f - REVEAL_BLACK_FROM)).coerceIn(0f, 1f)
                    if (black > 0f) drawRect(Color.Black, alpha = black)
                    val hole = portalRect(anchor, gameRect, size, p)
                    drawRoundRect(
                        Color.Black,
                        topLeft = hole.topLeft,
                        size = hole.size,
                        cornerRadius = CornerRadius(lerp(AnchorCorner.toPx(), 0f, p)),
                        // The cover dissolves into the game over the first quarter instead of popping.
                        alpha = (p / 0.25f).coerceIn(0f, 1f),
                        blendMode = BlendMode.DstOut,
                    )
                },
        ) {
            Backdrop(Modifier.fillMaxSize(), glow = ambientGlow) {
                Column(
                    Modifier
                        .fillMaxSize()
                        .windowInsetsPadding(WindowInsets.safeDrawing)
                        .padding(horizontal = 32.dp, vertical = 24.dp),
                ) {
                    Row(Modifier.bootItem(motion, 0), verticalAlignment = Alignment.CenterVertically) {
                        Wordmark()
                        Spacer(Modifier.weight(1f))
                        Elapsed(ui.launchedAt, running = !failed && !ready)
                    }
                    Spacer(Modifier.height(24.dp))
                    BoxWithConstraints(
                        modifier = Modifier.fillMaxWidth().weight(1f),
                        contentAlignment = Alignment.Center,
                    ) {
                        val onAnchor: (Rect) -> Unit = { anchor = it }
                        if (maxWidth > 720.dp) {
                            val logWidth = ((maxWidth - 28.dp) * 0.56f).coerceAtLeast(280.dp)
                            val coverWidth by animateDpAsState(
                                if (logVisible) 132.dp else 196.dp,
                                spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 420f),
                                label = "coverWidth",
                            )
                            // The log slides in from the end; the cover and status glide aside with
                            // it instead of being torn down and rebuilt elsewhere.
                            Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
                                Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.Center) {
                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(if (logVisible) 24.dp else 36.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        BootAnchor(ui, seed, artwork, coverWidth, onAnchor)
                                        BootStatus(
                                            ui = ui,
                                            steps = steps,
                                            logLines = log,
                                            showLog = showLog,
                                            onToggleLog = { showLog = !showLog },
                                            motion = motion,
                                            modifier = Modifier.weight(
                                                1f,
                                                fill = false,
                                            ).widthIn(min = 220.dp, max = 380.dp),
                                            actions = actions,
                                        )
                                    }
                                }
                                AnimatedVisibility(
                                    visible = logVisible,
                                    enter =
                                    fadeIn(tween(220)) +
                                        expandHorizontally(
                                            spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 420f),
                                            expandFrom = Alignment.End,
                                        ) +
                                        slideInHorizontally(tween(220)) { it / 24 },
                                    exit =
                                    fadeOut(tween(150)) +
                                        shrinkHorizontally(tween(220), shrinkTowards = Alignment.End) +
                                        slideOutHorizontally(tween(150)) { it / 24 },
                                ) {
                                    Row(Modifier.fillMaxHeight().bootItem(motion, 4)) {
                                        Spacer(Modifier.width(28.dp))
                                        LogPanel(
                                            lines = log,
                                            title = ui.title,
                                            runtime = ui.runtime,
                                            failure = ui.failure,
                                            failed = failed,
                                            live = !failed && !ready,
                                            modifier = Modifier.width(logWidth).fillMaxHeight(),
                                        )
                                    }
                                }
                            }
                        } else {
                            val coverWidth by animateDpAsState(
                                if (logVisible) 64.dp else 104.dp,
                                spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 420f),
                                label = "coverWidth",
                            )
                            Column(
                                modifier =
                                if (logVisible) {
                                    Modifier.fillMaxSize()
                                } else {
                                    Modifier.widthIn(max = 420.dp).fillMaxWidth()
                                },
                                verticalArrangement = Arrangement.spacedBy(16.dp),
                            ) {
                                BootAnchor(ui, seed, artwork, coverWidth, onAnchor)
                                BootStatus(
                                    ui = ui,
                                    steps = steps,
                                    logLines = log,
                                    showLog = showLog,
                                    onToggleLog = { showLog = !showLog },
                                    motion = motion,
                                    modifier = Modifier.fillMaxWidth(),
                                    actions = actions,
                                )
                                AnimatedVisibility(
                                    visible = logVisible,
                                    modifier = if (logVisible) {
                                        Modifier.fillMaxWidth().weight(
                                            1f,
                                        )
                                    } else {
                                        Modifier.fillMaxWidth()
                                    },
                                    enter = fadeIn(tween(220)) + expandVertically(),
                                    exit = fadeOut(tween(150)) + shrinkVertically(),
                                ) {
                                    LogPanel(
                                        lines = log,
                                        title = ui.title,
                                        runtime = ui.runtime,
                                        failure = ui.failure,
                                        failed = failed,
                                        live = !failed && !ready,
                                        modifier = Modifier.fillMaxSize().bootItem(motion, 4),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // Above the layer, so the portal never cuts it: the ember, and the incoming flood.
        Canvas(Modifier.fillMaxSize()) {
            val gap = EmberGap.toPx()
            val corner = AnchorCorner.toPx()
            val stroke = EmberWidth.toPx()
            val cometPhase = comet?.value
            if (!landed) return@Canvas
            val p = portal.value
            val rect = if (p > 0f) portalRect(anchor, gameRect, size, p) else anchorOrCenter(anchor, size)
            val alpha = if (p < 0.7f) 1f else (1f - (p - 0.7f) / 0.3f).coerceIn(0f, 1f)
            drawEmber(
                rect.inflate(gap * (1f - p)),
                lerp(corner + gap, 0f, p),
                stroke,
                emberColor,
                ember,
                cometPhase,
                alpha,
            )
        }
        if (floodColor != null && !landed) {
            Canvas(
                Modifier
                    .fillMaxSize()
                    .pointerInput(Unit) {
                        awaitEachGesture {
                            while (true) {
                                awaitPointerEvent().changes.forEach { it.consume() }
                            }
                        }
                    },
            ) {
                val g = gather.value
                val target = anchorOrCenter(anchor, size).inflate(EmberGap.toPx())
                val rect = lerp(Rect(Offset.Zero, size), target, g)
                val corner = CornerRadius(lerp(0f, AnchorCorner.toPx() + EmberGap.toPx(), g))
                val fade = ((g - GATHER_FADE_FROM) / (1f - GATHER_FADE_FROM)).coerceIn(0f, 1f)
                drawRoundRect(floodColor, rect.topLeft, rect.size, corner, alpha = 1f - fade)
                drawRoundRect(grain, rect.topLeft, rect.size, corner, alpha = 1f - fade)
                val rimAlpha = (g / 0.14f).coerceIn(0f, 1f) * (1f - fade) * 0.90f
                if (rimAlpha > 0.01f) {
                    drawRoundRect(
                        color = emberColor.copy(alpha = rimAlpha),
                        topLeft = rect.topLeft,
                        size = rect.size,
                        cornerRadius = corner,
                        style = Stroke(width = EmberWidth.toPx()),
                    )
                }
                if (fade > 0f) {
                    drawEmber(rect, corner.x, EmberWidth.toPx(), emberColor, ember, comet?.value, fade)
                }
            }
        }
    }
}

/** The steps a launch goes through, in order. */
private fun bootSteps(isGame: Boolean): List<Stage> = if (isGame) {
    listOf(Stage.Driver, Stage.Launch, Stage.Desktop, Stage.GameWindow)
} else {
    listOf(Stage.Driver, Stage.Launch, Stage.Desktop)
}

/** The flood's landing spot: the game's cover, or the Amphora mark for tools. */
@Composable
private fun BootAnchor(ui: SessionUi, seed: String, artwork: BootArtwork, width: Dp, onBounds: (Rect) -> Unit) {
    val colors = Amphora.colors
    val tracked =
        Modifier.onGloballyPositioned { coords ->
            val b = coords.boundsInRoot()
            if (b.width > 0f && b.height > 0f) onBounds(b)
        }
    if (ui.isGame) {
        GameCover(
            seed = seed,
            title = ui.title,
            icon = artwork.icon,
            cover = artwork.cover,
            palette = artwork.palette,
            shape = RoundedCornerShape(AnchorCorner),
            modifier = Modifier.width(width).then(tracked),
        )
    } else {
        val shape = RoundedCornerShape(AnchorCorner)
        Box(
            Modifier
                .width(width * 0.6f)
                .aspectRatio(1f)
                .then(tracked)
                .clip(shape)
                .background(colors.surfaceRaised)
                .border(1.dp, colors.hairline, shape),
            contentAlignment = Alignment.Center,
        ) {
            AmphoraMark(Modifier.fillMaxWidth(0.42f))
        }
    }
}

private fun anchorOrCenter(anchor: Rect?, size: Size): Rect =
    anchor ?: Rect(Offset(size.width / 2f, size.height / 2f), 1f)

/** The portal at [p]: from the anchor to where the game sits on the screen. */
private fun portalRect(anchor: Rect?, gameRect: Rect?, size: Size, p: Float): Rect =
    lerp(anchorOrCenter(anchor, size), gameRect ?: Rect(Offset.Zero, size), p)

/**
 * The ember: a 1.5dp track around [rect] with [progress] of its perimeter lit,
 * starting at the top centre and running clockwise, and a soft comet sliding
 * over the unlit rest while a step has no measurable progress.
 */
private fun DrawScope.drawEmber(
    rect: Rect,
    corner: Float,
    strokeWidth: Float,
    color: Color,
    progress: Float,
    cometPhase: Float?,
    alpha: Float,
) {
    if (alpha <= 0f || rect.width <= 0f || rect.height <= 0f) return
    val path = emberPath(rect, corner)
    val stroke = Stroke(width = strokeWidth, cap = StrokeCap.Round)
    drawPath(path, color, alpha = 0.22f * alpha, style = stroke)
    val measure = PathMeasure().apply { setPath(path, false) }
    val length = measure.length
    val lit = progress.coerceIn(0f, 1f)
    if (lit > 0f) {
        val segment = Path()
        measure.getSegment(0f, length * lit, segment, true)
        drawPath(segment, color, alpha = alpha, style = stroke)
    }
    if (cometPhase != null && lit < 1f) {
        val span = minOf(0.1f, 1f - lit)
        val start = lit + (1f - lit - span) * cometPhase
        val segment = Path()
        measure.getSegment(length * start, length * (start + span), segment, true)
        drawPath(segment, color, alpha = alpha * sin(PI.toFloat() * cometPhase), style = stroke)
    }
}

private fun emberPath(r: Rect, corner: Float): Path = Path().apply {
    val c = corner.coerceIn(0f, minOf(r.width, r.height) / 2f)
    moveTo(r.center.x, r.top)
    lineTo(r.right - c, r.top)
    arcTo(Rect(r.right - 2 * c, r.top, r.right, r.top + 2 * c), -90f, 90f, false)
    lineTo(r.right, r.bottom - c)
    arcTo(Rect(r.right - 2 * c, r.bottom - 2 * c, r.right, r.bottom), 0f, 90f, false)
    lineTo(r.left + c, r.bottom)
    arcTo(Rect(r.left, r.bottom - 2 * c, r.left + 2 * c, r.bottom), 90f, 90f, false)
    lineTo(r.left, r.top + c)
    arcTo(Rect(r.left, r.top, r.left + 2 * c, r.top + 2 * c), 180f, 90f, false)
    close()
}

@Composable
private fun BootStatus(
    ui: SessionUi,
    logLines: List<String>,
    showLog: Boolean,
    onToggleLog: () -> Unit,
    steps: List<Stage>,
    motion: BootMotion,
    modifier: Modifier,
    actions: OverlayActions,
) {
    val colors = Amphora.colors
    val context = LocalContext.current
    val failed = ui.stage == Stage.Failed
    val ready = ui.stage == Stage.Running
    var copied by remember { mutableStateOf(false) }
    Column(modifier.verticalScroll(rememberScrollState())) {
        Row(
            modifier = Modifier.bootItem(motion, 1),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                SectionLabel(
                    stringResource(
                        when {
                            failed -> R.string.amphora_session_failed
                            ready -> R.string.amphora_stage_ready
                            else -> R.string.amphora_session_starting
                        },
                    ),
                    color =
                    when {
                        failed -> colors.danger
                        ready -> colors.ok
                        else -> colors.textFaint
                    },
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    ui.title,
                    style = MaterialTheme.typography.headlineLarge.copy(fontSize = 30.sp, lineHeight = 36.sp),
                    color = colors.text,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    "${ui.desktop.width}×${ui.desktop.height} · ${ui.graphicsStack}",
                    style = Amphora.type.monoSmall,
                    color = colors.textMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Spacer(Modifier.height(24.dp))
        val reached =
            when {
                failed -> -1
                ready -> steps.size
                else -> steps.indexOf(ui.stage)
            }
        Column(Modifier.bootItem(motion, 2)) {
            steps.forEachIndexed { index, step ->
                val stepState =
                    when {
                        failed -> if (index == steps.lastIndex) StepState.Failed else StepState.Unknown
                        index < reached -> StepState.Done
                        index == reached -> StepState.Active
                        else -> StepState.Pending
                    }
                StepRow(
                    label = stringResource(step.labelRes),
                    state = stepState,
                )
            }
        }
        Spacer(Modifier.height(20.dp))
        Column(Modifier.bootItem(motion, 3)) {
            if (failed) {
                Text(
                    ui.failure ?: stringResource(R.string.amphora_stage_failed),
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.danger,
                )
                Spacer(Modifier.height(20.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    AmphoraButton(
                        stringResource(R.string.amphora_btn_close),
                        onClick = actions::close,
                        kind = ButtonKind.Primary,
                        icon = OverlayIcons.Close,
                    )
                    if (logLines.isNotEmpty()) {
                        AmphoraButton(
                            stringResource(if (copied) R.string.amphora_log_copied else R.string.amphora_btn_copy_log),
                            onClick = {
                                copyLogPayload(context, ui.title, ui.runtime, ui.failure, logLines)
                                copied = true
                            },
                            kind = ButtonKind.Secondary,
                            icon = OverlayIcons.Copy,
                        )
                    }
                }
            } else {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    AmphoraButton(
                        stringResource(if (showLog) R.string.amphora_btn_hide_log else R.string.amphora_btn_show_log),
                        onClick = onToggleLog,
                        kind = if (showLog) ButtonKind.Secondary else ButtonKind.Ghost,
                        icon = OverlayIcons.Terminal,
                        enabled = !ready,
                    )
                    AmphoraButton(
                        stringResource(R.string.amphora_btn_cancel),
                        onClick = actions::end,
                        kind = ButtonKind.Ghost,
                        icon = OverlayIcons.Close,
                        enabled = !ready,
                    )
                }
            }
        }
    }
}

private enum class StepState { Pending, Active, Done, Failed, Unknown }

@Composable
private fun StepRow(label: String, state: StepState) {
    val colors = Amphora.colors
    val labelColor by animateColorAsState(
        targetValue =
        when (state) {
            StepState.Active -> colors.text
            StepState.Done -> colors.textMuted
            StepState.Failed -> colors.danger
            StepState.Pending, StepState.Unknown -> colors.textFaint
        },
        animationSpec = tween(200),
        label = "stepLabelColor",
    )
    Row(Modifier.padding(vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(22.dp), contentAlignment = Alignment.Center) {
            AnimatedContent(
                targetState = state,
                transitionSpec = {
                    (fadeIn(tween(180)) + scaleIn(tween(180), initialScale = 0.72f)) togetherWith fadeOut(tween(120))
                },
                label = "stepIcon",
            ) { current ->
                when (current) {
                    StepState.Done -> Icon(OverlayIcons.Check, null, tint = colors.ok, modifier = Modifier.size(16.dp))
                    StepState.Active -> StatusDot(Tone.Accent, pulse = true, size = 7.dp)
                    StepState.Failed -> StatusDot(Tone.Danger, size = 7.dp)
                    StepState.Pending, StepState.Unknown -> StatusDot(Tone.Neutral, size = 5.dp)
                }
            }
        }
        Spacer(Modifier.width(10.dp))
        Text(
            label,
            style = MaterialTheme.typography.bodyLarge,
            color = labelColor,
        )
    }
}

@Composable
private fun LogPanel(
    lines: List<String>,
    title: String,
    runtime: String,
    failure: String?,
    failed: Boolean,
    live: Boolean,
    modifier: Modifier,
) {
    val colors = Amphora.colors
    val context = LocalContext.current
    val shape = MaterialTheme.shapes.small
    val scroll = rememberScrollState()
    var copied by remember { mutableStateOf(false) }

    LaunchedEffect(copied) {
        if (copied) {
            delay(2_000)
            copied = false
        }
    }

    // Auto-follow the tail unless the user scrolled up to read earlier lines.
    LaunchedEffect(lines.size, lines.lastOrNull()) {
        if (lines.isNotEmpty() && (!scroll.canScrollForward || scroll.maxValue - scroll.value < 80)) {
            scroll.scrollTo(scroll.maxValue)
        }
    }

    Column(modifier) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (live) {
                StatusDot(Tone.Accent, pulse = true, size = 5.dp)
            }
            SectionLabel(stringResource(if (live) R.string.amphora_log_live else R.string.amphora_log_tail))
            Spacer(Modifier.weight(1f))
            if (lines.isNotEmpty()) {
                AmphoraButton(
                    stringResource(if (copied) R.string.amphora_log_copied else R.string.amphora_btn_copy_log),
                    onClick = {
                        copyLogPayload(context, title, runtime, failure, lines)
                        copied = true
                    },
                    kind = ButtonKind.Ghost,
                    size = ButtonSize.Compact,
                    icon = OverlayIcons.Copy,
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        Box(
            modifier =
            Modifier
                .fillMaxWidth()
                .weight(1f)
                .clip(shape)
                .background(colors.surfaceSunken)
                .border(1.dp, if (failed) colors.danger.copy(alpha = 0.28f) else colors.hairline, shape)
                .padding(horizontal = 12.dp, vertical = 10.dp),
        ) {
            if (lines.isEmpty()) {
                Text(
                    stringResource(R.string.amphora_log_waiting),
                    style = Amphora.type.monoSmall,
                    color = colors.textFaint,
                )
            } else {
                SelectionContainer {
                    Column(
                        modifier =
                        Modifier
                            .fillMaxSize()
                            .verticalScrollEdgeFade(scroll)
                            .verticalScroll(scroll),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        lines.forEach { line ->
                            Text(
                                text = line,
                                style = Amphora.type.monoSmall,
                                color = logLineColor(line, highlightErrors = failed || live),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun logLineColor(line: String, highlightErrors: Boolean): Color {
    val colors = Amphora.colors
    if (!highlightErrors) {
        return when {
            line.startsWith("$ ") || line.startsWith("> ") -> colors.accent
            line.contains(":fixme:") -> colors.textFaint
            else -> colors.textMuted
        }
    }
    return when {
        line.contains(":err:") || line.startsWith("E ") || line.contains("error", ignoreCase = true) -> colors.danger
        line.contains(":warn:") || line.startsWith("W ") -> colors.warn
        line.startsWith("$ ") || line.startsWith("> ") -> colors.accent
        line.contains(":fixme:") -> colors.textFaint
        else -> colors.textMuted
    }
}

private fun copyLogPayload(context: Context, title: String, runtime: String, failure: String?, logLines: List<String>) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
    val payload = buildString {
        appendLine("$title · $runtime")
        failure?.let { appendLine(it) }
        appendLine()
        logLines.forEach { appendLine(it) }
    }
    cm?.setPrimaryClip(ClipData.newPlainText("Amphora log", payload))
}

/**
 * Ending, in reverse of the launch: the game shrinks back into its cover, the
 * cover floods the screen in the accent color, and the session waits on that
 * flood while Wine shuts down. [onCovered] lets the session kill Wine only then.
 */
@Composable
private fun EndingScreen(ui: SessionUi, gameRect: Rect?, onCovered: () -> Unit) {
    val colors = Amphora.colors
    val motionScale = rememberAnimatorScale()
    val grain = rememberFilmGrain()
    val seed = ui.gameId ?: ui.title
    val artwork = rememberBootArtwork(ui)
    var anchor by remember { mutableStateOf<Rect?>(null) }
    val close = remember { Animatable(if (gameRect != null && motionScale > 0f) 0f else 1f) }
    val spread = remember { Animatable(0f) }
    var showSlowEnding by remember { mutableStateOf(false) }
    val latestCovered by rememberUpdatedState(onCovered)
    LaunchedEffect(Unit) {
        withFrameNanos { }
        if (motionScale > 0f) {
            if (close.value < 1f) close.animateTo(1f, tween(ENDING_CLOSE_MS, easing = FastOutSlowInEasing))
            spread.animateTo(1f, tween(ENDING_SPREAD_MS, easing = SpreadEasing))
        } else {
            close.snapTo(1f)
            spread.snapTo(1f)
        }
        latestCovered()
        // Keep the full flood pure solid accent for the instant handoff back to MainActivity;
        // only reveal the ending copy if this activity stays up unexpectedly (e.g. standalone task).
        delay(320)
        showSlowEnding = true
    }

    Box(
        Modifier
            .fillMaxSize()
            .clickable(remember { MutableInteractionSource() }, indication = null) {},
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                .drawWithContent {
                    drawContent()
                    val c = close.value
                    if (c >= 1f || gameRect == null) return@drawWithContent
                    // Letterbox black gives way to the backdrop as the game closes in.
                    drawRect(Color.Black, alpha = (1f - c / 0.4f).coerceIn(0f, 1f))
                    val hole = lerp(gameRect, anchorOrCenter(anchor, size), c)
                    drawRoundRect(
                        Color.Black,
                        topLeft = hole.topLeft,
                        size = hole.size,
                        cornerRadius = CornerRadius(lerp(0f, AnchorCorner.toPx(), c)),
                        alpha = if (c < 0.75f) 1f else (1f - (c - 0.75f) / 0.25f).coerceIn(0f, 1f),
                        blendMode = BlendMode.DstOut,
                    )
                },
        ) {
            Backdrop(Modifier.fillMaxSize(), glow = (artwork.palette ?: defaultCoverPalette(seed)).from) {
                Column(
                    Modifier.align(Alignment.Center),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    BootAnchor(ui, seed, artwork, 148.dp) { anchor = it }
                    Spacer(Modifier.height(20.dp))
                    Text(
                        stringResource(R.string.amphora_session_ending),
                        style = MaterialTheme.typography.titleMedium,
                        color = colors.text,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(ui.title, style = MaterialTheme.typography.bodyMedium, color = colors.textMuted)
                }
            }
        }
        Canvas(Modifier.fillMaxSize()) {
            val gap = EmberGap.toPx()
            val corner = AnchorCorner.toPx()
            val from = anchorOrCenter(anchor, size).inflate(gap)
            val c = close.value
            val s = spread.value
            if (s <= 0f) {
                val hole = if (gameRect != null) lerp(gameRect, anchorOrCenter(anchor, size), c) else from
                drawEmber(
                    hole.inflate(gap * c),
                    lerp(0f, corner + gap, c),
                    EmberWidth.toPx(),
                    colors.accent,
                    1f,
                    null,
                    c,
                )
                return@Canvas
            }
            val rect = lerp(from, Rect(Offset.Zero, size), s)
            val radius = CornerRadius(lerp(corner + gap, 0f, s))
            drawRoundRect(colors.canvas, rect.topLeft, rect.size, radius)
            drawRoundRect(grain, rect.topLeft, rect.size, radius)
            val rimAlpha = (1f - ((s - 0.88f) / 0.12f).coerceIn(0f, 1f)) * 0.90f
            if (rimAlpha > 0.01f) {
                drawRoundRect(
                    color = colors.accent.copy(alpha = rimAlpha),
                    topLeft = rect.topLeft,
                    size = rect.size,
                    cornerRadius = radius,
                    style = Stroke(width = EmberWidth.toPx()),
                )
            }
        }
        AnimatedVisibility(
            visible = showSlowEnding,
            enter = fadeIn(tween(220)),
            modifier = Modifier.align(Alignment.Center),
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                AmphoraMark(Modifier.width(30.dp), color = colors.accent)
                Spacer(Modifier.height(14.dp))
                Text(
                    stringResource(R.string.amphora_session_ending),
                    style = MaterialTheme.typography.titleMedium,
                    color = colors.text,
                )
                Spacer(Modifier.height(4.dp))
                Text(ui.title, style = MaterialTheme.typography.bodyMedium, color = colors.textMuted)
            }
        }
    }
}
private enum class SessionMenuTab { Quick, Session }

private data class MenuTelemetry(val rssMiB: Long? = null, val batteryTempC: Float? = null)

@Composable
private fun SessionMenu(ui: SessionUi, actions: OverlayActions) {
    val colors = Amphora.colors
    val context = LocalContext.current
    var activeTab by remember { mutableStateOf(SessionMenuTab.Quick) }
    var confirmEnd by remember { mutableStateOf(false) }

    LaunchedEffect(ui.menuOpen) {
        if (!ui.menuOpen) confirmEnd = false
    }

    val telemetry by produceState(MenuTelemetry(), ui.menuOpen) {
        if (!ui.menuOpen) return@produceState
        val pkg = context.packageName
        while (isActive) {
            val temp = readBatteryTempC(context)
            val rss = withContext(Dispatchers.IO) { readWineRssMiB(hostPackage = pkg) }
            value = MenuTelemetry(rssMiB = rss, batteryTempC = temp)
            delay(1000)
        }
    }

    AmphoraSideSheet(
        visible = ui.menuOpen,
        onDismiss = actions::resume,
        width = 388.dp,
        scrimAlpha = 0.30f,
        contentPadding = PaddingValues(18.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SectionLabel(stringResource(R.string.amphora_session_label))
            Spacer(Modifier.weight(1f))
            StatusPill(stringResource(R.string.amphora_pill_running), Tone.Ok, pulse = true)
        }
        Spacer(Modifier.height(6.dp))
        Text(
            ui.title,
            style = MaterialTheme.typography.titleLarge,
            color = colors.text,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(8.dp))
        TelemetryStrip(ui = ui, telemetry = telemetry)
        Spacer(Modifier.height(12.dp))
        Segmented(
            options = SessionMenuTab.entries,
            selected = activeTab,
            onSelect = {
                activeTab = it
                confirmEnd = false
            },
            label = { tabLabel(context, it) },
        )
        Spacer(Modifier.height(12.dp))
        Hairline()
        val bodyScroll = rememberScrollState()
        Column(
            modifier =
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScrollEdgeFade(bodyScroll)
                .verticalScroll(bodyScroll)
                .padding(vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(11.dp),
        ) {
            when (activeTab) {
                SessionMenuTab.Quick -> QuickTab(ui = ui, actions = actions)
                SessionMenuTab.Session -> SessionTab(ui = ui)
            }
        }
        Hairline()
        Spacer(Modifier.height(12.dp))
        if (confirmEnd) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                AmphoraButton(
                    stringResource(R.string.amphora_btn_cancel),
                    onClick = { confirmEnd = false },
                    kind = ButtonKind.Ghost,
                    icon = OverlayIcons.Close,
                    modifier = Modifier.weight(1f),
                )
                AmphoraButton(
                    stringResource(R.string.amphora_btn_confirm_end),
                    onClick = actions::end,
                    kind = ButtonKind.Danger,
                    icon = OverlayIcons.PowerSettingsNew,
                    modifier = Modifier.weight(1f),
                )
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                AmphoraButton(
                    stringResource(R.string.amphora_btn_resume),
                    onClick = actions::resume,
                    kind = ButtonKind.Primary,
                    icon = OverlayIcons.PlayArrow,
                    modifier = Modifier.weight(1f),
                )
                AmphoraButton(
                    stringResource(R.string.amphora_btn_end_session),
                    onClick = { confirmEnd = true },
                    kind = ButtonKind.Danger,
                    icon = OverlayIcons.PowerSettingsNew,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun TelemetryStrip(ui: SessionUi, telemetry: MenuTelemetry) {
    val colors = Amphora.colors
    val shape = RoundedCornerShape(8.dp)
    val metricsText =
        buildList {
            add("${ui.desktop.width}×${ui.desktop.height}")
            telemetry.rssMiB?.let { add("$it MiB") }
            telemetry.batteryTempC?.let { add(String.format(Locale.US, "%.1f°C", it)) }
        }.joinToString(" · ")
    Row(
        modifier =
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(colors.surfaceSunken)
            .border(1.dp, colors.hairline, shape)
            .padding(horizontal = 10.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = metricsText,
            style = Amphora.type.monoSmall,
            color = colors.textMuted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = Formats.clock(elapsedSeconds(ui.runningSince ?: ui.startedAt)),
            style = Amphora.type.monoSmall.copy(fontWeight = FontWeight.Medium),
            color = colors.text,
        )
    }
}

@Composable
private fun QuickTab(ui: SessionUi, actions: OverlayActions) {
    val colors = Amphora.colors
    val context = LocalContext.current

    val hudActive = ui.hud != HudMode.Off
    Column(Modifier.fillMaxWidth()) {
        QuickControlBlock(stringResource(R.string.amphora_menu_hud)) {
            Segmented(
                options = HudMode.entries,
                selected = ui.hud,
                onSelect = actions::setHud,
                label = { hudLabel(context, it) },
                modifier = Modifier.fillMaxWidth(),
            )
        }
        AnimatedVisibility(
            visible = hudActive,
            enter = fadeIn(tween(180)) + expandVertically(tween(200)),
            exit = fadeOut(tween(140)) + shrinkVertically(tween(180)),
        ) {
            Column(
                modifier = Modifier.padding(top = 10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                InlineControlRow(stringResource(R.string.amphora_menu_hud_position)) {
                    Segmented(
                        options = HudCorner.entries,
                        selected = ui.hudCorner,
                        onSelect = actions::setHudCorner,
                        label = { hudCornerLabel(context, it) },
                    )
                }
                InlineControlRow(stringResource(R.string.amphora_menu_hud_opacity)) {
                    Segmented(
                        options = HudOpacity.entries,
                        selected = ui.hudOpacity,
                        onSelect = actions::setHudOpacity,
                        label = { it.label },
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            stringResource(R.string.amphora_menu_hud_lock),
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.text,
                        )
                        Text(
                            stringResource(R.string.amphora_menu_hud_lock_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.textFaint,
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    AmphoraSwitch(
                        checked = ui.hudLocked,
                        onCheckedChange = actions::setHudLocked,
                    )
                }
            }
        }
    }

    InlineControlRow(stringResource(R.string.amphora_kv_scaling)) {
        Segmented(
            options = ScaleMode.entries,
            selected = ui.scale,
            onSelect = actions::setScale,
            label = { scaleLabel(context, it) },
        )
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                stringResource(R.string.amphora_menu_top_handle),
                style = MaterialTheme.typography.bodyMedium,
                color = colors.text,
            )
            Text(
                stringResource(R.string.amphora_menu_top_handle_hint),
                style = MaterialTheme.typography.bodySmall,
                color = colors.textFaint,
            )
        }
        Spacer(Modifier.width(12.dp))
        AmphoraSwitch(
            checked = ui.menuHandleVisible,
            onCheckedChange = actions::setMenuHandleVisible,
        )
    }

    Hairline()

    InlineControlRow(stringResource(R.string.amphora_menu_touch)) {
        Segmented(
            options = TouchMode.entries,
            selected = ui.touchMode,
            onSelect = actions::setTouchMode,
            label = { touchLabel(context, it) },
        )
    }

    Column(Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Text(
                    stringResource(R.string.amphora_menu_virtual_gamepad),
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.text,
                )
                val controllerBadge =
                    if (ui.physicalGamepads > 0) {
                        pluralStringResource(
                            R.plurals.amphora_menu_controllers_connected,
                            ui.physicalGamepads,
                            ui.physicalGamepads,
                        )
                    } else {
                        stringResource(R.string.amphora_menu_controllers_none)
                    }
                Tag(
                    text = controllerBadge,
                    tone = if (ui.physicalGamepads > 0) Tone.Ok else Tone.Neutral,
                )
            }
            Spacer(Modifier.width(12.dp))
            AmphoraSwitch(
                checked = ui.virtualGamepad,
                onCheckedChange = actions::setVirtualGamepad,
            )
        }
        AnimatedVisibility(
            visible = ui.virtualGamepad,
            enter = fadeIn(tween(180)) + expandVertically(tween(200)),
            exit = fadeOut(tween(140)) + shrinkVertically(tween(180)),
        ) {
            Column(
                modifier = Modifier.padding(top = 10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                InlineControlRow(stringResource(R.string.amphora_menu_gamepad_size)) {
                    Segmented(
                        options = GamepadScale.entries,
                        selected = ui.gamepadScale,
                        onSelect = actions::setGamepadScale,
                        label = { gamepadScaleLabel(context, it) },
                    )
                }
                InlineControlRow(stringResource(R.string.amphora_menu_gamepad_opacity)) {
                    Segmented(
                        options = GamepadOpacity.entries,
                        selected = ui.gamepadOpacity,
                        onSelect = actions::setGamepadOpacity,
                        label = { it.label },
                    )
                }
            }
        }
    }

    Hairline()

    QuickControlBlock(stringResource(R.string.amphora_menu_quick_keys)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            QuickKeyCap("Esc", Modifier.weight(1f)) { actions.sendShortcutKey(KeyEvent.KEYCODE_ESCAPE) }
            QuickKeyCap("Tab", Modifier.weight(1f)) { actions.sendShortcutKey(KeyEvent.KEYCODE_TAB) }
            QuickKeyCap("Enter", Modifier.weight(1.15f)) { actions.sendShortcutKey(KeyEvent.KEYCODE_ENTER) }
            QuickKeyCap("F11", Modifier.weight(1f)) { actions.sendShortcutKey(KeyEvent.KEYCODE_F11) }
            QuickKeyCap("Alt+Tab", Modifier.weight(1.45f)) {
                actions.sendShortcutKey(KeyEvent.KEYCODE_TAB, KeyEvent.META_ALT_ON)
            }
        }
    }

    AmphoraButton(
        stringResource(R.string.amphora_btn_keyboard),
        onClick = actions::keyboard,
        icon = OverlayIcons.Keyboard,
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun QuickKeyCap(label: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val colors = Amphora.colors
    val view = LocalView.current
    val shape = RoundedCornerShape(7.dp)
    Box(
        modifier =
        modifier
            .height(40.dp)
            .clip(shape)
            .background(colors.surfaceRaised)
            .border(1.dp, colors.hairlineStrong, shape)
            .clickable {
                view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                onClick()
            },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = Amphora.type.monoSmall.copy(fontSize = 11.5.sp, fontWeight = FontWeight.Medium),
            color = colors.text,
            maxLines = 1,
        )
    }
}

@Composable
private fun SessionTab(ui: SessionUi) {
    val colors = Amphora.colors
    val logTail = rememberLogTail(ui.logFile, lines = 16)

    QuickControlBlock(stringResource(R.string.amphora_menu_active_stack)) {
        val shape = RoundedCornerShape(10.dp)
        Column(
            modifier =
            Modifier
                .fillMaxWidth()
                .clip(shape)
                .background(colors.surfaceSunken)
                .border(1.dp, colors.hairline, shape)
                .padding(horizontal = 12.dp, vertical = 6.dp),
        ) {
            StackRow(
                key = stringResource(R.string.amphora_kv_runtime),
                value = ui.runtime,
            )
            Hairline()
            StackRow(
                key = stringResource(R.string.amphora_kv_desktop),
                value = "${ui.desktop.width}×${ui.desktop.height} · ${ui.dpi} DPI",
            )
            Hairline()
            StackRow(
                key = stringResource(R.string.amphora_kv_graphics),
                value = ui.graphicsStack,
            )
            Hairline()
            StackRow(
                key = stringResource(R.string.amphora_kv_sync_audio),
                value = ui.syncAudioStack,
            )
        }
    }

    QuickControlBlock(stringResource(R.string.amphora_log_tail)) {
        CodeWell(
            lines = logTail,
            maxLines = 16,
            placeholder = stringResource(R.string.amphora_log_waiting),
        )
    }

    Text(
        stringResource(R.string.amphora_menu_back_hint),
        style = MaterialTheme.typography.bodySmall,
        color = colors.textFaint,
    )
}

@Composable
private fun StackRow(key: String, value: String) {
    val colors = Amphora.colors
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = key,
            style = MaterialTheme.typography.bodySmall,
            color = colors.textMuted,
            maxLines = 1,
        )
        SelectionContainer(Modifier.weight(1f)) {
            Text(
                text = value,
                style = Amphora.type.monoSmall,
                color = colors.text,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = androidx.compose.ui.text.style.TextAlign.End,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun InlineControlRow(label: String, content: @Composable () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = Amphora.colors.textMuted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        content()
    }
}

@Composable
private fun QuickControlBlock(label: String, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
        SectionLabel(label)
        content()
    }
}

private fun tabLabel(context: Context, tab: SessionMenuTab): String = context.getString(
    when (tab) {
        SessionMenuTab.Quick -> R.string.amphora_menu_tab_quick
        SessionMenuTab.Session -> R.string.amphora_menu_tab_session
    },
)

private fun hudCornerLabel(context: Context, corner: HudCorner): String = context.getString(
    when (corner) {
        HudCorner.TopLeft -> R.string.amphora_hud_pos_tl
        HudCorner.TopRight -> R.string.amphora_hud_pos_tr
        HudCorner.BottomLeft -> R.string.amphora_hud_pos_bl
        HudCorner.BottomRight -> R.string.amphora_hud_pos_br
    },
)

private fun gamepadScaleLabel(context: Context, scale: GamepadScale): String = context.getString(
    when (scale) {
        GamepadScale.Compact -> R.string.amphora_menu_gamepad_size_compact
        GamepadScale.Standard -> R.string.amphora_menu_gamepad_size_standard
        GamepadScale.Large -> R.string.amphora_menu_gamepad_size_large
    },
)

private fun scaleLabel(context: Context, mode: ScaleMode): String = context.getString(
    when (mode) {
        ScaleMode.Fit -> R.string.amphora_scale_fit
        ScaleMode.Stretch -> R.string.amphora_scale_stretch
        ScaleMode.Integer -> R.string.amphora_scale_integer
    },
)

private fun hudLabel(context: Context, mode: HudMode): String = context.getString(
    when (mode) {
        HudMode.Off -> R.string.amphora_opt_off
        HudMode.Mini -> R.string.amphora_opt_hud_mini
        HudMode.Fps -> R.string.amphora_opt_hud_fps
        HudMode.Detail -> R.string.amphora_opt_hud_detail
    },
)

private fun touchLabel(context: Context, mode: TouchMode): String = context.getString(
    when (mode) {
        TouchMode.Direct -> R.string.amphora_touch_direct_short
        TouchMode.Trackpad -> R.string.amphora_opt_touch_pad
    },
)

@Composable
private fun Elapsed(since: Long, running: Boolean) {
    val seconds by produceState(elapsedNow(since), since, running) {
        while (running && isActive) {
            value = elapsedNow(since)
            delay(1000)
        }
    }
    Text(Formats.clock(seconds), style = Amphora.type.monoLarge, color = Amphora.colors.textMuted)
}

@Composable
private fun elapsedSeconds(since: Long): Long {
    val seconds by produceState(elapsedNow(since), since) {
        while (isActive) {
            value = elapsedNow(since)
            delay(1000)
        }
    }
    return seconds
}

private fun elapsedNow(since: Long): Long = ((System.currentTimeMillis() - since) / 1000).coerceAtLeast(0)

/** The end of a growing log, polled while shown. */
@Composable
private fun rememberLogTail(file: File, lines: Int, pollMs: Long = 600L): List<String> {
    val tail by produceState(emptyList<String>(), file, lines, pollMs) {
        while (isActive) {
            value = withContext(Dispatchers.IO) { LogStore.tailOf(file, lines, 48 * 1024) }
            delay(pollMs)
        }
    }
    return tail
}
