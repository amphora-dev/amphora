# Design — Bilingual Localization (`en` Default + `zh-rCN`)

## 1. Architectural Rationale (Android AAR Gold Standard)

1. **Idiomatic AAR localization without Kotlin locale tables**: `:sdk` is designed for distribution as an Android AAR (D2, D8). Storing translations inside Kotlin data classes (`L10nText(en, zh)`) hardcodes a closed set of languages and prevents downstream host apps from overriding copy or contributing `values-ja` / `values-ko` / `values-de` via Android's resource merger. Standard Android XML resources (`values/strings.xml` + `values-zh-rCN/strings.xml`) with an `amphora_` prefix solve this natively.
2. **Robolectric-free pure-JVM `:sdk` unit tests**: `sdk/src/test/kotlin` runs 234+ JUnit 4 tests directly on the JVM with zero `Context` or Robolectric. Domain models carry both `@StringRes` IDs (`titleRes`, `summaryRes`, `defaultReasonRes`, `labelRes`, etc.) **and** crisp English canonical fallback fields (`title`, `summary`, `rationale`, `label`, etc.). Compose UI and Android activities resolve `@StringRes` via `stringResource(...)` / `context.getString(...)`; headless diagnostics (`EffectiveConfig.describe()`, logs) and JVM tests read the canonical English fields directly.
3. **No AppCompat bloat**: `app/build.gradle.kts` uses `androidx.activity:activity-compose` (`ComponentActivity`) with `minSdk = 30`. A focused `AppLocale` helper handles API 33+ `LocaleManager` and API 30–32 `Context.createConfigurationContext()` cleanly without pulling `androidx.appcompat`.
4. **Multi-process consistency (`:wine` process)**: `SessionActivity`, `SessionOverlay`, and `SessionService` run in `android:process=":wine"`. Persisting the selected language tag in a file (`filesDir/amphora/language.txt`) and passing it via `SessionSpec` guarantees the `:wine` process wraps its base `Context` with the identical `Locale` for Compose overlay strings and foreground service notifications.

## 2. `:sdk` Resource & Domain Model Design

### 2.1 Namespaced AAR String Resources

- `sdk/src/main/res/values/strings.xml`: Canonical English strings for every `:sdk` UI-facing item, strictly prefixed with `amphora_` (e.g., `amphora_setting_display_framerate_title`, `amphora_group_display_title`, `amphora_source_fix`, `amphora_tool_notepad_title`, `amphora_session_notification_running`).
- `sdk/src/main/res/values-zh-rCN/strings.xml`: Exact 1:1 Simplified Chinese translations with matching `amphora_` keys and identical format specifiers.
- Add `resourcePrefix = "amphora_"` in `sdk/build.gradle.kts` (optional Lint guard) so Android Lint enforces namespace hygiene automatically.

### 2.2 Dual `@StringRes` + English Canonical Fallback Models

Every user-facing `:sdk` model exposes Android `@StringRes` IDs for localized UI rendering alongside canonical English strings for headless/JVM use:

- **`SettingDoc`** (`SettingSpec.kt`):
  ```kotlin
  public data class SettingDoc(
      val title: String,
      val summary: String,
      val rationale: String,
      val verify: String? = null,
      @StringRes val titleRes: Int = 0,
      @StringRes val summaryRes: Int = 0,
      @StringRes val defaultReasonRes: Int = 0,
      @StringRes val verifyRes: Int = 0,
  )
  ```
- **`ChoiceOption`**, **`SettingGroup`**, **`SettingLevel`**, **`SettingScope`** (`SettingSpec.kt`):
  - Add `@StringRes val labelRes: Int` (and `detailRes` / `titleRes` / `summaryRes` where applicable) alongside English `label` / `detail` / `title` / `summary` fields.
- **`ValueSource`** (`Resolution.kt`), **`Component`** (`Recipe.kt`), **`BuiltinTool`** (`Game.kt`):
  - Add `@StringRes val labelRes: Int` / `titleRes: Int` / `detailRes: Int` alongside English fallback fields.
- **Validation & status errors (`Parsing.kt`, `SettingsRepository.kt`, `DeviceInfo.kt`, `RuntimeManager.kt`, `RuntimeState.kt`, `PrefixStore.kt`, `SessionController.kt`)**:
  - Replace hardcoded Chinese error/status strings with concise canonical English strings (and optional `@StringRes` IDs / structured error codes where shown directly in `:app` UI so the UI resolves `stringResource(resId, *args)` cleanly).
