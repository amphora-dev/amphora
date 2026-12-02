---
name: android-wine-debugging
description: Battle-tested Y700 (Adreno 830, Android 16) debugging playbook for Amphora's Bionic ARM64EC Wine runtime. Use when diagnosing Vulkan/HWC/UBWC presentation issues, font metrics/glyph glitches, click-stealing layered windows, CPU throttling, fsync/HID/audio failures, or verifying H6 process cleanliness.
---

# Android Wine Debugging Playbook (Y700 / Adreno 830)

## 1. Headless Session Launch & Log Capture

Never launch graphical Wine programs directly via `run-as` shell: `win32u` initializes the display driver and blocks without the JNI host (`SessionActivity`). Always drive sessions through `tools/device/run.sh`, which uses debug-only `app.amphora/.debug.RunActivity`:

```bash
# Start any fixture under /sdcard/Download/amphora-test/ (or an absolute path)
tools/device/run.sh start vk/vktest64.exe "--window --frames 300 --mode fifo" display.frameRate=60

# Override WINEDEBUG for a single run without touching global settings
tools/device/run.sh start font/fonttest64.exe "--log Z:\data\user\0\app.amphora\cache\smoke.log" \
  debug.wineLog=custom debug.wineLog.custom=-all,+font

# Synchronize on a sentinel line or natural exit (never use sleep N)
tools/device/run.sh wait-line cache/smoke.log '^RESULT (PASS|FAIL)' 45
tools/device/run.sh wait-exit 15
tools/device/run.sh log 80          # latest session log (env lines stripped)
tools/device/run.sh shot /tmp/y700.png
tools/device/run.sh end
```

### Targeted `WINEDEBUG` Channels

Use `-all,<channel>` (never `+err,+warn`, which enables nonexistent channels named `err`/`warn`; use `-all,err+all,warn+all` for errors/warnings):

| Symptom | Channel / Env | What to look for |
|---|---|---|
| Missing/wrong Turnip HAL or swapchain | `debug.wineLog.custom=-all,+vulkan` | `wine: vulkan: using Mesa 3D Vulkan HAL from .../lib/libvulkan_freedreno.so` and `Adreno (TM) 830v1`; absence means Turnip failed to `dlopen` (intentionally no system-driver fallback) |
| Font fallback, CJK garbling, or clipping | `debug.wineLog.custom=-all,+font` | Confirm 10 faces load from `\??\C:\windows\fonts\NotoSansCJK-Regular.ttc` *before* `/system/fonts/`; check `tmHeight` against control height |
| Android fsync activation / wait issues | `debug.wineLog.custom=-all,+fsync` | `fsync: up and running.` with zero `SIGSYS`; compare against `wine.sync=wineserver` to isolate sync bugs |
| Gamepad / HID / rumble issues | `debug.wineLog.custom=-all,+hid` | `bus_android` device arrival, `desc.is_gamepad = TRUE`, `IOCTL_GAMEPAD_CONNECT`; check host logcat for `amphora: pointer capture=true/false` and rumble `low=... high=...` |

## 2. Verifying HWC Direct Scanout, UBWC, and Inline Rotation

While a 720p+ Vulkan/Direct3D window is live on Y700, inspect SurfaceFlinger composition:

```bash
adb -s "${ANDROID_SERIAL:-HA262AAH}" shell dumpsys SurfaceFlinger | grep -E \
  'usesClientComposition|composition:|wine-vulkan|RGBA_8888|compressed:|SDE Rot'
```

Expected healthy state (`2026.11-m3.7+`):
- `usesClientComposition=false`
- `composition: .../.. (DEVICE)` on the `wine-vulkan#...` layer
- `RGBA_8888_UBWC` and `compressed: true`
- Inline hardware rotator `SDE Rot-inl-1` or `SDE Rot-inl-2` active in landscape

### Known Failure Signatures

1. **HWC drops to `CLIENT` at 1280×720**: Qualcomm's DPU inline rotator (`SDE Rot-inl`) only accepts UBWC buffers; linear `0xb00` exceeds IWE writeback bandwidth at 720p and forces GPU composition. Verify `WINE_ANDROID_SWAPCHAIN_UBWC` is not `0` and GPU vendor ID is `0x5143`.
2. **Vertical stripe corruption under UBWC**: Turnip's `u_gralloc_fallback.c` must inspect modern QTI gralloc/snapalloc's `int[2] & 0x08000000` flag (not `int[1]` HAL format) when no `gmsm` magic is present (`amphora-engine` patch `gralloc-fallback-qcom-ubwc-without-gmsm.patch`, commit `37f2968`).
3. **Uncapped MAILBOX/IMMEDIATE stalls at ~300–360 FPS under direct scanout**: Under HWC `DEVICE` scanout, `getPreviousReleaseFenceFd` returns real 1–2 VSync DPU retire fences. Non-FIFO swapchains need 6 images and 3-tier fence priority (`PRESENT_RELEASE_DISPLAY` separating host-dropped buffers from display-retired buffers, Wine `8c84654c3c6`).

