package app.amphora.sdk.settings

import androidx.annotation.StringRes
import app.amphora.sdk.R
import app.amphora.sdk.engine.Component
import app.amphora.sdk.settings.SettingType.Toggle.OFF
import app.amphora.sdk.settings.SettingType.Toggle.ON

/**
 * Every graphics and compatibility setting (doc 13), in display order. The
 * catalog is the single source of truth: defaults, docs and the launch
 * mapping are all here.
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
    public const val ARGS: String = "wine.args"
    public const val ENV: String = "wine.env"
    public const val DLL_OVERRIDES: String = "wine.dllOverrides"
    public const val AUDIO_BUFFER: String = "audio.buffer"
    public const val TOUCH_MODE: String = "input.touch"
    public const val WINE_LOG: String = "debug.wineLog"
    public const val WINE_LOG_CUSTOM: String = "debug.wineLog.custom"

    private fun build(): List<SettingSpec> = buildList {
        display()
        direct3d()
        opengl()
        translation()
        windows()
        audioInput()
        storage()
        debug()
    }.also { specs -> check(specs.map { it.id }.toSet().size == specs.size) { "duplicate setting id" } }

    private fun MutableList<SettingSpec>.display() {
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
                id = RESOLUTION,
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
                id = RESOLUTION_CUSTOM,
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
                visibleWhen = RESOLUTION to "custom",
                effect = { customResolution = it },
            ),
        )
        add(
            SettingSpec(
                id = SCALE,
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
                id = HUD,
                group = g,
                level = SettingLevel.Basic,
                type =
                SettingType.Choice(
                    listOf(
                        ChoiceOption("off", "Off", R.string.amphora_opt_off),
                        ChoiceOption("fps", "FPS", R.string.amphora_opt_hud_fps),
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
                    "Off by default to keep the screen unobstructed. \"FPS\" counts actual presented frames on the " +
                        "host across all graphics APIs. \"Detailed\" adds resolution, scaling, memory, and thermals, " +
                        "plus DXVK HUD for D3D9–11.",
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
                id = DPI,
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

    private fun MutableList<SettingSpec>.direct3d() {
        val g = SettingGroup.Direct3D
        add(
            SettingSpec(
                id = "d3d.d3d11",
                group = g,
                level = SettingLevel.Basic,
                type =
                SettingType.Choice(
                    listOf(
                        ChoiceOption("dxvk", "DXVK"),
                        ChoiceOption(
                            key = "wined3d",
                            label = "WineD3D",
                            detail = "Requires OpenGL (Zink), not built yet",
                            detailRes = R.string.amphora_opt_wined3d_detail,
                            available = false,
                        ),
                    ),
                ),
                default = "dxvk",
                scope = SettingScope.Both,
                doc =
                SettingDoc(
                    title = "D3D9 / 10 / 11 Backend",
                    titleRes = R.string.amphora_set_d3d11_title,
                    summary = "How Direct3D 9–11 calls are translated to Vulkan.",
                    summaryRes = R.string.amphora_set_d3d11_summary,
                    rationale =
                    "Proton's default and fastest path on Vulkan. WineD3D goes through two translation layers " +
                        "(OpenGL → Zink) and is kept only as a per-game fallback.",
                    rationaleRes = R.string.amphora_set_d3d11_rationale,
                    verify = "DXVK HUD or the DXVK version line in session logs.",
                    verifyRes = R.string.amphora_set_d3d11_verify,
                ),
                targets = listOf("DLL overrides: d3d9, d3d10core, d3d11, dxgi"),
                targetRes = listOf(R.string.amphora_target_dll_d3d11),
                requires = Component.Dxvk,
                effect = {
                    if (it == "wined3d") listOf("d3d9", "d3d10core", "d3d11", "dxgi").forEach { name -> dll(name, "b") }
                },
            ),
        )
        add(
            SettingSpec(
                id = "d3d.d3d8",
                group = g,
                level = SettingLevel.Basic,
                type =
                SettingType.Choice(
                    listOf(
                        ChoiceOption("dxvk", "DXVK"),
                        ChoiceOption(
                            key = "wined3d",
                            label = "WineD3D",
                            detail = "Requires OpenGL (Zink), not built yet",
                            detailRes = R.string.amphora_opt_wined3d_detail,
                            available = false,
                        ),
                    ),
                ),
                default = "dxvk",
                scope = SettingScope.Both,
                doc =
                SettingDoc(
                    title = "D3D8 Backend",
                    titleRes = R.string.amphora_set_d3d8_title,
                    summary = "Implementation used for Direct3D 8.",
                    summaryRes = R.string.amphora_set_d3d8_summary,
                    rationale =
                    "Under evaluation. Proton defaults D3D8 to WineD3D, but here WineD3D adds a Zink layer while " +
                        "DXVK's native D3D8 path already passes our test suite.",
                    rationaleRes = R.string.amphora_set_d3d8_rationale,
                ),
                targets = listOf("DLL override: d3d8"),
                targetRes = listOf(R.string.amphora_target_dll_d3d8),
                requires = Component.Dxvk,
                effect = { if (it == "wined3d") dll("d3d8", "b") },
            ),
        )
        add(
            SettingSpec(
                id = "d3d.ddraw",
                group = g,
                level = SettingLevel.Advanced,
                type =
                SettingType.Choice(
                    listOf(
                        ChoiceOption(
                            "builtin",
                            "Wine Built-in",
                            R.string.amphora_opt_ddraw_builtin,
                            detail = "WineD3D → Zink",
                        ),
                        ChoiceOption(
                            key = "d7vk",
                            label = "d7vk",
                            detail = "Direct to Vulkan, 32-bit only",
                            detailRes = R.string.amphora_opt_ddraw_d7vk_detail,
                            available = false,
                        ),
                        ChoiceOption(
                            key = "dxwrapper",
                            label = "DxWrapper",
                            detail = "Translates to D3D9 → DXVK, 32-bit only",
                            detailRes = R.string.amphora_opt_ddraw_dxwrapper_detail,
                            available = false,
                        ),
                        ChoiceOption(
                            key = "cncddraw",
                            label = "cnc-ddraw",
                            detail = "Classic 2D games, 32-bit only",
                            detailRes = R.string.amphora_opt_ddraw_cnc_detail,
                            available = false,
                        ),
                    ),
                ),
                default = "builtin",
                scope = SettingScope.Game,
                doc =
                SettingDoc(
                    title = "DirectDraw / D3D1–7 Backend",
                    titleRes = R.string.amphora_set_ddraw_title,
                    summary = "Implementation used for legacy DirectX 1–7 titles.",
                    summaryRes = R.string.amphora_set_ddraw_summary,
                    rationale =
                    "Under evaluation (M3). Proton uses Wine's built-in implementation; we will benchmark " +
                        "built-in vs. d7vk before finalizing options.",
                    rationaleRes = R.string.amphora_set_ddraw_rationale,
                ),
                targets = listOf("ddraw.dll symlink & DLL override"),
                targetRes = listOf(R.string.amphora_target_ddraw),
                planned = "M3: finalized after graphics matrix testing",
                plannedRes = R.string.amphora_planned_ddraw,
            ),
        )
        add(
            SettingSpec(
                id = "d3d.anisotropy",
                group = g,
                level = SettingLevel.Basic,
                type =
                SettingType.Choice(
                    listOf(
                        ChoiceOption("app", "Application-controlled", R.string.amphora_opt_aniso_app),
                        ChoiceOption("2", "2×"),
                        ChoiceOption("4", "4×"),
                        ChoiceOption("8", "8×"),
                        ChoiceOption("16", "16×"),
                    ),
                ),
                default = "app",
                scope = SettingScope.Both,
                doc =
                SettingDoc(
                    title = "Anisotropic Filtering",
                    titleRes = R.string.amphora_set_aniso_title,
                    summary = "Force a minimum anisotropic texture filtering level.",
                    summaryRes = R.string.amphora_set_aniso_summary,
                    rationale =
                    "Forcing high anisotropy increases memory bandwidth usage on mobile GPUs; " +
                        "enable per game when needed.",
                    rationaleRes = R.string.amphora_set_aniso_rationale,
                ),
                targets = listOf("dxvk.conf: d3d9.samplerAnisotropy, d3d11.samplerAnisotropy"),
                targetRes = listOf(R.string.amphora_target_dxvk_aniso),
                requires = Component.Dxvk,
                effect = {
                    if (it != "app") {
                        dxvk("d3d9.samplerAnisotropy", it)
                        dxvk("d3d11.samplerAnisotropy", it)
                    }
                },
            ),
        )
        add(
            SettingSpec(
                id = "d3d.maxFrameLatency",
                group = g,
                level = SettingLevel.Advanced,
                type =
                SettingType.Choice(
                    listOf(
                        ChoiceOption("auto", "Auto", R.string.amphora_opt_auto),
                        ChoiceOption("1", "1"),
                        ChoiceOption("2", "2"),
                        ChoiceOption("3", "3"),
                    ),
                ),
                default = "auto",
                scope = SettingScope.Game,
                doc =
                SettingDoc(
                    title = "Max Frame Latency",
                    titleRes = R.string.amphora_set_mfl_title,
                    summary = "Maximum number of frames the CPU may queue ahead of the GPU.",
                    summaryRes = R.string.amphora_set_mfl_summary,
                    rationale =
                    "Managed automatically by DXVK based on the swapchain. Setting 1 lowers input latency " +
                        "but may introduce frame drops.",
                    rationaleRes = R.string.amphora_set_mfl_rationale,
                ),
                targets = listOf("dxvk.conf: dxgi.maxFrameLatency, d3d9.maxFrameLatency"),
                targetRes = listOf(R.string.amphora_target_dxvk_mfl),
                requires = Component.Dxvk,
                effect = {
                    if (it != "auto") {
                        dxvk("dxgi.maxFrameLatency", it)
                        dxvk("d3d9.maxFrameLatency", it)
                    }
                },
            ),
        )
        add(
            SettingSpec(
                id = "d3d.vendor",
                group = g,
                level = SettingLevel.Advanced,
                type =
                SettingType.Choice(
                    listOf(
                        ChoiceOption("real", "Actual (Qualcomm Adreno)", R.string.amphora_opt_vendor_real),
                        ChoiceOption("amd", "AMD"),
                        ChoiceOption("nvidia", "NVIDIA"),
                    ),
                ),
                default = "real",
                scope = SettingScope.Game,
                doc =
                SettingDoc(
                    title = "Reported GPU Vendor",
                    titleRes = R.string.amphora_set_vendor_title,
                    summary = "GPU vendor identity exposed to the game.",
                    summaryRes = R.string.amphora_set_vendor_summary,
                    rationale =
                    "Spoofing NVIDIA triggers NVAPI/DLSS code paths and spoofing AMD triggers vendor-specific " +
                        "paths. Only spoof per game for titles that reject unknown vendors.",
                    rationaleRes = R.string.amphora_set_vendor_rationale,
                ),
                targets = listOf("dxvk.conf: dxgi.customVendorId, d3d9.customVendorId"),
                targetRes = listOf(R.string.amphora_target_dxvk_vendor),
                requires = Component.Dxvk,
                effect = {
                    val vendorId = when (it) {
                        "amd" -> "1002"
                        "nvidia" -> "10de"
                        else -> null
                    }
                    if (vendorId != null) {
                        dxvk("dxgi.customVendorId", vendorId)
                        dxvk("d3d9.customVendorId", vendorId)
                    }
                },
            ),
        )
        add(
            SettingSpec(
                id = "d3d.vram",
                group = g,
                level = SettingLevel.Advanced,
                type =
                SettingType.Choice(
                    listOf(
                        ChoiceOption("auto", "Auto", R.string.amphora_opt_auto),
                        ChoiceOption("2", "2 GB"),
                        ChoiceOption("4", "4 GB"),
                        ChoiceOption("6", "6 GB"),
                        ChoiceOption("8", "8 GB"),
                    ),
                ),
                default = "auto",
                scope = SettingScope.Game,
                doc =
                SettingDoc(
                    title = "Reported VRAM",
                    titleRes = R.string.amphora_set_vram_title,
                    summary = "Video memory capacity exposed to the game.",
                    summaryRes = R.string.amphora_set_vram_summary,
                    rationale =
                    "Under evaluation. Mobile SoCs share unified RAM; reporting too much VRAM can make games " +
                        "over-allocate and trigger Android's low-memory killer.",
                    rationaleRes = R.string.amphora_set_vram_rationale,
                ),
                targets = listOf("dxvk.conf: dxgi.maxDeviceMemory, dxgi.maxSharedMemory"),
                targetRes = listOf(R.string.amphora_target_dxvk_vram),
                requires = Component.Dxvk,
                effect = {
                    val gb = it.toIntOrNull()
                    if (gb != null && gb > 0) {
                        val mib = (gb * 1024).toString()
                        dxvk("dxgi.maxDeviceMemory", mib)
                        dxvk("dxgi.maxSharedMemory", mib)
                    }
                },
            ),
        )
        add(
            SettingSpec(
                id = "d3d12.featureLevel",
                group = g,
                level = SettingLevel.Advanced,
                type =
                SettingType.Choice(
                    listOf(
                        ChoiceOption("auto", "Auto", R.string.amphora_opt_auto),
                        ChoiceOption("11_0", "11_0"),
                        ChoiceOption("12_0", "12_0"),
                        ChoiceOption("12_1", "12_1"),
                        ChoiceOption("12_2", "12_2"),
                    ),
                ),
                default = "auto",
                scope = SettingScope.Game,
                doc =
                SettingDoc(
                    title = "D3D12 Feature Level",
                    titleRes = R.string.amphora_set_d3d12_fl_title,
                    summary = "Direct3D 12 feature level reported by vkd3d-proton.",
                    summaryRes = R.string.amphora_set_d3d12_fl_summary,
                    rationale =
                    "\"Auto\" leaves it unset so vkd3d-proton reports actual hardware capabilities. " +
                        "Lower per game only when a title misbehaves at higher levels (same as Proton).",
                    rationaleRes = R.string.amphora_set_d3d12_fl_rationale,
                ),
                targets = listOf("VKD3D_FEATURE_LEVEL"),
                requires = Component.Vkd3d,
                effect = { if (it != "auto") env("VKD3D_FEATURE_LEVEL", it) },
            ),
        )
        add(
            SettingSpec(
                id = "d3d12.shaderModel",
                group = g,
                level = SettingLevel.Advanced,
                type =
                SettingType.Choice(
                    listOf(ChoiceOption("auto", "Auto", R.string.amphora_opt_auto)) + (0..9).map {
                        ChoiceOption("6_$it", "6_$it")
                    },
                ),
                default = "auto",
                scope = SettingScope.Game,
                doc =
                SettingDoc(
                    title = "D3D12 Shader Model",
                    titleRes = R.string.amphora_set_d3d12_sm_title,
                    summary = "Maximum Shader Model reported by vkd3d-proton.",
                    summaryRes = R.string.amphora_set_d3d12_sm_summary,
                    rationale =
                    "Determined by vkd3d-proton from driver capabilities; forcing an unsupported model may " +
                        "prevent games from starting.",
                    rationaleRes = R.string.amphora_set_d3d12_sm_rationale,
                ),
                targets = listOf("VKD3D_SHADER_MODEL"),
                requires = Component.Vkd3d,
                effect = { if (it != "auto") env("VKD3D_SHADER_MODEL", it) },
            ),
        )
        add(
            SettingSpec(
                id = "d3d12.raytracing",
                group = g,
                level = SettingLevel.Advanced,
                type =
                SettingType.Choice(
                    listOf(
                        ChoiceOption("auto", "Auto", R.string.amphora_opt_auto),
                        ChoiceOption("off", "Off", R.string.amphora_opt_off),
                        ChoiceOption("force", "Force", R.string.amphora_opt_force),
                    ),
                ),
                default = "auto",
                scope = SettingScope.Game,
                doc =
                SettingDoc(
                    title = "D3D12 Ray Tracing",
                    titleRes = R.string.amphora_set_d3d12_rt_title,
                    summary = "Whether DirectX Raytracing (DXR) is exposed to games.",
                    summaryRes = R.string.amphora_set_d3d12_rt_summary,
                    rationale =
                    "vkd3d-proton checks automatically whether the driver safely supports DXR; " +
                        "Force bypasses that safety check.",
                    rationaleRes = R.string.amphora_set_d3d12_rt_rationale,
                ),
                targets = listOf("VKD3D_CONFIG (nodxr / dxr)"),
                targetRes = listOf(R.string.amphora_target_vkd3d_dxr),
                requires = Component.Vkd3d,
                effect = {
                    when (it) {
                        "off" -> env("VKD3D_CONFIG", "nodxr")
                        "force" -> env("VKD3D_CONFIG", "dxr")
                    }
                },
            ),
        )
    }

    private fun MutableList<SettingSpec>.opengl() {
        val g = SettingGroup.OpenGL
        add(
            SettingSpec(
                id = "gl.implementation",
                group = g,
                level = SettingLevel.Advanced,
                type = SettingType.Choice(listOf(ChoiceOption("zink", "Zink"))),
                default = "zink",
                scope = SettingScope.Global,
                doc =
                SettingDoc(
                    title = "OpenGL Backend",
                    titleRes = R.string.amphora_set_gl_impl_title,
                    summary = "How OpenGL runs on the GPU (read-only).",
                    summaryRes = R.string.amphora_set_gl_impl_summary,
                    rationale =
                    "Amphora targets Adreno + Turnip exclusively; Zink on Turnip is the sole " +
                        "hardware-accelerated path.",
                    rationaleRes = R.string.amphora_set_gl_impl_rationale,
                ),
                targets = listOf("Mesa WGL (opengl32)"),
                targetRes = listOf(R.string.amphora_target_mesa_wgl),
                requires = Component.Mesa,
                planned = "Pending OpenGL (Zink) build",
                plannedRes = R.string.amphora_planned_gl_zink,
            ),
        )
        add(
            SettingSpec(
                id = "gl.oldExtensions",
                group = g,
                level = SettingLevel.Advanced,
                type = SettingType.Toggle,
                default = OFF,
                scope = SettingScope.Game,
                doc =
                SettingDoc(
                    title = "Legacy Extension String",
                    titleRes = R.string.amphora_set_gl_old_title,
                    summary = "Truncate the OpenGL extension list to pre-2003 extensions.",
                    summaryRes = R.string.amphora_set_gl_old_summary,
                    rationale =
                    "Enable only for old games that crash on long OpenGL extension strings (Proton's oldglstr).",
                    rationaleRes = R.string.amphora_set_gl_old_rationale,
                ),
                targets = listOf("MESA_EXTENSION_MAX_YEAR=2003"),
                requires = Component.Mesa,
                planned = "Pending OpenGL (Zink) build",
                plannedRes = R.string.amphora_planned_gl_zink,
                effect = { if (it == ON) env("MESA_EXTENSION_MAX_YEAR", "2003") },
            ),
        )
        add(
            SettingSpec(
                id = "gl.versionOverride",
                group = g,
                level = SettingLevel.Advanced,
                type =
                SettingType.Text(
                    placeholder = "Auto; or e.g. 4.6",
                    placeholderRes = R.string.amphora_set_gl_ver_placeholder,
                    check = { v ->
                        if (v.isEmpty() || Regex("""\d\.\d(COMPAT|FC)?""").matches(v)) {
                            null
                        } else {
                            TextValidationError(R.string.amphora_val_gl_version, "Use format like 4.6")
                        }
                    },
                ),
                default = "",
                scope = SettingScope.Game,
                doc =
                SettingDoc(
                    title = "Reported GL Version",
                    titleRes = R.string.amphora_set_gl_ver_title,
                    summary = "Override the OpenGL version reported to the game.",
                    summaryRes = R.string.amphora_set_gl_ver_summary,
                    rationale = "Use only for games with overly strict GL version checks.",
                    rationaleRes = R.string.amphora_set_gl_ver_rationale,
                ),
                targets = listOf("MESA_GL_VERSION_OVERRIDE"),
                requires = Component.Mesa,
                planned = "Pending OpenGL (Zink) build",
                plannedRes = R.string.amphora_planned_gl_zink,
                effect = { if (it.isNotEmpty()) env("MESA_GL_VERSION_OVERRIDE", it) },
            ),
        )
    }

    private fun MutableList<SettingSpec>.translation() {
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

    private fun MutableList<SettingSpec>.windows() {
        val g = SettingGroup.Windows
        add(
            SettingSpec(
                id = STEAM_APP_ID,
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
                id = DLL_OVERRIDES,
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
                id = ARGS,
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
                id = ENV,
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

    private fun MutableList<SettingSpec>.audioInput() {
        val g = SettingGroup.AudioInput
        add(
            SettingSpec(
                id = AUDIO_BUFFER,
                group = g,
                level = SettingLevel.Basic,
                type =
                SettingType.Choice(
                    listOf(
                        ChoiceOption("auto", "Auto", R.string.amphora_opt_auto),
                        ChoiceOption("low", "Low latency", R.string.amphora_opt_audio_low),
                        ChoiceOption("stable", "Stable", R.string.amphora_opt_audio_stable),
                    ),
                ),
                default = "auto",
                scope = SettingScope.Both,
                doc =
                SettingDoc(
                    title = "Audio Buffer",
                    titleRes = R.string.amphora_set_audio_title,
                    summary = "AAudio output buffer sizing profile.",
                    summaryRes = R.string.amphora_set_audio_summary,
                    rationale =
                    "Low latency (2 bursts) may crackle under heavy load. Auto (4 bursts, growing on XRuns) " +
                        "balances latency and stability. Stable uses the system default buffer.",
                    rationaleRes = R.string.amphora_set_audio_rationale,
                    verify = "WINE_AAUDIO_BUFFER in Effective Config.",
                    verifyRes = R.string.amphora_set_audio_verify,
                ),
                targets = listOf("WINE_AAUDIO_BUFFER"),
                requires = Component.Audio,
                effect = { env("WINE_AAUDIO_BUFFER", it) },
            ),
        )
        add(
            SettingSpec(
                id = TOUCH_MODE,
                group = g,
                level = SettingLevel.Basic,
                type =
                SettingType.Choice(
                    listOf(
                        ChoiceOption(
                            key = "direct",
                            label = "Direct touch",
                            labelRes = R.string.amphora_opt_touch_direct,
                            detail = "Tap directly where you want the cursor to click",
                            detailRes = R.string.amphora_opt_touch_direct_detail,
                        ),
                        ChoiceOption(
                            key = "trackpad",
                            label = "Trackpad",
                            labelRes = R.string.amphora_opt_touch_pad,
                            detail = "Move cursor relatively; tap to left-click, two-finger tap to right-click",
                            detailRes = R.string.amphora_opt_touch_pad_detail,
                        ),
                        ChoiceOption("rts", "RTS", available = false),
                    ),
                ),
                default = "direct",
                scope = SettingScope.Both,
                doc =
                SettingDoc(
                    title = "Touch Input Mode",
                    titleRes = R.string.amphora_set_touch_title,
                    summary = "How touch gestures map to mouse input.",
                    summaryRes = R.string.amphora_set_touch_summary,
                    rationale =
                    "Direct touch clicks where you tap. Trackpad moves a virtual cursor relatively with " +
                        "tap-to-click, double-tap drag, two-finger right-click, and two-finger scroll.",
                    rationaleRes = R.string.amphora_set_touch_rationale,
                ),
                targets = listOf("Host input"),
                targetRes = listOf(R.string.amphora_target_host_input),
                effect = { touchMode = it },
            ),
        )
    }

    private fun MutableList<SettingSpec>.storage() {
        val g = SettingGroup.Storage
        add(
            SettingSpec(
                id = "cache.shaderSize",
                group = g,
                level = SettingLevel.Basic,
                type =
                SettingType.Choice(
                    listOf(
                        ChoiceOption("256", "256 MB"),
                        ChoiceOption("512", "512 MB"),
                        ChoiceOption("1024", "1 GB"),
                        ChoiceOption("2048", "2 GB"),
                    ),
                ),
                default = "1024",
                scope = SettingScope.Both,
                doc =
                SettingDoc(
                    title = "Shader Cache Limit",
                    titleRes = R.string.amphora_set_shader_size_title,
                    summary = "Maximum Mesa shader cache size per game.",
                    summaryRes = R.string.amphora_set_shader_size_summary,
                    rationale =
                    "Each game gets an isolated shader cache directory (shared by Mesa, DXVK, and " +
                        "vkd3d-proton) so titles never evict each other. Steam allows ~5 GB per game; " +
                        "mobile storage is tighter.",
                    rationaleRes = R.string.amphora_set_shader_size_rationale,
                ),
                targets = listOf("MESA_SHADER_CACHE_MAX_SIZE"),
                requires = Component.Mesa,
                effect = { env("MESA_SHADER_CACHE_MAX_SIZE", "${it}M") },
            ),
        )
        add(
            SettingSpec(
                id = "cache.fex",
                group = g,
                level = SettingLevel.Basic,
                type = SettingType.Toggle,
                default = ON,
                scope = SettingScope.Both,
                doc =
                SettingDoc(
                    title = "FEX Code Cache",
                    titleRes = R.string.amphora_set_fex_cache_title,
                    summary = "Persist translated x86 JIT blocks to disk.",
                    summaryRes = R.string.amphora_set_fex_cache_summary,
                    rationale =
                    "Enabled by default on Proton for aarch64 (FEX_DISKCACHE=1). Reduces translation " +
                        "overhead and stutter on subsequent launches (~100 MB per game).",
                    rationaleRes = R.string.amphora_set_fex_cache_rationale,
                ),
                targets = listOf("FEX_DISKCACHE"),
                requires = Component.Fex,
                effect = { env("FEX_DISKCACHE", if (it == ON) "1" else "0") },
            ),
        )
        add(
            SettingSpec(
                id = "storage.drives",
                group = g,
                level = SettingLevel.Advanced,
                type =
                SettingType.Choice(
                    listOf(
                        ChoiceOption(
                            key = "auto",
                            label = "Auto",
                            labelRes = R.string.amphora_opt_auto,
                            detail = "D: maps to the game's root folder",
                            detailRes = R.string.amphora_opt_drives_auto_detail,
                        ),
                        ChoiceOption("manual", "Manual", R.string.amphora_opt_drives_manual, available = false),
                    ),
                ),
                default = "auto",
                scope = SettingScope.Game,
                doc =
                SettingDoc(
                    title = "Drive Mapping",
                    titleRes = R.string.amphora_set_drives_title,
                    summary = "Which host directories map to Windows drive letters.",
                    summaryRes = R.string.amphora_set_drives_summary,
                    rationale =
                    "Games stay in place without copying into the prefix. C: is the prefix and Z: maps " +
                        "the host root filesystem.",
                    rationaleRes = R.string.amphora_set_drives_rationale,
                ),
                targets = listOf("Prefix dosdevices/"),
                targetRes = listOf(R.string.amphora_target_dosdevices),
            ),
        )
    }

    private fun MutableList<SettingSpec>.debug() {
        val g = SettingGroup.Debug
        add(
            SettingSpec(
                id = WINE_LOG,
                group = g,
                level = SettingLevel.Developer,
                type =
                SettingType.Choice(
                    listOf(
                        ChoiceOption("off", "Off", R.string.amphora_opt_off),
                        ChoiceOption("err", "Errors", R.string.amphora_opt_winelog_err),
                        ChoiceOption("warn", "Errors & warnings", R.string.amphora_opt_winelog_warn),
                        ChoiceOption("custom", "Custom", R.string.amphora_opt_custom),
                    ),
                ),
                default = "off",
                scope = SettingScope.Both,
                doc =
                SettingDoc(
                    title = "Wine Logging",
                    titleRes = R.string.amphora_set_winelog_title,
                    summary = "Verbosity of Wine output written to the session log.",
                    summaryRes = R.string.amphora_set_winelog_summary,
                    rationale =
                    "Logging slows execution; enable per game only when diagnosing issues. " +
                        "\"Errors & warnings\" sets err+all,warn+all.",
                    rationaleRes = R.string.amphora_set_winelog_rationale,
                    verify = "err: / warn: lines in the session log.",
                    verifyRes = R.string.amphora_set_winelog_verify,
                ),
                targets = listOf("WINEDEBUG"),
                effect = {
                    when (it) {
                        "off" -> env("WINEDEBUG", "-all")
                        "err" -> env("WINEDEBUG", "-all,err+all")
                        "warn" -> env("WINEDEBUG", "-all,err+all,warn+all")
                        "custom" -> env("WINEDEBUG", wineDebugCustom.ifEmpty { "-all" })
                    }
                },
            ),
        )
        add(
            SettingSpec(
                id = WINE_LOG_CUSTOM,
                group = g,
                level = SettingLevel.Developer,
                type =
                SettingType.Text(
                    placeholder = "e.g. +relay,+seh",
                    placeholderRes = R.string.amphora_set_winelog_custom_placeholder,
                    check = { v ->
                        if (v.none { it.isWhitespace() }) {
                            null
                        } else {
                            TextValidationError(R.string.amphora_val_no_whitespace, "Must not contain whitespace")
                        }
                    },
                ),
                default = "",
                scope = SettingScope.Both,
                doc =
                SettingDoc(
                    title = "WINEDEBUG (Custom)",
                    titleRes = R.string.amphora_set_winelog_custom_title,
                    summary = "Debug channels used when Wine Logging is set to Custom.",
                    summaryRes = R.string.amphora_set_winelog_custom_summary,
                    rationale = "Passed verbatim to WINEDEBUG.",
                    rationaleRes = R.string.amphora_set_winelog_custom_rationale,
                ),
                targets = listOf("WINEDEBUG"),
                visibleWhen = WINE_LOG to "custom",
                effect = { wineDebugCustom = it },
            ),
        )
        add(
            SettingSpec(
                id = "debug.shaderCache",
                group = g,
                level = SettingLevel.Developer,
                type = SettingType.Toggle,
                default = ON,
                scope = SettingScope.Game,
                doc =
                SettingDoc(
                    title = "Shader Cache",
                    titleRes = R.string.amphora_set_shader_cache_title,
                    summary = "Enable or disable Mesa's on-disk shader cache.",
                    summaryRes = R.string.amphora_set_shader_cache_summary,
                    rationale = "Disable only if you suspect a corrupted cache is causing rendering artifacts.",
                    rationaleRes = R.string.amphora_set_shader_cache_rationale,
                ),
                targets = listOf("MESA_SHADER_CACHE_DISABLE"),
                requires = Component.Mesa,
                // Mesa's Android build disables the disk cache by default; pass "false" explicitly when on.
                effect = { env("MESA_SHADER_CACHE_DISABLE", if (it == OFF) "true" else "false") },
            ),
        )
        add(
            SettingSpec(
                id = "debug.dxvkLog",
                group = g,
                level = SettingLevel.Developer,
                type =
                SettingType.Choice(
                    listOf(
                        ChoiceOption("none", "none"),
                        ChoiceOption("error", "error"),
                        ChoiceOption("info", "info"),
                        ChoiceOption("debug", "debug"),
                    ),
                ),
                default = "none",
                scope = SettingScope.Game,
                doc =
                SettingDoc(
                    title = "DXVK / vkd3d-proton Logging",
                    titleRes = R.string.amphora_set_dxvklog_title,
                    summary = "Log level for both Direct3D translation layers.",
                    summaryRes = R.string.amphora_set_dxvklog_summary,
                    rationale = "Logging impacts performance; enable per game only when troubleshooting.",
                    rationaleRes = R.string.amphora_set_dxvklog_rationale,
                ),
                targets = listOf("DXVK_LOG_LEVEL", "VKD3D_DEBUG"),
                requires = Component.Dxvk,
                effect = {
                    env("DXVK_LOG_LEVEL", it)
                    env("VKD3D_DEBUG", if (it == "error") "err" else it)
                },
            ),
        )
        add(
            SettingSpec(
                id = "debug.fexLog",
                group = g,
                level = SettingLevel.Developer,
                type = SettingType.Toggle,
                default = OFF,
                scope = SettingScope.Game,
                doc =
                SettingDoc(
                    title = "FEX Logging",
                    titleRes = R.string.amphora_set_fexlog_title,
                    summary = "Write FEX emulator output into the session log.",
                    summaryRes = R.string.amphora_set_fexlog_summary,
                    rationale = "Logging impacts performance; enable per game only when troubleshooting.",
                    rationaleRes = R.string.amphora_set_fexlog_rationale,
                ),
                targets = listOf("FEX SilentLog"),
                requires = Component.Fex,
                effect = { env("FEX_SILENTLOG", if (it == ON) "0" else "1") },
            ),
        )
        add(
            SettingSpec(
                id = "debug.turnip",
                group = g,
                level = SettingLevel.Developer,
                type =
                SettingType.Text(
                    placeholder = "e.g. sysmem,nolrz",
                    placeholderRes = R.string.amphora_set_turnip_placeholder,
                    check = { v ->
                        if (v.none { it.isWhitespace() }) {
                            null
                        } else {
                            TextValidationError(R.string.amphora_val_no_whitespace, "Must not contain whitespace")
                        }
                    },
                ),
                default = "",
                scope = SettingScope.Game,
                doc =
                SettingDoc(
                    title = "Turnip Debug Flags",
                    titleRes = R.string.amphora_set_turnip_title,
                    summary = "Comma-separated TU_DEBUG flags passed to Turnip.",
                    summaryRes = R.string.amphora_set_turnip_summary,
                    rationale = "For diagnosing GPU driver issues only.",
                    rationaleRes = R.string.amphora_set_turnip_rationale,
                ),
                targets = listOf("TU_DEBUG"),
                requires = Component.Mesa,
                effect = { if (it.isNotEmpty()) env("TU_DEBUG", it) },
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
}
