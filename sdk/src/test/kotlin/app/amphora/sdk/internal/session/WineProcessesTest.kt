package app.amphora.sdk.internal.session

import java.io.File
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class WineProcessesTest {
    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun `find detects Wine processes and zombie ghosts while skipping protected pids`() {
        val proc = temp.newFolder("proc")
        val prefixRoot = File("/data/user/0/app.amphora/files/amphora/prefixes")
        val runtimeRoot = File("/data/user/0/app.amphora/files/amphora/runtimes")

        // Protected Android framework processes (main app + :wine).
        writeProc(proc, 1000, comm = "app.amphora", state = 'S', threads = 25, argv = listOf("app.amphora"))
        writeProc(proc, 1001, comm = "app.amphora:win", state = 'S', threads = 12, argv = listOf("app.amphora:wine"))

        // Unrelated run-as shell should never be touched.
        writeProc(proc, 1050, comm = "sh", state = 'S', threads = 1, argv = listOf("sh", "-c", "ls"))

        // Single-thread dead zombie owned by parent waitpid: skip.
        writeProc(proc, 1060, comm = "wineserver", state = 'Z', threads = 1)

        // Multi-thread zombie-leader ghost (like PID 7208 with empty cmdline & unreadable environ): MUST match.
        writeProc(proc, 7208, comm = "main", state = 'Z', threads = 15)

        // Live wineserver matched by WINEPREFIX.
        writeProc(
            proc,
            2447,
            comm = "wineserver",
            state = 'S',
            threads = 1,
            argv = listOf("/system/bin/linker64", "$runtimeRoot/r1/bin/wineserver"),
            env = listOf("WINEPREFIX=$prefixRoot/abc123"),
        )

        // Live game process matched by AMPHORA_SESSION_ID even with mutated argv.
        writeProc(
            proc,
            2689,
            comm = "veloren",
            state = 'R',
            threads = 81,
            argv = listOf("veloren"),
            env = listOf("${WineProcesses.SESSION_ID_ENV}=20261203-130329-veloren"),
        )

        // Live Wine child matched by linker64 + .exe when environ is unavailable.
        writeProc(
            proc,
            2700,
            comm = "explorer.exe",
            state = 'S',
            threads = 4,
            argv = listOf("/system/bin/linker64", "c:\\windows\\system32\\explorer.exe"),
        )

        val found =
            WineProcesses.find(
                procRoot = proc,
                protectedPids = setOf(1000, 1001),
                prefixRoot = prefixRoot,
                runtimeRoot = runtimeRoot,
            )

        assertEquals(listOf(2447, 2689, 2700, 7208), found.map { it.pid })
        assertTrue(found.first { it.pid == 7208 }.isZombieLeaderGhost)
        assertTrue(found.first { it.pid == 2689 }.isZombieLeaderGhost.not())
    }

    @Test
    fun `parseStat handles spaces and parentheses inside comm`() {
        val file = temp.newFile("stat")
        file.writeText("4321 (Audio (Render) 1) Z 1 4321 4321 0 -1\n")
        val parsed = WineProcesses.parseStat(file)
        assertEquals(WineProcesses.ProcStat("Audio (Render) 1", 'Z'), parsed)
    }

    @Test
    fun `sweep sends SIGKILL directly to zombie ghosts and escalates SIGTERM to SIGKILL for stubborn live processes`() =
        runTest {
            val proc = temp.newFolder("proc")
            val prefixRoot = File("/data/user/0/app.amphora/files/amphora/prefixes")

            writeProc(proc, 7208, comm = "main", state = 'Z', threads = 15)
            writeProc(
                proc,
                3001,
                comm = "wineserver",
                state = 'S',
                threads = 1,
                env = listOf("WINEPREFIX=$prefixRoot/game1"),
            )
            writeProc(
                proc,
                3002,
                comm = "hung.exe",
                state = 'R',
                threads = 4,
                env = listOf("WINEPREFIX=$prefixRoot/game1"),
            )

            val signals = mutableListOf<Pair<Int, Int>>()
            val logs = mutableListOf<String>()
            val result =
                WineProcesses.sweep(
                    context = null,
                    prefixRoot = prefixRoot,
                    termGraceMs = 80L,
                    killGraceMs = 80L,
                    log = { logs += it },
                    procRoot = proc,
                    protectedPids = { setOf(1000) },
                    sendSignal = { pid, sig ->
                        signals += pid to sig
                        // Ghost 7208 dies on SIGKILL; 3001 exits gracefully on SIGTERM;
                        // 3002 ignores SIGTERM and only dies on SIGKILL.
                        if (pid == 7208 && sig == WineProcesses.SIGKILL) File(proc, "7208").deleteRecursively()
                        if (pid == 3001 && sig == WineProcesses.SIGTERM) File(proc, "3001").deleteRecursively()
                        if (pid == 3002 && sig == WineProcesses.SIGKILL) File(proc, "3002").deleteRecursively()
                    },
                )

            assertEquals(3, result.found.size)
            assertTrue("all processes should be gone, got ${result.remaining}", result.remaining.isEmpty())
            assertEquals(3, result.cleanedCount)
            assertTrue("ghost receives SIGKILL immediately", (7208 to WineProcesses.SIGKILL) in signals)
            assertTrue("live 3001 receives SIGTERM only", (3001 to WineProcesses.SIGTERM) in signals)
            assertTrue("live 3001 not SIGKILLed", (3001 to WineProcesses.SIGKILL) !in signals)
            assertTrue("stubborn 3002 receives SIGTERM then SIGKILL", (3002 to WineProcesses.SIGTERM) in signals)
            assertTrue("stubborn 3002 escalated to SIGKILL", (3002 to WineProcesses.SIGKILL) in signals)
            assertTrue("cleanup logged", logs.any { it.contains("cleaning 3 lingering process") })
        }

    @Test
    fun `waitThenSweep lets live processes drain naturally without signaling`() = runTest {
        val proc = temp.newFolder("proc")
        val prefixRoot = File("/data/user/0/app.amphora/files/amphora/prefixes")

        writeProc(
            proc,
            4001,
            comm = "wineserver",
            state = 'S',
            threads = 1,
            env = listOf("WINEPREFIX=$prefixRoot/game1"),
        )

        var checks = 0
        val signals = mutableListOf<Pair<Int, Int>>()
        val result =
            WineProcesses.waitThenSweep(
                context = null,
                prefixRoot = prefixRoot,
                drainGraceMs = 400L,
                termGraceMs = 50L,
                killGraceMs = 50L,
                procRoot = proc,
                protectedPids = {
                    checks++
                    // Simulate wineserver finishing its registry flush on the second poll.
                    if (checks >= 2) File(proc, "4001").deleteRecursively()
                    setOf(1000)
                },
                sendSignal = { pid, sig -> signals += pid to sig },
            )

        assertTrue("should not signal a process that exits cleanly during drain", signals.isEmpty())
        assertTrue(result.remaining.isEmpty())
    }

    private fun writeProc(
        procRoot: File,
        pid: Int,
        comm: String,
        state: Char,
        threads: Int,
        argv: List<String> = emptyList(),
        env: List<String> = emptyList(),
    ) {
        val dir = File(procRoot, pid.toString()).apply { mkdirs() }
        File(dir, "stat").writeText("$pid ($comm) $state 1 $pid $pid 0 -1\n")
        File(dir, "status").writeText("Name:\t$comm\nState:\t$state\nThreads:\t$threads\n")
        if (argv.isNotEmpty()) {
            File(dir, "cmdline").writeBytes(argv.joinToString("\u0000", postfix = "\u0000").encodeToByteArray())
        } else {
            File(dir, "cmdline").writeBytes(ByteArray(0))
        }
        if (env.isNotEmpty()) {
            File(dir, "environ").writeBytes(env.joinToString("\u0000", postfix = "\u0000").encodeToByteArray())
        }
    }
}
