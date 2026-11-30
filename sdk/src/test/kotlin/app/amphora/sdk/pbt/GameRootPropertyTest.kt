package app.amphora.sdk.pbt

import app.amphora.sdk.library.Game
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Property-based tests for [Game.inferRoot], verifying ancestor containment, mixed-case binary
 * directory climbing, shared-storage stop barrier, fixed-point idempotence, and Unreal Engine
 * `Engine/` sibling probing (R3.1–R3.5).
 */
class GameRootPropertyTest {
    @get:Rule
    val temp: TemporaryFolder = TemporaryFolder()

    private val folderSeq = AtomicInteger(0)

    @Test
    fun `inferred root is always a strict ancestor directory for depth 2+ absolute Unix paths`() {
        val segmentGen = Gen.weighted(
            40 to mixedCaseGen(BINARY_DIR_NAMES),
            25 to mixedCaseGen(STORAGE_STOP_NAMES),
            35 to Gen.elementOf(GAME_FOLDERS),
        )
        val pathGen = Gen.zip(
            Gen.listOf(segmentGen, 2..7),
            Gen.elementOf(EXE_NAMES),
        )

        PropCheck.forAll(
            name = "R3.1 ancestor containment",
            gen = pathGen,
            iterations = 300,
            shrink = Shrink.pair(Shrink.list(minSize = 2), Shrink.none()),
        ) { (segments, exeName) ->
            val exe = File("/" + segments.joinToString("/") + "/$exeName")
            val root = Game.inferRoot(exe)

            assertNotEquals("Depth >= 2 exe must never climb to filesystem root /", File("/"), root)
            assertTrue(
                "Inferred root '${root.path}' must be a strict ancestor of '${exe.path}'",
                exe.path.startsWith(root.path + "/"),
            )
        }
    }

    @Test
    fun `arbitrary chains of mixed-case binary subdirs climb to the game folder`() {
        val gen = Gen.zip(
            Gen.elementOf(STORAGE_PREFIXES),
            Gen.elementOf(GAME_FOLDERS),
            Gen.listOf(mixedCaseGen(BINARY_DIR_NAMES), 0..5),
            Gen.elementOf(EXE_NAMES),
        ) { prefix, gameFolder, binChain, exeName ->
            BinaryChainCase(prefix, gameFolder, binChain, exeName)
        }

        PropCheck.forAll(
            name = "R3.2 binary subdirectory climbing & root-level exe",
            gen = gen,
            iterations = 300,
            shrink = Shrink { c ->
                Shrink.list<String>().shrink(c.binChain).map { c.copy(binChain = it) }
            },
        ) { c ->
            val expectedRoot = File(c.prefix, c.gameFolder)
            val exe = c.binChain.fold(expectedRoot, ::File).let { File(it, c.exeName) }

            assertEquals(
                "Expected '${exe.path}' to infer '${expectedRoot.path}'",
                expectedRoot,
                Game.inferRoot(exe),
            )
        }
    }

    @Test
    fun `storage-stop barrier never escapes into shared storage directories or filesystem root`() {
        val stopWithPrefixGen = Gen.zip(
            Gen.elementOf("", "/storage/emulated", "/mnt/user", "/data/media"),
            mixedCaseGen(STORAGE_STOP_NAMES),
            Gen.listOf(mixedCaseGen(BINARY_DIR_NAMES), 1..5),
            Gen.elementOf(EXE_NAMES),
        ) { prefix, stopDir, binChain, exeName ->
            StorageBarrierCase(prefix, stopDir, binChain, exeName)
        }

        PropCheck.forAll(
            name = "R3.3 shared-storage containment barrier",
            gen = stopWithPrefixGen,
            iterations = 300,
            shrink = Shrink { c ->
                Shrink.list<String>(minSize = 1).shrink(c.binChain).map { c.copy(binChain = it) }
            },
        ) { c ->
            val stopFile = if (c.prefix.isEmpty()) File("/${c.stopDir}") else File("${c.prefix}/${c.stopDir}")
            val expectedRoot = File(stopFile, c.binChain.first())
            val exe = c.binChain.fold(stopFile, ::File).let { File(it, c.exeName) }

            val inferred = Game.inferRoot(exe)
            assertEquals(
                "inferRoot must stop at '${expectedRoot.path}' and never climb into '${stopFile.path}'",
                expectedRoot,
                inferred,
            )
            assertNotEquals(stopFile, inferred)
            assertNotEquals(File("/"), inferred)
        }

        // Filesystem root barrier: /bin/x64/game.exe must stop at /bin, never /.
        PropCheck.forAll(
            name = "R3.3 filesystem root containment barrier",
            gen = Gen.zip(Gen.listOf(mixedCaseGen(BINARY_DIR_NAMES), 1..5), Gen.elementOf(EXE_NAMES)),
            iterations = 150,
            shrink = Shrink.pair(Shrink.list(minSize = 1), Shrink.none()),
        ) { (binChain, exeName) ->
            val exe = File("/" + binChain.joinToString("/") + "/$exeName")
            val expected = File("/${binChain.first()}")
            assertEquals(expected, Game.inferRoot(exe))
        }
    }