- **`:wine`-process UI (`SessionOverlay.kt`, `SessionService.kt`, `SessionActivity.kt`)**:
  - Resolve all overlay menu labels and foreground notification text via `stringResource(R.string.amphora_*)` / `getString(R.string.amphora_*)` so Android's resource system automatically renders the active locale (including any third-party locale).

## 3. `:ui` Design System Localization

- `ui/src/main/res/values/strings.xml` and `ui/src/main/res/values-zh-rCN/strings.xml`: Hold status badge labels used by `ui/src/main/kotlin/app/amphora/ui/components/Status.kt` (zero dependency on `:sdk` or `:app`).
- `ui/src/main/kotlin/app/amphora/ui/format/Formats.kt`: Accept an optional `locale: Locale = Locale.getDefault()` parameter for pure-JVM formatting of durations/relative times/byte readouts, defaulting to English and switching to Simplified Chinese when `locale.language == "zh"`.

## 4. `:app` Resource Strategy & Language Switcher

### 4.1 XML Resources & Per-App Locale Config

- `app/src/main/res/values/strings.xml`: Default English strings for all 24 `:app` UI files (`LibraryScreen`, `GameScreen`, `ConfigPanel`, `SettingsScreen`, `SettingEditor`, `SystemScreen`, `AddGameScreen`, `LogsScreen`, `LogScreen`, `RuntimePanel`, `Dialogs`, `SessionBanner`, `LaunchGate`, `Time`, `Clipboard`, `StorageAccess`).
- `app/src/main/res/values-zh-rCN/strings.xml`: Exact 1:1 Simplified Chinese translation set.
- `app/src/main/res/xml/locales_config.xml`: Declares `<locale android:name="en"/>` and `<locale android:name="zh-CN"/>`, wired in `app/src/main/AndroidManifest.xml` via `android:localeConfig="@xml/locales_config"`.
- Compose screens rendering `:sdk` models use a small helper (e.g., `fun resolveRes(@StringRes res: Int, fallback: String): String` in Compose: `if (res != 0) stringResource(res) else fallback`), so missing IDs degrade gracefully while every catalog entry resolves through Android resources.

### 4.2 `AppLocale` Switcher (`System / English / 简体中文`)

Create `app/src/main/kotlin/app/amphora/shell/AppLocale.kt`:

```kotlin
enum class AppLanguage(val storageValue: String, val tag: String?) {
    System("system", null),
    English("en", "en"),
    SimplifiedChinese("zh-CN", "zh-CN"),
}
```

- Persisted in `filesDir/amphora/language.txt` (process-safe across `:app` and `:wine`).
- **API 33+**: Writes `language.txt` and calls `LocaleManager.setApplicationLocales(LocaleList.forLanguageTags(tag ?: ""))`; Android automatically updates app resources and syncs with system "App languages" settings.
- **API 30–32**: `MainActivity.attachBaseContext()` and `SessionActivity.attachBaseContext()` read `language.txt`, update `Locale.setDefault(...)`, and return `base.createConfigurationContext(config)`. Switching language calls `activity.recreate()` to rebind all Compose `stringResource(...)` lookups.

## 5. Verification Strategy (Cross-Module XML Parity + Leakage Guard)

1. **Cross-Module XML Key-Parity Test (`app/src/test/kotlin/app/amphora/i18n/StringsParityTest.kt` or per-module tests in `:sdk`, `:ui`, `:app`)**:
   - Inspects `values/strings.xml` and `values-zh-rCN/strings.xml` across **all three modules** (`sdk/src/main/res`, `ui/src/main/res`, `app/src/main/res`).
   - Asserts identical key sets, non-empty values, matching format-placeholder signatures (`%[0-9]+\$[sd]`), `amphora_` prefix on every `:sdk` key, and zero CJK characters (`[\u4e00-\u9fff]`) in any English `values/strings.xml` (except explicit language autonyms such as `简体中文`).
2. **SDK Pure-JVM Model Integrity Test (`sdk/src/test/kotlin/app/amphora/sdk/i18n/SdkStringsContractTest.kt`)**:
   - Runs purely on JVM (no Robolectric).
   - Asserts every `SettingSpec`, `ChoiceOption`, `SettingGroup`, `SettingLevel`, `SettingScope`, `ValueSource`, `Component`, and `BuiltinTool` has non-zero `@StringRes` IDs, non-blank English fallback text, and zero CJK characters in English fallback fields or `Parsing.kt` / `SettingsRepository.kt` validation errors.
3. **Device Verification (Y700)**:
   - Toggle `System → English → 简体中文` in `SystemScreen`.
   - Launch a built-in tool (`Notepad`) and inspect `SessionOverlay` menu + `SessionService` notification in both locales.
