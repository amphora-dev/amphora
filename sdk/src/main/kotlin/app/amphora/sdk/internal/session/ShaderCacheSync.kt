package app.amphora.sdk.internal.session

import android.content.Context
import android.net.ConnectivityManager
import android.os.Build
import app.amphora.sdk.engine.InstalledRuntime
import app.amphora.sdk.engine.RuntimeManifest
import app.amphora.sdk.internal.AmphoraJson
import app.amphora.sdk.internal.AmphoraLog
import app.amphora.sdk.library.Game
import java.io.File
import java.io.InterruptedIOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicReference
import kotlinx.serialization.Serializable

/**
 * Syncs GPU-agnostic Fossilize `.foz` pipeline archives with the shared cloud cache
 * (`amphora-cache` Worker + R2):
 * - Pre-launch: checks `<baseUrl>/v1/foz/<bucket>/<exeSha256>.meta.json` and downloads
 *   `<exeSha256>.foz` into `<cacheDir>/fossilize/pool/cloud.foz`, which [FossilizeReplayer]
 *   then compiles locally for this device's Turnip GPU before Wine starts.
 * - Post-session: on unmetered networks when `mode == "sync"`, uploads any newly recorded
 *   `<cacheDir>/fossilize/record/` `.foz` delta (pipelines absent from the pool) in the background.
 *
 * Every network call is strictly bounded and non-fatal: offline devices or server errors never
 * delay or block game launch or session exit.
 */
internal object ShaderCacheSync {
    private const val CLOUD_FOZ = "cloud.foz"
    private const val CLOUD_SHA = "cloud.sha256"
    private const val CLOUD_CHECKED = "cloud.checked"
    private const val UPLOADED_LOG = "record.uploaded"
    private const val CIRCUIT_FILE = "shader_cloud_circuit.txt"

    private const val MIN_FOZ_BYTES = 64L
    private const val MAX_UPLOAD_BYTES = 95L * 1024L * 1024L
    private const val MAX_DOWNLOAD_BYTES = 256L * 1024L * 1024L
    private const val HIT_CHECK_TTL_MS = 6L * 60L * 60L * 1000L // 6 hours
    private const val MISS_CHECK_TTL_MS = 10L * 60L * 1000L // 10 minutes
    private const val DISABLED_503_BACKOFF_MS = 6L * 60L * 60L * 1000L // 6 hours on explicit 503 shutdown
    private val ERROR_BACKOFF_MS =
        longArrayOf(
            5L * 60L * 1000L, // 1st failure: 5 min
            30L * 60L * 1000L, // 2nd failure: 30 min
            2L * 60L * 60L * 1000L, // 3rd failure: 2 hours
            6L * 60L * 60L * 1000L, // 4th+ failure: 6 hours cap
        )
    private const val CONNECT_TIMEOUT_MS = 4_000
    private const val META_READ_TIMEOUT_MS = 8_000
    private const val TRANSFER_READ_TIMEOUT_MS = 120_000

