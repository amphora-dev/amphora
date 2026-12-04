# Design — Property-Based Testing for Settings, `EffectiveConfig`, `Game.inferRoot`, and `Parsing`

## 1. Test Harness Choice (Zero Dependency Bloat)

`gradle/libs.versions.toml` intentionally keeps test dependencies minimal (`junit4 = "4.13.2"`, `kotlinx-coroutines-test`). Rather than pulling in a second test engine (Kotest/JUnit5/jqwik) that complicates Gradle JUnit4 configuration and slows CI cold starts, we build a crisp ~310-line deterministic PBT micro-harness inside `sdk/src/test/kotlin/app/amphora/sdk/pbt/PropCheck.kt`:

```kotlin
internal object PropCheck {
    const val DEFAULT_ITERATIONS = 250

    fun <T> forAll(
        name: String,
        gen: Gen<T>,
        iterations: Int = DEFAULT_ITERATIONS,
        seed: Long = System.getProperty("amphora.pbt.seed")?.toLongOrNull() ?: 0xA4F0_2026_1130L,
        shrink: (T) -> Sequence<T> = { emptySequence() },
        property: (T) -> Unit,
    )
}
```

### Harness Mechanics
- **Deterministic PRNG**: Uses `kotlin.random.Random(seed)` with per-iteration derived seed (`seed + i * 0x9E3779B97F4A7C15L`).
- **Greedy Shrinking**: On first `AssertionError` or uncaught exception at iteration `i`, repeatedly tests `shrink(failing)` (up to 64 shrink steps) to find the smallest counterexample.
- **Actionable Failure Report**: Prints property name, master seed, iteration index, replay flag (`-Damphora.pbt.seed=...`), original failing input, minimal shrunk counterexample, and original stack trace.
- **Composable Generators (`Gen<T>`)**: `int(range)`, `boolean()`, `elementOf(list)`, `subsetOf(set)`, `string(alphabet, lenRange)`, `listOf(gen, sizeRange)`, `mapOf(keyGen, valGen, sizeRange)`, `flatMap`, `map`, `zip`.

## 2. Generator Design (Domain-Aligned Distributions)

Generic random ASCII strings rarely exercise deep branches in `SettingsResolver` or `Game.inferRoot`. Each domain gets structured generators that mix valid, boundary, and adversarial inputs:

### 2.1 Settings & `EffectiveConfig` Generators (`SettingsGenerators.kt`)
- **`genValueFor(spec: SettingSpec)`**:
  - 60% valid non-default values (available choice keys, toggled `ON`/`OFF`, valid resolutions / DLL overrides / env lines / positive Steam AppIDs).
  - 20% `spec.default` (specifically exercises default-elision and `modified == false`).
  - 20% invalid values (unknown choice keys, unavailable choice keys like `wined3d` / `d7vk`, malformed resolution `1281x720`, unbalanced quotes `"--foo`, bad DLL mode `d3d11=x`, invalid env line `123BAD=1`).
- **`genLayerMaps(specs)`**: Generates `global`, `gameValues`, and `fixes: List<GameFix>` (0–3 matching fixes with overlapping keys to verify `lastOrNull` tie-breaking in `SettingsResolver.resolve`).
- **`genEngineEnv()`**: Mixes real Amphora engine variables (`WINEPREFIX`, `WINE_COW_STORE`, `WINE_ANDROID_VULKAN_HAL`, `FEX_APP_CONFIG_LOCATION`, `MESA_SHADER_CACHE_DIR`) with synthetic keys, plus colliding user `wine.env` entries to stress `EffectiveConfig.build()`'s protection boundary.
- **`genComponents()`**: Random subsets of `Component.entries.toSet()` (always testing empty set, full set, and single-component-missing sets).

