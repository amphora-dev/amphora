package app.amphora.sdk.internal.container

import android.content.Context
import android.os.Environment
import android.os.storage.StorageManager
import java.io.File
import java.io.IOException
import java.nio.file.Path

/** A Wine drive letter (`d`..`y`, lowercase) mapped to a host storage directory. */
internal data class DriveMount(val letter: Char, val target: File) {
    init {
        require(letter in FIRST_LETTER..LAST_LETTER) { "drive letter out of range: $letter" }
    }

    val upperLetter: Char get() = letter.uppercaseChar()

    companion object {
        const val FIRST_LETTER: Char = 'd'
        const val LAST_LETTER: Char = 'y'
    }
}

/**
 * Maps Android storage volumes to stable Wine drive letters (`D:` for primary
 * shared storage, `E:`/`F:`/... for mounted removable volumes such as microSD
 * cards and USB drives). Both games and built-in tools share the same mounts
 * so relative paths (`../../data`, `../Engine`) never hit a `D:\` ceiling and
 * Windows file dialogs see internal storage and SD cards directly.
 */
internal object PrefixDrives {
    /** Discovers currently mounted storage volumes on Android; returns empty when [context] is null. */
    fun discover(context: Context?): List<DriveMount> {
        if (context == null) return emptyList()
        var primary: File? = null
        val secondary = ArrayList<File>()
        val manager = runCatching { context.getSystemService(StorageManager::class.java) }.getOrNull()
        val volumes = runCatching { manager?.storageVolumes }.getOrNull().orEmpty()
        for (volume in volumes) {
            val state = volume.state
            if (state != Environment.MEDIA_MOUNTED && state != Environment.MEDIA_MOUNTED_READ_ONLY) continue
            val dir = volume.directory?.takeIf { it.isDirectory } ?: continue
            if (volume.isPrimary) {
                primary = dir
            } else {
                secondary += dir
            }
        }
        if (primary == null) {
            val fallback = runCatching { Environment.getExternalStorageDirectory() }.getOrNull()
            if (fallback != null && fallback.isDirectory) primary = fallback
        }
        return assign(primary, secondary)
    }

    /**
     * Assigns `D:` to [primary] (if present) and `E:`, `F:`, ... to deduplicated
     * [secondary] directories sorted deterministically by canonical path.
     */
    fun assign(primary: File?, secondary: List<File> = emptyList()): List<DriveMount> {
        val mounts = ArrayList<DriveMount>()
        val seen = HashSet<String>()
        var next = DriveMount.FIRST_LETTER

        fun add(dir: File, letter: Char) {
            val canon = canonicalFile(dir)
            if (seen.add(canon.path)) mounts += DriveMount(letter, canon)
        }

        if (primary != null) {
            add(primary, next)
            next++
        } else {
            // Reserve D: for primary shared storage even if only removable volumes are supplied.
            next = DriveMount.FIRST_LETTER + 1
        }

        val sortedSecondary =
            secondary
                .map(::canonicalFile)
                .distinctBy { it.path }
                .sortedBy { it.path }
        for (dir in sortedSecondary) {
            if (next > DriveMount.LAST_LETTER) break
            if (seen.add(dir.path)) {
                mounts += DriveMount(next, dir)
                next++
            }
        }
        return mounts
    }

    /**
     * Converts [file] into a Windows path using the longest matching drive in
     * [mounts] (`D:\...`, `E:\...`), falling back to `Z:\...` when outside all
     * mounted storage volumes.
     */
    fun toDosPath(file: File, mounts: List<DriveMount>): String {
        val filePath = canonicalPathForLookup(file)
        var bestMount: DriveMount? = null
        var bestMountPath: Path? = null
        for (mount in mounts) {
            val mountPath = canonicalFile(mount.target).toPath().normalize()
            if (filePath.startsWith(mountPath) && filePath != mountPath) {
                if (bestMountPath == null || mountPath.nameCount > bestMountPath.nameCount) {
                    bestMount = mount
                    bestMountPath = mountPath
                }
            }
        }
        if (bestMount != null && bestMountPath != null) {
            val relative = bestMountPath.relativize(filePath).toString().replace('/', '\\')
            return "${bestMount.upperLetter}:\\$relative"
        }
        return "Z:${file.absolutePath.replace('/', '\\')}"
    }

    private fun canonicalFile(file: File): File = try {
        file.canonicalFile
    } catch (_: IOException) {
        file.absoluteFile
    }

    /**
     * Canonicalizes existing parent directories even when [file] itself is
     * missing, so `/sdcard/Missing.exe` still resolves through `/storage/emulated/0`.
     */
    private fun canonicalPathForLookup(file: File): Path {
        if (file.exists()) return canonicalFile(file).toPath().normalize()
        val tail = ArrayDeque<String>()
        var current: File? = file.absoluteFile
        while (current != null && !current.exists()) {
            tail.addFirst(current.name)
            current = current.parentFile
        }
        var base = (current?.let(::canonicalFile) ?: File("/")).toPath().normalize()
        for (segment in tail) base = base.resolve(segment)
        return base.normalize()
    }
}
