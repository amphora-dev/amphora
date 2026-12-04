package app.amphora.ui.components

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.Color
import java.io.File
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

private val LOCAL_COVER_NAMES = listOf(
    "cover.png",
    "cover.jpg",
    "cover.jpeg",
    "cover.webp",
    "poster.png",
    "poster.jpg",
    "poster.jpeg",
    "poster.webp",
)
private val BIN_SUBDIRS = setOf("bin", "bin64", "win64", "win32", "x64", "x86", "binaries")

/**
 * Looks for an offline `cover` or `poster` image next to [exePath] (or its parent when
 * the executable lives inside a standard `bin`/`Win64` subdirectory), downsampled to <= 720px.
 */
public fun loadLocalCoverBitmap(exePath: String): Bitmap? {
    val exeDir = File(exePath).parentFile ?: return null
    val dirs = buildList {
        add(exeDir)
        val parent = exeDir.parentFile
        if (parent != null && exeDir.name.lowercase() in BIN_SUBDIRS) {
            add(parent)
            val grandParent = parent.parentFile
            if (grandParent != null && parent.name.lowercase() in BIN_SUBDIRS) add(grandParent)
        }
    }
    val file = dirs.firstNotNullOfOrNull { dir ->
        LOCAL_COVER_NAMES.firstNotNullOfOrNull { name ->
            File(dir, name).takeIf { it.isFile && it.canRead() && it.length() in 1L..20_000_000L }
        }
    } ?: return null
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.path, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    var sample = 1
    val maxDim = maxOf(bounds.outWidth, bounds.outHeight)
    while (maxDim / sample > 720) sample *= 2
    return BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })
}

/**
 * Extracts a dominant hue from [bitmap] and clamps it into Amphora's matte graphite
 * luminance/saturation range so every game harmonizes with its icon without garish neon.
 * Returns null for grayscale or low-chroma icons so the deterministic hash palette takes over.
 */
public fun extractCoverPalette(bitmap: Bitmap): CoverPalette? {
    val sample =
        if (bitmap.width > 24 || bitmap.height > 24) {
            Bitmap.createScaledBitmap(bitmap, 24, 24, true)
        } else {
            bitmap
        }
    val pixels = IntArray(sample.width * sample.height)
    sample.getPixels(pixels, 0, sample.width, 0, 0, sample.width, sample.height)
    if (sample !== bitmap) sample.recycle()

    val bins = FloatArray(36)
    val sinSum = FloatArray(36)
    val cosSum = FloatArray(36)
    val hsv = FloatArray(3)
    var totalWeight = 0f

    for (argb in pixels) {
        val alpha = (argb ushr 24) and 0xFF
        if (alpha < 128) continue
        android.graphics.Color.colorToHSV(argb, hsv)
        val sat = hsv[1]
        val value = hsv[2]
        if (sat < 0.18f || value < 0.14f || value > 0.97f) continue
        val weight = sat * (0.35f + 0.65f * value)
        val bin = ((hsv[0] / 10f).toInt().coerceIn(0, 35))
        val rad = Math.toRadians(hsv[0].toDouble())
        bins[bin] += weight
        sinSum[bin] += (sin(rad) * weight).toFloat()
        cosSum[bin] += (cos(rad) * weight).toFloat()
        totalWeight += weight
    }
    if (totalWeight < 2.5f) return null

    var bestBin = 0
    for (i in 1 until bins.size) {
        if (bins[i] > bins[bestBin]) bestBin = i
    }
    if (bins[bestBin] < 1.2f) return null

    val prev = (bestBin + 35) % 36
    val next = (bestBin + 1) % 36
    val s = sinSum[prev] + sinSum[bestBin] + sinSum[next]
    val c = cosSum[prev] + cosSum[bestBin] + cosSum[next]
    val hue = ((Math.toDegrees(atan2(s.toDouble(), c.toDouble())) + 360.0) % 360.0).toFloat()

    val fromArgb = android.graphics.Color.HSVToColor(floatArrayOf(hue, 0.48f, 0.45f))
    val toArgb = android.graphics.Color.HSVToColor(floatArrayOf((hue + 8f) % 360f, 0.42f, 0.16f))
    return CoverPalette(from = Color(fromArgb), to = Color(toArgb))
}
