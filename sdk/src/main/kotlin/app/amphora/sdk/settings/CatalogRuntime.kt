package app.amphora.sdk.settings

import androidx.annotation.StringRes
import app.amphora.sdk.R
import app.amphora.sdk.engine.Component
import app.amphora.sdk.settings.SettingType.Toggle.OFF
import app.amphora.sdk.settings.SettingType.Toggle.ON

internal fun MutableList<SettingSpec>.addTranslationSettings() {
    val g = SettingGroup.Translation
    fun fexToggle(
        id: String,
        key: String,
        level: SettingLevel,
        default: String,
        scope: SettingScope,
        doc: SettingDoc,
    ) = SettingSpec(
        id = id,
        group = g,
        level = level,
        type = SettingType.Toggle,
        default = default,
        scope = scope,
        doc = doc,
        targets = listOf("FEX $key"),
        requires = Component.Fex,
        // Defaults live in runtime's share/fex-emu/Config.json so per-exe AppOverrides
        // (e.g. disabling X87ReducedPrecision for Inno Setup *.tmp / setup* installers)
        // are not clobbered by the higher-precedence environment layer.
        effect = { if (it != default) env("FEX_${key.uppercase()}", if (it == ON) "1" else "0") },
    )
    add(
        fexToggle(
            "fex.tso",
            "TSOEnabled",
            SettingLevel.Basic,
            ON,
            SettingScope.Both,
            SettingDoc(
                title = "x86 Memory Ordering (TSO)",
                titleRes = R.string.amphora_set_fex_tso_title,
                summary = "Emulate x86 Total Store Order memory semantics on ARM.",
                summaryRes = R.string.amphora_set_fex_tso_summary,
                rationale =
                "Matches Valve's default. Disabling improves speed but can cause random crashes or data " +
                    "races in multithreaded games; disable only for games verified safe.",
                rationaleRes = R.string.amphora_set_fex_tso_rationale,
            ),
        ),
    )
    add(
        fexToggle(
            "fex.multiblock",
            "Multiblock",
            SettingLevel.Basic,
            ON,
            SettingScope.Both,
            SettingDoc(
                title = "Multiblock JIT",
                titleRes = R.string.amphora_set_fex_mb_title,
                summary = "Translate larger x86 code blocks in a single JIT pass.",
                summaryRes = R.string.amphora_set_fex_mb_summary,
                rationale =
                "Matches Valve's default for higher throughput; disable per game if it causes stutters " +
                    "or glitches.",
                rationaleRes = R.string.amphora_set_fex_mb_rationale,
            ),
        ),
    )
    add(
        fexToggle(
            "fex.x87ReducedPrecision",
            "X87ReducedPrecision",
            SettingLevel.Advanced,
            ON,
            SettingScope.Game,
            SettingDoc(
                title = "x87 Reduced Precision",
                titleRes = R.string.amphora_set_fex_x87_title,
                summary = "Evaluate 80-bit x87 floating-point operations in 64-bit precision.",
                summaryRes = R.string.amphora_set_fex_x87_summary,
                rationale =
                "Matches Valve's default and is significantly faster. Installers (setup* / unins* / " +
                    "Inno *.tmp) automatically disable it via FEX AppOverrides; disable manually per game " +
                    "for apps needing exact 80-bit x87.",
                rationaleRes = R.string.amphora_set_fex_x87_rationale,
            ),
        ),
    )
    for ((key, default) in listOf(
        "VectorTSOEnabled" to OFF,
        "MemcpySetTSOEnabled" to OFF,
        "HalfBarrierTSOEnabled" to ON,
    )) {
        add(
            fexToggle(
                "fex.${key.replaceFirstChar { it.lowercase() }}",
                key,
                SettingLevel.Developer,
                default,
                SettingScope.Game,
                SettingDoc(
                    title = key,
                    titleRes = null,
                    summary = "Fine-grained TSO toggle for diagnostics only.",
                    summaryRes = R.string.amphora_set_fex_tso_sub_summary,
                    rationale = "Matches Valve's global default.",
                    rationaleRes = R.string.amphora_set_fex_tso_sub_rationale,
                ),
            ),
        )
    }
}

