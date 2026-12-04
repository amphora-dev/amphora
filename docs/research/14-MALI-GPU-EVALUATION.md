# 14 · Mali GPU 适配调研：GDI 修复、PanVK 实测与 Vulkan Wrapper / BCn 评估

日期：2026-12-04  
范围：在**不改变 D4（正式版仅承诺 Adreno + runtime Turnip）**的前提下，评估非高通 Mali 设备在 Amphora 引擎上的可行路径、瓶颈与工程投入产出比。

---

## 一、核心结论

1. **桌面与 GDI 通用底座已打通（已落地）**：`wineandroid.drv` 默认使用非公开的 `PF_BGRA_8888 (5)` 且未声明 `CPU_WRITE_OFTEN`，导致非高通设备在 Android 15/16 上开机 1 秒即因 `libhwui AutoBackendTextureRelease` `SIGABRT` 崩溃。已通过方案 A+ 修复并提交至 `wine-arm64ec`（`b9aa9bb979a`），覆盖 Y700 + 4 台不同厂商 Mali 手机，对 3D 性能零影响。
2. **PanVK (`panvk-kbase-android` v26.3.1) 架构上零侵入可挂入，但驱动远未达到可交付状态**：通过 `WINE_ANDROID_VULKAN_HAL` 直接替换 `libvulkan_panfrost.so`（自带 `HMI` 符号、16 KB 对齐、纯 NDK 依赖），无需改 Wine 代码即可加载并在部分机型跑通离屏 Vulkan 和 DXVK 初始化；但跨 5 台 Mali 真机全线受阻于 WSI 缺失（JM 缺 `SYNC_FD` 导出、CSF `fallback gralloc` 拒收 AHB import）及驱动自身重负载崩溃/挂起。现阶段**不建议**在 `vulkan.c` 中为其编写复杂 WSI 降级逻辑，更**不建议**自行维护 `mali_kbase`。
3. **短期内 Mali 若要做 3D，系统原厂 Vulkan + Vulkan Wrapper（如 `bionic-vulkan-wrapper`）可行性高于 PanVK**，但仍需面对 **BCn 纹理模拟的长尾硬骨头（4×–8× 显存膨胀与格式别名）** 以及各家 OEM 原厂驱动扩展碎片化，本质是维护半个用户态驱动层。建议继续维持 D4 聚焦 Adreno，将 Mali 3D 列为后续独立立项评估项。

---

## 二、已落地修复：方案 A+（`wineandroid.drv` GDI 缓冲）

- **提交**：`wine-arm64ec` 分支 `amphora/exp-11.0-20261123b`，commit `b9aa9bb979a`（`wineandroid: Use RGBA_8888 and CPU_WRITE_OFTEN for GDI window buffers.`）
- **根因**：
  1. 上游 Wine 把 GDI `TextureView` 缓冲格式默认设为 `PF_BGRA_8888 (5)`，不在 Android NDK AHB 公开格式范围内；Adreno gralloc 宽松放行，但 Pixel 9（Tensor G4 / Android 16）等设备的 `libhwui` Skia Vulkan 直接触发 `SIGABRT: Invalid GrBackendTexture`。
  2. 上游未给非 OpenGL 窗口调用 `NATIVE_WINDOW_SET_USAGE`，在 Mali 平台上切到 `PF_RGBA_8888` 时 gralloc 默认可能分配 AFBC 压缩内存，导致 CPU 锁缓冲失败或花屏。
- **4 处改动**：
  1. `dlls/wineandroid.drv/device.c`：默认 `buffer_format` 由 `PF_BGRA_8888` 改为 `PF_RGBA_8888`。
  2. `dlls/wineandroid.drv/device.c`：非 OpenGL 窗口在 `NATIVE_WINDOW_API_CONNECT` 后、`SET_BUFFERS_FORMAT` 前下发 `NATIVE_WINDOW_SET_USAGE(AHARDWAREBUFFER_USAGE_CPU_WRITE_OFTEN)`，强制线性布局避开 Mali AFBC。
  3. `dlls/wineandroid.drv/device.c`：`AHardwareBuffer_lock` 去掉无用的 `CPU_READ_OFTEN`，仅保留 `CPU_WRITE_OFTEN`（允许写合并映射）。
  4. `dlls/wineandroid.drv/window.c`：`android_surface_flush` 按锁定缓冲格式动态交换 R/B 通道（保留显式 `BGRA_8888` 路径），用 `min(buffer.width, buffer.stride)` 钳制行宽，遇到非 32 位格式只打一次 `WARN` 并跳过拷贝防越界写。
