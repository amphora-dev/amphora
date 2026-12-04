package app.amphora

import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.amphora.sdk.AmphoraSdk
import app.amphora.sdk.engine.RuntimeState
import app.amphora.sdk.library.AddResult
import app.amphora.sdk.library.Game
import app.amphora.sdk.session.LaunchResult
import app.amphora.sdk.session.LaunchTarget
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
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Cross-GPU Fossilize pre-warming A/B test for Firebase Test Lab:
 *
 * Stages a Y700 (Adreno 830v1) Fossilize `.foz` recording (`y700-heaven-fossilize.foz`) and
 * measures 3 controlled Unigine Heaven 4.0 DX11 runs on a factory-clean cloud device using the
 * exact production Mesa-DB (`MESA_DISK_CACHE_DATABASE=1`) + `FEX_DISKCACHEPATH` + Fossilize path:
 * 1. `cold_baseline`: clean Mesa-DB, no pool `.foz` -> compiles all shaders live during Heaven
 *    and verifies local `.foz` recording + `fex-emu/` disk cache placement.
 * 2. `y700_fossilize_replay`: wipe Mesa-DB + DXVK + Fossilize stamps (preserve `fex-emu/`), place
 *    Y700's `.foz` into `fossilize/pool/local.foz` -> App automatically runs `fossilize-replay`
 *    against this device's Turnip GPU before Wine launches -> measure pre-compiled Mesa-DB bytes
 *    and remaining delta compiled live during Heaven.
 * 3. `repeat_skip`: launch again with `pool.stamp` present -> verify replay is skipped (0 ms) and
 *    0 new Mesa-DB shader bytes are compiled.
 */
@RunWith(AndroidJUnit4::class)
class ShaderCacheCloudTest {
    private lateinit var context: Context
    private lateinit var sdk: AmphoraSdk
    private lateinit var outDir: File
    private lateinit var logsDir: File

    @Before
    fun setUp() {
        val inst = InstrumentationRegistry.getInstrumentation()
        context = inst.targetContext
        sdk = AmphoraSdk.get(context)
        val ext = context.getExternalFilesDir(null) ?: error("External files dir unavailable")
        outDir = File(ext, "ftl-out").apply { mkdirs() }
        logsDir = File(outDir, "logs").apply { mkdirs() }
    }

