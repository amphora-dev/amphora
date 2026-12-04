package app.amphora

import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import app.amphora.sdk.AmphoraSdk
import app.amphora.sdk.engine.DeviceInfo
import app.amphora.sdk.engine.RuntimeState
import app.amphora.sdk.engine.Support
import app.amphora.sdk.library.AddResult
import app.amphora.sdk.library.Game
import app.amphora.sdk.session.LaunchResult
import app.amphora.sdk.session.LaunchTarget
import app.amphora.sdk.session.SessionPhase
import app.amphora.sdk.session.SessionState
import app.amphora.sdk.settings.SettingsCatalog
import java.io.File
import java.util.zip.ZipInputStream
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters

/**
 * Multi-device cloud matrix test for Firebase Test Lab (FTL) and physical devices:
 *
 * - Layer 1 ([a_layer1_uiAndDeviceProbe]): probes hardware via [AmphoraSdk.device],
 *   walks Library / Settings / System screens on the device's real form factor and
 *   Android version, and writes full-screen PNGs + `device-info.json` to
 *   `/sdcard/Android/data/app.amphora/files/ftl-out/`.
 * - Layer 2 ([b_layer2_runtimeWineAndTurnipSmoke]): installs the pinned runtime
 *   (from sideload if staged via `--other-files`, else downloads), verifies the tree,
 *   runs `hello64`/`hello32` (FEX + Wine) and on Adreno devices runs `vktest-arm64`,
 *   `vktest64`, `vktest32`, plus windowed `vktest64 --window` (Turnip WSI swapchain),
 *   saves all program/session logs + post-install UI screenshots, and writes `summary.json`.
 *
 * Uses only the public `:sdk` API and UIAutomator so it never depends on internal SDK symbols
 * or Compose idling heuristics across multi-process `:wine` launches.
 */
