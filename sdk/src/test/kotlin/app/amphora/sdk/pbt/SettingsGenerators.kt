package app.amphora.sdk.pbt

import app.amphora.sdk.engine.Component
import app.amphora.sdk.engine.FixMatch
import app.amphora.sdk.engine.GameFix
import app.amphora.sdk.settings.SettingSpec
import app.amphora.sdk.settings.SettingType
import app.amphora.sdk.settings.SettingsCatalog

/**
 * Domain-aligned generators and shrinkers for [SettingsCatalog], [app.amphora.sdk.settings.SettingsResolver],
 * and [app.amphora.sdk.settings.EffectiveConfig] property tests.
 */
internal object SettingsGenerators {
    private const val IDENT_HEAD = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz_"
    private const val IDENT_TAIL = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789_"
    private const val VALUE_CHARS = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789_./:-=,"

    /**
     * Generates a value for [spec] using a 60% valid non-default / 20% default / 20% invalid distribution.
     * Falls back cleanly when a spec has no distinct valid non-default (e.g. single-option Choice).
     */
    fun valueFor(spec: SettingSpec, allowInvalid: Boolean = true): Gen<String> {
        val validNonDefault = validNonDefaultGen(spec)
        val defaultGen = Gen.constant(spec.default)
        val invalidGen = invalidValueGen(spec)

        return when {
            validNonDefault != null && allowInvalid ->
                Gen.weighted(60 to validNonDefault, 20 to defaultGen, 20 to invalidGen)
            validNonDefault != null ->
                Gen.weighted(75 to validNonDefault, 25 to defaultGen)
            allowInvalid ->
                Gen.weighted(60 to defaultGen, 40 to invalidGen)
            else -> defaultGen
        }
    }

    fun validNonDefaultGen(spec: SettingSpec): Gen<String>? = when (val type = spec.type) {
        is SettingType.Choice -> {
            val nonDefault = type.options.filter { it.available && it.key != spec.default }.map { it.key }
            if (nonDefault.isEmpty()) null else Gen.elementOf(nonDefault)
        }
        SettingType.Toggle -> {
            val flipped = if (spec.default == SettingType.Toggle.ON) {
                SettingType.Toggle.OFF
            } else {
                SettingType.Toggle.ON
            }
            Gen.constant(flipped)
        }
        is SettingType.Text -> validNonDefaultTextGen(spec.id)
    }

    private fun validNonDefaultTextGen(id: String): Gen<String> = when (id) {
        SettingsCatalog.RESOLUTION_CUSTOM ->
            Gen.zip(Gen.int(80..480), Gen.int(180..1080)).map { (w8, h2) -> "${w8 * 8}x${h2 * 2}" }
        SettingsCatalog.STEAM_APP_ID ->
            Gen.weighted(
                80 to Gen.int(1..9_999_999).map { it.toString() },
                20 to Gen.constant("none"),
            )
        SettingsCatalog.DLL_OVERRIDES ->
            Gen.elementOf(
                "d3dx9_43=n,b",
                "xinput1_3=b;dinput8.dll=n",
                "d3d11=n,b;dxgi=b",
                "vcruntime140,ucrtbase=n,b;msvcp140=",
            )
        SettingsCatalog.ARGS ->
            Gen.elementOf(
                "-windowed",
                "-dx11 -novid",
                """-config "C:\My Games\cfg.ini" -fps 60""",
                "'-safe' --width 1280",
            )
        SettingsCatalog.ENV -> validEnvBlockGen()
        SettingsCatalog.WINE_LOG_CUSTOM ->
            Gen.elementOf("+relay,+seh", "warn+all,fixme-all", "+loaddll,+module", "-all,+d3d")
        "gl.versionOverride" ->
            Gen.elementOf("3.3", "4.5", "4.6", "4.6COMPAT", "4.3FC")
        "debug.turnip" ->
            Gen.elementOf("sysmem", "sysmem,nolrz", "noubwc", "syncdraw,flushall")
        else -> Gen.string("abcdefghij012345", 1..8)
    }

    fun invalidValueGen(spec: SettingSpec): Gen<String> = when (val type = spec.type) {
        is SettingType.Choice -> {
            val unavailable = type.options.filter { !it.available }.map { it.key }
            val bogus = listOf("__invalid__", "", "NOPE", "auto_bad")
            Gen.elementOf(unavailable + bogus)
        }
        SettingType.Toggle -> Gen.elementOf("true", "false", "1", "0", "ON", "")
        is SettingType.Text -> when (spec.id) {
            SettingsCatalog.RESOLUTION_CUSTOM ->
                Gen.elementOf("1281x720", "1280x721", "632x360", "3848x2160", "wide", "1280x")
            SettingsCatalog.STEAM_APP_ID ->
                Gen.elementOf("0", "-1", "abc", "12345678901", "70 extra")
            SettingsCatalog.DLL_OVERRIDES ->
                Gen.elementOf("d3d11=x", "=n", "d3d 11=b", "a,,b=n", "d3d11=n;bad")
            SettingsCatalog.ARGS ->
                Gen.elementOf("\"unterminated", "-a 'unclosed", "'mixed\"")
            SettingsCatalog.ENV ->
                Gen.elementOf("123BAD=1", "NO_EQUALS", "=empty", "A-B=1", "GOOD=1\nBAD LINE")
            SettingsCatalog.WINE_LOG_CUSTOM, "debug.turnip" ->
                Gen.elementOf("has space", "a\tb", "line1\nline2")
            "gl.versionOverride" ->
                Gen.elementOf("4.6.1", "4.6BAD", "abc", "12.3")
            else -> Gen.constant("__invalid__")
        }
    }

