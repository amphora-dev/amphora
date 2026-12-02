package app.amphora.ui.format

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

class FormatsTest {
    @Test
    fun `bytes use binary units with three significant digits`() {
        assertEquals("0 B", Formats.bytes(0))
        assertEquals("1023 B", Formats.bytes(1023))
        assertEquals("1.00 KiB", Formats.bytes(1024))
        assertEquals("1.50 KiB", Formats.bytes(1536))
        assertEquals("15.0 MiB", Formats.bytes(15L * 1024 * 1024))
        assertEquals("153 MiB", Formats.bytes(160_218_827))
        assertEquals("-2.00 KiB", Formats.bytes(-2048))
        assertEquals("-42 B", Formats.bytes(-42))
        assertTrue(Formats.bytes(Long.MIN_VALUE).startsWith("-"))
        assertEquals("1.00 KiB/s", Formats.rate(1024))
    }

    @Test
    fun `clock shows hours only when needed`() {
        assertEquals("0:42", Formats.clock(42))
        assertEquals("2:55", Formats.clock(175))
        assertEquals("1:04:09", Formats.clock(3849))
        assertEquals("-0:05", Formats.clock(-5))
        assertTrue(Formats.clock(Long.MIN_VALUE).startsWith("-"))
    }

    @Test
    fun `eta is coarse and unknown without a rate`() {
        assertNull(Formats.eta(1000, 0))
        assertNull(Formats.eta(-1, 10))
        assertEquals("< 1 min", Formats.eta(30, 1))
        assertEquals("~10 min", Formats.eta(600, 1))
        assertEquals("~2.0 hr", Formats.eta(7200, 1))
    }

    @Test
    fun `percent floors and clamps`() {
        assertEquals("99%", Formats.percent(0.996f))
        assertEquals("100%", Formats.percent(1.5f))
        assertEquals("0%", Formats.percent(-1f))
    }

    @Test
    fun `ago picks the largest whole unit`() {
        val now = 1_000_000_000_000L
        assertEquals("just now", Formats.ago(now - 30_000, now))
        assertEquals("5m ago", Formats.ago(now - 5 * 60_000, now))
        assertEquals("3h ago", Formats.ago(now - 3 * 3_600_000, now))
        assertEquals("2d ago", Formats.ago(now - 2 * 86_400_000L, now))
        assertEquals("2mo ago", Formats.ago(now - 65 * 86_400_000L, now))
    }

    @Test
    fun `short hashes keep twelve digits`() {
        assertEquals(
            "8ffff4c89360",
            Formats.shortHash("8ffff4c893607e46be608bc072c055112000eb8018fa84cf6bdadc3d4087a6ff"),
        )
        assertEquals("abc", Formats.shortHash("abc"))
    }

    @Test
    fun `ui string resources have full EN and zh-rCN key parity`() {
        val cjk = Regex("[\\u4e00-\\u9fff]")
        val defaultFile = File("src/main/res/values/strings.xml")
        val zhFile = File("src/main/res/values-zh-rCN/strings.xml")
        assertTrue(defaultFile.path, defaultFile.isFile)
        assertTrue(zhFile.path, zhFile.isFile)

        fun parse(file: File): Map<String, String> {
            val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
            val nodes = doc.getElementsByTagName("string")
            return buildMap {
                for (i in 0 until nodes.length) {
                    val el = nodes.item(i) as Element
                    put(el.getAttribute("name"), el.textContent)
                }
            }
        }

        val en = parse(defaultFile)
        val zh = parse(zhFile)
        assertEquals("zh-rCN keys must match EN keys", en.keys, zh.keys)
        en.forEach { (k, v) ->
            assertTrue("EN $k blank", v.isNotBlank())
            assertFalse("EN $k contains CJK: $v", cjk.containsMatchIn(v))
        }
        zh.forEach { (k, v) -> assertTrue("zh-rCN $k blank", v.isNotBlank()) }
    }
}
