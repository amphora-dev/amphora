package app.amphora.sdk.internal.session

import app.amphora.sdk.internal.AmphoraJson
import app.amphora.sdk.internal.AmphoraLog
import app.amphora.sdk.internal.io.readTextOrNull
import app.amphora.sdk.internal.io.writeTextAtomically
import java.io.File
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.channels.FileLock
import java.nio.channels.OverlappingFileLockException
import java.nio.file.NoSuchFileException
import java.nio.file.StandardOpenOption
import kotlinx.serialization.SerializationException

/**
 * `sessions/current.json`. Only the `:wine` process writes it; only the app
 * process deletes it, after the session process is gone. Writes are atomic,
 * so a reader never sees half a record.
 */
internal class SessionRecords(private val file: File) {
    fun read(): SessionRecord? {
        val text = file.readTextOrNull() ?: return null
        return try {
            AmphoraJson.decodeFromString(SessionRecord.serializer(), text)
        } catch (e: SerializationException) {
            AmphoraLog.w("unreadable session record, discarding", e)
            file.delete()
            null
        } catch (e: IllegalArgumentException) {
            AmphoraLog.w("unreadable session record, discarding", e)
            file.delete()
            null
        }
    }

    fun write(record: SessionRecord) {
        try {
            writeTextAtomically(file, AmphoraJson.encodeToString(SessionRecord.serializer(), record))
        } catch (e: IOException) {
            AmphoraLog.w("could not write session record", e)
        }
    }

    fun delete() {
        file.delete()
    }
}

/**
 * Cross-process liveness for the `:wine` session process.
 *
 * Non-debuggable (release) Android processes are non-dumpable under `hidepid=2`,
 * so the app process cannot inspect `/proc/<pid>/cmdline` of `:wine`. Instead,
 * `:wine` acquires an exclusive lock on a dedicated file before writing
 * `sessions/current.json` and keeps the channel open until process exit (even
 * `SIGKILL` releases the kernel lock). The app process probes with non-blocking
 * `tryLock()`.
 */
internal class SessionLock(private val file: File) {
    // Keep both channel and lock referenced for the process lifetime: closing any
    // fd on the same inode in the holding process releases POSIX fcntl locks.
    // @Volatile + isHeld read prevent R8 from eliminating write-only fields in release builds.
    @Volatile
    private var channel: FileChannel? = null

    @Volatile
    private var held: FileLock? = null

    val isHeld: Boolean
        get() = held?.isValid == true && channel?.isOpen == true

    /** Called in `:wine` before the first `current.json` write. Blocks until acquired. */
    fun hold() {
        file.parentFile?.mkdirs()
        val ch = FileChannel.open(file.toPath(), StandardOpenOption.CREATE, StandardOpenOption.WRITE)
        try {
            val lock = ch.lock()
            channel = ch
            held = lock
        } catch (e: Throwable) {
            runCatching { ch.close() }
            throw e
        }
    }

    /** Releases the lock and closes the channel when the session fails or exits. */
    @Synchronized
    fun close() {
        runCatching { held?.release() }
        held = null
        runCatching { channel?.close() }
        channel = null
    }

    /** Called in the app process (`:wine` never constructs the SDK): true while another process holds the lock. */
    @Synchronized
    fun heldByOther(): Boolean {
        if (!file.exists()) return false
        return try {
            FileChannel.open(file.toPath(), StandardOpenOption.WRITE).use { ch ->
                val lock = ch.tryLock() ?: return true
                lock.release()
                false
            }
        } catch (_: OverlappingFileLockException) {
            true
        } catch (_: NoSuchFileException) {
            false
        } catch (e: IOException) {
            AmphoraLog.w("could not probe session lock, assuming alive", e)
            true
        }
    }
}
