package app.amphora.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

public enum class ButtonKind {
    /** The one thing the screen is for. Accent fill. */
    Primary,

    /** Alternatives next to a primary. Raised surface with a hairline. */
    Secondary,

    /** Low-emphasis actions inside panels. Text only. */
    Ghost,

    /** Destructive. Tinted, never filled: the user should read it, not hit it by habit. */
    Danger,
}

public enum class ButtonSize { Large, Regular, Compact }

/**
 * Amphora's button. One component with a [kind] instead of four lookalikes,
 * so emphasis is a parameter that reviews can see.
 */
@Composable
public fun AmphoraButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    kind: ButtonKind = ButtonKind.Secondary,
    size: ButtonSize = ButtonSize.Regular,
    icon: ImageVector? = null,
    enabled: Boolean = true,
) {
    val colors = app.amphora.ui.theme.Amphora.colors
    val view = LocalView.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed && enabled) 0.97f else 1f, label = "press")

    val (container, content, outline) =
        when (kind) {
            ButtonKind.Primary -> Triple(colors.accent, colors.onAccent, Color.Transparent)
            ButtonKind.Secondary -> Triple(colors.surfaceRaised, colors.text, colors.hairlineStrong)
            ButtonKind.Ghost -> Triple(Color.Transparent, colors.textMuted, Color.Transparent)
            ButtonKind.Danger -> Triple(
                colors.danger.copy(alpha = 0.10f),
                colors.danger,
                colors.danger.copy(alpha = 0.28f),
            )
        }
    val bg by animateColorAsState(if (enabled) container else colors.surfaceRaised.copy(alpha = 0.5f), label = "bg")
    val fg by animateColorAsState(if (enabled) content else colors.textFaint, label = "fg")
    val shape = MaterialTheme.shapes.medium
    val padding =
        when (size) {
            ButtonSize.Large -> PaddingValues(horizontal = 24.dp, vertical = 14.dp)
            ButtonSize.Regular -> PaddingValues(horizontal = 18.dp, vertical = 11.dp)
            ButtonSize.Compact -> PaddingValues(horizontal = 12.dp, vertical = 6.dp)
        }
    val minHeight =
        when (size) {
            ButtonSize.Large -> 54.dp
            ButtonSize.Regular -> 44.dp
            ButtonSize.Compact -> 32.dp
        }
    val iconSize =
        when (size) {
            ButtonSize.Large -> 22.dp
            ButtonSize.Regular -> 18.dp
            ButtonSize.Compact -> 16.dp
        }
    val textStyle =
        when (size) {
            ButtonSize.Large -> MaterialTheme.typography.titleMedium
            ButtonSize.Regular -> MaterialTheme.typography.labelLarge
            ButtonSize.Compact -> MaterialTheme.typography.labelMedium
        }

    Row(
        modifier =
        modifier
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }.defaultMinSize(minHeight = minHeight)
            .clip(shape)
            .background(bg)
            .border(1.dp, if (enabled) outline else Color.Transparent, shape)
            .clickable(
                interactionSource = interaction,
                indication = ripple(color = content),
                enabled = enabled,
                role = Role.Button,
                onClick = {
                    if (kind == ButtonKind.Primary) AmphoraHaptics.confirm(view) else AmphoraHaptics.tick(view)
                    onClick()
                },
            ).padding(padding),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
    ) {
        if (icon != null) {
            Icon(
                icon,
                contentDescription = null,
                tint = fg,
                modifier = Modifier.size(iconSize),
            )
        }
        Text(
            text,
            color = fg,
            style = textStyle,
            maxLines = 1,
        )
    }
}

/** A square icon-only button with a hairline, 40dp visual size inside a 48dp accessible touch target. */
@Composable
public fun IconAction(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tint: Color = app.amphora.ui.theme.Amphora.colors.textMuted,
    enabled: Boolean = true,
) {
    val colors = app.amphora.ui.theme.Amphora.colors
    val shape = MaterialTheme.shapes.medium
    val interaction = remember { MutableInteractionSource() }
    Box(
        modifier =
        modifier
            .size(48.dp)
            .clickable(
                interactionSource = interaction,
                indication = ripple(bounded = false, radius = 22.dp),
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier =
            Modifier
                .size(40.dp)
                .alpha(if (enabled) 1f else 0.45f)
                .clip(shape)
                .border(1.dp, colors.hairline, shape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                icon,
                contentDescription = contentDescription,
                tint = if (enabled) tint else colors.textFaint,
                modifier = Modifier.size(19.dp),
            )
        }
    }
}
