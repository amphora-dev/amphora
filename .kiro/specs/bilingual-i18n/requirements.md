# Requirements — Bilingual Localization (`en` Default + `zh-rCN`)

## 1. Overview

Amphora currently embeds Simplified Chinese UI copy directly inside Kotlin source files across `:app` (24 files), `:sdk` (21 files), and `:ui` (2 files), with `app/src/main/res/values/strings.xml` containing only `app_name`. To serve international users and third-party AAR integrators without losing native Simplified Chinese fidelity, Amphora requires standard Android resource-based bilingual support across `:sdk`, `:ui`, and `:app` with **English (`en`) as the default locale**, **Simplified Chinese (`zh-rCN`)** as a complete sibling locale, an **in-app language switcher**, and **Robolectric-free pure-JVM testability** across `:sdk`.

## 2. EARS Requirements

### Requirement 1 — Standard Android XML Resources & Parity (`:sdk`, `:ui`, `:app`)
- **R1.1** THE SYSTEM SHALL provide English (`res/values/strings.xml`) as the default/fallback language across `:sdk`, `:ui`, and `:app`, with `:sdk` string keys prefixed with `amphora_` to prevent resource-name collisions in third-party AAR host apps.
- **R1.2** THE SYSTEM SHALL provide complete Simplified Chinese translations (`res/values-zh-rCN/strings.xml`) in `:sdk`, `:ui`, and `:app` with exact 1:1 key parity and format-placeholder parity against each module's default English `values/strings.xml`.
- **R1.3** WHEN the active locale is English (`en`), THE SYSTEM SHALL render zero hardcoded CJK characters (`[\u4e00-\u9fff]`) in any user-visible screen, dialog, notification, validation error, or settings readout (excluding explicit language autonyms such as `简体中文` in the language picker and user-supplied game titles/paths).
- **R1.4** THE SYSTEM SHALL preserve technical identifiers verbatim in both English and Simplified Chinese: `Amphora`, `Wine`, `FEX`, `DXVK`, `vkd3d-proton`, `Turnip`, `Zink`, `KGSL`, `UBWC`, `AAudio`, `TSO`, `Multiblock`, `x87`, `DPI`, `Vulkan`, `Direct3D`, `OpenGL`, `fsync`, `wineserver`, `SteamGameId`, `WINEDLLOVERRIDES`, `dxvk.conf`, `LogPixels`, `XInput`, `DirectInput 8`.

### Requirement 2 — In-App Language Switcher (`System / English / 简体中文`)
- **R2.1** THE SYSTEM SHALL expose a global language preference (`System`, `English`, `简体中文`) in the `:app` System UI (`app/src/main/kotlin/app/amphora/system/SystemScreen.kt`).
- **R2.2** WHEN the user selects `System`, THE SYSTEM SHALL follow the Android device's current primary locale, selecting Simplified Chinese when the locale language is `zh` and English for all other locales.
- **R2.3** WHEN the user selects `English` or `简体中文`, THE SYSTEM SHALL persist the preference across cold app restarts and apply it consistently to both the `:app` process and the `:wine` session process (`SessionActivity`, `SessionOverlay`, `SessionService` foreground notification) without requiring device-wide language changes.
- **R2.4** WHEN the user changes the in-app language preference, THE SYSTEM SHALL apply the new locale to active Compose screens and Android resource-backed SDK metadata (`SettingsCatalog`, `SettingGroup`, `ValueSource`, `BuiltinTool`, `Component`) without corrupting an active Wine session.
- **R2.5** WHERE the device runs Android 13+ (API 33+), THE SYSTEM SHALL synchronize the per-app locale with Android's `LocaleManager` (and declare supported locales via `locales_config.xml`), WHILE on Android 11–12 (API 30–32) THE SYSTEM SHALL apply the persisted locale override via `Context.createConfigurationContext()` in `attachBaseContext()` and `Locale.setDefault()`.

### Requirement 3 — Android AAR `@StringRes` + Pure-JVM Canonical English Fallback (`:sdk`)
- **R3.1** THE SYSTEM SHALL keep `:sdk` domain logic (`SettingsCatalog`, `SettingSpec`, `SettingsResolver`, `SettingsRepository`, `EffectiveConfig`, `Parsing`, `Resolution`, `Recipe`, `Game`) completely executable on the pure JVM under `./gradlew :sdk:testDebugUnitTest` with zero dependency on Android `Resources`, `Context`, or Robolectric.
- **R3.2** THE SYSTEM SHALL expose `@StringRes` resource IDs (`titleRes`, `summaryRes`, `defaultReasonRes` / `rationaleRes`, `verifyRes`, `labelRes`, `detailRes`, etc.) referencing `sdk/src/main/res/values/strings.xml` (`amphora_*`) on `:sdk` domain models (`SettingSpec`, `SettingDoc`, `ChoiceOption`, `SettingGroup`, `SettingLevel`, `SettingScope`, `ValueSource`, `Component`, `BuiltinTool`), alongside crisp English canonical fallback fields (`title`, `summary`, `rationale`, `label`, etc.) for headless diagnostics and Robolectric-free JVM unit tests.
- **R3.3** WHEN a third-party AAR consumer wants to customize copy or add a new locale (e.g., `values-ja/strings.xml`), THE SYSTEM SHALL allow full localization purely through standard Android XML resource overlays with zero Kotlin code changes.
- **R3.4** THE SYSTEM SHALL preserve `SettingsCatalog.kt` as the single source of truth (D6): default values, validation logic, component gates, and `ConfigBuilder` effects SHALL NOT be duplicated per language.

### Requirement 4 — `:ui` Design System Decoupling
- **R4.1** THE SYSTEM SHALL keep `:ui` (`app.amphora.ui.components.Status`, `app.amphora.ui.format.Formats`) free of dependencies on `:sdk` and `:app`.
- **R4.2** WHEN `:ui` formats human-readable byte sizes, durations, relative timestamps, or status badges (`Formats.kt`, `Status.kt`), THE SYSTEM SHALL source UI labels from `ui/src/main/res/values{,-zh-rCN}/strings.xml` and respect the active locale (or an explicit `Locale` parameter for pure-JVM tests in `FormatsTest.kt`).

### Requirement 5 — Automated Cross-Module XML Parity & Leakage Verification
- **R5.1** THE SYSTEM SHALL include pure-JVM unit tests verifying that:
  1. Across **all three modules** (`:sdk`, `:ui`, and `:app`), `src/main/res/values/strings.xml` and `src/main/res/values-zh-rCN/strings.xml` contain the exact same set of string keys, non-blank values, and matching format specifiers (`%1$s`, `%1$d`, etc.).
  2. Every key in `sdk/src/main/res/values/strings.xml` uses the `amphora_` prefix.
  3. No English `values/strings.xml` entry (excluding explicit autonyms such as `简体中文`) and no canonical English fallback field or validation message in `:sdk` contains CJK characters (`[\u4e00-\u9fff]`).
  4. Every `SettingSpec`, `ChoiceOption`, `SettingGroup`, `SettingLevel`, `SettingScope`, `ValueSource`, `Component`, and `BuiltinTool` has non-zero `@StringRes` IDs (where applicable) and non-blank English canonical fallback text.
- **R5.2** THE SYSTEM SHALL pass `./gradlew spotlessCheck lint testDebugUnitTest assembleDebug` with zero Android Lint `MissingTranslation` or `ExtraTranslation` errors.
