package app.amphora.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.StartOffset
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.amphora.ui.theme.Amphora
import app.amphora.ui.theme.MonoFamily
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

/** "amphora▍" with a terminal cursor that blinks at a terminal's pace. */
@Composable
public fun Wordmark(modifier: Modifier = Modifier) {
    val colors = Amphora.colors
    val blink by rememberInfiniteTransition(label = "cursor").animateFloat(
        initialValue = 1f,
        targetValue = 1f,
        animationSpec =
        infiniteRepeatable(
            keyframes {
                durationMillis = 1060
                1f at 0
                1f at 529
                0f at 530
                0f at 1059
            },
            repeatMode = RepeatMode.Restart,
            initialStartOffset = StartOffset(0),
        ),
        label = "cursor",
    )
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Text(
            "amphora",
            color = colors.text,
            fontFamily = MonoFamily,
            fontWeight = FontWeight.SemiBold,
            fontSize = 19.sp,
            letterSpacing = (-0.4).sp,
        )
        Spacer(Modifier.width(2.dp))
        Box(
            Modifier
                .width(9.dp)
                .height(18.dp)
                .alpha(blink)
                .background(colors.accent),
        )
    }
}

/**
 * Two to four mutually exclusive options in one row, with a spring-animated sliding
 * indicator pill and crisp tactile detent on selection change.
 */