    fun envNameGen(): Gen<String> = Gen.zip(
        Gen.string(IDENT_HEAD, 1..1),
        Gen.string(IDENT_TAIL, 0..10),
    ).map { (head, tail) -> head + tail }

    fun envValueGen(): Gen<String> = Gen.string(VALUE_CHARS, 0..18)

    fun validEnvBlockGen(sizeRange: IntRange = 1..5): Gen<String> =
        Gen.listOf(Gen.zip(envNameGen(), envValueGen()), sizeRange).map { entries ->
            entries.joinToString("\n") { (k, v) -> "$k=$v" }
        }

    /** Generates random subsets of [Component], heavily exercising empty, full, and single-missing sets. */
    fun componentsGen(): Gen<Set<Component>> {
        val all = Component.entries.toSet()
        return Gen.weighted(
            15 to Gen.constant(emptySet()),
            20 to Gen.constant(all),
            20 to Gen.elementOf(Component.entries).map { missing -> all - missing },
            45 to Gen.subsetOf(all),
        )
    }

    /** Generates a partial override map over [specs] (including out-of-scope keys to test isolation). */
    fun overrideMapGen(
        specs: List<SettingSpec>,
        sizeRange: IntRange = 0..10,
        allowInvalid: Boolean = true,
    ): Gen<Map<String, String>> = Gen { random ->
        val count = Gen.int(sizeRange).generate(random)
        val out = LinkedHashMap<String, String>(count)
        repeat(count) {
            val spec = specs[random.nextInt(specs.size)]
            out[spec.id] = valueFor(spec, allowInvalid).generate(random)
        }
        out
    }

    fun fixesGen(
        specs: List<SettingSpec>,
        fixCountRange: IntRange = 0..3,
        allowInvalid: Boolean = true,
    ): Gen<List<GameFix>> = Gen { random ->
        val count = Gen.int(fixCountRange).generate(random)
        List(count) { idx ->
            val values = overrideMapGen(specs, sizeRange = 0..6, allowInvalid = allowInvalid).generate(random)
            GameFix(
                match = FixMatch(exeName = "game$idx.exe"),
                values = values,
                reason = "pbt-fix-$idx",
                source = "pbt",
            )
        }
    }

    data class ResolverScenario(
        val components: Set<Component>,
        val global: Map<String, String>,
        val gameValues: Map<String, String>?,
        val fixes: List<GameFix>,
    )

    fun resolverScenarioGen(
        specs: List<SettingSpec> = SettingsCatalog.all,
        alwaysWithGame: Boolean = false,
        allowInvalid: Boolean = true,
    ): Gen<ResolverScenario> = Gen.zip(
        componentsGen(),
        overrideMapGen(specs, sizeRange = 0..12, allowInvalid = allowInvalid),
        if (alwaysWithGame) {
            overrideMapGen(specs, sizeRange = 0..12, allowInvalid = allowInvalid)
        } else {
            Gen.nullable(overrideMapGen(specs, sizeRange = 0..12, allowInvalid = allowInvalid), nullProbability = 0.2)
        },
        fixesGen(specs, fixCountRange = 0..3, allowInvalid = allowInvalid),
    ) { components, global, gameValues, fixes ->
        ResolverScenario(components, global, gameValues, fixes)
    }

    val resolverScenarioShrink: Shrink<ResolverScenario> = Shrink { s ->
        sequence {
            for (g in Shrink.map<String, String>().shrink(s.global)) {
                yield(s.copy(global = g))
            }
            if (s.gameValues != null) {
                for (gv in Shrink.map<String, String>().shrink(s.gameValues)) {
                    yield(s.copy(gameValues = gv))
                }
            }
            for (f in Shrink.list<GameFix>().shrink(s.fixes)) {
                yield(s.copy(fixes = f))
            }
            if (s.components.isNotEmpty()) {
                for (c in s.components) {
                    yield(s.copy(components = s.components - c))
                }
            }
        }
    }

    val realEngineEnvKeys: List<String> = listOf(
        "WINEPREFIX",
        "LD_LIBRARY_PATH",
        "HOME",
        "USER",
        "TMPDIR",
        "WINE_COW_STORE",
        "WINE_ANDROID_VULKAN_HAL",
        "FEX_APP_CONFIG_LOCATION",
        "FEX_DISKCACHEPATH",
        "MESA_SHADER_CACHE_DIR",
        "MESA_DISK_CACHE_DATABASE",
        "WINE_ANDROID_VULKAN_LAYER",
        "FOSSILIZE_DUMP_PATH",
        "FOSSILIZE_DUMP_PATH_READ_ONLY",
        "GST_PLUGIN_SYSTEM_PATH_1_0",
        "WINE_GST_REGISTRY_DIR",
    )

    fun engineEnvGen(): Gen<Map<String, String>> = Gen { random ->
        val out = LinkedHashMap<String, String>()
        // Always include core Wine prefix & path variables, plus random real + synthetic keys.
        out["WINEPREFIX"] = "/data/user/0/app.amphora/files/prefixes/p${random.nextInt(10)}"
        out["HOME"] = "/data/user/0/app.amphora/files/home"
        for (key in realEngineEnvKeys.drop(2)) {
            if (random.nextBoolean()) {
                out[key] = "/amphora/${key.lowercase()}"
            }
        }
        repeat(random.nextInt(0, 3)) {
            out["AMPHORA_ENGINE_$it"] = "v${random.nextInt(100)}"
        }
        out
    }
}
