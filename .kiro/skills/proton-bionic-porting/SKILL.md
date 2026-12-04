---
name: proton-bionic-porting
description: Hard-won engineering playbook for porting Valve Proton Experimental (Wine 11 ARM64EC/WoW64) to Android Bionic (NDK r29, API 30, 16 KB page alignment). Use when rebasing Wine patches, debugging SIGSYS/SELinux/VA-space/FEX/networking/font failures, or evaluating community patches against Amphora's standards.
---

# Proton 11 ARM64EC → Android Bionic Porting Playbook

Target ABI: `aarch64-linux-android30` (NDK r29), 16 KB ELF `LOAD` alignment (`0x4000`), PE targets `aarch64` / `arm64ec` / `i386` via `llvm-mingw`. Base branch: `amphora-dev/proton-wine` (`amphora/exp-11.0-20261123b`, Valve Proton Experimental 11).

## 1. Android App Sandbox Seccomp `SIGSYS` Traps

Android's app seccomp filter kills blocked syscalls immediately with `SIGSYS` instead of returning `ENOSYS`:

| Syscall | Behavior in Android App Sandbox | Required Fix |
|---|---|---|
| `futex_waitv` (449) | Killed with `SIGSYS` | Guard out `__NR_futex_waitv` probes on `__ANDROID__`; use D16 Android fsync (`FUTEX_WAIT_BITSET | FUTEX_BITSET_MATCH_ANY` + dual `memfd_create` + 640 KiB lock-free bitmap wait table in `include/wine/fsync_wtab.h`). Never use `FUTEX_PRIVATE_FLAG` on cross-process `memfd` futexes. |
| `set_robust_list` | Killed with `SIGSYS` | Never rely on robust futexes or glibc/POSIX robust mutexes (Bionic lacks `pthread_mutexattr_setrobust` and `pthread_mutex_consistent`). Reject any userspace sync design (e.g. `ntsync-android`) that holds cross-process locks without kernel crash recovery. |
| `__NR_userfaultfd` (Valve bug) | Upstream `uffd_tmp_defs.h` defines `__NR_userfaultfd` as i386 `374` on all non-x86_64 arches; on aarch64 `374` is invalid and triggers `SIGSYS` | Fix aarch64 syscall number to `282` (or include `<asm/unistd.h>`). Note: `userfaultfd`, `memfd_create`, and `pidfd_open` are allowed in the app sandbox. |

## 2. SELinux `execmod` & Anonymous-Page Fallback

Android SELinux denies `execmod` (making a modified file-backed mapping executable) on app data files.
- **Correct approach**: For executable PE sections without relocations, set `R+X` before relocating; if `mprotect` still fails with `EACCES`, copy only the rejected page(s) to anonymous `MAP_PRIVATE | MAP_ANONYMOUS` memory.
- **Anti-pattern to avoid**: Never set `force_anon=TRUE` unconditionally for all PE images—doing so destroys cross-process page-cache sharing across thin-prefix symlinks (D13) and inflates RSS.

## 3. Android 11+ Netlink `RTM_GETLINK` Restriction (`nsiproxy.sys`)

On Android 11+, SELinux blocks `RTM_GETLINK` netlink queries from untrusted apps, causing Bionic's `if_nameindex()` to return `NULL`.
- Upstream `dlls/nsiproxy.sys/ndis.c` dereferenced `NULL` while holding `if_list_lock`, crashing network-aware games/launchers.
- **Fix (Wine `e2c9382476`)**: When `if_nameindex()` returns `NULL` on Android, fall back to `getifaddrs()` to enumerate active network interfaces safely.

## 4. 39-Bit Android Virtual Address Space (`0x5000000000`)

Android aarch64 kernels commonly use 39-bit user VA (512 GiB ceiling, `0x0000007f_ffffffff`), whereas desktop ARM64/x86_64 Linux provides 48-bit VA.
- **Fix (Wine `33d31c8cee` / `101933d2a2`)**:
  - Lower the 64-bit DLL image allocation pool to `0x5000000000` so `kernel32.dll` / `ntdll.dll` map deterministically at `0x5fffd30000` / `0x5fffe40000` across parent and child processes, avoiding Bionic ASLR collisions.
  - Relocate fixed `VirtualAlloc` hints above 512 GiB (e.g., `0x20000000000`) instead of failing with `ERROR_INVALID_ADDRESS (487)`.

## 5. ARM64EC TEB & Signal-Handling Pitfalls

1. **1 MiB/thread stack leak in `virtual_free_teb()` (Wine `3a5be05af9` / `1e22766361`)**:
   - `ChpeV2CpuAreaInfo` allocates the ARM64EC emulator stack with a leading guard page (`kernel_stack_guard_size`). Freeing from the post-guard pointer leaks 2 VMAs / exactly 1,024 KiB per exited thread. Subtract `kernel_stack_guard_size` before freeing.
