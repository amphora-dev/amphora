package app.amphora.sdk.pbt

import app.amphora.sdk.settings.Resolution
import app.amphora.sdk.settings.checkDllOverrides
import app.amphora.sdk.settings.checkEnv
import app.amphora.sdk.settings.checkResolution
import app.amphora.sdk.settings.parseDllOverrides
import app.amphora.sdk.settings.parseDllOverridesOrNull
import app.amphora.sdk.settings.parseEnv
import app.amphora.sdk.settings.parseEnvOrNull
import app.amphora.sdk.settings.splitArgs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Property-based tests for [Resolution] and `Parsing.kt` helpers (`checkResolution`,
 * `parseDllOverridesOrNull`, `splitArgs`, `parseEnvOrNull`), verifying round-trip bijectivity,
 * alignment/bounds invariants, rotation symmetry, error rejection, and fuzz totality (R4.1–R4.5).
 */
class ParsingResolutionPropertyTest {
    @Test
    fun `valid Resolutions round-trip across separators and whitespace`() {
        val padGen = Gen.elementOf("", " ", "  ", "\t")
        val sepGen = Gen.elementOf("x", "X", "×")
        val gen = Gen.zip(
            validResolutionGen(),
            sepGen,
            Gen.zip(padGen, padGen, padGen, padGen) { a, b, c, d -> listOf(a, b, c, d) },
        )

        PropCheck.forAll(
            name = "R4.1 Resolution round-trip",
            gen = gen,
            iterations = 300,
        ) { (res, sep, pads) ->
            assertEquals(res, Resolution.parse(res.toString()))
            assertNull(checkResolution(res.toString()))

            val decorated = "${pads[0]}${res.width}${pads[1]}$sep${pads[2]}${res.height}${pads[3]}"
            assertEquals("failed to parse '$decorated'", res, Resolution.parse(decorated))
            assertNull("checkResolution must accept '$decorated'", checkResolution(decorated))
        }
    }

    @Test
    fun `invalid resolutions fail both parse and checkResolution`() {
        val invalidGen = Gen.weighted(
            20 to Gen.zip(Gen.int(80..480), Gen.int(1..7), Gen.int(180..1080))
                .map { (w8, rem, h2) -> "${w8 * 8 + rem}x${h2 * 2}" },
            20 to Gen.zip(Gen.int(80..480), Gen.int(180..1079))
                .map { (w8, h2) -> "${w8 * 8}x${h2 * 2 + 1}" },
            20 to Gen.zip(Gen.int(1..79), Gen.int(180..1080))
                .map { (w8, h2) -> "${w8 * 8}x${h2 * 2}" },
            20 to Gen.zip(Gen.int(481..999), Gen.int(180..1080))
                .map { (w8, h2) -> "${w8 * 8}x${h2 * 2}" },
            10 to Gen.zip(Gen.int(80..480), Gen.weighted(50 to Gen.int(1..179), 50 to Gen.int(1081..2500)))
                .map { (w8, h2) -> "${w8 * 8}x${h2 * 2}" },
            10 to Gen.elementOf("1280", "1280x", "x720", "1280*720", "1280x720p", "auto", "12800x720", "-1280x720"),
        )

        PropCheck.forAll(
            name = "R4.1 invalid Resolution rejection",
            gen = invalidGen,
            iterations = 300,
            shrink = Shrink.string(minLength = 1),
        ) { bad ->
            assertNull("Resolution.parse must reject '$bad'", Resolution.parse(bad))
            assertNotNull("checkResolution must reject '$bad'", checkResolution(bad))
        }
    }

