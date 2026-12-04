<p align="center">
  <img src="docs/assets/amphora-banner.svg" alt="Amphora — 原生 Android Windows 游戏运行引擎 SDK" width="100%" />
</p>

<p align="center">
  <a href="LICENSE"><img src="https://img.shields.io/badge/License-Apache--2.0-F2784B?style=flat-square&labelColor=131518" alt="License: Apache-2.0" /></a>
  <img src="https://img.shields.io/badge/Android-API%2031%2B-3DD9AC?style=flat-square&labelColor=131518" alt="Android API 31+" />
  <img src="https://img.shields.io/badge/Wine-Proton%2011%20ARM64EC-7FA6FF?style=flat-square&labelColor=131518" alt="Wine: Proton 11 ARM64EC" />
  <img src="https://img.shields.io/badge/GPU-Mesa%20Turnip%2026.3.1-F5B841?style=flat-square&labelColor=131518" alt="GPU: Mesa Turnip 26.3.1" />
  <a href="https://github.com/amphora-dev/amphora-engine"><img src="https://img.shields.io/badge/Build-BuildStream%20CI-B797F2?style=flat-square&labelColor=131518" alt="Build: BuildStream" /></a>
</p>

<p align="center">
  <a href="README.md">English</a> &nbsp;·&nbsp; <strong>简体中文</strong>
</p>

---

**Amphora** 是一个可嵌入的 Apache-2.0 Android 运行时 SDK（`:sdk` AAR，`1.1 MiB`），直接在 Android Bionic 上原生运行 Windows x86/x64 游戏——**零 glibc 容器、零 `proot`、零 X11/Wayland、零 PulseAudio**。它将 Valve **Proton 11**（`aarch64` + `arm64ec`）、**FEX-Emu**、**DXVK 3.1.1**、**vkd3d-proton** 与 **Mesa Turnip 26.3.1** 直连 Android `SurfaceControl` + UBWC、`AAudio`、`memfd` 手柄与净室 Android `fsync`。

| 性能（`Heaven 4.0`，Y700） | 磁盘占用（不含游戏本体） | 同步（Android `fsync`） | 自动化验证（`2026.12-m3.22`） |
|---|---|---|---|
| **`71.97 FPS`** 热机 / **`75.58 FPS`** 冷机峰值<br/>领先 X11 **`+54–62%`** · Wayland **`+25–28%`** | **`0.59 GiB`** 磁盘（**小 `6–12×`**）<br/>总下载 `85.9 MiB`（`3.65 MiB` APK + `82.3 MiB` `.tar.xz`） | **`296×`** 轮询加速（`0.10 µs`）<br/>DX11 分数 **`+104.5%`**（`wineserver` `42.8%→0–3.8%`） | Y700 **41** 项冒烟 · **9** 台真机 / **5** 家厂商<br/>云端 Arm **31/31** · **351+** 项 JVM/PBT |

> 已在 **5 家厂商 9 台物理真机** 上验证 **Adreno 730 / 735 / 740 / 750 / 830**（Android 12–16；主力机：**联想拯救者 Y700 `HA262AAH`**，涵盖三星 S25 Ultra / S24 / S23 / S23 Ultra / Tab S8 Ultra、小米 14 HyperOS 纯 64 位、摩托罗拉 razr+ 2024 折叠屏、Google Pixel 6 + Mali GDI 修复）。路线与完整记录见 [`docs/TRACKING.md`](docs/TRACKING.md) · [`docs/research/12-REWRITE-DESIGN.md`](docs/research/12-REWRITE-DESIGN.md)。

---

## 系统架构

<p align="center">
  <img src="docs/assets/amphora-architecture.svg" alt="Amphora 三层原生 Android 架构图" width="100%" />
</p>

### 设计原则

