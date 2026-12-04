package app.amphora.sdk.internal.session

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.os.PersistableBundle
import app.amphora.sdk.internal.AmphoraLog
import java.io.File
import java.net.HttpURLConnection
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Uploads recorded Fossilize `.foz` shader deltas under [JobScheduler] with an unmetered network
 * constraint.
 *
 * Android 15+ aborts background TCP sockets ~5 seconds after the last Activity leaves foreground,
 * which kills large AAA `.foz` uploads started from a plain coroutine on session exit. Running the
 * transfer inside a [JobService] grants OS-managed background network access, automatically defers
 * until Wi-Fi is available, and survives the user switching away or swiping the app away.
 */
internal class ShaderUploadJobService : JobService() {
    private class RunningUpload(
        val job: Job,
        val cancelled: AtomicBoolean,
        val activeConn: AtomicReference<HttpURLConnection?>,
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    private val disconnectScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val running = ConcurrentHashMap<Int, RunningUpload>()

    override fun onStartJob(params: JobParameters): Boolean {
        val request = fromExtras(params.extras)
        if (request == null) {
            AmphoraLog.w("shader-cache-upload job ${params.jobId}: missing extras, dropping")
            return false
        }
        val cancelled = AtomicBoolean(false)
        val activeConn = AtomicReference<HttpURLConnection?>(null)
        val job =
            scope.launch {
                var reschedule = false
                try {
                    val outcome =
                        ShaderCacheSync.uploadDelta(
                            request = request,
                            context = applicationContext,
                            requireUnmetered = true,
                            isCancelled = { cancelled.get() },
                            activeConnection = activeConn,
                        )
                    reschedule = outcome.retryable
                    request.logFilePath?.let { path ->
                        val file = File(path)
                        if (file.parentFile?.isDirectory == true) {
                            runCatching {
                                SessionLog(file).line(
                                    "shader-cache upload (job): status=${outcome.status} " +
                                        "uploaded=${outcome.uploaded} dup=${outcome.duplicates} " +
                                        "skipped=${outcome.skipped} ${outcome.durationMs}ms",
                                )
                            }
                        }
                    }
                } catch (e: Exception) {
                    if (!cancelled.get()) {
                        AmphoraLog.w("shader-cache-upload job ${params.jobId} failed (${e.message})")
                        reschedule = true
                    }
                } finally {
                    running.remove(params.jobId)
                    if (!cancelled.get()) {
                        jobFinished(params, reschedule)
                    }
                }
            }
        running[params.jobId] = RunningUpload(job, cancelled, activeConn)
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        val current = running.remove(params.jobId) ?: return false
        current.cancelled.set(true)
        val conn = current.activeConn.getAndSet(null)
        if (conn != null) {
            disconnectScope.launch { runCatching { conn.disconnect() } }
        }
        current.job.cancel()
        AmphoraLog.i("shader-cache-upload job ${params.jobId} stopped by system; rescheduling")
        return true
    }

    override fun onDestroy() {
        for (entry in running.values) {
            entry.cancelled.set(true)
            val conn = entry.activeConn.getAndSet(null)
            if (conn != null) {
                disconnectScope.launch { runCatching { conn.disconnect() } }
            }
            entry.job.cancel()
        }
        running.clear()
        scope.cancel()
        disconnectScope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val NAMESPACE = "amphora.shader-upload"
        private const val JOB_ID_BASE = 0x414D_0000
        private const val INITIAL_BACKOFF_MS = 30_000L

        private const val EXTRA_BASE_URL = "base_url"
        private const val EXTRA_BUCKET = "bucket"
        private const val EXTRA_GAME_ID = "game_id"
        private const val EXTRA_EXE_SHA256 = "exe_sha256"
        private const val EXTRA_EXE_NAME = "exe_name"
        private const val EXTRA_RUNTIME_NAME = "runtime_name"
        private const val EXTRA_CACHE_DIR = "cache_dir"
        private const val EXTRA_LOG_FILE = "log_file"

        internal fun jobIdFor(gameId: String): Int = JOB_ID_BASE or (gameId.hashCode() and 0x7FFF)

        internal fun toExtras(request: ShaderCacheSync.UploadRequest): PersistableBundle = PersistableBundle().apply {
            putString(EXTRA_BASE_URL, request.baseUrl)
            putString(EXTRA_BUCKET, request.bucket)
            putString(EXTRA_GAME_ID, request.gameId)
            putString(EXTRA_EXE_SHA256, request.exeSha256)
            putString(EXTRA_EXE_NAME, request.exeName)
            putString(EXTRA_RUNTIME_NAME, request.runtimeName)
            putString(EXTRA_CACHE_DIR, request.cacheDirPath)
            request.logFilePath?.let { putString(EXTRA_LOG_FILE, it) }
        }

        internal fun fromExtras(extras: PersistableBundle): ShaderCacheSync.UploadRequest? {
            val baseUrl = extras.getString(EXTRA_BASE_URL)?.takeIf { it.isNotBlank() } ?: return null
            val bucket = extras.getString(EXTRA_BUCKET)?.takeIf { it.isNotBlank() } ?: return null
            val gameId = extras.getString(EXTRA_GAME_ID)?.takeIf { it.isNotBlank() } ?: return null
            val exeSha256 = extras.getString(EXTRA_EXE_SHA256)?.takeIf { it.isNotBlank() } ?: return null
            val exeName = extras.getString(EXTRA_EXE_NAME).orEmpty()
            val runtimeName = extras.getString(EXTRA_RUNTIME_NAME).orEmpty()
            val cacheDir = extras.getString(EXTRA_CACHE_DIR)?.takeIf { it.isNotBlank() } ?: return null
            val logFile = extras.getString(EXTRA_LOG_FILE)?.takeIf { it.isNotBlank() }
            return ShaderCacheSync.UploadRequest(
                baseUrl = baseUrl,
                bucket = bucket,
                gameId = gameId,
                exeSha256 = exeSha256,
                exeName = exeName,
                runtimeName = runtimeName,
                cacheDirPath = cacheDir,
                logFilePath = logFile,
            )
        }

        private fun scheduler(context: Context): JobScheduler? {
            val raw = context.getSystemService(JobScheduler::class.java) ?: return null
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                raw.forNamespace(NAMESPACE)
            } else {
                raw
            }
        }

        internal fun schedule(
            context: Context,
            request: ShaderCacheSync.UploadRequest,
            estimatedBytes: Long,
        ): Boolean = runCatching {
            val jobScheduler = scheduler(context) ?: return false
            val id = jobIdFor(request.gameId)
            val info =
                JobInfo.Builder(id, ComponentName(context, ShaderUploadJobService::class.java))
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_UNMETERED)
                    .setEstimatedNetworkBytes(0L, estimatedBytes.coerceAtLeast(1024L))
                    .setBackoffCriteria(INITIAL_BACKOFF_MS, JobInfo.BACKOFF_POLICY_EXPONENTIAL)
                    .setPersisted(false)
                    .setExtras(toExtras(request))
                    .build()
            val ok = jobScheduler.schedule(info) == JobScheduler.RESULT_SUCCESS
            if (ok) {
                AmphoraLog.i(
                    "shader-cache-upload: scheduled job $id for ${request.gameId} (~${estimatedBytes}B)",
                )
            } else {
                AmphoraLog.w("shader-cache-upload: JobScheduler rejected job $id")
            }
            ok
        }.getOrElse { e ->
            AmphoraLog.w("shader-cache-upload: failed to schedule job (${e.message})")
            false
        }

        internal fun cancel(context: Context, gameId: String) {
            runCatching {
                scheduler(context)?.cancel(jobIdFor(gameId))
            }
        }
    }
}
