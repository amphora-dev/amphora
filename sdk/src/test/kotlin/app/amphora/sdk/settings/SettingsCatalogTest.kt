package app.amphora.sdk.settings

import app.amphora.sdk.engine.Component
import app.amphora.sdk.engine.InstallPhase
import app.amphora.sdk.internal.window.ScaleMode
import app.amphora.sdk.library.BuiltinTool
import app.amphora.sdk.session.LaunchStep
import app.amphora.sdk.session.SessionPhase
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

class SettingsCatalogTest {
    private val all = SettingsCatalog.all

    @Test
    fun `ids are unique and lookups find the same spec`() {
        assertEquals(all.size, all.map { it.id }.toSet().size)
        for (spec in all) assertSame(spec, SettingsCatalog[spec.id])
        assertNull(SettingsCatalog["no.such.setting"])
    }

    @Test
    fun `every default passes the validation of its own type`() {
        for (spec in all) assertNull("${spec.id} default '${spec.default}'", spec.type.validate(spec.default))
    }

    @Test
    fun `every choice default is an available option`() {
        for (spec in all) {
            val type = spec.type as? SettingType.Choice ?: continue
            val option = type.option(spec.default)
            assertNotNull("${spec.id}: default '${spec.default}' is not an option", option)
            assertTrue("${spec.id}: default '${spec.default}' is not available", option!!.available)
        }
    }

    @Test
    fun `choices have unique, labelled keys`() {
        for (spec in all) {
            val type = spec.type as? SettingType.Choice ?: continue
            val keys = type.options.map { it.key }
            assertEquals("${spec.id}: duplicate option keys $keys", keys.size, keys.toSet().size)
            for (option in type.options) {
                assertTrue("${spec.id}: option without a key", option.key.isNotEmpty())
                assertTrue("${spec.id}: option ${option.key} has no label", option.label.isNotBlank())
            }
        }
    }

    @Test
    fun `visibleWhen names an existing choice and one of its available options`() {
        val conditional = all.filter { it.visibleWhen != null }
        assertTrue(conditional.isNotEmpty())
        for (spec in conditional) {
            val (id, value) = spec.visibleWhen!!
            val parent = SettingsCatalog[id]
            assertNotNull("${spec.id}: visibleWhen names unknown setting $id", parent)
            assertTrue("${spec.id}: refers to itself", parent !== spec)
            assertTrue("${spec.id}: $id is not a choice", parent!!.type is SettingType.Choice)
            assertNull("${spec.id}: '$value' is not a valid value of $id", parent.type.validate(value))
            // Otherwise the field could be set where its parent can never select the value that shows it.
            assertTrue("${spec.id}: global but $id is not", !spec.scope.global || parent.scope.global)
            assertTrue("${spec.id}: per-game but $id is not", !spec.scope.game || parent.scope.game)
        }
    }

    @Test
    fun `the ids the SDK reads exist`() {
        val ids =
            listOf(
                SettingsCatalog.RESOLUTION,
                SettingsCatalog.RESOLUTION_CUSTOM,
                SettingsCatalog.SCALE,
                SettingsCatalog.HUD,
                SettingsCatalog.DPI,
                SettingsCatalog.STEAM_APP_ID,
                SettingsCatalog.WINDOWS_VERSION,
                SettingsCatalog.AUDIO_BUFFER,
                SettingsCatalog.ARGS,
                SettingsCatalog.ENV,
                SettingsCatalog.DLL_OVERRIDES,
                SettingsCatalog.TOUCH_MODE,
                SettingsCatalog.WINE_LOG,
                SettingsCatalog.WINE_LOG_CUSTOM,
            )
        for (id in ids) assertNotNull(id, SettingsCatalog[id])
    }

    @Test
    fun `groups partition the catalog in display order`() {
        val regrouped = SettingGroup.entries.flatMap { SettingsCatalog.group(it) }
        assertEquals(all.map { it.id }.toSet(), regrouped.map { it.id }.toSet())
        assertEquals(all.size, regrouped.size)
        for (group in SettingGroup.entries) {
            assertTrue("$group is empty", SettingsCatalog.group(group).isNotEmpty())
            assertEquals(all.filter { it.group == group }, SettingsCatalog.group(group))
        }
    }

    @Test
    fun `every setting is documented`() {
        for (spec in all) {
            assertTrue("${spec.id}: title", spec.doc.title.isNotBlank())
            assertTrue("${spec.id}: summary", spec.doc.summary.isNotBlank())
            assertTrue("${spec.id}: rationale", spec.doc.rationale.isNotBlank())
            assertTrue("${spec.id}: targets", spec.targets.isNotEmpty() && spec.targets.all { it.isNotBlank() })
            spec.planned?.let { assertTrue("${spec.id}: planned note", it.isNotBlank()) }
        }
    }

