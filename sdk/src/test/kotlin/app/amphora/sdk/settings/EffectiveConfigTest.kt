package app.amphora.sdk.settings

import app.amphora.sdk.engine.Component
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EffectiveConfigTest {
    @Test
    fun `engine variables come first and are marked as coming from the engine`() {
        val config = build()
        val engine = config.env.take(ENGINE_ENV.size)
        assertEquals(ENGINE_ENV.map { (name, value) -> ConfigEntry(name, value, ConfigEntry.ENGINE) }, engine)
        assertTrue(engine.all { it.fromEngine })
        assertTrue(config.env.drop(ENGINE_ENV.size).none { it.fromEngine })
        assertEquals("/prefix", config.envMap()["WINEPREFIX"])
    }

    @Test
    fun `settings generate variables with the setting as origin`() {
        val config = build()
        val wineDebug = config.env.single { it.name == "WINEDEBUG" }
        assertEquals(ConfigEntry("WINEDEBUG", DEFAULT_WINEDEBUG, SettingsCatalog.WINE_LOG), wineDebug)
        assertFalse(wineDebug.fromEngine)
        assertEquals("en_US.UTF-8", config.envMap()["LC_ALL"])
        assertEquals("en_US.UTF-8", config.envMap()["LANG"])
        assertEquals("wine.locale", config.env.single { it.name == "LANG" }.origin)
    }

    @Test
    fun `user environment cannot override engine or generated variables`() {
        val env = "WINEPREFIX=/elsewhere\nWINEDEBUG=+all\nWINEDLLOVERRIDES=d3d11=n\nSteamGameId=1\nMY_FLAG=1\n"
        val config = build(game = mapOf(SettingsCatalog.ENV to env, "wine.hideD3d11" to "on"), detectedAppId = 70)

        assertEquals(
            listOf(
                ConfigEntry("WINEPREFIX", "/elsewhere", SettingsCatalog.ENV),
                ConfigEntry("WINEDEBUG", "+all", SettingsCatalog.ENV),
                ConfigEntry("WINEDLLOVERRIDES", "d3d11=n", SettingsCatalog.ENV),
                ConfigEntry("SteamGameId", "1", SettingsCatalog.ENV),
            ),
            config.rejectedEnv,
        )
        val effective = config.envMap()
        assertEquals("/prefix", effective["WINEPREFIX"])
        assertEquals(DEFAULT_WINEDEBUG, effective["WINEDEBUG"])
        assertEquals("d3d11=", effective["WINEDLLOVERRIDES"])
        assertEquals("70", effective["SteamGameId"])
        assertEquals(ConfigEntry("MY_FLAG", "1", SettingsCatalog.ENV), config.env.last())
    }

    @Test
    fun `user environment adds new variables in order, and the last of a repeated name wins`() {
        val config = build(game = mapOf(SettingsCatalog.ENV to "# tuning\nA=1\n\nB=x=y\nA=2"))
        assertEquals(emptyList<ConfigEntry>(), config.rejectedEnv)
        val user = config.env.filter { it.origin == SettingsCatalog.ENV }
        assertEquals(listOf("A" to "2", "B" to "x=y"), user.map { it.name to it.value })
    }

    @Test
    fun `DLL overrides from settings merge, and the override setting wins on the same name`() {
        val config =
            build(
                game =
                mapOf(
                    "wine.hideD3d11" to "on",
                    "wine.hideD3d10" to "on",
                    SettingsCatalog.DLL_OVERRIDES to "D3D11.dll=n;xinput1_3,XInput9_1_0=b",
                ),
            )
        assertEquals(
            listOf(
                ConfigEntry("d3d11", "n", SettingsCatalog.DLL_OVERRIDES),
                ConfigEntry("d3d10", "", "wine.hideD3d10"),
                ConfigEntry("d3d10_1", "", "wine.hideD3d10"),
                ConfigEntry("d3d10core", "", "wine.hideD3d10"),
                ConfigEntry("xinput1_3", "b", SettingsCatalog.DLL_OVERRIDES),
                ConfigEntry("xinput9_1_0", "b", SettingsCatalog.DLL_OVERRIDES),
            ),
            config.dllOverrides,
        )
        assertEquals(
            ConfigEntry(
                "WINEDLLOVERRIDES",
                "d3d11=n;d3d10=;d3d10_1=;d3d10core=;xinput1_3=b;xinput9_1_0=b",
                SettingsCatalog.DLL_OVERRIDES,
            ),
            config.env.single { it.name == "WINEDLLOVERRIDES" },
        )
    }

    @Test
    fun `engine DLL overrides come first, and a setting replaces one of the same name`() {
        val engine = mapOf("d3d11" to "n", "d3d12" to "n")
        val config =
            build(
                game = mapOf("wine.hideD3d11" to "on"),
                components = setOf(Component.Wine, Component.Dxvk),
                engineDlls = engine,
            )
        assertEquals(
            listOf(
                ConfigEntry("d3d11", "", "wine.hideD3d11"),
                ConfigEntry("d3d12", "n", ConfigEntry.ENGINE),
            ),
            config.dllOverrides,
        )
        val engineOnly = build(engineDlls = engine)
        assertEquals(
            ConfigEntry("WINEDLLOVERRIDES", "d3d11=n;d3d12=n", "WINEDLLOVERRIDES"),
            engineOnly.env.single { it.name == "WINEDLLOVERRIDES" },
        )
        assertEquals(
            SettingsCatalog.DLL_OVERRIDES,
            config.env.single { it.name == "WINEDLLOVERRIDES" }.origin,
        )
    }

    @Test
    fun `the frame rate reaches the swapchain, and a limit also reaches DXVK's limiter`() {
        val default = build()
        assertEquals("screen", default.frameRate)
        assertEquals("screen", default.envMap()["WINE_ANDROID_FRAME_RATE"])
        assertNull(default.envMap()["DXVK_FRAME_RATE"])

        val limited = build(game = mapOf("display.frameRate" to "45"))
        assertEquals("45", limited.frameRate)
        assertEquals("45", limited.envMap()["WINE_ANDROID_FRAME_RATE"])
        assertEquals(
            ConfigEntry("DXVK_FRAME_RATE", "45", "display.frameRate"),
            limited.env.single {
                it.name ==
                    "DXVK_FRAME_RATE"
            },
        )

        val unlimited = build(global = mapOf("display.frameRate" to "unlimited"))
        assertEquals("unlimited", unlimited.envMap()["WINE_ANDROID_FRAME_RATE"])
        assertNull(unlimited.envMap()["DXVK_FRAME_RATE"])
    }

    @Test
    fun `without DLL overrides there is no WINEDLLOVERRIDES`() {
        val config = build()
        assertEquals(emptyList<ConfigEntry>(), config.dllOverrides)
        assertNull(config.envMap()["WINEDLLOVERRIDES"])
    }

    @Test
    fun `a malformed override setting adds nothing`() {
        // Refused by validation, so it never reaches the effect.
        val config = build(game = mapOf(SettingsCatalog.DLL_OVERRIDES to "d3d11=x"))
        assertEquals(emptyList<ConfigEntry>(), config.dllOverrides)
    }

    @Test
    fun `settings the recipe cannot apply are listed as inactive when changed`() {
        val withoutComponents =
            build(game = mapOf("gl.oldExtensions" to "on", "d3d12.featureLevel" to "12_0"))
        assertEquals(listOf("d3d12.featureLevel", "gl.oldExtensions"), withoutComponents.inactive.map { it.spec.id })
        assertNull(withoutComponents.envMap()["VKD3D_FEATURE_LEVEL"])
        assertNull(withoutComponents.envMap()["MESA_EXTENSION_MAX_YEAR"])

        val withComponents =
            build(
                game = mapOf("gl.oldExtensions" to "on", "gl.versionOverride" to "4.5", "d3d12.featureLevel" to "12_0"),
                components = setOf(Component.Wine, Component.Vkd3d, Component.OpenGl),
            )
        assertEquals(emptyList<ResolvedSetting>(), withComponents.inactive)
        assertEquals("12_0", withComponents.envMap()["VKD3D_FEATURE_LEVEL"])
        assertEquals("2003", withComponents.envMap()["MESA_EXTENSION_MAX_YEAR"])
        assertEquals("4.5", withComponents.envMap()["MESA_GL_VERSION_OVERRIDE"])
    }

    @Test
    fun `windowsVersion flows into EffectiveConfig and describe`() {
        val default = build()
        assertEquals("win10", default.windowsVersion)
        assertTrue("# windows" !in default.describe())

        val win7 = build(game = mapOf(SettingsCatalog.WINDOWS_VERSION to "win7"))
        assertEquals("win7", win7.windowsVersion)
        assertEquals(emptyList<ResolvedSetting>(), win7.inactive)
        assertTrue("# windows win7" in win7.describe())

        val winxp = build(game = mapOf(SettingsCatalog.WINDOWS_VERSION to "winxp"))
        assertEquals("winxp", winxp.windowsVersion)
    }

    @Test
    fun `WineD3D choices replace engine DXVK overrides with builtin`() {
        val engine = mapOf("d3d8" to "n", "d3d9" to "n", "d3d10core" to "n", "d3d11" to "n", "dxgi" to "n")
        val config =
            build(
                game = mapOf("d3d.d3d11" to "wined3d", "d3d.d3d8" to "wined3d"),
                components = setOf(Component.Wine, Component.Dxvk),
                engineDlls = engine,
            )
        assertEquals(
            mapOf("d3d8" to "b", "d3d9" to "b", "d3d10core" to "b", "d3d11" to "b", "dxgi" to "b"),
            config.dllOverrides.associate { it.name to it.value },
        )
    }

    @Test
    fun `performance HUD and touch mode flow into config and DXVK_HUD when DXVK is active`() {
        val withDxvk = setOf(Component.Wine, Component.Dxvk)
        val defaults = build(components = withDxvk)
        assertEquals("off", defaults.hud)
        assertEquals("direct", defaults.touchMode)
        assertNull(defaults.envMap()["DXVK_HUD"])

        val fps = build(global = mapOf(SettingsCatalog.HUD to "fps"), components = withDxvk)
        assertEquals("fps", fps.hud)
        assertEquals(
            ConfigEntry("DXVK_HUD", "fps", SettingsCatalog.HUD),
            fps.env.single { it.name == "DXVK_HUD" },
        )

        val detail =
            build(
                global = mapOf(SettingsCatalog.HUD to "detail", SettingsCatalog.TOUCH_MODE to "trackpad"),
                components = withDxvk,
            )
        assertEquals("detail", detail.hud)
        assertEquals("trackpad", detail.touchMode)
        assertEquals("fps,frametimes,devinfo,memory", detail.envMap()["DXVK_HUD"])

        val noDxvk = build(global = mapOf(SettingsCatalog.HUD to "fps"), components = setOf(Component.Wine))
        assertEquals("fps", noDxvk.hud)
        assertNull(noDxvk.envMap()["DXVK_HUD"])
    }

    @Test
    fun `unchanged unavailable settings are not inactive and generate nothing`() {
        val config = build()
        assertEquals(emptyList<ResolvedSetting>(), config.inactive)
        assertTrue(config.env.none { it.name.startsWith("FEX_") || it.name.startsWith("MESA_") })
    }

    @Test
    fun `Mesa disk shader cache is explicitly enabled by default and can be turned off`() {
        val on = build(components = setOf(Component.Wine, Component.Mesa))
        assertEquals("false", on.envMap()["MESA_SHADER_CACHE_DISABLE"])

        val off =
            build(
                game = mapOf("debug.shaderCache" to "off"),
                components = setOf(Component.Wine, Component.Mesa),
            )
        assertEquals("true", off.envMap()["MESA_SHADER_CACHE_DISABLE"])

        val overridden =
            build(
                game = mapOf(SettingsCatalog.ENV to "MESA_SHADER_CACHE_DISABLE=true"),
                components = setOf(Component.Wine, Component.Mesa),
            )
        assertEquals("false", overridden.envMap()["MESA_SHADER_CACHE_DISABLE"])
        assertEquals(listOf("MESA_SHADER_CACHE_DISABLE"), overridden.rejectedEnv.map { it.name })
    }

    @Test
    fun `the Steam AppID comes from the setting, else from detection`() {
        val detected = build(detectedAppId = 70)
        assertEquals(70L, detected.steamAppId)
        assertEquals(
            listOf(
                ConfigEntry("SteamGameId", "70", SettingsCatalog.STEAM_APP_ID),
                ConfigEntry("SteamAppId", "70", SettingsCatalog.STEAM_APP_ID),
            ),
            detected.env.filter { it.name.startsWith("Steam") },
        )

        val set = build(game = mapOf(SettingsCatalog.STEAM_APP_ID to "440"), detectedAppId = 70)
        assertEquals(440L, set.steamAppId)
        assertEquals("440", set.envMap()["SteamGameId"])
        assertEquals("440", set.envMap()["SteamAppId"])

        val none = build(game = mapOf(SettingsCatalog.STEAM_APP_ID to "none"), detectedAppId = 70)
        assertNull(none.steamAppId)
        assertTrue(none.env.none { it.name.startsWith("Steam") })

        assertNull(build().steamAppId)
    }

    @Test
    fun `wine sync enables Android fsync by default and can fall back to wineserver`() {
        val defaultEnv = build().envMap()
        assertEquals("1", defaultEnv["WINEFSYNC"])
        assertEquals(null, defaultEnv["PROTON_NO_FSYNC"])

        val serverEnv = build(game = mapOf("wine.sync" to "wineserver")).envMap()
        assertEquals("0", serverEnv["WINEFSYNC"])
        assertEquals("1", serverEnv["PROTON_NO_FSYNC"])
    }

    @Test
    fun `Wine log levels map to WINEDEBUG`() {
        fun wineDebug(vararg values: Pair<String, String>) = build(global = mapOf(*values)).envMap()["WINEDEBUG"]
        assertEquals(DEFAULT_WINEDEBUG, wineDebug())
        assertEquals("-all,err+all", wineDebug(SettingsCatalog.WINE_LOG to "err"))
        assertEquals("-all,err+all,warn+all", wineDebug(SettingsCatalog.WINE_LOG to "warn"))
        assertEquals(DEFAULT_WINEDEBUG, wineDebug(SettingsCatalog.WINE_LOG to "custom"))
    }

    @Test
    fun `a custom field applies before the setting it parameterizes`() {
        val custom = mapOf(SettingsCatalog.WINE_LOG to "custom", SettingsCatalog.WINE_LOG_CUSTOM to "+relay,+seh")
        val config = build(global = custom)
        assertEquals("+relay,+seh", config.envMap()["WINEDEBUG"])
        assertEquals(SettingsCatalog.WINE_LOG, config.env.single { it.name == "WINEDEBUG" }.origin)
    }

    @Test
    fun `desktop settings and arguments pass through`() {
        val config =
            build(
                global =
                mapOf(
                    SettingsCatalog.RESOLUTION to "custom",
                    SettingsCatalog.RESOLUTION_CUSTOM to "1000x600",
                    SettingsCatalog.SCALE to "integer",
                    SettingsCatalog.DPI to "144",
                ),
                game = mapOf(SettingsCatalog.ARGS to """-windowed "-config=C:\My Games\a.ini" ''"""),
            )
        assertEquals("custom", config.resolution)
        assertEquals("1000x600", config.customResolution)
        assertEquals("integer", config.scale)
        assertEquals(144, config.dpi)
        assertEquals(listOf("-windowed", """-config=C:\My Games\a.ini""", ""), config.args)

        val defaults = build()
        assertEquals("1280x720", defaults.resolution)
        assertEquals("", defaults.customResolution)
        assertEquals("fit", defaults.scale)
        assertEquals(96, defaults.dpi)
        assertEquals(emptyList<String>(), defaults.args)
    }

    @Test
    fun `describe lists the environment, refusals, desktop, arguments and inactive settings`() {
        val config =
            build(
                global = mapOf(SettingsCatalog.RESOLUTION to "custom", SettingsCatalog.RESOLUTION_CUSTOM to "1000x600"),
                game =
                mapOf(
                    SettingsCatalog.ENV to "HOME=/root",
                    SettingsCatalog.ARGS to "-a -b",
                    "d3d.vendor" to "nvidia",
                ),
            )
        val lines = config.describe().lines()
        assertEquals("# env", lines.first())
        assertTrue(lines.toString(), "WINEPREFIX=/prefix    # engine" in lines)
        assertTrue(lines.toString(), "WINEDEBUG=$DEFAULT_WINEDEBUG    # debug.wineLog" in lines)
        val rejected = lines.indexOf("# rejected (engine-owned)")
        assertTrue(lines.toString(), rejected > 0)
        assertEquals("# HOME=/root", lines[rejected + 1])
        assertTrue(lines.toString(), "# desktop custom (1000x600) scale=fit dpi=96" in lines)
        assertTrue(lines.toString(), "# args -a -b" in lines)
        assertEquals("# inactive: d3d.vendor", lines.dropLast(1).last())
        assertEquals("ends with a newline", "", lines.last())
    }

    @Test
    fun `describe leaves out empty sections`() {
        val lines = build().describe().lines()
        assertTrue("# desktop 1280x720 scale=fit dpi=96" in lines)
        assertTrue(lines.none { it.startsWith("# rejected") || it.startsWith("# args") || it.startsWith("# inactive") })
    }

    @Test
    fun `every selectable value of every setting can be applied`() {
        for (spec in SettingsCatalog.all) {
            val values =
                when (val type = spec.type) {
                    is SettingType.Choice -> type.options.filter { it.available }.map { it.key }
                    SettingType.Toggle -> listOf(SettingType.Toggle.ON, SettingType.Toggle.OFF)
                    is SettingType.Text -> listOf(spec.default)
                }
            for (value in values) {
                val layer = mapOf(spec.id to value)
                val config =
                    build(
                        global = if (spec.scope.global) layer else emptyMap(),
                        game = if (spec.scope.game) layer else emptyMap(),
                        components = Component.entries.toSet(),
                    )
                val engine = config.env.filter { it.name in ENGINE_ENV }
                assertEquals(
                    "${spec.id}=$value changed an engine variable",
                    ENGINE_ENV.map { (name, v) -> ConfigEntry(name, v, ConfigEntry.ENGINE) },
                    engine,
                )
            }
        }
    }

    @Test
    fun `FEX toggles leave defaults to Config json so AppOverrides apply`() {
        val defaults = build(components = setOf(Component.Wine, Component.Fex))
        assertNull(defaults.envMap()["FEX_X87REDUCEDPRECISION"])
        assertNull(defaults.envMap()["FEX_TSOENABLED"])

        val overridden =
            build(
                game = mapOf("fex.x87ReducedPrecision" to "off", "fex.tso" to "off"),
                components = setOf(Component.Wine, Component.Fex),
            )
        assertEquals("0", overridden.envMap()["FEX_X87REDUCEDPRECISION"])
        assertEquals("0", overridden.envMap()["FEX_TSOENABLED"])
    }

    @Test
    fun `dxvk config settings default to 4 compiler threads and emit keys when customized`() {
        val withDxvk = setOf(Component.Wine, Component.Dxvk)
        val defaults = build(components = withDxvk)
        assertEquals(
            listOf(ConfigEntry("dxvk.numCompilerThreads", "4", "d3d.compilerThreads")),
            defaults.dxvkConfig,
        )
        assertEquals("dxvk.numCompilerThreads = 4", defaults.envMap()["DXVK_CONFIG"])
        assertNull(defaults.envMap()["DXVK_CONFIG_FILE"])

        val unlimited = build(global = mapOf("d3d.compilerThreads" to "auto"), components = withDxvk)
        assertEquals(emptyList<ConfigEntry>(), unlimited.dxvkConfig)
        assertNull(unlimited.envMap()["DXVK_CONFIG"])
        assertNull(unlimited.envMap()["DXVK_CONFIG_FILE"])

        val customized = build(
            global = mapOf("d3d.anisotropy" to "8"),
            game = mapOf(
                "d3d.maxFrameLatency" to "1",
                "d3d.vendor" to "nvidia",
                "d3d.vram" to "4",
            ),
            components = withDxvk,
        )
        assertEquals(
            listOf(
                ConfigEntry("dxvk.numCompilerThreads", "4", "d3d.compilerThreads"),
                ConfigEntry("d3d9.samplerAnisotropy", "8", "d3d.anisotropy"),
                ConfigEntry("d3d11.samplerAnisotropy", "8", "d3d.anisotropy"),
                ConfigEntry("dxgi.maxFrameLatency", "1", "d3d.maxFrameLatency"),
                ConfigEntry("d3d9.maxFrameLatency", "1", "d3d.maxFrameLatency"),
                ConfigEntry("dxgi.customVendorId", "10de", "d3d.vendor"),
                ConfigEntry("d3d9.customVendorId", "10de", "d3d.vendor"),
                ConfigEntry("dxgi.maxDeviceMemory", "4096", "d3d.vram"),
                ConfigEntry("dxgi.maxSharedMemory", "4096", "d3d.vram"),
            ),
            customized.dxvkConfig,
        )
        val dxvkEnv = customized.envMap()["DXVK_CONFIG"]!!
        assertTrue(dxvkEnv.contains("d3d11.samplerAnisotropy = 8"))
        assertTrue(dxvkEnv.contains("dxgi.customVendorId = 10de"))
        assertTrue(dxvkEnv.contains("dxgi.maxDeviceMemory = 4096"))
        assertTrue("# DXVK_CONFIG" in customized.describe().lines())
    }

    private fun build(
        global: Map<String, String> = emptyMap(),
        game: Map<String, String> = emptyMap(),
        components: Set<Component> = setOf(Component.Wine),
        detectedAppId: Long? = null,
        engineDlls: Map<String, String> = emptyMap(),
    ): EffectiveConfig {
        // An explicit locale keeps the result independent of the JVM's default locale.
        val withLocale = if ("wine.locale" in global) global else global + ("wine.locale" to "en_US")
        val resolved =
            SettingsResolver.resolve(SettingsCatalog.all, components, withLocale, GameLayer("g1", game, emptyList()))
        return EffectiveConfig.build(resolved, ENGINE_ENV, detectedAppId, engineDlls)
    }

    private companion object {
        /** The variables SessionPlanner gives every launch. */
        val ENGINE_ENV =
            linkedMapOf(
                "WINEPREFIX" to "/prefix",
                "LD_LIBRARY_PATH" to "/runtime/lib",
                "HOME" to "/home",
                "USER" to "steamuser",
                "TMPDIR" to "/tmp",
            )
    }
}
