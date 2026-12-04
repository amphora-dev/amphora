package app.amphora.sdk.internal.session

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/**
 * The Material Outlined icons used by [SessionOverlay], inlined so `:sdk`
 * does not pull the 34 MB `material-icons-extended` artifact onto SDK consumers.
 */
internal object OverlayIcons {
    val Check: ImageVector by lazy {
        icon("OverlayIcons.Check") {
            moveTo(9.0f, 16.17f)
            lineTo(4.83f, 12.0f)
            lineToRelative(-1.42f, 1.41f)
            lineTo(9.0f, 19.0f)
            lineTo(21.0f, 7.0f)
            lineToRelative(-1.41f, -1.41f)
            lineTo(9.0f, 16.17f)
            close()
        }
    }

    val Close: ImageVector by lazy {
        icon("OverlayIcons.Close") {
            moveTo(19.0f, 6.41f)
            lineTo(17.59f, 5.0f)
            lineTo(12.0f, 10.59f)
            lineTo(6.41f, 5.0f)
            lineTo(5.0f, 6.41f)
            lineTo(10.59f, 12.0f)
            lineTo(5.0f, 17.59f)
            lineTo(6.41f, 19.0f)
            lineTo(12.0f, 13.41f)
            lineTo(17.59f, 19.0f)
            lineTo(19.0f, 17.59f)
            lineTo(13.41f, 12.0f)
            lineTo(19.0f, 6.41f)
            close()
        }
    }

    val PlayArrow: ImageVector by lazy {
        icon("OverlayIcons.PlayArrow") {
            moveTo(10.0f, 8.64f)
            lineTo(15.27f, 12.0f)
            lineTo(10.0f, 15.36f)
            verticalLineTo(8.64f)
            moveTo(8.0f, 5.0f)
            verticalLineToRelative(14.0f)
            lineToRelative(11.0f, -7.0f)
            lineTo(8.0f, 5.0f)
            close()
        }
    }

    val Keyboard: ImageVector by lazy {
        icon("OverlayIcons.Keyboard") {
            moveTo(20.0f, 7.0f)
            verticalLineToRelative(10.0f)
            lineTo(4.0f, 17.0f)
            lineTo(4.0f, 7.0f)
            horizontalLineToRelative(16.0f)
            moveToRelative(0f, -2.0f)
            lineTo(4.0f, 5.0f)
            curveToRelative(-1.1f, 0f, -1.99f, 0.9f, -1.99f, 2f)
            lineTo(2f, 17.0f)
            curveToRelative(0f, 1.1f, 0.9f, 2f, 2f, 2f)
            horizontalLineToRelative(16.0f)
            curveToRelative(1.1f, 0f, 2f, -0.9f, 2f, -2.0f)
            lineTo(22.0f, 7.0f)
            curveToRelative(0f, -1.1f, -0.9f, -2.0f, -2.0f, -2.0f)
            close()
            moveTo(11.0f, 8.0f)
            horizontalLineToRelative(2f)
            verticalLineToRelative(2f)
            horizontalLineToRelative(-2.0f)
            close()
            moveTo(11.0f, 11.0f)
            horizontalLineToRelative(2f)
            verticalLineToRelative(2f)
            horizontalLineToRelative(-2.0f)
            close()
            moveTo(8.0f, 8.0f)
            horizontalLineToRelative(2f)
            verticalLineToRelative(2f)
            lineTo(8.0f, 10.0f)
            close()
            moveTo(8.0f, 11.0f)
            horizontalLineToRelative(2f)
            verticalLineToRelative(2f)
            lineTo(8.0f, 13.0f)
            close()
            moveTo(5.0f, 11.0f)
            horizontalLineToRelative(2f)
            verticalLineToRelative(2f)
            lineTo(5.0f, 13.0f)
            close()
            moveTo(5.0f, 8.0f)
            horizontalLineToRelative(2f)
            verticalLineToRelative(2f)
            lineTo(5.0f, 10.0f)
            close()
            moveTo(8.0f, 14.0f)
            horizontalLineToRelative(8.0f)
            verticalLineToRelative(2f)
            lineTo(8.0f, 16.0f)
            close()
            moveTo(14.0f, 11.0f)
            horizontalLineToRelative(2f)
            verticalLineToRelative(2f)
            horizontalLineToRelative(-2.0f)
            close()
            moveTo(14.0f, 8.0f)
            horizontalLineToRelative(2f)
            verticalLineToRelative(2f)
            horizontalLineToRelative(-2.0f)
            close()
            moveTo(17.0f, 11.0f)
            horizontalLineToRelative(2f)
            verticalLineToRelative(2f)
            horizontalLineToRelative(-2.0f)
            close()
            moveTo(17.0f, 8.0f)
            horizontalLineToRelative(2f)
            verticalLineToRelative(2f)
            horizontalLineToRelative(-2.0f)
            close()
        }
    }

