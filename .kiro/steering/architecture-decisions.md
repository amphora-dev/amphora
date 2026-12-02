---
title: Amphora Architecture Decisions (D1–D17)
inclusion: always
---

# Amphora Architecture Decisions (D1–D17)

These invariants are settled in [12-REWRITE-DESIGN.md](docs/research/12-REWRITE-DESIGN.md) and [13-SETTINGS-CATALOG.md](docs/research/13-SETTINGS-CATALOG.md). Do not propose or implement changes that contradict them without explicit user approval.

## Product & SDK Boundary (D1–D3, D7–D8, D11)

- **Opinionated single stack (D1)**: Amphora ships one tested, versioned combination per Recipe (Prettier-style). Separate modules cleanly, but do **not** introduce speculative SPIs or interfaces until a second implementation actually exists.
- **SDK-first architecture (D2, D8)**: `:sdk` is the engine (distributed as an AAR; internal wire headers carry version tags for future C ABI). `:app` is a thin shell that may only consume `:sdk`'s public API; all engine internals live in `app.amphora.sdk.internal` and are marked `internal`.
- **No Steam client yet (D3)**: Do not integrate a full Steam client. Game identity is `exeSha256` plus optional `SteamAppId` (auto-detected from `steam_appid.txt` or user-supplied) so Wine/DXVK/vkd3d-proton `SteamGameId` fixes work.
- **Zero legacy compatibility (D11)**: `amphora_old` and `imagefs` are read-only historical references. Never carry backwards-compatibility shims for old prefix formats, old SharedPreferences keys, or `amphora_old` runtime manifests.

## Hardware, Translation & Graphics Stack (D4–D5, D12, D14)

