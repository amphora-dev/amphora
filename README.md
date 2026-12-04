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

**Amphora** is a native Android runtime SDK for running Windows x86/x64 games directly on Android — without glibc containers, `proot`/`chroot`, X11 servers, or PulseAudio daemons. It combines Valve's **Proton 11** (`aarch64` + `arm64ec`) cross-compiled directly against **Android Bionic**, **FEX-Emu** embedded inside Wine (`libarm64ecfex` / `libwow64fex`), **DXVK 3.1.1** and **vkd3d-proton**, a **Mesa Turnip 26.3.1** KGSL Vulkan HAL, a zero-copy per-`HWND` **`SurfaceControl` + `AHardwareBuffer`** swapchain with Qualcomm UBWC inline hardware rotation, a clean-room **640 KiB lock-free Android fsync** engine that bypasses Android seccomp's `futex_waitv` block, a native **AAudio callback driver** (`wineaaudio.drv`), and a native **`winebus/bus_android.c`** `memfd`/seqlock gamepad + `ClipCursor` relative mouse stack — all packaged as an embeddable Android library (`:sdk` AAR) paired with a thin Jetpack Compose shell (`:app`).

> **Current Status (`2026.12-m3.18`)**: Milestones 1–3 (`Bionic Wine` on Proton Experimental `20261123b`, `FEX 64/32-bit`, `Turnip + DXVK + vkd3d-proton + UBWC swapchain + VK_KHR_present_wait{,2}`, and **Mesa WGL/Zink OpenGL**), native AAudio (`wineaaudio.drv`), **GStreamer 1.26.1 + LGPL FFmpeg 7.1.1 media stack**, GnuTLS 3.8.11 + Conscrypt CA, host-synced Android DNS (`dnsapi.so`), static CJK fonts, clean-room Android fsync, COW thin prefixes, native `winebus` gamepad (`NonRoamableId`) + `ClipCursor`, **81.9 MiB lossless `.tar.xz` runtime (-61.4% download, -43.2% unpacked, 16 KB ARM64 PE alignment)**, `ApplicationExitInfo` crash banners, **41-test** Y700 smoke matrix (`39/39` + `crash64/32`) & **31/31** cloud Arm CI, and 7-part `.kiro/` engineering suite (Steering, Skills, Hooks, Specs, PBT, Custom Agents, pure-Python MCP) are complete and verified on hardware. Fossilize local replay remains on the roadmap — see [`docs/TRACKING.md`](docs/TRACKING.md) and [`docs/research/12-REWRITE-DESIGN.md`](docs/research/12-REWRITE-DESIGN.md).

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

All measurements below are reproducible runs captured on a **Lenovo Legion Y700 (`HA262AAH`, Snapdragon 8 Elite / Adreno 830, Android 16)** using clean CI-published runtimes (`2026.11-m3.1` through `2026.12-m3.18`, documented in [`docs/TRACKING.md`](docs/TRACKING.md)).

### 0. Same-Tablet 4-Stack Head-to-Head (`Unigine Heaven 4.0`, 720p DX11 High)

Full 26-scene / 260.7s benchmark (`1280×720` Fullscreen, DX11 High, Tessellation Normal, AA Off, identical Lenovo Legion Y700):