2. **`NtDelayExecution(TRUE)` alertable timeout (Wine `70cb482d51` / `25f41410ca`)**:
   - Under fsync, an alertable wait expiring normally must return `STATUS_SUCCESS` (`0x0`), not `STATUS_TIMEOUT` (`0x102`).
3. **ARM64 debug registers & SEH infinite unwind (Wine `c6205c3fb3` / `643f783874`)**:
   - Zero ARM64 debug registers in `save_context()` and enforce forward-progress checks in SEH unwinding to prevent infinite exception loops.
4. **`GetNativeSystemInfo` on ARM64EC (Wine `a1c4137b449` / `8afab069d9`)**:
   - ARM64EC processes must report `PROCESSOR_ARCHITECTURE_AMD64` (`9`), not `PROCESSOR_ARCHITECTURE_ARM64` (`12`). Reporting `12` crashes .NET 6/7/8 and Harmony-patched Unity games.

## 6. FEX JIT Interoperability

1. **RWX code-page write-fault retry in `NtReadFile` (Wine `30ed0aa5217` / `811e0f8145`)**:
   - FEX write-protects translated RWX pages to detect self-modifying code. Kernel syscalls (`read`/`pread` inside `NtReadFile`) targeting such a page return `EFAULT` → `ERROR_NOACCESS (998)` because the kernel does not invoke FEX's SIGSEGV handler.
   - **Fix**: In `ntdll/signal_arm64ec.c` and `wow64/file.c`, on write-fault to a writable region, perform an atomic no-op write (`__atomic_fetch_or(..., 0, ...)`) to trigger FEX JIT invalidation and unlock the page, then retry `NtReadFile` once. Genuine read-only `PAGE_EXECUTE_READ` pages still fault and cleanly return `998`.
2. **x87 80-bit precision for Delphi / Inno Setup installers**:
   - FEX defaults to `X87ReducedPrecision=1` (64-bit) for speed. Delphi/Inno Setup installers use x87 `fild`/`fistp` to copy 64-bit string chunks, silently corrupting ASCII characters by ±1/+2 (`File not found` → `Hile not fpund`).
   - **Fix**: Runtime `share/fex-emu/Config.json` includes `AppOverrides` setting `"X87ReducedPrecision": "0"` for `*.tmp`, `setup*.exe`, `unins*.exe`, `*install*.exe` (and case variants). SDK `SettingsCatalog.kt` `fexToggle` omits `FEX_*` env vars when at default so `AppOverrides` takes effect.
3. **`NtPowerInformation(ProcessorInformation)` caching (Wine `618053e67e4` / `d54921351b`)**:
   - Reading per-CPU sysfs frequency files on every call burns ~55–65 µs/call on Android. Cache monotonically for 500 ms (~1.2–1.9 µs/call).

## 7. Bionic Locale, TLS CA, Fonts & H6 Isolation

- **Locale**: Bionic `setlocale()` always returns `C.UTF-8`. `ntdll/unix/env.c` reads `LC_ALL`/`LANG` directly so Wine initializes the correct PEB codepage, registry locale, and font links (`ba2367fd7e`).
- **TLS CA**: `crypt32` must include Android 14+'s `/apex/com.android.conscrypt/cacerts` (`7511bee02f`) alongside GnuTLS 3.8.11 (`gmp` + `nettle`, `--without-zlib --disable-cxx`).
- **Static TrueType CJK Fonts**: Convert Noto Sans CJK 2.004 static OTC to shared-`glyf` TrueType with Microsoft YaHei vertical metrics (`WIN_ASCENT = 1058`, `WIN_DESCENT = 262` at 1000 UPM) in `amphora-engine/scripts/cjk_fonts.py`, register 45 CJK replacements in UTF-8 BOM `wine.inf`, and preserve first-face tie-breaking in `win32u/font.c` (`0591d28b29`).
- **Loader & H6**: Skip `/proc/self/exe` probing in `loader` (`373dbf45ea`); keep `libnativewindow.so` in Wine processes and isolate `libandroid.so` strictly to the JNI host (`c8179afa89`).

## 8. Evidence-Driven Patch Gate

Before adopting *any* upstream or community patch (D12 / `12-REWRITE-DESIGN.md` §5.3):
1. Reproduce the failure on Y700 first and capture concrete evidence (exit code, log, benchmark, or screenshot).
2. Confirm the patch does not violate D1–D17 or H6 (no `LD_PRELOAD` shims, no `libandroid.so` in Wine, no `.exe`-name hacks in Wine DLLs, no LGPL-3.0 code).
3. Validate locally via `dev/wine.sh` + `dev/push.sh`, then verify the clean CI runtime via `tools/device/smoke.sh full`.