- **像 Prettier 一样的单一配方（Recipe）**：每个版本在 `sdk/src/main/assets/amphora/recipe.json` 钉住一套由 BuildStream CI 构建并校验的唯一最佳组合。所有设置收口于 `SettingsCatalog`，附带默认值理由，并按四级覆盖（配方默认 < 用户全局 < 按游戏修正 < 用户按游戏）生效。
- **贴近 SteamOS 机制，不搬桌面重量**：遵循 Proton 源码与按游戏缓存机制（统一 `FEX_DISKCACHEPATH`、Mesa-DB + DXVK/vkd3d 着色器缓存、无 Loader **Fossilize** 跨 GPU 预热与开源 [`amphora-cache`](https://github.com/amphora-dev/amphora-cache) 云着色器池、FEX `AppOverrides`），不引入 `proot`、`pressure-vessel`、X11 或 PulseAudio。
- **原生 Bionic 与零平台库碰撞**：Wine 直接运行在 Android Bionic 上（Android 12+ / `API 31+` SDK，16 KB 页对齐 ELF）。构建期 H6 SONAME 校验与运行期 `/proc/<pid>/maps` 巡检确保 Wine 进程内零 `libandroid.so` / `libandroid_runtime.so` 污染。
- **克制收敛**：GPU 驱动仅支持已实机验证的 Adreno 730/735/740/750/830 Mesa Turnip（含 Adreno 740 KGSL `CP_REG_RMW` UBWC 修复，不回退高通系统驱动）；x86 翻译仅使用 FEX-Emu（移除 Box64 兼容包袱）。

---

## 真机实测基准

以下全部数据均在 **联想拯救者 Y700（`HA262AAH`，骁龙 8 Elite / Adreno 830，Android 16）** 以及 5 家厂商多台 Firebase Test Lab 物理真机上使用纯净 CI 发布的 runtime（`2026.11-m3.1`–`2026.12-m3.22`）实测复现，完整证据见 [`docs/TRACKING.md`](docs/TRACKING.md)。

### 0. 四家同平板同条件基准对照（`Unigine Heaven 4.0`，720p DX11 High）

完整 26 场景 / 260.7 秒跑分（`1280×720` 全屏，DX11 High，Tessellation Normal，AA Off，同一台联想拯救者 Y700）：

| 方案 | 渲染与显示链路 | 平均帧率 | Amphora 领先幅度 |
|---|---|---:|---:|
| **Amphora（`2026.12-m3.18` 默认）** | **零 X11 / 零 Wayland · 原生 Bionic + UBWC（`DEVICE`）** | **71.97 FPS** *（热机 70.31 / **纯冷机 75.58**）* | **基线（18,759 / 19,700 帧）** |
| **Amphora（强制 `TU_DEBUG=noconform,nolrz`）** | 相同原生链路，对照关闭 LRZ 验证纯架构收益 | **67.97 FPS** | *仍领先 GameNative +52.7%* |
| **DroidDeck** | Proton 11 · `gamescope` Wayland · SteamOS 容器（`sysmem`） | 56.45 FPS | **Amphora +24.6%–27.5%** |
| **WinNative `v0.8.0-beta`** | Mesa 26.3（`WN-Turnip-1.19-b`）· X11 / Vulkan Wrapper | 45.63 FPS | **Amphora +54.1%–57.7%** |
| **GameNative `v1.4.2`** | Mesa 26.2（`Turnip Gen8 V30`）· X11 / Vulkan Wrapper（`nolrz`） | 44.52 FPS | **Amphora +57.9%–61.7%** |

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
| **GravityMark 1.89** *（20 万小行星 + TAA，167 秒）* | Vulkan · D3D12 (`vkd3d-proton`) · D3D11 (`DXVK`) | **Vulkan：** `30.58 FPS`（`5,110` 分）· **D3D12：** **Vulkan 的 98.0%**（`m3.14`–`m3.16`，较 `m3.4` 的 `93.6%` 进一步提升）· **D3D11：** `26.41 FPS`（**Vulkan 的 86.4%**）。每游戏热着色器缓存将 D3D11 CPU 从 `261%` 降至 `137%`、RSS 从 `634` 降至 `549 MiB`。 |
| **Unreal Engine 5.7.4** *（`OdinUnrealSample v2.1.0`，2.9 GB）* | DX12（`vkd3d-proton` + Agility SDK + Lumen） | 开箱直进大厅（`Adreno 830v1`，SM 6.7，10-bit `RGBA_1010102_UBWC` HWC `DEVICE` 直出，0 欠载）。 |
| **Unity 6** *（`YARG v0.15.0`，Unity `6000.3.5f2`）* | DX11（`DXVK`）+ BASS 音频 | 开箱 **115.9 FPS**（`DEVICE` + UBWC，0 欠载）。 |
| **SuperTuxKart 1.5** *（开源 3D 竞速）* | 原生 Vulkan 1.4 · OpenGL（`Zink`） | **120.00 FPS 满帧锁死**（`1% Low 120.00`，`P99 8.33 ms`，H.264 硬件录屏 **0.00 FPS 损失**）· Zink **66.96 FPS**。 |
| **OpenRA** *(`.NET 6`)* · **Thrive** *(Godot 4.7 `.NET 8`)* · **Cave Story** | 自动 `icu=` 护盾 · DXVK / Vulkan / Zink | **OpenRA：** `118.11 FPS`（HTTPS 正常）· **Thrive：** `72.34 FPS` · **Cave Story（32 位）：** `50.07 FPS` 满帧 · **Factorio Demo：** `60.0 FPS` 稳锁。 |
| **街头霸王 6 Benchmark** *（3A DX12 RE 引擎）* | DX12（`vkd3d-proton`）· 720p Normal 无边框 | 热着色器全流程 **60/100**（**Fighting Ground `54.99 FPS`**、Battle Hub `40.76 FPS`、World Tour `34.63 FPS`；`DEVICE` + `RGBA_8888_UBWC`，已发布 `83.68 MiB` 云端 `.foz` 合并池）。 |
| **最终幻想 XV Benchmark** *（3A DX11）* | DX11（`DXVK`）· 720p Lite | **`57.7–59.0 FPS`**；`m3.22` 移除 `wineandroid.drv` 无用 `ntoskrnl` 导入后，原版注册表零修改直接通过 `WinVerifyTrust` 签名校验。 |
| **最终幻想 XIV：Dawntrail Benchmark v1.1** *（4.85 GB 商业 DX11）* | 720p 最高品质 + FSR，120 秒运行，`wineaaudio` + 日文 CJK | 零崩溃（`2.19 GiB` RSS，日文 UI 与 3D 场景清晰无花屏）。开启 Android fsync 后 `wineserver` CPU 从 **`42.8% → 0.0–3.8%`**，120 秒实时分数从 **`1,168 → 2,389`（+104.5%）**。 |
| **Veloren** *（开源 Rust + `wgpu` 3D 开放世界 RPG）* | 720p Vulkan + WGI 手柄 | 完整 3D 体素风景、水面反射与 WGI `NonRoamableId` 手柄开箱可用（`934 MiB` RSS）。 |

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

- **四家同平板实测空间占用（干净重装 + 1 个游戏前缀，均剔除游戏本体，Y700）**：
  - **Amphora（`2026.12-m3.21` / `m3.22`）**：磁盘仅 **`0.59 GiB`**（`/data/user/0/app.amphora` `597 MiB` + Release APK `3.49–3.65 MiB`；`v0.1.3` 首次总下载 **`85.9 MiB`**，含 `82.3 MiB` `.tar.xz` runtime，单游戏 COW 前缀 **`5 MiB`**，`:sdk` AAR `1.1 MiB`）。
  - **WinNative `v0.8.0-beta`**：**`3.6 GiB`**（**6.1×**；仅 APK 就 `581 MiB`，单前缀 `1,141 MiB`）。
  - **GameNative `v1.4.2`**：**`4.1 GiB`**（**6.9×**；仅 APK 就 `548 MiB`，单前缀 `343 MiB`）。
  - **DroidDeck**：**`7.0 GiB`**（**11.9×**；`100 MiB` APK + SteamOS 容器/Proton/SteamRT + `1,132 MiB` compatdata，已剔除 `2.7 GiB` Steam 游戏）。
- **无损体积工程（`m3.18`–`m3.22`）**：ARM64/ARM64EC 16 KB PE 对齐 + `--strip-all` + `--gc-sections` + 确定性 `.tar.xz`（纯 Java `org.tukaani:xz`）将 1,801 文件完整 Runtime（含 Fossilize）从 **212.1 → 82.3 MiB 下载（-61.2%）**、**1,010.0 → 575.7 MiB 解包（-43.0%）**；`:sdk` 剥离 `material-icons-extended`（**-34 MB / -11,123 类**），APK `resources.arsc` **-81%**。
- **无 Loader 跨 GPU Fossilize、云着色器池与 `m3.21`–`m3.22` 引擎修复**：在 Turnip HAL 之上免 Khronos Loader 直接串联 `libVkLayer_fossilize.so`，配合 [`amphora-cache`](https://github.com/amphora-dev/amphora-cache) 云着色器池（Cloudflare Worker + R2，支持 **95 MiB** 流式上传与 **256 MiB** R2 分片合并池、`JobScheduler` 后台增量上传、`sync`/`download`/`off` 开关与静默熔断），将 Y700（`A830`）录制的 `1.1 MiB` `.foz` 在冷启动 Galaxy S24（`A750`，`1.0 s`）与 Tab S8 Ultra（`A730`，`1.5 s`）上实现 **`0 B` 新增运行时编译（100% 跨代命中）**，并支持 **`83.68 MiB` 街霸 6** 大池；Turnip KGSL `CP_REG_RMW` 补丁原子保留 `TP_UBWC_FLAG_HINT`，零环境变量根治 Galaxy S23（`A740`，Android 15 / One UI 7）UBWC 黑块花屏，帧率升至 **41.9 FPS（较 `noubwc` 27.8 FPS 提升 +50.7%）**且 Android 13 机型零回归；`m3.22` 同时移除 `wineandroid.drv` 无用 `ntoskrnl` 导入（修复 `WinVerifyTrust` 退出）并暴露原生 3D 交换链帧时间戳（`wine_drain_presents`）与首帧 `ALooper` 回调（`framePresented`）。
- **写时复制（COW）薄前缀**：默认前缀从 **688 MiB 降至 2.9 MiB**（866 条指向只读 runtime 仓库的相对链接；含 WoW64 + DXVK/vkd3d-proton 约 4.3–6.7 MiB）。新建前缀直接从模板秒级克隆，无需重跑 `wineboot`，写入与 `MoveFileEx(REPLACE_EXISTING)` 自动触发写时复制。
- **零拷贝硬件直扫**：720p 下 `dumpsys SurfaceFlinger` 实测 `usesClientComposition=false`、`composition: 2/2 (DEVICE)`、`RGBA_8888_UBWC`（UE5 支持 10-bit `RGBA_1010102_UBWC`）、`compressed: true`，直走高通 DPU 内联硬件旋转器（`SDE Rot-inl-1/2`）。
- **自动化测试矩阵与 Kiro 7 件套**：真机 **41 项**完整冒烟套件（`tools/device/smoke.sh full`：**39/39** 172 秒 + `crash64/32` 崩溃探针）、**5 家厂商 9 台物理真机与 5 代骁龙 GPU 验证**（`A730`/`A735`/`A740`/`A750`/`A830` + Pixel 6 / Mali GDI 修复）、云端 OCI Arm `device-smoke` CI（**31/31**）、**351+** 项 JVM 单元测试与属性测试，以及 `.kiro/` Steering、Skills、Hooks、Specs、自定义 Agent（`recipe-auditor`、`device-diagnostician`）与纯 Python MCP 服务（`tools/mcp/amphora_mcp.py`，5/5 通过）。

---

## 与社区方案的架构对比

以下从系统架构维度客观对比 Amphora 与成熟 Android Windows 兼容项目（**Winlator**、**Mobox**、**GameNative**、**MiceWine**）：

| 对比维度 | Amphora | 传统 Android 方案（Winlator / Mobox / GameNative / MiceWine） |
|---|---|---|
| **产品形态** | **可嵌入 Android SDK**（`:sdk` AAR）+ 薄壳参考 App | 一体化终端启动器 / 容器应用 |
| **C 库与沙箱** | **原生 Android Bionic**（`API 31+` SDK，16 KB 页对齐），零 `proot`/`chroot` | 内置 `glibc` rootfs、`proot`、`Termux` 或 bionic-glibc 桥接 |
| **x86/x64 翻译** | **Wine 内置 FEX-Emu**（`libarm64ecfex` / `libwow64fex`，原生 ARM64EC DLL） | 普遍使用 Box64 / Box86（部分分支也在探索 FEX / WoW64） |
| **显示与交换链** | **零 X11 每 `HWND` `SurfaceControl` + `AHardwareBuffer`**（高通 UBWC 硬件直扫） | X11（`Termux-X11` / `XServer`）+ DRI3 / VirGL / Vortek 桥接 |
| **进程内同步** | **净室 640 KiB 无锁 Android fsync**（绕过 seccomp `futex_waitv` 封禁） | 纯 `wineserver` IPC 或受 fd 上限约束的 `esync` |
| **音频后端** | **原生 AAudio 回调驱动**（`wineaaudio.drv`，`USAGE_GAME`） | 基于 Unix Socket 的 PulseAudio / ALSA 守护进程 |
| **前缀存储** | **2.9 MiB 写时复制薄前缀**（模板瞬时克隆，无需重复 `wineboot`） | 每个容器完整复制一份 Wine 前缀（动辄数百 MiB） |
| **构建可复现性** | **钉死版本的 BuildStream CI 配方**（`amphora-engine`，含 SHA-256 与 H6 检查） | 手工打包的容器 rootfs 归档与社区 WCP 补丁包 |

---

## 快速开始

### 环境要求

- **构建主机**：JDK 17+，Android SDK（compileSdk 37，targetSdk 36，minSdk 31）
- **测试设备**：ARM64 Android 12+（API 31+）且搭载 **Adreno 7xx/8xx** GPU（已在 5 家厂商 9 台物理真机上验证 Adreno 730 / 735 / 740 / 750 / 830；主力验证机：联想拯救者 Y700 `HA262AAH`，Adreno 830）

### 构建、格式化与测试

```bash
# 格式化 Kotlin 代码（ktlint，intellij_idea 风格，120 列）
./gradlew spotlessApply

# 完整 CI 检查（格式、Android Lint、JVM 单测与属性测试、Debug APK）
./gradlew spotlessCheck lint testDebugUnitTest assembleDebug

# 安装至已连接的 Android 设备
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

### 设备端冒烟与跑分套件

```bash
# 快速冒烟（约 20 秒）：FEX 64/32、三架构 Vulkan 离屏、64 位 DX11、32 位 DX9
tools/device/smoke.sh

# 完整 39 项矩阵：全后端 64/32 AIO（含 GL/DX7）、presentwait、音频、媒体解码、TLS/HTTPS、DNS、手柄/鼠标、CJK 字体、COW、maps、winver、fsync 压测与 P0 回归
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
| [`tools/`](tools/) | 设备端测试程序与自动化脚本（`smoke.sh`、`aio.sh`、`vktest`、`fextest`、`audiotest`、`tlstest`、`dnstest`、`inputtest`、`fonttest`、`cowtest`、`synctest`） |
| [`docs/`](docs/) | 实时进度与实测证据（[`TRACKING.md`](docs/TRACKING.md)）、架构决策（[`12-REWRITE-DESIGN.md`](docs/research/12-REWRITE-DESIGN.md)）、设置目录（[`13-SETTINGS-CATALOG.md`](docs/research/13-SETTINGS-CATALOG.md)）与品牌/博客视觉资产（[`docs/assets/`](docs/assets/)） |
| [`.kiro/`](.kiro/) | Kiro 架构转向规则（D1–D17）、3 项移植技能、3 条自动化 v1 保存钩子与正式规格（`settings-pbt`、`bilingual-i18n`） |

### 配套仓库

- [`amphora-dev/amphora-engine`](https://github.com/amphora-dev/amphora-engine) — 可复现的 BuildStream 配方，由 CI 构建并发布设备端 runtime（Wine、FEX、DXVK、vkd3d-proton、Mesa Turnip 含 `CP_REG_RMW` UBWC 修复、Mesa WGL/Zink、Fossilize、GStreamer/FFmpeg、GnuTLS、Noto CJK）
- [`amphora-dev/proton-wine`](https://github.com/amphora-dev/proton-wine) — Valve Proton 11 Experimental（`amphora/exp-11.0-20261123b`）及 Bionic、`wineandroid.drv`（UBWC、`VK_KHR_present_wait{,2}`、无 Loader Fossilize 层串联、原生 3D 帧时间戳与首帧回调）、`wineaaudio.drv`、`winegstreamer`/`winedmo`、Android fsync 与 `winebus/bus_android.c` 补丁
- [`amphora-dev/amphora-cache`](https://github.com/amphora-dev/amphora-cache) — 开源 Cloudflare Worker + R2 众包 Fossilize 云着色器池（95 MiB 流式上传 / 256 MiB 分片池）与自动化 `fossilize-merge-db` 去重服务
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
