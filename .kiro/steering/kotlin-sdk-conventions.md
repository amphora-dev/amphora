---
title: Kotlin & Android SDK Conventions
inclusion: fileMatch
fileMatchPattern: "**/*.kt"
---

# Kotlin & Android SDK Conventions

## Module Layering & Visibility

- `:sdk` (`app.amphora.sdk.*`): Engine, container (`PrefixStore`), session lifecycle (`SessionController`), library (`GameLibrary`), logs (`LogStore`), and settings (`SettingsCatalog`, `SettingsRepository`, `EffectiveConfig`).
  - Public API classes use explicit visibility (`public` on API types/members).
  - All implementation details (process launch, `SessionActivity`, `SessionService`, `SessionAudio`, `SessionGamepad`, `WindowTree`, `SurfaceHost`, `TarReader`, `Downloader`, `WineBoot`) MUST reside in `app.amphora.sdk.internal.*` and be marked `internal`.
- `:ui` (`app.amphora.ui.*`): Reusable Compose design system (`Theme`, `Color`, `Type`, `Backdrop`, `Buttons`, `Controls`, `Panel`, `Readout`, `Status`, `GameCover`, `Formats`). Must have zero dependency on `:sdk` or `:app`.
- `:app` (`app.amphora.*`): Thin Compose shell consuming only `:sdk` public APIs and `:ui` components. Debug-only automation (`app/src/debug/kotlin/app/amphora/debug/RunActivity.kt`) drives the same SDK APIs used by the UI.

## Formatting & Code Style

- Enforced by Spotless + ktlint `1.7.1` (`intellij_idea` style, 120-character line limit, `.editorconfig`).
- Run `./gradlew spotlessApply` to auto-format before finalizing changes.
- Keep `:sdk` domain logic (`SettingsResolver`, `EffectiveConfig.build`, `Parsing`, `Resolution`, `Game.inferRoot`, `Recipe`) pure JVM with zero Android framework calls so unit tests run directly under `./gradlew :sdk:testDebugUnitTest` without Robolectric.

## `SettingsCatalog` Rules (D6, D15)

When adding or modifying a `SettingSpec` in `sdk/src/main/kotlin/app/amphora/sdk/settings/` (`SettingsCatalog.kt` and `CatalogDirect3d.kt` / `CatalogDisplay.kt` / `CatalogRuntime.kt` / `CatalogSystem.kt`):

1. **Complete metadata**: Provide `group`, `level` (`Basic` / `Advanced` / `Developer`), `scope` (`Global` / `Game` / `Both`), `default`, `targets`, and `SettingDoc(title, summary, rationale, verify)`.
2. **Component gating**: Set `requires = Component.<X>` when a setting depends on an optional runtime component; keep `sdk/src/main/assets/amphora/recipe.json`'s `components` array in lockstep. Mark unimplemented settings with `planned = "..."` so `SettingsResolver.availability()` surfaces them cleanly without dead effects.
3. **Preserve `fexToggle` default-elision**: FEX defaults and per-executable `AppOverrides` (e.g., disabling `X87ReducedPrecision` for Inno Setup `*.tmp`, `setup*.exe`, `unins*.exe`, `*install*.exe`) live in the runtime's `share/fex-emu/Config.json`. In `fexToggle`, **only emit `FEX_<KEY>` when `it != default`**. Emitting default env vars clobbers `Config.json` `AppOverrides` because FEX gives environment variables higher precedence than `AppOverrides`.
4. **Honest `"auto"` semantics**: `"auto"` must mean *do not emit the variable* unless a concrete device rule computes it (never silently pin e.g. `VKD3D_FEATURE_LEVEL=12_1` when `"auto"` is selected).
5. **Engine-owned env protection**: Never maintain a manual denylist for user `wine.env`. `EffectiveConfig.build()` automatically protects `engineEnv.keys + builder.env.keys` and routes collisions to `rejectedEnv`.
6. **Doc sync**: Mirror any catalog addition or default change in `docs/research/13-SETTINGS-CATALOG.md`.

## Bilingual Localization Rules

- **English is the default locale** (`res/values/strings.xml`), with Simplified Chinese in `res/values-zh-rCN/strings.xml` across `:sdk`, `:ui`, and `:app`.
- **Android AAR standard for `:sdk`**: Put localized copy in `sdk/src/main/res/values{,-zh-rCN}/strings.xml` using the `amphora_` resource prefix so third-party AAR consumers can override strings or add locales (`values-ja`, etc.) purely via Android XML with zero Kotlin changes.
- **Dual `@StringRes` + English canonical fallback**: Pure-JVM `:sdk` domain models (`SettingSpec`, `SettingDoc`, `SettingGroup`, `ChoiceOption`, `ValueSource`, `Component`, `BuiltinTool`) carry `@StringRes` IDs (`titleRes`, `summaryRes`, `defaultReasonRes`, `labelRes`) alongside crisp English canonical fallback fields (`title`, `summary`, etc.) so headless diagnostics and `./gradlew :sdk:testDebugUnitTest` stay completely Robolectric-free.
- Never hardcode user-visible Chinese prose in `:app` Compose screens, `:ui` components, or `:sdk` canonical fallback fields; enforce 1:1 XML key and placeholder parity across `:sdk`, `:ui`, and `:app` via unit tests.
- Technical tokens (`DXVK`, `vkd3d-proton`, `Turnip`, `FEX`, `TSO`, `Multiblock`, `UBWC`, `WINEDLLOVERRIDES`, `SteamGameId`, `wineserver`) stay untranslated in both languages.

## Mandatory Verification Gate

Before considering any Kotlin change complete:

```bash
./gradlew spotlessCheck lint testDebugUnitTest assembleDebug
```

For fast inner-loop iteration on `:sdk` logic, run `./gradlew spotlessCheck :sdk:testDebugUnitTest --daemon`, then run the full gate above before finishing. UI or session changes must also be verified on Y700 (`HA262AAH`).
