package app.amphora.sdk.internal.session

import android.app.ActivityManager
import android.content.Context
import android.os.Process
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import app.amphora.sdk.internal.AmphoraLog
import java.io.File
import java.io.IOException
import kotlinx.coroutines.delay

/**
 * Finds and cleans up Wine/game processes belonging to this app's UID via `/proc`.
 *
 * Android's app sandbox exposes only our own UID's `/proc/<pid>` entries, including
 * reparented (`PPID=1`) `wineserver` daemons, hung game children, and broken
 * multi-threaded zombie-leader processes (`state=Z, Threads>1`, whose `cmdline` is
 * empty and `environ` is unreadable). Protecting every PID in
 * [ActivityManager.getRunningAppProcesses] plus [Process.myPid] guarantees we never
 * signal Android framework processes of this package.
 */
internal object WineProcesses {
    /** Environment variable injected into every session so its process tree is self-identifying. */
    const val SESSION_ID_ENV = "AMPHORA_SESSION_ID"

    // Standard Linux/POSIX signal numbers (defined explicitly so JVM unit tests do not see stubbed 0s).
    internal const val SIGKILL = 9
    internal const val SIGTERM = 15

    private const val POLL_MS = 50L
    private const val DRAIN_POLL_MS = 100L
    private const val DEFAULT_TERM_GRACE_MS = 1_000L
    private const val DEFAULT_KILL_GRACE_MS = 1_000L
    private const val DEFAULT_DRAIN_GRACE_MS = 2_000L

    data class Entry(val pid: Int, val comm: String, val state: Char, val threads: Int, val detail: String) {
        val isZombieLeaderGhost: Boolean get() = state == 'Z' && threads > 1

        fun describe(): String = if (isZombieLeaderGhost) {
            "$pid($comm,Z,thr=$threads)"
        } else {
            "$pid($comm)"
        }
    }

    data class SweepResult(val found: List<Entry>, val remaining: List<Entry>) {
        val cleanedCount: Int get() = (found.size - remaining.size).coerceAtLeast(0)
    }

    /**
     * Waits up to [drainGraceMs] for live Wine processes (e.g. `wineserver` flushing
     * registry files after a normal game exit) to exit on their own; sweeps any
     * multi-threaded zombie-leader ghosts or processes that remain past the grace window.
     */
    suspend fun waitThenSweep(
        context: Context?,
        prefixRoot: File? = null,
        runtimeRoot: File? = null,
        sessionId: String? = null,
        drainGraceMs: Long = DEFAULT_DRAIN_GRACE_MS,
        termGraceMs: Long = DEFAULT_TERM_GRACE_MS,
        killGraceMs: Long = DEFAULT_KILL_GRACE_MS,
        log: ((String) -> Unit)? = null,
        procRoot: File = File("/proc"),
        protectedPids: () -> Set<Int> = { appProcessPids(context) },
        sendSignal: (Int, Int) -> Unit = ::killPid,
    ): SweepResult {
        val initial = find(procRoot, protectedPids(), prefixRoot, runtimeRoot, sessionId)
        if (initial.isEmpty()) return SweepResult(emptyList(), emptyList())

        // If any live processes exist, give them a brief natural drain window (e.g. wineserver flushing reg).
        if (initial.any { !it.isZombieLeaderGhost } && drainGraceMs > 0) {
            val deadline = System.currentTimeMillis() + drainGraceMs
            while (System.currentTimeMillis() < deadline) {
                delay(DRAIN_POLL_MS)
                val current = find(procRoot, protectedPids(), prefixRoot, runtimeRoot, sessionId)
                if (current.none { !it.isZombieLeaderGhost }) break
            }
        }

        return sweep(
            context = context,
            prefixRoot = prefixRoot,
            runtimeRoot = runtimeRoot,
            sessionId = sessionId,
            termGraceMs = termGraceMs,
            killGraceMs = killGraceMs,
            log = log,
            procRoot = procRoot,
            protectedPids = protectedPids,
            sendSignal = sendSignal,
        )
    }