- **验证证据**：
  - **本地 Y700（Adreno 830）**：`tools/device/smoke.sh` 7/7 PASS（24s，`aio64-dx11` 3022 fps、`aio32-dx9` 4428 fps）；桌面背景像素实测 `#256f95`（`RGB(37, 111, 149)`），红蓝通道精确无偏色。
  - **FTL Pixel 9（Tensor G4 / Android 16）**：原 1 秒必炸的 `AutoBackendTextureRelease` 崩溃完全消失，`hello64` PASS，截图确认 Wine 青蓝桌面、标题栏和弹窗清晰正常（60 FPS，无 AFBC 花屏）。
  - **FTL Galaxy A35（Exynos 1380 / Android 16）、Moto Edge 40 / 40 Neo（天玑 / Android 14）**：`hello64` 全部 PASS。

---

## 三、5 台 FTL Mali 真机 PanVK 26.3.1 实测矩阵

测试二进制：`zenithblue-oss/panvk-kbase-android` release `panvk-kbase-v26.3.1`（`Mesa-PanVK-Android-v26.3.1-795ca7ff-adrenotools.zip` 中的 `libvulkan_panfrost.so`，33.2 MiB），直接替换 runtime 中的 `libvulkan_freedreno.so`（挂载于 `WINE_ANDROID_VULKAN_HAL`），并搭配方案 A+ `wineandroid.so` 运行 `hello64`、`vktest`（arm64/x64/x86 离屏 + x64 窗口）与 `Unigine Heaven 4.0 DX11`。

| 设备 | SoC / GPU | Android | `hello64` (A+) | 离屏 `vktest` | 窗口 `vktest` (WSI) | `Heaven 4.0 DX11` | 精确根因 |
|---|---|---|---|---|---|---|---|
| **Galaxy A35 5G** (`a35x`) | Exynos 1380 / **Mali-G68 MC5** (v9 JM) | Android 16 (API 36) | PASS | **3/3 PASS** (`arm64`/`x64`/`x86`) | FAIL (`-3`) | **DXVK 初始化并加载完整 `heaven.world` (14.5s) + 96 MiB 曲面细分池**，后 `device reset`，全程黑屏 | ① WSI：`android_vkCreateDevice` 请求 `SYNC_FD` 可导出信号量失败 (`-1000072003`)<br>② 驱动重负载：`kbase: JM atom failed: event=0x42`（`JOB_READ_FAULT`） |
| **Moto Edge 40 Neo** (`manaus`) | 天玑 7030 / **Mali-G610 MC3** (v10 CSF) | Android 14 (API 34) | PASS | `x86` PASS（`arm64`/`x64` 读回全 0） | FAIL (`-1000072003`) | **DXVK 初始化并加载完整 `heaven.world` (12.0s) + 144 MiB 曲面细分池**，提交 300+ job 后 `device reset`，全程黑屏 | ① 过了 `SYNC_FD`，但 `create_image` 导入 AHB 失败 (`-1000072003`)<br>② 驱动重负载：`kbase: timeout on subqueue 0` |
| **Moto Edge 40** (`lyriq`) | 天玑 8020 / **Mali-G77 MC9** (v9 JM) | Android 14 (API 34) | PASS | `arm64`/`x64` PASS（`x86` map `-1`） | FAIL (`-3`) | `Set 1.00 gamma value` 后早退 | 同 A35：PanVK JM `no exportable semaphore` (`-1000072003`) |
| **Pixel 9** (`tokay`) | Tensor G4 / **Mali-G715 MC7** (v11 CSF) | Android 16 (API 36) | PASS | FAIL (`vkCreateDevice -3`) | FAIL (`-3`) | `D3D11CreateDevice` 失败 | Tensor G4 kbase uAPI 1.38 + `coherency mode 31 (none)`，初始化首个 CSF job 10s 超时（`timeout on subqueue 1: seqno 0, insert 192, extract 192`，上游已知） |
| **Galaxy Tab S10+** (`gts10pwifi`) | 天玑 9300+ MT6989 / **Immortalis-G720** (v12 CSF) | Android 16 (API 36) | — | — | — | — | 连续 2 次运行 1.5–3 分钟后反复掉线重试 3 次，FTL 判 `Infrastructure failure` 无日志（高度疑似对应上游 Issue `#65` MT6989 kernel panic） |