    @Test
    fun `scale options are exactly the host scale modes`() {
        val type = SettingsCatalog[SettingsCatalog.SCALE]!!.type as SettingType.Choice
        assertEquals(ScaleMode.entries.map { it.key }.toSet(), type.options.map { it.key }.toSet())
        for (option in type.options) assertEquals(option.key, ScaleMode.of(option.key).key)
    }

    @Test
    fun `fixed resolution options parse as desktop sizes`() {
        val type = SettingsCatalog[SettingsCatalog.RESOLUTION]!!.type as SettingType.Choice
        for (option in type.options) {
            if (option.key == "screen" || option.key == "custom") continue
            val parsed = Resolution.parse(option.key)
            assertNotNull(option.key, parsed)
            assertEquals(option.key, parsed.toString())
        }
        assertNotNull(Resolution.parse(SettingsCatalog[SettingsCatalog.RESOLUTION]!!.default))
    }

    @Test
    fun `dpi options are numbers`() {
        val type = SettingsCatalog[SettingsCatalog.DPI]!!.type as SettingType.Choice
        for (option in type.options) assertNotNull(option.key, option.key.toIntOrNull())
    }

    @Test
    fun `resolving the catalog with nothing stored modifies nothing`() {
        val resolved = SettingsResolver.resolve(all, Component.entries.toSet(), emptyMap(), null)
        for (item in resolved.items) {
            assertFalse(item.spec.id, item.modified)
            assertEquals(item.spec.id, item.spec.default, item.value)
            assertEquals(item.spec.id, emptyList<ValueSource>(), item.invalid)
        }
    }

    @Test
    fun `availability follows the components of the recipe`() {
        val wineOnly = SettingsResolver.resolve(all, setOf(Component.Wine), emptyMap(), null)
        for (item in wineOnly.items) {
            val requires = item.spec.requires
            if (requires != null && requires != Component.Wine) {
                assertEquals(item.spec.id, Availability.NeedsComponent(requires), item.availability)
            }
        }
        val everything = SettingsResolver.resolve(all, Component.entries.toSet(), emptyMap(), null)
        for (item in everything.items) {
            val expected = item.spec.planned?.let { Availability.Planned(it) } ?: Availability.Available
            assertEquals(item.spec.id, expected, item.availability)
        }
    }

    @Test
    fun `every available setting that can be changed produces an effect`() {
        val sampleTextValues =
            mapOf(
                SettingsCatalog.RESOLUTION_CUSTOM to "1000x600",
                SettingsCatalog.STEAM_APP_ID to "440",
                SettingsCatalog.DLL_OVERRIDES to "xinput1_3=b",
                SettingsCatalog.ARGS to "-windowed",
                SettingsCatalog.ENV to "FOO=1",
                SettingsCatalog.WINE_LOG_CUSTOM to "+seh",
                "gl.versionOverride" to "4.6",
                "debug.turnip" to "noconform",
            )
        val components = Component.entries.toSet()

        fun buildWith(global: Map<String, String>, game: Map<String, String>): EffectiveConfig {
            val withLocale = if ("wine.locale" in global) global else global + ("wine.locale" to "en_US")
            val resolved = SettingsResolver.resolve(all, components, withLocale, GameLayer("g1", game, emptyList()))
            return EffectiveConfig.build(resolved, emptyMap(), detectedAppId = null, engineDlls = emptyMap())
        }

        val baseline = buildWith(emptyMap(), emptyMap())
        for (spec in all) {
            if (spec.planned != null) continue
            val candidates =
                when (val type = spec.type) {
                    is SettingType.Choice ->
                        type.options.filter { it.available && it.key != spec.default }.map { it.key }
                    SettingType.Toggle -> listOf(
                        if (spec.default ==
                            SettingType.Toggle.ON
                        ) {
                            SettingType.Toggle.OFF
                        } else {
                            SettingType.Toggle.ON
                        },
                    )
                    is SettingType.Text -> {
                        val sample = sampleTextValues[spec.id]
                        assertNotNull("${spec.id}: add a sample value to test its effect", sample)
                        assertNull("${spec.id}: sample '$sample' invalid", type.validate(sample!!))
                        listOf(sample)
                    }
                }
            if (candidates.isEmpty()) continue
            val parent = spec.visibleWhen?.let { (id, v) -> mapOf(id to v) }.orEmpty()
            val parentGlobal = parent.filterKeys { SettingsCatalog[it]!!.scope.global }
            val parentGame = parent.filterKeys { SettingsCatalog[it]!!.scope.game }
            val base = if (parent.isEmpty()) baseline else buildWith(parentGlobal, parentGame)
            val changed =
                candidates.any { value ->
                    val global = if (spec.scope.global) parentGlobal + (spec.id to value) else parentGlobal
                    val game = if (!spec.scope.global) parentGame + (spec.id to value) else parentGame
                    buildWith(global, game) != base
                }
            assertTrue("${spec.id}: available setting has selectable values $candidates but no effect", changed)
        }
    }

