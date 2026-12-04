---
name: buildstream-runtime-release
description: End-to-end BuildStream runtime build, Wine incremental dev loop, H6 platform-library collision checks, and GitHub Release → recipe.json sync workflow across amphora-engine and amphora-steam.
---

# BuildStream Runtime & Release Playbook (`amphora-engine` → `amphora-steam`)

## 1. Environment & Build Host

BuildStream requires x86_64 Linux. On macOS, run inside the OrbStack amd64 VM `bst-amd64` (repo paths match macOS paths verbatim):

```bash
cd /Users/sky/co/github/amphora-engine

# Pull CI build cache once before local work (run from repo root)
GH_TOKEN=$(gh auth token) orb -m bst-amd64 bash ci/cache/pull-ci.sh

# Build full runtime element (for build validation only — NEVER install local VM build on device)
orb -m bst-amd64 ./bst build runtime.bst
orb -m bst-amd64 ./bst artifact checkout runtime.bst --directory out/runtime
```

> **CRITICAL TRAP — Local VM Zero-Filled i386 DLLs**: Local OrbStack `bst build runtime.bst` has repeatedly produced 481–509 all-zero i386 Wine PE files (normal file size, zero bytes, ccache hit). `scripts/runtime.sh` now aborts on any all-zero file or missing `MZ` header under `lib/wine/*-windows/*`. **Formal runtimes MUST ONLY be built and published by GitHub Actions (`.github/workflows/build.yml`).** Never install a locally packaged runtime archive onto a device.

## 2. Fast Incremental Wine Development Loop

Edit Wine source in `/Users/sky/co/github/wine-arm64ec` (branch `amphora/exp-11.0-20261123b`). Do **not** use BuildStream workspaces for daily edits; use `dev/wine.sh` + `dev/push.sh`:

```bash
cd /Users/sky/co/github/amphora-engine

# 1. Mark baseline mtime before editing
orb -m bst-amd64 dev/wine.sh mark

# 2. Incremental compile (~10s for a single .c edit)
orb -m bst-amd64 dev/wine.sh build

# 3. Inspect changed artifacts
orb -m bst-amd64 dev/wine.sh changed

# 4. Push ONLY changed binaries into the already-installed CI runtime on Y700 (macOS host)
#    dev/push.sh validates non-zero bytes and MZ headers automatically.
ANDROID_SERIAL=HA262AAH dev/push.sh

# For non-Wine elements (Turnip, DXVK, vkd3d-proton), stage a runtime-relative tree:
ANDROID_SERIAL=HA262AAH dev/push.sh --tree <staged-dir>
```

Test on Y700 with `tools/device/smoke.sh` (from `amphora-steam`) *before* pushing commits to `amphora-dev/proton-wine` or `amphora-engine`. CI runs once for the final release, never for trial-and-error iteration.

## 3. Version Pinning & Pre-Push Lint Checks

Every BuildStream element pin is checked by CI (`.github/workflows/lint.yml`). Update synchronized fields together:
- **Wine**: source `ref` in `elements/wine/wine.bst` **and** `WINE_COMMIT` in `elements/runtime.bst`.
- **FEX**: source `ref`, `FEX_COMMIT`, and `FEX_DESCRIBE` in `elements/fex/fex.bst`.
- **DXVK / vkd3d-proton**: follow the Proton tag submodules (including nested submodules as separate git sources) plus `DXVK_COMMIT`/`DXVK_DESCRIBE` or `VKD3D_COMMIT`/`VKD3D_BUILD`/`VKD3D_DESCRIBE`. Note: 64-bit DLLs currently build as ARM64EC (not Proton's ARM64X, which requires Valve's patched `llvm-mingw`).
- **Mesa**: update tarball, sha256, and `MESA_VERSION` in **both** `elements/mesa/turnip.bst` and `elements/mesa/lavapipe.bst` (lavapipe is built independently by `.github/workflows/lavapipe.yml` for cloud `device-smoke` CI and never enters `runtime.bst`), and audit `elements/mesa/patches/` and `patches-lvp/`.

Run the exact CI lint suite locally before pushing `amphora-engine`:

```bash
cd /Users/sky/co/github/amphora-engine
mapfile -t scripts < <(find . -name '*.sh' -not -path './.git/*' -not -path './.bst/*' -not -path './out/*' | sort)
scripts+=(./bst)
shellcheck -S warning -f gcc "${scripts[@]}"
find . -name '*.sh' -not -path './.git/*' -not -path './.bst/*' -not -path './out/*' -print0 | xargs -0 -n1 bash -n
bash -n ./bst
find . -name '*.py' -not -path './.git/*' -not -path './.bst/*' -not -path './out/*' -print0 | xargs -0 python3 -m py_compile
test -x bst
python3 ci/lint/check-bst-inline-sh.py   # requires pyyaml
python3 ci/lint/check-pins.py
```

### Build-Time Safety Gates Enforced by `scripts/runtime.sh`

1. **Zero-byte & `MZ` check**: Every file under `lib/wine/*-windows/*` must start with `MZ`; no file in the runtime may be all zeros.
2. **16 KB page alignment**: Every ELF `LOAD` segment must report `0x4000` alignment via `llvm-readelf -lW` (API 30 floor set in `project.conf`'s `target-triple`).
3. **H6 SONAME / `DT_NEEDED` / Platform-Library Collision Check**:
   - Compares every file and `SONAME` under `$STAGE/lib/` against NDK API 30 sysroot libs and `scripts/android-system-libs.txt` (1,068 Android 16 `/system/lib64` & `/system_ext/lib64` libraries from Y700, with sentinels `libz.so`, `libssl.so`, `libcrypto.so`, `libexpat.so`, `libxml2.so`, `libpng.so`, `libjpeg.so`, `libsqlite.so`, `libEGL.so`, `libGLESv2.so`, `libvulkan.so`).
   - Verifies every ELF `DT_NEEDED` resolves strictly to shipped runtime libs or NDK API 30 libs, and Wine `SONAME_*` macros match.
   - Any new library added under `elements/libs/` (like `gmp`, `nettle`, `gnutls` with `--without-zlib --disable-cxx`) must pass H6 with zero shadowing.

## 4. Publishing a Release & Syncing `recipe.json`

1. Push Wine commits to `amphora-dev/proton-wine` (`amphora/exp-11.0-20261123b`) first.
2. Update pins in `amphora-engine`, run the lint suite above, and push to `main`.
3. Wait for `.github/workflows/build.yml` to finish and publish the GitHub Release containing `<name>.tar.xz`, `<name>.tar.xz.sha256`, and `runtime.env`.
4. Read `runtime.env` from the Release and update `/Users/sky/co/github/amphora-steam/sdk/src/main/assets/amphora/recipe.json`:
   - `id`: bump milestone tag (e.g., `2026.12-m3.18`)
   - `runtime.name`, `runtime.url`, `runtime.sha256`, `runtime.size` (`RUNTIME_SIZE`), `runtime.files`, `runtime.bytes`
   - `components`: update if any component (`wine`, `fex`, `dxvk`, `vkd3d`, `mesa`, `opengl`, `audio`, `media`) was added or removed (gating `SettingsCatalog.kt` availability)
5. Build & install the updated debug APK on Y700, install the **clean CI runtime** via `RunActivity --es install 1`, run `tools/device/smoke.sh full` (all 39 checks), and record the verified Release ID, sha256, and evidence in `docs/TRACKING.md`.