- **Adreno 7xx/8xx + Turnip only (D4)**: Only Adreno 7xx/8xx is supported (reference device: Lenovo Legion Y700 `HA262AAH`, Adreno 830). Vulkan runs exclusively on the runtime-bundled Mesa Turnip KGSL HAL (`lib/libvulkan_freedreno.so`), loaded directly via `WINE_ANDROID_VULKAN_HAL` (`dlopen` → `HMI` → `vk0`, bypassing Android's system `libvulkan.so`). Never add a system-driver toggle or fallback—Qualcomm's system driver lacks `VK_EXT_map_memory_placed` (breaking 32-bit WoW64 Vulkan) and fails to compile DXVK D3D8/D3D9 fixed-function shaders.
- **FEX only, no Box64 (D5)**: x86_64 (`libarm64ecfex.dll`) and 32-bit x86 (`libwow64fex.dll`) run exclusively on FEX. Do not add Box64, `wowbox64.dll`, or a translator abstraction interface.
- **Proton Experimental pin discipline (D12)**: Wine, FEX, DXVK, and vkd3d-proton track a single pinned Valve Proton Experimental tag (`experimental-11.0-20261027b`). Any deviation (newer upstream commit or extra patch) requires a device-reproduced failure documented in `docs/TRACKING.md` first.
- **Zero-X11 per-HWND presentation (D14)**: Each top-level or Vulkan/GL client HWND maps to an Android `SurfaceControl` sublayer. `wineandroid.drv` owns the Vulkan WSI/swapchain directly: it allocates `AHardwareBuffer`s (with Qualcomm UBWC `GRALLOC_USAGE_PRIVATE_ALLOC_UBWC = 1ULL << 28` on vendor `0x5143`, linear fallback), sends handles once over a per-surface `SOCK_SEQPACKET` socket, and submits frames via `ASurfaceTransaction_setBuffer` + sync fd for zero-copy HWC `DEVICE` composition (`SDE Rot-inl` inline rotation). No X server, no Wayland/gamescope compositor, no `LD_PRELOAD` WSI shim, and no BufferQueue proxy.

## Prefix, Sync, Audio & Input Subsystems (D13, D16–D17, H6)

- **Thin copy-on-write prefixes (D13)**: Android `/data` (f2fs) forbids hard links (`avc: denied { link }`), reflinks, and unprivileged overlayfs. Each runtime generates a template once via headless `wineboot --init`; files byte-identical to the read-only (`0444`) runtime are replaced with relative symlinks (~4–5 MiB per prefix vs ~400 MiB full copy). `wineserver` (`server/fd.c` `open_fd()` + `MoveFileEx(REPLACE_EXISTING)`) materializes real copies on write/delete/rename/attribute-mutation when targeting `WINE_COW_STORE`. User saves live outside the prefix in `userdata/<game-id>/` so recipe upgrades rebuild prefixes safely.
- **Clean-room Android fsync (D16)**: Android app seccomp kills `futex_waitv`, `set_robust_list`, and `io_uring` with `SIGSYS`, and Bionic lacks `shm_open` and robust pthread mutexes. Amphora uses native Proton 11 fsync over dual `memfd_create(MFD_CLOEXEC)` passed via `SCM_RIGHTS` plus a clean-room LGPL-2.1 640 KiB lock-free bitmap wait table (`include/wine/fsync_wtab.h`, 2048 slots × 2048 buckets, ARM64 Dekker ordering). Zero cross-process mutexes, zero `eventfd` exhaustion, zero `server/protocol.def` changes. `wine.sync=wineserver` remains the explicit fallback. Do not revive `esync` or embed LGPL-3.0 userspace `ntsync`.
- **Native AAudio driver**: Audio runs directly through `wineaaudio.drv` (AAudio callback mode, `USAGE_GAME`, full WoW64 thunk). No PulseAudio/ALSA daemon or audio backend switcher. Host manages `AudioFocus` and `ACTION_AUDIO_BECOMING_NOISY` via `SessionAudio`.
- **Native `winebus` gamepad & `ClipCursor` pointer capture (D17)**: `winebus.sys/bus_android.c` connects over `WINE_ANDROID_SOCKET` (`IOCTL_GAMEPAD_CONNECT`) and receives one 4 KiB `memfd` (ARM64 seqlock snapshot) + `eventfd` per physical or virtual gamepad, surfacing XInput and DirectInput 8 simultaneously with non-blocking `MSG_DONTWAIT` rumble feedback to `SessionGamepad`. Relative mouse follows Wine's `winewayland` rule: hidden cursor (`NULL` or fully transparent bitmap) + `ClipCursor` triggers `IOCTL_SET_POINTER_CAPTURE` → `View.requestPointerCapture()` → `wine_relative_motion_event` (`WM_INPUT`). Never use fake SDL2 or `LD_PRELOAD libfakeinput.so`.
- **Native Android DNS & Network (`2026.11-m3.9`)**: `SessionNetwork` syncs Android `LinkProperties` DNS servers to a Wine-readable `resolv.conf`; `dnsapi.so` resolves natively over UDP/TCP without `libandroid.so`, and `nsiproxy` falls back to `getifaddrs()` and loopback routes when Android 11+ SELinux blocks `RTM_GETLINK` / `/proc/net/route`.
- **Zero `libandroid.so` inside Wine child processes (H6)**: Wine Unix libraries may link `libnativewindow.so` and `libaaudio.so`, never `libandroid.so` or `libandroid_runtime.so` (reserved strictly for the JNI host process). Runtime `lib/` entries on `LD_LIBRARY_PATH` must never collide with Android platform libraries (`amphora-engine/scripts/android-system-libs.txt`, 1,068 Android 16 system libraries).

## Settings & Recipe Precedence (D6, D15)

- **Single source of truth (D6)**: Every user-facing setting is defined once in `SettingsCatalog.kt` (and its per-group modules `CatalogDirect3d.kt`, `CatalogDisplay.kt`, `CatalogRuntime.kt`, `CatalogSystem.kt`) as a `SettingSpec` with group, tier (`Basic`/`Advanced`/`Developer`), default, rationale, verification hint, component gate, and `ConfigBuilder` effect. Never duplicate defaults in UI or ViewModels.
- **4-tier precedence lattice (D15)**: `Recipe Default < User Global < Maintained Per-Game Fix < User Per-Game`. When a maintained `GameFix` overrides a user's global setting (`fixOverridesGlobal == true`), the UI must display the fix's `reason`.
- **Anti-patterns explicitly banned**: Do not add `DXVK_ASYNC=1`/gplasync (breaks Turnip GPL), `DXVK_STATE_CACHE_PATH` (dead in DXVK 3.x), hardcoded `SteamGameId=0`, global `TU_DEBUG=noconform,sysmem`, global `VKD3D_FEATURE_LEVEL` spoofing, hardcoded `8.8.4.4` DNS, or unconditional `force_anon=TRUE` on PE mappings.
