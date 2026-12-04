package app.amphora.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.amphora.ui.theme.Amphora
import app.amphora.ui.theme.MonoFamily
import kotlin.random.Random

/** Matte two-stop palette for a game cover and its atmospheric surfaces. */
@Immutable
public data class CoverPalette(val from: Color, val to: Color)

/** Stable fallback palette derived from [seed] when an icon has no dominant hue. */
public fun defaultCoverPalette(seed: String): CoverPalette {
    val art = CoverArt.from(seed)
    return CoverPalette(art.from, art.to)
}

/**
 * Collector-grade 3:4 game cover:
 * - Displays a local [cover] image full-bleed when supplied.
 * - Otherwise renders a matte gradient (harmonized from [palette] or [seed]) with a
 *   quiet architectural pattern, an enlarged frosted PE [icon] medallion (or monogram),
 *   a 1dp top specular edge, and a 40% bottom vignette.
 */
@Composable
public fun GameCover(
    seed: String,
    title: String,
    modifier: Modifier = Modifier,
    label: String? = null,
    icon: ImageBitmap? = null,
    cover: ImageBitmap? = null,
    palette: CoverPalette? = null,
    shape: Shape = MaterialTheme.shapes.medium,
    bordered: Boolean = true,
) {
    val colors = Amphora.colors
    val baseArt = remember(seed) { CoverArt.from(seed) }
    val art = remember(baseArt, palette) {
        if (palette != null) baseArt.copy(from = palette.from, to = palette.to) else baseArt
    }
    BoxWithConstraints(
        modifier =
        modifier
            .aspectRatio(3f / 4f)
            .clip(shape)
            .background(colors.surfaceRaised)
            .then(if (bordered) Modifier.border(1.dp, colors.hairline, shape) else Modifier),
    ) {
        if (cover != null) {
            Image(
                bitmap = cover,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                filterQuality = FilterQuality.High,
                modifier = Modifier.fillMaxSize(),
            )
            Box(
                Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            colorStops = arrayOf(
                                0.0f to Color.Transparent,
                                0.60f to Color.Transparent,
                                1.0f to Color.Black.copy(alpha = 0.40f),
                            ),
                        ),
                    ),
            )
        } else {
            Canvas(Modifier.fillMaxSize()) { drawArt(art) }
            val medallionSize = (maxWidth * 0.62f).coerceIn(60.dp, 114.dp)
            val medallionRadius = (medallionSize * 0.23f).coerceIn(12.dp, 22.dp)
            val medallionShape = RoundedCornerShape(medallionRadius)
            val glowSize = medallionSize * 1.48f
            Box(
                Modifier
                    .size(glowSize)
                    .align(Alignment.Center)
                    .background(
                        Brush.radialGradient(
                            colors = listOf(art.from.copy(alpha = 0.42f), Color.Transparent),
                        ),
                    ),
            )
            Box(
                modifier =
                Modifier
                    .size(medallionSize)
                    .align(Alignment.Center)
                    .clip(medallionShape)
                    .background(colors.surfaceRaised.copy(alpha = 0.88f))
                    .border(1.dp, Color.White.copy(alpha = 0.14f), medallionShape)
                    .padding(medallionSize * 0.15f),
                contentAlignment = Alignment.Center,
            ) {
                if (icon != null) {
                    val iconShape = RoundedCornerShape((medallionRadius * 0.55f).coerceIn(6.dp, 12.dp))
                    Image(
                        bitmap = icon,
                        contentDescription = null,
                        contentScale = ContentScale.Fit,
                        filterQuality = FilterQuality.High,
                        modifier = Modifier.fillMaxSize().clip(iconShape),
                    )
                } else {
                    Text(
                        text = monogram(title),
                        color = Color.White.copy(alpha = 0.90f),
                        fontFamily = MonoFamily,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 26.sp,
                        letterSpacing = (-0.8).sp,
                        maxLines = 1,
                    )
                }
            }
        }
        // Subtle 1dp top glass specular highlight for physical cartridge/sleeve craft.
        Box(
            Modifier
                .fillMaxWidth()
                .height(1.dp)
                .align(Alignment.TopCenter)
                .background(Color.White.copy(alpha = 0.12f)),
        )
        if (label != null) {
            Text(
                label.uppercase(),
                style = Amphora.type.overline,
                color = Color.White.copy(alpha = 0.7f),
                modifier = Modifier.align(Alignment.TopEnd).padding(10.dp),
            )
        }
    }
}

/** First letters of the first two words, or the first character of CJK titles. */
internal fun monogram(title: String): String {
    val words = title.trim().split(Regex("[\\s_\\-.:]+")).filter { it.isNotEmpty() }
    if (words.isEmpty()) return "?"
    val first = words[0]
    if (Character.isIdeographic(first.codePointAt(0))) return String(Character.toChars(first.codePointAt(0)))
    val letters = words.take(2).map { it.first().uppercaseChar() }
    return letters.joinToString("")
}