    @Test
    fun `Resolution resolve screen preserves bounds, alignment, rotation symmetry, and fallbacks`() {
        val dimGen = Gen.weighted(
            80 to Gen.int(1..10_000),
            20 to Gen.elementOf(1, 2, 100, 720, 1080, 1440, 1600, 1920, 2400, 2560, 3840, 9999),
        )
        val gen = Gen.zip(dimGen, dimGen, Gen.elementOf("", "1280x800", "invalid"))

        PropCheck.forAll(
            name = "R4.2 Resolution.resolve screen bounds & rotation symmetry",
            gen = gen,
            iterations = 300,
            shrink = Shrink.triple(Shrink.int(1), Shrink.int(1), Shrink.none()),
        ) { (w, h, custom) ->
            val landscape = Resolution.resolve("screen", custom, w, h)
            val portrait = Resolution.resolve("screen", custom, h, w)

            assertEquals("height must always be 720", 720, landscape.height)
            assertTrue("width ${landscape.width} out of 960..1920", landscape.width in 960..1920)
            assertEquals("width ${landscape.width} must be a multiple of 8", 0, landscape.width % 8)
            assertEquals(
                "resolved screen resolution must round-trip",
                landscape,
                Resolution.parse(landscape.toString()),
            )
            assertEquals("rotation symmetry violated for ${w}x$h", landscape, portrait)
        }

        // Non-positive dimensions fall back to 1280x720, and custom/fixed fallbacks behave deterministically.
        PropCheck.forAll(
            name = "R4.2 Resolution.resolve non-positive & custom fallback",
            gen = Gen.zip(Gen.int(-1000..0), Gen.int(-1000..2000), validResolutionGen()),
            iterations = 250,
        ) { (nonPos, other, validCustom) ->
            assertEquals(Resolution(1280, 720), Resolution.resolve("screen", "", nonPos, other))
            assertEquals(Resolution(1280, 720), Resolution.resolve("screen", "", other, nonPos))
            assertEquals(validCustom, Resolution.resolve("custom", validCustom.toString(), 2400, 1080))
            assertEquals(Resolution(1280, 720), Resolution.resolve("custom", "not-a-res", 2400, 1080))
            assertEquals(validCustom, Resolution.resolve(validCustom.toString(), "", 2400, 1080))
            assertEquals(Resolution(1280, 720), Resolution.resolve("unknown-choice", "", 2400, 1080))
        }
    }

    @Test
    fun `DLL overrides round-trip with case folding, dll stripping, and comma grouping`() {
        val baseNameGen = Gen.weighted(
            85 to Gen.string("ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789_-", 1..12),
            15 to Gen.elementOf("d3d11", "D3DX9_43", "xinput1_3", "dinput8", "ucrtbase", "*"),
        )
        val suffixGen = Gen.elementOf("", ".dll", ".DLL", ".Dll")
        val modeGen = Gen.elementOf(DLL_MODES)
        val groupGen = Gen.zip(
            Gen.listOf(Gen.zip(baseNameGen, suffixGen), 1..3),
            modeGen,
            Gen.elementOf("", " "),
        )
        val gen = Gen.listOf(groupGen, 0..6)

        PropCheck.forAll(
            name = "R4.3 DLL overrides round-trip",
            gen = gen,
            iterations = 300,
            shrink = Shrink.list(),
        ) { groups ->
            val expected = mutableListOf<Pair<String, String>>()
            val serialized = buildString {
                for ((idx, group) in groups.withIndex()) {
                    val (names, mode, sp) = group
                    if (idx > 0) append("; ")
                    if (idx % 3 == 1) append(" ; ") // empty semicolon segment
                    append(names.joinToString("$sp,$sp") { (base, suffix) -> "$sp$base$suffix$sp" })
                    append("$sp=$sp")
                    append(mode.replace(",", "$sp,$sp"))
                    for ((base, _) in names) {
                        expected += base.lowercase() to mode
                    }
                }
            }

            val parsed = parseDllOverridesOrNull(serialized)
            assertEquals("DLL override round-trip failed for '$serialized'", expected, parsed)
            assertEquals(expected, parseDllOverrides(serialized))
            assertNull("checkDllOverrides must accept '$serialized'", checkDllOverrides(serialized))

            // Re-serializing canonical parsed output is idempotent.
            val canonical = expected.joinToString(";") { (name, mode) -> "$name=$mode" }
            assertEquals(expected, parseDllOverridesOrNull(canonical))
        }
    }

