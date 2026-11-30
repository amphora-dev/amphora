<p align="center">
  <img src="docs/assets/amphora-banner.svg" alt="Amphora — 原生 Android Windows 游戏运行引擎 SDK" width="100%" />
</p>

<p align="center">
  <a href="LICENSE"><img src="https://img.shields.io/badge/License-Apache--2.0-F2784B?style=flat-square&labelColor=131518" alt="License: Apache-2.0" /></a>
  <img src="https://img.shields.io/badge/Android-API%2030%2B-3DD9AC?style=flat-square&labelColor=131518" alt="Android API 30+" />
  <img src="https://img.shields.io/badge/Wine-Proton%2011%20ARM64EC-7FA6FF?style=flat-square&labelColor=131518" alt="Wine: Proton 11 ARM64EC" />
  <img src="https://img.shields.io/badge/GPU-Mesa%20Turnip%2026.3.1-F5B841?style=flat-square&labelColor=131518" alt="GPU: Mesa Turnip 26.3.1" />
  <a href="https://github.com/amphora-dev/amphora-engine"><img src="https://img.shields.io/badge/Build-BuildStream%20CI-B797F2?style=flat-square&labelColor=131518" alt="Build: BuildStream" /></a>
</p>

<p align="center">
  <a href="README.md">English</a> &nbsp;·&nbsp; <strong>简体中文</strong>
</p>

---

**Amphora** 是一个在 Android 上原生运行 Windows x86/x64 游戏的运行时 SDK——无 glibc 容器、无 `proot`/`chroot`、无 X11 服务、无 PulseAudio 守护进程。作为一项硬核的系统工程“科学怪人（Frankenstein）”拼接实践，Amphora 将多个原本互不兼容的底层系统严丝合缝地整合成原生 Android 引擎：直接面向 **Android Bionic** 交叉编译的 Valve **Proton 11**（`aarch64` + `arm64ec`）、内嵌于 Wine 的 **FEX-Emu**（`libarm64ecfex` / `libwow64fex`）、**DXVK 3.1.1** 与 **vkd3d-proton**、**Mesa Turnip 26.3.1** KGSL Vulkan HAL、每 `HWND` 独立零拷贝 **`SurfaceControl` + `AHardwareBuffer`** 交换链（支持高通 UBWC 内联硬件旋转直扫）、绕过 Android seccomp 封禁 `futex_waitv` 的净室 **640 KiB 无锁 Android fsync** 引擎、原生 **AAudio 回调音频驱动**（`wineaaudio.drv`），以及原生 **`winebus/bus_android.c`** `memfd`/seqlock 手柄与 `ClipCursor` 相对鼠标子系统——全部封装为可嵌入的 Android SDK（`:sdk` AAR），并附带一个仅调用公开 API 的 Jetpack Compose 薄壳（`:app`）。

> **当前进度（`2026.11-m3.7`）**：里程碑 1–3（Bionic Wine、FEX 64/32 位、Turnip + DXVK + vkd3d-proton + UBWC 交换链）、原生 AAudio（`wineaaudio.drv`）、GnuTLS 3.8.11 + Android 14+ Conscrypt CA、静态 CJK 字体、净室 Android fsync、写时复制薄前缀、原生 `winebus` 手柄与 `ClipCursor` 指针捕获、以及 FEX 安装器 `AppOverrides` 均已完成并在真机验证通过。OpenGL（Zink）与 Fossilize 本地回放待做——详见 [`docs/TRACKING.md`](docs/TRACKING.md) 与 [`docs/research/12-REWRITE-DESIGN.md`](docs/research/12-REWRITE-DESIGN.md)。

---

## 系统架构