| Stack | Presentation & Driver Path | Avg FPS | Amphora Lead |
|---|---|---:|---:|
| **Amphora (`2026.12-m3.18`, default)** | **Zero X11 / Zero Wayland · Native Bionic + UBWC (`DEVICE`)** | **71.97 FPS** *(70.31 warm / **75.58 cold peak**)* | **Baseline (18,759 / 19,700 frames)** |
| **Amphora (`TU_DEBUG=noconform,nolrz`)** | Same native path, controlled A/B disabling LRZ | **67.97 FPS** | *+52.7% vs GameNative* |
| **DroidDeck** | Proton 11 · `gamescope` Wayland · SteamOS container (`sysmem`) | 56.45 FPS | **Amphora +24.6–27.5%** |
| **WinNative `v0.8.0-beta`** | Mesa 26.3 (`WN-Turnip-1.19-b`) · X11 / Vulkan wrapper | 45.63 FPS | **Amphora +54.1–57.7%** |
| **GameNative `v1.4.2`** | Mesa 26.2 (`Turnip Gen8 V30`) · X11 / Vulkan wrapper (`nolrz`) | 44.52 FPS | **Amphora +57.9–61.7%** |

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
| **GravityMark 1.89** *(200k asteroids + TAA, 167s)* | Vulkan · D3D12 (`vkd3d-proton`) · D3D11 (`DXVK`) | **Vulkan:** `30.58 FPS` (`5,110`) · **D3D12:** **98.0% of Vulkan** (`m3.14`–`m3.16`, up from `93.6%` in `m3.4`) · **D3D11:** `26.41 FPS` (**86.4% of Vulkan**). Warm shader cache cut D3D11 CPU `261% → 137%` and RSS `634 → 549 MiB`. |
| **Unreal Engine 5.7.4** *(`OdinUnrealSample v2.1.0`, 2.9 GB)* | DX12 (`vkd3d-proton` + Agility SDK + Lumen) | Boots straight to lobby (`Adreno 830v1`, SM 6.7, 10-bit `RGBA_1010102_UBWC` HWC `DEVICE`, 0 audio underruns). |
| **Unity 6** *(`YARG v0.15.0`, Unity `6000.3.5f2`)* | DX11 (`DXVK`) + BASS audio | **115.9 FPS** out-of-the-box (`DEVICE` + UBWC, 0 audio underruns). |
| **SuperTuxKart 1.5** *(open-source 3D racer)* | Native Vulkan 1.4 · OpenGL (`Zink`) | **120.00 FPS locked** (`1% Low 120.00`, `P99 8.33 ms`, **0.00 FPS drop** during H.264 recording) · **66.96 FPS** on Zink. |
| **OpenRA** *(`.NET 6`)* · **Thrive** *(Godot 4.7 `.NET 8`)* · **Cave Story** | Auto `icu=` shield · DXVK / Vulkan / Zink | **OpenRA:** `118.11 FPS` (HTTPS works) · **Thrive:** `72.34 FPS` · **Cave Story (32-bit):** `50.07 FPS` locked · **Factorio Demo:** `60.0 FPS` locked. |
| **FFXIV: Dawntrail Benchmark v1.1** *(4.85 GB DX11)* | 720p Maximum + FSR, 120s run, `wineaaudio` + CJK | Zero crashes (`2.19 GiB` RSS, crisp Japanese CJK UI). Enabling Android fsync cut `wineserver` CPU **`42.8% → 0.0–3.8%`** and lifted the 120s score **`1,168 → 2,389` (+104.5%)**. |
| **Veloren** *(Rust + `wgpu` 3D RPG)* | 720p Vulkan + WGI Gamepad | Full 3D voxel landscape, water reflections, and WGI `NonRoamableId` controller support (`934 MiB` RSS). |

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

- **Same-Tablet 4-App Footprint (Fresh Clean Install + 1 Isolated Prefix, Excl. User Games, Y700)**:
  - **Amphora (`m3.18`)**: **`0.59 GiB` on disk** (`597 MiB` `/data/user/0/app.amphora` + `~3.8 MiB` release APK; **`85.7 MiB`** total download, **`5 MiB`** per-game COW prefix, `:sdk` AAR `1.1 MiB`, down `-61.4%` download & `-43.2%` unpacked from `m3.14`).
  - **WinNative `v0.8.0-beta`**: **`3.6 GiB`** (`6.1×` larger; `581 MiB` APK, `1,141 MiB` per-game prefix).
  - **GameNative `v1.4.2`**: **`4.1 GiB`** (`6.9×` larger; `548 MiB` APK, `343 MiB` per-game prefix).
  - **DroidDeck**: **`7.0 GiB`** (`11.9×` larger; `100 MiB` APK + SteamOS rootfs/Proton/SteamRT + `1,132 MiB` compatdata, excl. `2.7 GiB` Steam games).