@Immutable
internal data class CoverArt(val from: Color, val to: Color, val line: Color, val pattern: Int, val seed: Long) {
    companion object {
        // Muted pairs that sit well on graphite; no pure saturated hues.
        private val palettes =
            listOf(
                Color(0xFF8A3B24) to Color(0xFF2A1612), // clay
                Color(0xFF1F6F66) to Color(0xFF0F2422), // verdigris
                Color(0xFF3E4F8F) to Color(0xFF141A2E), // cobalt
                Color(0xFF6B4A8C) to Color(0xFF1E1528), // amethyst
                Color(0xFF8C6A2F) to Color(0xFF2A2112), // ochre
                Color(0xFF4E6B3A) to Color(0xFF172113), // moss
                Color(0xFF7A3550) to Color(0xFF241019), // garnet
                Color(0xFF3F5D6E) to Color(0xFF131C21), // slate
            )

        fun from(seed: String): CoverArt {
            val h = hash(seed)
            val (a, b) = palettes[((h ushr 8) % palettes.size).toInt()]
            return CoverArt(from = a, to = b, line = Color.White, pattern = ((h ushr 24) % 4).toInt(), seed = h)
        }

        /**
         * FNV-1a, finished with murmur3's fmix64: FNV alone mixes the last
         * bytes poorly into the high bits, so "Game 1" and "Game 2" would often
         * share a pattern.
         */
        private fun hash(s: String): Long {
            var h = 0xcbf29ce484222325uL
            for (byte in s.encodeToByteArray()) {
                h = h xor byte.toUByte().toULong()
                h *= 0x100000001b3uL
            }
            h = (h xor (h shr 33)) * 0xff51afd7ed558ccduL
            h = (h xor (h shr 33)) * 0xc4ceb9fe1a85ec53uL
            h = h xor (h shr 33)
            return (h and 0x7fffffffffffffffuL).toLong()
        }
    }
}

/**
 * Clean, stripe-free atmospheric wash derived from a game's cover palette,
 * sitting quietly behind the Hero stage.
 */
@Composable
public fun GameCoverBackdrop(seed: String, modifier: Modifier = Modifier, palette: CoverPalette? = null) {
    val colors = Amphora.colors
    val resolved = remember(seed, palette) { palette ?: defaultCoverPalette(seed) }
    Canvas(modifier) {
        drawRect(colors.surface)
        drawRect(
            Brush.radialGradient(
                colorStops = arrayOf(
                    0.0f to resolved.from.copy(alpha = 0.14f),
                    0.48f to resolved.to.copy(alpha = 0.08f),
                    1.0f to Color.Transparent,
                ),
                center = Offset(size.width * 0.16f, size.height * 0.25f),
                radius = size.maxDimension * 0.95f,
            ),
        )
        drawRect(
            Brush.horizontalGradient(
                colorStops = arrayOf(
                    0.0f to resolved.from.copy(alpha = 0.08f),
                    0.55f to Color.Transparent,
                    1.0f to Color.Transparent,
                ),
            ),
        )
    }
}

private fun DrawScope.drawArt(art: CoverArt) {
    drawRect(
        Brush.linearGradient(
            listOf(art.from, art.to),
            start = Offset(0f, 0f),
            end = Offset(size.width * 0.6f, size.height),
        ),
    )
    drawArtPattern(art, lineAlpha = 0.10f, litAlpha = 0.34f)
    // 40% bottom vignette grounds the card and gives archival depth.
    drawRect(
        Brush.verticalGradient(
            colorStops = arrayOf(
                0.0f to Color.Transparent,
                0.60f to Color.Transparent,
                1.0f to Color.Black.copy(alpha = 0.44f),
            ),
        ),
    )
}

private fun DrawScope.drawArtPattern(art: CoverArt, lineAlpha: Float, litAlpha: Float) {
    val random = Random(art.seed)
    val stroke = Stroke(width = 1.dp.toPx())
    val line = art.line.copy(alpha = lineAlpha)
    when (art.pattern) {
        // Contours around an off-canvas center.
        0 -> {
            val c = Offset(size.width * random.nextFloat(), size.height * (0.15f + 0.3f * random.nextFloat()))
            val step = size.minDimension / (7 + random.nextInt(5))
            var r = step
            while (r < size.maxDimension * 1.4f) {
                drawCircle(line, radius = r, center = c, style = stroke)
                r += step
            }
        }
        // Hatching at a per-game angle.
        1 -> {
            val step = size.width / (9 + random.nextInt(8))
            val slant = size.height * (0.3f + 0.6f * random.nextFloat())
            var x = -slant
            while (x < size.width + slant) {
                drawLine(line, Offset(x, 0f), Offset(x + slant, size.height), strokeWidth = stroke.width)
                x += step
            }
        }
        // Dot matrix with a few lit cells.
        2 -> {
            val cols = 8 + random.nextInt(4)
            val step = size.width / cols
            val rows = (size.height / step).toInt() + 1
            for (row in 0..rows) {
                for (col in 0..cols) {
                    val lit = random.nextInt(11) == 0
                    drawCircle(
                        if (lit) art.line.copy(alpha = litAlpha) else line,
                        radius = if (lit) step * 0.14f else step * 0.06f,
                        center = Offset(col * step + step / 2, row * step + step / 2),
                    )
                }
            }
        }
        // Bands, like the painted rings on an amphora.
        else -> {
            val bands = 5 + random.nextInt(5)
            val step = size.height / bands
            for (i in 0..bands) {
                val y = i * step + step * 0.3f
                drawLine(line, Offset(0f, y), Offset(size.width, y), strokeWidth = stroke.width)
            }
        }
    }
}
