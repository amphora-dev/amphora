package app.amphora.sdk.internal.session

import app.amphora.sdk.engine.FossilizeInfo
import app.amphora.sdk.engine.InstalledRuntime
import app.amphora.sdk.engine.MesaInfo
import app.amphora.sdk.engine.RuntimeManifest
import app.amphora.sdk.engine.WineInfo
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class FossilizeReplayerTest {
    private lateinit var tmp: File
    private lateinit var runtimeDir: File
    private lateinit var cacheDir: File

    @Before
    fun setUp() {
        tmp = File.createTempFile("amphora-foz-test", "").apply {
            delete()
            mkdirs()
        }
        runtimeDir = File(tmp, "runtime").apply { mkdirs() }
        cacheDir = File(tmp, "cache").apply { mkdirs() }
        File(runtimeDir, "lib/libvulkan_freedreno.so").apply {
            parentFile!!.mkdirs()
            writeBytes(ByteArray(128))
        }
        File(runtimeDir, "lib/libVkLayer_fossilize.so").apply {
            parentFile!!.mkdirs()
            writeBytes(ByteArray(128))
        }
        File(runtimeDir, "bin/fossilize-replay").apply {
            parentFile!!.mkdirs()
            writeBytes(ByteArray(128))
        }
    }

    @After
    fun tearDown() {
        tmp.deleteRecursively()
    }

    private fun runtime(name: String = "amphora-wine-11.0-aaa-fex-bbb-gfx-111"): InstalledRuntime = InstalledRuntime(
        RuntimeManifest(
            format = RuntimeManifest.FORMAT,
            name = name,
            abi = "arm64-v8a",
            minSdk = 30,
            wine = WineInfo("11.0", "aaa", "experimental-11.0", listOf("aarch64")),
            mesa = MesaInfo("26.3.1", "lib/libvulkan_freedreno.so"),
            fossilize = FossilizeInfo("556da9ff"),
            loader = "lib/wine/aarch64-unix/wine",
            server = "bin/wineserver",
            libraryPath = listOf("lib"),
            files = 10,
            bytes = 1000L,
        ),
        runtimeDir,
    )

    @Test
    fun `skips when no foz files exist and skips normal repeat launches on same runtime`() {
        val rt = runtime("rt-v1")
        val env = mapOf("MESA_SHADER_CACHE_DIR" to cacheDir.path, "MESA_DISK_CACHE_DATABASE" to "1")
        var invoked = 0

        val first =
            FossilizeReplayer.prepareIfNeeded(rt, cacheDir, env) { _, _ ->
                invoked++
                FossilizeReplayer.ReplayOutcome(ran = true, exitCode = 0)
            }
        assertFalse(first.ran)
        assertEquals(0, invoked)

        // Recording a local .foz on the SAME runtime must not trigger a redundant replay next launch.
        File(FossilizeReplayer.recordDir(cacheDir), "app_cache.1234.0.foz").writeBytes(ByteArray(256))
        val second =
            FossilizeReplayer.prepareIfNeeded(rt, cacheDir, env) { _, _ ->
                invoked++
                FossilizeReplayer.ReplayOutcome(ran = true, exitCode = 0)
            }
        assertFalse(second.ran)
        assertEquals(0, invoked)
    }

    @Test
    fun `replays pool foz once and skips subsequent launches until pool or runtime changes`() {
        val rt1 = runtime("rt-v1")
        val env =
            mapOf(
                "MESA_SHADER_CACHE_DIR" to cacheDir.path,
                "MESA_DISK_CACHE_DATABASE" to "1",
                "MESA_SHADER_CACHE_MAX_SIZE" to "1024M",
            )
        FossilizeReplayer.ensureDirs(cacheDir)
        val poolFoz = File(FossilizeReplayer.poolDir(cacheDir), "local.foz").apply { writeBytes(ByteArray(512)) }
        var lastCmd: List<String> = emptyList()
        var lastEnv: Map<String, String> = emptyMap()
        var invoked = 0
        var started = 0

        val r1 =
            FossilizeReplayer.prepareIfNeeded(
                runtime = rt1,
                cacheDir = cacheDir,
                sessionEnv = env,
                onStart = { started++ },
            ) { cmd, e ->
                invoked++
                lastCmd = cmd
                lastEnv = e
                FossilizeReplayer.ReplayOutcome(ran = true, exitCode = 0, completed = 50, total = 50)
            }
        assertTrue(r1.ran)
        assertEquals(1, invoked)
        assertEquals(1, started)
        assertEquals("/system/bin/linker64", lastCmd[0])
        assertTrue(lastCmd.contains("--progress"))
        assertTrue(lastCmd.contains(poolFoz.path))
        assertEquals(File(runtimeDir, "lib/libvulkan_freedreno.so").path, lastEnv["WINE_ANDROID_VULKAN_HAL"])
        assertEquals("1", lastEnv["MESA_DISK_CACHE_DATABASE"])
        assertEquals("1024M", lastEnv["MESA_SHADER_CACHE_MAX_SIZE"])

        // Same runtime + same pool => skipped immediately.
        val r2 =
            FossilizeReplayer.prepareIfNeeded(rt1, cacheDir, env) { _, _ ->
                invoked++
                FossilizeReplayer.ReplayOutcome(ran = true, exitCode = 0)
            }
        assertFalse(r2.ran)
        assertEquals(1, invoked)

        // Runtime upgrade re-warms BOTH pool and local recorded .foz databases.
        val recFoz = File(FossilizeReplayer.recordDir(cacheDir), "app_cache.abcd.0.foz").apply {
            writeBytes(ByteArray(512))
        }
        val r3 =
            FossilizeReplayer.prepareIfNeeded(runtime("rt-v2"), cacheDir, env) { cmd, _ ->
                invoked++
                lastCmd = cmd
                FossilizeReplayer.ReplayOutcome(ran = true, exitCode = 0, completed = 90, total = 90)
            }
        assertTrue(r3.ran)
        assertEquals(2, invoked)
        assertTrue(lastCmd.contains(poolFoz.path))
        assertTrue(lastCmd.contains(recFoz.path))
    }

    @Test
    fun `skips when shader cache disabled and never throws on replay failure`() {
        val rt = runtime("rt-v1")
        FossilizeReplayer.ensureDirs(cacheDir)
        File(FossilizeReplayer.poolDir(cacheDir), "local.foz").writeBytes(ByteArray(512))

        val disabled =
            FossilizeReplayer.prepareIfNeeded(
                rt,
                cacheDir,
                mapOf("MESA_SHADER_CACHE_DISABLE" to "true"),
            ) { _, _ -> error("must not run when cache disabled") }
        assertFalse(disabled.ran)

        val failed =
            FossilizeReplayer.prepareIfNeeded(
                rt,
                cacheDir,
                mapOf("MESA_DISK_CACHE_DATABASE" to "1"),
            ) { _, _ -> throw RuntimeException("boom") }
        assertTrue(failed.ran)
        assertEquals(-1, failed.exitCode)
        // Stamp must not be written on failure so the next launch can retry cleanly.
        assertFalse(File(FossilizeReplayer.rootDir(cacheDir), "pool.stamp").exists())
    }
}
