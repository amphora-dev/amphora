package app.amphora.sdk.internal.session

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import app.amphora.sdk.internal.AmphoraLog
import app.amphora.sdk.session.SessionProblem
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

/**
 * Inspects deterministic, single-source failure signals once a session ends:
 * 1. Android API 30+ [ApplicationExitInfo] for the `:wine` process PID
 *    (only LMK/OOM, native crash, and ANR; normal `EXIT_SELF` and SDK-driven
 *    `SIGNALED` are ignored).
 * 2. A closed set of exact Wine fatal literals in the session log.
 */
internal object SessionProblemDetector {
    private const val MAX_LOG_BYTES = 512 * 1024L

    fun detect(context: Context?, pid: Int, logFile: File, log: ((String) -> Unit)? = null): SessionProblem? {
        fromExitInfo(context, pid, log)?.let { return it }
        return readTail(logFile)?.let(::detectFromLog)
    }

    internal fun detectFromExitReason(reason: Int): SessionProblem? = when (reason) {
        ApplicationExitInfo.REASON_LOW_MEMORY -> SessionProblem.OutOfMemory
        ApplicationExitInfo.REASON_CRASH_NATIVE -> SessionProblem.NativeCrash
        ApplicationExitInfo.REASON_ANR -> SessionProblem.Anr
        else -> null
    }

    internal fun detectFromLog(logText: String): SessionProblem? {
        var found: SessionProblem? = null
        for (raw in logText.lineSequence()) {
            val line = raw.trimEnd('\r')
            val candidate =
                when {
                    line.contains(":err:mscoree:") && line.contains("Wine Mono is not installed") ->
                        SessionProblem.MissingMono
                    (line.contains(":err:module:import_dll") && line.contains("not found")) ||
                        (line.contains(":err:module:find_forwarded_export") && line.contains("module not found")) ->
                        SessionProblem.MissingDll
                    line.contains(":err:vulkan:") -> SessionProblem.VulkanFailed
                    line.contains("wine:") && line.contains("starting debugger...") -> SessionProblem.AppCrash
                    else -> null
                }
            if (candidate != null && (found == null || priority(candidate) < priority(found))) {
                found = candidate
            }
        }
        return found
    }

    private fun priority(problem: SessionProblem): Int = when (problem) {
        SessionProblem.MissingMono -> 0
        SessionProblem.MissingDll -> 1
        SessionProblem.VulkanFailed -> 2
        SessionProblem.AppCrash -> 3
        else -> 4
    }

    private fun fromExitInfo(context: Context?, pid: Int, log: ((String) -> Unit)?): SessionProblem? {
        if (context == null || pid <= 0) return null
        return try {
            val am = context.getSystemService(ActivityManager::class.java) ?: return null
            val info =
                am.getHistoricalProcessExitReasons(context.packageName, pid, 1)
                    .firstOrNull { it.pid == pid }
                    ?: return null
            val problem = detectFromExitReason(info.reason) ?: return null
            log?.invoke("process exit reason: ${reasonName(info.reason)} (pid $pid)")
            problem
        } catch (e: RuntimeException) {
            AmphoraLog.w("cannot read ApplicationExitInfo for pid $pid", e)
            null
        }
    }

    private fun reasonName(reason: Int): String = when (reason) {
        ApplicationExitInfo.REASON_LOW_MEMORY -> "LOW_MEMORY"
        ApplicationExitInfo.REASON_CRASH_NATIVE -> "CRASH_NATIVE"
        ApplicationExitInfo.REASON_ANR -> "ANR"
        else -> reason.toString()
    }

    private fun readTail(file: File): String? {
        if (!file.isFile) return null
        return try {
            RandomAccessFile(file, "r").use { raf ->
                val len = raf.length()
                val start = (len - MAX_LOG_BYTES).coerceAtLeast(0L)
                raf.seek(start)
                val bytes = ByteArray((len - start).toInt())
                raf.readFully(bytes)
                String(bytes, Charsets.UTF_8)
            }
        } catch (_: IOException) {
            null
        }
    }
}