    @Test
    fun `steamAppId rejects zero`() {
        val spec = SettingsCatalog[SettingsCatalog.STEAM_APP_ID]!!
        assertNotNull(spec.type.validate("0"))
        assertNotNull(spec.type.validate("000"))
        assertNull(spec.type.validate("440"))
        assertNull(spec.type.validate("none"))
        assertNull(spec.type.validate(""))
    }

    @Test
    fun `audio buffer maps to WINE_AAUDIO_BUFFER when Audio component is present`() {
        val withAudio = Component.entries.toSet()
        for (mode in listOf("auto", "low", "stable")) {
            val resolved =
                SettingsResolver.resolve(
                    all,
                    withAudio,
                    mapOf(SettingsCatalog.AUDIO_BUFFER to mode, "wine.locale" to "en_US"),
                    GameLayer("g1", emptyMap(), emptyList()),
                )
            val cfg = EffectiveConfig.build(resolved, emptyMap(), detectedAppId = null, engineDlls = emptyMap())
            assertEquals(mode, cfg.env.single { it.name == "WINE_AAUDIO_BUFFER" }.value)
        }
        val withoutAudio = withAudio - Component.Audio
        val resolvedNoAudio =
            SettingsResolver.resolve(
                all,
                withoutAudio,
                mapOf(SettingsCatalog.AUDIO_BUFFER to "low", "wine.locale" to "en_US"),
                GameLayer("g1", emptyMap(), emptyList()),
            )
        val cfgNoAudio =
            EffectiveConfig.build(resolvedNoAudio, emptyMap(), detectedAppId = null, engineDlls = emptyMap())
        assertTrue(cfgNoAudio.env.none { it.name == "WINE_AAUDIO_BUFFER" })
    }

    @Test
    fun `all SDK descriptors have clean English fallbacks and valid string resource IDs`() {
        val cjk = Regex("[\\u4e00-\\u9fff]")
        val defaultEntries = parseStringsXml(File("src/main/res/values/strings.xml"))
        val resIdToName =
            app.amphora.sdk.R.string::class.java.fields
                .filter { it.type == Int::class.javaPrimitiveType }
                .associate { it.getInt(null) to it.name }

        fun checkText(label: String, text: String, resId: Int? = null) {
            assertTrue("$label blank", text.isNotBlank())
            assertFalse("$label contains CJK: $text", cjk.containsMatchIn(text))
            if (resId != null) {
                assertNotEquals("$label resId", 0, resId)
                val key = resIdToName[resId]
                assertNotNull("$label resId $resId not found in R.string", key)
                val xml = defaultEntries[key]
                assertNotNull("$label XML key '$key' missing in values/strings.xml", xml)
                assertEquals(
                    "$label Kotlin fallback drifted from values/strings.xml ($key)",
                    unescapeAndroidXml(xml!!.text),
                    text,
                )
            }
        }

        for (group in SettingGroup.entries) {
            checkText("group.${group.name}.title", group.title, group.titleRes)
            checkText("group.${group.name}.summary", group.summary, group.summaryRes)
        }
        for (level in SettingLevel.entries) {
            checkText("level.${level.name}", level.label, level.labelRes)
        }
        for (scope in SettingScope.entries) {
            checkText("scope.${scope.name}", scope.label, scope.labelRes)
        }
        for (component in Component.entries) {
            checkText("component.${component.name}", component.label, component.labelRes)
        }
        for (phase in InstallPhase.entries) {
            checkText("installPhase.${phase.name}", phase.label, phase.labelRes)
        }
        for (phase in SessionPhase.entries) {
            checkText("sessionPhase.${phase.name}", phase.label, phase.labelRes)
        }
        for (step in LaunchStep.entries) {
            checkText("launchStep.${step.name}", step.label, step.labelRes)
        }
        for (tool in BuiltinTool.entries) {
            checkText("tool.${tool.name}.title", tool.title, tool.titleRes)
            checkText("tool.${tool.name}.detail", tool.detail, tool.detailRes)
        }
        for (spec in all) {
            checkText("${spec.id}.title", spec.doc.title, spec.doc.titleRes)
            checkText("${spec.id}.summary", spec.doc.summary, spec.doc.summaryRes)
            checkText("${spec.id}.rationale", spec.doc.rationale, spec.doc.rationaleRes)
            spec.doc.verify?.let { checkText("${spec.id}.verify", it, spec.doc.verifyRes) }
            spec.planned?.let { checkText("${spec.id}.planned", it, spec.plannedRes) }
            assertEquals("${spec.id}.targetRes length", spec.targets.size, spec.targetRes.size)
            spec.targets.forEachIndexed { idx, t -> checkText("${spec.id}.target[$idx]", t, spec.targetRes[idx]) }
            when (val type = spec.type) {
                is SettingType.Choice ->
                    type.options.forEach { opt ->
                        checkText("${spec.id}.opt.${opt.key}", opt.label, opt.labelRes)
                        opt.detail?.let { checkText("${spec.id}.opt.${opt.key}.detail", it, opt.detailRes) }
                    }
                is SettingType.Text -> checkText("${spec.id}.placeholder", type.placeholder, type.placeholderRes)
                SettingType.Toggle -> Unit
            }
        }
    }

