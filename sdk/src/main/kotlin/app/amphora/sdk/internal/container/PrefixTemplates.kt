package app.amphora.sdk.internal.container

import android.content.Context
import app.amphora.sdk.R
import app.amphora.sdk.engine.InstalledRuntime
import app.amphora.sdk.engine.Recipe
import app.amphora.sdk.internal.AmphoraJson
import app.amphora.sdk.internal.AmphoraLog
import app.amphora.sdk.internal.AmphoraPaths
import app.amphora.sdk.internal.io.deleteTree
import app.amphora.sdk.internal.io.linkTo
import app.amphora.sdk.internal.io.measureTree
import app.amphora.sdk.internal.io.readTextOrNull
import app.amphora.sdk.internal.io.sameContent
import app.amphora.sdk.internal.io.writeTextAtomically
import app.amphora.sdk.internal.sdkString
import java.io.File
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException

/** `templates/<recipe>/template.json`: which runtime the template was built from, and what it holds. */
@Serializable
internal data class TemplateRecord(
    val format: Int,
    val recipe: String,
    val runtime: String,
    /** [runtimeStamp] of the runtime it links into. */
    val stamp: Long,
    val builtAt: Long,
    val buildMillis: Long,
    val files: Int,
    val links: Int,
    val bytes: Long,
) {
    companion object {
        const val FORMAT = 2
    }
}

/**
 * Identifies one installation of a runtime: the modification time of
 * `wine.inf`, which is also what Wine compares with a prefix's
 * `.update-timestamp` to decide whether to run wineboot again. Installing the
 * same runtime anew changes it, and prefixes made before are rebuilt.
 */
internal fun runtimeStamp(runtime: InstalledRuntime): Long =
    File(runtime.dir, "share/wine/wine.inf").lastModified() / 1000

/**
 * The template every prefix is made from (12 §3.3): a prefix Wine initialized
 * once, in which each file that is byte-for-byte a runtime file has been
 * replaced by a link to that file, and Wine's Direct3D DLLs by links to the
 * runtime's DXVK and vkd3d-proton ([linkDirect3d]). What stays real is the
 * registry and a few small generated files.
 *
 * It is built on the device, once per installed runtime: only the target can
 * run the target's wineboot.
 *
 * ```
 * templates/<recipe>/
 * ├── template.json     [TemplateRecord], written last: its presence means "complete"
 * ├── wineboot.log
 * └── tree/             the thinned prefix
 * ```
 */
