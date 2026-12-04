package app.amphora.sdk.settings

import app.amphora.sdk.R

internal fun MutableList<SettingSpec>.addDisplaySettings() {
    val g = SettingGroup.Display
    add(
        SettingSpec(
            id = "display.frameRate",
            group = g,
            level = SettingLevel.Basic,
            type =
            SettingType.Choice(
                listOf(
                    ChoiceOption("screen", "Follow display", R.string.amphora_opt_fps_screen),
                    ChoiceOption("game", "Follow game", R.string.amphora_opt_fps_game),
                    ChoiceOption("unlimited", "Unlimited", R.string.amphora_opt_fps_unlimited),
                    ChoiceOption("30", "30"),
                    ChoiceOption("45", "45"),
                    ChoiceOption("60", "60"),
                    ChoiceOption("90", "90"),
                    ChoiceOption("120", "120"),
                ),
            ),
            default = "screen",
            scope = SettingScope.Both,
            doc =
            SettingDoc(
                title = "Frame Rate",
                titleRes = R.string.amphora_set_fps_title,
                summary = "Maximum frame rate rendered by the game.",
                summaryRes = R.string.amphora_set_fps_summary,
                rationale =
                "SurfaceFlinger latches complete frames only, so tearing never occurs regardless of VSync. " +
                    "Following the display avoids rendering unseen frames—saving power, reducing heat, and " +
                    "keeping frame pacing steady. \"Unlimited\" is intended for benchmarking only; excess " +
                    "frames are dropped.",
                rationaleRes = R.string.amphora_set_fps_rationale,
                verify = "FPS readout on the performance HUD.",
                verifyRes = R.string.amphora_set_fps_verify,
            ),
            targets =
            listOf(
                "WINE_ANDROID_FRAME_RATE (swapchain present mode & pacing)",
                "DXVK_FRAME_RATE",
                "Per-layer setFrameRate",
            ),
            targetRes = listOf(R.string.amphora_target_fps_swapchain, null, R.string.amphora_target_fps_layer),
            effect = {
                frameRate = it
                // The driver's swapchain: every frame shown, only the newest, or spaced by the limit;
                // "game" leaves it to the present mode the program asks for.
                env("WINE_ANDROID_FRAME_RATE", it)
                // DXVK's and vkd3d-proton's own limiter, so they do not render frames held back by swapchain.
                if (it.toIntOrNull() != null) env("DXVK_FRAME_RATE", it)
            },
        ),
    )
    add(
        SettingSpec(
            id = SettingsCatalog.RESOLUTION,
            group = g,
            level = SettingLevel.Basic,
            type =
            SettingType.Choice(
                listOf(
                    ChoiceOption("1280x720", "1280 × 720"),
                    ChoiceOption("1600x900", "1600 × 900"),
                    ChoiceOption("1920x1080", "1920 × 1080"),
                    ChoiceOption(
                        key = "screen",
                        label = "Match display aspect",
                        labelRes = R.string.amphora_opt_res_screen,
                        detail = "720p height, width matched to display aspect ratio",
                        detailRes = R.string.amphora_opt_res_screen_detail,
                    ),
                    ChoiceOption("custom", "Custom", R.string.amphora_opt_custom),
                ),
            ),
            default = "1280x720",
            scope = SettingScope.Both,
            doc =
            SettingDoc(
                title = "Game Resolution",
                titleRes = R.string.amphora_set_res_title,
                summary = "Size of the Wine virtual desktop and maximum resolution exposed to games.",
                summaryRes = R.string.amphora_set_res_summary,
                rationale =
                "Performance varies widely across Adreno 7xx and 8xx devices, making 720p a reliable baseline. " +
                    "Upscaling is handled by the host compositor at zero GPU cost to the game. " +
                    "Raise per game on devices with extra headroom.",
                rationaleRes = R.string.amphora_set_res_rationale,
                verify = "In-game resolution list; session menu shows the desktop dimensions.",
                verifyRes = R.string.amphora_set_res_verify,
            ),
            targets = listOf("Wine desktop dimensions (display mode list)"),
            targetRes = listOf(R.string.amphora_target_wine_desktop_modes),
            effect = { resolution = it },
        ),
    )
    add(
        SettingSpec(
            id = SettingsCatalog.RESOLUTION_CUSTOM,
            group = g,
            level = SettingLevel.Basic,
            type =
            SettingType.Text(
                placeholder = "WxH, e.g. 1280x800",
                placeholderRes = R.string.amphora_set_res_custom_placeholder,
                check = ::checkResolution,
            ),
            default = "",
            scope = SettingScope.Both,
            doc =
            SettingDoc(
                title = "Custom Resolution",
                titleRes = R.string.amphora_set_res_custom_title,
                summary = "Used when Game Resolution is set to Custom, in WxH format.",
                summaryRes = R.string.amphora_set_res_custom_summary,
                rationale =
                "Width must be 640–3840 and a multiple of 8 (to avoid driver alignment issues); height 360–2160.",
                rationaleRes = R.string.amphora_set_res_custom_rationale,
            ),
            targets = listOf("Wine desktop dimensions"),
            targetRes = listOf(R.string.amphora_target_wine_desktop),
            visibleWhen = SettingsCatalog.RESOLUTION to "custom",
            effect = { customResolution = it },
        ),
    )
    add(
        SettingSpec(
            id = SettingsCatalog.SCALE,
            group = g,
            level = SettingLevel.Basic,
            type =
            SettingType.Choice(
                listOf(
                    ChoiceOption("fit", "Fit (letterbox)", R.string.amphora_opt_scale_fit),
                    ChoiceOption("stretch", "Stretch", R.string.amphora_opt_scale_stretch),
                    ChoiceOption("integer", "Integer", R.string.amphora_opt_scale_integer),
                ),
            ),
            default = "fit",
            scope = SettingScope.Both,
            doc =
            SettingDoc(
                title = "Scaling",
                titleRes = R.string.amphora_set_scale_title,
                summary = "How the game image is fitted to the display.",
                summaryRes = R.string.amphora_set_scale_summary,
                rationale =
                "Fit preserves aspect ratio without distortion. Integer scaling keeps pixel-art games razor " +
                    "sharp with wider borders. Stretch fills the screen but distorts proportions.",
                rationaleRes = R.string.amphora_set_scale_rationale,
            ),
            targets = listOf("Host surface geometry"),
            targetRes = listOf(R.string.amphora_target_host_geometry),
            effect = { scale = it },
        ),
    )
    add(
        SettingSpec(
            id = SettingsCatalog.HUD,
            group = g,
            level = SettingLevel.Basic,
            type =
            SettingType.Choice(
                listOf(
                    ChoiceOption("off", "Off", R.string.amphora_opt_off),
                    ChoiceOption("mini", "Mini", R.string.amphora_opt_hud_mini),
                    ChoiceOption("fps", "Bar", R.string.amphora_opt_hud_fps),
                    ChoiceOption("detail", "Detailed", R.string.amphora_opt_hud_detail),
                ),
            ),
            default = "off",
            scope = SettingScope.Both,
            doc =
            SettingDoc(
                title = "Performance HUD",
                titleRes = R.string.amphora_set_hud_title,
                summary = "Show frame rate or detailed telemetry overlaid on the game.",
                summaryRes = R.string.amphora_set_hud_summary,
                rationale =
                "Off by default to keep the screen unobstructed. \"FPS\" shows a compact telemetry bar (host " +
                    "frame rate on desktop windows plus battery, power, and thermals) and enables DXVK's FPS " +
                    "counter on D3D9–11. \"Detailed\" expands to a frametime graph, Wine memory, and full DXVK HUD.",
                rationaleRes = R.string.amphora_set_hud_rationale,
            ),
            targets = listOf("Host HUD overlay", "DXVK_HUD"),
            targetRes = listOf(R.string.amphora_target_host_hud, null),
            effect = {
                hud = it
                if (hasDxvk) {
                    when (it) {
                        "fps" -> env("DXVK_HUD", "fps")
                        "detail" -> env("DXVK_HUD", "fps,frametimes,devinfo,memory")
                    }
                }
            },
        ),
    )
    add(
        SettingSpec(
            id = SettingsCatalog.DPI,
            group = g,
            level = SettingLevel.Advanced,
            type =
            SettingType.Choice(
                listOf(
                    ChoiceOption("96", "100%"),
                    ChoiceOption("120", "125%"),
                    ChoiceOption("144", "150%"),
                ),
            ),
            default = "96",
            scope = SettingScope.Both,
            doc =
            SettingDoc(
                title = "Windows Scaling (DPI)",
                titleRes = R.string.amphora_set_dpi_title,
                summary = "Logical screen DPI reported to Windows programs.",
                summaryRes = R.string.amphora_set_dpi_summary,
                rationale =
                "Most games ignore DPI, and values other than 96 break layouts in many older apps. " +
                    "Let host scaling handle full-screen magnification.",
                rationaleRes = R.string.amphora_set_dpi_rationale,
                verify = "Registry value LogPixels under HKCU\\Control Panel\\Desktop.",
                verifyRes = R.string.amphora_set_dpi_verify,
            ),
            targets = listOf("Registry LogPixels (written by driver)"),
            targetRes = listOf(R.string.amphora_target_logpixels),
            effect = { dpi = it.toInt() },
        ),
    )
}