    @Test
    fun `inferRoot is idempotent on inferred roots`() {
        val segmentGen = Gen.weighted(
            40 to mixedCaseGen(BINARY_DIR_NAMES),
            20 to mixedCaseGen(STORAGE_STOP_NAMES),
            40 to Gen.elementOf(GAME_FOLDERS),
        )
        val pathGen = Gen.zip(
            Gen.listOf(segmentGen, 1..6),
            Gen.elementOf(EXE_NAMES),
        )

        PropCheck.forAll(
            name = "R3.4 fixed-point idempotence",
            gen = pathGen,
            iterations = 300,
            shrink = Shrink.pair(Shrink.list(minSize = 1), Shrink.none()),
        ) { (segments, exeName) ->
            val exe = File("/" + segments.joinToString("/") + "/$exeName")
            val first = Game.inferRoot(exe)
            val second = Game.inferRoot(File(first, "game.exe"))

            assertEquals("inferRoot must be idempotent for '${exe.path}' -> '${first.path}'", first, second)
        }
    }

    @Test
    fun `Unreal Engine Binaries layout climbs to root iff sibling Engine directory exists and root is safe`() {
        val archChainGen = Gen.listOf(
            mixedCaseGen(listOf("Win64", "Win32", "x64", "Shipping", "Release")),
            0..2,
        )
        val gen = Gen.zip(
            Gen.elementOf(GAME_FOLDERS),
            Gen.elementOf("ShooterGame", "LyraGame", "Sandbox", "MyProject", "Client"),
            mixedCaseGen(listOf("Binaries")),
            Gen.zip(archChainGen, mixedCaseGen(listOf("Engine")), Gen.elementOf(EngineState.entries)),
        ) { rootName, projectName, binariesName, (archChain, engineName, engineState) ->
            UnrealCase(rootName, projectName, binariesName, archChain, engineName, engineState)
        }

        PropCheck.forAll(
            name = "R3.5 Unreal Engine sibling Engine/ probe",
            gen = gen,
            iterations = 250,
        ) { c ->
            val caseDir = File(temp.root, "ue_${folderSeq.incrementAndGet()}")
            val gameRoot = File(caseDir, c.rootName)
            val projectDir = File(gameRoot, c.projectName)
            val binDir = c.archChain.fold(File(projectDir, c.binariesName), ::File)
            binDir.mkdirs()
            val exe = File(binDir, "Game-Win64-Shipping.exe")

            when (c.engineState) {
                EngineState.Directory -> File(gameRoot, c.engineName).mkdirs()
                EngineState.RegularFile -> File(gameRoot, c.engineName).writeText("not a directory")
                EngineState.Absent -> Unit
            }

            val expected = if (c.engineState == EngineState.Directory) gameRoot else projectDir
            val inferred = Game.inferRoot(exe)
            assertEquals("Unreal case $c", expected, inferred)
            assertEquals(
                "Unreal inferred root must be a fixed point",
                inferred,
                Game.inferRoot(File(inferred, "g.exe")),
            )

            caseDir.deleteRecursively()
        }
    }

