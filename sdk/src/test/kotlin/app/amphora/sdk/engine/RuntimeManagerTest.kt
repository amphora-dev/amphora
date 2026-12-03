package app.amphora.sdk.engine

import app.amphora.sdk.internal.AmphoraJson
import app.amphora.sdk.internal.AmphoraPaths
import app.amphora.sdk.internal.engine.Downloader
import app.amphora.sdk.internal.engine.RuntimeInstaller
import app.amphora.sdk.internal.engine.TarWriter
import app.amphora.sdk.internal.engine.TarWriter.Companion.MODE_EXEC
import app.amphora.sdk.internal.engine.TarWriter.Companion.MODE_FILE
import app.amphora.sdk.internal.io.sha256
import com.sun.net.httpserver.HttpServer
import java.io.File
import java.net.InetSocketAddress
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.tukaani.xz.LZMA2Options
import org.tukaani.xz.XZOutputStream

class RuntimeManagerTest {
    @get:Rule
    val temp = TemporaryFolder()

    private lateinit var paths: AmphoraPaths
    private lateinit var server: HttpServer
    private lateinit var baseUrl: String

    @Before
    fun setUp() {
        paths = AmphoraPaths(temp.newFolder("files"), temp.newFolder("cache"), temp.newFolder("sideload"))
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.start()
        baseUrl = "http://127.0.0.1:${server.address.port}"
    }

    @After
    fun tearDown() {
        server.stop(0)
    }

    @Test
    fun `downloads, verifies, extracts, cleans stale runtimes, and verifies on disk`() = runTest {
        val archive = buildArchive(File(temp.root, "$NAME.tar.xz"))
        val archiveBytes = archive.readBytes()
        server.createContext("/$NAME.tar.xz") { ex ->
            ex.sendResponseHeaders(200, archiveBytes.size.toLong())
            ex.responseBody.use { it.write(archiveBytes) }
        }
        val stale = File(paths.runtimes, "old-runtime").apply { mkdirs() }
        File(stale, "leftover").writeText("old")

        val manager = manager(recipe(archive), backgroundScope)
        assertTrue(manager.state.first { it !is RuntimeState.Checking } is RuntimeState.Missing)

        manager.install()
        val ready = manager.state.first { it is RuntimeState.Ready || it is RuntimeState.Failed }
        assertTrue("expected Ready, got $ready", ready is RuntimeState.Ready)
        assertFalse("stale runtime should be cleaned", stale.exists())
        assertTrue(manager.verify().ok)
    }

    @Test
    fun `uses a matching side-loaded archive without touching the network`() = runTest {
        val sideloaded = buildArchive(File(paths.sideload!!, "$NAME.tar.xz"))
        val manager = manager(recipe(sideloaded, url = "http://127.0.0.1:1/unreachable.tar.xz"), backgroundScope)
        val initial = manager.state.first { it !is RuntimeState.Checking } as RuntimeState.Missing
        assertTrue(initial.sideloaded)

        manager.install()
        val ready = manager.state.first { it is RuntimeState.Ready || it is RuntimeState.Failed }
        assertTrue("expected Ready from sideload, got $ready", ready is RuntimeState.Ready)
    }

    @Test
    fun `integrity mismatch deletes the partial download and reports Integrity error`() = runTest {
        val archive = buildArchive(File(temp.root, "$NAME.tar.xz"))
        val archiveBytes = archive.readBytes()
        server.createContext("/bad.tar.xz") { ex ->
            ex.sendResponseHeaders(200, archiveBytes.size.toLong())
            ex.responseBody.use { it.write(archiveBytes) }
        }
        val badRecipe = recipe(archive, url = "$baseUrl/bad.tar.xz", sha256Override = "f".repeat(64))
        val manager = manager(badRecipe, backgroundScope)
        manager.state.first { it !is RuntimeState.Checking }

        manager.install()
        val failed = manager.state.first { it is RuntimeState.Failed } as RuntimeState.Failed
        assertTrue(failed.error is RuntimeError.Integrity)
        assertFalse(File(paths.downloads, "$NAME.tar.xz.part").exists())
    }

