package app.amphora.files

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test

class AddGameTitleTest {
    @Test
    fun `strips build and architecture suffixes`() {
        assertEquals("Veloren", suggestGameTitle(File("/storage/emulated/0/Games/veloren-voxygen.exe")))
        assertEquals("Hades", suggestGameTitle(File("/storage/emulated/0/Games/Hades-Win64-Shipping.exe")))
        assertEquals("Computerz", suggestGameTitle(File("/storage/emulated/0/Games/computerz_cn.exe")))
    }

    @Test
    fun `falls back to clean parent folder for generic executable names`() {
        assertEquals("Hollow Knight", suggestGameTitle(File("/storage/emulated/0/Games/Hollow Knight/game.exe")))
        assertEquals("Celeste", suggestGameTitle(File("/storage/emulated/0/Games/Celeste/Start-Win64.exe")))
        assertEquals("Game", suggestGameTitle(File("/storage/emulated/0/Games/game.exe")))
        assertEquals("Main", suggestGameTitle(File("/storage/emulated/0/Games/Bin64/main.exe")))
    }

    @Test
    fun `preserves CJK and already formatted names`() {
        assertEquals("黑神话悟空", suggestGameTitle(File("/storage/emulated/0/Games/黑神话悟空.exe")))
        assertEquals("Hollow Knight", suggestGameTitle(File("/storage/emulated/0/Games/Hollow Knight.exe")))
        assertEquals("FexTest", suggestGameTitle(File("/storage/emulated/0/Games/FexTest.exe")))
    }
}