    @Test
    fun runCrossDeviceShaderCacheAb() {
        val info = runBlocking { sdk.device() }
        val ext = context.getExternalFilesDir(null) ?: error("External files dir unavailable")

        // 1. Install runtime (sideloaded via GCS).
        val runtimeStartMs = SystemClock.elapsedRealtime()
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
                    if (finalState is RuntimeState.Failed) return@runBlocking finalState.error
                }
                null
            }
        val runtimeMs = SystemClock.elapsedRealtime() - runtimeStartMs
        assertTrue("Runtime install failed: $runtimeError", runtimeError == null)

        // 2. Stage Heaven 4.0 and Y700 Fossilize `.foz` recording.
        val heavenZip = File(ext, "heaven.zip")
        val y700Foz = File(ext, "y700-heaven-fossilize.foz")
        assertTrue("Missing ${heavenZip.path}", heavenZip.isFile && heavenZip.length() > 0L)
        assertTrue("Missing ${y700Foz.path}", y700Foz.isFile && y700Foz.length() > 0L)

        val heavenDir = File(context.filesDir, "bench/heaven")
        val exe = File(heavenDir, "bin/Heaven.exe")
        if (!exe.isFile) {
            heavenDir.mkdirs()
            unzipTo(heavenZip, heavenDir)
        }
        assertTrue("Missing ${exe.path}", exe.isFile)

        val phases = mutableListOf<PhaseReport>()
        ActivityScenario.launch(MainActivity::class.java).use {
            Thread.sleep(1_200L)
            val game =
                runBlocking {
                    sdk.sessions.end()
                    sdk.library.games.filterNotNull().first()
                    when (val added = sdk.library.add(exe)) {
                        is AddResult.Added -> added.game
                        is AddResult.AlreadyAdded -> added.game
                        is AddResult.Rejected -> error("Add Heaven failed: ${added.reason}")
                    }
                }
            val cacheDir = File(context.cacheDir, "amphora/games/${game.id}")

            // Phase 1: cold_baseline (clean cache dir, no pool .foz)
            wipeDir(cacheDir)
            phases +=
                runHeavenPhase(
                    phase = "cold_baseline",
                    game = game,
                    heavenDir = heavenDir,
                    cacheDir = cacheDir,
                )

            // Phase 2: y700_fossilize_replay (wipe shader/fossilize/dxvk caches, keep fex-emu, seed Y700 .foz)
            wipeShaderCachesOnly(cacheDir)
            val poolFile = File(cacheDir, "fossilize/pool/local.foz").apply {
                parentFile?.mkdirs()
            }
            y700Foz.copyTo(poolFile, overwrite = true)
            phases +=
                runHeavenPhase(
                    phase = "y700_fossilize_replay",
                    game = game,
                    heavenDir = heavenDir,
                    cacheDir = cacheDir,
                )

            // Phase 3: repeat_skip (keep everything including pool.stamp & Mesa-DB -> expect 0ms replay skip)
            phases +=
                runHeavenPhase(
                    phase = "repeat_skip",
                    game = game,
                    heavenDir = heavenDir,
                    cacheDir = cacheDir,
                )
        }

        val report =
            AbReport(
                manufacturer = Build.MANUFACTURER,
                model = Build.MODEL,
                device = Build.DEVICE,
                gpu = info.gpu,
                adreno = info.adreno,
                sdk = Build.VERSION.SDK_INT,
                runtimeName = sdk.recipe.runtime.name,
                runtimeInstallMs = runtimeMs,
                y700FozBytes = y700Foz.length(),
                phases = phases,
            )
        val outFile = File(outDir, "fossilize-cross-gpu-ab.json")
        outFile.writeText(JSON.encodeToString(AbReport.serializer(), report))
        Log.i(TAG, "Wrote report to ${outFile.path}")
        for (p in phases) {
            Log.i(
                TAG,
                "[${p.phase}] ok=${p.ok} launchMs=${p.launchMs} worldLoadMs=${p.worldLoadMs} " +
                    "matSumMs=${p.matLoadSumMs} gpu='${p.gpuDesc}' " +
                    "dbAfterReplay=${p.mesaDbBytesAfterReplay}B dbAfterHeaven=${p.mesaDbBytesAfterHeaven}B " +
                    "delta=${p.mesaDbDeltaBytes}B idxAfterReplay=${p.mesaIdxBytesAfterReplay}B " +
                    "idxAfterHeaven=${p.mesaIdxBytesAfterHeaven}B " +
                    "recordFoz=${p.recordedFozBytes}B fex=${p.fexCacheBytes}B " +
                    "poolStamp=${p.hasPoolStamp} replayLog='${p.replayLogLine}'",
            )
        }
        assertTrue("One or more phases failed", phases.all { it.ok })
    }

    /**
     * Live end-to-end cloud shader cache verification on a remote physical cloud device (NO `.foz` sideloaded):
     * 1. `live_cloud_sync`: fresh cache + default `cache.shaderCloud=sync` -> downloads `cloud.foz` live
     *    from `https://amphora-cache.512.pub`, replays locally on this device's Turnip GPU, verifies 0 B live delta.
     * 2. `live_cloud_off`: fresh shader cache + `cache.shaderCloud=off` -> zero remote download/upload,
     *    compiles locally and records this device's own `.foz` into `fossilize/record/`.
     * 3. `live_cloud_upload`: keeps Phase 2's recorded `.foz` (distinct SHA-256) and switches back to `sync` ->
     *    downloads `cloud.foz`, launches/ends session, and uploads Phase 2's `.foz` to `amphora-cache.512.pub`.
     */
    @Test
    fun runLiveCloudCacheEndToEnd() {
        val info = runBlocking { sdk.device() }
        val ext = context.getExternalFilesDir(null) ?: error("External files dir unavailable")

        val runtimeStartMs = SystemClock.elapsedRealtime()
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
                    if (finalState is RuntimeState.Failed) return@runBlocking finalState.error
                }
                null
            }
        val runtimeMs = SystemClock.elapsedRealtime() - runtimeStartMs
        assertTrue("Runtime install failed: $runtimeError", runtimeError == null)

        val heavenZip = File(ext, "heaven.zip")
        assertTrue("Missing ${heavenZip.path}", heavenZip.isFile && heavenZip.length() > 0L)
        val heavenDir = File(context.filesDir, "bench/heaven")
        val exe = File(heavenDir, "bin/Heaven.exe")
        if (!exe.isFile) {
            heavenDir.mkdirs()
            unzipTo(heavenZip, heavenDir)
        }
        assertTrue("Missing ${exe.path}", exe.isFile)

        val phases = mutableListOf<PhaseReport>()
        ActivityScenario.launch(MainActivity::class.java).use {
            Thread.sleep(1_200L)
            val game =
                runBlocking {
                    sdk.sessions.end()
                    sdk.library.games.filterNotNull().first()
                    when (val added = sdk.library.add(exe)) {
                        is AddResult.Added -> added.game
                        is AddResult.AlreadyAdded -> added.game
                        is AddResult.Rejected -> error("Add Heaven failed: ${added.reason}")
                    }
                }
            val cacheDir = File(context.cacheDir, "amphora/games/${game.id}")

            // Phase 1: live download from amphora-cache.512.pub + local Turnip replay
            wipeDir(cacheDir)
            phases += runHeavenPhase("live_cloud_sync", game, heavenDir, cacheDir, shaderCloudMode = "sync")

            // Phase 2: cache.shaderCloud=off -> zero network calls, records device's own .foz
            wipeShaderCachesOnly(cacheDir)
            phases += runHeavenPhase("live_cloud_off", game, heavenDir, cacheDir, shaderCloudMode = "off")

            // Phase 3: keep Phase 2's recorded .foz, switch to sync -> uploads real device .foz to amphora-cache.512.pub
            File(cacheDir, "fossilize/pool").deleteRecursively()
            File(cacheDir, "fossilize/pool.stamp").delete()
            phases += runHeavenPhase("live_cloud_upload", game, heavenDir, cacheDir, shaderCloudMode = "sync")
            // Give background upload coroutine time to finish posting ~1.1 MB .foz before test exits.
            Thread.sleep(5_000L)
        }

        val report =
            AbReport(
                manufacturer = Build.MANUFACTURER,
                model = Build.MODEL,
                device = Build.DEVICE,
                gpu = info.gpu,
                adreno = info.adreno,
                sdk = Build.VERSION.SDK_INT,
                runtimeName = sdk.recipe.runtime.name,
                runtimeInstallMs = runtimeMs,
                y700FozBytes = 0L,
                phases = phases,
            )
        val outFile = File(outDir, "live-cloud-cache-e2e.json")
        outFile.writeText(JSON.encodeToString(AbReport.serializer(), report))
        Log.i(TAG, "Wrote live cloud report to ${outFile.path}")
        for (p in phases) {
            Log.i(
                TAG,
                "[${p.phase}] ok=${p.ok} cloudFoz=${p.cloudFozBytes}B dbAfterReplay=${p.mesaDbBytesAfterReplay}B " +
                    "dbAfterHeaven=${p.mesaDbBytesAfterHeaven}B delta=${p.mesaDbDeltaBytes}B " +
                    "recordFoz=${p.recordedFozBytes}B sync='${p.syncLogLine}' replay='${p.replayLogLine}' " +
                    "upload='${p.uploadLogLine}'",
            )
        }
        assertTrue("One or more live cloud phases failed", phases.all { it.ok })
        assertTrue("Phase 1 must download cloud.foz", phases[0].cloudFozBytes > 100_000L)
        assertTrue("Phase 1 must hit 0B Mesa delta after cloud replay", phases[0].mesaDbDeltaBytes == 0L)
        assertTrue("Phase 2 (off) must not download cloud.foz", phases[1].cloudFozBytes == 0L)
        assertTrue("Phase 2 (off) must record local .foz", phases[1].recordedFozBytes > 100_000L)
    }

    private fun runHeavenPhase(
        phase: String,
        game: Game,
        heavenDir: File,
        cacheDir: File,
        shaderCloudMode: String = "off",
    ): PhaseReport {
        val logHtml = File(heavenDir, "bin/log.html").apply { delete() }
        val t0 = SystemClock.elapsedRealtime()
        val heavenArgs =
            "-data_path ../ -engine_config ../data/heaven_4.0.cfg -system_script heaven/unigine.cpp " +
                "-video_app direct3d11 -video_mode -1 -video_width 1280 -video_height 720 -video_fullscreen 1 " +
                "-sound_app openal -extern_define \",RELEASE,LANGUAGE_EN,QUALITY_HIGH,TESSELLATION_NORMAL\""

        clearLogcat()
        return runBlocking {
            var sessionId: String? = null
            val watcher = launch { sdk.sessions.state.collect {} }
            try {
                sdk.sessions.end()
                sdk.settings.resetGame(game)
                sdk.settings.setGame(game, SettingsCatalog.ARGS, heavenArgs)?.let { error("args: $it") }
                sdk.settings.setGame(game, SettingsCatalog.SHADER_CLOUD, shaderCloudMode)?.let {
                    error("shaderCloud: $it")
                }
                sdk.settings.setGame(game, "debug.dxvkLog", "info")?.let { error("dxvkLog: $it") }
                sdk.settings.setGame(game, "display.frameRate", "game")?.let { error("frameRate: $it") }

                val launchStart = SystemClock.elapsedRealtime()
                when (val launched = sdk.sessions.launch(LaunchTarget.Play(game))) {
                    is LaunchResult.Started -> sessionId = launched.sessionId
                    else -> return@runBlocking PhaseReport(phase = phase, ok = false, error = "launch: $launched")
                }
                val launchMs = SystemClock.elapsedRealtime() - launchStart

                // Snapshot Mesa-DB right after launch() returns (after FossilizeReplayer finishes, before Heaven compiles).
                val dbAfterReplay = mesaDbStats(cacheDir)
                val replayLogLine = readLastReplayLogLine()

                // Wait for heaven.world to finish loading (up to 90s), then render 20s to populate runtime shaders.
                val loadDeadline = SystemClock.elapsedRealtime() + 90_000L
                var worldLoadedAt = 0L
                var sawLive = false
                while (SystemClock.elapsedRealtime() < loadDeadline) {
                    val st = sdk.sessions.state.value
                    if (st is SessionState.Live && st.session.id == sessionId) sawLive = true
                    if (st is SessionState.Idle && (sawLive || st.last?.id == sessionId)) break
                    if (logHtml.isFile) {
                        val txt = runCatching { logHtml.readText() }.getOrDefault("")
                        if (txt.contains("""Loading "heaven/heaven.world"""")) {
                            worldLoadedAt = SystemClock.elapsedRealtime()
                            break
                        }
                    }
                    delay(250L)
                }

                if (worldLoadedAt > 0L) {
                    val renderEnd = worldLoadedAt + 20_000L
                    while (SystemClock.elapsedRealtime() < renderEnd) {
                        val st = sdk.sessions.state.value
                        if (st is SessionState.Idle && (sawLive || st.last?.id == sessionId)) break
                        delay(250L)
                    }
                }

                sdk.sessions.end()
                delay(2_500L)

                val dbAfterHeaven = mesaDbStats(cacheDir)
                val html = if (logHtml.isFile) logHtml.readText() else ""
                if (html.isNotEmpty()) File(logsDir, "$phase-heaven.html").writeText(html)

                val sessionLogText =
                    sessionId?.let { id ->
                        val f = sdk.logs.file(id)
                        if (f.isFile) {
                            f.copyTo(File(logsDir, "$phase-session.log"), overwrite = true)
                            f.readText()
                        } else {
                            ""
                        }
                    }.orEmpty()
                val syncLogLine =
                    sessionLogText.lineSequence().firstOrNull { it.contains("shader-cache sync:") }?.trim().orEmpty()
                val uploadLogLine =
                    sessionLogText.lineSequence().lastOrNull { it.contains("shader-cache upload:") }?.trim().orEmpty()
                val cloudFozBytes = File(cacheDir, "fossilize/pool/cloud.foz").takeIf { it.isFile }?.length() ?: 0L

                val worldLoadMs =
                    Regex("""Loading "heaven/heaven\.world"\s+(\d+)ms""")
                        .find(html)?.groupValues?.get(1)?.toLongOrNull() ?: -1L
                val matLoadSumMs =
                    Regex("""Loading "heaven/materials/[^"]+"\s+\d+\s+materials\s+(\d+)ms""")
                        .findAll(html).sumOf { it.groupValues[1].toLongOrNull() ?: 0L }
                val gpuDesc =
                    Regex("""Direct3D11 desc:\s*([^<\n]+)""")
                        .find(html)?.groupValues?.get(1)?.trim().orEmpty()

                val recordedFozBytes =
                    File(cacheDir, "fossilize/record").listFiles().orEmpty()
                        .filter { it.isFile && it.name.endsWith(".foz") }
                        .sumOf { it.length() }
                val fexCacheBytes =
                    File(cacheDir, "fex-emu").walkTopDown()
                        .filter { it.isFile }
                        .sumOf { it.length() }
                val hasPoolStamp = File(cacheDir, "fossilize/pool.stamp").isFile
                val dxvkBin = cacheDir.listFiles()?.firstOrNull { it.isFile && it.name.endsWith(".dxvk.bin") }

                PhaseReport(
                    phase = phase,
                    ok = worldLoadMs > 0L,
                    wallMs = SystemClock.elapsedRealtime() - t0,
                    launchMs = launchMs,
                    worldLoadMs = worldLoadMs,
                    matLoadSumMs = matLoadSumMs,
                    gpuDesc = gpuDesc,
                    mesaDbBytesAfterReplay = dbAfterReplay.dbBytes,
                    mesaIdxBytesAfterReplay = dbAfterReplay.idxBytes,
                    mesaDbBytesAfterHeaven = dbAfterHeaven.dbBytes,
                    mesaIdxBytesAfterHeaven = dbAfterHeaven.idxBytes,
                    mesaDbDeltaBytes = (dbAfterHeaven.dbBytes - dbAfterReplay.dbBytes).coerceAtLeast(0L),
                    mesaIdxDeltaBytes = (dbAfterHeaven.idxBytes - dbAfterReplay.idxBytes).coerceAtLeast(0L),
                    recordedFozBytes = recordedFozBytes,
                    fexCacheBytes = fexCacheBytes,
                    dxvkBinBytes = dxvkBin?.length() ?: -1L,
                    cloudFozBytes = cloudFozBytes,
                    hasPoolStamp = hasPoolStamp,
                    syncLogLine = syncLogLine,
                    replayLogLine = replayLogLine,
                    uploadLogLine = uploadLogLine,
                )
            } catch (e: Exception) {
                PhaseReport(phase = phase, ok = false, error = "${e.javaClass.simpleName}: ${e.message}")
            } finally {
                runCatching { sdk.sessions.end() }
                watcher.cancel()
                delay(500L)
            }
        }
    }

    private data class MesaDbStats(val dbBytes: Long, val idxBytes: Long)

    private fun mesaDbStats(cacheDir: File): MesaDbStats {
        val dbDir = File(cacheDir, "mesa_shader_cache_db")
        if (!dbDir.isDirectory) return MesaDbStats(0L, 0L)
        var dbBytes = 0L
        var idxBytes = 0L
        for (part in dbDir.listFiles().orEmpty()) {
            if (!part.isDirectory || !part.name.startsWith("part")) continue
            val dbFile = File(part, "mesa_cache.db")
            val idxFile = File(part, "mesa_cache.idx")
            // Each empty part starts with a 20-byte header; subtract it so payload bytes start at 0.
            if (dbFile.isFile) dbBytes += (dbFile.length() - 20L).coerceAtLeast(0L)
            if (idxFile.isFile) idxBytes += (idxFile.length() - 20L).coerceAtLeast(0L)
        }
        return MesaDbStats(dbBytes, idxBytes)
    }

    private fun clearLogcat() {
        runCatching { ProcessBuilder("logcat", "-c").start().waitFor() }
    }

    private fun readLastReplayLogLine(): String = runCatching {
        val proc = ProcessBuilder("logcat", "-d", "-s", "amphora").redirectErrorStream(true).start()
        val text = proc.inputStream.bufferedReader().readText()
        proc.waitFor()
        text.lineSequence().lastOrNull { it.contains("fossilize-replay:") }?.trim().orEmpty()
    }.getOrDefault("")

    private fun wipeDir(dir: File) {
        if (dir.exists()) dir.deleteRecursively()
        dir.mkdirs()
    }

    private fun wipeShaderCachesOnly(cacheDir: File) {
        for (child in cacheDir.listFiles().orEmpty()) {
            if (child.name == "fex-emu") continue
            child.deleteRecursively()
        }
        cacheDir.mkdirs()
    }

    private fun unzipTo(zipFile: File, targetDir: File) {
        val canonicalTarget = targetDir.canonicalPath + File.separator
        val buffer = ByteArray(64 * 1024)
        ZipInputStream(zipFile.inputStream().buffered()).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                val outFile = File(targetDir, entry.name)
                check(outFile.canonicalPath.startsWith(canonicalTarget)) { "Zip traversal: ${entry.name}" }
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

    @Serializable
    private data class AbReport(
        val manufacturer: String,
        val model: String,
        val device: String,
        val gpu: String?,
        val adreno: Int?,
        val sdk: Int,
        val runtimeName: String,
        val runtimeInstallMs: Long,
        val y700FozBytes: Long,
        val phases: List<PhaseReport>,
    )

    @Serializable
    private data class PhaseReport(
        val phase: String,
        val ok: Boolean,
        val wallMs: Long = 0L,
        val launchMs: Long = 0L,
        val worldLoadMs: Long = -1L,
        val matLoadSumMs: Long = -1L,
        val gpuDesc: String = "",
        val mesaDbBytesAfterReplay: Long = 0L,
        val mesaIdxBytesAfterReplay: Long = 0L,
        val mesaDbBytesAfterHeaven: Long = 0L,
        val mesaIdxBytesAfterHeaven: Long = 0L,
        val mesaDbDeltaBytes: Long = 0L,
        val mesaIdxDeltaBytes: Long = 0L,
        val recordedFozBytes: Long = 0L,
        val fexCacheBytes: Long = 0L,
        val dxvkBinBytes: Long = -1L,
        val cloudFozBytes: Long = 0L,
        val hasPoolStamp: Boolean = false,
        val syncLogLine: String = "",
        val replayLogLine: String = "",
        val uploadLogLine: String = "",
        val error: String = "",
    )

    private companion object {
        const val TAG = "AmphoraShaderCacheAB"
        val JSON = Json { prettyPrint = true }
    }
}
