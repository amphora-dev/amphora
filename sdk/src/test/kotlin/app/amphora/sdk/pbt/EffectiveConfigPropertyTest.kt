package app.amphora.sdk.pbt

import app.amphora.sdk.engine.Component
import app.amphora.sdk.settings.Availability
import app.amphora.sdk.settings.ConfigEntry
import app.amphora.sdk.settings.EffectiveConfig
import app.amphora.sdk.settings.GameLayer
import app.amphora.sdk.settings.SettingType
import app.amphora.sdk.settings.SettingsCatalog
import app.amphora.sdk.settings.SettingsResolver
import app.amphora.sdk.settings.parseEnv
import java.util.Locale
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Property-based tests for [EffectiveConfig.build] and [app.amphora.sdk.settings.ConfigBuilder],
 * verifying `fexToggle` default-elision (AppOverrides preservation), `rejectedEnv` protection,
 * honest `"auto"` non-fabrication, unavailable setting isolation, and determinism (R2.1–R2.5).
 */
class EffectiveConfigPropertyTest {
    private lateinit var savedLocale: Locale

    @Before
    fun setUp() {
        savedLocale = Locale.getDefault()
        Locale.setDefault(Locale.ENGLISH)
    }

    @After
    fun tearDown() {
        Locale.setDefault(savedLocale)
    }

    @Test
    fun `fexToggle elides default values to protect AppOverrides and emits explicit non-default values`() {
        val fexSpecs = FEX_TOGGLES.keys.map { id -> SettingsCatalog[id] ?: error("missing $id") }
        val scenarioGen = SettingsGenerators.resolverScenarioGen(
            specs = SettingsCatalog.all,
            alwaysWithGame = true,
        )

        PropCheck.forAll(
            name = "R2.1+R2.2 fexToggle default-elision & non-default emission",
            gen = scenarioGen,
            iterations = 300,
            shrink = SettingsGenerators.resolverScenarioShrink,
        ) { scenario ->
            // Exclude user wine.env so we assert clean absence of FEX_* in envMap() when at default.
            val cleanGame = scenario.gameValues.orEmpty() - SettingsCatalog.ENV
            val cleanFixes = scenario.fixes.map { fix -> fix.copy(values = fix.values - SettingsCatalog.ENV) }
            val resolved = SettingsResolver.resolve(
                specs = SettingsCatalog.all,
                components = scenario.components,
                global = scenario.global - SettingsCatalog.ENV,
                game = GameLayer("g1", cleanGame, cleanFixes),
            )
            val config = EffectiveConfig.build(resolved, BASE_ENGINE_ENV, detectedAppId = null)
            val envMap = config.envMap()
            val hasFex = Component.Fex in scenario.components

            for (spec in fexSpecs) {
                val envKey = FEX_TOGGLES.getValue(spec.id)
                val item = resolved[spec.id]
                when {
                    !hasFex -> {
                        assertNull(
                            "$envKey must not be emitted when Component.Fex is absent",
                            envMap[envKey],
                        )
                        assertEquals(
                            item.modified,
                            config.inactive.any { it.spec.id == spec.id },
                        )
                    }
                    item.value == spec.default -> {
                        assertNull(
                            "$envKey MUST NOT be emitted when ${spec.id} resolves to default '${spec.default}' " +
                                "(would clobber Config.json AppOverrides)",
                            envMap[envKey],
                        )
                        assertTrue(
                            "No ConfigEntry may have origin=${spec.id} at default",
                            config.env.none { it.origin == spec.id },
                        )
                    }
                    else -> {
                        val expectedVal = if (item.value == SettingType.Toggle.ON) "1" else "0"
                        assertEquals(
                            "$envKey must be emitted when ${spec.id} is overridden to '${item.value}'",
                            ConfigEntry(envKey, expectedVal, spec.id),
                            config.env.singleOrNull { it.name == envKey },
                        )
                    }
                }
            }
        }
    }