@Composable
public fun <T> Segmented(
    options: List<T>,
    selected: T?,
    onSelect: (T) -> Unit,
    label: (T) -> String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val colors = Amphora.colors
    val view = LocalView.current
    val density = LocalDensity.current
    val shape = MaterialTheme.shapes.small
    val itemShape = MaterialTheme.shapes.extraSmall
    val bounds = remember(options) { mutableStateMapOf<Int, SegmentBounds>() }
    val selectedIdx = options.indexOf(selected)
    val targetBounds = bounds[selectedIdx]

    val indicatorX = remember(options) { Animatable(0f) }
    val indicatorW = remember(options) { Animatable(0f) }
    var positioned by remember(options) { mutableStateOf(false) }

    LaunchedEffect(targetBounds) {
        val target = targetBounds ?: return@LaunchedEffect
        if (!positioned) {
            // Snap cleanly on initial layout so indicators never zip across on screen open.
            indicatorX.snapTo(target.x)
            indicatorW.snapTo(target.width)
            positioned = true
        } else {
            val spec = spring<Float>(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 620f)
            launch { indicatorX.animateTo(target.x, spec) }
            launch { indicatorW.animateTo(target.width, spec) }
        }
    }
    val indicatorH = targetBounds?.height ?: 0f

    Box(
        modifier =
        modifier
            .clip(shape)
            .background(colors.surfaceSunken)
            .border(1.dp, colors.hairline, shape)
            .padding(3.dp),
    ) {
        if (positioned && indicatorW.value > 0f && indicatorH > 0f) {
            Box(
                Modifier
                    .offset { IntOffset(indicatorX.value.roundToInt(), 0) }
                    .size(
                        width = with(density) { indicatorW.value.toDp() },
                        height = with(density) { indicatorH.toDp() },
                    )
                    .clip(itemShape)
                    .background(colors.surfaceRaised)
                    .border(1.dp, colors.accent.copy(alpha = 0.45f), itemShape),
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            options.forEachIndexed { index, option ->
                val isSelected = option == selected
                val fg by animateColorAsState(
                    when {
                        !enabled -> colors.textFaint
                        isSelected -> colors.text
                        else -> colors.textMuted
                    },
                    label = "segText",
                )
                Text(
                    label(option),
                    style = MaterialTheme.typography.labelMedium,
                    color = fg,
                    maxLines = 1,
                    modifier =
                    Modifier
                        .weight(1f, fill = false)
                        .onGloballyPositioned { coords ->
                            bounds[index] = SegmentBounds(
                                x = coords.positionInParent().x,
                                width = coords.size.width.toFloat(),
                                height = coords.size.height.toFloat(),
                            )
                        }
                        .clip(itemShape)
                        .clickable(enabled = enabled, role = Role.RadioButton) {
                            if (option != selected) {
                                AmphoraHaptics.tick(view)
                                onSelect(option)
                            }
                        }
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                )
            }
        }
    }
}

private data class SegmentBounds(val x: Float, val width: Float, val height: Float)

/**
 * A pill that toggles or picks: filters, roots, sources. [icon] is optional
 * and sits before the label.
 */
@Composable
public fun Chip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    enabled: Boolean = true,
) {
    val colors = Amphora.colors
    val shape = RoundedCornerShape(50)
    val bg by animateColorAsState(if (selected) colors.accentSoft else Color.Transparent, label = "chip")
    val fg by animateColorAsState(
        when {
            !enabled -> colors.textFaint
            selected -> colors.accent
            else -> colors.textMuted
        },
        label = "chipText",
    )
    Row(
        modifier =
        modifier
            .clip(shape)
            .background(bg)
            .border(1.dp, if (selected) colors.accent.copy(alpha = 0.35f) else colors.hairlineStrong, shape)
            .clickable(enabled = enabled, role = Role.RadioButton, onClick = onClick)
            .padding(start = if (icon != null) 10.dp else 13.dp, end = 13.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (icon != null) Icon(icon, contentDescription = null, tint = fg, modifier = Modifier.size(15.dp))
        Text(label, style = MaterialTheme.typography.labelMedium, color = fg, maxLines = 1)
    }
}

/** Material's switch in Amphora's colors, with tactile detent feedback on user toggle. */
@Composable
public fun AmphoraSwitch(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val colors = Amphora.colors
    val view = LocalView.current
    Switch(
        checked = checked,
        onCheckedChange = onCheckedChange?.let { cb ->
            { next ->
                AmphoraHaptics.tick(view)
                cb(next)
            }
        },
        modifier = modifier,
        enabled = enabled,
        colors =
        SwitchDefaults.colors(
            checkedThumbColor = colors.onAccent,
            checkedTrackColor = colors.accent,
            checkedBorderColor = colors.accent,
            uncheckedThumbColor = colors.textMuted,
            uncheckedTrackColor = colors.surfaceSunken,
            uncheckedBorderColor = colors.hairlineStrong,
            disabledCheckedTrackColor = colors.accent.copy(alpha = 0.35f),
            disabledUncheckedTrackColor = colors.surfaceSunken,
            disabledUncheckedBorderColor = colors.hairline,
            disabledUncheckedThumbColor = colors.textFaint,
        ),
    )
}

/** Soft alpha fade at scrollable top/bottom edges so clipped content never looks harshly chopped. */
public fun Modifier.verticalScrollEdgeFade(scroll: ScrollState, fadeHeight: Dp = 18.dp): Modifier = this
    .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
    .drawWithContent {
        drawContent()
        val fadePx = fadeHeight.toPx().coerceAtMost(size.height / 3f)
        if (fadePx <= 0f) return@drawWithContent
        if (scroll.canScrollBackward) {
            drawRect(
                brush = Brush.verticalGradient(
                    listOf(Color.Transparent, Color.Black),
                    startY = 0f,
                    endY = fadePx,
                ),
                topLeft = Offset.Zero,
                size = Size(size.width, fadePx),
                blendMode = BlendMode.DstIn,
            )
        }
        if (scroll.canScrollForward) {
            drawRect(
                brush = Brush.verticalGradient(
                    listOf(Color.Black, Color.Transparent),
                    startY = size.height - fadePx,
                    endY = size.height,
                ),
                topLeft = Offset(0f, size.height - fadePx),
                size = Size(size.width, fadePx),
                blendMode = BlendMode.DstIn,
            )
        }
    }

/** Overline-styled label for groups inside a panel. */
@Composable
public fun SectionLabel(text: String, modifier: Modifier = Modifier, color: Color = Amphora.colors.textFaint) {
    Text(text.uppercase(), style = Amphora.type.overline, color = color, modifier = modifier)
}