    val PowerSettingsNew: ImageVector by lazy {
        icon("OverlayIcons.PowerSettingsNew") {
            moveTo(13.0f, 3.0f)
            horizontalLineToRelative(-2.0f)
            verticalLineToRelative(10.0f)
            horizontalLineToRelative(2f)
            lineTo(13.0f, 3.0f)
            close()
            moveTo(17.83f, 5.17f)
            lineToRelative(-1.42f, 1.42f)
            curveTo(17.99f, 7.86f, 19.0f, 9.81f, 19.0f, 12.0f)
            curveToRelative(0f, 3.87f, -3.13f, 7.0f, -7.0f, 7.0f)
            reflectiveCurveToRelative(-7.0f, -3.13f, -7.0f, -7.0f)
            curveToRelative(0f, -2.19f, 1.01f, -4.14f, 2.58f, -5.42f)
            lineTo(6.17f, 5.17f)
            curveTo(4.23f, 6.82f, 3.0f, 9.26f, 3.0f, 12.0f)
            curveToRelative(0f, 4.97f, 4.03f, 9.0f, 9.0f, 9.0f)
            reflectiveCurveToRelative(9.0f, -4.03f, 9.0f, -9.0f)
            curveToRelative(0f, -2.74f, -1.23f, -5.18f, -3.17f, -6.83f)
            close()
        }
    }

    val Terminal: ImageVector by lazy {
        icon("OverlayIcons.Terminal") {
            moveTo(20.0f, 4.0f)
            horizontalLineTo(4.0f)
            curveTo(2.89f, 4.0f, 2.0f, 4.9f, 2.0f, 6.0f)
            verticalLineToRelative(12.0f)
            curveToRelative(0.0f, 1.1f, 0.89f, 2.0f, 2.0f, 2.0f)
            horizontalLineToRelative(16.0f)
            curveToRelative(1.1f, 0.0f, 2.0f, -0.9f, 2.0f, -2.0f)
            verticalLineTo(6.0f)
            curveTo(22.0f, 4.9f, 21.11f, 4.0f, 20.0f, 4.0f)
            close()
            moveTo(20.0f, 18.0f)
            horizontalLineTo(4.0f)
            verticalLineTo(8.0f)
            horizontalLineToRelative(16.0f)
            verticalLineTo(18.0f)
            close()
            moveTo(18.0f, 17.0f)
            horizontalLineToRelative(-6.0f)
            verticalLineToRelative(-2.0f)
            horizontalLineToRelative(6.0f)
            verticalLineTo(17.0f)
            close()
            moveTo(7.5f, 17.0f)
            lineToRelative(-1.41f, -1.41f)
            lineTo(8.67f, 13.0f)
            lineToRelative(-2.59f, -2.59f)
            lineTo(7.5f, 9.0f)
            lineToRelative(4.0f, 4.0f)
            lineTo(7.5f, 17.0f)
            close()
        }
    }

    val Copy: ImageVector by lazy {
        icon("OverlayIcons.Copy") {
            moveTo(16.0f, 1.0f)
            horizontalLineTo(4.0f)
            curveTo(2.9f, 1.0f, 2.0f, 1.9f, 2.0f, 3.0f)
            verticalLineToRelative(14.0f)
            horizontalLineToRelative(2.0f)
            verticalLineTo(3.0f)
            horizontalLineToRelative(12.0f)
            verticalLineTo(1.0f)
            close()
            moveTo(19.0f, 5.0f)
            horizontalLineTo(8.0f)
            curveTo(6.9f, 5.0f, 6.0f, 5.9f, 6.0f, 7.0f)
            verticalLineToRelative(14.0f)
            curveToRelative(0.0f, 1.1f, 0.9f, 2.0f, 2.0f, 2.0f)
            horizontalLineToRelative(11.0f)
            curveToRelative(1.1f, 0.0f, 2.0f, -0.9f, 2.0f, -2.0f)
            verticalLineTo(7.0f)
            curveTo(21.0f, 5.9f, 20.1f, 5.0f, 19.0f, 5.0f)
            close()
            moveTo(19.0f, 21.0f)
            horizontalLineTo(8.0f)
            verticalLineTo(7.0f)
            horizontalLineToRelative(11.0f)
            verticalLineTo(21.0f)
            close()
        }
    }

    private fun icon(name: String, block: PathBuilder.() -> Unit): ImageVector = ImageVector.Builder(
        name = name,
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    ).path(fill = SolidColor(Color.Black), pathBuilder = block).build()
}
