package app.amphora.sdk.pbt

import app.amphora.sdk.engine.Component
import app.amphora.sdk.engine.FixMatch
import app.amphora.sdk.engine.GameFix
import app.amphora.sdk.settings.Availability
import app.amphora.sdk.settings.ChoiceOption
import app.amphora.sdk.settings.GameLayer
import app.amphora.sdk.settings.SettingDoc
import app.amphora.sdk.settings.SettingGroup
import app.amphora.sdk.settings.SettingLevel
import app.amphora.sdk.settings.SettingScope
import app.amphora.sdk.settings.SettingSpec
import app.amphora.sdk.settings.SettingType
import app.amphora.sdk.settings.SettingsCatalog
import app.amphora.sdk.settings.SettingsResolver
import app.amphora.sdk.settings.ValueSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Property-based tests for [SettingsResolver] verifying the D15 4-tier override lattice
 * (`recipeDefault < global < gameFix < perGame`), validation fallback, scope isolation,
 * determinism/idempotence, `fixOverridesGlobal`, and `Availability` gating (R1.1–R1.6).
 */
class SettingsResolverPropertyTest {
    @Test
    fun `four-tier precedence lattice and invalid fallback hold across full catalog`() {
        PropCheck.forAll(
            name = "R1.1+R1.2 4-tier precedence lattice & invalid fallback",
            gen = SettingsGenerators.resolverScenarioGen(SettingsCatalog.all),
            iterations = 300,
            shrink = SettingsGenerators.resolverScenarioShrink,
        ) { scenario ->
            val gameLayer = scenario.gameValues?.let { GameLayer("game-pbt", it, scenario.fixes) }
            val resolved = SettingsResolver.resolve(
                specs = SettingsCatalog.all,
                components = scenario.components,
                global = scenario.global,
                game = gameLayer,
            )

            assertEquals(gameLayer?.gameId, resolved.gameId)
            assertEquals(SettingsCatalog.all.map { it.id }, resolved.items.map { it.spec.id })

            for (item in resolved.items) {
                val spec = item.spec
                assertNull(
                    "Resolved value '${item.value}' for ${spec.id} must always pass validation",
                    spec.type.validate(item.value),
                )

                val expectedInvalid = mutableListOf<ValueSource>()
                val validGlobal = if (spec.scope.global) {
                    scenario.global[spec.id]?.let { raw ->
                        if (spec.type.validate(raw) == null) {
                            raw
                        } else {
                            expectedInvalid += ValueSource.Global
                            null
                        }
                    }
                } else {
                    null
                }
                val matchingFix = if (gameLayer != null && spec.scope.game) {
                    gameLayer.fixes.lastOrNull { spec.id in it.values }
                } else {
                    null
                }
                val validFix = matchingFix?.values?.get(spec.id)?.let { raw ->
                    if (spec.type.validate(raw) == null) {
                        raw
                    } else {
                        expectedInvalid += ValueSource.Fix(matchingFix)
                        null
                    }
                }
                val validGame = if (gameLayer != null && spec.scope.game) {
                    gameLayer.values[spec.id]?.let { raw ->
                        if (spec.type.validate(raw) == null) {
                            raw
                        } else {
                            expectedInvalid += ValueSource.Game
                            null
                        }
                    }
                } else {
                    null
                }

                val (expectedValue, expectedSource) = when {
                    validGame != null -> validGame to ValueSource.Game
                    matchingFix != null && validFix != null -> validFix to ValueSource.Fix(matchingFix)
                    validGlobal != null -> validGlobal to ValueSource.Global
                    else -> spec.default to ValueSource.Default
                }

                assertEquals("value mismatch for ${spec.id}", expectedValue, item.value)
                assertEquals("source mismatch for ${spec.id}", expectedSource, item.source)
                assertEquals("globalValue mismatch for ${spec.id}", validGlobal, item.globalValue)
                assertEquals("gameValue mismatch for ${spec.id}", validGame, item.gameValue)
                assertEquals("fix mismatch for ${spec.id}", matchingFix, item.fix)
                assertEquals("invalid layers mismatch for ${spec.id}", expectedInvalid, item.invalid)
                assertEquals("modified mismatch for ${spec.id}", expectedSource != ValueSource.Default, item.modified)

                val expectedVisible =
                    spec.visibleWhen?.let { (depId, depVal) -> resolved.value(depId) == depVal } ?: true
                assertEquals("visible() mismatch for ${spec.id}", expectedVisible, resolved.visible(spec))
            }
        }
    }