@RunWith(AndroidJUnit4::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class CloudMatrixTest {
    private lateinit var context: Context
    private lateinit var device: UiDevice
    private lateinit var sdk: AmphoraSdk
    private lateinit var outDir: File
    private lateinit var logsDir: File

    @Before
    fun setUp() {
        val inst = InstrumentationRegistry.getInstrumentation()
        context = inst.targetContext
        device = UiDevice.getInstance(inst)
        sdk = AmphoraSdk.get(context)
        val ext = context.getExternalFilesDir(null) ?: error("External files dir unavailable")
        outDir = File(ext, "ftl-out").apply { mkdirs() }
        logsDir = File(outDir, "logs").apply { mkdirs() }
    }

    @Test
    fun a_layer1_uiAndDeviceProbe() {
        val info = runBlocking { sdk.device() }
        val dump = info.toDump()
        File(outDir, "device-info.json").writeText(JSON.encodeToString(DeviceDump.serializer(), dump))
        Log.i(TAG, "Device: ${dump.manufacturer} ${dump.model} API ${dump.sdk} GPU=${dump.gpu} support=${dump.support}")

        launchMainActivity {
            waitForUi(1_500)
            snap("01_library_empty.png")

            // Navigate to Settings tab.
            val settingsLabel = context.getString(R.string.tab_settings)
            tapTab(settingsLabel)
            waitForUi(1_000)
            snap("02_settings.png")

            // Open a setting inspector sheet to verify portrait side-sheet ergonomics.
            val frameRateRow = device.wait(Until.findObject(By.text("Frame Rate")), 3_000)
            if (frameRateRow != null) {
                frameRateRow.click()
                waitForUi(800)
                snap("02b_settings_inspector.png")
                val doneBtn = device.wait(Until.findObject(By.text(context.getString(R.string.btn_done))), 2_000)
                if (doneBtn != null) doneBtn.click() else device.pressBack()
                waitForUi(600)
            }

            // Navigate to System tab (shows Runtime + Device probe cards).
            val systemLabel = context.getString(R.string.tab_system)
            tapTab(systemLabel)
            waitForUi(1_200)
            snap("03_system.png")

            // Scroll System screen to capture lower cards (Prefix, Storage, Language, About).
            swipeUp()
            waitForUi(800)
            snap("04_system_scrolled.png")

            // Return to Library tab cleanly.
            val libraryLabel = context.getString(R.string.tab_library)
            tapTab(libraryLabel)
            waitForUi(600)
        }
    }

    @Test
    fun b_layer2_runtimeWineAndTurnipSmoke() {
        val args = InstrumentationRegistry.getArguments()
        if (args.getString("ftlLayer") == "ui") {
            Log.i(TAG, "Skipping Layer 2 because ftlLayer=ui")
            return
        }

        val info = runBlocking { sdk.device() }
        val results = mutableListOf<CaseResult>()
        val runtimeStartMs = SystemClock.elapsedRealtime()

        // 1. Install and verify pinned runtime.
        val sideloaded =
            sdk.sideloadDir?.let { File(it, sdk.recipe.runtime.archiveName) }?.let {
                it.isFile && it.length() == sdk.recipe.runtime.size
            } == true
        Log.i(TAG, "Installing runtime ${sdk.recipe.runtime.name} (sideloaded=$sideloaded)")

        val runtimeError =
            runBlocking {
                sdk.runtime.refresh()
                val initial = sdk.runtime.state.first { it !is RuntimeState.Checking }
                if (initial !is RuntimeState.Ready) {
                    sdk.runtime.install()
                    val finalState =
                        withTimeout(300_000L) {
                            sdk.runtime.state.first { it is RuntimeState.Ready || it is RuntimeState.Failed }
                        }
                    if (finalState is RuntimeState.Failed) {
                        return@runBlocking "Runtime install failed: ${finalState.error}"
                    }
                }
                null
            }
        val runtimeMs = SystemClock.elapsedRealtime() - runtimeStartMs
        val verify = runBlocking { sdk.runtime.verify() }
        Log.i(TAG, "Runtime ready in ${runtimeMs}ms, verify=${verify.ok} (${verify.detail})")

        if (runtimeError != null || !verify.ok) {
            writeSummary(
                info = info,
                sideloaded = sideloaded,
                runtimeInstallMs = runtimeMs,
                runtimeVerifyOk = verify.ok,
                runtimeVerifySummary = runtimeError ?: verify.detail,
                cases = results,
            )
            assertTrue(runtimeError ?: "Runtime verify failed: ${verify.detail}", false)
        }

        // Optional Turnip HAL override staged by ftl-matrix.sh --turnip-so (dev/experiment only).
        val turnipOverride = File(context.getExternalFilesDir(null), "ftl-turnip.so")
        if (turnipOverride.isFile && turnipOverride.length() > 1024 * 1024) {
            val target =
                File(context.filesDir, "amphora/runtimes/${sdk.recipe.runtime.name}/lib/libvulkan_freedreno.so")
            check(target.isFile) { "Runtime Turnip HAL not found at ${target.path}" }
            // Runtime directories and files are installed read-only (0555/0444); temporarily unlock lib/ to swap.
            val libDir = checkNotNull(target.parentFile)
            libDir.setWritable(true, true)
            target.setWritable(true, true)
            try {
                turnipOverride.copyTo(target, overwrite = true)
                target.setReadable(true, false)
                target.setExecutable(true, false)
                target.setWritable(false, false)
            } finally {
                libDir.setWritable(false, false)
            }
            Log.i(TAG, "Replaced Turnip HAL with staged override (${turnipOverride.length()} bytes)")
        }

        // 2. Stage test executables from androidTest assets into internal app storage (zero FUSE/permission issues),
        //    falling back to external ftl-tests/ if present. Keep MainActivity foregrounded for Android 10-16 BAL.
        val testsDir = stageTestExecutables()
        launchMainActivity {
            waitForUi(1_000)

            // Always test FEX x86_64 + x86_32 translation (CPU-only, works even on non-Adreno).
            results += runWineCase(
                name = "hello64",
                exe = File(testsDir, "hello64.exe"),
                args = "-q",
                expectSelfExit = true,
                timeoutMs = 120_000L,
            )
            results += runWineCase(
                name = "hello32",
                exe = File(testsDir, "hello32.exe"),
                args = "-q",
                expectSelfExit = true,
                timeoutMs = 90_000L,
            )

            // Run Turnip Vulkan suite on Adreno GPUs; skip gracefully on Mali/non-Adreno.
            val extraEnv =
                buildList {
                    args.getString("ftlTuDebug")?.replace('+', ',')?.takeIf { it.isNotBlank() }?.let {
                        add("TU_DEBUG=$it")
                    }
                    args.getString("ftlFdFeatures")
                        ?.replace('+', ',')
                        ?.replace(':', '=')
                        ?.takeIf { it.isNotBlank() }
                        ?.let { add("FD_DEV_FEATURES=$it") }
                }.joinToString("\n").ifEmpty { null }
            if (extraEnv != null) {
                Log.i(TAG, "Applying extra Wine env to Vulkan/Heaven cases: ${extraEnv.replace('\n', ' ')}")
            }
            if (info.adreno != null) {
                results += runWineCase(
                    name = "vk-arm64",
                    exe = File(testsDir, "vktest-arm64.exe"),
                    args = "-q",
                    expectSelfExit = true,
                    timeoutMs = 90_000L,
                    extraEnv = extraEnv,
                )
                results += runWineCase(
                    name = "vk-x64",
                    exe = File(testsDir, "vktest64.exe"),
                    args = "-q",
                    expectSelfExit = true,
                    timeoutMs = 90_000L,
                    extraEnv = extraEnv,
                )
                results += runWineCase(
                    name = "vk-x86",
                    exe = File(testsDir, "vktest32.exe"),
                    args = "-q",
                    expectSelfExit = true,
                    timeoutMs = 90_000L,
                    extraEnv = extraEnv,
                )
                results += runWineCase(
                    name = "vk-x64-window",
                    exe = File(testsDir, "vktest64.exe"),
                    args = "--window --frames 240",
                    expectSelfExit = true,
                    timeoutMs = 90_000L,
                    screenshotName = "05_vktest_window.png",
                    extraEnv = extraEnv,
                )
                if (args.getString("ftlHeaven") == "1") {
                    val adreno = info.adreno ?: 0
                    if (adreno >= 700) {
                        results += runHeavenDx11(extraEnv = extraEnv)
                    } else {
                        val reason = "SKIPPED: Adreno $adreno below D4 threshold (7xx/8xx)"
                        results += CaseResult("heaven-dx11", status = "SKIP", durationMs = 0L, detail = reason)
                    }
                }
            } else {
                val reason = "SKIPPED: non-Adreno GPU (${info.gpu ?: "unknown"})"
                Log.i(TAG, reason)
                results += CaseResult("vk-suite", status = "SKIP", durationMs = 0L, detail = reason)
            }

            // 3. Capture post-install populated UI screenshots across all remaining portrait screens.
            waitForUi(1_200)
            snap("06_library_ready.png")

            // Open Hero game details (portrait Hero + ActiveProfileStrip + File/Prefix panels).
            val detailsBtn = device.wait(
                Until.findObject(By.text(context.getString(R.string.library_hero_details))),
                3_000,
            )
            if (detailsBtn != null) {
                detailsBtn.click()
                waitForUi(1_000)
                snap("06b_game_detail.png")
                swipeUp()
                waitForUi(700)
                snap("06c_game_detail_scrolled.png")
                device.pressBack()
                waitForUi(800)
            }

            // Open Add Game file picker on portrait.
            val addBtn = device.wait(Until.findObject(By.text(context.getString(R.string.btn_add))), 3_000)
            if (addBtn != null) {
                addBtn.click()
                waitForUi(1_000)
                snap("06d_add_game.png")
                device.pressBack()
                waitForUi(800)
            }

            tapTab(context.getString(R.string.tab_system))
            waitForUi(1_200)
            snap("07_system_ready.png")

            // Scroll System to find View Logs button (below the fold on portrait phones).
            var logsButton = device.wait(Until.findObject(By.text(context.getString(R.string.btn_view_logs))), 1_500)
            repeat(3) {
                if (logsButton == null) {
                    swipeUp()
                    waitForUi(500)
                    logsButton =
                        device.wait(Until.findObject(By.text(context.getString(R.string.btn_view_logs))), 1_000)
                }
            }
            if (logsButton != null) {
                logsButton.click()
                waitForUi(1_000)
                snap("08_logs.png")
            }
        }

        writeSummary(
            info = info,
            sideloaded = sideloaded,
            runtimeInstallMs = runtimeMs,
            runtimeVerifyOk = verify.ok,
            runtimeVerifySummary = verify.detail,
            cases = results,
        )

        val failed = results.filter { it.status == "FAIL" }
        val summaryLine = results.joinToString(" | ") { "${it.name}=${it.status}(${it.durationMs}ms)" }
        Log.i(TAG, "Matrix summary: $summaryLine")

        // Adreno 6xx is officially marked Unsupported by Amphora (D4: 7xx/8xx), so only enforce
        // strict Vulkan pass on Adreno >= 700; always enforce hello64/hello32 on every device.
        val blockingFailures =
            failed.filter { case ->
                !case.name.startsWith("vk-") || (info.adreno != null && info.adreno!! >= 700)
            }
        assertTrue(
            "Cloud matrix failures: ${blockingFailures.joinToString("; ") { "${it.name}: ${it.detail}" }}",
            blockingFailures.isEmpty(),
        )
    }

    private fun launchMainActivity(block: () -> Unit) {
        // Launch via shell `am start` (uid 2000) instead of ActivityScenario.launch() so OEM
        // background-start guards (e.g. Xiaomi HyperOS OP_BACKGROUND_START_ACTIVITY, result code=102)
        // do not abort the instrumentation runner's startActivity() before any Activity is foregrounded.
        val out =
            device.executeShellCommand(
                "am start -W -a android.intent.action.MAIN -c android.intent.category.LAUNCHER " +
                    "-f 0x10008000 -n ${context.packageName}/${MainActivity::class.java.name}",
            )
        Log.i(TAG, "am start MainActivity: ${out.trim().replace("\n", " | ")}")
        check(device.wait(Until.hasObject(By.pkg(context.packageName).depth(0)), 15_000L)) {
            "MainActivity did not reach foreground within 15s (am start output: $out)"
        }
        try {
            block()
        } finally {
            device.pressHome()
            waitForUi(400)
        }
    }

    private fun runWineCase(
        name: String,
        exe: File,
        args: String,
        expectSelfExit: Boolean,
        timeoutMs: Long,
        screenshotName: String? = null,
        extraEnv: String? = null,
    ): CaseResult {
        val t0 = SystemClock.elapsedRealtime()
        if (!exe.isFile || exe.length() == 0L) {
            return CaseResult(name, status = "FAIL", durationMs = 0L, detail = "missing exe: ${exe.path}")
        }

        val reportFile = File(context.cacheDir, "ftl_$name.log").apply { delete() }
        val wineLogPath = "Z:" + reportFile.canonicalPath.replace('/', '\\')
        val fullArgs = listOf(args, "--log", wineLogPath).filter { it.isNotEmpty() }.joinToString(" ")

        return runBlocking {
            var sessionId: String? = null
            // Keep SessionController's WhileSubscribed ticker active while SessionActivity covers MainActivity.
            val watcher = launch { sdk.sessions.state.collect {} }
            try {
                sdk.sessions.end()
                sdk.library.games.filterNotNull().first()
                val game = addOrGetGame(exe)
                sdk.settings.resetGame(game)
                sdk.settings.setGame(game, SettingsCatalog.ARGS, fullArgs)?.let { err ->
                    return@runBlocking CaseResult(name, "FAIL", elapsed(t0), "set args failed: $err")
                }
                if (extraEnv != null) {
                    sdk.settings.setGame(game, SettingsCatalog.ENV, extraEnv)
                }

                when (val launched = sdk.sessions.launch(LaunchTarget.Play(game))) {
                    is LaunchResult.Started -> sessionId = launched.sessionId
                    is LaunchResult.Busy ->
                        return@runBlocking CaseResult(name, "FAIL", elapsed(t0), "busy: ${launched.session.title}")
                    LaunchResult.RuntimeNotReady ->
                        return@runBlocking CaseResult(name, "FAIL", elapsed(t0), "runtime not ready")
                    is LaunchResult.Failed ->
                        return@runBlocking CaseResult(name, "FAIL", elapsed(t0), "launch failed: ${launched.message}")
                }

                val deadline = SystemClock.elapsedRealtime() + timeoutMs
                var verdictLine: String? = null
                var shotTaken = false
                var sawLive = false
                var runningSince = 0L

                while (SystemClock.elapsedRealtime() < deadline) {
                    val st = sdk.sessions.state.value
                    if (st is SessionState.Live && st.session.id == sessionId) {
                        sawLive = true
                        if (screenshotName != null && !shotTaken && st.session.phase == SessionPhase.Running) {
                            if (runningSince == 0L) runningSince = SystemClock.elapsedRealtime()
                            if (SystemClock.elapsedRealtime() - runningSince >= 1_500L) {
                                snap(screenshotName)
                                shotTaken = true
                            }
                        }
                    }

                    if (reportFile.isFile) {
                        val lines = reportFile.readLines()
                        verdictLine = lines.lastOrNull { VERDICT_REGEX.containsMatchIn(it.trim()) }?.trim()
                        if (verdictLine != null) break
                    }

                    val endedOurs =
                        st is SessionState.Idle && (sawLive || st.last?.id == sessionId)
                    if (endedOurs) {
                        delay(400L)
                        if (reportFile.isFile) {
                            verdictLine =
                                reportFile.readLines().lastOrNull { VERDICT_REGEX.containsMatchIn(it.trim()) }?.trim()
                        }
                        break
                    }
                    delay(250L)
                }

                if (screenshotName != null && !shotTaken) {
                    snap(screenshotName)
                }

                var exitedBySelf = false
                if (verdictLine != null && expectSelfExit) {
                    val exitDeadline = SystemClock.elapsedRealtime() + 20_000L
                    while (SystemClock.elapsedRealtime() < exitDeadline) {
                        val st = sdk.sessions.state.value
                        if (st is SessionState.Idle && (sawLive || st.last?.id == sessionId)) {
                            exitedBySelf = true
                            break
                        }
                        delay(250L)
                    }
                }

                val reportText = if (reportFile.isFile) reportFile.readText() else ""
                if (reportText.isNotEmpty()) {
                    File(logsDir, "$name-report.log").writeText(reportText)
                }

                val vkLine =
                    reportText.lineSequence()
                        .map { it.trim() }
                        .firstOrNull { it.contains("Vulkan ", ignoreCase = true) }

                val ok =
                    verdictLine != null &&
                        (verdictLine.startsWith("PASS") || verdictLine.startsWith("RESULT PASS")) &&
                        (!expectSelfExit || exitedBySelf)

                val detail =
                    buildString {
                        append(verdictLine ?: "no verdict within ${timeoutMs / 1000}s")
                        if (expectSelfExit && verdictLine != null && !exitedBySelf) {
                            append(" (did not self-exit within 20s)")
                        }
                        if (vkLine != null) {
                            append(" | ")
                            append(vkLine)
                        }
                    }

                CaseResult(
                    name = name,
                    status = if (ok) "PASS" else "FAIL",
                    durationMs = elapsed(t0),
                    detail = detail,
                )
            } catch (e: Exception) {
                CaseResult(name, "FAIL", elapsed(t0), "${e.javaClass.simpleName}: ${e.message}")
            } finally {
                runCatching { sdk.sessions.end() }
                watcher.cancel()
                sessionId?.let { id ->
                    runCatching {
                        val src = sdk.logs.file(id)
                        if (src.isFile) src.copyTo(File(logsDir, "$name-session.log"), overwrite = true)
                    }
                }
                delay(500L)
            }
        }
    }

    private fun runHeavenDx11(extraEnv: String? = null): CaseResult {
        val t0 = SystemClock.elapsedRealtime()
        val ext = context.getExternalFilesDir(null)
            ?: return CaseResult("heaven-dx11", "FAIL", 0L, "external files dir unavailable")
        val zipFile = File(ext, "heaven.zip")
        if (!zipFile.isFile || zipFile.length() == 0L) {
            return CaseResult("heaven-dx11", "FAIL", 0L, "missing heaven.zip at ${zipFile.path}")
        }
        val heavenDir = File(context.filesDir, "bench/heaven")
        val exe = File(heavenDir, "bin/Heaven.exe")
        if (!exe.isFile) {
            Log.i(TAG, "Unzipping ${zipFile.path} (${zipFile.length()} B) -> ${heavenDir.path}")
            heavenDir.mkdirs()
            unzipTo(zipFile, heavenDir)
        }
        if (!exe.isFile) {
            return CaseResult("heaven-dx11", "FAIL", elapsed(t0), "bin/Heaven.exe missing after unzip")
        }
        val logHtml = File(heavenDir, "bin/log.html").apply { delete() }
        val heavenArgs =
            "-data_path ../ -engine_config ../data/heaven_4.0.cfg -system_script heaven/unigine.cpp " +
                "-video_app direct3d11 -video_mode -1 -video_width 1280 -video_height 720 -video_fullscreen 1 " +
                "-sound_app openal -extern_define \",RELEASE,LANGUAGE_EN,QUALITY_HIGH,TESSELLATION_NORMAL\""

        return runBlocking {
            var sessionId: String? = null
            val watcher = launch { sdk.sessions.state.collect {} }
            try {
                sdk.sessions.end()
                sdk.library.games.filterNotNull().first()
                val game = addOrGetGame(exe)
                sdk.settings.resetGame(game)
                sdk.settings.setGame(game, SettingsCatalog.ARGS, heavenArgs)?.let { err ->
                    return@runBlocking CaseResult("heaven-dx11", "FAIL", elapsed(t0), "set args failed: $err")
                }
                sdk.settings.setGame(game, SettingsCatalog.HUD, "detail")
                sdk.settings.setGame(game, "display.frameRate", "game")
                if (extraEnv != null) {
                    sdk.settings.setGame(game, SettingsCatalog.ENV, extraEnv)
                }

                when (val launched = sdk.sessions.launch(LaunchTarget.Play(game))) {
                    is LaunchResult.Started -> sessionId = launched.sessionId
                    is LaunchResult.Busy ->
                        return@runBlocking CaseResult(
                            "heaven-dx11",
                            "FAIL",
                            elapsed(t0),
                            "busy: ${launched.session.title}",
                        )
                    LaunchResult.RuntimeNotReady ->
                        return@runBlocking CaseResult("heaven-dx11", "FAIL", elapsed(t0), "runtime not ready")
                    is LaunchResult.Failed ->
                        return@runBlocking CaseResult(
                            "heaven-dx11",
                            "FAIL",
                            elapsed(t0),
                            "launch failed: ${launched.message}",
                        )
                }

                // Wait for SessionActivity to reach Running, then hold 50s while capturing 3D DX11 frames.
                val startDeadline = SystemClock.elapsedRealtime() + 60_000L
                var sawLive = false
                var runningSince = 0L
                while (SystemClock.elapsedRealtime() < startDeadline) {
                    val st = sdk.sessions.state.value
                    if (st is SessionState.Live && st.session.id == sessionId) {
                        sawLive = true
                        if (st.session.phase == SessionPhase.Running) {
                            runningSince = SystemClock.elapsedRealtime()
                            break
                        }
                    }
                    if (st is SessionState.Idle && (sawLive || st.last?.id == sessionId)) {
                        break
                    }
                    delay(250L)
                }

                val shotMarks = listOf(
                    15_000L to "10_heaven_15s.png",
                    30_000L to "11_heaven_30s.png",
                    45_000L to "12_heaven_45s.png",
                )
                val taken = mutableSetOf<String>()
                var exitedEarly = false
                if (runningSince > 0L) {
                    val runEnd = runningSince + 50_000L
                    while (SystemClock.elapsedRealtime() < runEnd) {
                        val st = sdk.sessions.state.value
                        if (st is SessionState.Idle && (sawLive || st.last?.id == sessionId)) {
                            exitedEarly = true
                            break
                        }
                        val runElapsed = SystemClock.elapsedRealtime() - runningSince
                        for ((markMs, shotFile) in shotMarks) {
                            if (runElapsed >= markMs && shotFile !in taken) {
                                snap(shotFile)
                                taken += shotFile
                            }
                        }
                        delay(500L)
                    }
                }

                val html = if (logHtml.isFile) logHtml.readText() else ""
                if (html.isNotEmpty()) {
                    File(logsDir, "heaven-log.html").writeText(html)
                }
                val hasD3d11 =
                    html.contains("Direct3D11", ignoreCase = true) || html.contains("D3D11", ignoreCase = true)
                val hasFatal = html.contains("""class="f"""")
                val gpuMatch =
                    Regex("""GPU:\s*([^<\n]+)""").find(html)?.groupValues?.get(1)?.trim()
                        ?: Regex("""Renderer:\s*([^<\n]+)""").find(html)?.groupValues?.get(1)?.trim()

                val ok = runningSince > 0L && !exitedEarly && hasD3d11 && !hasFatal && taken.isNotEmpty()
                val detail =
                    buildString {
                        if (ok) {
                            append("DX11 3D running (${taken.size} shots)")
                        } else {
                            append(
                                "failed (running=${runningSince > 0L}, earlyExit=$exitedEarly, " +
                                    "d3d11=$hasD3d11, fatal=$hasFatal)",
                            )
                        }
                        if (gpuMatch != null) append(" | $gpuMatch")
                    }
                CaseResult("heaven-dx11", if (ok) "PASS" else "FAIL", elapsed(t0), detail)
            } catch (e: Exception) {
                CaseResult("heaven-dx11", "FAIL", elapsed(t0), "${e.javaClass.simpleName}: ${e.message}")
            } finally {
                runCatching { sdk.sessions.end() }
                watcher.cancel()
                sessionId?.let { id ->
                    runCatching {
                        val src = sdk.logs.file(id)
                        if (src.isFile) src.copyTo(File(logsDir, "heaven-session.log"), overwrite = true)
                    }
                }
                delay(500L)
            }
        }
    }

    private fun unzipTo(zipFile: File, targetDir: File) {
        val canonicalTarget = targetDir.canonicalPath + File.separator
        val buffer = ByteArray(64 * 1024)
        ZipInputStream(zipFile.inputStream().buffered()).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                val outFile = File(targetDir, entry.name)
                check(outFile.canonicalPath.startsWith(canonicalTarget)) { "Zip path traversal: ${entry.name}" }
                if (entry.isDirectory) {
                    outFile.mkdirs()
                } else {
                    outFile.parentFile?.mkdirs()
                    outFile.outputStream().use { out ->
                        while (true) {
                            val n = zis.read(buffer)
                            if (n <= 0) break
                            out.write(buffer, 0, n)
                        }
                    }
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
    }

    private suspend fun addOrGetGame(exe: File): Game = when (val added = sdk.library.add(exe)) {
        is AddResult.Added -> added.game
        is AddResult.AlreadyAdded -> added.game
        is AddResult.Rejected -> error("Could not add ${exe.name}: ${added.reason}")
    }

    private fun stageTestExecutables(): File {
        val dstDir = File(context.filesDir, "ftl-tests").apply { mkdirs() }
        val testAssets = InstrumentationRegistry.getInstrumentation().context.assets
        val names = listOf("hello64.exe", "hello32.exe", "vktest-arm64.exe", "vktest64.exe", "vktest32.exe")
        val extFallbackDir = context.getExternalFilesDir(null)?.let { File(it, "ftl-tests") }
        for (name in names) {
            val dst = File(dstDir, name)
            val copiedFromAsset =
                runCatching {
                    testAssets.open("ftl-tests/$name").use { input ->
                        dst.outputStream().use { output -> input.copyTo(output) }
                    }
                    true
                }.getOrDefault(false)
            if (!copiedFromAsset && extFallbackDir != null) {
                val extFile = File(extFallbackDir, name)
                if (extFile.isFile && extFile.length() > 0L) {
                    extFile.copyTo(dst, overwrite = true)
                }
            }
            Log.i(TAG, "Staged test exe $name -> ${dst.path} (${dst.length()} B, asset=$copiedFromAsset)")
        }
        return dstDir
    }

    private fun tapTab(label: String) {
        val obj = device.wait(Until.findObject(By.text(label)), 8_000)
        assertTrue("Expected tab '$label' on screen", obj != null)
        obj!!.click()
    }

    private fun swipeUp() {
        val w = device.displayWidth
        val h = device.displayHeight
        device.swipe(w / 2, (h * 0.78f).toInt(), w / 2, (h * 0.22f).toInt(), 20)
    }

    private fun waitForUi(ms: Long) {
        device.waitForIdle(2_000)
        SystemClock.sleep(ms)
    }

    private fun snap(fileName: String) {
        val dst = File(outDir, fileName)
        val ok = device.takeScreenshot(dst)
        Log.i(TAG, "Screenshot $fileName ok=$ok (${dst.length()} B)")
    }

    private fun writeSummary(
        info: DeviceInfo,
        sideloaded: Boolean,
        runtimeInstallMs: Long,
        runtimeVerifyOk: Boolean,
        runtimeVerifySummary: String,
        cases: List<CaseResult>,
    ) {
        val summary =
            MatrixSummary(
                device = info.toDump(),
                recipeId = sdk.recipe.id,
                runtimeName = sdk.recipe.runtime.name,
                runtimeSideloaded = sideloaded,
                runtimeInstallMs = runtimeInstallMs,
                runtimeVerifyOk = runtimeVerifyOk,
                runtimeVerifySummary = runtimeVerifySummary,
                cases = cases,
            )
        File(outDir, "summary.json").writeText(JSON.encodeToString(MatrixSummary.serializer(), summary))
    }

    private fun DeviceInfo.toDump(): DeviceDump = DeviceDump(
        manufacturer = manufacturer,
        model = model,
        device = Build.DEVICE,
        soc = soc,
        gpu = gpu,
        adreno = adreno,
        android = android,
        sdk = sdk,
        kernel = kernel,
        pageSize = pageSize,
        totalRamMb = totalRam / (1024 * 1024),
        storageFreeMb = storageFree / (1024 * 1024),
        displayWidth = device.displayWidth,
        displayHeight = device.displayHeight,
        abis = abis,
        support =
        when (val s = support) {
            Support.Supported -> "Supported"
            is Support.Untested -> "Untested: ${s.reason}"
            is Support.Unsupported -> "Unsupported: ${s.reason}"
        },
    )

    private fun elapsed(t0: Long): Long = SystemClock.elapsedRealtime() - t0

    @Serializable
    private data class DeviceDump(
        val manufacturer: String,
        val model: String,
        val device: String,
        val soc: String?,
        val gpu: String?,
        val adreno: Int?,
        val android: String,
        val sdk: Int,
        val kernel: String,
        val pageSize: Long,
        val totalRamMb: Long,
        val storageFreeMb: Long,
        val displayWidth: Int,
        val displayHeight: Int,
        val abis: List<String>,
        val support: String,
    )

    @Serializable
    private data class CaseResult(val name: String, val status: String, val durationMs: Long, val detail: String)

    @Serializable
    private data class MatrixSummary(
        val device: DeviceDump,
        val recipeId: String,
        val runtimeName: String,
        val runtimeSideloaded: Boolean,
        val runtimeInstallMs: Long,
        val runtimeVerifyOk: Boolean,
        val runtimeVerifySummary: String,
        val cases: List<CaseResult>,
    )

    private companion object {
        const val TAG = "AmphoraCloudMatrix"
        val VERDICT_REGEX = Regex("""^(RESULT (PASS|FAIL)|PASS \(|FAIL \(|PASSED|FAILED)""")
        val JSON = Json { prettyPrint = true }
    }
}
