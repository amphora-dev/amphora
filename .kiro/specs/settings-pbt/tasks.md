# Implementation Tasks — Property-Based Testing (`settings-pbt`)

## Phase 1: Deterministic PBT Micro-Harness
- [x] **1.1 Create `sdk/src/test/kotlin/app/amphora/sdk/pbt/PropCheck.kt`**:
  - Implement `Gen<T>` combinators (`int`, `boolean`, `elementOf`, `subsetOf`, `string`, `listOf`, `mapOf`, `map`, `flatMap`, `zip`).
  - Implement `PropCheck.forAll(...)` with deterministic seed (`-Damphora.pbt.seed` override), greedy shrinking (up to 64 steps), and copy-pasteable failure diagnostics.
- [x] **1.2 Self-test the harness** (`sdk/src/test/kotlin/app/amphora/sdk/pbt/PropCheckTest.kt`): verify deterministic replay with identical seed and confirm shrinking reduces a synthetic failing list/integer to its minimal counterexample.

## Phase 2: `SettingsResolver` & `EffectiveConfig` Properties
- [x] **2.1 Create `sdk/src/test/kotlin/app/amphora/sdk/pbt/SettingsResolverPropertyTest.kt`** covering R1.1–R1.6:
  - 4-tier precedence lattice (`Default < Global < Fix < Game`) across all `SettingsCatalog.all` specs.
  - Invalid values at any layer are recorded in `ResolvedSetting.invalid` and never win.
  - Out-of-scope values (`Global`-only in game/fix layer, `Game`-only in global layer) are silently ignored.
  - Determinism and fixed-point idempotence of resolution.
  - Exact biconditional for `fixOverridesGlobal`.
  - `Availability.NeedsComponent` and `Availability.Planned` invariants under arbitrary `recipe.components` subsets.
- [x] **2.2 Create `sdk/src/test/kotlin/app/amphora/sdk/pbt/EffectiveConfigPropertyTest.kt`** covering R2.1–R2.5:
  - `fexToggle` default-elision invariant: default values NEVER emit `FEX_*` env vars; non-default values ALWAYS emit `FEX_<KEY>=0|1` when `Component.Fex` is present.
  - Engine + setting env protection invariant: arbitrary `wine.env` entries colliding with `engineEnv` or setting-generated env vars NEVER overwrite them and ALWAYS appear in `rejectedEnv`.
  - Unavailable settings (`NeedsComponent` / `Planned`) never mutate `env`, `dllOverrides`, or desktop fields, and modified ones appear in `inactive`.
  - Honest `"auto"` invariant for `d3d12.featureLevel`, `d3d12.shaderModel`, `d3d12.raytracing`, and `wine.largeAddressAware`.

## Phase 3: `Game.inferRoot` & `Parsing` Properties
- [x] **3.1 Create `sdk/src/test/kotlin/app/amphora/sdk/pbt/GameRootPropertyTest.kt`** covering R3.1–R3.5:
  - Ancestor containment invariant for arbitrary nested Unix paths.
  - Mixed-case binary subdirectory climbing (`bin`, `bin64`, `x64`, `Binaries/Win64`, `Shipping`, etc.).
  - Shared storage barrier invariant (`storage`, `emulated`, `0`, `sdcard`, `Download`, `Downloads`, `Games`, `Documents` never become `D:`).
  - Fixed-point idempotence (`inferRoot(File(root, "game.exe")) == root`).
  - `TemporaryFolder`-backed Unreal Engine `<Root>/<Project>/Binaries/Win64/` rule with/without sibling `Engine/` directory (and non-directory `Engine` file negative case).
- [x] **3.2 Create `sdk/src/test/kotlin/app/amphora/sdk/pbt/ParsingResolutionPropertyTest.kt`** covering R4.1–R4.5:
  - `Resolution.parse()` round-trip across separators (`x`/`X`/`×`) and whitespace; invalid width/height/alignment rejection via `checkResolution()`.
  - `Resolution.resolve("screen", ...)` bounds (`960..1920`, `% 8 == 0`, `height == 720`) and portrait/landscape rotation symmetry.
  - `parseDllOverridesOrNull()` normalization round-trip (`.dll` stripping, case folding, comma-grouped entries) and malformed rejection.
  - `splitArgs()` quote-preservation round-trip and unbalanced-quote `null` guarantee.
  - `parseEnvOrNull()` comment/blank-line/embedded-`=` preservation and invalid-identifier rejection.

## Phase 4: Verification & Performance Check
- [x] **4.1 Run Spotless + `:sdk` unit tests and time the PBT suite**:
  ```bash
  ./gradlew spotlessApply && ./gradlew spotlessCheck :sdk:testDebugUnitTest
  ```
- [x] **4.2 Verify full repository gate**:
  ```bash
  ./gradlew spotlessCheck lint testDebugUnitTest assembleDebug
  ```
- [x] **4.3 Confirm PBT suite runtime is < 3 seconds** (`0.86s` across 33 properties) in the Gradle test report and verify deterministic replay with `-Damphora.pbt.seed=<seed>` (wired in `sdk/build.gradle.kts` `tasks.withType<Test>`).
