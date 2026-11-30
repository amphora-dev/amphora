<p align="center">
  <img src="docs/assets/amphora-banner.svg" alt="Amphora — Windows Games on Android, Built as a Native SDK" width="100%" />
</p>

<p align="center">
  <a href="LICENSE"><img src="https://img.shields.io/badge/License-Apache--2.0-F2784B?style=flat-square&labelColor=131518" alt="License: Apache-2.0" /></a>
  <img src="https://img.shields.io/badge/Android-API%2030%2B-3DD9AC?style=flat-square&labelColor=131518" alt="Android API 30+" />
  <img src="https://img.shields.io/badge/Wine-Proton%2011%20ARM64EC-7FA6FF?style=flat-square&labelColor=131518" alt="Wine: Proton 11 ARM64EC" />
  <img src="https://img.shields.io/badge/GPU-Mesa%20Turnip%2026.3.1-F5B841?style=flat-square&labelColor=131518" alt="GPU: Mesa Turnip 26.3.1" />
  <a href="https://github.com/amphora-dev/amphora-engine"><img src="https://img.shields.io/badge/Build-BuildStream%20CI-B797F2?style=flat-square&labelColor=131518" alt="Build: BuildStream" /></a>
</p>

<p align="center">
  <strong>English</strong> &nbsp;·&nbsp; <a href="README_ZH.md">简体中文</a>
</p>

---

**Amphora** is a native Android runtime SDK for running Windows x86/x64 games directly on Android — without glibc containers, `proot`/`chroot`, X11 servers, or PulseAudio daemons. Built as an unapologetic systems-engineering *Frankenstein*, Amphora stitches together Valve's **Proton 11** (`aarch64` + `arm64ec`) cross-compiled directly against **Android Bionic**, **FEX-Emu** embedded inside Wine (`libarm64ecfex` / `libwow64fex`), **DXVK 3.1.1** and **vkd3d-proton**, a **Mesa Turnip 26.3.1** KGSL Vulkan HAL, a zero-copy per-`HWND` **`SurfaceControl` + `AHardwareBuffer`** swapchain with Qualcomm UBWC inline hardware rotation, a clean-room **640 KiB lock-free Android fsync** engine that bypasses Android seccomp's `futex_waitv` block, a native **AAudio callback driver** (`wineaaudio.drv`), and a native **`winebus/bus_android.c`** `memfd`/seqlock gamepad + `ClipCursor` relative mouse stack — all packaged as an embeddable Android library (`:sdk` AAR) paired with a thin Jetpack Compose shell (`:app`).

> **Current Status (`2026.11-m3.7`)**: Milestones 1–3 (`Bionic Wine`, `FEX 64/32-bit`, `Turnip + DXVK + vkd3d-proton + UBWC swapchain`), native AAudio (`wineaaudio.drv`), GnuTLS 3.8.11 + Android 14+ Conscrypt CA, static CJK fonts, clean-room Android fsync, COW thin prefixes, native `winebus` gamepad + `ClipCursor` pointer capture, and FEX installer `AppOverrides` are all complete and verified on hardware. OpenGL (Zink) and Fossilize replay remain on the roadmap — see [`docs/TRACKING.md`](docs/TRACKING.md) and [`docs/research/12-REWRITE-DESIGN.md`](docs/research/12-REWRITE-DESIGN.md).

---

## Architecture

