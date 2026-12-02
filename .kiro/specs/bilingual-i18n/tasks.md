# Implementation Tasks — Bilingual Localization (`en` Default + `zh-rCN`)

## Phase 1: `:sdk` Android AAR Resources & Dual `@StringRes` Models
- [x] **1.1 Create `:sdk` XML string resources** (`sdk/src/main/res/values/strings.xml` in English and `sdk/src/main/res/values-zh-rCN/strings.xml` in Simplified Chinese) using the `amphora_` key prefix for all `:sdk` user-facing strings.
- [x] **1.2 Update `SettingSpec.kt` & `SettingsCatalog.kt`**:
  - Add `@StringRes` IDs (`titleRes`, `summaryRes`, `defaultReasonRes`, `verifyRes`, `labelRes`, `detailRes`) to `SettingDoc`, `ChoiceOption`, `SettingGroup`, `SettingLevel`, and `SettingScope`.
  - Convert canonical fallback fields (`title`, `summary`, `rationale`, `verify`, `label`, `detail`) in `SettingsCatalog.kt` and `SettingSpec.kt` to crisp English so headless diagnostics and pure-JVM unit tests stay Robolectric-free.
- [x] **1.3 Update remaining `:sdk` public & internal models**:
  - Add `@StringRes` IDs + English canonical fallbacks on `ValueSource` (`Resolution.kt`), `Component` (`Recipe.kt`), and `BuiltinTool` (`Game.kt`).
  - Convert validation errors and status text in `Parsing.kt`, `SettingsRepository.kt`, `DeviceInfo.kt`, `RuntimeState.kt`, `RuntimeManager.kt`, `PrefixStore.kt`, `GameLibrary.kt`, `Session.kt`, `SessionController.kt`, and `EffectiveConfig.kt` to canonical English (plus `@StringRes` IDs where displayed directly in UI).
  - Migrate `:wine`-process UI (`SessionOverlay.kt`, `SessionService.kt`, `SessionActivity.kt`, `SessionHost.kt`, `SessionPlanner.kt`, `PrefixTemplates.kt`, `WineBoot.kt`) to resolve strings via `R.string.amphora_*` and wrap base `Context` with the active locale tag from `SessionSpec` / `language.txt`.

## Phase 2: `:ui` Design System Localization
- [x] **2.1 Create `:ui` XML string resources** (`ui/src/main/res/values/strings.xml` and `ui/src/main/res/values-zh-rCN/strings.xml`) and migrate `ui/src/main/kotlin/app/amphora/ui/components/Status.kt` to `stringResource(...)`.
- [ ] **2.2 Localize `ui/src/main/kotlin/app/amphora/ui/format/Formats.kt`** with an explicit `locale: Locale = Locale.getDefault()` parameter and expand `ui/src/test/kotlin/app/amphora/ui/format/FormatsTest.kt` to assert both `Locale.US` and `Locale.SIMPLIFIED_CHINESE`.

## Phase 3: `:app` Resources & In-App Language Switcher
- [x] **3.1 Declare Android per-app locales**: create `app/src/main/res/xml/locales_config.xml` (`en`, `zh-CN`) and wire `android:localeConfig="@xml/locales_config"` in `app/src/main/AndroidManifest.xml`.
- [x] **3.2 Extract all `:app` user-visible strings** across all 24 Kotlin files (`LibraryScreen`, `GameScreen`, `ConfigPanel`, `SettingsScreen`, `SettingEditor`, `SystemScreen`, `AddGameScreen`, `LogsScreen`, `LogScreen`, `RuntimePanel`, `SessionBanner`, `Dialogs`, `LaunchGate`, `Time`, `Clipboard`, `StorageAccess`, `AppGraph`, ViewModels) into `app/src/main/res/values/strings.xml` (English default) and `app/src/main/res/values-zh-rCN/strings.xml` (Simplified Chinese).
- [x] **3.3 Bind `:sdk` `@StringRes` IDs in `:app` Compose screens** (`SettingsScreen`, `SettingEditor`, `ConfigPanel`, `GameScreen`, `LibraryScreen`, `RuntimePanel`) using `stringResource(resId)` with fallback to canonical English fields when `resId == 0`.
- [x] **3.4 Implement `AppLocale` switcher** (`app/src/main/kotlin/app/amphora/shell/AppLocale.kt`):
  - Persist `System` / `English` / `简体中文` in `filesDir/amphora/language.txt`.
  - Synchronize `LocaleManager` on API 33+ and `attachBaseContext()` + `Configuration` on API 30–32 (for both `MainActivity` and `SessionActivity`).
  - Add the Language selector row in `app/src/main/kotlin/app/amphora/system/SystemScreen.kt`.

## Phase 4: Cross-Module XML Parity Tests & Verification
- [ ] **4.1 Add cross-module XML key-parity tests** verifying `values/strings.xml` vs `values-zh-rCN/strings.xml` across **all three modules** (`:sdk`, `:ui`, and `:app`): exact 1:1 key parity, non-blank values, matching printf placeholders (`%1$s`, `%1$d`), `amphora_` prefix on every `:sdk` key, and zero CJK characters in English default XML (excluding the `简体中文` autonym).
- [ ] **4.2 Add pure-JVM `:sdk` contract test** (`sdk/src/test/kotlin/app/amphora/sdk/i18n/SdkStringsContractTest.kt`) asserting non-zero `@StringRes` IDs, non-blank canonical English fallbacks, and zero CJK leakage across `SettingsCatalog`, `SettingSpec`, `Resolution`, `Recipe`, `Game`, `Parsing`, and `SettingsRepository` without Robolectric.
- [x] **4.3 Run full Gradle verification gate**:
  ```bash
  ./gradlew spotlessApply && ./gradlew spotlessCheck lint testDebugUnitTest assembleDebug
  ```
- [ ] **4.4 Verify on Y700 (`HA262AAH`)**: install debug APK, toggle `System → English → 简体中文`, verify zero Chinese leaks in English across Library, Game, Settings, Effective Config, System, Logs, and live `SessionOverlay` + `SessionService` notification, then run `tools/device/smoke.sh`.