internal fun MutableList<SettingSpec>.addWindowsSettings() {
    val g = SettingGroup.Windows
    add(
        SettingSpec(
            id = SettingsCatalog.STEAM_APP_ID,
            group = g,
            level = SettingLevel.Basic,
            type =
            SettingType.Text(
                placeholder = "Auto (steam_appid.txt)",
                placeholderRes = R.string.amphora_set_appid_placeholder,
                check = { v ->
                    val positiveId = v.all(Char::isDigit) && v.length <= 10 && (v.toLongOrNull() ?: 0L) > 0L
                    if (v.isEmpty() || v == "none" || positiveId) {
                        null
                    } else {
                        TextValidationError(R.string.amphora_val_steam_appid, "Enter a positive integer, or none")
                    }
                },
            ),
            default = "",
            scope = SettingScope.Game,
            doc =
            SettingDoc(
                title = "Game Identity (Steam AppID)",
                titleRes = R.string.amphora_set_appid_title,
                summary =
                "Identifies the game for Wine, DXVK, and vkd3d-proton. Leave empty for auto-detection, " +
                    "or enter \"none\" to unset.",
                summaryRes = R.string.amphora_set_appid_summary,
                rationale =
                "Enables SteamGameId-keyed workarounds in Wine/DXVK/vkd3d-proton and Amphora's built-in " +
                    "per-game fixes. Automatically detected when steam_appid.txt exists in the game folder.",
                rationaleRes = R.string.amphora_set_appid_rationale,
                verify = "SteamGameId in the Effective Config panel.",
                verifyRes = R.string.amphora_set_appid_verify,
            ),
            targets = listOf("SteamGameId", "SteamAppId"),
            effect = { steamAppId = it },
        ),
    )
    add(
        SettingSpec(
            id = "wine.windowsVersion",
            group = g,
            level = SettingLevel.Advanced,
            type =
            SettingType.Choice(
                listOf(
                    ChoiceOption("win10", "Windows 10"),
                    ChoiceOption("win7", "Windows 7"),
                    ChoiceOption("winxp", "Windows XP"),
                ),
            ),
            default = "win10",
            scope = SettingScope.Game,
            doc =
            SettingDoc(
                title = "Windows Version",
                titleRes = R.string.amphora_set_winver_title,
                summary = "Windows version reported to the program.",
                summaryRes = R.string.amphora_set_winver_summary,
                rationale = "Matches Proton's default; older titles occasionally require XP or 7.",
                rationaleRes = R.string.amphora_set_winver_rationale,
            ),
            targets = listOf("Prefix registry"),
            targetRes = listOf(R.string.amphora_target_prefix_reg),
            planned = "Write prefix registry before launch",
            plannedRes = R.string.amphora_planned_winver,
        ),
    )
    add(
        SettingSpec(
            id = "wine.locale",
            group = g,
            level = SettingLevel.Basic,
            type =
            SettingType.Choice(
                listOf(
                    ChoiceOption("auto", "Auto", R.string.amphora_opt_auto),
                    ChoiceOption("ja_JP", "Japanese", R.string.amphora_opt_locale_ja),
                    ChoiceOption("zh_CN", "Simplified Chinese", R.string.amphora_opt_locale_zh_cn),
                    ChoiceOption("zh_TW", "Traditional Chinese", R.string.amphora_opt_locale_zh_tw),
                    ChoiceOption("en_US", "English", R.string.amphora_opt_locale_en),
                ),
            ),
            default = "auto",
            scope = SettingScope.Both,
            doc =
            SettingDoc(
                title = "Windows Locale",
                titleRes = R.string.amphora_set_locale_title,
                summary = "Sets the ANSI codepage and font fallback for legacy Windows games.",
                summaryRes = R.string.amphora_set_locale_summary,
                rationale =
                "Fixes garbled text (mojibake) in older Japanese and Chinese games. Auto follows the " +
                    "system language and falls back to English. Wine's ntdll derives the codepage and " +
                    "region from LC_ALL and updates registry font links automatically.",
                rationaleRes = R.string.amphora_set_locale_rationale,
            ),
            targets = listOf("LC_ALL", "LANG"),
            effect = {
                val locale = if (it == "auto") systemLocale() else it
                env("LC_ALL", "$locale.UTF-8")
                env("LANG", "$locale.UTF-8")
            },
        ),
    )
    add(
        SettingSpec(
            id = "wine.components",
            group = g,
            level = SettingLevel.Advanced,
            type =
            SettingType.Choice(
                listOf(ChoiceOption("builtin", "All built-in", R.string.amphora_opt_comp_builtin)),
            ),
            default = "builtin",
            scope = SettingScope.Game,
            doc =
            SettingDoc(
                title = "Windows Components",
                titleRes = R.string.amphora_set_comp_title,
                summary =
                "Choose built-in vs. native libraries for D3D helpers, DirectSound, DirectMusic, " +
                    "DirectShow, DirectPlay, XAudio, DirectInput 8, and VC++ 2010.",
                summaryRes = R.string.amphora_set_comp_summary,
                rationale =
                "Under evaluation. Matches Proton by defaulting to Wine's built-in implementations; " +
                    "native runtimes can be installed by game installers.",
                rationaleRes = R.string.amphora_set_comp_rationale,
            ),
            targets = listOf("Native DLLs in prefix", "DllOverrides"),
            targetRes = listOf(R.string.amphora_target_prefix_dlls, null),
            planned = "M3: per-component verification",
            plannedRes = R.string.amphora_planned_comp,
        ),
    )
    add(
        SettingSpec(
            id = "wine.sync",
            group = g,
            level = SettingLevel.Advanced,
            type =
            SettingType.Choice(
                listOf(
                    ChoiceOption("auto", "Auto", R.string.amphora_opt_auto),
                    ChoiceOption("wineserver", "wineserver"),
                ),
            ),
            default = "auto",
            scope = SettingScope.Both,
            doc =
            SettingDoc(
                title = "Sync Primitive",
                titleRes = R.string.amphora_set_sync_title,
                summary = "Backend implementing Windows thread synchronization primitives.",
                summaryRes = R.string.amphora_set_sync_summary,
                rationale =
                "Auto enables Android fsync (native Proton 11 fsync + memfd_create + lock-free bitmap " +
                    "multi-wait table bypassing seccomp-blocked futex_waitv, with zero cross-process " +
                    "mutexes or eventfd overhead). Switch to wineserver to fall back to server-side sync " +
                    "when diagnosing synchronization bugs.",
                rationaleRes = R.string.amphora_set_sync_rationale,
            ),
            targets = listOf("WINEFSYNC", "PROTON_NO_FSYNC"),
            effect = {
                if (it == "wineserver") {
                    env("WINEFSYNC", "0")
                    env("PROTON_NO_FSYNC", "1")
                } else {
                    env("WINEFSYNC", "1")
                }
            },
        ),
    )
    add(
        SettingSpec(
            id = "wine.largeAddressAware",
            group = g,
            level = SettingLevel.Advanced,
            type =
            SettingType.Choice(
                listOf(
                    ChoiceOption("auto", "Auto", R.string.amphora_opt_auto),
                    ChoiceOption("force", "Force on", R.string.amphora_opt_force_on),
                ),
            ),
            default = "auto",
            scope = SettingScope.Game,
            doc =
            SettingDoc(
                title = "Large Address Aware",
                titleRes = R.string.amphora_set_laa_title,
                summary = "Allow 32-bit executables to access a 4 GB address space.",
                summaryRes = R.string.amphora_set_laa_summary,
                rationale =
                "Force on only for 32-bit games that crash from running out of address space " +
                    "(Proton's forcelgadd).",
                rationaleRes = R.string.amphora_set_laa_rationale,
            ),
            targets = listOf("WINE_LARGE_ADDRESS_AWARE"),
            effect = { if (it == "force") env("WINE_LARGE_ADDRESS_AWARE", "1") },
        ),
    )
    for (heap in listOf(
        HeapToggle(
            id = "wine.heapDelayFree",
            title = "Heap: Delay Free",
            titleRes = R.string.amphora_set_heap_delay_title,
            rationale = "Enable only for games with memory-management bugs (Proton's heapdelayfree).",
            rationaleRes = R.string.amphora_set_heap_delay_rationale,
            variable = "WINE_HEAP_DELAY_FREE",
        ),
        HeapToggle(
            id = "wine.heapZeroMemory",
            title = "Heap: Zero Memory",
            titleRes = R.string.amphora_set_heap_zero_title,
            rationale = "Enable only for games with memory-management bugs (Proton's heapzeromemory).",
            rationaleRes = R.string.amphora_set_heap_zero_rationale,
            variable = "WINE_HEAP_ZERO_MEMORY",
        ),
        HeapToggle(
            id = "wine.heapTopDown",
            title = "Heap: Top-Down",
            titleRes = R.string.amphora_set_heap_top_title,
            rationale = "Enable only for games with memory-management bugs (Proton's heaptopdown).",
            rationaleRes = R.string.amphora_set_heap_top_rationale,
            variable = "WINE_HEAP_TOP_DOWN",
        ),
    )) {
        add(
            SettingSpec(
                id = heap.id,
                group = g,
                level = SettingLevel.Advanced,
                type = SettingType.Toggle,
                default = OFF,
                scope = SettingScope.Game,
                doc =
                SettingDoc(
                    title = heap.title,
                    titleRes = heap.titleRes,
                    summary = "Heap debugging toggle.",
                    summaryRes = R.string.amphora_set_heap_summary,
                    rationale = heap.rationale,
                    rationaleRes = heap.rationaleRes,
                ),
                targets = listOf(heap.variable),
                effect = { if (it == ON) env(heap.variable, "1") },
            ),
        )
    }
    add(
        SettingSpec(
            id = "wine.hideD3d11",
            group = g,
            level = SettingLevel.Advanced,
            type = SettingType.Toggle,
            default = OFF,
            scope = SettingScope.Game,
            doc =
            SettingDoc(
                title = "Hide D3D11",
                titleRes = R.string.amphora_set_hided3d11_title,
                summary = "Hide D3D11 so the game falls back to D3D9 / D3D10.",
                summaryRes = R.string.amphora_set_hided3d11_summary,
                rationale = "Matches Proton's nod3d11 workaround.",
                rationaleRes = R.string.amphora_set_hided3d11_rationale,
            ),
            targets = listOf("DLL override: d3d11="),
            targetRes = listOf(R.string.amphora_target_dll_hided3d11),
            effect = { if (it == ON) dll("d3d11", "") },
        ),
    )
    add(
        SettingSpec(
            id = "wine.hideD3d10",
            group = g,
            level = SettingLevel.Advanced,
            type = SettingType.Toggle,
            default = OFF,
            scope = SettingScope.Game,
            doc =
            SettingDoc(
                title = "Hide D3D10",
                titleRes = R.string.amphora_set_hided3d10_title,
                summary = "Hide D3D10 from the game.",
                summaryRes = R.string.amphora_set_hided3d10_summary,
                rationale = "Matches Proton's nod3d10 workaround.",
                rationaleRes = R.string.amphora_set_hided3d10_rationale,
            ),
            targets = listOf("DLL overrides: d3d10=, d3d10_1=, d3d10core="),
            targetRes = listOf(R.string.amphora_target_dll_hided3d10),
            effect = { if (it == ON) listOf("d3d10", "d3d10_1", "d3d10core").forEach { dll(it, "") } },
        ),
    )
    add(
        SettingSpec(
            id = SettingsCatalog.DLL_OVERRIDES,
            group = g,
            level = SettingLevel.Advanced,
            type =
            SettingType.Text(
                placeholder = "e.g. d3dx9_43=n,b;xinput1_3=b",
                placeholderRes = R.string.amphora_set_dll_placeholder,
                check = ::checkDllOverrides,
            ),
            default = "",
            scope = SettingScope.Game,
            doc =
            SettingDoc(
                title = "DLL Overrides",
                titleRes = R.string.amphora_set_dll_title,
                summary =
                "Extra WINEDLLOVERRIDES entries merged with recipe overrides; matching entries here " +
                    "take precedence.",
                summaryRes = R.string.amphora_set_dll_summary,
                rationale = "Escape hatch; customized entries are highlighted in Effective Config.",
                rationaleRes = R.string.amphora_set_dll_rationale,
            ),
            targets = listOf("WINEDLLOVERRIDES"),
            effect = { parseDllOverrides(it).forEach { (name, mode) -> dll(name, mode) } },
        ),
    )
    add(
        SettingSpec(
            id = SettingsCatalog.ARGS,
            group = g,
            level = SettingLevel.Advanced,
            type =
            SettingType.Text(
                placeholder = "e.g. -windowed -dx11",
                placeholderRes = R.string.amphora_set_args_placeholder,
                check = { v ->
                    if (splitArgs(v) != null) {
                        null
                    } else {
                        TextValidationError(R.string.amphora_val_unbalanced_quotes, "Unbalanced quotes")
                    }
                },
            ),
            default = "",
            scope = SettingScope.Game,
            doc =
            SettingDoc(
                title = "Launch Arguments",
                titleRes = R.string.amphora_set_args_title,
                summary = "Command-line arguments appended after the executable; quoting supported.",
                summaryRes = R.string.amphora_set_args_summary,
                rationale = "Escape hatch.",
                rationaleRes = R.string.amphora_set_args_rationale,
            ),
            targets = listOf("Command line"),
            targetRes = listOf(R.string.amphora_target_cmdline),
            effect = { args += splitArgs(it).orEmpty() },
        ),
    )
    add(
        SettingSpec(
            id = SettingsCatalog.ENV,
            group = g,
            level = SettingLevel.Advanced,
            type =
            SettingType.Text(
                placeholder = "One NAME=value per line",
                placeholderRes = R.string.amphora_set_env_placeholder,
                multiline = true,
                check = ::checkEnv,
            ),
            default = "",
            scope = SettingScope.Game,
            doc =
            SettingDoc(
                title = "Environment Variables",
                titleRes = R.string.amphora_set_env_title,
                summary = "Additional environment variables passed to the session.",
                summaryRes = R.string.amphora_set_env_summary,
                rationale =
                "Escape hatch. Engine-owned variables cannot be overridden—rejected entries are flagged " +
                    "in Effective Config; use dedicated settings instead.",
                rationaleRes = R.string.amphora_set_env_rationale,
            ),
            targets = listOf("Environment"),
            targetRes = listOf(R.string.amphora_target_env),
            effect = { userEnv += parseEnv(it) },
        ),
    )
}

private data class HeapToggle(
    val id: String,
    val title: String,
    @get:StringRes val titleRes: Int,
    val rationale: String,
    @get:StringRes val rationaleRes: Int,
    val variable: String,
)

private fun systemLocale(): String {
    val locale = java.util.Locale.getDefault()
    return when {
        locale.language == "ja" -> "ja_JP"
        locale.language == "zh" && (locale.script == "Hant" || locale.country in setOf("TW", "HK", "MO")) -> "zh_TW"
        locale.language == "zh" -> "zh_CN"
        else -> "en_US"
    }
}
