package app.amphora.sdk.library

import android.content.Context
import app.amphora.sdk.R
import app.amphora.sdk.internal.AmphoraJson
import app.amphora.sdk.internal.AmphoraLog
import app.amphora.sdk.internal.AmphoraPaths
import app.amphora.sdk.internal.io.sha256
import app.amphora.sdk.internal.io.writeAtomically
import app.amphora.sdk.internal.io.writeTextAtomically
import app.amphora.sdk.internal.sdkString
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException

public sealed interface AddResult {
    public data class Added(val game: Game) : AddResult

    public data class AlreadyAdded(val game: Game) : AddResult

    public data class Rejected(val reason: String) : AddResult
}

@Serializable
internal data class LibraryFile(val format: Int = 1, val games: List<Game> = emptyList())

/** The games the user added, persisted in `library.json`. */
public class GameLibrary internal constructor(
    private val paths: AmphoraPaths,
    private val io: CoroutineContext,
    scope: CoroutineScope,
    private val sessionBusy: suspend () -> Boolean = { false },
    private val context: Context? = null,
    /** Called with the removed game and the games that remain. */
    private val onRemoved: suspend (Game, List<Game>) -> Unit,
) {
    private val mutex = Mutex()
    private val _games = MutableStateFlow<List<Game>?>(null)
    private val noIconCache = ConcurrentHashMap.newKeySet<String>()

    /** Null until loaded; then sorted by last played, then title. */
    public val games: StateFlow<List<Game>?> = _games.asStateFlow()

    init {
        scope.launch { load() }
    }

    public fun find(id: String): Game? = _games.value?.firstOrNull { it.id == id }

    /** Expected cache location for [game]'s extracted cover icon. */
    public fun iconFile(game: Game): File = paths.cover(game.id)

    /**
     * Returns the cached PNG icon for [game], extracting it lazily from the PE
     * executable's `.rsrc` section when not cached yet, or null if unavailable.
     */
    public suspend fun ensureIcon(game: Game): File? = withContext(io) {
        val target = paths.cover(game.id)
        if (target.isFile && target.length() > 0L) return@withContext target
        val missKey = "${game.id}:${game.exeSha256}"
        if (missKey in noIconCache) return@withContext null
        extractIconNow(game, target).also { extracted ->
            if (extracted == null) noIconCache.add(missKey)
        }
    }

    /** The machine type of [exe], or null when it is not a Windows executable. Reads only the header. */
    public suspend fun inspect(exe: File): PeArch? = withContext(io) { PeInfo.arch(exe) }

    /**
     * Adds [exe]: checks it is a PE executable, hashes it, picks a title. A
     * game is its file, however the path to it is spelled: `/sdcard/…` and
     * `/storage/emulated/0/…` are the same game.
     */
    public suspend fun add(exe: File, rootDir: File? = null): AddResult {
        load()
        val path = withContext(io) { canonicalPath(exe) }
        _games.value?.firstOrNull { it.exePath == path }?.let { return AddResult.AlreadyAdded(it) }
        if (!exe.isFile) {
            return AddResult.Rejected(
                context.sdkString(R.string.amphora_err_file_unreadable, "File not found or unreadable"),
            )
        }
        val resolvedRoot =
            rootDir?.let { dir ->
                val canon = withContext(io) { canonicalPath(dir) }
                if (!File(path).toPath().startsWith(File(canon).toPath())) {
                    return AddResult.Rejected(
                        context.sdkString(
                            R.string.amphora_err_root_mismatch,
                            "Game root directory does not contain this executable",
                        ),
                    )
                }
                canon
            }
        val arch =
            withContext(io) { PeInfo.arch(exe) }
                ?: return AddResult.Rejected(
                    context.sdkString(R.string.amphora_err_not_windows_exe, "Not a valid Windows executable"),
                )
        return try {
            val game =
                withContext(io) {
                    val id = UUID.randomUUID().toString().replace("-", "").take(12)
                    val root = resolvedRoot?.let(::File) ?: Game.inferRoot(File(path))
                    Game(
                        id = id,
                        title = suggestTitle(exe),
                        exePath = path,
                        exeSha256 = sha256(exe),
                        exeSize = exe.length(),
                        arch = arch,
                        detectedAppId = detectAppId(File(path).parentFile, root),
                        addedAt = System.currentTimeMillis(),
                        // A prefix of its own (12 §3.3): thin prefixes make that cheap.
                        prefixId = id,
                        rootPath = resolvedRoot,
                    )
                }
            withContext(io) { extractIconNow(game, paths.cover(game.id)) }
            var existing: Game? = null
            mutate { current ->
                val dup = current.firstOrNull { it.exePath == path }
                if (dup != null) {
                    existing = dup
                    current
                } else {
                    current + game
                }
            }
            existing?.let {
                paths.cover(game.id).delete()
                return AddResult.AlreadyAdded(it)
            }
            AddResult.Added(game)
        } catch (e: IOException) {
            AmphoraLog.e("could not add $path", e)
            val detail = e.message ?: e.javaClass.simpleName
            AddResult.Rejected(context.sdkString(R.string.amphora_err_io, "I/O error: $detail", detail))
        }
    }

    /** Returns why it failed, or null. A blank title is ignored. */
    public suspend fun rename(id: String, title: String): String? {
        val clean = title.trim()
        if (clean.isEmpty()) return null
        return guarded("rename $id") {
            mutate { games ->
                games.map {
                    if (it.id ==
                        id
                    ) {
                        it.copy(title = clean)
                    } else {
                        it
                    }
                }
            }
        }
    }

    /**
     * Removes the entry with its settings, its prefix and `C:\users` (unless
     * another game shares the prefix); the game's own files are not touched.
     * Returns why it failed, or null.
     */
    public suspend fun remove(id: String): String? {
        load()
        val game = find(id) ?: return null
        if (sessionBusy()) {
            return context.sdkString(
                R.string.amphora_err_library_busy_remove,
                "Cannot remove game while a session is running",
            )
        }
        return guarded("remove $id") {
            mutate { games -> games.filterNot { it.id == id } }
            withContext(io) {
                runCatching { paths.cover(game.id).delete() }
                noIconCache.removeIf { it.startsWith("${game.id}:") }
            }
            onRemoved(game, _games.value.orEmpty())
        }
    }

    /**
     * Re-reads steam_appid.txt and the exe's hash, e.g. after the game
     * updated. Returns why it failed, or null.
     */
    public suspend fun refresh(id: String): String? {
        load()
        val game = find(id) ?: return null
        val exe = File(game.exePath)
        if (!exe.isFile) {
            return context.sdkString(R.string.amphora_err_file_not_found, "File not found: ${exe.path}", exe.path)
        }
        return guarded("refresh $id") {
            val hash = withContext(io) { sha256(exe) }
            val appId = withContext(io) { detectAppId(exe.parentFile, game.directory) }
            val size = withContext(io) { exe.length() }
            val updated = game.copy(exeSha256 = hash, exeSize = size, detectedAppId = appId)
            withContext(io) {
                noIconCache.removeIf { it.startsWith("${game.id}:") }
                extractIconNow(updated, paths.cover(game.id))
            }
            mutate { games ->
                games.map { if (it.id == id) updated else it }
            }
        }
    }

    private fun extractIconNow(game: Game, target: File): File? = try {
        val icon = PeInfo.extractBestIcon(File(game.exePath)) ?: return null
        writeAtomically(target, icon.toPngBytes())
        target
    } catch (e: IOException) {
        AmphoraLog.w("could not cache icon for ${game.id}", e)
        null
    }

    private fun canonicalPath(file: File): String = try {
        file.canonicalPath
    } catch (e: IOException) {
        file.absolutePath
    }

    private suspend fun guarded(what: String, block: suspend () -> Unit): String? = try {
        block()
        null
    } catch (e: IOException) {
        AmphoraLog.e("library: $what failed", e)
        e.message ?: e.javaClass.simpleName
    } catch (e: IllegalStateException) {
        AmphoraLog.e("library: $what failed", e)
        e.message ?: e.javaClass.simpleName
    }

    /** Best effort: losing a play-time entry must not stop a session from being finalized. */
    internal suspend fun recordPlay(id: String, startedAt: Long, seconds: Long) {
        guarded("record play $id") {
            mutate { games ->
                games.map {
                    if (it.id ==
                        id
                    ) {
                        it.copy(lastPlayedAt = startedAt, playSeconds = it.playSeconds + seconds)
                    } else {
                        it
                    }
                }
            }
        }
    }

    private suspend fun load() {
        if (_games.value != null) return
        mutex.withLock {
            if (_games.value != null) return
            _games.value = sort(withContext(io) { read() })
        }
    }

    private fun read(): List<Game> {
        val file = paths.library
        if (!file.isFile) return emptyList()
        return try {
            AmphoraJson.decodeFromString(LibraryFile.serializer(), file.readText()).games
        } catch (e: SerializationException) {
            AmphoraLog.e("library.json is unreadable; keeping it aside", e)
            file.renameTo(File(file.parentFile, "library.json.corrupt-${System.currentTimeMillis()}"))
            emptyList()
        } catch (e: IllegalArgumentException) {
            AmphoraLog.e("library.json is unreadable; keeping it aside", e)
            file.renameTo(File(file.parentFile, "library.json.corrupt-${System.currentTimeMillis()}"))
            emptyList()
        }
    }

    private suspend fun mutate(transform: (List<Game>) -> List<Game>) {
        load()
        mutex.withLock {
            val next = sort(transform(_games.value.orEmpty()))
            val json = AmphoraJson.encodeToString(LibraryFile.serializer(), LibraryFile(games = next))
            withContext(io) { writeTextAtomically(paths.library, json) }
            _games.value = next
        }
    }

    private fun sort(games: List<Game>): List<Game> =
        games.sortedWith(compareByDescending<Game> { it.lastPlayedAt ?: 0L }.thenBy { it.title.lowercase() })

    internal companion object {
        private val platformSuffix = Regex("[-_.]?(win64|win32|shipping|x64|x86)")
        private val genericNames =
            setOf(
                "game", "launcher", "start", "play", "main", "run", "client", "app",
                "setup", "shipping", "win64", "win32", "bin", "x64", "x86",
            )

        /** The exe name, unless it is generic ("Game.exe"); then the nearest meaningful folder name. */
        fun suggestTitle(exe: File): String {
            val stem = exe.nameWithoutExtension
            // A stem made only of platform tags ("Win64", "x64-Shipping") strips to nothing: generic too.
            val core = stem.lowercase().replace(platformSuffix, "")
            if (core.isNotEmpty() && core !in genericNames) return stem
            var dir = exe.parentFile
            while (dir != null && dir.name.lowercase() in genericNames) dir = dir.parentFile
            return dir?.name?.takeIf { it.isNotBlank() } ?: stem
        }

        fun detectAppId(dir: File?, rootDir: File? = null): Long? {
            var current = dir ?: return null
            val stop = rootDir?.toPath()?.normalize()
            while (true) {
                val file = File(current, "steam_appid.txt")
                if (file.isFile && file.length() <= 64) {
                    file.readText().trim().toLongOrNull()?.takeIf { it > 0 }?.let { return it }
                }
                if (stop == null || current.toPath().normalize() == stop) return null
                val parent = current.parentFile ?: return null
                if (!parent.toPath().normalize().startsWith(stop)) return null
                current = parent
            }
        }
    }
}