internal class PrefixTemplates(
    private val paths: AmphoraPaths,
    private val recipe: Recipe,
    private val initializer: PrefixInitializer,
    /** Bytes that can still be written to the volume holding a directory. */
    private val freeSpace: (File) -> Long,
    private val context: Context? = null,
) {
    val dir: File get() = paths.template(recipe.id)
    val tree: File get() = File(dir, TREE)

    /** The template on disk, if it is complete and belongs to this recipe (and to [runtime], when given). */
    fun current(runtime: InstalledRuntime? = null): TemplateRecord? {
        val text = File(dir, RECORD).readTextOrNull() ?: return null
        val record =
            try {
                AmphoraJson.decodeFromString(TemplateRecord.serializer(), text)
            } catch (_: SerializationException) {
                return null
            } catch (_: IllegalArgumentException) {
                return null
            }
        if (record.format != TemplateRecord.FORMAT || record.recipe != recipe.id) return null
        if (runtime != null && (record.runtime != runtime.manifest.name || record.stamp != runtimeStamp(runtime))) {
            return null
        }
        return record.takeIf { File(tree, "system.reg").isFile }
    }

    /** The template for [runtime], building it first when there is none; [onBuild] is called before a build. */
    suspend fun ensure(runtime: InstalledRuntime, onBuild: () -> Unit = {}): TemplateRecord {
        current(runtime)?.let { return it }
        onBuild()
        return build(runtime)
    }

    private suspend fun build(runtime: InstalledRuntime): TemplateRecord {
        val started = System.currentTimeMillis()
        // Other recipes' templates link into runtimes that are gone; unfinished builds are of no use either.
        paths.templates.listFiles()?.forEach { deleteTree(it) }
        // Wine copies every system file into the new prefix before we can link them back.
        val needed = runtime.manifest.bytes
        val available = freeSpace(paths.templates.apply { mkdirs() })
        if (available < needed) {
            val needMiB = needed shr 20
            val availMiB = available shr 20
            throw IOException(
                context.sdkString(
                    R.string.amphora_err_template_space,
                    "Failed to initialize Windows environment: insufficient storage " +
                        "(needs ~$needMiB MiB temporary space, $availMiB MiB available)",
                    needMiB,
                    availMiB,
                ),
            )
        }

        // A name of its own, so a wineboot orphaned by an earlier attempt cannot write into this one.
        val staging = File(paths.templates, "$STAGING${recipe.id}-${System.nanoTime()}")
        val stagingTree = File(staging, TREE)
        if (!stagingTree.mkdirs()) throw IOException("cannot create $stagingTree")
        val log = File(staging, LOG)
        try {
            // Link runtime TTF/TTC fonts before wineboot so wine.inf's relative
            // `Fonts` entries resolve in C:\windows\Fonts (required by DirectWrite)
            // and Wine does not record them under `External Fonts`.
            val linkedFonts = linkFonts(stagingTree, runtime)
            initializer.initialize(stagingTree, runtime, log)
            deleteTree(File(stagingTree, SERVER_DIR))
            val linked =
                linkedFonts + linkIdenticalFiles(stagingTree, runtime.dir) + linkDirect3d(stagingTree, runtime, context)
            val size = measureTree(stagingTree)
            val record =
                TemplateRecord(
                    format = TemplateRecord.FORMAT,
                    recipe = recipe.id,
                    runtime = runtime.manifest.name,
                    stamp = runtimeStamp(runtime),
                    builtAt = started,
                    buildMillis = System.currentTimeMillis() - started,
                    files = size.files,
                    links = size.links,
                    bytes = size.bytes,
                )
            writeTextAtomically(File(staging, RECORD), AmphoraJson.encodeToString(TemplateRecord.serializer(), record))
            if (!staging.renameTo(dir)) throw IOException("cannot move the template into place")
            AmphoraLog.i(
                "template ${recipe.id}: $linked files linked to ${runtime.manifest.name}, " +
                    "${size.files} kept (${size.bytes} bytes), ${record.buildMillis} ms",
            )
            return record
        } catch (e: Throwable) {
            // Keep Wine's output: it is the only account of why the build failed.
            runCatching { if (log.isFile) log.copyTo(File(paths.templates, FAILED_LOG), overwrite = true) }
            runCatching { deleteTree(staging) }
            if (e is IOException) {
                val detail = e.message ?: e.javaClass.simpleName
                throw IOException(
                    context.sdkString(
                        R.string.amphora_err_template_failed,
                        "Failed to initialize Windows environment: $detail",
                        detail,
                    ),
                    e,
                )
            }
            throw e
        }
    }

    internal companion object {
        const val TREE = "tree"
        const val RECORD = "template.json"
        const val LOG = "wineboot.log"
        const val FAILED_LOG = "wineboot-failed.log"
        const val STAGING = ".building-"

        /** The wineserver's socket directory; it belongs to a running server, not to the prefix. */
        const val SERVER_DIR = ".wineserver"
    }
}

/**
 * Replaces every file under [tree] that is identical to a file under [store]
 * by a link to it, and returns how many were replaced. Files directly in
 * [tree] (the registry, `.update-timestamp`) stay: Wine rewrites them whole.
 * Among store files with the same content, one with the same name is
 * preferred, so `system32/kernel32.dll` links to the runtime's `kernel32.dll`.
 */