    private val FOZ_MAGIC =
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
        )
    private val MAJOR_VERSION_REGEX = Regex("""(?:^|[^0-9])(\d+)\.""")
    private val SHA256_REGEX = Regex("""^[0-9a-f]{64}$""")

    @Serializable
    internal data class RemotePoolMeta(
        val gameId: String = "",
        val bucket: String = "",
        val sha256: String,
        val size: Long,
        val updatedAt: String = "",
        val exeName: String? = null,
    )

    data class SyncOutcome(
        val status: String,
        val bucket: String = "",
        val downloaded: Boolean = false,
        val bytes: Long = 0L,
        val sha256: String = "",
        val durationMs: Long = 0L,
    )

    internal data class UploadRequest(
        val baseUrl: String,
        val bucket: String,
        val gameId: String,
        val exeSha256: String,
        val exeName: String,
        val runtimeName: String,
        val cacheDirPath: String,
        val logFilePath: String? = null,
    )

    internal data class PendingUpload(
        val status: String,
        val request: UploadRequest? = null,
        val fileCount: Int = 0,
        val totalBytes: Long = 0L,
        val oversized: Int = 0,
    )

    data class UploadOutcome(
        val status: String = "ok",
        val uploaded: Int = 0,
        val duplicates: Int = 0,
        val skipped: Int = 0,
        val durationMs: Long = 0L,
        val retryable: Boolean = false,
    )

    /**
     * Derives the translation-layer bucket from [manifest] (e.g. `dxvk3-vkd3d3`).
     * Intentionally omits GPU model and Turnip version because `.foz` archives are GPU-agnostic.
     */
    internal fun shaderBucket(manifest: RuntimeManifest): String {
        val parts = ArrayList<String>(2)
        manifest.dxvk?.version?.let { v ->
            majorVersion(v)?.let { parts += "dxvk$it" }
        }
        manifest.vkd3d?.version?.let { v ->
            majorVersion(v)?.let { parts += "vkd3d$it" }
        }
        return if (parts.isEmpty()) "vk" else parts.joinToString("-")
    }

    internal fun hasFozMagic(bytes: ByteArray, length: Int = bytes.size): Boolean {
        if (length < FOZ_MAGIC.size + 4) return false
        for (i in FOZ_MAGIC.indices) {
            if (bytes[i] != FOZ_MAGIC[i]) return false
        }
        return true
    }

    /** Downloads a newer cloud `.foz` into `<cacheDir>/fossilize/pool/cloud.foz` if available. */
    fun syncBeforeLaunch(
        baseUrl: String?,
        mode: String,
        runtime: InstalledRuntime,
        game: Game,
        cacheDir: File,
        sessionEnv: Map<String, String>,
        nowMs: Long = System.currentTimeMillis(),
        onStart: () -> Unit = {},
    ): SyncOutcome {
        val t0 = System.currentTimeMillis()
        val cleanBase = baseUrl?.trim()?.trimEnd('/').orEmpty()
        if (mode == "off") {
            AmphoraLog.i("shader-cache-sync: skipped (remote disabled by cache.shaderCloud=off)")
            return SyncOutcome("off")
        }
        if (cleanBase.isEmpty()) return SyncOutcome("no_url")
        if (runtime.manifest.fossilize == null || runtime.manifest.mesa == null) return SyncOutcome("no_fossilize")
        if (sessionEnv["MESA_SHADER_CACHE_DISABLE"] == "true") return SyncOutcome("cache_disabled")
        val gameKey = game.exeSha256.lowercase()
        if (!SHA256_REGEX.matches(gameKey)) return SyncOutcome("invalid_game_hash")

        val circuitFile = circuitStateFile(cacheDir)
        if (isCircuitOpen(circuitFile, nowMs)) {
            AmphoraLog.i("shader-cache-sync: skipped (circuit_open)")
            return SyncOutcome("circuit_open")
        }

        val poolDir = FossilizeReplayer.poolDir(cacheDir).apply { mkdirs() }
        val cloudFile = File(poolDir, CLOUD_FOZ)
        val shaFile = File(poolDir, CLOUD_SHA)
        val checkedFile = File(poolDir, CLOUD_CHECKED)

        val bucket = shaderBucket(runtime.manifest)
        val lastChecked = readLong(checkedFile)
        if (lastChecked != null) {
            val ttl =
                if (cloudFile.isFile && cloudFile.length() >= MIN_FOZ_BYTES) HIT_CHECK_TTL_MS else MISS_CHECK_TTL_MS
            if (nowMs - lastChecked in 0 until ttl) {
                val st = if (cloudFile.isFile) "ttl_hit" else "ttl_miss"
                AmphoraLog.i("shader-cache-sync: $bucket/${gameKey.take(12)} status=$st")
                return SyncOutcome(st, bucket = bucket, sha256 = readTrimmed(shaFile).orEmpty())
            }
        }

        return runCatching {
            val metaUrl = "$cleanBase/v1/foz/$bucket/$gameKey.meta.json"
            val (code, body) = httpGetText(metaUrl, META_READ_TIMEOUT_MS)
            val elapsed = { System.currentTimeMillis() - t0 }
            if (code == 404) {
                resetCircuit(circuitFile)
                writeTextQuietly(checkedFile, nowMs.toString())
                AmphoraLog.i("shader-cache-sync: $bucket/${gameKey.take(12)} status=miss ${elapsed()}ms")
                return@runCatching SyncOutcome("miss", bucket = bucket, durationMs = elapsed())
            }
            if (code == 503) {
                tripCircuit(circuitFile, nowMs, explicitShutdown = true)
                AmphoraLog.i("shader-cache-sync: remote disabled (HTTP 503), circuit open 6h ${elapsed()}ms")
                return@runCatching SyncOutcome("remote_disabled", bucket = bucket, durationMs = elapsed())
            }
            if (code != 200 || body.isNullOrBlank()) {
                if (code >= 500 || code <= 0) tripCircuit(circuitFile, nowMs, explicitShutdown = false)
                AmphoraLog.w("shader-cache-sync: $bucket/${gameKey.take(12)} meta HTTP $code ${elapsed()}ms")
                return@runCatching SyncOutcome("http_$code", bucket = bucket, durationMs = elapsed())
            }
            resetCircuit(circuitFile)

            val meta = AmphoraJson.decodeFromString(RemotePoolMeta.serializer(), body)
            val expectedSha = meta.sha256.lowercase()
            if (!SHA256_REGEX.matches(expectedSha) || meta.size < MIN_FOZ_BYTES || meta.size > MAX_DOWNLOAD_BYTES) {
                AmphoraLog.w("shader-cache-sync: $bucket/${gameKey.take(12)} invalid meta size=${meta.size}")
                return@runCatching SyncOutcome("invalid_meta", bucket = bucket, durationMs = elapsed())
            }

            val localSha = readTrimmed(shaFile)
            if (localSha == expectedSha && cloudFile.isFile && cloudFile.length() == meta.size) {
                writeTextQuietly(checkedFile, nowMs.toString())
                val shortKey = gameKey.take(12)
                AmphoraLog.i(
                    "shader-cache-sync: $bucket/$shortKey status=up_to_date sha=${expectedSha.take(12)} ${elapsed()}ms",
                )
                return@runCatching SyncOutcome(
                    "up_to_date",
                    bucket = bucket,
                    bytes = meta.size,
                    sha256 = expectedSha,
                    durationMs = elapsed(),
                )
            }

            onStart()
            val fozUrl = "$cleanBase/v1/foz/$bucket/$gameKey.foz"
            val tmp = File(poolDir, "$CLOUD_FOZ.tmp")
            val downloaded = httpDownloadFoz(fozUrl, tmp, expectedSha)
            if (downloaded <= 0L) {
                tmp.delete()
                AmphoraLog.w("shader-cache-sync: $bucket/${gameKey.take(12)} download failed ${elapsed()}ms")
                return@runCatching SyncOutcome("download_failed", bucket = bucket, durationMs = elapsed())
            }

            if (cloudFile.exists()) cloudFile.delete()
            if (!tmp.renameTo(cloudFile)) {
                tmp.copyTo(cloudFile, overwrite = true)
                tmp.delete()
            }
            writeTextQuietly(shaFile, expectedSha)
            writeTextQuietly(checkedFile, nowMs.toString())
            val ms = elapsed()
            val shortKey = gameKey.take(12)
            AmphoraLog.i(
                "shader-cache-sync: downloaded $bucket/$shortKey ${downloaded}B sha=${expectedSha.take(12)} ${ms}ms",
            )
            SyncOutcome(
                "downloaded",
                bucket = bucket,
                downloaded = true,
                bytes = downloaded,
                sha256 = expectedSha,
                durationMs = ms,
            )
        }.getOrElse { e ->
            tripCircuit(circuitFile, nowMs, explicitShutdown = false)
            val ms = System.currentTimeMillis() - t0
            AmphoraLog.w("shader-cache-sync: pre-launch sync skipped (${e.message}) ${ms}ms")
            SyncOutcome("error", bucket = bucket, durationMs = ms)
        }
    }

    /**
     * Checks whether [cacheDir] has at least one new valid `.foz` delta worth scheduling for
     * background upload, without making any network calls.
     */
    internal fun inspectPendingUpload(
        baseUrl: String?,
        mode: String,
        runtime: InstalledRuntime,
        game: Game,
        cacheDir: File,
        logFilePath: String? = null,
        nowMs: Long = System.currentTimeMillis(),
    ): PendingUpload {
        val cleanBase = baseUrl?.trim()?.trimEnd('/').orEmpty()
        if (mode != "sync") return PendingUpload("disabled_$mode")
        if (cleanBase.isEmpty()) return PendingUpload("no_url")
        if (runtime.manifest.fossilize == null) return PendingUpload("no_fossilize")
        val gameKey = game.exeSha256.lowercase()
        if (!SHA256_REGEX.matches(gameKey)) return PendingUpload("invalid_game_hash")
        val circuitFile = circuitStateFile(cacheDir)
        if (isCircuitOpen(circuitFile, nowMs)) return PendingUpload("circuit_open")

        val allFoz = listRecordedFoz(cacheDir)
        val oversized = allFoz.count { it.length() > MAX_UPLOAD_BYTES }
        val candidates = allFoz.filter { it.length() <= MAX_UPLOAD_BYTES }
        if (candidates.isEmpty()) {
            return PendingUpload(if (oversized > 0) "oversized" else "empty", oversized = oversized)
        }

        val alreadyUploaded = loadUploadedHashes(cacheDir)
        var pendingFiles = 0
        var pendingBytes = 0L
        for (file in candidates) {
            if (!fileHasFozMagic(file)) continue
            val sha = runCatching { sha256File(file) }.getOrNull() ?: continue
            if (sha in alreadyUploaded) continue
            pendingFiles++
            pendingBytes += file.length()
        }
        if (pendingFiles == 0) {
            return PendingUpload(if (oversized > 0) "oversized" else "up_to_date", oversized = oversized)
        }
        val request =
            UploadRequest(
                baseUrl = cleanBase,
                bucket = shaderBucket(runtime.manifest),
                gameId = game.id,
                exeSha256 = gameKey,
                exeName = File(game.exePath).name,
                runtimeName = runtime.manifest.name,
                cacheDirPath = cacheDir.path,
                logFilePath = logFilePath,
            )
        return PendingUpload(
            status = "ready",
            request = request,
            fileCount = pendingFiles,
            totalBytes = pendingBytes,
            oversized = oversized,
        )
    }

    /** Uploads newly recorded delta `.foz` archives after a session ends cleanly. */
    fun uploadDelta(
        baseUrl: String?,
        mode: String,
        runtime: InstalledRuntime,
        game: Game,
        cacheDir: File,
        context: Context? = null,
        requireUnmetered: Boolean = true,
        nowMs: Long = System.currentTimeMillis(),
    ): UploadOutcome {
        val cleanBase = baseUrl?.trim()?.trimEnd('/').orEmpty()
        if (mode != "sync") {
            AmphoraLog.i("shader-cache-upload: skipped (mode=$mode)")
            return UploadOutcome(status = "disabled_$mode", skipped = 1)
        }
        if (cleanBase.isEmpty()) return UploadOutcome(status = "no_url", skipped = 1)
        if (runtime.manifest.fossilize == null) return UploadOutcome(status = "no_fossilize", skipped = 1)
        val gameKey = game.exeSha256.lowercase()
        if (!SHA256_REGEX.matches(gameKey)) return UploadOutcome(status = "invalid_game_hash", skipped = 1)
        val request =
            UploadRequest(
                baseUrl = cleanBase,
                bucket = shaderBucket(runtime.manifest),
                gameId = game.id,
                exeSha256 = gameKey,
                exeName = File(game.exePath).name,
                runtimeName = runtime.manifest.name,
                cacheDirPath = cacheDir.path,
            )
        return uploadDelta(
            request = request,
            context = context,
            requireUnmetered = requireUnmetered,
            nowMs = nowMs,
        )
    }

    /**
     * Uploads newly recorded `.foz` deltas described by [request]. Designed to run either
     * directly or inside [ShaderUploadJobService] without needing live in-memory SDK state.
     */
    internal fun uploadDelta(
        request: UploadRequest,
        context: Context? = null,
        requireUnmetered: Boolean = true,
        nowMs: Long = System.currentTimeMillis(),
        isCancelled: () -> Boolean = { false },
        activeConnection: AtomicReference<HttpURLConnection?>? = null,
    ): UploadOutcome {
        val t0 = System.currentTimeMillis()
        val cleanBase = request.baseUrl.trim().trimEnd('/')
        if (cleanBase.isEmpty() || request.bucket.isBlank()) {
            return UploadOutcome(status = "invalid_request", skipped = 1)
        }
        val gameKey = request.exeSha256.lowercase()
        if (!SHA256_REGEX.matches(gameKey)) return UploadOutcome(status = "invalid_game_hash", skipped = 1)
        val cacheDir = File(request.cacheDirPath)
        val circuitFile = circuitStateFile(cacheDir)
        if (isCircuitOpen(circuitFile, nowMs)) {
            AmphoraLog.i("shader-cache-upload: skipped (circuit_open)")
            return UploadOutcome(status = "circuit_open", skipped = 1)
        }
        if (requireUnmetered && context != null && !isUnmeteredNetwork(context)) {
            AmphoraLog.i("shader-cache-upload: skipped (metered network)")
            return UploadOutcome(status = "metered", skipped = 1, retryable = true)
        }

        val allFoz = listRecordedFoz(cacheDir)
        val oversized = allFoz.count { it.length() > MAX_UPLOAD_BYTES }
        val candidates = allFoz.filter { it.length() <= MAX_UPLOAD_BYTES }
        if (candidates.isEmpty()) {
            if (oversized > 0) {
                val maxMb = MAX_UPLOAD_BYTES / (1024 * 1024)
                AmphoraLog.w(
                    "shader-cache-upload: skipped $oversized oversized .foz (> $maxMb MiB) for ${gameKey.take(12)}",
                )
                return UploadOutcome(status = "oversized", skipped = oversized)
            }
            AmphoraLog.i("shader-cache-upload: no new pipelines for ${gameKey.take(12)}")
            return UploadOutcome(status = "empty")
        }

        val rootDir = FossilizeReplayer.rootDir(cacheDir).apply { mkdirs() }
        val uploadedFile = File(rootDir, UPLOADED_LOG)
        val alreadyUploaded = loadUploadedHashes(cacheDir)

        val bucket = request.bucket
        val submitUrl = "$cleanBase/v1/foz/$bucket/$gameKey/submit"
        var uploaded = 0
        var duplicates = 0
        var skipped = oversized
        var cancelled = false
        var retryable = false

        for (file in candidates) {
            if (isCancelled()) {
                cancelled = true
                retryable = true
                break
            }
            if (!fileHasFozMagic(file)) {
                skipped++
                continue
            }
            val sha = runCatching { sha256File(file) }.getOrNull()
            if (sha == null || sha in alreadyUploaded) {
                skipped++
                continue
            }

            val code =
                runCatching {
                    httpPostFile(
                        url = submitUrl,
                        file = file,
                        headers =
                        mapOf(
                            "X-Content-Sha256" to sha,
                            "X-Amphora-Exe" to request.exeName,
                            "X-Amphora-Runtime" to request.runtimeName,
                            "X-Amphora-Gpu" to Build.MODEL,
                        ),
                        isCancelled = isCancelled,
                        activeConnection = activeConnection,
                    )
                }.getOrElse { e ->
                    if (isCancelled()) {
                        cancelled = true
                        retryable = true
                        AmphoraLog.i("shader-cache-sync: upload cancelled (${e.message})")
                        -2
                    } else {
                        AmphoraLog.w("shader-cache-sync: upload failed (${e.message})")
                        -1
                    }
                }

            if (cancelled) break

            when (code) {
                202 -> {
                    resetCircuit(circuitFile)
                    uploaded++
                    alreadyUploaded += sha
                    appendLineQuietly(uploadedFile, sha)
                    AmphoraLog.i("shader-cache-sync: uploaded delta $bucket/${gameKey.take(12)} (${file.length()}B)")
                }
                200 -> {
                    resetCircuit(circuitFile)
                    duplicates++
                    alreadyUploaded += sha
                    appendLineQuietly(uploadedFile, sha)
                }
                503 -> {
                    tripCircuit(circuitFile, nowMs, explicitShutdown = true)
                    skipped++
                    break
                }
                else -> {
                    if (code >= 500 || code < 0) {
                        tripCircuit(circuitFile, nowMs, explicitShutdown = false)
                        retryable = true
                        skipped++
                        break
                    }
                    skipped++
                }
            }
        }
        val ms = System.currentTimeMillis() - t0
        val shortKey = gameKey.take(12)
        val status =
            when {
                cancelled -> "cancelled"
                retryable -> "retry"
                else -> "done"
            }
        AmphoraLog.i(
            "shader-cache-upload: $bucket/$shortKey status=$status " +
                "uploaded=$uploaded dup=$duplicates skipped=$skipped ${ms}ms",
        )
        return UploadOutcome(
            status = status,
            uploaded = uploaded,
            duplicates = duplicates,
            skipped = skipped,
            durationMs = ms,
            retryable = retryable,
        )
    }

    private fun listRecordedFoz(cacheDir: File): List<File> = FossilizeReplayer.recordDir(cacheDir)
        .listFiles()
        .orEmpty()
        .filter { it.isFile && it.name.endsWith(".foz") && it.length() >= MIN_FOZ_BYTES }
        .sortedBy { it.name }

    private fun loadUploadedHashes(cacheDir: File): MutableSet<String> {
        val uploadedFile = File(FossilizeReplayer.rootDir(cacheDir), UPLOADED_LOG)
        val hashes =
            if (uploadedFile.isFile) {
                runCatching { uploadedFile.readLines().map { it.trim() }.filter { it.isNotEmpty() }.toMutableSet() }
                    .getOrElse { mutableSetOf() }
            } else {
                mutableSetOf()
            }
        readTrimmed(File(FossilizeReplayer.poolDir(cacheDir), CLOUD_SHA))?.let { hashes += it }
        return hashes
    }

    private fun fileHasFozMagic(file: File): Boolean {
        val head = ByteArray(FOZ_MAGIC.size + 4)
        val headRead = runCatching { file.inputStream().use { it.read(head) } }.getOrDefault(0)
        return hasFozMagic(head, headRead)
    }

    private fun majorVersion(version: String): String? = MAJOR_VERSION_REGEX.find(version)?.groupValues?.get(1)

    /** Shared across all games (`<cacheRoot>/shader_cloud_circuit.txt`) so one outage silences all launches. */
    private fun circuitStateFile(cacheDir: File): File {
        val parent = cacheDir.parentFile
        val root = if (parent != null && parent.name == "games" &&
            parent.parentFile != null
        ) {
            parent.parentFile!!
        } else {
            cacheDir
        }
        return File(root, CIRCUIT_FILE)
    }

    private fun isCircuitOpen(file: File, nowMs: Long): Boolean {
        val parts = readTrimmed(file)?.split(':') ?: return false
        val openUntil = parts.getOrNull(1)?.toLongOrNull() ?: return false
        return nowMs < openUntil
    }

    private fun tripCircuit(file: File, nowMs: Long, explicitShutdown: Boolean) {
        val prevFailures = readTrimmed(file)?.substringBefore(':')?.toIntOrNull() ?: 0
        val failures = prevFailures + 1
        val backoff =
            if (explicitShutdown) {
                DISABLED_503_BACKOFF_MS
            } else {
                ERROR_BACKOFF_MS[(failures - 1).coerceIn(0, ERROR_BACKOFF_MS.lastIndex)]
            }
        writeTextQuietly(file, "$failures:${nowMs + backoff}")
    }

    private fun resetCircuit(file: File) {
        if (file.isFile) runCatching { file.delete() }
    }

    private fun isUnmeteredNetwork(context: Context): Boolean = runCatching {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return false
        !cm.isActiveNetworkMetered
    }.getOrDefault(false)

    private fun httpGetText(url: String, readTimeoutMs: Int): Pair<Int, String?> {
        val conn =
            (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = readTimeoutMs
                setRequestProperty("User-Agent", "Amphora-SDK/1")
            }
        return try {
            val code = conn.responseCode
            val body =
                if (code in 200..299) {
                    conn.inputStream.bufferedReader().use { it.readText() }
                } else {
                    null
                }
            code to body
        } finally {
            conn.disconnect()
        }
    }

    private fun httpDownloadFoz(url: String, target: File, expectedSha256: String): Long {
        val conn =
            (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = TRANSFER_READ_TIMEOUT_MS
                setRequestProperty("User-Agent", "Amphora-SDK/1")
            }
        return try {
            if (conn.responseCode != 200) return -1L
            val md = MessageDigest.getInstance("SHA-256")
            val buf = ByteArray(32 * 1024)
            var total = 0L
            var checkedMagic = false
            conn.inputStream.use { input ->
                target.outputStream().buffered().use { out ->
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        if (!checkedMagic) {
                            if (!hasFozMagic(buf, n)) return -1L
                            checkedMagic = true
                        }
                        total += n
                        if (total > MAX_DOWNLOAD_BYTES) return -1L
                        md.update(buf, 0, n)
                        out.write(buf, 0, n)
                    }
                }
            }
            if (!checkedMagic || total < MIN_FOZ_BYTES) return -1L
            val actualSha = md.digest().joinToString("") { "%02x".format(it) }
            if (actualSha != expectedSha256) return -1L
            total
        } finally {
            conn.disconnect()
        }
    }

    private fun httpPostFile(
        url: String,
        file: File,
        headers: Map<String, String>,
        isCancelled: () -> Boolean = { false },
        activeConnection: AtomicReference<HttpURLConnection?>? = null,
    ): Int {
        val expectedLength = file.length()
        val conn =
            (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = TRANSFER_READ_TIMEOUT_MS
                setFixedLengthStreamingMode(expectedLength)
                setRequestProperty("Content-Type", "application/octet-stream")
                setRequestProperty("User-Agent", "Amphora-SDK/1")
                headers.forEach { (k, v) -> setRequestProperty(k, v) }
            }
        activeConnection?.set(conn)
        return try {
            val buf = ByteArray(32 * 1024)
            var remaining = expectedLength
            file.inputStream().use { input ->
                conn.outputStream.use { out ->
                    while (remaining > 0L) {
                        if (isCancelled()) throw InterruptedIOException("upload cancelled")
                        val toRead = minOf(buf.size.toLong(), remaining).toInt()
                        val n = input.read(buf, 0, toRead)
                        if (n <= 0) throw InterruptedIOException("file truncated during upload")
                        out.write(buf, 0, n)
                        remaining -= n
                    }
                }
            }
            if (isCancelled()) throw InterruptedIOException("upload cancelled")
            conn.responseCode
        } finally {
            activeConnection?.compareAndSet(conn, null)
            conn.disconnect()
        }
    }

    private fun sha256File(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(32 * 1024)
        file.inputStream().use { input ->
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    private fun readTrimmed(file: File): String? =
        if (file.isFile) runCatching { file.readText().trim() }.getOrNull()?.takeIf { it.isNotEmpty() } else null

    private fun readLong(file: File): Long? = readTrimmed(file)?.toLongOrNull()

    private fun writeTextQuietly(file: File, text: String) {
        runCatching {
            file.parentFile?.mkdirs()
            file.writeText(text)
        }
    }

    private fun appendLineQuietly(file: File, line: String) {
        runCatching {
            file.parentFile?.mkdirs()
            file.appendText("$line\n")
        }
    }
}
