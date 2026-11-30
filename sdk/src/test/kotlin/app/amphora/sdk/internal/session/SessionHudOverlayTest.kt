package app.amphora.sdk.internal.session

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SessionHudOverlayTest {
    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `sums Wine child RSS and excludes host JVM processes and self`() {
        val proc = tmp.newFolder("proc")
        writeProc(proc, 100, "app.amphora\u0000", "50000 30000 10000 0 0 0 0")
        writeProc(proc, 101, "app.amphora:wine\u0000", "60000 25000 10000 0 0 0 0")
        writeProc(proc, 200, "/system/bin/linker64\u0000.../wineserver\u0000", "10000 4096 500 0 0 0 0")
        writeProc(proc, 201, "D:\\bin\\Game.exe\u0000", "200000 65536 4096 0 0 0 0")
        // Kernel thread (empty cmdline) must be ignored
        writeProc(proc, 2, "", "0 1000 0 0 0 0 0")

        // (4096 + 65536) pages * 4096 B = 272 MiB
        val rss = readWineRssMiB(hostPackage = "app.amphora", procDir = proc, selfPid = 101, pageSize = 4096L)
        assertEquals(272L, rss)
    }

    @Test
    fun `returns null when only host processes are present`() {
        val proc = tmp.newFolder("proc")
        writeProc(proc, 100, "app.amphora\u0000", "50000 30000 10000 0 0 0 0")
        writeProc(proc, 101, "app.amphora:wine\u0000", "60000 25000 10000 0 0 0 0")

        val rss = readWineRssMiB(hostPackage = "app.amphora", procDir = proc, selfPid = 101, pageSize = 4096L)
        assertNull(rss)
    }

    private fun writeProc(proc: File, pid: Int, cmdline: String, statm: String) {
        val dir = File(proc, pid.toString()).apply { mkdirs() }
        File(dir, "cmdline").writeBytes(cmdline.toByteArray(Charsets.UTF_8))
        File(dir, "statm").writeText(statm)
    }
}