    @Test
    fun `insufficient free space fails before downloading`() = runTest {
        val archive = buildArchive(File(temp.root, "$NAME.tar.xz"))
        val manager = manager(recipe(archive), backgroundScope, freeBytes = 1024L)
        manager.state.first { it !is RuntimeState.Checking }

        manager.install()
        val failed = manager.state.first { it is RuntimeState.Failed } as RuntimeState.Failed
        assertTrue(failed.error is RuntimeError.Storage)
    }

    @Test
    fun `verify detects missing files and uninstall is refused while session is busy`() = runTest {
        val sideloaded = buildArchive(File(paths.sideload!!, "$NAME.tar.xz"))
        var busy = true
        val manager = manager(recipe(sideloaded), backgroundScope, sessionBusy = { busy })
        manager.state.first { it !is RuntimeState.Checking }
        manager.install()
        val ready = manager.state.first { it is RuntimeState.Ready } as RuntimeState.Ready

        assertTrue(manager.verify().ok)
        val dir = ready.runtime.dir
        dir.setWritable(true)
        File(dir, "lib").setWritable(true)
        assertTrue(File(dir, "lib/libfreetype.so").delete())
        assertFalse(manager.verify().ok)

        try {
            manager.uninstall()
            fail("uninstall should be refused while a session is active")
        } catch (_: IllegalStateException) {
            // expected
        }

        busy = false
        manager.uninstall()
        assertTrue(manager.state.first { it is RuntimeState.Missing } is RuntimeState.Missing)
    }

    private fun manager(
        recipe: Recipe,
        scope: kotlinx.coroutines.CoroutineScope,
        sessionBusy: suspend () -> Boolean = { false },
        freeBytes: Long = 10L shl 30,
    ) = RuntimeManager(
        recipe = recipe,
        paths = paths,
        scope = scope,
        io = Dispatchers.IO,
        downloader = Downloader("AmphoraTest", Dispatchers.IO, attempts = 1),
        installer = RuntimeInstaller(paths.runtimes),
        sessionBusy = sessionBusy,
        freeSpace = { freeBytes },
    )

    private suspend fun recipe(
        archive: File,
        url: String = "$baseUrl/$NAME.tar.xz",
        sha256Override: String? = null,
    ): Recipe = Recipe(
        format = Recipe.FORMAT,
        id = "test-recipe",
        runtime =
        RuntimeArtifact(
            name = NAME,
            url = url,
            sha256 = sha256Override ?: sha256(archive),
            size = archive.length(),
            files = PAYLOAD.size,
            bytes = PAYLOAD.values.sumOf { it.encodeToByteArray().size.toLong() },
        ),
        components = setOf(Component.Wine),
    )

    private fun buildArchive(dest: File): File {
        val manifest =
            RuntimeManifest(
                format = RuntimeManifest.FORMAT,
                name = NAME,
                abi = "arm64-v8a",
                minSdk = 30,
                wine = WineInfo("11.0", "deadbeef", "wine-11.0", listOf("aarch64")),
                loader = "lib/wine/aarch64-unix/wine",
                server = "bin/wineserver",
                libraryPath = listOf("lib", "lib/wine/aarch64-unix"),
                files = PAYLOAD.size,
                bytes = PAYLOAD.values.sumOf { it.encodeToByteArray().size.toLong() },
            )
        val tar = TarWriter()
        tar.file(
            RuntimeManifest.FILE_NAME,
            AmphoraJson.encodeToString(RuntimeManifest.serializer(), manifest),
            MODE_FILE,
        )
        for ((rel, text) in PAYLOAD) {
            tar.file(rel, text, if (rel in EXECUTABLES) MODE_EXEC else MODE_FILE)
        }
        tar.end()
        XZOutputStream(dest.outputStream(), LZMA2Options(1)).use { it.write(tar.bytes()) }
        return dest
    }

    private companion object {
        const val NAME = "amphora-wine-11.0-test"
        val PAYLOAD =
            linkedMapOf(
                "lib/wine/aarch64-unix/wine" to "loader",
                "bin/wineserver" to "server",
                "lib/libfreetype.so" to "ft",
            )
        val EXECUTABLES = setOf("lib/wine/aarch64-unix/wine", "bin/wineserver")
    }
}