```mermaid
flowchart TD
    APP["Windows x86 / x64 Game<br/>PE Binary + Direct3D / Vulkan / Win32 / XInput"]
    FEX["FEX-Emu inside Wine<br/>libarm64ecfex.dll (x64) · libwow64fex.dll (x86 WoW64)<br/>Disk Cache + Installer X87 AppOverrides"]
    WINE["Proton 11 on Android Bionic (aarch64 + arm64ec)<br/>Clean-Room 640 KiB Lock-Free Android fsync · COW Thin Prefix (2.9 MiB)<br/>GnuTLS 3.8.11 + Conscrypt CA · Static Noto Sans CJK TTC"]

    GFX["DXVK 3.1.1 (D3D8–11)<br/>vkd3d-proton (D3D12)<br/>Native ARM64EC & i386 DLLs"]
    DISP["wineandroid.drv<br/>Per-HWND Socket + AHB Swapchain<br/>ClipCursor Pointer Capture"]
    AUDIO["wineaaudio.drv<br/>AAudio Callback (USAGE_GAME)<br/>Zero PulseAudio Daemon"]
    INPUT["winebus / bus_android.c<br/>Per-Pad memfd Seqlock + eventfd<br/>XInput · DInput 8 · Rumble"]

    TURNIP["Mesa Turnip 26.3.1 (KGSL HAL)<br/>Direct dlopen · Adreno 7xx/8xx<br/>QCOM UBWC (RGBA_8888_UBWC)"]
    SDK["Amphora SDK (:sdk AAR)<br/>RuntimeManager · PrefixStore · SettingsCatalog<br/>SessionController · SessionService · SurfaceHost · SessionGamepad"]
    ANDROID["Android OS (API 30+, Zero X11 / Zero proot)<br/>SurfaceFlinger HWC DEVICE · AAudio · KGSL · InputManager · VibratorManager"]
    SHELL["Thin Jetpack Compose Shell (:app + :ui)<br/>Public SDK API Only"]

    APP --> FEX --> WINE
    WINE --> GFX --> TURNIP
    WINE --> DISP
    WINE --> AUDIO
    WINE --> INPUT
    TURNIP --> DISP
    DISP --> SDK
    AUDIO --> ANDROID
    INPUT --> SDK
    TURNIP --> ANDROID
    SDK --> ANDROID
    SHELL -. "public API" .-> SDK
```

### Design Principles

- **Prettier-style Single Recipe**: Every build pins one reproducible, CI-verified runtime bundle (`sdk/src/main/assets/amphora/recipe.json`) built via BuildStream. Every setting lives in `SettingsCatalog` with documented defaults and rationale across four override layers (`Recipe Default < User Global < Per-Game Fix < User Per-Game`).
- **SteamOS Engineering Without Desktop Bloat**: Follows Proton's source and per-game caching patterns (FEX disk cache, per-game Mesa/DXVK/vkd3d shader caches, FEX `AppOverrides`) without dragging in `proot`, `pressure-vessel`, X11, or PulseAudio.
- **Native Bionic & Zero Platform Collisions**: Wine runs directly on Android's Bionic libc (`API 30`, 16 KB page-aligned ELF). Build-time H6 checks and runtime `/proc/<pid>/maps` verification enforce zero `libandroid.so` / `libandroid_runtime.so` leakage inside Wine processes.
- **Uncompromising Focus**: Adreno 7xx/8xx via Mesa Turnip only (no Qualcomm system Vulkan fallback); FEX-Emu only (no Box64 compatibility shims).

---

## Real-Device Verified Benchmarks

All measurements below are reproducible runs captured on a **Lenovo Legion Y700 (`HA262AAH`, Snapdragon 8 Elite / Adreno 830, Android 16)** using clean CI-published runtimes (`2026.11-m3.1` through `2026.11-m3.7`, documented in [`docs/TRACKING.md`](docs/TRACKING.md)).

### 1. Graphics Pipeline Throughput (Uncapped Microbenchmark)

Measured with `AIO-Graphics-Test` (rotating cube stress test quantifying fixed per-frame pipeline overhead across FEX, Wine, DXVK/vkd3d-proton, Turnip, and the zero-copy AHB swapchain — not representative of real game FPS) against Amphora's legacy baseline (`x86_64 Wine + Box64 + DXVK 3.0.2 + Qualcomm system driver`):

| API | Translation Path | Legacy Baseline (Box64 + QCOM) | Amphora (FEX + ARM64EC + Turnip) | Speedup |
|---|---|---:|---:|---:|
| **Vulkan (`vk`)** | Direct Vulkan → Turnip + UBWC (`m3.7`) | 832 FPS | **3,290 FPS** *(64-bit)* / 3,243 *(32-bit)* | **4.0×** |
| **Direct3D 9 (`dx9`)** | DXVK 3.1.1 (fixed-function shaders) | 431 FPS *(32-bit)* | **6,720 FPS** *(32-bit, perf mode)* | **15.6×** |
| **Direct3D 11 (`dx11`)** | DXVK 3.1.1 | 926 FPS | **6,023 FPS** *(64-bit, perf mode)* | **6.5×** |
| **Direct3D 12 (`dx12`)** | vkd3d-proton (`m3.7` UBWC) | 1,140 FPS | **7,468 FPS** *(32-bit)* / 6,529 *(64-bit)* | **6.6×** |