    @Test
    fun `global-only settings are completely immune to per-game overrides and fixes`() {
        val globalSpecs = SettingsCatalog.all.filter { it.scope == SettingScope.Global } + syntheticGlobalSpecs()
        val gen = SettingsGenerators.resolverScenarioGen(specs = globalSpecs, alwaysWithGame = true)

        PropCheck.forAll(
            name = "R1.3 GlobalOnly scope immunity",
            gen = gen,
            iterations = 250,
            shrink = SettingsGenerators.resolverScenarioShrink,
        ) { scenario ->
            val withGameNoise = SettingsResolver.resolve(
                specs = globalSpecs,
                components = scenario.components,
                global = scenario.global,
                game = GameLayer("g1", scenario.gameValues.orEmpty(), scenario.fixes),
            )
            val withoutGameNoise = SettingsResolver.resolve(
                specs = globalSpecs,
                components = scenario.components,
                global = scenario.global,
                game = GameLayer("g1", emptyMap(), emptyList()),
            )

            assertEquals(withoutGameNoise, withGameNoise)
            for (item in withGameNoise.items) {
                assertNull("${item.spec.id} must ignore gameValue", item.gameValue)
                assertNull("${item.spec.id} must ignore fix", item.fix)
                assertTrue(
                    "${item.spec.id} source must be Default or Global, was ${item.source}",
                    item.source == ValueSource.Default || item.source == ValueSource.Global,
                )
                assertTrue(
                    "${item.spec.id} invalid list must not include Game or Fix",
                    item.invalid.none { it == ValueSource.Game || it is ValueSource.Fix },
                )
            }
        }
    }

    @Test
    fun `game-only settings are completely immune to global overrides`() {
        val gameOnlySpecs = SettingsCatalog.all.filter { it.scope == SettingScope.Game }
        val gen = SettingsGenerators.resolverScenarioGen(specs = gameOnlySpecs)

        PropCheck.forAll(
            name = "R1.3 GameOnly scope immunity",
            gen = gen,
            iterations = 250,
            shrink = SettingsGenerators.resolverScenarioShrink,
        ) { scenario ->
            val layer = scenario.gameValues?.let { GameLayer("g1", it, scenario.fixes) }
            val withGlobalNoise = SettingsResolver.resolve(gameOnlySpecs, scenario.components, scenario.global, layer)
            val withoutGlobalNoise = SettingsResolver.resolve(gameOnlySpecs, scenario.components, emptyMap(), layer)

            assertEquals(withoutGlobalNoise, withGlobalNoise)
            for (item in withGlobalNoise.items) {
                assertNull("${item.spec.id} must ignore globalValue", item.globalValue)
                assertFalse("${item.spec.id} must never resolve to Global", item.source == ValueSource.Global)
                assertFalse("${item.spec.id} must not record Global invalid", ValueSource.Global in item.invalid)
            }
        }
    }

    @Test
    fun `resolution is deterministic and idempotent when re-applying resolved values`() {
        PropCheck.forAll(
            name = "R1.4 determinism and idempotence",
            gen = SettingsGenerators.resolverScenarioGen(SettingsCatalog.all, alwaysWithGame = true),
            iterations = 250,
            shrink = SettingsGenerators.resolverScenarioShrink,
        ) { scenario ->
            val layer = GameLayer("g1", scenario.gameValues.orEmpty(), scenario.fixes)
            val first = SettingsResolver.resolve(SettingsCatalog.all, scenario.components, scenario.global, layer)
            val second = SettingsResolver.resolve(SettingsCatalog.all, scenario.components, scenario.global, layer)
            assertEquals("resolve must be deterministic", first, second)

            // Re-applying accepted gameValue entries preserves every resolved value and source.
            val cleanGameValues = first.items
                .filter { it.gameValue != null }
                .associate { it.spec.id to it.gameValue!! }
            val cleanGlobalValues = first.items
                .filter { it.globalValue != null }
                .associate { it.spec.id to it.globalValue!! }
            val reappliedClean = SettingsResolver.resolve(
                SettingsCatalog.all,
                scenario.components,
                cleanGlobalValues,
                GameLayer("g1", cleanGameValues, scenario.fixes),
            )
            for (spec in SettingsCatalog.all) {
                assertEquals(first[spec.id].value, reappliedClean[spec.id].value)
                assertEquals(first[spec.id].source, reappliedClean[spec.id].source)
                assertEquals(first[spec.id].globalValue, reappliedClean[spec.id].globalValue)
                assertEquals(first[spec.id].gameValue, reappliedClean[spec.id].gameValue)
                assertEquals(first[spec.id].fix, reappliedClean[spec.id].fix)
            }

            // Fixed-point idempotence: writing every scope.game resolved value into game.values yields same values.
            val pinnedGameValues = first.items
                .filter { it.spec.scope.game }
                .associate { it.spec.id to it.value }
            val fixedPoint = SettingsResolver.resolve(
                SettingsCatalog.all,
                scenario.components,
                scenario.global,
                GameLayer("g1", pinnedGameValues, scenario.fixes),
            )
            for (spec in SettingsCatalog.all) {
                assertEquals(
                    "fixed-point value changed for ${spec.id}",
                    first[spec.id].value,
                    fixedPoint[spec.id].value,
                )
            }
        }
    }

