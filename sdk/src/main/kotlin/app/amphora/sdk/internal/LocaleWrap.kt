package app.amphora.sdk.internal

import android.annotation.SuppressLint
import android.app.LocaleManager
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.os.LocaleList
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import java.io.File
import java.util.Locale

/**
 * Applies the active per-app language override with a single-element
 * [LocaleList] across API 30–36 (including inside the `:wine` process).
 * Stripping trailing system locales avoids Android 7.0+ `ResTable` matching a
 * secondary system locale (e.g. `zh-Hans-CN`) ahead of unqualified `values/`.
 */
internal object LocaleWrap {
    private const val FILE_NAME = "amphora-locale"

    @SuppressLint("AppBundleLocaleChanges")
    fun wrap(base: Context): Context {
        val locale: Locale =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val locales =
                    runCatching { base.getSystemService(LocaleManager::class.java)?.applicationLocales }.getOrNull()
                if (locales == null || locales.isEmpty) return base
                locales[0] ?: return base
            } else {
                val tag =
                    runCatching { File(base.noBackupFilesDir, FILE_NAME).takeIf { it.isFile }?.readText()?.trim() }
                        .getOrNull()
                        .orEmpty()
                if (tag.isEmpty()) return base
                Locale.forLanguageTag(tag)
            }
        Locale.setDefault(locale)
        val config = Configuration(base.resources.configuration)
        config.setLocales(LocaleList(locale))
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