    @Test
    fun `user wine env never overwrites engine or setting-generated variables and logs every collision`() {
        val gen = Gen.zip(
            SettingsGenerators.resolverScenarioGen(SettingsCatalog.all, alwaysWithGame = true),
            SettingsGenerators.engineEnvGen(),
            Gen.nullable(Gen.long(1L..9_999_999L), nullProbability = 0.4),
            Gen.listOf(Gen.zip(adversarialEnvKeyGen(), SettingsGenerators.envValueGen()), 0..12),
        ) { scenario, engineEnv, detectedAppId, userEntries ->
            EnvProtectionCase(scenario, engineEnv, detectedAppId, userEntries)
        }

        PropCheck.forAll(
            name = "R2.3 rejectedEnv protection & disjointness",
            gen = gen,
            iterations = 300,
        ) { c ->
            val engineDlls = mapOf("d3d11" to "n", "dxgi" to "n")
            val baseGame = c.scenario.gameValues.orEmpty() - SettingsCatalog.ENV
            val baseFixes = c.scenario.fixes.map { it.copy(values = it.values - SettingsCatalog.ENV) }
            val baseResolved = SettingsResolver.resolve(
                specs = SettingsCatalog.all,
                components = c.scenario.components,
                global = c.scenario.global - SettingsCatalog.ENV,
                game = GameLayer("g1", baseGame, baseFixes),
            )
            val baseline = EffectiveConfig.build(baseResolved, c.engineEnv, c.detectedAppId, engineDlls)
            val protectedByName = baseline.env.associateBy { it.name }

            val envText = c.userEntries.joinToString("\n") { (k, v) -> "$k=$v" }
            val withUserResolved = SettingsResolver.resolve(
                specs = SettingsCatalog.all,
                components = c.scenario.components,
                global = c.scenario.global - SettingsCatalog.ENV,
                game = GameLayer("g1", baseGame + (SettingsCatalog.ENV to envText), baseFixes),
            )
            val actual = EffectiveConfig.build(withUserResolved, c.engineEnv, c.detectedAppId, engineDlls)

            // Engine variables always remain first, untouched, with fromEngine == true.
            val actualEngine = actual.env.take(c.engineEnv.size)
            assertEquals(
                c.engineEnv.map { (k, v) -> ConfigEntry(k, v, ConfigEntry.ENGINE) },
                actualEngine,
            )
            assertTrue(actualEngine.all { it.fromEngine })
            assertTrue(actual.env.drop(c.engineEnv.size).none { it.fromEngine })

            // Every protected (engine or setting-generated) variable keeps exact value and origin.
            val actualByName = actual.env.associateBy { it.name }
            for ((name, expectedEntry) in protectedByName) {
                assertEquals(
                    "Protected env var $name was mutated by user wine.env",
                    expectedEntry,
                    actualByName[name],
                )
            }

            // Every colliding user entry is rejected in order; every non-colliding entry is accepted (last wins).
            val parsedUser = parseEnv(envText)
            val expectedRejected = parsedUser
                .filter { (name, _) -> name in protectedByName }
                .map { (name, value) -> ConfigEntry(name, value, SettingsCatalog.ENV) }
            assertEquals(expectedRejected, actual.rejectedEnv)
            assertTrue(
                "rejectedEnv keys must be a subset of protected keys",
                actual.rejectedEnv.all { it.name in protectedByName },
            )

            val expectedAccepted = LinkedHashMap<String, String>()
            for ((name, value) in parsedUser) {
                if (name !in protectedByName) expectedAccepted[name] = value
            }
            val actualUserEnv = actual.env.filter { it.origin == SettingsCatalog.ENV }
            assertEquals(
                expectedAccepted.entries.map { (k, v) -> ConfigEntry(k, v, SettingsCatalog.ENV) },
                actualUserEnv,
            )
        }
    }

    @Test
    fun `honest auto settings never fabricate hardcoded env vars`() {
        val autoIds = HONEST_AUTO_VARS.keys
        val gen = SettingsGenerators.resolverScenarioGen(
            specs = SettingsCatalog.all,
            alwaysWithGame = true,
        )

        PropCheck.forAll(
            name = "R2.5 honest auto non-emission",
            gen = gen,
            iterations = 250,
            shrink = SettingsGenerators.resolverScenarioShrink,
        ) { scenario ->
            // Force all honest-auto settings to resolve to "auto" (explicit "auto", default, or invalid fallback).
            val cleanGlobal = scenario.global - autoIds - SettingsCatalog.ENV
            val cleanGame = scenario.gameValues.orEmpty() - autoIds - SettingsCatalog.ENV
            val cleanFixes = scenario.fixes.map { it.copy(values = it.values - autoIds - SettingsCatalog.ENV) }
            val forcedAutoGame = cleanGame + autoIds.associateWith { "auto" }

            val resolved = SettingsResolver.resolve(
                specs = SettingsCatalog.all,
                components = Component.entries.toSet(),
                global = cleanGlobal,
                game = GameLayer("g1", forcedAutoGame, cleanFixes),
            )
            val config = EffectiveConfig.build(resolved, BASE_ENGINE_ENV, detectedAppId = 440L)
            val envMap = config.envMap()

            for ((specId, envVar) in HONEST_AUTO_VARS) {
                assertEquals("auto", resolved.value(specId))
                assertNull(
                    "Honest-auto setting $specId='auto' must not emit $envVar",
                    envMap[envVar],
                )
            }
        }
    }