internal suspend fun linkIdenticalFiles(tree: File, store: File): Int {
    val context = currentCoroutineContext()
    val bySize = HashMap<Long, MutableList<File>>()
    walkFiles(store.toPath()) { file, attrs ->
        if (attrs.isRegularFile && attrs.size() > 0) bySize.getOrPut(attrs.size()) { ArrayList() }.add(file.toFile())
    }
    val root = tree.toPath()
    val candidates = ArrayList<File>()
    walkFiles(root) { file, attrs ->
        if (attrs.isRegularFile && attrs.size() > 0 && file.parent != root) candidates.add(file.toFile())
    }
    var linked = 0
    for (file in candidates) {
        context.ensureActive()
        val same =
            bySize[file.length()]
                ?.sortedByDescending { it.name.equals(file.name, ignoreCase = true) }
                ?.firstOrNull { sameContent(file, it) }
                ?: continue
        linkTo(file, same)
        linked++
    }
    return linked
}

/**
 * Puts the runtime's DXVK, vkd3d-proton, and Mesa WGL (Zink) DLLs into the
 * prefix at [tree], in `system32` (ARM64EC for x86_64 programs) and `syswow64`
 * (32-bit). Here they are links like every other system file. Wine's own
 * stay reachable: a DLL override of `builtin` loads them from the runtime
 * whatever is in the prefix. Returns how many were linked.
 */
internal fun linkDirect3d(tree: File, runtime: InstalledRuntime, context: Context? = null): Int {
    val bundles = buildList {
        runtime.manifest.dxvk?.let { add(it.dir to it.dlls) }
        runtime.manifest.vkd3d?.let { add(it.dir to it.dlls) }
        runtime.manifest.mesa?.wgl?.let { add(it.dir to it.dlls) }
    }
    var linked = 0
    for ((baseDir, dlls) in bundles) {
        for ((arch, system) in D3D_DIRS) {
            // A prefix has no syswow64 when the runtime has no 32-bit side.
            val dir = File(tree, "drive_c/windows/$system").takeIf { it.isDirectory } ?: continue
            for (name in dlls) {
                val rel = "$baseDir/$arch/$name.dll"
                val source = File(runtime.dir, rel)
                if (!source.isFile) {
                    throw IOException(
                        context.sdkString(
                            R.string.amphora_err_runtime_missing_dll,
                            "Missing $rel in runtime",
                            rel,
                        ),
                    )
                }
                linkTo(File(dir, "$name.dll"), source)
                linked++
            }
        }
    }
    return linked
}

/**
 * Links the runtime's scalable fonts (`*.ttf`, `*.ttc`) from `share/wine/fonts`
 * and `share/fonts` into `drive_c/windows/Fonts`. Bitmap `.fon` files stay in
 * `share/wine/fonts` where Wine loads them per codepage. Must run before
 * `wineboot` so `wine.inf`'s relative font entries resolve in `C:\windows\Fonts`
 * and do not get recorded as `External Fonts`.
 */
internal fun linkFonts(tree: File, runtime: InstalledRuntime): Int {
    val destDir = File(tree, "drive_c/windows/Fonts")
    if (!destDir.isDirectory && !destDir.mkdirs()) throw IOException("cannot create $destDir")
    var linked = 0
    for (rel in FONT_DIRS) {
        val dir = File(runtime.dir, rel).takeIf { it.isDirectory } ?: continue
        val files =
            dir.listFiles { f ->
                f.isFile && (f.name.endsWith(".ttf", ignoreCase = true) || f.name.endsWith(".ttc", ignoreCase = true))
            }?.sortedBy { it.name }.orEmpty()
        for (source in files) {
            linkTo(File(destDir, source.name), source)
            linked++
        }
    }
    return linked
}

/** Where a runtime's PE directory goes in a prefix. */
private val D3D_DIRS = listOf("aarch64-windows" to "system32", "i386-windows" to "syswow64")

/** Runtime directories holding TTF/TTC fonts to link into `C:\windows\Fonts`. */
private val FONT_DIRS = listOf("share/wine/fonts", "share/fonts")

/** Visits everything that is not a directory under [root], without following links. */
private fun walkFiles(root: Path, visit: (Path, BasicFileAttributes) -> Unit) {
    Files.walkFileTree(
        root,
        object : SimpleFileVisitor<Path>() {
            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                visit(file, attrs)
                return FileVisitResult.CONTINUE
            }
        },
    )
}