```mermaid
flowchart TD
    APP["Windows x86 / x64 游戏<br/>PE 可执行文件 · Direct3D / Vulkan / Win32 / XInput"]
    FEX["Wine 内置 FEX-Emu<br/>libarm64ecfex.dll (64位) · libwow64fex.dll (32位 WoW64)<br/>磁盘代码缓存 + 安装器 X87 AppOverrides"]
    WINE["Proton 11 on Android Bionic (aarch64 + arm64ec)<br/>净室 640 KiB 无锁 Android fsync · COW 薄前缀 (2.9 MiB)<br/>GnuTLS 3.8.11 + Conscrypt CA · 静态 Noto Sans CJK TTC"]

    GFX["DXVK 3.1.1 (D3D8–11)<br/>vkd3d-proton (D3D12)<br/>原生 ARM64EC 与 i386 DLL"]
    DISP["wineandroid.drv<br/>每 HWND 独立 Socket + AHB 交换链<br/>ClipCursor 指针捕获与相对鼠标"]
    AUDIO["wineaaudio.drv<br/>AAudio 回调音频 (USAGE_GAME)<br/>零 PulseAudio 守护进程"]
    INPUT["winebus / bus_android.c<br/>每手柄 memfd Seqlock + eventfd<br/>XInput · DInput 8 · 非阻塞震动"]

    TURNIP["Mesa Turnip 26.3.1 (KGSL HAL)<br/>直接 dlopen · Adreno 7xx/8xx<br/>高通 UBWC (RGBA_8888_UBWC)"]
    SDK["Amphora SDK (:sdk AAR)<br/>RuntimeManager · PrefixStore · SettingsCatalog<br/>SessionController · SessionService · SurfaceHost · SessionGamepad"]
    ANDROID["Android OS (API 30+，零 X11 / 零 proot)<br/>SurfaceFlinger HWC DEVICE · AAudio · KGSL · InputManager · VibratorManager"]
    SHELL["Jetpack Compose 薄壳 (:app + :ui)<br/>仅依赖 SDK 公开 API"]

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
    SHELL -. "公开 API" .-> SDK
```

### 设计原则

- **像 Prettier 一样的单一配方（Recipe）**：每个版本在 `sdk/src/main/assets/amphora/recipe.json` 钉住一套由 BuildStream CI 构建并校验的唯一最佳组合。所有设置收口于 `SettingsCatalog`，附带默认值理由，并按四级覆盖（配方默认 < 用户全局 < 按游戏修正 < 用户按游戏）生效。
- **贴近 SteamOS 机制，不搬桌面重量**：遵循 Proton 源码与按游戏缓存机制（FEX 代码缓存、每游戏 Mesa/DXVK/vkd3d 着色器缓存、FEX `AppOverrides`），不引入 `proot`、`pressure-vessel`、X11 或 PulseAudio。
- **原生 Bionic 与零平台库碰撞**：Wine 直接运行在 Android Bionic 上（`API 30`，16 KB 页对齐 ELF）。构建期 H6 SONAME 校验与运行期 `/proc/<pid>/maps` 巡检确保 Wine 进程内零 `libandroid.so` / `libandroid_runtime.so` 污染。
- **克制收敛**：GPU 驱动仅支持 Adreno 7xx/8xx 的 Mesa Turnip（不回退高通系统驱动）；x86 翻译仅使用 FEX-Emu（移除 Box64 兼容包袱）。

---

## 真机实测基准

以下全部数据均在 **联想拯救者 Y700（`HA262AAH`，骁龙 8 Elite / Adreno 830，Android 16）** 上使用纯净 CI 发布的 runtime（`2026.11-m3.1`–`2026.11-m3.7`）实测复现，完整证据见 [`docs/TRACKING.md`](docs/TRACKING.md)。

### 1. 图形链路固定开销微基准（AIO 不限帧）

使用 `AIO-Graphics-Test`（旋转方块测试，衡量 FEX、Wine、DXVK/vkd3d-proton、Turnip 与零拷贝交换链整条链路每帧固定开销，不代表游戏实际帧率），对照旧架构基线（`x86_64 Wine + Box64 + DXVK 3.0.2 + 高通系统驱动`）：

| 图形 API | 翻译路径 | 旧架构基线（Box64 + 高通驱动） | Amphora（FEX + ARM64EC + Turnip） | 提升倍数 |
|---|---|---:|---:|---:|
| **Vulkan (`vk`)** | 直接 Vulkan → Turnip + UBWC (`m3.7`) | 832 FPS | **3,290 FPS** *（64 位）* / 3,243 *（32 位）* | **4.0×** |
| **Direct3D 9 (`dx9`)** | DXVK 3.1.1（含固定功能管线着色器） | 431 FPS *（32 位）* | **6,720 FPS** *（32 位，狂暴模式）* | **15.6×** |
| **Direct3D 11 (`dx11`)** | DXVK 3.1.1 | 926 FPS | **6,023 FPS** *（64 位，狂暴模式）* | **6.5×** |
| **Direct3D 12 (`dx12`)** | vkd3d-proton（`m3.7` UBWC） | 1,140 FPS | **7,468 FPS** *（32 位）* / 6,529 *（64 位）* | **6.6×** |

### 2. 真实 3D 负载与游戏实测（1280×720）

