package app.amphora.sdk.library

import java.io.File
import kotlinx.serialization.Serializable

/**
 * A Windows program the user added. [id] is assigned once and keys per-game
 * settings and statistics, so they survive the exe being updated; [exeSha256]
 * is the identity used to match our per-game fixes (13 §2).
 */
@Serializable
public data class Game(
    val id: String,
    val title: String,
    /** Absolute Unix path of the executable. */
    val exePath: String,
    val exeSha256: String,
    val exeSize: Long,
    val arch: PeArch,
    /** From steam_appid.txt next to the exe. */
    val detectedAppId: Long? = null,
    val addedAt: Long,
    val lastPlayedAt: Long? = null,
    val playSeconds: Long = 0,
    /**
     * Prefix the game runs in: its own, named after [id], when added. Separate
     * from [id] so games can share one (12 §3.3).
     */
    val prefixId: String = DEFAULT_PREFIX,
    /**
     * Explicit game root directory mounted as drive `D:`. Null means infer from
     * [exePath] by climbing standard binary subdirectories (e.g. `bin/x64/`,
     * `Binaries/Win64/`).
     */
    val rootPath: String? = null,
) {
    val exeName: String get() = File(exePath).name

    /** Directory containing the executable itself; used as the process working directory. */
    val exeDirectory: File get() = File(exePath).parentFile ?: File("/")

    /** Game root directory mounted as drive `D:` so `../data` paths resolve inside `D:`. */
    val directory: File get() = rootPath?.let(::File) ?: inferRoot(File(exePath))

    public companion object {
        /** The prefix built-in tools run in. */
        public const val DEFAULT_PREFIX: String = "default"

        private val binaryDirNames =
            setOf(
                "bin", "bin32", "bin64", "binaries",
                "x64", "x86", "x86_64", "amd64", "i386",
                "win32", "win64", "win_x64", "win_x86", "windows", "win",
                "shipping", "release", "retail", "pc", "system", "system64",
            )

        /** Never climb into a shared storage root when inferring a game's `D:` root. */
        private val storageStopNames =
            setOf("0", "sdcard", "emulated", "storage", "download", "downloads", "games", "documents")

        /**
         * Infers the game root for [exe]: climbs standard binary subdirectories
         * (`bin/`, `bin/x64/`, `Binaries/Win64/`) and, for Unreal Engine layouts
         * (`<Root>/<Project>/Binaries/Win64/`), climbs one more level when a
         * sibling `Engine/` directory exists.
         */
        public fun inferRoot(exe: File): File {
            var dir = exe.parentFile ?: return File("/")
            var climbedBinaries = false
            while (true) {
                val name = dir.name.lowercase()
                if (name !in binaryDirNames) break
                val parent = dir.parentFile ?: break
                if (!canClimbTo(parent)) break
                if (name == "binaries") climbedBinaries = true
                dir = parent
            }
            if (climbedBinaries) {
                val parent = dir.parentFile
                if (parent != null && canClimbTo(parent) && hasEngineSibling(parent)) {
                    dir = parent
                }
            }
            return dir
        }

        private fun canClimbTo(dir: File): Boolean = dir.parentFile != null && dir.name.lowercase() !in storageStopNames

        private fun hasEngineSibling(dir: File): Boolean =
            dir.listFiles()?.any { it.isDirectory && it.name.equals("engine", ignoreCase = true) } == true
    }
}

/** Machine type from the PE header. */
@Serializable
public enum class PeArch(
    public val label: String,
    /** Runs without x86 translation. */
    public val native: Boolean,
) {
    X86("x86", false),
    X64("x64", false),
    Arm64("ARM64", true),
    Arm64ec("ARM64EC", true),
    Unknown("?", false),
}

/**
 * Programs that ship with Wine, runnable before any game is added: the
 * quickest way to see the runtime work and to poke at a prefix.
 */
public enum class BuiltinTool(
    public val title: String,
    public val detail: String,
    /** Command line given to explorer /desktop. */
    public val command: List<String>,
) {
    Console("命令提示符", "cmd，在 Wine 控制台里", listOf("wineconsole.exe")),
    Notepad("记事本", "最简单的 GDI 窗口", listOf("notepad.exe")),
    Explorer("文件管理器", "浏览前缀和盘符", listOf("winefile.exe")),
    Regedit("注册表编辑器", "查看和修改前缀注册表", listOf("regedit.exe")),
    Winecfg("Wine 设置", "winecfg", listOf("winecfg.exe")),
    TaskManager("任务管理器", "看进程和 CPU", listOf("taskmgr.exe")),
    Control("控制面板", "游戏控制器等", listOf("control.exe")),
    Minesweeper("扫雷", "winemine，试试鼠标", listOf("winemine.exe")),
}