### 对 `vulkan.c` 两个 `-1000072003` 的代码审计结论（含 Devin Opus 5.5 联合评审）

- **均非我方传参过严**：`vulkan.c` 的 AHB usage（`GPU_FRAMEBUFFER | GPU_SAMPLED_IMAGE | COMPOSER_OVERLAY`，UBWC 仅对高通 `0x5143` 开启）、`OPTIMAL` tiling、dedicated allocation 均严格符合 Vulkan 与 Android 规范。
- **错误 A（JM：`no exportable semaphore`）**：Android CDD 要求系统 Vulkan 1.1 驱动支持 `SYNC_FD`，PanVK JM 未实现。不仅 present 导出依赖 `SYNC_FD`，`vkAcquireNextImageKHR` 导入端也依赖导入 `fd=-1` 来 signal 应用信号量；若驱动同时不支持导入，Vulkan 规范内没有合法无竞态降级方案（借用应用 queue 会与 DXVK submit 线程并发冲突）。
- **错误 B（CSF：`create_image importing the buffer failed`）**：PanVK NDK 构建缺少 AOSP `IMapper4/5`，日志报 `No gralloc hwmodule detected / Using fallback gralloc implementation`，无法读取厂商 gralloc 分配的 modifier/stride（对应上游 Issue `#51/#52`）。即便改走 `VK_ANDROID_native_buffer`，底层仍过同一个 `u_gralloc`，同样会失败。
- **工程结论**：现阶段**不在 `vulkan.c` 中为 PanVK 做 WSI 降级**；即使 WSI 打通，驱动自身在重型 DX11 下仍会触发 `JOB_READ_FAULT` / `subqueue timeout` / kernel panic。

---

## 四、替代路线评估：系统原厂 Mali Vulkan + Wrapper 与 BCn 难题

### 1. 用 Vulkan Wrapper 走系统原厂 Mali Vulkan 可能性高吗？

**短期可行性明显高于 PanVK**，原因如下：
- **底层驱动稳定性与 WSI 天然过关**：系统自带 `/vendor/lib64/hw/vulkan.*.so`（经 `/system/lib64/libvulkan.so` 加载）受 Android CDD 约束，天然支持 `SYNC_FD` 信号量导入导出与厂商 gralloc AHB import，Amphora 现有 `wineandroid.drv/vulkan.c` 零拷贝 swapchain 理论上可直接上屏，且无内核 panic / 温控失控风险。
- **Amphora 已有现成挂载位**：`wineandroid.drv/vulkan.c` 已支持 `WINE_ANDROID_VULKAN_HAL`（直接替换 HAL，如接入 `libvulkan_wrapper.so`）与 `WINE_ANDROID_VULKAN_LAYER`（在 `wineandroid.drv` 与底层驱动之间链式挂载标准 Vulkan Layer，当前仅对 Fossilize 开启，去掉门控即可泛化）。
- **社区已有验证先例**：`leegao/bionic-vulkan-wrapper`（Mesa `vulkan/wrapper`）与 Vortek 在 Winlator Bionic/CMOD 中已用该路线在天玑/Exynos/Pixel 上跑通大量 DXVK（D3D9/10/11）游戏。
- **边界与天花板**：
  - **D3D9/10/11（DXVK）**：中短期最现实的 Mali 3D 方案。
  - **D3D12（vkd3d-proton）**：原厂 Mali 驱动普遍缺少 `VK_EXT_robustness2`（`nullDescriptor`）、`VK_EXT_mutable_descriptor_type`、完整 bindless/transform feedback 等特性，且 OEM 固件长期不更新、碎片化严重，兼容性远不如 Turnip。
  - **决策边界**：走系统驱动与现有 **D4** 冲突，若推进需先在 `12-REWRITE-DESIGN.md` 中正式修订 D4。

