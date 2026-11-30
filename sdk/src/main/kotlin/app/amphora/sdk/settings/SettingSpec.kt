package app.amphora.sdk.settings

import android.content.Context
import androidx.annotation.StringRes
import app.amphora.sdk.R
import app.amphora.sdk.engine.Component

/**
 * One setting, as data (13 §1): the settings screen, the docs and the launch
 * environment are all generated from it, so they cannot disagree. The default
 * lives here and nowhere else (13 §6.2: the old app had two).
 */
public class SettingSpec internal constructor(
    public val id: String,
    public val group: SettingGroup,
    public val level: SettingLevel,
    public val type: SettingType,
    public val default: String,
    public val scope: SettingScope,
    public val doc: SettingDoc,
    /** Canonical English descriptions of where the value lands. */
    public val targets: List<String>,
    /** Optional string resource IDs matching [targets]; null entries use the literal target string. */
    public val targetRes: List<Int?> = List(targets.size) { null },
    /** A component the runtime must contain for the setting to do anything. */
    public val requires: Component? = null,
    /** Non-null while the SDK side is not built yet (canonical English fallback). */
    public val planned: String? = null,
    @get:StringRes public val plannedRes: Int? = null,
    /** Only meaningful while another setting has a given value ("custom" fields). */
    public val visibleWhen: Pair<String, String>? = null,
    /** What the value does to the launch configuration. */
    internal val effect: ConfigBuilder.(String) -> Unit = {},
) {
    /** Localized [targets] for display in Android UI. */
    public fun targets(context: Context): List<String> = targets.mapIndexed { index, fallback ->
        targetRes.getOrNull(index)?.let(context::getString) ?: fallback
    }

    /** Localized [planned] note for display in Android UI. */
    public fun planned(context: Context): String? = plannedRes?.let(context::getString) ?: planned

    override fun toString(): String = "SettingSpec($id)"
}

public enum class SettingGroup(
    public val title: String,
    @get:StringRes public val titleRes: Int,
    public val tag: String,
    public val summary: String,
    @get:StringRes public val summaryRes: Int,
) {
    Display(
        "Display & Frame Rate",
        R.string.amphora_group_display_title,
        "DISPLAY",
        "Resolution, scaling, frame pacing, and performance HUD",
        R.string.amphora_group_display_summary,
    ),
    Direct3D(
        "Direct3D",
        R.string.amphora_group_d3d_title,
        "D3D",
        "DXVK (D3D8–11) and vkd3d-proton (D3D12)",
        R.string.amphora_group_d3d_summary,
    ),
    OpenGL(
        "OpenGL",
        R.string.amphora_group_gl_title,
        "GL",
        "Zink running on Turnip",
        R.string.amphora_group_gl_summary,
    ),
    Translation(
        "x86 Translation",
        R.string.amphora_group_fex_title,
        "FEX",
        "FEX: TSO, Multiblock JIT, and x87 precision",
        R.string.amphora_group_fex_summary,
    ),
    Windows(
        "Windows Environment",
        R.string.amphora_group_wine_title,
        "WINE",
        "AppID, Windows version, locale, DLL overrides, and escape hatches",
        R.string.amphora_group_wine_summary,
    ),
    AudioInput(
        "Audio & Input",
        R.string.amphora_group_io_title,
        "I/O",
        "Audio buffering and touch controls",
        R.string.amphora_group_io_summary,
    ),
    Storage(
        "Storage & Cache",
        R.string.amphora_group_storage_title,
        "STORAGE",
        "Shader cache, FEX code cache, and drive mappings",
        R.string.amphora_group_storage_summary,
    ),
    Debug(
        "Debug",
        R.string.amphora_group_debug_title,
        "DEBUG",
        "Logging and driver diagnostics",
        R.string.amphora_group_debug_summary,
    ),
}

/** Basic is shown, advanced is folded, developer needs developer mode (13 §1). */
public enum class SettingLevel(public val label: String, @get:StringRes public val labelRes: Int) {
    Basic("Basic", R.string.amphora_level_basic),
    Advanced("Advanced", R.string.amphora_level_advanced),
    Developer("Developer", R.string.amphora_level_developer),
}

public enum class SettingScope(
    public val global: Boolean,
    public val game: Boolean,
    public val label: String,
    @get:StringRes public val labelRes: Int,
) {
    Global(true, false, "Global", R.string.amphora_scope_global),
    Game(false, true, "Per-game", R.string.amphora_scope_game),
    Both(true, true, "Global / Per-game", R.string.amphora_scope_both),
}

public sealed interface SettingType {
    /** Null when [value] is acceptable, else a canonical English reason. */
    public fun validate(value: String): String?

    /** Null when [value] is acceptable, else a localized reason. */
    public fun validate(context: Context, value: String): String?

    public data class Choice(val options: List<ChoiceOption>) : SettingType {
        override fun validate(value: String): String? = when (options.firstOrNull { it.key == value }?.available) {
            null -> "Invalid option: $value"
            false -> "Option not available yet: $value"
            true -> null
        }

        override fun validate(context: Context, value: String): String? =
            when (options.firstOrNull { it.key == value }?.available) {
                null -> context.getString(R.string.amphora_val_invalid_option, value)
                false -> context.getString(R.string.amphora_val_unavailable_option, value)
                true -> null
            }

        public fun option(key: String): ChoiceOption? = options.firstOrNull { it.key == key }
    }

    public data object Toggle : SettingType {
        public const val ON: String = "on"
        public const val OFF: String = "off"

        override fun validate(value: String): String? = if (value == ON || value == OFF) null else "Must be on or off"

        override fun validate(context: Context, value: String): String? =
            if (value == ON || value == OFF) null else context.getString(R.string.amphora_val_toggle)
    }

    public class Text internal constructor(
        public val placeholder: String,
        @get:StringRes public val placeholderRes: Int,
        public val multiline: Boolean = false,
        private val check: (String) -> TextValidationError? = { null },
    ) : SettingType {
        override fun validate(value: String): String? = check(value)?.fallback

        override fun validate(context: Context, value: String): String? = check(value)?.let {
            context.getString(it.resId)
        }
    }
}

internal data class TextValidationError(@get:StringRes val resId: Int, val fallback: String)

public data class ChoiceOption(
    val key: String,
    val label: String,
    @get:StringRes val labelRes: Int? = null,
    val detail: String? = null,
    @get:StringRes val detailRes: Int? = null,
    /** False for options the SDK does not provide yet; shown, not selectable. */
    val available: Boolean = true,
) {
    public fun label(context: Context): String = labelRes?.let(context::getString) ?: label

    public fun detail(context: Context): String? = detailRes?.let(context::getString) ?: detail
}

/** The words that go with a setting: what it does, and why the default is the default. */
public data class SettingDoc(
    val title: String,
    @get:StringRes val titleRes: Int?,
    val summary: String,
    @get:StringRes val summaryRes: Int,
    val rationale: String,
    @get:StringRes val rationaleRes: Int,
    /** How to confirm it took effect (HUD, log line, …). */
    val verify: String? = null,
    @get:StringRes val verifyRes: Int? = null,
) {
    public fun title(context: Context): String = titleRes?.let(context::getString) ?: title

    public fun summary(context: Context): String = context.getString(summaryRes)

    public fun rationale(context: Context): String = context.getString(rationaleRes)

    public fun verify(context: Context): String? = verifyRes?.let(context::getString) ?: verify
}
