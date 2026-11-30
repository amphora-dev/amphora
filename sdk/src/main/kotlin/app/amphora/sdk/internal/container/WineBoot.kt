package app.amphora.sdk.internal.container

import android.content.Context
import app.amphora.sdk.R
import app.amphora.sdk.engine.InstalledRuntime
import app.amphora.sdk.internal.AmphoraPaths
import app.amphora.sdk.internal.engine.engineEnv
import app.amphora.sdk.internal.sdkString
import app.amphora.sdk.internal.session.SessionSpec
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Has Wine fill an empty directory with a complete prefix. */
internal fun interface PrefixInitializer {
    /** Returns once the prefix is fully written (registry included); throws [IOException] if Wine failed. */
    suspend fun initialize(prefix: File, runtime: InstalledRuntime, log: File)
}

/**
 * `wineboot --init` without a display: no driver is loaded, so this runs in
 * the app process, outside any session. The registry is written when the
 * wineserver exits, hence the `wineserver -w` afterwards.
 */
internal class WineBoot(private val paths: AmphoraPaths, private val context: Context? = null) : PrefixInitializer {
    override suspend fun initialize(prefix: File, runtime: InstalledRuntime, log: File) {
        paths.home.mkdirs()
        paths.tmp.mkdirs()
        val env =
            engineEnv(paths, runtime, prefix) +
                mapOf(
                    // Menu entries and file associations mean nothing here.
                    "WINEDLLOVERRIDES" to "winemenubuilder.exe=d",
                    "WINEDEBUG" to "fixme-all",
                    // Keep the shared template independent of the device locale;
                    // sessions apply the effective locale via LC_ALL / LANG.
                    "LC_ALL" to "en_US.UTF-8",
                    "LANG" to "en_US.UTF-8",
                )
        try {
            val boot = run(listOf(SessionSpec.LINKER, runtime.loader.path, "wineboot.exe", "--init"), prefix, env, log)
            val code = await(boot, BOOT_TIMEOUT_MS, "wineboot")
            if (code != 0) {
                throw IOException(
                    context.sdkString(R.string.amphora_err_wineboot_exit, "wineboot exited with code $code", code),
                )
            }
            val wait = run(listOf(SessionSpec.LINKER, runtime.server.path, "-w"), prefix, env, log)
            await(wait, SERVER_TIMEOUT_MS, "wineserver")
        } catch (e: Throwable) {
            // Whatever is still running would keep writing into a directory that is about to be deleted.
            runCatching {
                run(listOf(SessionSpec.LINKER, runtime.server.path, "-k"), prefix, env, log)
                    .waitFor(KILL_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            }
            throw e
        }
        if (!File(prefix, "system.reg").isFile) {
            throw IOException(
                context.sdkString(R.string.amphora_err_wineboot_no_reg, "wineboot did not create the registry"),
            )
        }
    }

    private fun run(command: List<String>, prefix: File, env: Map<String, String>, log: File): Process =
        ProcessBuilder(command)
            .directory(prefix)
            .redirectErrorStream(true)
            .redirectOutput(ProcessBuilder.Redirect.appendTo(log))
            .apply { environment().putAll(env) }
            .start()

    /** Waits for [process], giving up when the coroutine is cancelled or [timeoutMs] pass. */
    private suspend fun await(process: Process, timeoutMs: Long, what: String): Int {
        val coroutineContext = currentCoroutineContext()
        val deadline = System.nanoTime() + timeoutMs * 1_000_000
        try {
            while (!process.waitFor(POLL_MS, TimeUnit.MILLISECONDS)) {
                coroutineContext.ensureActive()
                if (System.nanoTime() > deadline) {
                    val secs = timeoutMs / 1000
                    throw IOException(
                        context.sdkString(
                            R.string.amphora_err_process_timeout,
                            "$what timed out after ${secs}s",
                            what,
                            secs,
                        ),
                    )
                }
            }
            return process.exitValue()
        } finally {
            if (process.isAlive) process.destroyForcibly()
        }
    }

    private companion object {
        const val POLL_MS = 200L
        const val BOOT_TIMEOUT_MS = 300_000L
        const val SERVER_TIMEOUT_MS = 60_000L
        const val KILL_TIMEOUT_MS = 5_000L
    }
}