### 2. BCn（BC1–BC7）纹理压缩难以解决吗？

**“跑出画面（80 分）”不难，已有成熟开源实现；真正难的是“长尾不爆内存、不出错（99 分）”：**

| 维度 | 现状与难点 |
|---|---|
| **基础解码（80 分）** | 拦截 `vkCreateImage` / `vkCmdCopyBufferToImage`，将 BC1–BC7 映射为 `RGBA8` / `RGBA16F`，用 **GPU Compute Shader**（如 Granite / leegao `bc1.comp`..`bc7.comp`）在上传时解码。单张 4K 贴图耗时仅数毫秒，比 CPU 软件解码快一个量级。 |
| **难点 1：4×–8× 显存暴涨（最致命）** | BC1 为 4 bpp、BC3/BC5/BC7 为 8 bpp，解成 `RGBA8`（32 bpp）或 `RGBA16F`（64 bpp）后体积膨胀 **4×–8×**。现代 PC 游戏 1.5–3 GB 贴图解压后吃掉 6–12 GB 统一内存，极易触发 Android LMK OOM。进阶方案是 GPU 实时转码成 Mali 原生支持的 **ASTC 4×4（8 bpp）**，但 BC6H/BC7 实时转 ASTC 的画质、法线/HDR 精度与编码复杂度极高。 |
| **难点 2：格式别名与块拷贝** | DXVK 频繁使用 `VK_IMAGE_CREATE_BLOCK_TEXEL_VIEW_COMPATIBLE_BIT`（把 BC 纹理按 `R32G32_UINT` / `R32G32B32A32_UINT` 视图读写）、`SRGB/UNORM` 混用、非对齐子区域拷贝、1×1/2×2 尾部 mip 与 GPU 回读。一旦底层改成了未压缩 `VkImage`，所有 `vkCmdCopyImage` / `CopyBufferToImage` / `CopyImageToBuffer` / `ImageView` 都要逐一拦截重写。 |
| **难点 3：同步与管线屏障** | Compute 解码要求目标图像带 `STORAGE_IMAGE` 且在 `GENERAL` layout 写入，Wrapper 必须在应用 command buffer 中正确插入 transfer→compute→fragment 屏障；任何漏同步都会引起花屏或 GPU hang。 |
| **难点 4：非 BCn 的扩展碎片** | 除 BCn 外，不同版本原厂 Mali 驱动还会随机缺少 `transform_feedback`、`robustness2`、`custom_border_color`、`depthClamp` 等，需要 Wrapper 持续打补丁与 SPIR-V 重写——**长期维护成本等价于维护半个图形驱动**。 |

---

## 五、后续建议

1. **当前阶段**：保持 D4 不变（正式版聚焦 Adreno + Turnip）；将已验证的方案 A+（`wine-arm64ec` `b9aa9bb979a`）随下一次 Wine 升级自然合入 runtime，直接补齐非高通机型的 GDI/桌面可用性。
2. **若未来正式立项支持 Mali**：
   - **第一步低成本验证**：在 FTL 的 Pixel 9 / Galaxy A35 / Tab S10+ 上直接用**不带 Wrapper 的系统原厂 Mali Vulkan** 跑一遍 `vktest-window` 与 DXVK 能力探测（确认 WSI 零拷贝一次过 + 摸清各代 Mali 原厂驱动实际缺哪些扩展）。
   - **第二步路线选择**：短期体验优先集成/评估开源 `bionic-vulkan-wrapper`（通过 `WINE_ANDROID_VULKAN_HAL` 或 `WINE_ANDROID_VULKAN_LAYER` 零侵入挂载，不自研 BCn 编码器）；中长期持续跟踪 `panvk-kbase-android` 上游对 `SYNC_FD`、`IMapper` gralloc 与 CSF 稳定性的演进。