- **Lossless Size Engineering (`m3.18`)**: ARM64/ARM64EC 16 KB PE section alignment + `--strip-all` + `--gc-sections` + deterministic `.tar.xz` (pure-Java `org.tukaani:xz`) cut the full 1,799-file runtime from **212.1 → 81.9 MiB download (-61.4%)** and **1,010.0 → 573.2 MiB unpacked (-43.2%)**; `:sdk` dropped `material-icons-extended` (**-34 MB / -11,123 classes**) and `localeFilters` trimmed `resources.arsc` by **-81%**.
- **Thin Copy-on-Write Prefixes**: Default prefix shrinks from **688 MiB → 2.9 MiB** (866 deduplicated relative links to the read-only runtime store; 4.3–6.7 MiB populated). New prefixes clone instantly without re-running `wineboot`, with kernel-safe COW on writes and `MoveFileEx(REPLACE_EXISTING)`.
- **Hardware-Composed Zero-Copy Swapchain**: 720p `dumpsys SurfaceFlinger` confirms `usesClientComposition=false`, `composition: 2/2 (DEVICE)`, `RGBA_8888_UBWC` (and 10-bit `RGBA_1010102_UBWC` on UE5), `compressed: true` through Qualcomm DPU inline hardware rotation (`SDE Rot-inl-1/2`).
- **Automated Test Matrix & Kiro 7/7 Suite**: **41-test** on-device smoke suite (`tools/device/smoke.sh full`: **39/39** full matrix in 172s + `crash64/32` SEH probes), **31/31** cloud OCI Arm `device-smoke` CI (`m3.18` `.tar.xz`), **336+** JVM unit and property-based tests, plus `.kiro/` Steering, Skills, Hooks, Specs, Custom Agents (`recipe-auditor`, `device-diagnostician`), and pure-Python MCP server (`tools/mcp/amphora_mcp.py`, 5/5 tests).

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

## Quick Start

### Requirements

- **Build host**: JDK 17+, Android SDK (compileSdk 37, targetSdk 36, minSdk 30)
- **Test device**: ARM64 Android 11+ (API 30+) device with **Adreno 7xx/8xx** GPU (primary reference device: Lenovo Legion Y700 `HA262AAH`, Adreno 830)

### Build, Format & Test

```bash
# Format Kotlin sources (ktlint, intellij_idea style, 120 columns)
./gradlew spotlessApply

# Full CI verification (formatting, Android Lint, JVM & property-based tests, debug APK)
./gradlew spotlessCheck lint testDebugUnitTest assembleDebug

# Install onto a connected device
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

### On-Device Smoke & Benchmark Suite

```bash
# Fast smoke (~20s): FEX 64/32, 3-arch Vulkan offscreen, 64-bit DX11, 32-bit DX9
tools/device/smoke.sh

# Full 39-test matrix: all AIO backends (vk, gl, dx7-dx12 x 64/32), presentwait, audio, media, TLS/HTTPS, DNS, gamepad/mouse, CJK fonts, COW, maps, winver, fsync stress, P0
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
| [`tools/`](tools/) | On-device test binaries & harnesses (`smoke.sh`, `aio.sh`, `vktest`, `fextest`, `audiotest`, `tlstest`, `dnstest`, `inputtest`, `fonttest`, `cowtest`, `synctest`) |
| [`docs/`](docs/) | Live status & verified evidence ([`TRACKING.md`](docs/TRACKING.md)), architecture decisions ([`12-REWRITE-DESIGN.md`](docs/research/12-REWRITE-DESIGN.md)), settings catalog ([`13-SETTINGS-CATALOG.md`](docs/research/13-SETTINGS-CATALOG.md)), and brand/blog assets ([`docs/assets/`](docs/assets/)) |
| [`.kiro/`](.kiro/) | Kiro steering rules (D1–D17), 3 domain porting skills, 3 automated v1 hooks, and formal specs (`settings-pbt`, `bilingual-i18n`) |

### Companion Repositories

- [`amphora-dev/amphora-engine`](https://github.com/amphora-dev/amphora-engine) — Reproducible BuildStream recipes producing CI runtime releases (Wine, FEX, DXVK, vkd3d-proton, Mesa Turnip, GnuTLS, Noto CJK)
- [`amphora-dev/proton-wine`](https://github.com/amphora-dev/proton-wine) — Valve Proton 11 Experimental (`amphora/exp-11.0-20261123b`) with Bionic, `wineandroid.drv` (UBWC + `VK_KHR_present_wait{,2}`), `wineaaudio.drv`, `winegstreamer`/`winedmo`, Android fsync, and `winebus/bus_android.c` patches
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