    @Test
    fun `sdk string resources have full EN and zh-rCN key parity`() {
        val cjk = Regex("[\\u4e00-\\u9fff]")
        val defaultFile = File("src/main/res/values/strings.xml")
        val zhFile = File("src/main/res/values-zh-rCN/strings.xml")
        assertTrue(defaultFile.path, defaultFile.isFile)
        assertTrue(zhFile.path, zhFile.isFile)

        val defaultEntries = parseStringsXml(defaultFile)
        val zhEntries = parseStringsXml(zhFile)

        val translatableDefault = defaultEntries.filterValues { it.translatable }.keys
        assertEquals("zh-rCN keys must match translatable EN keys", translatableDefault, zhEntries.keys)
        for ((key, entry) in defaultEntries) {
            assertTrue("EN $key blank", entry.text.isNotBlank())
            if (entry.translatable) assertFalse("EN $key contains CJK: ${entry.text}", cjk.containsMatchIn(entry.text))
        }
        for ((key, entry) in zhEntries) {
            assertTrue("zh-rCN $key blank", entry.text.isNotBlank())
        }

        val defaultPlurals = parsePluralsXml(defaultFile)
        val zhPlurals = parsePluralsXml(zhFile)
        assertEquals("zh-rCN <plurals> keys must match EN keys", defaultPlurals.keys, zhPlurals.keys)
        defaultPlurals.forEach { (k, items) ->
            assertTrue("EN plurals $k empty", items.isNotEmpty())
            items.forEach { assertFalse("EN plurals $k contains CJK: $it", cjk.containsMatchIn(it)) }
        }
        zhPlurals.forEach { (k, items) -> assertTrue("zh-rCN plurals $k empty", items.isNotEmpty()) }
    }

    private fun parsePluralsXml(file: File): Map<String, List<String>> {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
        val nodes = doc.getElementsByTagName("plurals")
        val map = LinkedHashMap<String, List<String>>()
        for (i in 0 until nodes.length) {
            val el = nodes.item(i) as Element
            val items = el.getElementsByTagName("item")
            map[el.getAttribute("name")] = (0 until items.length).map { items.item(it).textContent }
        }
        return map
    }

    private data class XmlString(val text: String, val translatable: Boolean)

    private fun parseStringsXml(file: File): Map<String, XmlString> {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
        val nodes = doc.getElementsByTagName("string")
        val map = LinkedHashMap<String, XmlString>()
        for (i in 0 until nodes.length) {
            val el = nodes.item(i) as Element
            val name = el.getAttribute("name")
            val translatable = el.getAttribute("translatable") != "false"
            map[name] = XmlString(el.textContent, translatable)
        }
        return map
    }

    private fun unescapeAndroidXml(raw: String): String {
        val out = StringBuilder(raw.length)
        var i = 0
        while (i < raw.length) {
            val c = raw[i]
            if (c == '\\' && i + 1 < raw.length) {
                when (val next = raw[i + 1]) {
                    'n' -> out.append('\n')
                    't' -> out.append('\t')
                    '"', '\'', '\\' -> out.append(next)
                    else -> {
                        out.append(c)
                        out.append(next)
                    }
                }
                i += 2
            } else {
                out.append(c)
                i++
            }
        }
        return out.toString()
    }
}
