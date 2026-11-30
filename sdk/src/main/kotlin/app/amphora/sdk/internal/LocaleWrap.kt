package app.amphora.sdk.internal

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import java.io.File
import java.util.Locale

/**
 * Applies the user's persisted language override inside the `:wine` process on
 * Android 11–12 (API 30–32). On Android 13+ (API 33+), `LocaleManager` handles
 * per-app locales across all processes automatically.
 */
internal object LocaleWrap {
    private const val FILE_NAME = "amphora-locale"

    @SuppressLint("AppBundleLocaleChanges")
    fun wrap(base: Context): Context {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) return base
        val tag =
            runCatching { File(base.noBackupFilesDir, FILE_NAME).takeIf { it.isFile }?.readText()?.trim() }
                .getOrNull()
                .orEmpty()
        if (tag.isEmpty()) return base
        val locale = Locale.forLanguageTag(tag)
        Locale.setDefault(locale)
        val config = Configuration(base.resources.configuration)
        config.setLocale(locale)
        return base.createConfigurationContext(config)
    }
}

/**
 * Resolves a localized string resource when an Android [Context] is present,
 * falling back to the canonical English [fallback] in pure-JVM tests.
 */
internal fun Context?.sdkString(@StringRes id: Int, fallback: String, vararg args: Any): String = this?.let {
    val ctx = LocaleWrap.wrap(it)
    if (args.isEmpty()) ctx.getString(id) else ctx.getString(id, *args)
} ?: fallback

internal fun Context?.sdkQuantityString(
    @PluralsRes id: Int,
    quantity: Int,
    fallback: String,
    vararg args: Any,
): String = this?.let {
    val ctx = LocaleWrap.wrap(it)
    if (args.isEmpty()) {
        ctx.resources.getQuantityString(id, quantity)
    } else {
        ctx.resources.getQuantityString(id, quantity, *args)
    }
} ?: fallback
