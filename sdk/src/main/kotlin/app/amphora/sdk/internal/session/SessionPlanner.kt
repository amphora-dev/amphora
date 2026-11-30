package app.amphora.sdk.internal.session

import android.content.Context
import app.amphora.sdk.R
import app.amphora.sdk.container.PrefixStore
import app.amphora.sdk.engine.Component
import app.amphora.sdk.engine.InstalledRuntime
import app.amphora.sdk.engine.Recipe
import app.amphora.sdk.internal.AmphoraPaths
import app.amphora.sdk.internal.engine.dosPath
import app.amphora.sdk.internal.engine.engineDllOverrides
import app.amphora.sdk.internal.engine.engineEnv
import app.amphora.sdk.internal.io.writeTextAtomically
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
    val dxvkConfigFile: File? = null,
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
    private val screen: () -> ScreenSize,
) {
    suspend fun plan(target: LaunchTarget, runtime: InstalledRuntime, now: Long = System.currentTimeMillis()): Plan {
        val game = (target as? LaunchTarget.Play)?.game
        val resolved = settings.resolve(game)
        val prefixId = game?.prefixId ?: Game.DEFAULT_PREFIX
        val prefixDir = paths.prefix(prefixId)
        val cacheDir = paths.gameCache(game?.id ?: TOOLS_CACHE)
        val dxvkConfFile = File(prefixDir, DXVK_CONFIG_FILE)
        val config =
            EffectiveConfig.build(
                resolved,
                engineEnv(paths, runtime, prefixDir, cacheDir),
                game?.detectedAppId,
                engineDllOverrides(runtime),
                dxvkConfigPath = dosPath(dxvkConfFile),
            )

        val warnings = ArrayList<String>()
        val command: List<String>
        val workingDir: File
        val title: String
        when (target) {
            is LaunchTarget.Play -> {
                val exe = File(target.game.exePath)
                val root = target.game.directory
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
                val relative = relativeDosPath(root, exe)
                command =
                    listOf(
                        if (relative != null) "D:\\$relative" else "Z:${exe.path.replace('/', '\\')}",
                    ) + config.args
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
                logFile = paths.log(id).path,
                recordFile = paths.currentSession.path,
                lockFile = paths.sessionLock.path,
                createdAt = now,
            )
        return Plan(spec, config, warnings, cacheDir, dxvkConfFile.takeIf { config.dxvkConfig.isNotEmpty() })
    }

    /** Writes `<prefix>/amphora-dxvk.conf` when overrides exist, or clears any stale file. */
    fun writeDxvkConfig(plan: Plan) {
        val file = File(plan.spec.prefixDir, DXVK_CONFIG_FILE)
        if (plan.config.dxvkConfig.isNotEmpty()) {
            writeTextAtomically(file, plan.config.dxvkConfText())
        } else if (file.isFile) {
            file.delete()
        }
    }

    private fun relativeDosPath(root: File, exe: File): String? {
        val rootPath = root.toPath().normalize()
        val exePath = exe.toPath().normalize()
        if (!exePath.startsWith(rootPath) || exePath == rootPath) return null
        return rootPath.relativize(exePath).toString().replace('/', '\\')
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