| 负载 / 游戏 | 技术栈与配置 | Y700（Adreno 830）实测结果 |
|---|---|---|
| **GravityMark 1.89** *（20 万小行星 + TAA，167 秒）* | Vulkan · D3D12 (`vkd3d-proton`) · D3D11 (`DXVK`) | **Vulkan：** `30.58 FPS`（`5,110` 分）· **D3D12：** `28.62 FPS`（**Vulkan 的 93.6%**）· **D3D11：** `26.41 FPS`（**Vulkan 的 86.4%**）。每游戏热着色器缓存将 D3D11 CPU 从 `261%` 降至 `137%`、RSS 从 `634` 降至 `549 MiB`。 |
| **最终幻想 XIV：Dawntrail Benchmark v1.1** *（4.85 GB 商业 DX11）* | 720p 最高品质 + FSR，120 秒运行，`wineaaudio` + 日文 CJK | 零崩溃（`2.19 GiB` RSS，日文 UI 与 3D 场景清晰无花屏）。开启 Android fsync 后 `wineserver` CPU 从 **`42.8% → 0.0–3.8%`**，120 秒实时分数从 **`1,168 → 2,389`（+104.5%）**。 |
| **Veloren** *（开源 Rust + `wgpu` 3D 开放世界 RPG）* | 720p Vulkan | 完整 3D 体素风景、水面反射与主菜单 UI 清晰渲染（`934 MiB` RSS）。 |
| **Unigine Heaven 4.0** *（32 位 WoW64）* | Inno Setup 6.0 + DX11（曲面细分）& DX9 | FEX `AppOverrides` 自动为安装器关闭 `X87ReducedPrecision` 实现 10 秒静默安装；经多级目录 `D:\bin\Heaven.exe` 映射，DX11 与 DX9 均正常出画。 |

### 3. 净室 Android fsync 进程内同步突破

Android App 沙箱的 seccomp 策略会直接以 `SIGSYS` 杀掉 `futex_waitv`，导致上游 Proton fsync 无法运行。Amphora 实现了净室 LGPL-2.1 Android fsync 后端（`include/wine/fsync_wtab.h`）：双 `memfd_create` 共享内存 + **640 KiB 无锁位图多路等待表**（2,048 槽 × 2,048 桶，ARM64 Dekker 内存序，单对象直走 `FUTEX_WAIT_BITSET`），且对 `server/protocol.def` 与 `server/inproc_sync.c` **零改动**。

| 同步基准（`synctest64` / 真实引擎） | 纯 `wineserver` | 净室 Android fsync | 性能提升 |
|---|---:|---:|---:|
| `WaitForSingleObject(0)` 轮询 | 30.81 µs/op | **0.10 µs/op** *（0.10–0.13 µs）* | **~296×** |
| 4 线程 Kernel Mutex 竞争 | 21.57 µs/op | **0.69 µs/op** | **31×** |
| 双线程 Event 乒乓 | 61.58 µs/次 | **8.42–28.24 µs/次** | **2.2–7.3×** |
| 4 线程 Job Barrier | 161.39 µs | **48.60–70.44 µs** | **2.3–3.3×** |
| 商业 DX11 引擎（`FFXIV Dawntrail`） | `42.8%` `wineserver` CPU | **`0.0–3.8%` `wineserver` CPU** | **分数 +104.5%** |

通过 `fsyncstress64`（64 线程跨进程混压、`TerminateThread`/`TerminateProcess` + `WAIT_ABANDONED`、100× alertable APC）以及 Wine 上游 `kernel32:sync`（344,774 项）与 `ntdll:sync`（429 项）验证，等待表零回归。

### 4. 系统效率与自动化验证

- **写时复制（COW）薄前缀**：默认前缀从 **688 MiB 降至 2.9 MiB**（866 条指向只读 runtime 仓库的相对链接；含 WoW64 + DXVK/vkd3d-proton 的 1,699 条链接约 4.5 MiB）。新建前缀直接从模板秒级克隆，无需重跑 `wineboot`，写入与 `MoveFileEx(REPLACE_EXISTING)` 自动触发写时复制。
- **零拷贝硬件直扫**：720p 下 `dumpsys SurfaceFlinger` 实测 `usesClientComposition=false`、`composition: 2/2 (DEVICE)`、`RGBA_8888_UBWC`、`compressed: true`，直走高通 DPU 内联硬件旋转器（`SDE Rot-inl-1/2`）。
- **自动化测试矩阵**：真机 **26/26** 冒烟套件（`tools/device/smoke.sh full`，约 122 秒，覆盖 FEX 64/32、三架构 Vulkan、64/32 位 AIO `vk`/`dx8`–`dx12`、`audio64/32`、`tls64/32`、`input64/32`、CJK `font`、严格 `cow` 与 `maps` 零 `libandroid.so` 巡检）+ **267** 项 JVM 单元测试（`sdk` 234 · `app` 23 · `ui` 10）。