    /**
     * Terminates matching Wine processes and multi-threaded zombie-leader ghosts:
     * sends `SIGTERM` to live processes and `SIGKILL` directly to zombie-leader ghosts,
     * waits up to [termGraceMs], then escalates any survivors to `SIGKILL`.
     */
    suspend fun sweep(
        context: Context?,
        prefixRoot: File? = null,
        runtimeRoot: File? = null,
        sessionId: String? = null,
        termGraceMs: Long = DEFAULT_TERM_GRACE_MS,
        killGraceMs: Long = DEFAULT_KILL_GRACE_MS,
        log: ((String) -> Unit)? = null,
        procRoot: File = File("/proc"),
        protectedPids: () -> Set<Int> = { appProcessPids(context) },
        sendSignal: (Int, Int) -> Unit = ::killPid,
    ): SweepResult {
        val initial = find(procRoot, protectedPids(), prefixRoot, runtimeRoot, sessionId)
        if (initial.isEmpty()) return SweepResult(emptyList(), emptyList())

        val summary = initial.joinToString(", ") { it.describe() }
        val message = "cleaning ${initial.size} lingering process(es): $summary"
        AmphoraLog.i(message)
        log?.invoke(message)

        var signaledLive = false
        for (entry in initial) {
            if (entry.isZombieLeaderGhost) {
                sendSignal(entry.pid, SIGKILL)
            } else {
                sendSignal(entry.pid, SIGTERM)
                signaledLive = true
            }
        }

        val firstWait = if (signaledLive) termGraceMs else killGraceMs
        var remaining = waitUntilGone(firstWait, procRoot, protectedPids, prefixRoot, runtimeRoot, sessionId)

        if (remaining.isNotEmpty() && signaledLive) {
            val survivors = remaining.joinToString(", ") { it.describe() }
            val escalate = "escalating SIGKILL to ${remaining.size} process(es): $survivors"
            AmphoraLog.w(escalate)
            log?.invoke(escalate)
            for (entry in remaining) {
                sendSignal(entry.pid, SIGKILL)
            }
            remaining = waitUntilGone(killGraceMs, procRoot, protectedPids, prefixRoot, runtimeRoot, sessionId)
        }

        if (remaining.isNotEmpty()) {
            val stuck = remaining.joinToString(", ") { it.describe() }
            val warn = "still present after SIGKILL: $stuck"
            AmphoraLog.w(warn)
            log?.invoke(warn)
        }
        return SweepResult(initial, remaining)
    }

    /** Returns all Wine processes and multi-threaded zombie-leader ghosts visible under [procRoot]. */
    fun find(
        procRoot: File = File("/proc"),
        protectedPids: Set<Int>,
        prefixRoot: File? = null,
        runtimeRoot: File? = null,
        sessionId: String? = null,
    ): List<Entry> {
        val dirs = procRoot.listFiles { f -> f.isDirectory && f.name.all(Char::isDigit) } ?: return emptyList()
        val prefixPath = prefixRoot?.path
        val runtimePath = runtimeRoot?.path
        val matches = ArrayList<Entry>()
        for (dir in dirs) {
            val pid = dir.name.toIntOrNull() ?: continue
            if (pid <= 1 || pid in protectedPids) continue
            val stat = parseStat(File(dir, "stat")) ?: continue
            val threads = parseThreads(File(dir, "status"))

            if (stat.state == 'Z') {
                // Single-thread zombies are already dead and owned by their parent's waitpid.
                // Multi-thread zombie leaders (thr > 1) still hold live worker threads (audio/ports/binder).
                if (threads > 1) {
                    matches += Entry(pid, stat.comm, stat.state, threads, "zombie-leader")
                }
                continue
            }

            val argv = readNulStrings(File(dir, "cmdline"))
            val env = readNulStrings(File(dir, "environ"))
            if (isWineProcess(argv, env, prefixPath, runtimePath, sessionId)) {
                matches += Entry(pid, stat.comm, stat.state, threads, argv.joinToString(" ").take(120))
            }
        }
        return matches.sortedBy { it.pid }
    }