    @Test
    fun `malformed DLL overrides are rejected as a whole`() {
        val validPrefixGen = Gen.elementOf("", "d3d11=n;", "dxgi,d3d9=n,b;")
        val badEntryGen = Gen.elementOf(
            "d3d11",
            "=n",
            "d3d11=x",
            "d3d11=nb",
            "d3d11=n,n",
            "d3d11=b,b",
            "d3d 11=n",
            "a,,b=n",
            "bad@name=b",
            ",d3d11=n",
        )
        val gen = Gen.zip(validPrefixGen, badEntryGen, Gen.elementOf("", ";xinput1_3=b"))

        PropCheck.forAll(
            name = "R4.3 malformed DLL overrides rejection",
            gen = gen,
            iterations = 250,
        ) { (prefix, bad, suffix) ->
            val text = "$prefix$bad$suffix"
            assertNull("parseDllOverridesOrNull must reject '$text'", parseDllOverridesOrNull(text))
            assertEquals(emptyList<Pair<String, String>>(), parseDllOverrides(text))
            assertNotNull("checkDllOverrides must reject '$text'", checkDllOverrides(text))
        }
    }

    @Test
    fun `splitArgs round-trips plain and quoted tokens and rejects unbalanced quotes`() {
        val plainTokenGen = Gen.string("ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789_-./:\\=", 1..12)
            .map { ArgToken(raw = it, expected = it) }
        val doubleQuotedGen = Gen.string("abcABC0123 _-./:\\='", 0..14)
            .map { ArgToken(raw = "\"$it\"", expected = it) }
        val singleQuotedGen = Gen.string("abcABC0123 _-./:\\=\"", 0..14)
            .map { ArgToken(raw = "'$it'", expected = it) }
        val tokenGen = Gen.weighted(50 to plainTokenGen, 25 to doubleQuotedGen, 25 to singleQuotedGen)
        val wsGen = Gen.elementOf(" ", "  ", "\t", "\n", " \t ")

        val gen = Gen.zip(
            Gen.elementOf("", " ", "\t"),
            Gen.listOf(Gen.zip(tokenGen, wsGen), 0..8),
        )

        PropCheck.forAll(
            name = "R4.4 splitArgs round-trip",
            gen = gen,
            iterations = 300,
            shrink = Shrink.pair(Shrink.none(), Shrink.list()),
        ) { (leadingWs, tokensWithWs) ->
            val serialized = buildString {
                append(leadingWs)
                for ((idx, pair) in tokensWithWs.withIndex()) {
                    if (idx > 0) append(pair.second)
                    append(pair.first.raw)
                }
            }
            val expected = tokensWithWs.map { it.first.expected }
            assertEquals("splitArgs round-trip failed for '$serialized'", expected, splitArgs(serialized))
        }

        // Exact biconditional for strings containing a single quote kind: null iff odd quote count.
        val singleQuoteKindGen = Gen.elementOf('"', '\'').flatMap { quote ->
            Gen.string("ab 12$quote", 0..24).map { s -> quote to s }
        }
        PropCheck.forAll(
            name = "R4.4 splitArgs odd-quote biconditional",
            gen = singleQuoteKindGen,
            iterations = 300,
            shrink = Shrink.pair(Shrink.none(), Shrink.string()),
        ) { (quote, text) ->
            val oddQuotes = text.count { it == quote } % 2 == 1
            val parsed = splitArgs(text)
            assertEquals("quote=$quote text='$text'", oddQuotes, parsed == null)
        }
    }