---

## 与社区方案的架构对比

以下从系统架构维度客观对比 Amphora 与成熟 Android Windows 兼容项目（**Winlator**、**Mobox**、**GameNative**、**MiceWine**）：

| 对比维度 | Amphora | 传统 Android 方案（Winlator / Mobox / GameNative / MiceWine） |
|---|---|---|
| **产品形态** | **可嵌入 Android SDK**（`:sdk` AAR）+ 薄壳参考 App | 一体化终端启动器 / 容器应用 |
| **C 库与沙箱** | **原生 Android Bionic**（`API 30`，16 KB 页对齐），零 `proot`/`chroot` | 内置 `glibc` rootfs、`proot`、`Termux` 或 bionic-glibc 桥接 |
| **x86/x64 翻译** | **Wine 内置 FEX-Emu**（`libarm64ecfex` / `libwow64fex`，原生 ARM64EC DLL） | 普遍使用 Box64 / Box86（部分分支也在探索 FEX / WoW64） |
| **显示与交换链** | **零 X11 每 `HWND` `SurfaceControl` + `AHardwareBuffer`**（高通 UBWC 硬件直扫） | X11（`Termux-X11` / `XServer`）+ DRI3 / VirGL / Vortek 桥接 |
| **进程内同步** | **净室 640 KiB 无锁 Android fsync**（绕过 seccomp `futex_waitv` 封禁） | 纯 `wineserver` IPC 或受 fd 上限约束的 `esync` |
| **音频后端** | **原生 AAudio 回调驱动**（`wineaaudio.drv`，`USAGE_GAME`） | 基于 Unix Socket 的 PulseAudio / ALSA 守护进程 |
| **前缀存储** | **2.9 MiB 写时复制薄前缀**（模板瞬时克隆，无需重复 `wineboot`） | 每个容器完整复制一份 Wine 前缀（动辄数百 MiB） |
| **构建可复现性** | **钉死版本的 BuildStream CI 配方**（`amphora-engine`，含 SHA-256 与 H6 检查） | 手工打包的容器 rootfs 归档与社区 WCP 补丁包 |

---

## Built with Kiro

Amphora 通过 [`.kiro/`](.kiro/) 结构化工程工作流协同管理三大异构技术栈——**Kotlin/Jetpack Compose（`:sdk` / `:ui` / `:app`）**、**C/Wine/Android NDK（`proton-wine`）** 与 **BuildStream（`amphora-engine`）**：

- **Steering（[`.kiro/steering/`](.kiro/steering/)）**：固化核心架构决策（`architecture-decisions.md`，D1–D17）、SDK 公开/内部边界与 Compose 规范（`kotlin-sdk-conventions.md`），以及「本地热推验证通过后再触发 CI 发布」的设备测试闭环（`device-testing-workflow.md`）。
- **Skills（[`.kiro/skills/`](.kiro/skills/)）**：沉淀 `proton-bionic-porting`、`android-wine-debugging` 与 `buildstream-runtime-release` 三个专项领域手册，记录 Bionic、seccomp、Turnip/gralloc 与 BuildStream 的关键约束。
- **Hooks（[`.kiro/hooks/`](.kiro/hooks/)）**：自动守护工程质量——Kotlin 改动触发格式化与单测门禁（`kotlin-quality-gate.json`）、配方与设置目录一致性守卫（`recipe-and-catalog-guard.json`），以及 Shell 脚本 `shellcheck` + `bash -n` 静态检查（`shell-script-lint.json`）。
- **Specs（[`.kiro/specs/`](.kiro/specs/)）**：以需求 → 设计 → 任务三段式规范（如 `bilingual-i18n/`）驱动多文件特性落地。

---

## 快速开始

### 环境要求

- **构建主机**：JDK 17+，Android SDK（compile/target API 36，minSdk API 30）
- **测试设备**：ARM64 Android 11+（API 30+）且搭载 **Adreno 7xx/8xx** GPU（主力验证机：联想拯救者 Y700 `HA262AAH`，Adreno 830）

### 构建、格式化与测试

