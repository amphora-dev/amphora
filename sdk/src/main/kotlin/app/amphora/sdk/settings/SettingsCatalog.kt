package app.amphora.sdk.settings

/**
 * Every graphics and compatibility setting (doc 13), in display order. The
 * catalog is the single source of truth: defaults, docs and the launch
 * mapping are all here, split by domain across `Catalog*.kt`.
 */
public object SettingsCatalog {
    public val all: List<SettingSpec> by lazy { build() }

    private val byId: Map<String, SettingSpec> by lazy { all.associateBy { it.id } }

    public operator fun get(id: String): SettingSpec? = byId[id]

    public fun group(group: SettingGroup): List<SettingSpec> = all.filter { it.group == group }

    // Ids the SDK reads directly.
    public const val RESOLUTION: String = "display.resolution"
    public const val RESOLUTION_CUSTOM: String = "display.resolution.custom"
    public const val SCALE: String = "display.scale"
    public const val HUD: String = "display.hud"
    public const val DPI: String = "display.dpi"
    public const val STEAM_APP_ID: String = "wine.steamAppId"
    public const val WINDOWS_VERSION: String = "wine.windowsVersion"
    public const val ARGS: String = "wine.args"
    public const val ENV: String = "wine.env"
    public const val DLL_OVERRIDES: String = "wine.dllOverrides"
    public const val AUDIO_BUFFER: String = "audio.buffer"
    public const val TOUCH_MODE: String = "input.touch"
    public const val SHADER_CLOUD: String = "cache.shaderCloud"
    public const val WINE_LOG: String = "debug.wineLog"
    public const val WINE_LOG_CUSTOM: String = "debug.wineLog.custom"

    private fun build(): List<SettingSpec> = buildList {
        addDisplaySettings()
        addDirect3dSettings()
        addOpenGlSettings()
        addTranslationSettings()
        addWindowsSettings()
        addAudioInputSettings()
        addStorageSettings()
        addDebugSettings()
    }.also { specs -> check(specs.map { it.id }.toSet().size == specs.size) { "duplicate setting id" } }
}
