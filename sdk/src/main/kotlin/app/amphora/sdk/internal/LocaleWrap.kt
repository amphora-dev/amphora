package app.amphora.sdk.internal

import android.content.Context
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import app.amphora.sdk.AmphoraLocale

/** Internal shorthand delegating to [AmphoraLocale.wrap]. */
internal object LocaleWrap {
    fun wrap(base: Context): Context = AmphoraLocale.wrap(base)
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
