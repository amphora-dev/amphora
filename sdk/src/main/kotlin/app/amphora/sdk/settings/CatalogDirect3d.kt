package app.amphora.sdk.settings

import app.amphora.sdk.R
import app.amphora.sdk.engine.Component
import app.amphora.sdk.settings.SettingType.Toggle.OFF
import app.amphora.sdk.settings.SettingType.Toggle.ON

internal fun MutableList<SettingSpec>.addDirect3dSettings() {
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
                        detail = "Fallback via OpenGL (Zink)",
                        detailRes = R.string.amphora_opt_wined3d_detail,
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
                        detail = "Fallback via OpenGL (Zink)",
                        detailRes = R.string.amphora_opt_wined3d_detail,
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
                "Proton defaults D3D8 to WineD3D, but here WineD3D adds a Zink layer while " +
                    "DXVK's native D3D8 path is faster and passes our 64/32-bit Turnip suite.",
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
                "Proton uses Wine's built-in implementation; on Y700 Turnip, WineD3D → Zink runs " +
                    "64/32-bit DX7 at 4.7k–5.5k fps without bundling extra 32-bit wrappers.",
                rationaleRes = R.string.amphora_set_ddraw_rationale,
            ),
            targets = listOf("ddraw.dll symlink & DLL override"),
            targetRes = listOf(R.string.amphora_target_ddraw),
            requires = Component.OpenGl,
        ),
    )
    add(
        SettingSpec(
            id = "d3d.compilerThreads",
            group = g,
            level = SettingLevel.Advanced,
            type =
            SettingType.Choice(
                listOf(
                    ChoiceOption("4", "4 (Balanced)", R.string.amphora_opt_compiler_balanced),
                    ChoiceOption("2", "2 (Low thermal)", R.string.amphora_opt_compiler_low),
                    ChoiceOption("6", "6"),
                    ChoiceOption("auto", "Auto (DXVK default)", R.string.amphora_opt_compiler_unlimited),
                ),
            ),
            default = "4",
            scope = SettingScope.Both,
            doc =
            SettingDoc(
                title = "Shader Compiler Threads",
                titleRes = R.string.amphora_set_compiler_threads_title,
                summary = "Maximum background threads DXVK uses to compile shaders.",
                summaryRes = R.string.amphora_set_compiler_threads_summary,
                rationale =
                "On 8-core mobile SoCs, DXVK's default spawns 9 compiler threads that saturate all cores, " +
                    "throttle thermals, and starve render and audio threads. Capping at 4 cuts CPU contention " +
                    "while keeping shader compilation fast.",
                rationaleRes = R.string.amphora_set_compiler_threads_rationale,
                verify = "DXVK: Using N compiler threads in session logs.",
                verifyRes = R.string.amphora_set_compiler_threads_verify,
            ),
            targets = listOf("DXVK_CONFIG: dxvk.numCompilerThreads"),
            targetRes = listOf(R.string.amphora_target_dxvk_compiler_threads),
            requires = Component.Dxvk,
            effect = { if (it != "auto") dxvk("dxvk.numCompilerThreads", it) },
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
            targets = listOf("DXVK_CONFIG: d3d9.samplerAnisotropy, d3d11.samplerAnisotropy"),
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
            targets = listOf("DXVK_CONFIG: dxgi.maxFrameLatency, d3d9.maxFrameLatency"),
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
            targets = listOf("DXVK_CONFIG: dxgi.customVendorId, d3d9.customVendorId"),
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
                "Turnip reports unified memory with live VK_EXT_memory_budget so Auto adapts safely " +
                    "to Android's memory headroom. Set a lower cap per game if a title over-allocates.",
                rationaleRes = R.string.amphora_set_vram_rationale,
            ),
            targets = listOf("DXVK_CONFIG: dxgi.maxDeviceMemory, dxgi.maxSharedMemory"),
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

internal fun MutableList<SettingSpec>.addOpenGlSettings() {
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
            requires = Component.OpenGl,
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
            requires = Component.OpenGl,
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
            requires = Component.OpenGl,
            effect = { if (it.isNotEmpty()) env("MESA_GL_VERSION_OVERRIDE", it) },
        ),
    )
}
