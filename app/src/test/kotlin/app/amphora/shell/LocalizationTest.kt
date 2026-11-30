package app.amphora.shell

import app.amphora.sdk.AmphoraLocale
import app.amphora.sdk.AppLanguage
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

class LocalizationTest {
    @Test
    fun `languageForTag maps tags cleanly`() {
        assertEquals(AppLanguage.System, AmphoraLocale.languageForTag(""))
        assertEquals(AppLanguage.System, AmphoraLocale.languageForTag("   "))
        assertEquals(AppLanguage.English, AmphoraLocale.languageForTag("en"))
        assertEquals(AppLanguage.English, AmphoraLocale.languageForTag("en-US"))
        assertEquals(AppLanguage.English, AmphoraLocale.languageForTag("fr-FR"))
        assertEquals(AppLanguage.SimplifiedChinese, AmphoraLocale.languageForTag("zh"))
        assertEquals(AppLanguage.SimplifiedChinese, AmphoraLocale.languageForTag("zh-CN"))
        assertEquals(AppLanguage.SimplifiedChinese, AmphoraLocale.languageForTag("zh-Hans-CN"))
    }

    @Test
    fun `app string and plurals resources have full EN and zh-rCN key parity`() {
        val cjk = Regex("[\\u4e00-\\u9fff]")
        val defaultFile = File("src/main/res/values/strings.xml")
        val zhFile = File("src/main/res/values-zh-rCN/strings.xml")
        assertTrue(defaultFile.path, defaultFile.isFile)
        assertTrue(zhFile.path, zhFile.isFile)

        val enStrings = parseStrings(defaultFile)
        val zhStrings = parseStrings(zhFile)
        val translatableEnStrings = enStrings.filterValues { it.translatable }.keys
        assertEquals("zh-rCN <string> keys must match translatable EN keys", translatableEnStrings, zhStrings.keys)

        val placeholders = Regex("%(?:\\d+\\$)?[-#+ 0,(]*\\d*(?:\\.\\d+)?[a-zA-Z%]")

        for ((k, v) in enStrings) {
            assertTrue("EN string $k blank", v.text.isNotBlank())
            if (v.translatable) assertFalse("EN string $k contains CJK: ${v.text}", cjk.containsMatchIn(v.text))
        }
        for ((k, v) in zhStrings) {
            assertTrue("zh-rCN string $k blank", v.text.isNotBlank())
            val enSpec = enStrings.getValue(k)
            assertEquals(
                "Format placeholders mismatch for $k",
                placeholders.findAll(enSpec.text).map { it.value }.sorted().toList(),
                placeholders.findAll(v.text).map { it.value }.sorted().toList(),
            )
        }

        val enPlurals = parsePlurals(defaultFile)
        val zhPlurals = parsePlurals(zhFile)
        assertEquals("zh-rCN <plurals> keys must match EN keys", enPlurals.keys, zhPlurals.keys)
        for ((k, items) in enPlurals) {
            assertTrue("EN plurals $k empty", items.isNotEmpty())
            items.forEach { assertFalse("EN plurals $k contains CJK: $it", cjk.containsMatchIn(it)) }
        }
        for ((k, items) in zhPlurals) {
            assertTrue("zh-rCN plurals $k empty", items.isNotEmpty())
        }
    }

    @Test
    fun `sdk and ui string resources enforce module prefixes and placeholder parity`() {
        val placeholders = Regex("%(?:\\d+\\$)?[-#+ 0,(]*\\d*(?:\\.\\d+)?[a-zA-Z%]")
        val modules =
            listOf(
                Triple("../sdk", "amphora_", "sdk"),
                Triple("../ui", "amphora_ui_", "ui"),
            )
        for ((dir, prefix, label) in modules) {
            val enFile = File("$dir/src/main/res/values/strings.xml")
            val zhFile = File("$dir/src/main/res/values-zh-rCN/strings.xml")
            assertTrue("$label EN strings.xml missing", enFile.isFile)
            assertTrue("$label zh-rCN strings.xml missing", zhFile.isFile)
            val enStrings = parseStrings(enFile)
            val zhStrings = parseStrings(zhFile)
            assertEquals("$label key parity", enStrings.filterValues { it.translatable }.keys, zhStrings.keys)
            for ((k, v) in enStrings) {
                assertTrue("$label string '$k' must start with '$prefix'", k.startsWith(prefix))
                if (v.translatable) {
                    val zh = zhStrings.getValue(k)
                    assertEquals(
                        "$label format placeholders mismatch for $k",
                        placeholders.findAll(v.text).map { it.value }.sorted().toList(),
                        placeholders.findAll(zh.text).map { it.value }.sorted().toList(),
                    )
                }
            }
            val enPlurals = parsePlurals(enFile)
            val zhPlurals = parsePlurals(zhFile)
            assertEquals("$label plurals key parity", enPlurals.keys, zhPlurals.keys)
            for (k in enPlurals.keys) {
                assertTrue("$label plurals '$k' must start with '$prefix'", k.startsWith(prefix))
            }
        }
    }

    private data class XmlString(val text: String, val translatable: Boolean)

    private fun parseStrings(file: File): Map<String, XmlString> {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
        val nodes = doc.getElementsByTagName("string")
        return buildMap {
            for (i in 0 until nodes.length) {
                val el = nodes.item(i) as Element
                put(el.getAttribute("name"), XmlString(el.textContent, el.getAttribute("translatable") != "false"))
            }
        }
    }

    private fun parsePlurals(file: File): Map<String, List<String>> {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
        val nodes = doc.getElementsByTagName("plurals")
        return buildMap {
            for (i in 0 until nodes.length) {
                val el = nodes.item(i) as Element
                val items = el.getElementsByTagName("item")
                val values = (0 until items.length).map { items.item(it).textContent }
                put(el.getAttribute("name"), values)
            }
        }
    }
}