    @Test
    fun `unavailable settings have zero launch side effects and modified ones are tracked in inactive`() {
        val gen = SettingsGenerators.componentsGen().flatMap { components ->
            val unavailableSpecs = SettingsCatalog.all.filter {
                SettingsResolver.availability(it, components) != Availability.Available
            }
            val availableSpecs = SettingsCatalog.all.filter {
                SettingsResolver.availability(it, components) == Availability.Available
            }
            Gen.zip(
                Gen.constant(components),
                SettingsGenerators.overrideMapGen(availableSpecs, sizeRange = 0..8),
                SettingsGenerators.overrideMapGen(availableSpecs, sizeRange = 0..8),
                Gen.zip(
                    SettingsGenerators.overrideMapGen(unavailableSpecs, sizeRange = 0..8),
                    SettingsGenerators.overrideMapGen(unavailableSpecs, sizeRange = 0..8),
                ),
            ) { comps, availGlobal, availGame, (unavailGlobal, unavailGame) ->
                InactiveIsolationCase(comps, availGlobal, availGame, unavailGlobal, unavailGame)
            }
        }

        PropCheck.forAll(
            name = "R2.4 unavailable settings zero side-effects & inactive tracking",
            gen = gen,
            iterations = 250,
        ) { c ->
            val baselineResolved = SettingsResolver.resolve(
                specs = SettingsCatalog.all,
                components = c.components,
                global = c.availGlobal,
                game = GameLayer("g1", c.availGame, emptyList()),
            )
            val mutatedResolved = SettingsResolver.resolve(
                specs = SettingsCatalog.all,
                components = c.components,
                global = c.availGlobal + c.unavailGlobal,
                game = GameLayer("g1", c.availGame + c.unavailGame, emptyList()),
            )

            val baseline = EffectiveConfig.build(baselineResolved, BASE_ENGINE_ENV, detectedAppId = 70L)
            val mutated = EffectiveConfig.build(mutatedResolved, BASE_ENGINE_ENV, detectedAppId = 70L)

            // Launch-affecting outputs must be 100% invariant to unavailable setting overrides.
            assertEquals(baseline.env, mutated.env)
            assertEquals(baseline.rejectedEnv, mutated.rejectedEnv)
            assertEquals(baseline.dllOverrides, mutated.dllOverrides)
            assertEquals(baseline.resolution, mutated.resolution)
            assertEquals(baseline.customResolution, mutated.customResolution)
            assertEquals(baseline.scale, mutated.scale)
            assertEquals(baseline.dpi, mutated.dpi)
            assertEquals(baseline.frameRate, mutated.frameRate)
            assertEquals(baseline.args, mutated.args)
            assertEquals(baseline.steamAppId, mutated.steamAppId)

            val expectedInactiveIds = mutatedResolved.items
                .filter { it.availability != Availability.Available && it.modified }
                .map { it.spec.id }
                .toSet()
            assertEquals(expectedInactiveIds, mutated.inactive.map { it.spec.id }.toSet())

            val unavailableIds = mutatedResolved.items
                .filter { it.availability != Availability.Available }
                .map { it.spec.id }
                .toSet()
            assertTrue(mutated.env.none { it.origin in unavailableIds })
            assertTrue(mutated.dllOverrides.none { it.origin in unavailableIds })
        }
    }

