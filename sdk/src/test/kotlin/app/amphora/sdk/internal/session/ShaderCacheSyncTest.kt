package app.amphora.sdk.internal.session

import app.amphora.sdk.engine.D3dInfo
import app.amphora.sdk.engine.FossilizeInfo
import app.amphora.sdk.engine.InstalledRuntime
import app.amphora.sdk.engine.MesaInfo
import app.amphora.sdk.engine.RuntimeManifest
import app.amphora.sdk.engine.WineInfo
import app.amphora.sdk.library.Game
import app.amphora.sdk.library.PeArch
import com.sun.net.httpserver.HttpServer
import java.io.File
import java.net.InetSocketAddress
import java.security.MessageDigest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ShaderCacheSyncTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun fakeFoz(seed: Int = 1, size: Int = 256): ByteArray = ByteArray(size).apply {
        val magic =
            byteArrayOf(
                0x81.toByte(),
                'F'.code.toByte(),
                'O'.code.toByte(),
                'S'.code.toByte(),
                'S'.code.toByte(),
                'I'.code.toByte(),
                'L'.code.toByte(),
                'I'.code.toByte(),
                'Z'.code.toByte(),
                'E'.code.toByte(),
                'D'.code.toByte(),
                'B'.code.toByte(),
                0,
                0,
                0,
                6,
            )
        magic.copyInto(this)
        for (i in 16 until size) this[i] = ((i + seed) and 0xff).toByte()
    }

    private fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256")
        .digest(bytes)
        .joinToString("") { "%02x".format(it) }

    private fun makeRuntime(
        dxvkVersion: String? = "v3.1.1-240-g9e57fa0",
        vkd3dVersion: String? = "v3.1-90-g30b0eb9",
    ): InstalledRuntime {
        val dir = tmp.newFolder("rt-${System.nanoTime()}")
        val manifest =
            RuntimeManifest(
                format = RuntimeManifest.FORMAT,
                name = "test-rt",
                abi = "arm64-v8a",
                minSdk = 30,
                wine = WineInfo("11.0", "abc", "experimental-11.0", listOf("aarch64")),
                dxvk = dxvkVersion?.let { D3dInfo(it, "d1", "lib/dxvk", listOf("d3d11")) },
                vkd3d = vkd3dVersion?.let { D3dInfo(it, "v1", "lib/vkd3d", listOf("d3d12")) },
                mesa = MesaInfo("26.3.1", "lib/libvulkan_freedreno.so"),
                fossilize = FossilizeInfo("556da9", "lib/libVkLayer_fossilize.so", "bin/fossilize-replay"),
                loader = "bin/wine",
                server = "bin/wineserver",
                libraryPath = listOf("lib"),
                files = 10,
                bytes = 1024L,
            )
        return InstalledRuntime(manifest, dir)
    }

    private fun makeGame(exeSha: String = "20b0a083a72444ac3d5b55216b21ac83ea4e3837860b87d988859dc4a3d224aa"): Game =
        Game(
            id = "game1",
            title = "Heaven",
            exePath = "/storage/emulated/0/bench/Heaven.exe",
            exeSha256 = exeSha,
            exeSize = 29184L,
            arch = PeArch.X86,
            addedAt = 1L,
            prefixId = "game1",
        )

    @Test
    fun `shaderBucket extracts major versions cleanly`() {
        assertEquals("dxvk3-vkd3d3", ShaderCacheSync.shaderBucket(makeRuntime().manifest))
        assertEquals("dxvk2", ShaderCacheSync.shaderBucket(makeRuntime("v2.7.1", null).manifest))
        assertEquals("vk", ShaderCacheSync.shaderBucket(makeRuntime(null, null).manifest))
    }

    @Test
    fun `syncBeforeLaunch downloads verified foz, respects TTL, and updates when remote sha changes`() {
        val fozV1 = fakeFoz(1, 256)
        val shaV1 = sha256(fozV1)
        val fozV2 = fakeFoz(2, 320)
        val shaV2 = sha256(fozV2)
        var currentFoz = fozV1
        var currentSha = shaV1
        var metaHits = 0

        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/v1/foz/dxvk3-vkd3d3/") { ex ->
            val p = ex.requestURI.path
            when {
                p.endsWith(".meta.json") -> {
                    metaHits++
                    val body = """{"sha256":"$currentSha","size":${currentFoz.size}}""".toByteArray()
                    ex.sendResponseHeaders(200, body.size.toLong())
                    ex.responseBody.use { it.write(body) }
                }
                p.endsWith(".foz") -> {
                    ex.sendResponseHeaders(200, currentFoz.size.toLong())
                    ex.responseBody.use { it.write(currentFoz) }
                }
                else -> ex.sendResponseHeaders(404, -1)
            }
        }
        server.start()
        try {
            val baseUrl = "http://127.0.0.1:${server.address.port}"
            val rt = makeRuntime()
            val game = makeGame()
            val cacheDir = tmp.newFolder("cache")
            var startedCount = 0

            // 1. Initial sync downloads v1
            val r1 =
                ShaderCacheSync.syncBeforeLaunch(
                    baseUrl = baseUrl,
                    mode = "sync",
                    runtime = rt,
                    game = game,
                    cacheDir = cacheDir,
                    sessionEnv = emptyMap(),
                    nowMs = 1_000_000L,
                    onStart = { startedCount++ },
                )
            assertEquals("downloaded", r1.status)
            assertTrue(r1.downloaded)
            assertEquals(1, startedCount)
            val cloudFile = File(FossilizeReplayer.poolDir(cacheDir), "cloud.foz")
            assertArrayEquals(fozV1, cloudFile.readBytes())

            // 2. Immediate repeat launch hits TTL without network call
            val r2 =
                ShaderCacheSync.syncBeforeLaunch(
                    baseUrl = baseUrl,
                    mode = "sync",
                    runtime = rt,
                    game = game,
                    cacheDir = cacheDir,
                    sessionEnv = emptyMap(),
                    nowMs = 1_000_000L + 60_000L,
                )
            assertEquals("ttl_hit", r2.status)
            assertFalse(r2.downloaded)
            assertEquals(1, metaHits)

            // 3. After TTL expires with new remote sha, downloads v2
            currentFoz = fozV2
            currentSha = shaV2
            val r3 =
                ShaderCacheSync.syncBeforeLaunch(
                    baseUrl = baseUrl,
                    mode = "sync",
                    runtime = rt,
                    game = game,
                    cacheDir = cacheDir,
                    sessionEnv = emptyMap(),
                    nowMs = 1_000_000L + 7L * 60L * 60L * 1000L,
                    onStart = { startedCount++ },
                )
            assertEquals("downloaded", r3.status)
            assertEquals(2, startedCount)
            assertArrayEquals(fozV2, cloudFile.readBytes())
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `uploadDelta solves PoW challenge, submits new recordings once, and skips duplicates or invalid files`() {
        val received = ArrayList<ByteArray>()
        val receivedPow = ArrayList<Pair<String?, String?>>()
        val testChallenge = "9999999999999.10.abcd1234abcd1234.salt.sig"
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/v1/foz/challenge") { ex ->
            val resp = """{"challenge":"$testChallenge","difficulty":10,"expiresAt":9999999999999}""".toByteArray()
            ex.sendResponseHeaders(200, resp.size.toLong())
            ex.responseBody.use { it.write(resp) }
        }
        server.createContext("/v1/foz/dxvk3-vkd3d3/") { ex ->
            val body = ex.requestBody.readBytes()
            val ch = ex.requestHeaders.getFirst("X-Amphora-Challenge")
            val nonce = ex.requestHeaders.getFirst("X-Amphora-Nonce")
            received += body
            receivedPow += (ch to nonce)
            val resp = """{"status":"accepted"}""".toByteArray()
            ex.sendResponseHeaders(202, resp.size.toLong())
            ex.responseBody.use { it.write(resp) }
        }
        server.start()
        try {
            val baseUrl = "http://127.0.0.1:${server.address.port}"
            val rt = makeRuntime()
            val game = makeGame()
            val cacheDir = tmp.newFolder("cache-upload")
            val recordDir = FossilizeReplayer.recordDir(cacheDir).apply { mkdirs() }
            val validFoz = fakeFoz(9, 192)
            File(recordDir, "app_cache.1.foz").writeBytes(validFoz)
            File(recordDir, "corrupt.foz").writeBytes(ByteArray(128))

            // Mode "download" must not upload
            val blocked = ShaderCacheSync.uploadDelta(baseUrl, "download", rt, game, cacheDir, requireUnmetered = false)
            assertEquals(0, blocked.uploaded)
            assertEquals(0, received.size)

            // Mode "sync" solves PoW, uploads validFoz, and skips corrupt.foz
            val first = ShaderCacheSync.uploadDelta(baseUrl, "sync", rt, game, cacheDir, requireUnmetered = false)
            assertEquals(1, first.uploaded)
            assertEquals(1, first.skipped)
            assertEquals(1, received.size)
            assertArrayEquals(validFoz, received[0])
            assertEquals(testChallenge, receivedPow[0].first)
            val nonce = requireNotNull(receivedPow[0].second)
            val proof =
                MessageDigest.getInstance("SHA-256")
                    .digest("$testChallenge:${sha256(validFoz)}:$nonce".toByteArray())
            assertTrue(ShaderCacheSync.countLeadingZeroBits(proof) >= 10)

            // Second run skips already-uploaded hash
            val second = ShaderCacheSync.uploadDelta(baseUrl, "sync", rt, game, cacheDir, requireUnmetered = false)
            assertEquals(0, second.uploaded)
            assertEquals(1, received.size)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `off mode makes zero network requests for both sync and upload`() {
        var hits = 0
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { ex ->
            hits++
            ex.sendResponseHeaders(500, -1)
        }
        server.start()
        try {
            val baseUrl = "http://127.0.0.1:${server.address.port}"
            val rt = makeRuntime()
            val game = makeGame()
            val cacheDir = tmp.newFolder("cache-off")
            val recordDir = FossilizeReplayer.recordDir(cacheDir).apply { mkdirs() }
            File(recordDir, "app_cache.1.foz").writeBytes(fakeFoz(3, 192))

            val sync = ShaderCacheSync.syncBeforeLaunch(baseUrl, "off", rt, game, cacheDir, emptyMap())
            assertEquals("off", sync.status)
            assertFalse(sync.downloaded)

            val upload = ShaderCacheSync.uploadDelta(baseUrl, "off", rt, game, cacheDir, requireUnmetered = false)
            assertEquals("disabled_off", upload.status)
            assertEquals(0, upload.uploaded)
            assertEquals(0, hits)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `circuit breaker silently skips sync and upload after 503 or server failure`() {
        var hits = 0
        var respond503 = true
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { ex ->
            hits++
            ex.sendResponseHeaders(if (respond503) 503 else 404, -1)
        }
        server.start()
        try {
            val baseUrl = "http://127.0.0.1:${server.address.port}"
            val rt = makeRuntime()
            val game = makeGame()
            val cacheRoot = tmp.newFolder("cache-circuit")
            val gameCache = File(cacheRoot, "games/g1").apply { mkdirs() }
            val recordDir = FossilizeReplayer.recordDir(gameCache).apply { mkdirs() }
            File(recordDir, "app_cache.1.foz").writeBytes(fakeFoz(5, 192))

            // 1. Server returns 503 -> trips 6h silent circuit breaker
            val r1 = ShaderCacheSync.syncBeforeLaunch(baseUrl, "sync", rt, game, gameCache, emptyMap(), nowMs = 1_000L)
            assertEquals("remote_disabled", r1.status)
            assertEquals(1, hits)

            // 2. Subsequent sync (even on another game!) and upload skip in 0ms with zero HTTP hits
            val otherGameCache = File(cacheRoot, "games/g2").apply { mkdirs() }
            val r2 = ShaderCacheSync.syncBeforeLaunch(
                baseUrl,
                "sync",
                rt,
                game,
                otherGameCache,
                emptyMap(),
                nowMs = 60_000L,
            )
            assertEquals("circuit_open", r2.status)
            val u1 = ShaderCacheSync.uploadDelta(
                baseUrl,
                "sync",
                rt,
                game,
                gameCache,
                requireUnmetered = false,
                nowMs = 60_000L,
            )
            assertEquals("circuit_open", u1.status)
            assertEquals(1, hits)

            // 3. After 6h cooldown expires and server recovers (404), circuit closes cleanly
            respond503 = false
            val r3 =
                ShaderCacheSync.syncBeforeLaunch(
                    baseUrl,
                    "sync",
                    rt,
                    game,
                    gameCache,
                    emptyMap(),
                    nowMs = 1_000L + 6L * 60L * 60L * 1000L + 1L,
                )
            assertEquals("miss", r3.status)
            assertEquals(2, hits)
        } finally {
            server.stop(0)
        }
    }
}