### 2.2 `Game.inferRoot` & `Parsing` Generators (inside `pbt/GameRootPropertyTest.kt` & `pbt/ParsingResolutionPropertyTest.kt`)
- **Pure-path generator**: Combines a storage prefix (`/storage/emulated/0/Download`, `/sdcard/Games`, `/data/local/tmp`), a non-stop game folder (`CyberGame`, `MyApp 2026`, `GravityMark`), 0–4 binary subdirectories drawn from `Game.binaryDirNames` with randomized casing (`Bin`, `WIN64`, `Binaries`, `x64`, `Shipping`), and an executable name (`game.exe`, `Launch.EXE`).
- **Storage-stop adversarial generator**: Places executables directly inside `/storage/emulated/0/Download/bin/game.exe` or `/sdcard/Games/x64/game.exe` to verify `canClimbTo()` halts before climbing into `Download` or `Games`.
- **Filesystem-backed Unreal generator** (using JUnit `TemporaryFolder`): Creates `<tmp>/<GameRoot>/<Project>/Binaries/Win64/Game.exe` with and without a sibling `<tmp>/<GameRoot>/Engine/` directory (testing mixed case `engine/` vs `Engine/` and regular file `Engine` vs directory `Engine/`).

### 2.3 `Parsing` Generators (inside `pbt/ParsingResolutionPropertyTest.kt`)
- **Valid `Resolution` generator**: `width = 8 * nextInt(80, 481)` (`640..3840`), `height = 2 * nextInt(180, 1081)` (`360..2160`), separator ∈ `{"x", "X", "×"}`, random leading/trailing/inner spaces.
- **Invalid `Resolution` generator**: Odd width (`% 8 != 0`), odd height (`% 2 != 0`), out-of-range (`632x720`, `3848x720`, `1280x358`, `1280x2162`), garbage tokens.
- **DLL override generator**: Valid names `[A-Za-z0-9_.\-*]+` (with optional `.dll` / `.DLL` suffix and comma-grouped names `d3d10,d3d11=n,b`) + adversarial malformed modes (`foo=x`, `=n`, `bad name=b`).
- **CLI args generator**: Plain tokens, single-quoted tokens containing spaces and double quotes, double-quoted tokens containing spaces and single quotes, plus deliberately unbalanced quote strings.
- **Env lines generator**: Valid `[A-Za-z_][A-Za-z0-9_]*=value` (including values containing `=`, spaces, empty values) interleaved with `# comments` and blank lines, plus invalid names (`9VAR=1`, `NO_EQUALS`, `=val`).

## 3. Property Test Suite Layout

All tests live under `sdk/src/test/kotlin/app/amphora/sdk/pbt/`:

1. `PropCheck.kt` & `PropCheckTest.kt` — deterministic seeded generator + shrinker + JUnit4 assertion bridge (`~310 lines`) and harness self-tests.
2. `SettingsGenerators.kt` — domain-aligned generators for `SettingsCatalog`, layer maps, engine env, and `Component` subsets.
3. `SettingsResolverPropertyTest.kt` — R1.1–R1.6 (4-tier lattice precedence, invalid fallback + recording, scope isolation, determinism/idempotence, `fixOverridesGlobal` biconditional, `Availability` gating).
4. `EffectiveConfigPropertyTest.kt` — R2.1–R2.5 (`fexToggle` default-elision vs non-default emission, engine/setting env protection + `rejectedEnv` disjointness, inactive settings zero side-effects, honest `"auto"` non-emission, `describe()` non-crashing).
5. `GameRootPropertyTest.kt` — R3.1–R3.5 (ancestor containment, binary-subdir climbing, storage-stop barrier, fixed-point idempotence, Unreal `Engine/` sibling probe).
6. `ParsingResolutionPropertyTest.kt` — R4.1–R4.5 (`Resolution` parse/resolve round-trip & orientation symmetry, DLL overrides normalization round-trip, `splitArgs` quote balance & token preservation, `parseEnvOrNull` comment/value preservation).

## 4. Integration with Existing Tests & CI

- Runs automatically as part of `./gradlew :sdk:testDebugUnitTest` and the `kotlin-quality-gate` Kiro hook (`sdk/build.gradle.kts` forwards `-Damphora.pbt.seed` to the forked JUnit JVM).
- With 250 iterations × 33 properties (~8,000+ generated cases total), total execution time stays under 1.0 second (`~0.86s`) on JVM.
- Zero changes to production `:sdk` public APIs; only accesses `internal` test targets (`SettingsResolver`, `EffectiveConfig.build`, `parseDllOverridesOrNull`, `parseEnvOrNull`) already visible inside `:sdk` tests.
