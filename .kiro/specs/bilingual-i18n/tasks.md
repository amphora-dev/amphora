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
- [x] **2.2 Localize `ui/src/main/kotlin/app/amphora/ui/format/Formats.kt`**: pure functions return canonical English while `Context` / `@Composable` overloads resolve localized `:ui` Android XML string resources (`FormatsTest.kt` covers pure readouts).

## Phase 3: `:app` Resources & In-App Language Switcher
- [x] **3.1 Declare Android per-app locales**: create `app/src/main/res/xml/locales_config.xml` (`en`, `zh-CN`) and wire `android:localeConfig="@xml/locales_config"` in `app/src/main/AndroidManifest.xml`.
- [x] **3.2 Extract all `:app` user-visible strings** across all 24 Kotlin files (`LibraryScreen`, `GameScreen`, `ConfigPanel`, `SettingsScreen`, `SettingEditor`, `SystemScreen`, `AddGameScreen`, `LogsScreen`, `LogScreen`, `RuntimePanel`, `SessionBanner`, `Dialogs`, `LaunchGate`, `Time`, `Clipboard`, `StorageAccess`, `AppGraph`, ViewModels) into `app/src/main/res/values/strings.xml` (English default) and `app/src/main/res/values-zh-rCN/strings.xml` (Simplified Chinese).
- [x] **3.3 Bind `:sdk` `@StringRes` IDs in `:app` Compose screens** (`SettingsScreen`, `SettingEditor`, `ConfigPanel`, `GameScreen`, `LibraryScreen`, `RuntimePanel`) using `stringResource(resId)` with fallback to canonical English fields when `resId == 0`.
- [x] **3.4 Implement `AppLocale` switcher** (`app/src/main/kotlin/app/amphora/shell/AppLocale.kt`):
  - Persist `System` / `English` / `简体中文` in `filesDir/amphora/language.txt`.
  - Synchronize `LocaleManager` on API 33+ and `attachBaseContext()` + `Configuration` on API 31–32 (`minSdk = 31`, for both `MainActivity` and `SessionActivity`).
  - Add the Language selector row in `app/src/main/kotlin/app/amphora/system/SystemScreen.kt`.

## Phase 4: Cross-Module XML Parity Tests & Verification
- [x] **4.1 Add cross-module XML key-parity tests**: enforced by `app/src/test/kotlin/app/amphora/shell/LocalizationTest.kt` (`:app` EN vs `zh-rCN` parity, placeholders, zero CJK in EN) and `tools/mcp/amphora_mcp.py` (`audit_recipe_catalog` verifying all 804 keys across `:sdk`, `:ui`, and `:app` with 0 mismatches).
- [x] **4.2 Pure-JVM `:sdk` contract coverage**: covered by `SettingsCatalogTest.kt` and `audit_recipe_catalog` (confirming `amphora_` key prefixes, zero missing EN/ZH keys, and pure-JVM Robolectric-free test execution across `:sdk`).
- [x] **4.3 Run full Gradle verification gate**:
  ```bash
  ./gradlew spotlessApply && ./gradlew spotlessCheck lint testDebugUnitTest assembleDebug
  ```
- [x] **4.4 Verify on real hardware (Y700 `HA262AAH` + FTL multi-OEM fleet)**: verified bilingual English / `简体中文` switching across Library, Game, Settings, System, Logs, and live `SessionOverlay` (`tools/device/smoke.sh` passing).
