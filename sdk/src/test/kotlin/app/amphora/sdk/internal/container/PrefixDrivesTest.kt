package app.amphora.sdk.internal.container

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PrefixDrivesTest {
    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun `assign maps primary to D and sorted deduplicated removable volumes to E and F`() {
        val primary = temp.newFolder("storage", "emulated", "0")
        val usb = temp.newFolder("storage", "FFFF-9999")
        val sd = temp.newFolder("storage", "1234-ABCD")

        val mounts = PrefixDrives.assign(primary, listOf(usb, primary, sd, sd))

        assertEquals(
            listOf(
                DriveMount('d', primary.canonicalFile),
                DriveMount('e', sd.canonicalFile),
                DriveMount('f', usb.canonicalFile),
            ),
            mounts,
        )
    }

    @Test
    fun `assign reserves D when primary is absent`() {
        val sd = temp.newFolder("storage", "1234-ABCD")
        val mounts = PrefixDrives.assign(null, listOf(sd))
        assertEquals(listOf(DriveMount('e', sd.canonicalFile)), mounts)
    }

    @Test
    fun `toDosPath resolves primary, SD card, symlinked sdcard alias, missing files, and Z fallback`() {
        val primary = temp.newFolder("storage", "emulated", "0")
        val sd = temp.newFolder("storage", "1234-ABCD")
        val sdcardLink = File(temp.root, "sdcard")
        Files.createSymbolicLink(sdcardLink.toPath(), primary.toPath())
        val mounts = PrefixDrives.assign(primary, listOf(sd))

        val stkExe = File(primary, "Download/SuperTuxKart/stk-code/build-x86_64/bin/supertuxkart.exe").apply {
            parentFile!!.mkdirs()
            writeText("MZ")
        }
        assertEquals(
            """D:\Download\SuperTuxKart\stk-code\build-x86_64\bin\supertuxkart.exe""",
            PrefixDrives.toDosPath(stkExe, mounts),
        )
        assertEquals(
            """D:\Download\SuperTuxKart\stk-code\build-x86_64\bin\supertuxkart.exe""",
            PrefixDrives.toDosPath(
                File(sdcardLink, "Download/SuperTuxKart/stk-code/build-x86_64/bin/supertuxkart.exe"),
                mounts,
            ),
        )

        val sdGame = File(sd, "Games/Factorio/bin/x64/factorio.exe").apply {
            parentFile!!.mkdirs()
            writeText("MZ")
        }
        assertEquals(
            """E:\Games\Factorio\bin\x64\factorio.exe""",
            PrefixDrives.toDosPath(sdGame, mounts),
        )

        val missingOnPrimary = File(sdcardLink, "Download/Gone.exe")
        assertEquals("""D:\Download\Gone.exe""", PrefixDrives.toDosPath(missingOnPrimary, mounts))

        val internal = File(temp.newFolder("internal"), "tool.exe").apply { writeText("MZ") }
        assertEquals("Z:" + internal.absolutePath.replace('/', '\\'), PrefixDrives.toDosPath(internal, mounts))
    }
}
