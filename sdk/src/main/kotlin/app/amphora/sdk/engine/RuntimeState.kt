package app.amphora.sdk.engine

import android.content.Context
import androidx.annotation.StringRes
import app.amphora.sdk.R
import java.io.File

/** Where the runtime is in its life: missing, being installed, ready, or broken. */
public sealed interface RuntimeState {
    /** Looking at what is on disk. */
    public data object Checking : RuntimeState

    /**
     * Not installed. [sideloaded] is true when a matching archive was found in
     * the app's external files directory and will be used instead of a download;
     * [downloaded] is what an interrupted download already has on disk.
     */
    public data class Missing(val artifact: RuntimeArtifact, val sideloaded: Boolean, val downloaded: Long) :
        RuntimeState

    public data class Working(
        val artifact: RuntimeArtifact,
        val phase: InstallPhase,
        /** Progress within the phase, in the phase's unit (bytes). */
        val done: Long,
        val total: Long,
        /** Smoothed throughput of the phase, bytes per second; 0 when unknown. */
        val bytesPerSecond: Long,
    ) : RuntimeState {
        val fraction: Float get() = if (total > 0) (done.toDouble() / total).toFloat().coerceIn(0f, 1f) else 0f
    }

    public data class Ready(val runtime: InstalledRuntime) : RuntimeState

    public data class Failed(val artifact: RuntimeArtifact, val error: RuntimeError) : RuntimeState
}

public enum class InstallPhase(public val label: String, @get:StringRes public val labelRes: Int) {
    Downloading("Downloading", R.string.amphora_phase_downloading),
    Verifying("Verifying", R.string.amphora_phase_verifying),
    Extracting("Extracting", R.string.amphora_phase_extracting),
    Finalizing("Finalizing", R.string.amphora_phase_finalizing),
}

/** A runtime on disk whose manifest matched the recipe. */
public data class InstalledRuntime(val manifest: RuntimeManifest, val dir: File) {
    val loader: File get() = File(dir, manifest.loader)
    val server: File get() = File(dir, manifest.server)
    val libraryPath: List<File> get() = manifest.libraryPath.map { File(dir, it) }

    /** Directory with ntdll.so, win32u.so and wineandroid.so. */
    val unixLibDir: File get() = loader.parentFile!!
}

/** Why an install failed, typed so the UI can say something specific. */
public sealed interface RuntimeError {
    public val message: String

    public fun message(context: Context): String = message

    /** Connection problems; retrying resumes the download. */
    public data class Network(override val message: String) : RuntimeError

    /** The archive is not the one the recipe pins. It is deleted. */
    public data class Integrity(val expected: String, val actual: String) : RuntimeError {
        override val message: String
            get() = "Checksum mismatch: expected ${expected.take(12)}…, got ${actual.take(12)}…"

        override fun message(context: Context): String =
            context.getString(R.string.amphora_err_runtime_integrity, expected.take(12), actual.take(12))
    }

    public data class Storage(val needed: Long, val available: Long) : RuntimeError {
        override val message: String get() = "Insufficient storage space"

        override fun message(context: Context): String = context.getString(R.string.amphora_err_runtime_storage)
    }

    /** The archive or its manifest is malformed or does not match the recipe. */
    public data class Corrupt(override val message: String) : RuntimeError

    public data class Io(override val message: String) : RuntimeError
}