    @Test
    fun `parseEnvOrNull recovers ordered pairs across comments, blanks, and embedded equals`() {
        val envValGen = Gen.weighted(
            20 to Gen.constant(""),
            80 to Gen.zip(
                Gen.string("abcXYZ0123_./:=#\"' -", 0..14),
                Gen.string("abcXYZ0123_./:=#\"'", 1..1),
            ).map { (body, nonWsEnd) -> body + nonWsEnd },
        )
        val entryGen = Gen.zip(SettingsGenerators.envNameGen(), envValGen)
        val noiseLineGen = Gen.elementOf("", "   ", "\t", "# comment", "  # indented comment", "# KEY=IGNORED")
        val lineEndGen = Gen.elementOf("\n", "\r\n")
        val gen = Gen.zip(
            Gen.listOf(entryGen, 0..8),
            Gen.listOf(noiseLineGen, 0..6),
            lineEndGen,
        )

        PropCheck.forAll(
            name = "R4.5 parseEnvOrNull round-trip",
            gen = gen,
            iterations = 300,
            shrink = Shrink.triple(Shrink.list(), Shrink.list(), Shrink.none()),
        ) { (entries, noise, eol) ->
            val lines = mutableListOf<String>()
            val maxLen = maxOf(entries.size, noise.size)
            for (i in 0 until maxLen) {
                if (i < noise.size) lines += noise[i]
                if (i < entries.size) {
                    val (k, v) = entries[i]
                    val padBeforeName = if (i % 2 == 0) "" else "  "
                    val padBeforeEq = if (i % 3 == 0) "" else " "
                    lines += "$padBeforeName$k$padBeforeEq=$v"
                }
            }
            val serialized = lines.joinToString(eol)

            assertEquals("parseEnvOrNull failed for:\n$serialized", entries, parseEnvOrNull(serialized))
            assertEquals(entries, parseEnv(serialized))
            assertNull("checkEnv must accept:\n$serialized", checkEnv(serialized))
        }
    }

    @Test
    fun `malformed env lines reject the entire block`() {
        val badLineGen = Gen.elementOf(
            "0VAR=1",
            "9_FOO=bar",
            "A-B=1",
            "A B=1",
            "=value",
            "JUSTNAME",
            "FOO.BAR=1",
            "FOO$=1",
        )
        val gen = Gen.zip(
            SettingsGenerators.validEnvBlockGen(0..3),
            badLineGen,
            SettingsGenerators.validEnvBlockGen(0..3),
        )

        PropCheck.forAll(
            name = "R4.5 malformed env rejection",
            gen = gen,
            iterations = 250,
        ) { (before, bad, after) ->
            val text = listOf(before, "# comment", bad, after).filter { it.isNotEmpty() }.joinToString("\n")
            assertNull("parseEnvOrNull must reject:\n$text", parseEnvOrNull(text))
            assertEquals(emptyList<Pair<String, String>>(), parseEnv(text))
            assertNotNull("checkEnv must reject:\n$text", checkEnv(text))
        }
    }

    @Test
    fun `all parsers are total and never throw uncaught exceptions on arbitrary fuzz strings`() {
        val fuzzAlphabet =
            "abcXYZ0123456789 \t\r\n=;,.\"'#\\/-_*xX×@!?\u0000\u00A0中文"
        val fuzzGen = Gen.string(fuzzAlphabet, 0..100)

        PropCheck.forAll(
            name = "R4 fuzz totality across Resolution and Parsing",
            gen = fuzzGen,
            iterations = 400,
            shrink = Shrink.string(),
        ) { fuzz ->
            val res = Resolution.parse(fuzz)
            assertEquals(fuzz.isEmpty() || res != null, checkResolution(fuzz) == null)
            val resolvedRes = Resolution.resolve(fuzz, fuzz, 1920, 1080)
            assertNotNull(Resolution.parse(resolvedRes.toString()))

            val dlls = parseDllOverridesOrNull(fuzz)
            assertEquals(dlls != null, checkDllOverrides(fuzz) == null)
            assertEquals(dlls.orEmpty(), parseDllOverrides(fuzz))

            // Must return either a token list or null without throwing.
            splitArgs(fuzz)

            val env = parseEnvOrNull(fuzz)
            assertEquals(env != null, checkEnv(fuzz) == null)
            assertEquals(env.orEmpty(), parseEnv(fuzz))
        }
    }

    private data class ArgToken(val raw: String, val expected: String)

    private fun validResolutionGen(): Gen<Resolution> =
        Gen.zip(Gen.int(80..480), Gen.int(180..1080)).map { (w8, h2) -> Resolution(w8 * 8, h2 * 2) }

    private companion object {
        val DLL_MODES: List<String> = listOf("", "n", "b", "n,b", "b,n")
    }
}
