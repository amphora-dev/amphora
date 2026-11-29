package app.amphora.sdk.internal.engine

import com.sun.net.httpserver.HttpServer
import java.io.File
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DownloaderTest {
    @get:Rule
    val temp = TemporaryFolder()

    private lateinit var server: HttpServer
    private lateinit var baseUrl: String

    @Before
    fun setUp() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.start()
        baseUrl = "http://127.0.0.1:${server.address.port}"
    }

    @After
    fun tearDown() {
        server.stop(0)
    }

    @Test
    fun `downloads a full file and reports cumulative progress`() = runTest {
        val payload = ByteArray(128 * 1024) { (it * 31).toByte() }
        server.createContext("/full") { ex ->
            ex.sendResponseHeaders(200, payload.size.toLong())
            ex.responseBody.use { it.write(payload) }
        }

        val dest = File(temp.root, "out.part")
        val progress = mutableListOf<Long>()
        Downloader("AmphoraTest", Dispatchers.IO).download("$baseUrl/full", dest, payload.size.toLong()) {
            progress += it
        }

        assertArrayEquals(payload, dest.readBytes())
        assertTrue(progress.isNotEmpty())
        assertEquals(payload.size.toLong(), progress.last())
    }

    @Test
    fun `resumes from a partial file using HTTP Range 206`() = runTest {
        val payload = ByteArray(64 * 1024) { (it + 7).toByte() }
        val seenRanges = mutableListOf<String?>()
        server.createContext("/resume") { ex ->
            val range = ex.requestHeaders.getFirst("Range")
            seenRanges += range
            val start = range?.removePrefix("bytes=")?.removeSuffix("-")?.toIntOrNull() ?: 0
            val slice = payload.copyOfRange(start, payload.size)
            ex.responseHeaders.add("Content-Range", "bytes $start-${payload.size - 1}/${payload.size}")
            ex.sendResponseHeaders(206, slice.size.toLong())
            ex.responseBody.use { it.write(slice) }
        }

        val dest = File(temp.root, "resume.part").apply { writeBytes(payload.copyOfRange(0, 16 * 1024)) }
        Downloader("AmphoraTest", Dispatchers.IO).download("$baseUrl/resume", dest, payload.size.toLong()) {}

        assertEquals(listOf("bytes=16384-"), seenRanges)
        assertArrayEquals(payload, dest.readBytes())
    }

    @Test
    fun `rewrites from scratch when the server ignores Range and returns 200`() = runTest {
        val payload = "hello amphora download world".repeat(100).encodeToByteArray()
        server.createContext("/no-range") { ex ->
            ex.sendResponseHeaders(200, payload.size.toLong())
            ex.responseBody.use { it.write(payload) }
        }

        val dest = File(temp.root, "fallback.part").apply { writeBytes(ByteArray(50) { 0x55 }) }
        Downloader("AmphoraTest", Dispatchers.IO).download("$baseUrl/no-range", dest, payload.size.toLong()) {}

        assertArrayEquals(payload, dest.readBytes())
    }

    @Test
    fun `retries a truncated connection and resumes the remaining bytes`() = runTest {
        val payload = ByteArray(40 * 1024) { (it * 13).toByte() }
        val calls = AtomicInteger(0)
        server.createContext("/flaky") { ex ->
            val n = calls.incrementAndGet()
            if (n == 1) {
                ex.sendResponseHeaders(200, payload.size.toLong())
                ex.responseBody.write(payload, 0, 10_000)
                ex.responseBody.flush()
                ex.close()
            } else {
                val range = ex.requestHeaders.getFirst("Range")
                val start = range?.removePrefix("bytes=")?.removeSuffix("-")?.toIntOrNull() ?: 0
                val slice = payload.copyOfRange(start, payload.size)
                ex.sendResponseHeaders(206, slice.size.toLong())
                ex.responseBody.use { it.write(slice) }
            }
        }

        val dest = File(temp.root, "flaky.part")
        Downloader("AmphoraTest", Dispatchers.IO, attempts = 3).download(
            "$baseUrl/flaky",
            dest,
            payload.size.toLong(),
        ) {}

        assertEquals(2, calls.get())
        assertArrayEquals(payload, dest.readBytes())
    }

    @Test
    fun `does not retry non-2xx HTTP status errors`() = runTest {
        val calls = AtomicInteger(0)
        server.createContext("/missing") { ex ->
            calls.incrementAndGet()
            ex.sendResponseHeaders(404, -1)
            ex.close()
        }

        val dest = File(temp.root, "missing.part")
        try {
            Downloader("AmphoraTest", Dispatchers.IO, attempts = 4).download("$baseUrl/missing", dest, 1024) {}
            fail("expected HttpStatusException")
        } catch (e: HttpStatusException) {
            assertEquals(404, e.status)
            assertEquals(1, calls.get())
        }
    }

    @Test
    fun `deletes an oversized stale partial file and downloads cleanly`() = runTest {
        val payload = "exact-size-payload".encodeToByteArray()
        server.createContext("/exact") { ex ->
            ex.sendResponseHeaders(200, payload.size.toLong())
            ex.responseBody.use { it.write(payload) }
        }

        val dest = File(temp.root, "oversized.part").apply { writeBytes(ByteArray(payload.size + 100) { 0x7f }) }
        Downloader("AmphoraTest", Dispatchers.IO).download("$baseUrl/exact", dest, payload.size.toLong()) {}

        assertArrayEquals(payload, dest.readBytes())
    }
}
