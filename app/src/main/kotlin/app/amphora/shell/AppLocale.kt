package app.amphora.shell

import android.annotation.SuppressLint
import android.app.Activity
import android.app.LocaleManager
import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.os.Build
import android.os.LocaleList
import java.io.File
import java.util.Locale

/** Supported in-app interface languages. */
enum class AppLanguage(val tag: String) {
    System(""),
    English("en"),
    SimplifiedChinese("zh-CN"),
}

/**
 * Manages the in-app language override across API 30–36:
 * - Android 13+ (API 33+): delegates to [LocaleManager], which persists the
 *   choice, syncs with system App Languages, updates `:wine`, and recreates
 *   the activity automatically.
 * - Android 11–12 (API 30–32): persists the language tag in `noBackupFilesDir`
 *   (readable by both the main and `:wine` processes), wraps contexts via
 *   [wrap], updates [Locale.setDefault], and recreates the activity.
 */
object AppLocale {
    private const val FILE_NAME = "amphora-locale"

    fun current(context: Context): AppLanguage {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val locales = context.getSystemService(LocaleManager::class.java)?.applicationLocales
            if (locales == null || locales.isEmpty) return AppLanguage.System
            return languageForTag(locales[0]?.toLanguageTag().orEmpty())
        }
        return languageForTag(readTag(context))
    }

    fun set(activity: Activity, language: AppLanguage) {
        if (current(activity) == language) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val manager = activity.getSystemService(LocaleManager::class.java) ?: return
            val locales =
                if (language.tag.isEmpty()) {
                    LocaleList.getEmptyLocaleList()
                } else {
                    LocaleList.forLanguageTags(language.tag)
                }
            manager.applicationLocales = locales
        } else {
            writeTag(activity, language.tag)
            Locale.setDefault(localeFor(language))
            activity.recreate()
        }
    }

    /** Wraps [base] in `Activity.attachBaseContext` on API 30–32. */
    @SuppressLint("AppBundleLocaleChanges")
    fun wrap(base: Context): Context {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) return base
        val language = languageForTag(readTag(base))
        val locale = localeFor(language)
        Locale.setDefault(locale)
        if (language == AppLanguage.System) return base
        val config = Configuration(base.resources.configuration)
        config.setLocale(locale)
        return base.createConfigurationContext(config)
    }

    /** Returns a context whose [Context.getString] honors the active language on all API levels. */
    fun context(base: Context): Context = wrap(base)

    internal fun languageForTag(tag: String): AppLanguage = when {
        tag.isBlank() -> AppLanguage.System
        tag.lowercase(Locale.ROOT).startsWith("zh") -> AppLanguage.SimplifiedChinese
        else -> AppLanguage.English
    }

    private fun localeFor(language: AppLanguage): Locale = when (language) {
        AppLanguage.System -> Resources.getSystem().configuration.locales[0] ?: Locale.ENGLISH
        AppLanguage.English -> Locale.ENGLISH
        AppLanguage.SimplifiedChinese -> Locale.SIMPLIFIED_CHINESE
    }

    private fun readTag(context: Context): String =
        runCatching { File(context.noBackupFilesDir, FILE_NAME).takeIf { it.isFile }?.readText()?.trim() }
            .getOrNull()
            .orEmpty()

    private fun writeTag(context: Context, tag: String) {
        val file = File(context.noBackupFilesDir, FILE_NAME)
        runCatching {
            if (tag.isEmpty()) {
                file.delete()
            } else {
                file.parentFile?.mkdirs()
                file.writeText(tag)
            }
        }
    }
}