    @Test
    fun `EffectiveConfig build is deterministic and describe produces well-formed diagnostics`() {
        val gen = Gen.zip(
            SettingsGenerators.resolverScenarioGen(SettingsCatalog.all, alwaysWithGame = true),
            SettingsGenerators.engineEnvGen(),
            Gen.nullable(Gen.long(1L..999_999L), nullProbability = 0.5),
        )

        PropCheck.forAll(
            name = "EffectiveConfig determinism & describe() invariants",
            gen = gen,
            iterations = 250,
        ) { (scenario, engineEnv, detectedAppId) ->
            val resolved = SettingsResolver.resolve(
                specs = SettingsCatalog.all,
                components = scenario.components,
                global = scenario.global,
                game = GameLayer("g1", scenario.gameValues.orEmpty(), scenario.fixes),
            )
            val first = EffectiveConfig.build(resolved, engineEnv, detectedAppId)
            val second = EffectiveConfig.build(resolved, engineEnv, detectedAppId)

            assertEquals(first, second)
            assertEquals(first.envMap(), second.envMap())
            assertEquals(first.describe(), second.describe())

            val text = first.describe()
            val lines = text.lines()
            assertEquals("# env", lines.first())
            assertEquals("", lines.last())
            assertEquals(first.rejectedEnv.isNotEmpty(), "# rejected (engine-owned)" in lines)
            assertEquals(first.args.isNotEmpty(), lines.any { it.startsWith("# args ") })
            assertEquals(first.inactive.isNotEmpty(), lines.any { it.startsWith("# inactive: ") })
        }
    }

    private fun adversarialEnvKeyGen(): Gen<String> = Gen.weighted(
        60 to Gen.elementOf(
            "WINEPREFIX",
            "LD_LIBRARY_PATH",
            "HOME",
            "USER",
            "TMPDIR",
            "WINE_COW_STORE",
            "WINE_ANDROID_VULKAN_HAL",
            "WINE_ANDROID_FRAME_RATE",
            "WINEDLLOVERRIDES",
            "WINEDEBUG",
            "WINEFSYNC",
            "SteamGameId",
            "SteamAppId",
            "LC_ALL",
            "LANG",
            "FEX_DISKCACHE",
            "FEX_SILENTLOG",
            "MESA_SHADER_CACHE_DISABLE",
            "MESA_SHADER_CACHE_MAX_SIZE",
            "WINE_AAUDIO_BUFFER",
            "DXVK_FRAME_RATE",
            "VKD3D_FEATURE_LEVEL",
        ),
        40 to Gen.elementOf("MY_USER_VAR", "GAME_MOD", "CUSTOM_PATH", "FOO_1", "BAR_2", "EXTRA_FLAG"),
    )

    private data class EnvProtectionCase(
        val scenario: SettingsGenerators.ResolverScenario,
        val engineEnv: Map<String, String>,
        val detectedAppId: Long?,
        val userEntries: List<Pair<String, String>>,
    )

    private data class InactiveIsolationCase(
        val components: Set<Component>,
        val availGlobal: Map<String, String>,
        val availGame: Map<String, String>,
        val unavailGlobal: Map<String, String>,
        val unavailGame: Map<String, String>,
    )

    private companion object {
        val FEX_TOGGLES: Map<String, String> = mapOf(
            "fex.tso" to "FEX_TSOENABLED",
            "fex.multiblock" to "FEX_MULTIBLOCK",
            "fex.x87ReducedPrecision" to "FEX_X87REDUCEDPRECISION",
            "fex.vectorTSOEnabled" to "FEX_VECTORTSOENABLED",
            "fex.memcpySetTSOEnabled" to "FEX_MEMCPYSETTSOENABLED",
            "fex.halfBarrierTSOEnabled" to "FEX_HALFBARRIERTSOENABLED",
        )

        val HONEST_AUTO_VARS: Map<String, String> = mapOf(
            "d3d12.featureLevel" to "VKD3D_FEATURE_LEVEL",
            "d3d12.shaderModel" to "VKD3D_SHADER_MODEL",
            "d3d12.raytracing" to "VKD3D_CONFIG",
            "wine.largeAddressAware" to "WINE_LARGE_ADDRESS_AWARE",
        )

        val BASE_ENGINE_ENV: Map<String, String> = linkedMapOf(
            "WINEPREFIX" to "/prefix",
            "LD_LIBRARY_PATH" to "/runtime/lib",
            "HOME" to "/home",
            "USER" to "steamuser",
            "TMPDIR" to "/tmp",
        )
    }
}
