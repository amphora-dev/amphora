package app.amphora.sdk.internal.session

import app.amphora.sdk.container.PrefixStore
import app.amphora.sdk.engine.Component
import app.amphora.sdk.engine.D3dInfo
import app.amphora.sdk.engine.FexInfo
import app.amphora.sdk.engine.InstalledRuntime
import app.amphora.sdk.engine.MesaInfo
import app.amphora.sdk.engine.Recipe
import app.amphora.sdk.engine.RuntimeArtifact
import app.amphora.sdk.engine.RuntimeManifest
import app.amphora.sdk.engine.WglInfo
import app.amphora.sdk.engine.WineInfo
import app.amphora.sdk.internal.AmphoraPaths
import app.amphora.sdk.internal.container.DriveMount
import app.amphora.sdk.internal.container.PrefixDrives
import app.amphora.sdk.library.BuiltinTool
import app.amphora.sdk.library.Game
import app.amphora.sdk.library.PeArch
import app.amphora.sdk.session.LaunchTarget
import app.amphora.sdk.settings.ConfigEntry
import app.amphora.sdk.settings.Resolution
import app.amphora.sdk.settings.SettingsCatalog
import app.amphora.sdk.settings.SettingsRepository
import app.amphora.sdk.settings.SettingsStore
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SessionPlannerTest {
    @get:Rule
    val temp = TemporaryFolder()

    private lateinit var paths: AmphoraPaths
    private lateinit var store: SettingsStore
    private lateinit var settings: SettingsRepository
    private lateinit var runtime: InstalledRuntime
    private lateinit var primaryStorage: File
    private lateinit var sdCardStorage: File
    private lateinit var gameDir: File
    private lateinit var savedLocale: Locale

    @Before
    fun setUp() {
        savedLocale = Locale.getDefault()
        Locale.setDefault(Locale.ENGLISH)
        paths = AmphoraPaths(temp.newFolder("files"), temp.newFolder("cache"), null)
        store = SettingsStore(paths, EmptyCoroutineContext)
        settings = SettingsRepository(store, recipe())
        runtime = InstalledRuntime(manifest(), paths.runtime(RUNTIME))
        primaryStorage = temp.newFolder("storage", "emulated", "0")
        sdCardStorage = temp.newFolder("storage", "1234-ABCD")
        gameDir = File(primaryStorage, "Games/Hollow Knight").apply { mkdirs() }
    }

    @After
    fun tearDown() {
        Locale.setDefault(savedLocale)
    }

    @Test
    fun `a built-in tool runs in the default prefix from HOME`() = runTest {
        val plan = planner().plan(LaunchTarget.Tool(BuiltinTool.Notepad), runtime, NOW)
        val spec = plan.spec

        assertEquals(BuiltinTool.Notepad.title, spec.title)
        assertNull(spec.gameId)
        assertEquals(listOf("notepad.exe"), spec.command)
        assertEquals(paths.home.path, spec.workingDir)
        assertEquals(paths.prefix(Game.DEFAULT_PREFIX).path, spec.prefixDir)
        assertEquals(emptyList<String>(), plan.warnings)
        assertEquals(
            listOf(
                SessionSpec.LINKER,
                runtime.loader.path,
                """c:\windows\system32\explorer.exe""",
                "/desktop=shell,1280x720,android",
                "notepad.exe",
            ),
            spec.argv(),
        )
    }

    @Test
    fun `the spec names the runtime, the log and the session record`() = runTest {
        val spec = planner().plan(LaunchTarget.Tool(BuiltinTool.Winecfg), runtime, NOW).spec

        assertEquals(RUNTIME, spec.runtimeName)
        assertEquals(File(paths.runtime(RUNTIME), "lib/wine/aarch64-unix/wine").path, spec.loader)
        assertEquals(File(paths.runtime(RUNTIME), "bin/wineserver").path, spec.server)
        assertEquals(File(paths.runtime(RUNTIME), "lib/wine/aarch64-unix").path, spec.unixLibDir)
        assertEquals(paths.log(spec.id).path, spec.logFile)
        assertEquals(paths.currentSession.path, spec.recordFile)
        assertEquals(paths.sessionLock.path, spec.lockFile)
        assertEquals(NOW, spec.createdAt)
    }

    @Test
    fun `the engine owns the prefix, library path, home, user and temp directory`() = runTest {
        val game = game(prefixId = "shared")
        settings.setGame(game, SettingsCatalog.ENV, "HOME=/sdcard\nWINEPREFIX=/sdcard/prefix\nDXVK_HUD=fps")

        val plan = planner().plan(LaunchTarget.Play(game), runtime, NOW)
        val env = plan.spec.env

        assertEquals(paths.prefix("shared").path, env["WINEPREFIX"])
        assertEquals(paths.prefix("shared").path, plan.spec.prefixDir)
        val lib = paths.runtime(RUNTIME)
        assertEquals("${File(lib, "lib").path}:${File(lib, "lib/wine/aarch64-unix").path}", env["LD_LIBRARY_PATH"])
        assertEquals(paths.home.path, env["HOME"])
        assertEquals("steamuser", env["USER"])
        assertEquals(paths.tmp.path, env["TMPDIR"])
        assertEquals("copy-on-write guards the runtime the prefix links into", lib.path, env["WINE_COW_STORE"])
        assertEquals("fps", env["DXVK_HUD"])
        assertEquals(listOf("HOME", "WINEPREFIX"), plan.config.rejectedEnv.map { it.name })
        assertTrue(plan.config.env.take(6).all { it.origin == ConfigEntry.ENGINE })
        assertEquals("the spec carries exactly the effective environment", plan.config.envMap(), env)
        assertNull("no FEX in this runtime", env["FEX_APP_CONFIG_LOCATION"])
        assertNull("no FEX in this runtime", env["FEX_DISKCACHEPATH"])
    }

    @Test
    fun `a runtime with FEX points FEX at its defaults and per-game DiskCache through drive Z`() = runTest {
        val lib = paths.runtime(RUNTIME)
        val withFex = InstalledRuntime(manifest().copy(fex = FexInfo("FEX-2610", "1c4f04b")), lib)
        settings.setGame(
            game(),
            SettingsCatalog.ENV,
            "FEX_APP_CONFIG_LOCATION=/sdcard/fex/\nFEX_DISKCACHEPATH=/sdcard/cache/",
        )

        val fexPlanner = planner(recipe(Component.Wine, Component.Fex))
        val plan = fexPlanner.plan(LaunchTarget.Play(game()), withFex, NOW)

        val wantCfg = "Z:" + File(lib, "share/fex-emu").path.replace('/', '\\') + "\\"
        val wantCache = "Z:" + File(paths.gameCache("g1"), "fex-emu").path.replace('/', '\\') + "\\"
        assertEquals(wantCfg, plan.spec.env["FEX_APP_CONFIG_LOCATION"])
        assertEquals(wantCache, plan.spec.env["FEX_DISKCACHEPATH"])
        assertEquals(
            listOf("FEX_APP_CONFIG_LOCATION", "FEX_DISKCACHEPATH"),
            plan.config.rejectedEnv.map { it.name },
        )

        val legacyFex = File(paths.userdata("p1"), "steamuser/AppData/Local/fex-emu/DiskCache/abcd1234/RWCacheDB.foz")
        legacyFex.parentFile!!.mkdirs()
        legacyFex.writeText("cached")
        val legacyMesa = File(plan.cacheDir, "mesa_shader_cache/ab/entry")
        legacyMesa.parentFile!!.mkdirs()
        legacyMesa.writeText("old")

        fexPlanner.prepareCacheDir(plan, "p1")

        assertTrue(File(plan.cacheDir, "fex-emu/abcd1234/RWCacheDB.foz").isFile)
        assertFalse(File(paths.userdata("p1"), "steamuser/AppData/Local/fex-emu").exists())
        assertFalse(File(plan.cacheDir, "mesa_shader_cache").exists())
    }

    @Test
    fun `a game runs from its directory with drive D and its arguments`() = runTest {
        val game = game()
        settings.setGame(game, SettingsCatalog.ARGS, """-windowed "-name=Two Words"""")
        settings.setGlobal(SettingsCatalog.SCALE, "integer")

        val plan = planner().plan(LaunchTarget.Play(game), runtime, NOW)

        assertEquals("""D:\Games\Hollow Knight\Game.exe""", plan.spec.command.first())
        assertEquals(listOf("""D:\Games\Hollow Knight\Game.exe""", "-windowed", "-name=Two Words"), plan.spec.command)
        assertEquals(gameDir.path, plan.spec.workingDir)
        assertEquals("g1", plan.spec.gameId)
        assertEquals("Hollow Knight", plan.spec.title)
        assertEquals("integer", plan.spec.scale)
        assertEquals(Resolution(1280, 720), plan.spec.desktop)
        assertEquals(96, plan.spec.dpi)
    }

    @Test
    fun `nested layouts and SD card games resolve through unified storage drives without ceiling collisions`() =
        runTest {
            val stkBin = File(primaryStorage, "Download/SuperTuxKart/stk-code/build-x86_64/bin").apply { mkdirs() }
            val stkExe = File(stkBin, "supertuxkart.exe").apply { writeText("MZ") }
            val stkPlan = planner().plan(LaunchTarget.Play(game(title = "SuperTuxKart", exe = stkExe)), runtime, NOW)
            assertEquals(
                listOf("""D:\Download\SuperTuxKart\stk-code\build-x86_64\bin\supertuxkart.exe"""),
                stkPlan.spec.command,
            )
            assertEquals(stkBin.path, stkPlan.spec.workingDir)

            val sdBin = File(sdCardStorage, "PCGames/Factorio/bin/x64").apply { mkdirs() }
            val sdExe = File(sdBin, "factorio.exe").apply { writeText("MZ") }
            val sdPlan = planner().plan(LaunchTarget.Play(game(title = "Factorio", exe = sdExe)), runtime, NOW)
            assertEquals(listOf("""E:\PCGames\Factorio\bin\x64\factorio.exe"""), sdPlan.spec.command)
            assertEquals(sdBin.path, sdPlan.spec.workingDir)

            val internalDir = temp.newFolder("internal")
            val internalExe = File(internalDir, "tool.exe").apply { writeText("MZ") }
            val zPlan = planner().plan(LaunchTarget.Play(game(title = "Tool", exe = internalExe)), runtime, NOW)
            assertEquals(listOf("Z:" + internalExe.path.replace('/', '\\')), zPlan.spec.command)
        }

    @Test
    fun `the detected AppID reaches the environment`() = runTest {
        val plan = planner().plan(LaunchTarget.Play(game(appId = 367520)), runtime, NOW)
        assertEquals("367520", plan.spec.env["SteamGameId"])
        assertEquals("367520", plan.spec.env["SteamAppId"])
    }

    @Test
    fun `session ids are a local time stamp and a slug of the title`() = runTest {
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(Date(NOW))
        assertTrue(Regex("""\d{8}-\d{6}""").matches(stamp))

        suspend fun id(target: LaunchTarget) = planner().plan(target, runtime, NOW).spec.id
        assertEquals("$stamp-hollow-knight", id(LaunchTarget.Play(game())))
        val punctuated = game(title = "  Hollow Knight: Silksong!! ")
        assertEquals("$stamp-hollow-knight-silksong", id(LaunchTarget.Play(punctuated)))
        val long = game(title = "The Elder Scrolls V Skyrim Special Edition")
        assertEquals("at most 24 characters", "$stamp-the-elder-scrolls-v-skyr", id(LaunchTarget.Play(long)))
        assertEquals("$stamp-notepad", id(LaunchTarget.Tool(BuiltinTool.Notepad)))
        assertEquals("a title without ASCII letters", stamp, id(LaunchTarget.Play(game(title = "记事本"))))
    }

    @Test
    fun `the desktop is resolved against the screen when planned`() = runTest {
        suspend fun desktop() = planner().plan(LaunchTarget.Tool(BuiltinTool.Notepad), runtime, NOW).spec.desktop

        assertEquals(Resolution(1280, 720), desktop())
        settings.setGlobal(SettingsCatalog.RESOLUTION, "screen")
        // 720 × 3040 / 1904 = 1149.6, down to a multiple of 8; the orientation does not matter.
        assertEquals(Resolution(1144, 720), desktop())
    }

    @Test
    fun `a missing exe is a warning, not an error`() = runTest {
        val missing = game(exe = File(gameDir, "Gone.exe"), arch = PeArch.Arm64)
        val plan = planner().plan(LaunchTarget.Play(missing), runtime, NOW)
        val path = File(gameDir, "Gone.exe").path
        assertEquals(listOf("File not found: $path (moved, or missing storage permission)"), plan.warnings)
        assertEquals("""D:\Games\Hollow Knight\Gone.exe""", plan.spec.command.single())
    }

    @Test
    fun `x86 programs warn while the recipe has no FEX`() = runTest {
        suspend fun warnings(arch: PeArch, recipe: Recipe = recipe()) =
            planner(recipe).plan(LaunchTarget.Play(game(arch = arch)), runtime, NOW).warnings

        assertEquals(listOf("x86 binaries require FEX (M2), not included in this recipe"), warnings(PeArch.X86))
        assertEquals(listOf("x64 binaries require FEX (M2), not included in this recipe"), warnings(PeArch.X64))
        assertEquals(emptyList<String>(), warnings(PeArch.Arm64))
        assertEquals(emptyList<String>(), warnings(PeArch.Arm64ec))
        assertEquals(emptyList<String>(), warnings(PeArch.X64, recipe(Component.Wine, Component.Fex)))
    }

    @Test
    fun `a runtime with Turnip and Direct3D implementations gets its driver and native overrides`() = runTest {
        val graphics =
            InstalledRuntime(
                manifest().copy(
                    dxvk = D3dInfo("v3.1.1", "a78a467", "lib/wine/dxvk", listOf("d3d11", "dxgi")),
                    vkd3d = D3dInfo("v3.0.1", "cae2e00", "lib/wine/vkd3d-proton", listOf("d3d12")),
                    mesa = MesaInfo("26.3.1", "lib/libvulkan_freedreno.so"),
                ),
                runtime.dir,
            )

        val plan = planner().plan(LaunchTarget.Tool(BuiltinTool.Notepad), graphics, NOW)
        val env = plan.spec.env
        val expectedCache = paths.gameCache("tools")
        val expectedDosCache = "Z:" + expectedCache.path.replace('/', '\\')
        assertEquals(expectedCache, plan.cacheDir)
        assertEquals(File(runtime.dir, "lib/libvulkan_freedreno.so").path, env["WINE_ANDROID_VULKAN_HAL"])
        assertEquals(expectedCache.path, env["MESA_SHADER_CACHE_DIR"])
        assertEquals("1", env["MESA_DISK_CACHE_DATABASE"])
        assertEquals(expectedDosCache, env["VKD3D_SHADER_CACHE_PATH"])
        assertEquals(expectedDosCache, env["DXVK_SHADER_CACHE_PATH"])
        assertEquals("d3d11=n;dxgi=n;d3d12=n", env["WINEDLLOVERRIDES"])
        assertTrue(
            plan.config.env.filter {
                it.name in setOf(
                    "MESA_SHADER_CACHE_DIR",
                    "MESA_DISK_CACHE_DATABASE",
                    "VKD3D_SHADER_CACHE_PATH",
                    "DXVK_SHADER_CACHE_PATH",
                )
            }.all { it.origin == ConfigEntry.ENGINE },
        )

        val gamePlan = planner().plan(LaunchTarget.Play(game()), graphics, NOW)
        assertEquals(paths.gameCache("g1"), gamePlan.cacheDir)
        assertEquals(paths.gameCache("g1").path, gamePlan.spec.env["MESA_SHADER_CACHE_DIR"])
        assertEquals("1", gamePlan.spec.env["MESA_DISK_CACHE_DATABASE"])

        val plain = planner().plan(LaunchTarget.Tool(BuiltinTool.Notepad), runtime, NOW).spec.env
        assertNull(plain["WINE_ANDROID_VULKAN_HAL"])
        assertNull(plain["MESA_SHADER_CACHE_DIR"])
        assertNull(plain["MESA_DISK_CACHE_DATABASE"])
        assertNull(plain["VKD3D_SHADER_CACHE_PATH"])
        assertNull(plain["DXVK_SHADER_CACHE_PATH"])
        assertNull(plain["WINEDLLOVERRIDES"])
    }

    @Test
    fun `dxvk settings emit DXVK_CONFIG without shadowing local dxvk conf and clean stale file`() = runTest {
        val dxvkRecipe = recipe(Component.Wine, Component.Dxvk)
        val dxvkSettings = SettingsRepository(store, dxvkRecipe)
        val dxvkPlanner = SessionPlanner(
            paths,
            dxvkRecipe,
            PrefixStore(paths, dxvkRecipe, EmptyCoroutineContext),
            dxvkSettings,
        ) { SCREEN }
        val game = game(prefixId = "g1")

        // Defaults emit mobile compiler thread cap via DXVK_CONFIG, leaving DXVK_CONFIG_FILE unset
        val defaultPlan = dxvkPlanner.plan(LaunchTarget.Play(game), runtime, NOW)
        assertEquals("dxvk.numCompilerThreads = 4", defaultPlan.spec.env["DXVK_CONFIG"])
        assertNull(defaultPlan.spec.env["DXVK_CONFIG_FILE"])

        // Setting d3d.compilerThreads=auto with no other overrides leaves DXVK_CONFIG unset
        dxvkSettings.setGame(game, "d3d.compilerThreads", "auto")
        val autoPlan = dxvkPlanner.plan(LaunchTarget.Play(game), runtime, NOW)
        assertNull(autoPlan.spec.env["DXVK_CONFIG"])
        assertNull(autoPlan.spec.env["DXVK_CONFIG_FILE"])

        // Setting overrides emits semicolon-separated DXVK_CONFIG and cleans any stale amphora-dxvk.conf
        dxvkSettings.setGame(game, "d3d.anisotropy", "16")
        dxvkSettings.setGame(game, "d3d.vendor", "amd")
        val plan = dxvkPlanner.plan(LaunchTarget.Play(game), runtime, NOW)
        val dxvkEnv = plan.spec.env["DXVK_CONFIG"]!!
        assertNull(plan.spec.env["DXVK_CONFIG_FILE"])
        assertTrue(dxvkEnv.contains("d3d9.samplerAnisotropy = 16"))
        assertTrue(dxvkEnv.contains("d3d11.samplerAnisotropy = 16"))
        assertTrue(dxvkEnv.contains("dxgi.customVendorId = 1002"))
        assertTrue(dxvkEnv.contains("d3d9.customVendorId = 1002"))

        val staleFile = File(paths.prefix("g1"), SessionPlanner.DXVK_CONFIG_FILE)
        staleFile.parentFile?.mkdirs()
        staleFile.writeText("stale = 1\n")
        dxvkPlanner.cleanStaleDxvkConfig(plan)
        assertTrue(!staleFile.exists())
    }

    @Test
    fun `a runtime with Mesa WGL sets GALLIUM_DRIVER=zink and opengl32=n`() = runTest {
        val lib = paths.runtime(RUNTIME)
        val withoutWgl =
            InstalledRuntime(
                manifest().copy(mesa = MesaInfo("26.3.1", "lib/libvulkan_freedreno.so")),
                lib,
            )
        val withWgl =
            InstalledRuntime(
                manifest().copy(
                    mesa =
                    MesaInfo(
                        version = "26.3.1",
                        vulkanDriver = "lib/libvulkan_freedreno.so",
                        wgl = WglInfo("lib/wine/mesa-wgl", listOf("opengl32", "libgallium_wgl")),
                    ),
                ),
                lib,
            )
        val mesaPlanner = planner(recipe(Component.Wine, Component.Mesa))

        val plainPlan = mesaPlanner.plan(LaunchTarget.Play(game()), withoutWgl, NOW)
        assertNull(plainPlan.spec.env["GALLIUM_DRIVER"])
        assertNull(plainPlan.spec.env["WINEDLLOVERRIDES"])

        val wglPlan = mesaPlanner.plan(LaunchTarget.Play(game()), withWgl, NOW)
        assertEquals("zink", wglPlan.spec.env["GALLIUM_DRIVER"])
        assertEquals("opengl32=n", wglPlan.spec.env["WINEDLLOVERRIDES"])
    }

    @Test
    fun `media manifest sets GStreamer plugin path and registry cache dir`() = runTest {
        val lib = paths.runtime(RUNTIME)
        val withoutMedia = InstalledRuntime(manifest(), lib)
        val withMedia =
            InstalledRuntime(
                manifest().copy(
                    media = app.amphora.sdk.engine.MediaInfo(
                        gstreamerVersion = "1.26.1",
                        ffmpegVersion = "7.1.1",
                        pluginDir = "lib/gstreamer-1.0",
                    ),
                ),
                lib,
            )
        val mediaPlanner = planner(recipe(Component.Wine, Component.Media))

        val plainPlan = mediaPlanner.plan(LaunchTarget.Play(game()), withoutMedia, NOW)
        assertNull(plainPlan.spec.env["GST_PLUGIN_SYSTEM_PATH_1_0"])
        assertNull(plainPlan.spec.env["WINE_GST_REGISTRY_DIR"])

        val mediaPlan = mediaPlanner.plan(LaunchTarget.Play(game()), withMedia, NOW)
        assertEquals(File(lib, "lib/gstreamer-1.0").path, mediaPlan.spec.env["GST_PLUGIN_SYSTEM_PATH_1_0"])
        assertEquals(mediaPlan.cacheDir.path, mediaPlan.spec.env["WINE_GST_REGISTRY_DIR"])
    }

    @Test
    fun `broken icu forwarder is disabled automatically when icuuc68 is absent`() = runTest {
        val win64 = File(runtime.dir, "lib/wine/aarch64-windows").apply { mkdirs() }
        File(win64, "icu.dll").writeText("MZ")

        val disabled = planner().plan(LaunchTarget.Play(game()), runtime, NOW)
        assertEquals("icu=", disabled.spec.env["WINEDLLOVERRIDES"])

        File(win64, "icuuc68.dll").writeText("MZ")
        val enabled = planner().plan(LaunchTarget.Play(game()), runtime, NOW)
        assertNull(enabled.spec.env["WINEDLLOVERRIDES"])
    }

    /** A planner over the same stored settings as [settings], for [recipe]. */
    private fun planner(
        recipe: Recipe = recipe(),
        mounts: List<DriveMount> = PrefixDrives.assign(primaryStorage, listOf(sdCardStorage)),
    ): SessionPlanner {
        val prefixes = PrefixStore(paths, recipe, EmptyCoroutineContext)
        return SessionPlanner(paths, recipe, prefixes, SettingsRepository(store, recipe), drives = {
            mounts
        }) { SCREEN }
    }

    private fun game(
        title: String = "Hollow Knight",
        exe: File = File(gameDir, "Game.exe").apply { if (!exists()) writeText("MZ") },
        arch: PeArch = PeArch.Arm64,
        appId: Long? = null,
        prefixId: String = Game.DEFAULT_PREFIX,
    ) = Game(
        id = "g1",
        title = title,
        exePath = exe.path,
        exeSha256 = "0".repeat(64),
        exeSize = exe.length(),
        arch = arch,
        detectedAppId = appId,
        addedAt = 0,
        prefixId = prefixId,
    )

    private fun recipe(vararg components: Component = arrayOf(Component.Wine)) = Recipe(
        format = Recipe.FORMAT,
        id = "test",
        runtime = RuntimeArtifact(RUNTIME, "https://example.invalid/$RUNTIME.tar.gz", "0".repeat(64), 1, 1, 1),
        components = components.toSet(),
    )

    private fun manifest() = RuntimeManifest(
        format = RuntimeManifest.FORMAT,
        name = RUNTIME,
        abi = "arm64-v8a",
        minSdk = 28,
        wine = WineInfo("11.0", "0", "wine-11.0", listOf("x86_64")),
        loader = "lib/wine/aarch64-unix/wine",
        server = "bin/wineserver",
        libraryPath = listOf("lib", "lib/wine/aarch64-unix"),
        files = 1,
        bytes = 1,
    )

    private companion object {
        const val RUNTIME = "amphora-wine-11.0-test"
        const val NOW = 1_762_655_400_000L
        val SCREEN = ScreenSize(1904, 3040)
    }
}