    internal data class ProcStat(val comm: String, val state: Char)

    internal fun parseStat(file: File): ProcStat? {
        val text = readSmallText(file) ?: return null
        val open = text.indexOf('(')
        val close = text.lastIndexOf(')')
        if (open < 0 || close <= open + 1 || close + 2 >= text.length) return null
        val comm = text.substring(open + 1, close)
        val after = text.substring(close + 1).trimStart()
        val state = after.firstOrNull() ?: return null
        return ProcStat(comm, state)
    }

    internal fun parseThreads(file: File): Int {
        val text = readSmallText(file) ?: return 1
        for (line in text.lineSequence()) {
            if (line.startsWith("Threads:")) {
                return line.substringAfter(':').trim().toIntOrNull() ?: 1
            }
        }
        return 1
    }

    private fun isWineProcess(
        argv: List<String>,
        env: List<String>,
        prefixPath: String?,
        runtimePath: String?,
        sessionId: String?,
    ): Boolean {
        if (sessionId != null) {
            val exactTag = "$SESSION_ID_ENV=$sessionId"
            if (env.any { it == exactTag }) return true
            // When scoping to a specific session, only match processes carrying that session's tag.
            return false
        }

        if (env.any { it.startsWith("$SESSION_ID_ENV=") }) return true

        val winePrefix = env.firstOrNull { it.startsWith("WINEPREFIX=") }?.substringAfter('=')
        if (winePrefix != null) {
            if (prefixPath == null || winePrefix == prefixPath || winePrefix.startsWith("$prefixPath/")) {
                return true
            }
        }

        val exe = argv.firstOrNull() ?: return false
        val isLinker = exe == SessionSpec.LINKER || exe == "linker64"
        if (isLinker) {
            val joined = argv.joinToString(" ")
            if (runtimePath != null && joined.contains(runtimePath)) return true
            if (joined.contains("wineserver") || joined.contains("/lib/wine/") ||
                joined.contains(".exe", ignoreCase = true)
            ) {
                return true
            }
        }
        return false
    }

    private suspend fun waitUntilGone(
        timeoutMs: Long,
        procRoot: File,
        protectedPids: () -> Set<Int>,
        prefixRoot: File?,
        runtimeRoot: File?,
        sessionId: String?,
    ): List<Entry> {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (true) {
            val remaining = find(procRoot, protectedPids(), prefixRoot, runtimeRoot, sessionId)
            if (remaining.isEmpty() || System.currentTimeMillis() >= deadline) return remaining
            delay(POLL_MS)
        }
    }

    private fun appProcessPids(context: Context?): Set<Int> {
        val pids = HashSet<Int>(4)
        pids += Process.myPid()
        try {
            context?.getSystemService(ActivityManager::class.java)
                ?.runningAppProcesses
                ?.forEach { pids += it.pid }
        } catch (e: RuntimeException) {
            AmphoraLog.w("could not query runningAppProcesses", e)
        }
        return pids
    }

    private fun killPid(pid: Int, signal: Int) {
        try {
            Os.kill(pid, signal)
        } catch (e: ErrnoException) {
            if (e.errno != OsConstants.ESRCH) {
                AmphoraLog.w("kill($pid, $signal) failed: errno=${e.errno}")
            }
        }
    }

    private fun readSmallText(file: File): String? = try {
        file.readText()
    } catch (_: IOException) {
        null
    } catch (_: SecurityException) {
        null
    }

    private fun readNulStrings(file: File): List<String> = try {
        val bytes = file.readBytes()
        if (bytes.isEmpty()) {
            emptyList()
        } else {
            bytes.decodeToString().split('\u0000').filter { it.isNotEmpty() }
        }
    } catch (_: IOException) {
        emptyList()
    } catch (_: SecurityException) {
        emptyList()
    }
}