```bash
# 格式化 Kotlin 代码（ktlint，intellij_idea 风格，120 列）
./gradlew spotlessApply

# 完整 CI 检查（格式、Android Lint、267 项 JVM 单测、Debug APK）
./gradlew spotlessCheck lint testDebugUnitTest assembleDebug

# 安装至已连接的 Android 设备
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

### 设备端冒烟与跑分套件

```bash
# 快速冒烟（约 20 秒）：FEX 64/32、三架构 Vulkan 离屏、64 位 DX11、32 位 DX9
tools/device/smoke.sh

# 完整 26 项矩阵（约 120 秒）：全后端 64/32 AIO、音频、TLS/HTTPS、手柄/鼠标、CJK 字体、COW、maps
tools/device/smoke.sh full

# 单后端图形微基准（8 秒）
tools/device/aio.sh 64 dx11
```

### 嵌入 SDK（`:sdk`）

`:app` 仅通过公开入口 `AmphoraSdk` 调用引擎：

```kotlin
val sdk = AmphoraSdk.get(applicationContext)

// 读取钉死的 BuildStream 配方与设备硬件信息
val recipe = sdk.recipe
val device = sdk.device()

// 安装钉死的 runtime，从库中选取游戏并启动会话
sdk.runtime.install()
val game = sdk.library.games.value?.firstOrNull() ?: return
sdk.sessions.launch(LaunchTarget.Play(game))
```

---

## 仓库结构

### 本仓库（`amphora-dev/amphora`）

| 路径 | 说明 |
|---|---|
| [`sdk/`](sdk/) | 可嵌入 Android 引擎 AAR（`app.amphora.sdk`）：`RuntimeManager`、`PrefixStore`、`SettingsCatalog`、`SessionController`、`SessionService`、`SurfaceHost`、`SessionAudio`、`SessionGamepad` |
| [`ui/`](ui/) | 黑曜石与赤陶色 Jetpack Compose 设计系统（`app.amphora.ui`） |
| [`app/`](app/) | 仅依赖 `:sdk` 公开 API 的参考薄壳（`app.amphora`） |
| [`tools/`](tools/) | 设备端测试程序与自动化脚本（`smoke.sh`、`aio.sh`、`vktest`、`fextest`、`audiotest`、`tlstest`、`inputtest`、`fonttest`、`cowtest`） |
| [`docs/`](docs/) | 实时进度与实测证据（[`TRACKING.md`](docs/TRACKING.md)）、架构决策（[`12-REWRITE-DESIGN.md`](docs/research/12-REWRITE-DESIGN.md)）、设置目录（[`13-SETTINGS-CATALOG.md`](docs/research/13-SETTINGS-CATALOG.md)）与品牌视觉资产（[`docs/assets/`](docs/assets/)） |

### 配套仓库

- [`amphora-dev/amphora-engine`](https://github.com/amphora-dev/amphora-engine) — 可复现的 BuildStream 配方，由 CI 构建并发布设备端 runtime（Wine、FEX、DXVK、vkd3d-proton、Mesa Turnip、GnuTLS、Noto CJK）
- [`amphora-dev/proton-wine`](https://github.com/amphora-dev/proton-wine) — Valve Proton 11 Experimental（`amphora/exp-11.0-20261027b`）及 Bionic、`wineandroid.drv`、`wineaaudio.drv`、Android fsync 与 `winebus/bus_android.c` 补丁
- [`amphora-dev/buildstream-sdk`](https://github.com/amphora-dev/buildstream-sdk) — 宿主 SDK、Android NDK r29 与 `llvm-mingw` 交叉工具链
- [`amphora-dev/content_manifest`](https://github.com/amphora-dev/content_manifest) — 上游组件提交版本与校验和清单

---

## 开源许可与上游致谢

Amphora 本仓库（`:sdk`、`:ui`、`:app` 与 `tools/`）采用 **[Apache License 2.0](LICENSE)** 协议开源。

由 `amphora-engine` 构建并分发的设备端 runtime 归档包含以下上游开源组件，各自遵循其原始许可证：

| 组件 | 上游项目 | 许可证 |
|---|---|---|
| Wine / Proton | Valve Proton / WineHQ（`proton-wine`） | LGPL-2.1-or-later |
| x86/x64 翻译器 | FEX-Emu | MIT |
| Direct3D 8–11 | DXVK | zlib |
| Direct3D 12 | vkd3d-proton | LGPL-2.1-or-later |
| Vulkan 驱动 | Mesa Turnip（Freedreno） | MIT |
| TLS / 加密库 | GnuTLS、Nettle、GMP | LGPL-2.1+ / LGPL-3.0+ |
| 内置字体 | Noto Sans CJK · JetBrains Mono | SIL OFL-1.1 |
