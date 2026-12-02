package app.amphora.ui.format

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import app.amphora.ui.R
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToLong

/**
 * Human-readable numbers for readouts. Binary units (a runtime is 845 MiB on
 * disk, not 885 MB) with three significant digits, the way a terminal tool
 * would print them. Pure functions return canonical English; Context/Composable
 * overloads resolve localized Android string resources.
 */
public object Formats {
    private val units = arrayOf("B", "KiB", "MiB", "GiB", "TiB")

    public fun bytes(value: Long): String {
        val sign = if (value < 0) "-" else ""
        if (value in -1023L..1023L) return "$sign${abs(value)} B"
        var v = if (value < 0) -value.toDouble() else value.toDouble()
        var unit = 0
        while (v >= 1024 && unit < units.lastIndex) {
            v /= 1024
            unit++
        }
        return "$sign${significant(v)} ${units[unit]}"
    }

    public fun rate(bytesPerSecond: Long): String = bytes(bytesPerSecond) + "/s"

    /** 0:42, 2:55, 1:04:09. */
    public fun clock(seconds: Long): String {
        val s = if (seconds == Long.MIN_VALUE) Long.MAX_VALUE else abs(seconds)
        val h = s / 3600
        val m = (s % 3600) / 60
        val sec = s % 60
        val sign = if (seconds < 0) "-" else ""
        return if (h > 0) {
            String.format(Locale.ROOT, "%s%d:%02d:%02d", sign, h, m, sec)
        } else {
            String.format(Locale.ROOT, "%s%d:%02d", sign, m, sec)
        }
    }

    /** Coarse remaining time in canonical English: "~3 min", "< 1 min". Null when unknown. */
    public fun eta(remainingBytes: Long, bytesPerSecond: Long): String? {
        if (bytesPerSecond <= 0 || remainingBytes < 0) return null
        val seconds = remainingBytes / bytesPerSecond
        return when {
            seconds < 60 -> "< 1 min"
            seconds < 3600 -> "~${(seconds / 60.0).roundToLong().coerceAtLeast(1)} min"
            else -> "~${String.format(Locale.ROOT, "%.1f", seconds / 3600.0)} hr"
        }
    }

    /** Localized coarse remaining time using Android string resources. */
    public fun eta(context: Context, remainingBytes: Long, bytesPerSecond: Long): String? {
        if (bytesPerSecond <= 0 || remainingBytes < 0) return null
        val seconds = remainingBytes / bytesPerSecond
        return when {
            seconds < 60 -> context.getString(R.string.amphora_ui_eta_under_minute)
            seconds < 3600 ->
                context.getString(
                    R.string.amphora_ui_eta_minutes,
                    (seconds / 60.0).roundToLong().coerceAtLeast(1),
                )
            else ->
                context.getString(
                    R.string.amphora_ui_eta_hours,
                    String.format(Locale.ROOT, "%.1f", seconds / 3600.0),
                )
        }
    }

    /** "37%" from a fraction, floored so 99.6% never shows as done. */
    public fun percent(fraction: Float): String = "${(fraction.coerceIn(0f, 1f) * 100).toInt()}%"

    /** Relative time in canonical English for "last played" and log lists. */
    public fun ago(epochMillis: Long, now: Long = System.currentTimeMillis()): String {
        val seconds = (now - epochMillis) / 1000
        return when {
            seconds < 60 -> "just now"
            seconds < 3600 -> "${seconds / 60}m ago"
            seconds < 86_400 -> "${seconds / 3600}h ago"
            seconds < 30 * 86_400 -> "${seconds / 86_400}d ago"
            else -> "${seconds / (30 * 86_400)}mo ago"
        }
    }

    /** Localized relative time using Android string resources. */
    public fun ago(context: Context, epochMillis: Long, now: Long = System.currentTimeMillis()): String {
        val seconds = (now - epochMillis) / 1000
        return when {
            seconds < 60 -> context.getString(R.string.amphora_ui_ago_just_now)
            seconds < 3600 -> context.getString(R.string.amphora_ui_ago_minutes, seconds / 60)
            seconds < 86_400 -> context.getString(R.string.amphora_ui_ago_hours, seconds / 3600)
            seconds < 30 * 86_400 -> context.getString(R.string.amphora_ui_ago_days, seconds / 86_400)
            else -> context.getString(R.string.amphora_ui_ago_months, seconds / (30 * 86_400))
        }
    }

    /** A short hash for display: first 12 hex digits. */
    public fun shortHash(hex: String): String = hex.take(12)

    private fun significant(v: Double): String = when {
        v >= 100 -> String.format(Locale.ROOT, "%.0f", v)
        v >= 10 -> String.format(Locale.ROOT, "%.1f", v)
        else -> String.format(Locale.ROOT, "%.2f", v)
    }
}

/** Composable localized coarse ETA. */
@Composable
public fun formatEta(remainingBytes: Long, bytesPerSecond: Long): String? =
    Formats.eta(LocalContext.current, remainingBytes, bytesPerSecond)

/** Composable localized relative time. */
@Composable
public fun formatAgo(epochMillis: Long, now: Long = System.currentTimeMillis()): String =
    Formats.ago(LocalContext.current, epochMillis, now)