### 2. Real 3D Workloads & Games (1280×720)

| Workload | Stack & Config | Verified Result on Y700 (Adreno 830) |
|---|---|---|
| **GravityMark 1.89** *(200k asteroids + TAA, 167s)* | Vulkan · D3D12 (`vkd3d-proton`) · D3D11 (`DXVK`) | **Vulkan:** `30.58 FPS` (`5,110`) · **D3D12:** `28.62 FPS` (**93.6% of Vulkan**) · **D3D11:** `26.41 FPS` (**86.4% of Vulkan**). Warm shader cache cut D3D11 CPU `261% → 137%` and RSS `634 → 549 MiB`. |
| **FFXIV: Dawntrail Benchmark v1.1** *(4.85 GB DX11)* | 720p Maximum + FSR, 120s run, `wineaaudio` + CJK | Zero crashes (`2.19 GiB` RSS, crisp Japanese CJK UI). Enabling Android fsync cut `wineserver` CPU **`42.8% → 0.0–3.8%`** and lifted the 120s score **`1,168 → 2,389` (+104.5%)**. |
| **Veloren** *(Rust + `wgpu` 3D RPG)* | 720p Vulkan | Full 3D voxel landscape, water reflections, and menu UI cleanly rendered (`934 MiB` RSS). |
| **Unigine Heaven 4.0** *(32-bit WoW64)* | Inno Setup 6.0 + DX11 (tessellation) & DX9 | Silent installer completes in 10s via automatic FEX `AppOverrides` disabling `X87ReducedPrecision`; DX11 & DX9 render cleanly via multi-level `D:\bin\Heaven.exe` mapping. |

### 3. Clean-Room Android fsync Synchronization Breakthrough

Android's app seccomp policy kills `futex_waitv` with `SIGSYS`, blocking upstream Proton fsync. Amphora implements a clean-room LGPL-2.1 Android fsync backend (`include/wine/fsync_wtab.h`): dual `memfd_create` shared memory + a **640 KiB lock-free bitmap multi-wait table** (2,048 slots × 2,048 buckets, ARM64 Dekker memory ordering, single-object fast path via `FUTEX_WAIT_BITSET`) with **zero changes** to `server/protocol.def` or `server/inproc_sync.c`.

| Benchmark (`synctest64` / Real Engine) | Pure `wineserver` | Clean-Room Android fsync | Improvement |
|---|---:|---:|---:|
| `WaitForSingleObject(0)` poll | 30.81 µs/op | **0.10 µs/op** *(0.10–0.13 µs)* | **~296× faster** |
| 4-Thread Kernel Mutex | 21.57 µs/op | **0.69 µs/op** | **31× faster** |
| 2-Thread Event Ping-Pong | 61.58 µs/rt | **8.42–28.24 µs/rt** | **2.2–7.3× faster** |
| 4-Thread Job Barrier | 161.39 µs | **48.60–70.44 µs** | **2.3–3.3× faster** |
| Commercial DX11 Engine (`FFXIV Dawntrail`) | `42.8%` `wineserver` CPU | **`0.0–3.8%` `wineserver` CPU** | **+104.5% score** |

Verified with `fsyncstress64` (64-thread cross-process contention, `TerminateThread`/`TerminateProcess` + `WAIT_ABANDONED`, 100× alertable APC) and upstream Wine `kernel32:sync` (344,774 checks) + `ntdll:sync` (429 checks) with 0 wait-table regressions.

### 4. System Efficiency & Automated Verification

