package app.amphora.sdk.internal.session

import android.content.Context
import app.amphora.sdk.R
import app.amphora.sdk.container.PrefixStore
import app.amphora.sdk.engine.Component
import app.amphora.sdk.engine.InstalledRuntime
import app.amphora.sdk.engine.Recipe
import app.amphora.sdk.internal.AmphoraPaths
import app.amphora.sdk.internal.container.DriveMount
import app.amphora.sdk.internal.container.PrefixDrives
import app.amphora.sdk.internal.engine.engineDllOverrides
import app.amphora.sdk.internal.engine.engineEnv
import app.amphora.sdk.internal.sdkString
import app.amphora.sdk.library.Game
import app.amphora.sdk.session.LaunchTarget
import app.amphora.sdk.settings.EffectiveConfig
import app.amphora.sdk.settings.Resolution
import app.amphora.sdk.settings.SettingsRepository
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** A launch, worked out: the spec for the session process and what it will use. */
internal data class Plan(
    val spec: SessionSpec,
    val config: EffectiveConfig,
    val warnings: List<String>,
    val cacheDir: File,
    val drives: List<DriveMount> = emptyList(),
)

/** The display a session goes full screen on, in pixels, either orientation. */
internal data class ScreenSize(val width: Int, val height: Int)

/** Turns a launch target into a [SessionSpec] using the settings, the runtime and the prefix. */
internal class SessionPlanner(
    private val paths: AmphoraPaths,
    private val recipe: Recipe,
    private val prefixes: PrefixStore,
    private val settings: SettingsRepository,
    private val context: Context? = null,
    private val drives: () -> List<DriveMount> = { PrefixDrives.discover(context) },
    private val screen: () -> ScreenSize,
) {
    suspend fun plan(target: LaunchTarget, runtime: InstalledRuntime, now: Long = System.currentTimeMillis()): Plan {
        val game = (target as? LaunchTarget.Play)?.game
        val resolved = settings.resolve(game)
        val prefixId = game?.prefixId ?: Game.DEFAULT_PREFIX
        val prefixDir = paths.prefix(prefixId)
        val cacheDir = paths.gameCache(game?.id ?: TOOLS_CACHE)
        val mounts = drives()
        val config =
            EffectiveConfig.build(
                resolved,
                engineEnv(paths, runtime, prefixDir, cacheDir, recordShaders = game != null),
                game?.detectedAppId,
                engineDllOverrides(runtime),
            )

        val warnings = ArrayList<String>()
        val command: List<String>
        val workingDir: File
        val title: String
        when (target) {
            is LaunchTarget.Play -> {
                val exe = File(target.game.exePath)
                if (!exe.isFile) {
                    warnings += context.sdkString(
                        R.string.amphora_warn_missing_exe,
                        "File not found: ${exe.path} (moved, or missing storage permission)",
                        exe.path,
                    )
                }
                if (!target.game.arch.native && Component.Fex !in recipe.components) {
                    warnings += context.sdkString(
                        R.string.amphora_warn_needs_fex,
                        "${target.game.arch.label} binaries require FEX (${Component.Fex.milestone}), not included in this recipe",
                        target.game.arch.label,
                        Component.Fex.milestone,
                    )
                }
                command = listOf(PrefixDrives.toDosPath(exe, mounts)) + config.args
                workingDir = target.game.exeDirectory
                title = target.game.title
            }
            is LaunchTarget.Tool -> {
                command = target.tool.command
                workingDir = paths.home
                title = context.sdkString(target.tool.titleRes, target.tool.title)
            }
        }
        val id = sessionId(now, title)
        val display = screen()
        val desktop = Resolution.resolve(config.resolution, config.customResolution, display.width, display.height)
        val spec =
            SessionSpec(
                id = id,
                title = title,
                gameId = game?.id,
                runtimeName = runtime.manifest.name,
                loader = runtime.loader.path,
                server = runtime.server.path,
                unixLibDir = runtime.unixLibDir.path,
                prefixDir = prefixDir.path,
                workingDir = workingDir.path,
                command = command,
                env = config.envMap(),
                desktopWidth = desktop.width,
                desktopHeight = desktop.height,
                scale = config.scale,
                dpi = config.dpi,
                frameRate = config.frameRate,
                hud = config.hud,
                touchMode = config.touchMode,
                iconPath = game?.let { paths.cover(it.id).takeIf { f -> f.isFile && f.length() > 0L }?.path },
                exePath = game?.exePath,
                logFile = paths.log(id).path,
                recordFile = paths.currentSession.path,
                lockFile = paths.sessionLock.path,
                createdAt = now,
            )
        return Plan(spec, config, warnings, cacheDir, mounts)
    }

    /** Removes any stale `<prefix>/amphora-dxvk.conf` left by older builds; DXVK overrides now use `DXVK_CONFIG`. */
    fun cleanStaleDxvkConfig(plan: Plan) {
        val file = File(plan.spec.prefixDir, DXVK_CONFIG_FILE)
        if (file.isFile) {
            file.delete()
        }
    }

    /**
     * Prepares the per-game cache layout: creates `fex-emu/` (migrating any legacy DiskCache out
     * of `userdata/<prefix>/steamuser/AppData/Local/fex-emu`) and removes legacy multi-file
     * `mesa_shader_cache/` now replaced by `mesa_shader_cache_db/`.
     */
    fun prepareCacheDir(plan: Plan, prefixId: String) {
        plan.cacheDir.mkdirs()
        val fexCacheDir = File(plan.cacheDir, "fex-emu").apply { mkdirs() }
        val legacyFexRoot = File(paths.userdata(prefixId), "steamuser/AppData/Local/fex-emu")
        val legacyDiskCache = File(legacyFexRoot, "DiskCache")
        if (legacyDiskCache.isDirectory) {
            legacyDiskCache.listFiles().orEmpty().forEach { child ->
                val target = File(fexCacheDir, child.name)
                if (!target.exists()) child.renameTo(target)
            }
            legacyFexRoot.deleteRecursively()
        }
        val legacyMesaDir = File(plan.cacheDir, "mesa_shader_cache")
        if (legacyMesaDir.isDirectory) {
            legacyMesaDir.deleteRecursively()
        }
        if (plan.spec.gameId != null) {
            FossilizeReplayer.ensureDirs(plan.cacheDir)
        }
    }

    private fun sessionId(now: Long, title: String): String {
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(Date(now))
        val slug = title.lowercase(Locale.ROOT).replace(Regex("[^a-z0-9]+"), "-").trim('-').take(24).trimEnd('-')
        return if (slug.isEmpty()) stamp else "$stamp-$slug"
    }

    internal companion object {
        const val TOOLS_CACHE = "tools"
        const val DXVK_CONFIG_FILE = "amphora-dxvk.conf"
    }
}
