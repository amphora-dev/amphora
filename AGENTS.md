# AGENTS.md

Amphora: an engine for running Windows games on Android, designed as an embeddable SDK. This repository contains the SDK and App (`amphora-dev/amphora`).

## Read First

1. `docs/TRACKING.md`: current milestone status, device evidence, and known issues.
2. `docs/research/12-REWRITE-DESIGN.md`: settled architectural decisions D1–D17. Ask the user before proposing or implementing any change that conflicts with them.
3. `docs/research/13-SETTINGS-CATALOG.md`: settings catalog and precedence layers.

## Related Repositories (all local under `~/co/github/`)

| Directory | Role |
|---|---|
| `amphora-steam` (this repo) | `:sdk` engine, `:ui` design system, `:app` thin shell; design docs; `tools/` device test harnesses |
| `amphora-engine` | BuildStream build for Wine, FEX, DXVK, vkd3d-proton, and Turnip; CI publishes runtime Releases on `main` (see its `AGENTS.md`) |
| `wine-arm64ec` | Wine source on branch `amphora/exp-11.0-20261123b` (Valve Experimental + our patches), pushed to `amphora-dev/proton-wine` |

## Commands

```bash
./gradlew spotlessApply          # Format Kotlin (ktlint, intellij_idea style, 120 cols)
./gradlew spotlessCheck lint testDebugUnitTest assembleDebug   # Same gate as CI (.github/workflows/android.yml)
./gradlew :sdk:testDebugUnitTest # Run :sdk unit & property-based tests only
adb -s HA262AAH install -r app/build/outputs/apk/debug/app-debug.apk
adb -s HA262AAH logcat           # Package: app.amphora
tools/device/smoke.sh            # Fast on-device smoke (~20s): FEX, 3-arch Vulkan, 64-bit DX11, 32-bit DX9
tools/device/smoke.sh full       # Full 39-item suite: all AIO backends x 64/32-bit, presentwait, audio, media, tls, dns, input, font, cow, maps, winver, fsyncstress, p0test
tools/device/aio.sh 64 dx11      # Single-backend benchmark (8s); see tools/README.md for other scripts
```

After editing Kotlin, run at least `spotlessCheck` and the relevant module's `testDebugUnitTest`; after changing UI or session lifecycle, verify on the Y700 tablet.

Device testing order: after changing runtime components (Wine, FEX, DXVK, Turnip), push locally built files into the installed runtime via `amphora-engine/dev/push.sh` and run `smoke.sh`; only push to CI to build the release runtime once local device verification passes. Test scripts launch headless via debug `RunActivity` and wait on completion events rather than fixed delays—do not add `sleep N` to wait for tests to finish.

## Conventions

- `:app` may only consume `:sdk`'s public API; keep engine internals in `app.amphora.sdk.internal` marked `internal`.
- Do not add speculative extension points or interfaces until a second implementation exists (D1). Do not add Box64 or leave an interface for it (D5).
- Every user-facing setting belongs in `SettingsCatalog` with group, description, default, and rationale (D6); override precedence is `Recipe Default < User Global < Maintained Per-Game Fix < User Per-Game` (D15).
- Zero backwards compatibility with legacy implementations (`amphora_old`, `imagefs`); treat them as read-only reference (D11).
- GPU driver is strictly the runtime-bundled Turnip—never fall back to the system Vulkan driver or add a driver switch (D4, 13 §4).
- Pin runtime component versions to the Valve Proton tag; any deviation requires a device-reproduced issue documented in `TRACKING.md` first (12 §5.3).
- Commit messages: `<scope>: <lowercase summary>`, e.g. `sdk`, `app`, `ui`, `docs`, `recipe 2026.11-m2`, `M2`.
- Keep docs concise and lead with conclusions (Chinese for internal design/tracking docs); `TRACKING.md` records only status and reproducible evidence, while decisions and rationale belong in `12-REWRITE-DESIGN.md`.
- `docs/conversations/` holds local AI chat archives (`.gitignore`d, never committed).

## Runtime & Recipe

- `sdk/src/main/assets/amphora/recipe.json` pins the runtime downloaded by the app. After a new `amphora-engine` Release, update `name`, `url`, `sha256`, `size` (`RUNTIME_SIZE`), `files`, and `bytes` from `runtime.env`, bump `id` (e.g. `2026.11-m3`), and sync `components` if runtime components changed.
- **Only install CI-published runtimes.** Local VM `bst build` runs have produced all-zero i386 DLLs (see `TRACKING.md`) and must not be installed on devices. Exception for Wine development: `amphora-engine/dev/push.sh` swaps individual incremental `dev/wine.sh` outputs into an already-installed CI runtime (verifying non-zero payloads and MZ headers); note the non-release device state in `TRACKING.md`.

## Device

- Primary reference device: Lenovo Legion Y700 `HA262AAH` (Adreno 830). Test binaries live under `/sdcard/Download/amphora-test/`: `x86/` (`hello64`, `hello32`), `vk/` (three `tools/vktest` builds), `aio/` (64/32-bit AIO graphics), `audio/` (`audiotest64`/`32`), `tls/` (`tlstest64`/`32`), `input/` (`inputtest64`/`32`), `font/` (`fonttest64`), and `cow/` (`cowtest64`).
- DroidDeck (`com.droiddeck.launcher`) on the tablet is for controlled A/B comparisons only; turn off its debug switches afterwards.
- `tools/probe/syscalls.c` targets the M1 host `app.amphora.next` (commit `4efaf0f`) and is no longer installed; `cowtest` has been migrated to `app.amphora` and `smoke.sh full`; `fextest` can be added directly as a game in the app.