- **Thin Copy-on-Write Prefixes**: Default prefix shrinks from **688 MiB → 2.9 MiB** (866 deduplicated relative links to the read-only runtime store; ~4.5 MiB with WoW64 + DXVK/vkd3d-proton's 1,699 links). New prefixes clone instantly without re-running `wineboot`, with kernel-safe COW on writes and `MoveFileEx(REPLACE_EXISTING)`.
- **Hardware-Composed Zero-Copy Swapchain**: 720p `dumpsys SurfaceFlinger` confirms `usesClientComposition=false`, `composition: 2/2 (DEVICE)`, `RGBA_8888_UBWC`, `compressed: true` through Qualcomm DPU inline hardware rotation (`SDE Rot-inl-1/2`).
- **Automated Test Matrix**: **26/26** on-device smoke tests (`tools/device/smoke.sh full`, ~122s covering FEX 64/32, 3-arch Vulkan, 64/32-bit AIO `vk`/`dx8`–`dx12`, `audio64/32`, `tls64/32`, `input64/32`, CJK `font`, strict `cow`, and `maps` zero-`libandroid.so`) + **267** JVM unit tests (`sdk` 234 · `app` 23 · `ui` 10).

---

## Architectural Comparison

An objective comparison of Amphora's design against established Android Windows compatibility projects (**Winlator**, **Mobox**, **GameNative**, **MiceWine**):

| Dimension | Amphora | Traditional Android Layers (Winlator / Mobox / GameNative / MiceWine) |
|---|---|---|
| **Form Factor** | **Embeddable Android SDK** (`:sdk` AAR) + thin Compose reference shell | Monolithic end-user launcher / container application |
| **C Library & Sandbox** | **Native Android Bionic** (`API 30`, 16 KB aligned); zero `proot`/`chroot` | Embedded `glibc` rootfs, `proot`, `Termux`, or custom bionic-glibc shims |
| **x86/x64 Translation** | **Wine-integrated FEX-Emu** (`libarm64ecfex` / `libwow64fex`, native ARM64EC DLLs) | Typically Box64 / Box86 (with some forks experimenting with FEX/WoW64) |
| **Display & Swapchain** | **Zero-X11 per-`HWND` `SurfaceControl` + `AHardwareBuffer`** with QCOM UBWC HWC direct scanout | X11 (`Termux-X11` / `XServer`) + DRI3 / VirGL / Vortek bridges |
| **Synchronization** | **Clean-room 640 KiB lock-free Android fsync** (seccomp-safe `futex_waitv` bypass) | `wineserver` IPC or `esync` (file-descriptor limited) |
| **Audio Backend** | **Native AAudio callback driver** (`wineaaudio.drv`, `USAGE_GAME`) | PulseAudio / ALSA daemon over Unix sockets |
| **Prefix Storage** | **2.9 MiB COW thin prefix** (instant template clone, no per-game `wineboot`) | Full per-container Wine prefix copy (hundreds of MiB each) |
| **Build Reproducibility** | **Pinned BuildStream CI Recipe** (`amphora-engine`) with SHA-256 & H6 SONAME checks | Ad-hoc container rootfs archives and community WCP packages |

---

## Built with Kiro

Amphora uses a structured [`.kiro/`](.kiro/) engineering workflow to coordinate development across three very different stacks — **Kotlin/Jetpack Compose (`:sdk`, `:ui`, `:app`)**, **C/Wine/Android NDK (`proton-wine`)**, and **BuildStream (`amphora-engine`)**:

- **Steering ([`.kiro/steering/`](.kiro/steering/))**: Encodes locked architectural decisions (`architecture-decisions.md`, D1–D17), SDK public/internal boundary & Compose conventions (`kotlin-sdk-conventions.md`), and the local-push-before-CI on-device verification loop (`device-testing-workflow.md`).
- **Skills ([`.kiro/skills/`](.kiro/skills/))**: Deep domain runbooks for `proton-bionic-porting`, `android-wine-debugging`, and `buildstream-runtime-release` — capturing hard-won Bionic, seccomp, Turnip/gralloc, and BuildStream invariants.
- **Hooks ([`.kiro/hooks/`](.kiro/hooks/))**: Automated quality gates enforcing `spotlessCheck` + unit tests on Kotlin edits (`kotlin-quality-gate.json`), `recipe.json` & `SettingsCatalog` consistency (`recipe-and-catalog-guard.json`), and `shellcheck` + `bash -n` on scripts (`shell-script-lint.json`).
- **Specs ([`.kiro/specs/`](.kiro/specs/))**: Requirement → design → task specifications (e.g., `bilingual-i18n/`) driving structured multi-file feature delivery.

---

## Quick Start

### Requirements

- **Build host**: JDK 17+, Android SDK (compile/target API 36, minSdk API 30)
- **Test device**: ARM64 Android 11+ (API 30+) device with **Adreno 7xx/8xx** GPU (primary reference device: Lenovo Legion Y700 `HA262AAH`, Adreno 830)

### Build, Format & Test

```bash
# Format Kotlin sources (ktlint, intellij_idea style, 120 columns)
./gradlew spotlessApply

# Full CI verification (formatting, Android Lint, 267 JVM unit tests, debug APK)
./gradlew spotlessCheck lint testDebugUnitTest assembleDebug

# Install onto a connected device
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

### On-Device Smoke & Benchmark Suite

```bash
# Fast smoke (~20s): FEX 64/32, 3-arch Vulkan offscreen, 64-bit DX11, 32-bit DX9
tools/device/smoke.sh

# Full 26-test matrix (~120s): all AIO backends (64/32), audio, TLS/HTTPS, gamepad/mouse, CJK fonts, COW, maps
tools/device/smoke.sh full

# Single graphics backend microbenchmark (8s)
tools/device/aio.sh 64 dx11
```

### Embedding the SDK (`:sdk`)

`:app` consumes `:sdk` exclusively through its public API (`AmphoraSdk`):

```kotlin
val sdk = AmphoraSdk.get(applicationContext)

// Inspect the pinned BuildStream recipe & device capabilities
val recipe = sdk.recipe
val device = sdk.device()

// Install the pinned runtime, pick a game from the library, and launch a session
sdk.runtime.install()
val game = sdk.library.games.value?.firstOrNull() ?: return
sdk.sessions.launch(LaunchTarget.Play(game))
```

---

## Repository Map

### This Repository (`amphora-dev/amphora`)

| Path | Description |
|---|---|
| [`sdk/`](sdk/) | Embeddable Android engine AAR (`app.amphora.sdk`): `RuntimeManager`, `PrefixStore`, `SettingsCatalog`, `SessionController`, `SessionService`, `SurfaceHost`, `SessionAudio`, `SessionGamepad` |
| [`ui/`](ui/) | Obsidian & fired-clay Jetpack Compose design system (`app.amphora.ui`) |
| [`app/`](app/) | Thin reference shell (`app.amphora`) consuming only `:sdk` public APIs |
| [`tools/`](tools/) | On-device test binaries & harnesses (`smoke.sh`, `aio.sh`, `vktest`, `fextest`, `audiotest`, `tlstest`, `inputtest`, `fonttest`, `cowtest`) |
| [`docs/`](docs/) | Live status & verified evidence ([`TRACKING.md`](docs/TRACKING.md)), architecture decisions ([`12-REWRITE-DESIGN.md`](docs/research/12-REWRITE-DESIGN.md)), settings catalog ([`13-SETTINGS-CATALOG.md`](docs/research/13-SETTINGS-CATALOG.md)), and brand assets ([`docs/assets/`](docs/assets/)) |

### Companion Repositories

- [`amphora-dev/amphora-engine`](https://github.com/amphora-dev/amphora-engine) — Reproducible BuildStream recipes producing CI runtime releases (Wine, FEX, DXVK, vkd3d-proton, Mesa Turnip, GnuTLS, Noto CJK)
- [`amphora-dev/proton-wine`](https://github.com/amphora-dev/proton-wine) — Valve Proton 11 Experimental (`amphora/exp-11.0-20261027b`) with Bionic, `wineandroid.drv`, `wineaaudio.drv`, Android fsync, and `winebus/bus_android.c` patches
- [`amphora-dev/buildstream-sdk`](https://github.com/amphora-dev/buildstream-sdk) — Host SDK, Android NDK r29, and `llvm-mingw` cross-toolchain
- [`amphora-dev/content_manifest`](https://github.com/amphora-dev/content_manifest) — Pinned upstream component commits and checksums

---

## License & Upstream Attributions

Amphora (`:sdk`, `:ui`, `:app`, and `tools/`) is licensed under the **[Apache License 2.0](LICENSE)**.

The downloadable runtime archive built by `amphora-engine` packages unmodified and patched open-source upstream components under their respective licenses:

| Component | Upstream Project | License |
|---|---|---|
| Wine / Proton | Valve Proton / WineHQ (`proton-wine`) | LGPL-2.1-or-later |
| x86/x64 Translator | FEX-Emu | MIT |
| Direct3D 8–11 | DXVK | zlib |
| Direct3D 12 | vkd3d-proton | LGPL-2.1-or-later |
| Vulkan Driver | Mesa Turnip (Freedreno) | MIT |
| TLS / Crypto | GnuTLS, Nettle, GMP | LGPL-2.1+ / LGPL-3.0+ |
| Bundled Fonts | Noto Sans CJK · JetBrains Mono | SIL OFL-1.1 |