    @Test
    fun `Unreal Engine sibling probe still respects storage-stop barrier and requires Binaries dir`() {
        val gen = Gen.zip(
            mixedCaseGen(STORAGE_STOP_NAMES),
            Gen.elementOf("MyUnrealProject", "DemoGame", "TitleX"),
            mixedCaseGen(listOf("Binaries")),
            mixedCaseGen(listOf("Engine")),
        ) { stopName, projectName, binariesName, engineName ->
            listOf(stopName, projectName, binariesName, engineName)
        }

        PropCheck.forAll(
            name = "R3.3+R3.5 Unreal Engine probe respects storage stop & non-Binaries dirs",
            gen = gen,
            iterations = 250,
        ) { (stopName, projectName, binariesName, engineName) ->
            val caseDir = File(temp.root, "ue_guard_${folderSeq.incrementAndGet()}")
            // 1. Storage-stop parent with Engine/ sibling must NOT be climbed into.
            val stopRoot = File(caseDir, stopName)
            File(stopRoot, engineName).mkdirs()
            val stopProject = File(stopRoot, projectName)
            val stopBin = File(stopProject, "$binariesName/Win64").apply { mkdirs() }
            val stopExe = File(stopBin, "Game.exe")
            assertEquals(
                "Storage stop '$stopName' must block Unreal Engine climb even when Engine/ exists",
                stopProject,
                Game.inferRoot(stopExe),
            )

            // 2. Ordinary bin/x64 (not Binaries/) with Engine/ sibling must NOT climb past project.
            val normalRoot = File(caseDir, "NormalRoot")
            File(normalRoot, engineName).mkdirs()
            val normalProject = File(normalRoot, projectName)
            val normalBin = File(normalProject, "bin/x64").apply { mkdirs() }
            val normalExe = File(normalBin, "Game.exe")
            assertEquals(
                "Non-Binaries layout must not trigger Unreal Engine climb",
                normalProject,
                Game.inferRoot(normalExe),
            )

            caseDir.deleteRecursively()
        }
    }

    private enum class EngineState {
        Directory,
        RegularFile,
        Absent,
    }

    private data class BinaryChainCase(
        val prefix: String,
        val gameFolder: String,
        val binChain: List<String>,
        val exeName: String,
    )

    private data class StorageBarrierCase(
        val prefix: String,
        val stopDir: String,
        val binChain: List<String>,
        val exeName: String,
    )

    private data class UnrealCase(
        val rootName: String,
        val projectName: String,
        val binariesName: String,
        val archChain: List<String>,
        val engineName: String,
        val engineState: EngineState,
    )

    private fun mixedCaseGen(words: List<String>): Gen<String> = Gen.elementOf(words).flatMap { word ->
        Gen { random ->
            buildString(word.length) {
                for (ch in word) {
                    append(if (random.nextBoolean()) ch.uppercaseChar() else ch.lowercaseChar())
                }
            }
        }
    }

    private companion object {
        val BINARY_DIR_NAMES: List<String> = listOf(
            "bin", "bin32", "bin64", "binaries",
            "x64", "x86", "x86_64", "amd64", "i386",
            "win32", "win64", "win_x64", "win_x86", "windows", "win",
            "shipping", "release", "retail", "pc", "system", "system64",
        )

        val STORAGE_STOP_NAMES: List<String> = listOf(
            "0",
            "sdcard",
            "emulated",
            "storage",
            "download",
            "downloads",
            "games",
            "documents",
        )

        val STORAGE_PREFIXES: List<String> = listOf(
            "/storage/emulated/0/Download",
            "/storage/emulated/0/Games",
            "/sdcard/Games",
            "/sdcard/Downloads",
            "/data/local/tmp",
        )

        val GAME_FOLDERS: List<String> = listOf(
            "CyberGame",
            "Hollow Knight",
            "GravityMark",
            "MyApp-2026",
            "Outer Wilds",
            "Celeste",
            "Project_Zero",
            "SpaceGame.v2",
        )

        val EXE_NAMES: List<String> = listOf(
            "game.exe",
            "Launch.EXE",
            "CyberGame-Win64-Shipping.exe",
            "client_x64.exe",
            "Start.exe",
        )
    }
}
