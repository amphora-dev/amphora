package app.amphora.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.vector.PathParser
import app.amphora.ui.theme.Amphora

/**
 * The Amphora mark, cropped to its bounds: an architectural A of two planes.
 * One unbroken slab carries the apex; the left leg and crossbar form a second
 * plane that steps down behind it across a slit parallel to the slab. Matches
 * `ic_launcher_foreground` exactly.
 */
@Composable
public fun AmphoraMark(
    modifier: Modifier = Modifier,
    color: Color = Amphora.colors.accent,
    /**
     * Optional fill for the negative space the two planes enclose: the counter
     * and the slit, from the second plane's top edge down to the crossbar.
     * Defaults to transparent so the mark stays a pure silhouette over any
     * surface.
     */
    cutout: Color = Color.Transparent,
) {
    val paths = remember { MarkPaths() }
    Canvas(modifier.aspectRatio(VIEW_WIDTH / VIEW_HEIGHT)) {
        val scale = size.width / VIEW_WIDTH
        withTransform({
            scale(scale, scale, pivot = Offset.Zero)
            translate(-VIEW_LEFT, -VIEW_TOP)
        }) {
            if (cutout != Color.Transparent) drawPath(paths.gap, cutout)
            drawPath(paths.mark, color)
        }
    }
}

private class MarkPaths {
    val mark = PathParser().parsePathString(SLAB + PLANE).toPath()
    val gap = PathParser().parsePathString(GAP).toPath()
}

private const val VIEW_LEFT = 33.2f
private const val VIEW_TOP = 28.85f
private const val VIEW_WIDTH = 41.6f
private const val VIEW_HEIGHT = 47.25f

private const val SLAB = "M60.15,28.85L74.8,76.1H62.5L47.85,28.85Z"
private const val PLANE = "M48.85,41.1H44.05L33.2,76.1H43.1L46.05,66.65H56.75L54.85,60.5H47.95L51.4,49.4Z"

private const val GAP = "M48.6,41.1H51.7L59.6,66.65H56.75L54.85,60.5H47.95L51.4,49.4Z"