## 3. Verifying H6 Runtime Process Cleanliness (Zero `libandroid.so`)

Wine child processes (`explorer.exe`, game `.exe`, `winedevice.exe`) must **never** map `libandroid.so` or `libandroid_runtime.so` (only `libnativewindow.so`, `libaaudio.so`, and runtime `libfreetype.so`/`libgnutls.so`).

```bash
tools/device/smoke.sh maps
```

Manual check on any running Wine process:

```bash
adb -s "${ANDROID_SERIAL:-HA262AAH}" shell 'run-as app.amphora sh -c "
  for p in /proc/[0-9]*; do
    cmd=\$(tr \"\\0\" \" \" < \"\$p/cmdline\" 2>/dev/null || true)
    case \"\$cmd\" in *.exe*)
      echo \"=== \${p#/proc/} \$cmd ===\"
      grep -oE \"lib(android|android_runtime|nativewindow|aaudio|freetype|vulkan_freedreno)\\.so\" \"\$p/maps\" 2>/dev/null | sort -u
    ;; esac
  done
"'
```

If `libandroid.so` appears in any child process, trace the offending `DT_NEEDED` or `dlopen()` call immediately—loading `libandroid.so` outside the ART/JNI host drags in Binder/framework state and risks crashes on Android 15/16.

## 4. Diagnosing Lenovo ZUI GameMode CPU Throttling

Symptom: AIO 64-bit DX11 caps near ~4,876 FPS (or benchmarks look ~20% slower than expected) even on a cool device.

Diagnose live CPU frequency caps during an active session:

```bash
adb -s "${ANDROID_SERIAL:-HA262AAH}" shell '
  cat /sys/devices/system/cpu/cpu0/cpufreq/scaling_max_freq \
      /sys/devices/system/cpu/cpu6/cpufreq/scaling_max_freq
'
adb -s "${ANDROID_SERIAL:-HA262AAH}" logcat -d | grep -E 'ZuiModeService|judgeGameMode|updatePerfPolicy'
```

- **Balanced profile (ZUI default)**: caps CPUs to `1996800 / 2246400 kHz` (drops to `1958400` around 40 °C).
- **Performance / Beast mode ("狂暴模式" in ZUI Game Assistant)**: unlocks `2400000 / 4320000 kHz` (AIO DX11 jumps from ~4,876 to `6,023–6,108 FPS`; DX9-32 from ~5,831 to `6,720 FPS`).
- `tools/device/aio.sh` prints mid-run `scaling_max_freq` automatically. **Never compare benchmark numbers taken under different CPU frequency caps.**

## 5. Diagnosing Layered Transparent Window Click-Stealing

Symptom: Touch or mouse clicks fail to reach a visible game/launcher button, especially with Electron, CEF, Qt, or custom-skinned installers that spawn borderless drop-shadow overlay windows (`WS_EX_LAYERED`).

Root cause & verification:
- `wineandroid.drv/window.c` must pass `hwnd=0` to `NtUserSendHardwareInput` for Android motion events so `wineserver`/`win32u` performs full desktop-coordinate hit-testing.
- `win32u/window.c` (`window_from_point()`) and `win32u/dce.c` must check `WS_EX_LAYERED` surface alpha and color-key shape bits so transparent drop-shadow pixels fall through to the underlying window (Wine commit `8f3187f468`).
- Diagnose with `WINEDEBUG=-all,+event,+win` and inspect which `hwnd` receives `WM_LBUTTONDOWN` vs the visible top-level window's `WS_EX_LAYERED` exstyle.

## 6. Diagnosing Noto CJK `tmHeight` Overflow & Variable-Font Tie-Breaking

Symptom: Chinese/Japanese/Korean text is vertically clipped in fixed-height Win32 controls (e.g., 17pt controls sized to 31px or 22pt sized to 41px for Microsoft YaHei), or system variable CJK fonts render with ultra-thin weight 100.

Root causes & verification:
- Stock Noto Sans CJK has `usWinAscent=1160`, `usWinDescent=288` (`1.448× em`), whereas Microsoft YaHei uses `2167/2048` + `536/2048` (`1.320× em`). At 1000 UPM, Amphora's `amphora-engine/scripts/cjk_fonts.py` sets `WIN_ASCENT = 1058` and `WIN_DESCENT = 262` (`1.320× em`) on `hhea` and `OS/2` while converting the 10-face CFF OTC to shared-`glyf` TrueType (`NotoSansCJK-Regular.ttc`).
- On Android 16, `/system/fonts/NotoSansCJK-Regular.ttc` is a variable font (default weight 100). Wine's `dlls/win32u/font.c` must keep the *first* scalable font face on a tied weight/italic score (Wine commit `0591d28b29`) so later system variable faces do not override the bundled static TrueType TTC loaded from `C:\windows\Fonts\`.
- Verify with `tools/device/smoke.sh font` and `WINEDEBUG=-all,+font`.