    @Test
    fun `override lattice is monotonic across tiers`() {
        val bothSpecs = SettingsCatalog.all.filter { spec ->
            spec.scope == SettingScope.Both && SettingsGenerators.validNonDefaultGen(spec) != null
        }
        val gen = Gen.elementOf(bothSpecs).flatMap { spec ->
            val vGen = SettingsGenerators.valueFor(spec, allowInvalid = false)
            Gen.zip(Gen.constant(spec), vGen, vGen, vGen) { s, gVal, fixVal, gameVal ->
                MonotonicityCase(s, gVal, fixVal, gameVal)
            }
        }

        PropCheck.forAll(
            name = "D15 lattice monotonicity",
            gen = gen,
            iterations = 250,
        ) { c ->
            val fix = GameFix(FixMatch(exeName = "game.exe"), mapOf(c.spec.id to c.fixVal), "reason", "pbt")
            val components = Component.entries.toSet()

            // Adding a Global override never alters an existing valid Fix winner.
            val fixOnly = SettingsResolver.resolve(
                listOf(c.spec),
                components,
                emptyMap(),
                GameLayer("g1", emptyMap(), listOf(fix)),
            ).items.single()
            val globalPlusFix = SettingsResolver.resolve(
                listOf(c.spec),
                components,
                mapOf(c.spec.id to c.globalVal),
                GameLayer("g1", emptyMap(), listOf(fix)),
            ).items.single()
            assertEquals(fixOnly.value, globalPlusFix.value)
            assertEquals(ValueSource.Fix(fix), globalPlusFix.source)

            // Adding Global and/or Fix overrides never alters an existing valid Game winner.
            val gameOnly = SettingsResolver.resolve(
                listOf(c.spec),
                components,
                emptyMap(),
                GameLayer("g1", mapOf(c.spec.id to c.gameVal), emptyList()),
            ).items.single()
            val allLayers = SettingsResolver.resolve(
                listOf(c.spec),
                components,
                mapOf(c.spec.id to c.globalVal),
                GameLayer("g1", mapOf(c.spec.id to c.gameVal), listOf(fix)),
            ).items.single()
            assertEquals(gameOnly.value, allLayers.value)
            assertEquals(ValueSource.Game, allLayers.source)
        }
    }

    @Test
    fun `fixOverridesGlobal biconditional holds across all combinations`() {
        PropCheck.forAll(
            name = "R1.5 fixOverridesGlobal biconditional",
            gen = SettingsGenerators.resolverScenarioGen(SettingsCatalog.all, alwaysWithGame = true),
            iterations = 300,
            shrink = SettingsGenerators.resolverScenarioShrink,
        ) { scenario ->
            val resolved = SettingsResolver.resolve(
                specs = SettingsCatalog.all,
                components = scenario.components,
                global = scenario.global,
                game = GameLayer("g1", scenario.gameValues.orEmpty(), scenario.fixes),
            )
            for (item in resolved.items) {
                val expected = item.source is ValueSource.Fix &&
                    item.globalValue != null &&
                    item.globalValue != item.value
                assertEquals("fixOverridesGlobal mismatch for ${item.spec.id}", expected, item.fixOverridesGlobal)
            }
        }
    }

    @Test
    fun `availability prioritizes missing component before planned status regardless of overrides`() {
        PropCheck.forAll(
            name = "R1.6 Availability gating",
            gen = SettingsGenerators.resolverScenarioGen(SettingsCatalog.all),
            iterations = 250,
            shrink = SettingsGenerators.resolverScenarioShrink,
        ) { scenario ->
            val layer = scenario.gameValues?.let { GameLayer("g1", it, scenario.fixes) }
            val resolved = SettingsResolver.resolve(SettingsCatalog.all, scenario.components, scenario.global, layer)

            for (item in resolved.items) {
                val spec = item.spec
                val expected = when {
                    spec.requires != null && spec.requires !in scenario.components ->
                        Availability.NeedsComponent(spec.requires)
                    spec.planned != null -> Availability.Planned(spec.planned)
                    else -> Availability.Available
                }
                assertEquals("availability mismatch for ${spec.id}", expected, item.availability)
                assertEquals(expected, SettingsResolver.availability(spec, scenario.components))
            }
        }
    }

    private data class MonotonicityCase(
        val spec: SettingSpec,
        val globalVal: String,
        val fixVal: String,
        val gameVal: String,
    )

    private fun syntheticGlobalSpecs(): List<SettingSpec> = listOf(
        SettingSpec(
            id = "pbt.globalChoice",
            group = SettingGroup.Display,
            level = SettingLevel.Basic,
            type = SettingType.Choice(listOf("a", "b", "c").map { ChoiceOption(it, it.uppercase()) }),
            default = "a",
            scope = SettingScope.Global,
            doc = SettingDoc("Global Choice", null, "s", 0, "r", 0),
            targets = listOf("t"),
        ),
        SettingSpec(
            id = "pbt.globalToggle",
            group = SettingGroup.Display,
            level = SettingLevel.Basic,
            type = SettingType.Toggle,
            default = SettingType.Toggle.OFF,
            scope = SettingScope.Global,
            doc = SettingDoc("Global Toggle", null, "s", 0, "r", 0),
            targets = listOf("t"),
        ),
    )
}
