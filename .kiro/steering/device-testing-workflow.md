---
title: Device Testing & Automation Workflow
inclusion: fileMatch
fileMatchPattern: "tools/**"
---

# Device Testing & Automation Workflow

## Reference Hardware & Test Assets

- **Primary reference device**: Lenovo Legion Y700 (`ANDROID_SERIAL=HA262AAH`, Snapdragon 8 Elite / Adreno 830, Android 16 / API 36).
- **Multi-OEM physical device fleet** (`minSdk = 31` / Android 12+): 9 physical devices across 5 OEMs & 5 Snapdragon GPU generations (`Adreno 730 / 735 / 740 / 750 / 830`) verified via Firebase Test Lab (`Samsung S25 Ultra / S24 / S23 / S23 Ultra / Tab S8 Ultra`, `Xiaomi 14` HyperOS arm64-only, `Motorola razr+ 2024` foldable, `Google Pixel 6` + Mali GDI fix).
- **On-device test fixtures**: `/sdcard/Download/amphora-test/`:
  - `x86/`: `hello64.exe`, `hello32.exe` (FEX CPUID, SSE, 4-thread atomic add, VEH, GDI MessageBox)
  - `vk/`: `vktest-arm64.exe`, `vktest64.exe`, `vktest32.exe` (offscreen triangle + pixel readback; `--window` for swapchain)
  - `aio/`: `AIO-Graphics-Test-64bit.exe`, `AIO-Graphics-Test-32bit.exe` (`amphora-dev` fork 2.1.0; `vk`, `dx8`–`dx12`)
  - `audio/`: `audiotest64.exe`, `audiotest32.exe` (WASAPI shared/event/exclusive, DirectSound, WinMM, Reset drain)
  - `tls/`: `tlstest64.exe`, `tlstest32.exe` (`bcrypt` AES-256-CBC + WinHTTP HTTPS against Android 14+ Conscrypt CA)
  - `dns/`: `dnstest64.exe`, `dnstest32.exe` (`GetAdaptersAddresses` + native Android `LinkProperties` DNS resolution)
  - `input/`: `inputtest64.exe`, `inputtest32.exe` (virtual gamepad hotplug, XInput + DirectInput 8, rumble, `ClipCursor` + `WM_INPUT` relative mouse)
  - `font/`: `fonttest64.exe` (CP936 + CJK/Latin glyph metrics)
  - `cow/`: `cowtest64.exe` (D13 thin-prefix COW across 8 mutations including `--expect-replace` for `MoveFileEx(REPLACE_EXISTING)`)
  - `sync/`: `fsyncstress64.exe`, `p0test64.exe` (64-thread cross-process fsync contention, `TerminateThread`/`TerminateProcess`, `WAIT_ABANDONED`, P0 regressions)

## Strict No-`sleep N` Rule

- Never wait for a Windows program to finish with a fixed `sleep N`.
- Drive sessions headlessly through `tools/device/run.sh`, which talks to the debug-only `app.amphora/.debug.RunActivity` (and `DebugInputReceiver` for input handshakes):
  - `run.sh start <exe> ["<args>"] [setting=value ...]`
  - `run.sh wait-line <app-rel-file> <regex> [timeout_s]`
  - `run.sh wait-any <shared-dir> <glob> [timeout_s]`
  - `run.sh wait-log <regex> [timeout_s]`
  - `run.sh wait-exit [timeout_s]` (polls `! pidof app.amphora:wine`)
  - `run.sh drawn <shot.png>` (verifies Wine desktop color + AIO window clear color + >=10% non-clear cube pixels)
- Every new device test must emit explicit sentinel/verdict lines (`RESULT PASS` / `RESULT FAIL` / `PHASE_*`) into a log file (`Z:\data\user\0\app.amphora\cache\smoke.log`) and let `run.sh wait-line` + `run.sh wait-exit` synchronize cleanly.

## Runtime Installation & Inner-Loop Ordering

1. **Formal runtimes come ONLY from CI** (`amphora-engine/.github/workflows/build.yml`). Local OrbStack VM `bst build runtime.bst` has repeatedly produced 481–509 zero-filled i386 Wine PE files—**never** install a locally packaged full runtime archive onto a device.
2. **Developing Wine/runtime patches**:
   - Build incrementally on `bst-amd64` with `amphora-engine/dev/wine.sh mark && dev/wine.sh build`.
   - Swap only changed binaries onto the device's already-installed CI runtime via `ANDROID_SERIAL=HA262AAH ../amphora-engine/dev/push.sh` (which validates non-zero bytes and `MZ` headers). For Turnip/DXVK/vkd3d-proton, use `dev/push.sh --tree <dir>`.
   - Verify with `tools/device/smoke.sh` (and targeted repro tests) *before* pushing to trigger CI. CI runs once at the end, never as a trial-and-error loop.
   - After CI publishes the Release, update `sdk/src/main/assets/amphora/recipe.json` from `runtime.env`, install the clean CI runtime via `RunActivity --es install 1`, and re-verify with `tools/device/smoke.sh full`.
   - If a device holds `dev/push.sh`-patched files, record that explicitly in `docs/TRACKING.md` under "设备上的测试状态".

## Standard Test Suites

```bash
# Quick gate (~20s): hello64/32, vk-arm64/x64/x86, aio64-dx11, aio32-dx9
tools/device/smoke.sh

# Full 41-test regression gate (recipe 2026.12-m3.21): 39 core tests (all AIO 64/32 backends vk, gl, dx7-dx12,
# presentwait64/32, audio64/32, media64/32, tls64/32, dns64/32, input64/32, font, cow --expect-replace,
# maps H6 zero libandroid.so, winver, fsyncstress, p0test) + 2 SEH crash probes (crash64/32).
# Cloud Arm CI (`.github/workflows/device-smoke.yml`) runs 31/31 automated tests on Mesa Lavapipe.
tools/device/smoke.sh full

# Single 8-second benchmark run (prints mid-run CPU frequency caps—only compare equal caps)
tools/device/aio.sh 64 dx11
```

## Shell Script Hygiene

Every script under `tools/` is linted in CI (`.github/workflows/android.yml`). Before committing edits to any `tools/**/*.sh`:

```bash
bash -n tools/device/<script>.sh
shellcheck -S warning -f gcc tools/device/<script>.sh
```
