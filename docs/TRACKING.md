# 进度

> 只记当前状态和可复现的证据；决策和理由在 [`research/12-REWRITE-DESIGN.md`](research/12-REWRITE-DESIGN.md)。

## 里程碑 1：Bionic 构建 + 出画（完成，2026-11-15 更新）

**过关标准已达到**：Y700 上 cmd、wineconsole、记事本出画，能输入文字。

| 项 | 状态 | 证据 |
|---|---|---|
| 源码 | Valve Wine Experimental `7b3ceaf8644b`（`experimental-11.0-20261027b`）+ 我们的补丁，分支 `amphora/exp-11.0-20261027b`（本地 `~/co/github/wine-arm64ec`，已推到 `amphora-dev/proton-wine`） | 见下面\"补丁清单\" |
| 构建 | aarch64 unix（NDK r29，API 30，16 KB 页）+ PE aarch64 / arm64ec / i386（llvm-mingw 20261020）；只链 FreeType | 当时用分支里的 `amphora/Dockerfile`、`amphora/build.sh`，现在由 amphora-engine 的 `scripts/wine.sh` 构建；首次全量编译整棵树只有 14 个错误，都在下表 |
| 无界面 | `wine cmd /c "echo … & ver"` 输出 `Microsoft Windows 10.0.19045`；wineboot 建前缀成功 | app 沙箱里经 `run-as` 运行 |
| 出画 | App（`app.amphora.next`，Wine 自带的 `WineActivity`）起 `explorer /desktop=shell,,android`；wineconsole、记事本窗口正常绘制，键盘输入可用 | 截图在会话里；本仓库提交 `4efaf0f` 的 `app/` |
| SDK + 壳（2026-11-12） | `app.amphora`（`:sdk` 的 `SessionActivity` + Kotlin 的窗口树，取代 `WineActivity`）：App 内下载、校验、解包 runtime `amphora-wine-11.0-280718371b09`；命令提示符、记事本出画，桌面 1280×720 等比铺满屏幕；不点窗口直接打字可用；返回键开会话菜单，"结束会话"后没有残留 Wine 进程；会话日志可在 App 里看 | Y700 上实测；单元测试 sdk 193、app 23、ui 10（2026-11-15） |
| 前缀写时复制（D13） | 通过：8 种操作全部成功，共享仓库文件内容、权限、xattr 都不变 | 本仓库 `tools/cowtest/`，见 12 §3.3 |
| 薄前缀（D13，2026-11-15） | 模板在设备上每个 runtime 建一次（无界面 `wineboot --init`，Y700 上 7.3 秒），和 runtime 文件逐字节相同的 866 个文件换成指向 runtime 目录的相对链接，剩 32 个实体文件 2.36 MiB；前缀从模板复制，不再跑 wineboot。`default` 前缀从 688 MiB 降到 2.9 MiB（`du`），旧前缀在下次启动时自动重建，`C:\users` 搬到 `userdata/` 保留 | Y700 实测：经 App 启动记事本、命令提示符、扫雷和一个加进库的游戏（自己的前缀，D: 指向游戏目录）；cmd 里追加写 `C:\windows\notepad.exe` 后前缀里变成实体文件、runtime 里的哈希不变；删 `system32\winemine.exe` 只删链接；`%USERPROFILE%` 的写入落在 `userdata/`；系统页"重建"后再启动，被删的文件回来、`userdata` 里的文件还在；移除游戏后它的前缀和 `userdata` 都删掉，游戏目录不动。和 12 §3.3 原方案的差别见该节末尾 |
| 系统调用探针 | `futex_waitv` 被 app seccomp 杀掉（fsync 在 Android app 里用不了）；`userfaultfd`、`memfd_create`、`pidfd_open` 可用；`set_robust_list` 被杀 | 本仓库 `tools/probe/syscalls.c`，M1 宿主（提交 `4efaf0f` 的 `app/`）的 `amphora.exec` 钩子 |

**补丁清单**（相对 Valve tag，按用途）：

| 用途 | 提交 | 说明 |
|---|---|---|
| Bionic 编译 | M1 阶段临时关掉 fsync（Bionic 没有 `shm_open`，`2026.11-m3.5` 起已改为 D16 Android fsync 重新开启）；`M_PERTURB` 缺失时跳过；`--disable-amd_ags_x64`（要 libdrm） | 首次编译的全部 C 错误 |
| Valve 的 bug | `uffd_tmp_defs.h` 在所有非 x86_64 架构上把 `__NR_userfaultfd` 定成 i386 的 374；arm64 上这个号不存在，app seccomp 直接杀进程 | 可以报给 Valve |
| SELinux execmod | 无重定位的可执行节先设 R+X 再重定位（旧仓库 `a177c89b75`）；仍被拒时把页搬到匿名内存 | 不修则 ntdll.dll 映射失败 |
| wineandroid | Twaik Yont 的拆进程系列 34 个 + Rémi Bernon 1 个 + 旧仓库对 Proton win32u ABI 的 5 个适配；旧仓库的 Box64 / WSI 改动全部没带（D5、D14） | 全部干净 cherry-pick |
| 键盘输入 | 桌面窗口建好时把它所在的桌面设成输入桌面（`280718371b09`）。键盘事件不带窗口，wineserver 把它排到窗口站的输入桌面，也就是窗口站里第一个建的桌面，不是 explorer 给视图建的 `shell`；鼠标事件带窗口，会顺带切过来 | 不修则程序启动后要先点一下才能打字 |
| 薄前缀 | wineserver `open_fd()` 写时复制（`WINE_COW_STORE`）；`SetFileAttributesW` 按 Windows 的做法带 `FILE_WRITE_ATTRIBUTES` 打开 | 后者不改的话，改属性会经链接改到仓库文件的权限和 xattr |
| 补丁（M3 图形） | `wineandroid` 交换链 + Turnip HAL 加载 + 帧率控制（`2421d241e4`..`061cda5ec2`）；win32u 1.0 实例下用 `vkGetPhysicalDeviceProperties2KHR`（`770268ec7a`）；按 `AHardwareBuffer_isSupported()` 过滤 Vulkan surface 格式，避免不支持 10-bit `R10G10B10A2` gralloc 的驱动建交换链失败（`5f55868172`） | 见里程碑 3 |
| 补丁（`2026.11-m3.3`–`m3.4`） | `wineandroid` IPC/fd 强化（`5c069e5d8b`）；Android `LC_ALL`/`LANG` 区域回退（`0ee9846c81`）；UTF-8 BOM `wine.inf` 注册 Georgia 与 45 条 CJK 替换（`931eb958d9`）；`loader` 跳过 Android `/proc/self/exe` 探测（`6751bbf365`）；`wineandroid` 仅加载 `libnativewindow.so`、把 `libandroid.so` 留给 JNI 宿主（`e132833397`）；`crypt32` 增加 Android 14+ `/apex/com.android.conscrypt/cacerts`（`8c6545be78`）；原生 Android AAudio 音频驱动 `wineaaudio.drv` 含 WoW64 thunk 与 MIDI/AUX 桩（`0618383dd3`） | 见下方 `2026.11-m3.4` 实测 |
| 补丁（`2026.11-m3.5`） | `server/fd.c` 允许 `MoveFileEx(REPLACE_EXISTING)` 替换只读 COW 符号链接（`570f501353`）；回移上游 `707bb01fbf` 修复 `alert_fd` 误关（`3f231ddb22`）；Android fsync（双 `memfd_create` + 净室 640 KiB 无锁位图多路等待表 `include/wine/fsync_wtab.h`，`d3b5355391` + `d2e1d5c2bb`）；`NtDelayExecution(TRUE)` 超时返回 `STATUS_SUCCESS`（`70cb482d51`）；ARM64 调试寄存器清零与 SEH 无进展防死循环（`c6205c3fb3`）；修复 `virtual_free_teb` 释放 `ChpeV2CpuAreaInfo` 漏减 `kernel_stack_guard_size` 导致的每线程 1 MB 栈泄漏（`3a5be05af9`）；39 位 Android VA 地址池下移至 `0x5000000000` 并重定位超 512 GiB 固定分配（`33d31c8cee`） | 见下方 `2026.11-m3.5` 实测 |
| 补丁（`2026.11-m3.6`） | 共享协议 `include/wine/android_gamepad.h` + `wineandroid.drv/gamepad_host.c` 宿主手柄中枢（每手柄 `memfd` seqlock + `eventfd`，复用 `WINE_ANDROID_SOCKET` `IOCTL_GAMEPAD_CONNECT`）+ `winebus.sys/bus_android.c` 原生 Android 手柄后端（`desc.is_gamepad = TRUE` + 非阻塞震动回传，零 `libandroid.so`）+ `wineandroid.drv` `ANDROID_ClipCursor` 指针捕获与 `relative_motion_event` 相对鼠标（`b8c258835c28`） | 见下方 `2026.11-m3.6` 实测 |
| 补丁（`2026.11-m3.7`） | `wineandroid.drv` 高通（`vendor_id == 0x5143`）交换链启用 UBWC（`GRALLOC_USAGE_PRIVATE_ALLOC_UBWC = 1ULL << 28`，失败自动回退 linear，可用 `WINE_ANDROID_SWAPCHAIN_UBWC=0` 关闭）+ 非 FIFO 6 缓冲与 3 级 fence 优先级（`PRESENT_RELEASE_DISPLAY` 避开未触发的 DPU 退役 fence，`8c84654c3c6`）；`kernelbase` ARM64EC 进程 `GetNativeSystemInfo` 返回 `AMD64`（`a1c4137b449`）；`ntdll`/`wow64` `NtReadFile` 遇到 FEX 写保护 RWX 代码页时用原子无操作写触发 FEX JIT 失效解锁并重试一次（`30ed0aa5217`）；`ntdll/unix` `NtPowerInformation(ProcessorInformation)` 500 ms 单调缓存（`618053e67e4`） | 见下方 `2026.11-m3.7` 实测 |
| 补丁（`2026.11-m3.8`–`m3.9`） | `nsiproxy` Android 11+ `if_nameindex()==NULL` 回退 `getifaddrs()`（`e2c9382476`）与 `/proc/net/route` 不可读保留回环路由（`e45a77ddca`）；`win32u`/`wineandroid` `WS_EX_LAYERED` 透明像素穿透（`8f3187f468`）；`win32u` 字体同分保留首个 scalable（`0591d28b29`）；`dnsapi` 原生 Android RFC 1035 解析器（读宿主 `WINE_ANDROID_RESOLV_CONF`，支持 UDP/TCP 自动回退、搜索域、64/32 位 WoW64，零 `libandroid.so`，`4ceb8b9e7f`） | 见下方 `2026.11-m3.8`、`m3.9` 实测 |
| 补丁（`2026.11-m3.11`） | `wineandroid.drv` 实现 `VK_KHR_present_id{,2}` 与 `VK_KHR_present_wait{,2}`（`c23fd998caa4`）：宿主 `present.c` 在 `OnComplete` 经 `ASurfaceTransactionStats_getPresentFenceFd`（API 29）回传 `PRESENT_COMPLETE` + 展示 fence，`vulkan.c` 用 leader-follower `cond` + `eventfd` 同步并发等待并在 `IMMEDIATE`/`unlimited` 下按 GPU render fence 立即完成，零 `libandroid.so`、零 `win32u`/`winevulkan` 改动 | 见下方 `2026.11-m3.11` 实测 |
| 补丁（`2026.11-m3.12`） | `winegstreamer/unixlib.c` 与 `winedmo/{unix_demuxer.c,libavcodec/pcm_byte_order_reverse_bsf.c}`（`222564058ef4`）：Android 下跳过 `GST_GL_WINDOW=x11` / `gst_gl_display_new()`（走 aarch64 CPU 路径，零系统 EGL/GLESv2）；`media_converter_init()` 仅在配置 `MEDIACONV_*` 时注册以免 `protonaudioconverterbin`（`MARGINAL+1`）抢占 `avdec_wmav*`（`MARGINAL`）；`winedmo` 大端 PCM 字节序反转兼容 FFmpeg 7（`LIBAVCODEC_VERSION_MAJOR >= 59`） | 见下方 `2026.11-m3.12` 实测 |
| 补丁（`2026.12-m3.14`） | `wineaaudio.drv`（`7ad3a98c1f8`：64 位 QPC 溢出、解锁后取时间、校验 AAudio 授予格式/声道数防 RT 越界、64 位 `duration`/`period`/`timer_loop`）；`wineandroid.drv` + `winebus.sys`（`8ddfe233235`：`presenter` `wake_fd` 切后台唤醒防死锁、`bus_android.c` `android_cs` 护 `wake_fd`/`eventfd`、`gamepad_host.c` `recv()` 加锁、surface 丢失清客户端窗口、JNI 异常清理与 fd/HAL 泄漏修复）；`dnsapi/libresolv.c`（`d00c742baa0`：`SOCK_NONBLOCK`/`MSG_DONTWAIT`/`EINTR` 重试与 IPv6 `sin6_scope_id`） | 见下方 `2026.12-m3.14` 审计加固 |
| 补丁（`2026.12-m3.15`–`m3.16`） | `wineandroid.drv/device.c`（`d1c038c01d9`：`release_native_window()` 释放后清零 `data->parent`，修复 `presentwait64/32` 退出双重释放 `SIGSEGV`）；`wineaaudio.drv/aaudio.c`（`9359994a92f` + `21796195763`：`eventfd` 消费时钟闭环唤醒、仅在恢复且缺口 `<= frames_per_burst * max_bursts` 时计 Wine 侧欠载并扩容至 12 bursts 避免静音空转拉满缓冲、64 帧线性淡入淡出消爆音、`getpriority() > -10` 只升不降保留 `wineserver` `-19` 优先级、共享模式 4× 周期最小缓冲兜底）；`server/token.c`（`66882e201ea`：Android 跳过 `/etc/machine-id` 读取消除启动杂音日志）；FEX `SuspendAllThreads()`（`amphora-engine` `b19a346` + `1013067` 补丁：首轮持锁复制句柄后解锁挂起、次轮起 `try_lock` 防死锁，同时覆盖 `ARM64EC` 与 `WOW64`） | 见下方 `2026.12-m3.15`–`m3.16` 实测（Y700 **39/39** + 云端 CI **31/31** 全绿） |
| 补丁（`2026.12-m3.17`） | `windows.gaming.input/provider.c`（`c4dbaf0e8bdf`）：为非 Steam Input 控制器实现 `wine_provider_get_NonRoamableId()`（按 `vid`/`pid`/`device_path` 返回稳定非漫游 ID，不再对 Xbox/Android 虚拟及实体手柄返回 `E_NOTIMPL` 导致 `gilrs_core` 等 WGI 游戏忽略手柄） | 见下方 `2026.12-m3.17` 实测（Y700 **39/39** 全绿 + 零残留进程） |

WinNative 那个 Android/Arm64EC 大提交（`986479030a`）没有整体带入：里面的 esync、关 fsync、写死盘符、FLS 回调绕过等是混在一起的；以上只按编译错误和设备上的实际失败逐个加。

**还没做 / 已知问题**：

- 桌面尺寸已解决：桌面大小由 SDK 按设置定（默认 1280×720），再等比缩放到屏幕。DPI 设置（`display.dpi`）经 `wine_config_changed` 生效：150% 下文件管理器的标题栏、菜单和字体按 1.5 倍绘制；但任务栏在 DPI 送达之前已经建好，仍是 100% 的大小。
- 软键盘只验证了能弹出、回车能到 Wine；用 adb 注入的字母会先进中文输入法的拼音候选，真实触摸软键盘打字还没测。
- 前缀写时复制的残余缺口：Wine 不检查句柄权限，程序如果用没带 `FILE_WRITE_ATTRIBUTES` 的句柄改属性，仍会改到仓库文件（Windows 上这样调用会失败，正常程序不会这么做）。删除和改名现在会先复制再删 / 改，浪费一次复制，以后可以只删 / 改链接本身。2026-11-29 `smoke.sh cow` 曾实锤安装程序 `MoveFileEx(REPLACE_EXISTING)` 覆盖只读 COW 符号链接报 `ERROR_ACCESS_DENIED (5)`（`server/fd.c:3086-3114`），已在 `2026.11-m3.5`（Wine `570f501353`）修复并通过 `--expect-replace` 严格校验。
- 会话进程的前台服务（`SessionService`，`android:process=":wine"`，`foregroundServiceType="specialUse"`，返回 `START_NOT_STICKY`）已落地。Y700（Android 16）前后对照实测：加之前切后台 24 秒 `:wine` 的 `oom_score_adj=700`、`isFrozen=true`；加之后切后台 32 秒保持 `oom_score_adj=50`、`curProcState=4`、`mHasForegroundServices=true`、`isFrozen=false`，心跳持续更新；撤销 `POST_NOTIFICATIONS` 权限仍维持相同保活效果；debug 与 R8 `app-release.apk` 结束会话后 `:wine` 零重启。前台服务免除了后台冻结与 Android 15+ 断网，但改不了全机 32 个 phantom 进程上限；`:app` 已在 `m3.8` 补上首次启动的 `POST_NOTIFICATIONS` 运行时权限引导。
- Wine 已接入 FreeType、Vulkan（Turnip）、GnuTLS 3.8.11（`gmp` 6.3.0 / `nettle` 3.10.1，`bcrypt` 与 `secur32` TLS 可用）、原生 Android AAudio 音频驱动 `wineaaudio.drv` 及完整媒体解码栈（GLib 2.82.4 + LGPL FFmpeg 7.1.1 含静态 `dav1d` + GStreamer 1.26.1 `core/base/good/bad/ugly/libav`，支持 `winegstreamer` 与 `winedmo`）；其余可选库按需再加。
- 构建在 [`amphora-engine`](https://github.com/amphora-dev/amphora-engine)（BuildStream；CI 构建 `runtime.bst`，main 上发 Release，已内置 H6 SONAME / `DT_NEEDED` / 平台库碰撞检查）。Wine 分支已推到 `amphora-dev/proton-wine`（2026-11-08）。
- 当前 runtime 归档（`2026.12-m3.18`，`.tar.xz` + ARM64X PE 16 KB 对齐 + `--gc-sections`）下载 **81.9 MiB**（较 `m3.17` 减 95.4 MiB / -53.8%，较 `m3.14` 减 130.2 MiB / -61.4%），解包 **573.2 MiB**（较 `m3.17` 减 279.9 MiB / -32.8%，较 `m3.14` 减 461 MiB）、1799 个文件（零删减功能与 DLL，含 22.95 MiB 静态 TrueType CJK TTC、3.3 MiB GnuTLS 栈、Mesa WGL/Zink 与 GLib/FFmpeg/GStreamer 媒体栈）。
- 薄前缀没做的部分：游戏自己装进前缀的相同文件不去重；重建前缀会丢游戏写进注册表的东西（12 §3.3"Recipe 升级"）。
- 模拟器（API 35 arm64）上会话到了 `desktop 1280x720` 但画面是黑的，没查；真机正常。

## 里程碑 2：FEX（完成，2026-11-15）

| 项 | 状态 | 证据 |
|---|---|---|
| 构建 | amphora-engine `fex/fex.bst`：Proton tag 里钉的提交 `1c4f04b`（FEX-2610-101），不带上游 main 的修复。2026-11-15 到 11-22 之间用过 FEX-2611.1（`4f9c1f1`）+ 上游的 `71444c9`（进程退出时卡死），那次升级不是因为设备上测到了问题，所以改回 tag 的版本（12 §5 第 3 条）。照 Proton 的 CMake 参数构建 `libarm64ecfex.dll`、`libwow64fex.dll` 和两个 unix 库；unix 库在 Bionic 上打一个补丁（没有 librt、没有 `shm_open`，后者只给 FEXTop 统计用）。runtime 带 Proton 的 `share/fex-emu/Config.json`，manifest 有 `fex` 段，名字里带 `-fex-1c4f04b` | CI 发布（amphora-engine `3148fd8`），runtime `amphora-wine-11.0-770268ec7af9-fex-1c4f04b-gfx-400b6f9e`，sha256 `0a824070…`；设备上 manifest 的 `fex.version` 是 `FEX-2610-101-g1c4f04b` |
| 64 位 x86（ARM64EC） | 通过（`1c4f04b`，App 从 CI Release 下载安装的 runtime；2611.1 上也通过过）：`tools/fextest` 的 hello64 经 App 作为游戏启动（自己的前缀，D: 是游戏目录），CPUID、SSE 双精度、4 线程原子加、VEH 异常恢复都对，消息框正常绘制 | `tools/device/smoke.sh hello64`：`PASSED, exited by itself`；消息框是 2611.1 那次看的截图 |
| 32 位 x86（WoW64） | 通过（同上）：同一套检查，进程 i386 / 原生 arm64，消息框由翻译后的 i386 user32 绘制。模板首次生成时 wineboot 跑 32 位 rundll32 填好 `syswow64`（795 个文件）：模板 1699 个链接 + 46 个实体文件 3.9 MiB，生成 10.9 秒；每个前缀 `du` 约 4.5 MiB | Y700 截图 |
| FEX 配置 | SDK 设 `FEX_APP_CONFIG_LOCATION` 为 runtime 的 `share/fex-emu`（`Z:` 形式：游戏的当前盘是 D:，裸 unix 路径会解析到 D: 上）；TSO、Multiblock、FEX 日志、代码缓存几项设置走 `FEX_*` 环境变量 | 单元测试；Y700 上确认 FEX 读到了这个文件：只在 Config.json 里加 `DiskCachePath`，缓存就写到了那个目录。环境变量层优先级比文件高，所以两边重复的几项以设置为准 |
| 磁盘缓存 | 设置 `cache.fex`（默认开，`FEX_DISKCACHE=1`，同 Proton）。FEX 写到前缀的 `%LOCALAPPDATA%\fex-emu\DiskCache\<构建哈希>\`，也就是 `userdata/<前缀>/steamuser/AppData/Local/fex-emu`，跟着前缀删；子目录按 FEX 构建区分，换了 FEX 后旧构建的目录在下次启动时被 FEX 自己清掉，不用我们管 | Y700：hello64 约 86 KiB，hello32 约 2.8 MiB（WoW64 的 i386 系统库也翻译了）；从 `1c4f04b` 换到 2611.1 后 hello32 的旧目录 `cae46…` 没了，只剩新目录 `dc522…`；换回 `1c4f04b` 后跑过的前缀里又只剩 `cae46…`（32 位）或 `e5129…`（64 位） |
| 进程退出 | 程序自己退出后会话跟着结束，没有卡住：不带 `71444c9` 的 `1c4f04b` 上，hello64、hello32、AIO 的 64 位 vk / dx11 和 32 位 dx9 / dx12（AIO 退出时渲染线程还在）连跑 5 轮，每项都在 15 秒内退出 | `tools/device/smoke.sh hello64 hello32 aio64-dx11 aio32-dx9 aio64-vk aio32-dx12` × 5：每轮 `6 tests, 0 failed`，约 27 秒 |

**已知问题**：

- 本地 VM（OrbStack `bst-amd64`）重建 `wine/wine.bst` 时有 481 个 i386 PE 文件整份是 0（大小正常，内容全零；ccache 全部命中），原因没查。CI 的构建没有这个问题（PR #1 的归档里 0 个），所以 runtime 只用 CI 发布的；本地构建出的 runtime 不要装到设备上。
- Android 内核没有 `PR_SET_MEM_MODEL`（硬件 TSO）和 `PR_ARM64_SET_UNALIGN_ATOMIC`，FEX 回退到软件 TSO，TSO 开关是实打实的性能开关。

## 里程碑 3：图形栈（Vulkan、Direct3D 与 OpenGL 完成，2026-12-01）

**现在的状态**：最新配方是 `2026.12-m3.13`（runtime `amphora-wine-11.0-10830a822e2a-fex-727948a-gfx-da65bca6`，CI 发布，1799 文件 / 212.1 MiB 下载 / 1010.1 MiB 解包，sha256 `11e05660…`），将 Proton Experimental 基线从 `experimental-11.0-20261027b` 整体升级至 `experimental-11.0-20261123b`（Wine `4c5e47d409a8` + 87 个零冲突 rebase Android 补丁、FEX `727948a` / `FEX-2611-79`、DXVK `9e57fa0` / `v3.1.1-240`、vkd3d-proton `30b0eb9` / `v3.1-90`，连同 `m3.10`–`m3.12` 的 OpenGL/Zink、`present_wait{,2}` 与媒体解码栈）。下方 Y700 的 8 秒 AIO 跑分表来自 `2026.11-m3.1`（`amphora-wine-11.0-770268ec7af9-fex-1c4f04b-gfx-400b6f9e`）。GPU 驱动只用 Turnip，高通系统驱动不再用（12 §2.2、13 §4）。

这一节分两段：先是当前这套（Turnip + 我们构建的 DXVK / vkd3d-proton），后面"交换链"一段是当天早些时候在高通系统驱动上做交换链时的记录，数字留作同驱动对比。

### 驱动、Direct3D、帧率设置（当前）

| 项 | 状态 | 证据 |
|---|---|---|
| Turnip | amphora-engine `mesa/turnip.bst`：Mesa 26.3.1，Android 构建，只带 KGSL，产物是 Vulkan HAL 模块 `lib/libvulkan_freedreno.so`（14 MiB）。带 `gralloc-fallback-qcom-ubwc-without-gmsm.patch`（`37f2968` 修正为无 `gmsm` 魔数时读现代 QTI gralloc/snapalloc 的 `int[2] & 0x08000000` 标志，而非 `int[1]` HAL 格式字段）；旧构建回移的 KGSL 修复（MR 44838）26.3 已自带 | amphora-engine `37f2968` |
| Wine 打开 Turnip | `wineandroid.drv` 按 `WINE_ANDROID_VULKAN_HAL` 直接 `dlopen` 这个模块，取它的 `HMI`、打开 `vk0` 设备，把它的 `vkGetInstanceProcAddr` 换给 win32u；没有 loader。实例级的 `VK_KHR_surface`、`VK_KHR_get_surface_capabilities2` 改由驱动自己报。SDK 每次启动都设这个变量 | Wine `f71b97922d`；logcat 每个用 Vulkan 的进程一行 `wine: vulkan: using Mesa 3D Vulkan HAL from …/lib/libvulkan_freedreno.so`；程序里看到的设备是 `Adreno (TM) 830v1, Vulkan 1.4.363` |
| 32 位 Vulkan | 通过：`vktest32` 离屏渲染回读正确，映射地址在 4 GiB 以下（`readback buffer mapped at 01550000`）。在高通驱动上这一步是 `VK_ERROR_OUT_OF_HOST_MEMORY`（见下面"32 位"） | `tools/device/vkrun.sh x86 ""`；三个架构的离屏测试都 `PASS (0 failed)` |
| win32u 修一处 | 32 位程序建 Vulkan 1.0 实例时在 `vkCreateInstance` 里崩（`Exception 0xc0000005 in Unix call`，pc=0）：win32u 查 placed map 对齐时用了不带 KHR 后缀的 `vkGetPhysicalDeviceProperties2`，1.0 的实例上 Mesa 不给这个名字（loader 会给）。改成 KHR 名 | Wine `770268ec7a`；修之前 AIO 32 位的 vk 和 dx12 起不来，修之后见下表 |
| DXVK、vkd3d-proton 的构建 | amphora-engine `dxvk/dxvk.bst`（`a78a467`，`v3.1.1-97-ga78a467cadb22be`）、`vkd3d-proton/vkd3d-proton.bst`（`cae2e00`）：Proton tag 的子模块提交，照它的 `Makefile.in` 构建，布局 `lib/wine/{dxvk,vkd3d-proton}/{aarch64,i386}-windows`。64 位文件是 **ARM64EC，不是 tag 的 ARM64X**（要 Valve 打过补丁的 llvm-mingw，12 §3.1 末尾） | amphora-engine `a3c5ade`；会话日志 `info: DXVK: v3.1.1-97-ga78a467cadb22be`、`vkd3d-proton - build: cae2e003bb82516`、`Found device: Adreno (TM) 830v1 (turnip Mesa driver 26.3.1)` |
| 进前缀 | 建模板时把 `system32`（ARM64EC）和 `syswow64`（i386）里的 `d3d8`、`d3d9`、`d3d10core`、`d3d11`、`dxgi`、`d3d12`、`d3d12core` 链到 runtime 里的 DXVK / vkd3d-proton；每次启动设 `WINEDLLOVERRIDES=…=n`（同 Proton）。模板 1699 个链接 + 46 个实体文件 3.9 MiB，生成 12.6 秒；前缀 `du` 4.3–6.7 MiB | 设备上 `templates/2026.11-m3.1/tree/drive_c/windows/system32/d3d11.dll -> …/lib/wine/dxvk/aarch64-windows/d3d11.dll`；单元测试 |
| 帧率设置 | `display.frameRate` 接通（`WINE_ANDROID_FRAME_RATE`）。640×480 三角形：跟随屏幕（默认）时程序要 IMMEDIATE 也是 120.8 fps；不限时程序要 FIFO 也是 9069 fps；30 / 45 / 60 实测 30.1 / 45.1 / 60.1 fps（三个架构各测一个）。AIO：dx11 限 60 平均 60，dx9-32 跟随屏幕平均 120 | Wine `061cda5ec2`；`tools/device/vkrun.sh x64 "--window --frames 240 --mode mailbox" "" display.frameRate=30` 等 |
| 切后台 | Turnip 上 Home 再回来（从 App 的"回到游戏"）：三角形继续转 | Y700 截图，帧号继续增加 |
| 回归 | hello32（FEX；控制台窗口和消息框，都是 GDI 窗口）在 CI 发布的 runtime 上正常，六项检查都 `ok`。记事本、命令提示符没重测 | Y700 截图 |

**AIO 图形测试**（`tools/device/aio.sh <64|32> <后端> 8`：`--cube <后端> --no-menu --bench 8`，程序要的是不限帧，帧率设置"跟随游戏"；x86_64 和 i386 都经 FEX；窗口 500×500 / 632×446。CI 发布的 runtime（FEX `1c4f04b`），每格由脚本核对中途的截图：是会话的桌面、有 AIO 的窗口、窗口里画了方块；每格跑的时候 CPU 上限都是 1996800 / 2246400 kHz，见下）：

| 后端 | 路径 | 64 位 平均（最低） | 32 位 平均（最低） | 旧仓库基线（高通驱动） |
|---|---|---|---|---|
| vk | 程序直接用 Vulkan | 2950（341） | 2842（307） | 832 |
| dx8 | DXVK | 6085（193） | 5782（94） | — |
| dx9 | DXVK（固定功能管线） | 6175（166） | 5831（117） | 32 位 431 |
| dx10 | DXVK | 4898（180） | 4594（117） | — |
| dx11 | DXVK | 4876（147） | 4695（72） | 926 |
| dx12 | vkd3d-proton | 5353（196） | 5138（166） | 1140 |

- FEX 2611.1 的 runtime（配方 `2026.11-m3`）上同一张表是 64 位 2942 / 6225 / 6210 / 4895 / 4943 / 5369，32 位 2877 / 5896 / 5894 / 4640 / 4679 / 5167：两个 FEX 版本的差别不超过 2.3%，而同一个 runtime 测两遍也有约 1% 的出入，分不出快慢。
- 和基线不是同一个条件：旧实现是 x86_64 Wine 跑在 Box64 里、DXVK 3.0.2、高通驱动；这里是 arm64ec Wine、FEX、DXVK 3.1.1、Turnip，Direct3D 的 DLL 是原生 ARM 代码。四项都比基线快几倍，没有变慢要解释的。同驱动的对比只有 vk 一项：高通驱动上 3005，Turnip 上 2950。
- dx8、dx9 在 Turnip 上方块正常：高通驱动编译不了 DXVK 固定功能着色器的问题（旧仓库为此把 D3D8/9 拆到 DXVK 2.6.2）不存在了。
- 这是一个转动的方块，数字说明的是整条链路（FEX、Wine、DXVK、驱动、交换链）每帧的固定开销，不代表游戏帧率。
- **数字跟着 CPU 上限走。** 会话在前台时 Y700 把 CPU 压在 1996800 / 2246400 kHz（硬件上限 3532800 / 4320000），会话一结束就放开；连续测几分钟、机身到 40 °C 左右后第二个上限降到 1958400，这时 64 位的 dx10 / dx11 掉到约 3970（低约 20%），vk 约 2620。`aio.sh` 会把跑分中途的上限打出来，只比上限相同的数字。
- gl 没有（历史基线，OpenGL/Zink 与 DX7 已在 `2026.11-m3.10` 落地）：当时 OpenGL 还没做（AIO 报 `OpenGL is not available in this container`），dx7、ddraw2d 也没测。
- 快测（`tools/device/smoke.sh full`，每格 2 秒，只看能不能出画和退出）：hello64、hello32、三个架构的 vktest 离屏、上面 12 格，`17 tests, 0 failed`，约 80 秒。

### 交换链（当天早些时候，在高通系统驱动上）

当时 Wine 加载的是系统的 `libvulkan.so`（Android 的 loader + 高通驱动，Adreno 830 报 Vulkan 1.3.284）。交换链的做法之后没变；窗口、尺寸变化、切后台这几项在 Turnip 上重测过（上表）。

| 项 | 状态 | 证据 |
|---|---|---|
| Wine 带 Vulkan | amphora-engine `scripts/wine.sh` 改成 `--with-vulkan`，win32u 加载系统的 `libvulkan.so`（现在加载之后由驱动换成 Turnip，见上） | amphora-engine `d430172` |
| 前提验证 | 像 Wine 那样启动的进程（经 `linker64`，app 沙箱）里：自己分配的 AHardwareBuffer 能导入成可渲染的 VkImage（RGBA8 unorm / sRGB、A2B10G10R10、RGBA16F、RGB565，1280×720 和 1283×721），渲染后回读正确；渲染完成能导出成 sync fd；sync fd（含 -1）能导入信号量和 fence | `tools/probe/vkahb.c`，全部 `ok` |
| 离屏渲染 | `tools/vktest` 不带参数：真正的图形管线画三角形、回读、逐像素核对。aarch64 通过，x86_64（FEX）通过；**i386（WoW64）在 `vkMapMemory` 失败**，见下面"32 位" | Y700 截图（经 App 启动） |
| 交换链 | `wineandroid.drv` 自己提供 `VK_KHR_surface` / `VK_KHR_swapchain`：图像是 Wine 进程分配的 AHB，建链时一次发给宿主；每帧只发下标和渲染完成的 sync fd；宿主在窗口 client 视图（SurfaceView）里的一个子层上用 `ASurfaceTransaction_setBuffer` 送显，被替换下来的图像连同合成器的 release fence 发回。`vktest --window` 在 aarch64、x86_64、i386 上都出画，窗口有标题栏和边框，client 区上的点击能到程序 | Y700 截图；Wine `2421d241e4`、`b10583d4a3`，本仓库 `0c4853d` |
| 帧率（640×480 三角形） | FIFO：120.5 fps（面板 120 Hz，每帧都显示）。MAILBOX：aarch64 8810、x86_64 9329 fps；IMMEDIATE：8402 fps（不受刷新率限制，多出的帧在宿主里就还给程序，不进合成器） | `tools/device/vkrun.sh arm64 "--window --frames 20000 --mode mailbox" "" display.frameRate=game` |
| AIO 图形测试（Vulkan） | `AIO-Graphics-Test-64bit.exe --cube vk --no-menu --bench 8`（x86_64，经 FEX；500×500，程序要的是不限帧）：平均 3005 fps，最低 294，最高 3611。旧仓库记录的 Y700 基线是 vk 832 fps，同样在高通系统驱动上。其余几项见上面的矩阵 | 设备上 `AIO Results/Benchmark/AIO-Graphics-Test_bench_Vulkan.txt`：`3005\|294\|3611`；截图。非 FIFO 的交换链最少 4 张图像：3 张时同一测试只有 126 fps（程序还是得等合成器还图） |
| DXVK 预演（不是配方的构建） | 把上游发布的 DXVK 3.1.1 的 x64 DLL 放在 exe 旁边、用"DLL 覆盖"设成 native，只为确认交换链接得住 DXVK；配方要的是按 Proton pin（`a78a467ca`）构建的 ARM64X + i386，还没做。`--cube dx11`：出画，平均 4712 fps（最低 193，最高 20790），DXVK 选了 IMMEDIATE、4 张图像、632×446。`--cube dx9`：帧照常提交（5497 fps），**方块没画**：高通驱动编译不了 DXVK 的固定功能着色器（`DxvkGraphicsPipeline: Failed to compile pipeline: -13`，`FF VS` / `FF FS`），和旧仓库记录的是同一个问题，要 Turnip | 截图；会话日志里 DXVK 的 `info:` / `err:` 行。这两个数字不能直接和旧基线（dx11 926）比：窗口大小、DXVK 版本和构建都不同，只说明新交换链不是瓶颈 |
| HWC | 交换链的层由 HWC 直接叠加（`DEVICE`），640×480 放大到 1520×1141 也是 HWC 做的；整屏没有 GPU 合成（`usesClientComposition=false`） | `dumpsys SurfaceFlinger`：`wine-vulkan#… DEVICE ROT_90 500 152 1641 1672 / 0.0 0.0 640.0 480.0` |
| 尺寸变化 | 最大化（640×480 → 1280×694）和还原：win32u 报 `VK_SUBOPTIMAL_KHR`，程序重建交换链，旧交换链的最后一帧留在屏幕上直到新的第一帧 | Y700 截图 |
| 切后台 | Home 再回来：继续转动。后台期间没有层，宿主每 100 ms 还一帧，程序 10 秒里只画了约 650 帧（前台是每秒 120 帧） | 标题栏帧号 489 → 1145 |
| 刷新率 | Y700 是变刷新率面板，层不表态时系统停在 60 Hz。现在 client 视图对自己的层投票（帧率设置是数字时投这个数，否则投最高）；另外 App 声明成游戏（`appCategory="game"`），联想的系统服务才放开高刷新率。面板停在 120 Hz 而不是它支持的 144 / 165 Hz，是因为这台设备系统设置里的最高刷新率是 120（`settings get system peak_refresh_rate` = 120.0） | `dumpsys SurfaceFlinger`：层 `165.00 Default`，面板 120 Hz；logcat `judgeGameMode: should in GameMode` |

**32 位（WoW64）在高通系统驱动上用不了 Vulkan 的映射内存。** win32u 在 WoW64 下要把 `vkMapMemory` 的结果放到 4 GiB 以下，靠 `VK_EXT_map_memory_placed`，退一步靠 `VK_EXT_external_memory_host`；Y700 的高通驱动两个都没有（`tools/probe/vkahb.c` 会列出来），所以返回 `VK_ERROR_OUT_OF_HOST_MEMORY`。Mesa（Turnip）有 `VK_EXT_map_memory_placed`。这是 runtime 只用 Turnip、不留系统驱动开关的原因之一；12 §2.3 第 3 步里"同在系统驱动上对比"因此只做了 vk 一项。

**相对 12 §3.1 的落地差别**（细节在该节末尾）：

- 出画接在 win32u 的一处：驱动把宿主的 `vkGetInstanceProcAddr` / `vkGetDeviceProcAddr` 包起来，surface 和交换链的入口由驱动回答，其余原样转给宿主。win32u 只多了一个可选的驱动回调，不用逐个改函数表。
- 每个 surface 一条专用 socket，帧不经宿主主线程。
- Valve 的 `454e0dcddc` 让有 client surface 的窗口不建 window surface（X11 上边框由窗口管理器画）；Android 上边框在 window surface 里，所以加了一个只对 Android 生效的补丁把它留住（`cda232ddfd`）。
- SDK 给 Wine 设 `WINE_DISABLE_FULLSCREEN_HACK=1`：放大由宿主的层做，Proton 的 fullscreen hack 会在交换链里再放大一次。

**还没做 / 已知问题**：

- **OpenGL（Zink）与 `VK_KHR_present_wait{,2}` / `present_id{,2}` 均已落地**（分别见下方 `2026.11-m3.10` 与 `2026.11-m3.11`，待在 Y700 Turnip 上复核硬件实机表现及对比 `d3d.ddraw`）。
- **DXVK、vkd3d-proton 的 64 位文件是 ARM64EC，不是 Proton tag 的 ARM64X**：本身是 ARM64 的 Windows 程序加载不了它们（x86_64 和 32 位不受影响）。要对齐得在 buildstream-sdk 里从源码构建 Valve 那套 llvm-mingw（12 §3.1 末尾）。
- Turnip 打不开时没有 Vulkan，不回退到系统驱动（有意的）；这种情况界面上现在没有提示，只在会话日志里有 `err:vulkan`。
- 固定帧率是驱动里按时钟睡的，没用 `ASurfaceTransaction_setFrameTimeline`；`display.frameRate` 设成数字时宿主对层投这个数的票，Y700 上面板有没有因此降档没确认（当时 `dumpsys` 看到的仍是 120 Hz）。
- 性能浮层（`display.hud`）、DXVK 的 4 项 `dxvk.conf` 设置（各向异性、帧延迟、显卡伪装、显存）以及每游戏着色器缓存目录（`cache/amphora/games/<id>/`，统一承接 `MESA_SHADER_CACHE_DIR`、`VKD3D_SHADER_CACHE_PATH`、`DXVK_SHADER_CACHE_PATH`）均已接入。
- 交换链按 `AHardwareBuffer_isSupported()` 过滤候选格式（RGBA8 unorm / sRGB 和 A2B10G10R10，Wine `5f55868172`），色彩空间只有 sRGB；不报 BGRA（AHB 没有公开的 BGRA 格式）。`VK_KHR_present_id{,2}` 与 `VK_KHR_present_wait{,2}` 已在 `2026.11-m3.11` 落地并消除 vkd3d-proton 延迟警告；HDR 与 `VK_EXT_swapchain_maintenance1` 仍未实现、对程序隐藏。
- UBWC 已在 `2026.11-m3.7` 启用并验证（见下节）；电流（12 §3.1 验收项）还没量。
- 一个窗口上同时有两个 Vulkan surface 时宿主会建两个层（没拦）。宿主主线程和合成器回调线程上有可能阻塞的 socket 发送。
- 保留 window surface 后，Vulkan 窗口的 client 区是否还会被 GDI 画一遍没查（画了也被层盖住，只是浪费）。
- 不能用 `run-as` 无界面跑带 Vulkan 的程序：win32u 初始化 Vulkan 时会加载显示驱动，没有宿主就卡住。测试都经 App 启动（`tools/device/`）。
- 实测已覆盖 4 款跨技术栈真游戏/桌面引擎（GravityMark 1.89、Unigine Heaven 4.0、Veloren 3D RPG、最终幻想 XIV Dawntrail 商业 DX11 引擎），完整矩阵与暴露的 3 个真兼容点见下方"真负载 GPU 基准、真游戏摸底与系统验证"。
- 会话在前台时 CPU 被系统压在约 2.0 / 2.25 GHz 的原因已实锤（2026-11-29）：`logcat` 命中联想 ZUI 游戏助手 `ZuiModeService: judgeGameMode` → `TGAME/GameManager: updatePerfPolicy`，是游戏助手对 `app.amphora` 的默认均衡档（去掉 `appCategory="game"` 覆盖安装仍留在 ZUI 游戏列表里，`cmd game mode performance` 因未声明 `game_mode_config` 被拒）。在 Y700 游戏助手把 Amphora 切到「狂暴模式」后，CPU 上限放开至 `2400000 / 4320000 kHz`（大核满血 4.32 GHz），AIO 64 位 DX11 从 `4,876` 升至 **`6,023–6,108 FPS`**、32 位 DX9 从 `5,831` 升至 **`6,720 FPS`**。
- HWC 合成退化已修复（`2026.11-m3.7`）：根因是高通 DPU 内联硬件旋转器（`SDE Rot-inl-1/2`）仅接受 UBWC 缓冲，此前 linear `0xb00` 在 `1280×720` 下超出 IWE 回写能力退回 `CLIENT` GPU 合成。启用高通 UBWC + 修正 Turnip `int[2]` 标志后，720p 下直接走 `SDE Rot-inl-1/2` 硬件合成（`usesClientComposition=false`、`RGBA_8888_UBWC`、`compressed: true`），详见下节。
- 本地 VM 的全零问题还在：2026-11-22 本地 `bst build runtime.bst`，新加的检查拦下 509 个全零的 i386 Wine 文件（DXVK、vkd3d-proton、Turnip 的产物正常）；CI 上同一份源码检查通过。跳过检查后打包脚本其余部分跑通。
- runtime 归档下载 189.2 MiB，解包 938.3 MiB、1736 个文件（`2026.11-m3.9`）。

## 音频、TLS/加密与静态 CJK 字体（`2026.11-m3.4`，完成，2026-11-29）

| 项 | 状态 | 证据 |
|---|---|---|
| 原生 AAudio 驱动（`wineaaudio.drv`） | 通过：Wine `0618383dd3` 回调模式 AAudio（`USAGE_GAME`，`WINE_AAUDIO_BUFFER=auto\|low\|stable`），`PTHREAD_PRIO_INHERIT` 环形缓冲锁 + 独立生命周期锁 `aa_lock`，预分配 `tmp_buffer`，支持 s16/f32/u8/s24/s32 转换与软件音量/静音、断流重开、`Reset` 排空与完整 32 位 WoW64 thunk，MIDI/AUX 返回真实桩。SDK 新增 `SessionAudio`（`USAGE_GAME` `AudioFocus` 含前台重申 + `ACTION_AUDIO_BECOMING_NOISY`）并启用 `audio.buffer` 设置 | Y700 纯净 CI 发布版：`tools/audiotest/` 的 `audiotest64.exe`、`audiotest32.exe`（`auto` 与 `audio.buffer=low`）均 `RESULT PASS (fails=0)`，覆盖 `enum`、`wasapi_shared_poll`、`wasapi_shared_event`、`wasapi_exclusive_s16`、`dsound_44100_s16`、`winmm_devices (waveOut=1 midiOut=0 midiIn=0 aux=0)`；会话日志见 `WINE_AAUDIO_BUFFER=auto/low` 与 `amphora: audio focus request: GRANTED` |
| GnuTLS 3.8.11 + Android 14+ CA | 通过：amphora-engine 新增 `gmp` 6.3.0 → `nettle` 3.10.1 → `gnutls` 3.8.11（`--without-zlib --disable-cxx`，16 KB 对齐，解包 3.3 MiB，零平台库碰撞）；Wine `8c6545be78` 在 `crypt32` 加入 `/apex/com.android.conscrypt/cacerts` | Y700 纯净 CI 发布版：`tools/tlstest/` 的 `tlstest64.exe`、`tlstest32.exe` 均 `RESULT PASS (fails=0)`，`bcrypt_aes`（AES-256-CBC 37→48→37 字节往返）与 `winhttp_https`（`https://example.com/ HTTP 200 (TLS verified)`）均通过 |
| 静态 TrueType CJK 字体 | 通过：amphora-engine `elements/fonts/noto-cjk.bst` 把 Noto Sans CJK 2.004 静态 OTC 转成共享 `glyf` 的 10 字面 TrueType `NotoSansCJK-Regular.ttc`（22.95 MiB），避免 Android 16 系统可变 CJK TTC 兼容性问题 | Y700 纯净 CI 发布版：`templates/2026.11-m3.4/tree/drive_c/windows/Fonts/NotoSansCJK-Regular.ttc` 链到 runtime；`WINEDEBUG=+font` 实测 10 个字面均优先从 `\??\C:\windows\fonts\NotoSansCJK-Regular.ttc` 加载（早于 `/system/fonts/`） |
| Android 进程清理 & H6 碰撞检查 | 通过：Wine `6751bbf365` 跳过 `/proc/self/exe`、`e132833397` 拆开 `libnativewindow.so` 与 `libandroid.so`；amphora-engine `scripts/runtime.sh` + `scripts/android-system-libs.txt` 在构建期强制检查 SONAME / `DT_NEEDED` / Wine `SONAME_*` 零碰撞 | Y700 纯净 CI 发布版运行期 `/proc/<pid>/maps`：`explorer.exe` 与 `audiotest64.exe` 仅映射 `libnativewindow.so`、`libaaudio.so`、`libfreetype.so`，不含 `libandroid.so` 或 `libandroid_runtime.so`；CI 发布 `46219977483` 全检通过 |

**已知说明**：Y700 内置扬声器被联想 Dolby Atmos 音效模块（`Music Volume Listener`）挂载并拦截 `MMAP`，AudioFlinger 拒绝给扬声器分配 `FAST` 轨，驱动自动平稳回退到标准低延迟路径（0 underrun）；无扬声器插入音效的外设/耳机或其它机型会自动走 `MMAP`/`FAST`。

## 真负载 GPU 基准、真游戏摸底与系统验证（2026-11-29）

| 项 | 状态 | 证据 |
|---|---|---|
| GravityMark 1.89（Vulkan / D3D12 / D3D11） | 通过（1280×720 全屏、20 万小行星 + TAA、167 秒完整跑分，纯净 CI `2026.11-m3.4`，联想均衡档 `2.0 / 2.25 GHz`）：Vulkan **5,110 分 / 30.58 FPS**（1% Low 18.66，0.1% Low 17.18，电池 26.5→29.1 °C，`wineserver` CPU 2.7%）；D3D12（vkd3d-proton，`d3d12.featureLevel=12_2`）**4,783 分 / 28.62 FPS**（Vulkan 的 **93.6%**，1% Low 17.67，0.1% Low 16.31）；D3D11（DXVK 3.1.1）**4,414 分 / 26.41 FPS**（Vulkan 的 **86.4%**，1% Low 17.03，0.1% Low 15.83）。`d3d12.featureLevel=auto` 时 GravityMark 报 `D3D12::getAdapter(): can't create 0 adapter`，设为 `12_2` 后通过 | Y700 实测：官方结果图与逐帧时间文件（5,110 / 4,783 / 4,414 帧），均正常自退出、画面完整；每游戏缓存 `cache/amphora/games/0b74cf7d76db/` 落盘 `7.4 MiB`（`mesa_shader_cache/` + `798 KiB` `.dxvk.bin` + `52 KiB` vkd3d 缓存）；D3D11 热缓存复跑游戏进程 CPU 从 `261%` 降至 `137%`、RSS 从 `634` 降至 `549 MiB` |
| 最终幻想 XIV：Dawntrail Benchmark v1.1（商业 DX11 引擎，4.85 GB） | 通过（`2026.11-m3.4` 纯 `wineserver` 基线，1280×720 最高品質 + FSR，狂暴模式 4.32 GHz）：持续运行 120 秒零崩溃，吃进 2.19 GiB RSS，`wineaaudio` 音频流活跃（`AudioFlinger` 命中 pid），3D 船体/海面/热带丛林/生物光影与日文 CJK UI（`最高品質`、`黄金の遺産`）全部清晰无花屏，实时性能绿线与分数推进（65s `SCORE: 222` → 120s `SCORE: 1168`），进程数 12 个（H2 安全） | **关键 H4 信号**：纯 `wineserver` 下单线程 CPU 占比一路升至 **42.8%**（28.6%→37.1%→41.3%→42.8%）；已在 `2026.11-m3.5` 落地 D16 Android fsync 后降至 **`0.0%–3.8%`**、120 秒分数升至 **`2,389`（+104.5%）**（见下节） |
| Veloren（Rust + `wgpu` 3D 开放世界 RPG） | **Vulkan 通过**（1280×720 完整 3D 日落体素风景/水面反射/主菜单 UI 清晰无花屏，934 MiB RSS，`wineserver` 18.0%）；**DX12 失败**（非 vkd3d-proton 问题：Wine 内置 `d3dcompiler_47.dll` 报 `E5017: Aborting due to not yet implemented feature: Shader model 5.1+ resource array`） | 实锤印证 `13 §3.5`「Direct3D 辅助库原生/内置」的真实需求：运行时用系统 `d3dcompiler_47` 编译 SM 5.1 HLSL 的游戏会撞 Wine 内置编译器缺口 |
| Unigine Heaven 4.0（32 位 WoW64 Inno Setup 6.0 + DX11/DX9 + OpenAL） | **安装器踩坑并定位**：默认 `fex.x87ReducedPrecision=on` 时 Delphi/Inno Setup 用 x87 `fild`/`fistp` 搬运 64 位字符串块导致字符错位 ±1/+2（`Unigine_Heaven`→`Unihine\`Heaven`、`File not found`→`Hile not fpund`）；改为 **`fex.x87ReducedPrecision=off`** 后 10 秒静默安装成功。**DX11（含曲面细分）与 DX9 均通过**：经新多级目录 `D:\bin\Heaven.exe` + `../data/` 正常建链出画，3D 龙雕像与中世纪庭院光影/烟雾粒子/材质完整无花屏 | 实锤了 `13 §3.4` 关于 Inno Setup / x87 精度的按游戏修正场景，并端到端验证了多级目录 `D:` 映射 |
| H4 同步开销（纯 `wineserver` 基线） | 已量化（`2026.11-m3.4` 64 位 `synctest64.exe`）：`CRITICAL_SECTION`（4 线程竞争）**0.44 µs/op**（进程内 futex 快路径）；`WaitForSingleObject(0)` 轮询 **31.90 µs/op**；4 线程 Kernel Mutex **40.71 µs/op**；双线程 Event 乒乓 **71.16 µs/次**；4 线程 Job Barrier（4×`SetEvent` + `WaitForMultipleObjects`）**221.50 µs/次** | 证实多线程重同步游戏引擎明显受单线程 `wineserver` 制约；已在 `2026.11-m3.5` 落地 D16 Android fsync，实测对比见下节 |
| 多级目录 `D:` 映射 | 已修：`Game.inferRoot()` 自动跳过 `bin/`、`bin/x64/`、`Binaries/Win64/`（含 Unreal 同级 `Engine/` 探测，不越过共享存储根），`SessionPlanner` 按相对路径启动 `D:\bin\…` 且保持 `cwd` 为 `exeDirectory`；`detectAppId` 向上查到游戏根目录 | 单测 `SessionPlannerTest`、`GameLibraryTest`；Y700 实测 GravityMark 原始目录布局 `gravitymark_orig/bin/GravityMark.exe` + `../data.zip`（`dosdevices/d: -> …/gravitymark_orig`，命令行 `D:\bin\GravityMark.exe`）一次建链出画；`smoke.sh` 7/7 通过 |
| 回归测试覆盖加固 | 通过：`smoke.sh full` 扩展至 **24 项**（新增 `audio64`/`audio32` 含 8/24/32-bit PCM 与 `Reset` 归零、`tls64`/`tls32`、`font` 验 CP936 与中/日/韩/英字形、`cow` 迁至当前 `app.amphora` 宿主直测只读 runtime 仓库、`maps` 验 H6 零 `libandroid.so`）；`:sdk` 新增 `DownloaderTest`、`RuntimeManagerTest`、`SessionControllerTest`（JVM 单测升至 sdk 228 / app 23 / ui 10 = **261 项**）；`android.yml` 纳入 `tools/**/*.sh` 的 `shellcheck` + `bash -n` | Y700 纯净 CI `2026.11-m3.4` 实测 `smoke.sh full`（24 项）；`./gradlew spotlessCheck lint testDebugUnitTest assembleDebug` 与 `shellcheck` 全绿 |

## 进程内同步（Android fsync）与 P0 稳定性修复（`2026.11-m3.5`，完成，2026-11-29）

| 项 | 状态 | 证据 |
|---|---|---|
| 原生 Proton 11 Android fsync（D16） | 通过：双 `memfd_create(MFD_CLOEXEC)`（`SCM_RIGHTS` 在 `init_first_thread` 传递）+ 净室 LGPL-2.1 640 KiB 无锁位图多路等待表（`2048` 槽 × `2048` 桶，ARM64 Dekker 内存序，单对象直走 `FUTEX_WAIT_BITSET`，覆盖服务端/客户端全部 9 处 wake 点；线程退出与 `wineserver` 进程销毁双路径清槽）；`server/protocol.def` 与 `server/inproc_sync.c` 0 改动；SDK 启用 `wine.sync`（默认 `WINEFSYNC=1`，选 `wineserver` 落 `WINEFSYNC=0` + `PROTON_NO_FSYNC=1`） | Y700 纯净 CI `2026.11-m3.5`：`fsync: up and running.`，零 `SIGSYS`；`fsyncstress64`（100×alertable APC、`CLOCK_REALTIME` 超时、256×`TerminateThread` 强杀多路等待者、2×32=64 线程跨进程混压、8 轮 `TerminateProcess` + `WAIT_ABANDONED`）全部 `RESULT PASS (fails=0)`；Wine 上游 `kernel32:sync`（344,774 项）与 `ntdll:sync`（429 项）等待表 0 回归 |
| 同步性能与 FFXIV 实测收益 | 通过：同场狂暴模式 `synctest64`：`poll_wfso_0ms` `30.81 → 0.10–0.13 µs/op`（**~296×**）、`kernel_mutex_4t` `21.57 → 0.69 µs/op`（**31×**）、`event_pingpong_2t` `61.58 → 8.42–28.24 µs/rt`（**2.2–7.3×**）、`job_barrier_4w` `161.39 → 48.60–70.44 µs`（**2.3–3.3×**）；**FFXIV Dawntrail DX11（120 秒、1280×720 最高品質 + FSR）**：`wineserver` 单线程 CPU 从 **`42.8%` 降至 `0.0%–3.8%`**，`ffxiv_dx11.exe` CPU 释放至 `407%`，120 秒实时分数从 **`1,168` 升至 `2,389`（+104.5%）** | Y700 实测日志与 65s/120s 截图核对（画质与日文 CJK UI 无花屏）；AIO 64/32 位 DX12 均突破 `7,388–7,637 FPS` |
| COW `MoveFileEx(REPLACE_EXISTING)` 修复 | 通过：Wine `570f501353` 在 `server/fd.c:3108` 只读分支检查 `cow_store_target`，允许替换共享只读仓库的符号链接；`tools/device/smoke.sh cow` 改为默认严格校验 `--expect-replace` | Y700 纯净 CI `2026.11-m3.5`：`smoke.sh cow` → `PASS cow 2.7s RESULT PASS (fails=0), store 0400 untouched`（`replace_dst.txt` 变为实体文件且仓库文件 0 改动） |
| 4 项 P0 Wine 稳定性修复 | 全部复现并实测修复（Y700 `p0test64` 修前 4 FAIL → 修后纯净 CI 5/5 PASS）：① `NtDelayExecution(TRUE)` 超时返回 `0x102 → 0x0`（`ntdll:sync` 失败数 `4 → 2`）；② `virtual_free_teb` 释放 `ChpeV2CpuAreaInfo` 减去 `kernel_stack_guard_size`，300 线程私有区净增从 **`+602 VMA / +307,200 KiB`（精确 1 MB/线程）降至 `+2 VMA / 0 KiB`**；③ 39 位 VA `VirtualAlloc(0x20000000000)` 从 `err=487` 变为重定位成功，且父子进程 `kernel32`/`ntdll` 稳定对齐在 `0x5fffd30000` / `0x5fffe40000`（避开 Bionic ASLR 区）；④ ARM64 `save_context` 清零调试寄存器 + SEH 无进展防死循环 | Y700 纯净 CI `2026.11-m3.5` 实测 `p0test64` `RESULT PASS (fails=0)`；`amphora-engine` CI `46268459058` 5 分 50 秒全检通过；JVM 单测增至 **262 项**（sdk 229 / app 23 / ui 10） |

**已知差异与已查证的待补缺口**（后续排期与方案见 12 §5）：

- Android fsync 多对象 `PulseEvent` 在用户态等待表下错过 pulse 的概率略高于内核 `futex_waitv`（与桌面 fsync 同级）；`kernel32:sync` 与 `ntdll:sync` 残余失败项均为上游 Proton 11 `fsync` 固有行为（`NtReleaseMutant` 前值、`OpenMutex` 权限、`CloseHandle` 先于 `TerminateThread` 遗弃）。
- `dnsapi.so` 已在 `2026.11-m3.9` 补齐（见下方章节），零 `libandroid.so` 依赖。
- `synctest.c`、`fsyncstress.c`、`p0test.c` 已收编进仓库 `tools/synctest/`，其中 `fsyncstress` 与 `p0test` 已纳入 `smoke.sh full`（连同 `dns64`/`dns32` 总计 30 项）。

## 输入与手柄子系统（`2026.11-m3.6`，完成，2026-11-29）

| 项 | 状态 | 证据 |
|---|---|---|
| 原生 Android 手柄后端（D17：`winebus/bus_android.c` + `SessionGamepad`） | 通过：Wine `b8c258835c28` 新增 `include/wine/android_gamepad.h`、`dlls/wineandroid.drv/gamepad_host.c` 与 `dlls/winebus.sys/bus_android.c`，复用 `WINE_ANDROID_SOCKET`（`IOCTL_GAMEPAD_CONNECT`）传递控制信道，宿主经 `SCM_RIGHTS` 为每手柄下发 1 页 `memfd`（ARM64 seqlock 单写者快照）+ `eventfd`（`bus_wait` `poll()`），`desc.is_gamepad = TRUE` + `hid_device_add_gamepad` + `hid_device_add_haptics` 同时打通 XInput 与 DirectInput 8；震动反向经 `MSG_DONTWAIT` 非阻塞回传宿主，由 `SessionGamepad` 在主线程合并防抖后驱动 `VibratorManager`（API 31+）/ `Vibrator`（API 30）；虚拟手柄与物理 `InputManager` 手柄共享同一内存通道；`winebus.so` 零 `libandroid.so` 依赖 | Y700 纯净 CI `2026.11-m3.6`（`amphora-engine` CI `46275293994`，5m52s 发布）：`tools/device/smoke.sh input64 input32`（`tools/inputtest/` 64/32 位，经 debug-only `DebugInputReceiver` 握手注入）均 `RESULT PASS (fails=0)`（各 3.7s），实测覆盖热插拔接入、XInput 按键/双摇杆含 Y 轴方向/双扳机/D-pad、DirectInput 8 实时枚举与轮询、震动起停回传宿主日志（`low=40000 high=20000` 与 `0/0`）与热拔出；`smoke.sh maps` 确认 `0 libandroid.so` |
| 相对鼠标与指针捕获（`ANDROID_ClipCursor` + `View.requestPointerCapture()`） | 通过：Wine `wineandroid.drv` 实现 `ANDROID_ClipCursor` 并在 `ANDROID_SetCursor` 检测 `NULL` 或全透明位图光标，沿用 `winewayland`「光标隐藏且限域」规则经 `IOCTL_SET_POINTER_CAPTURE` 通知宿主（客户端断开自动释放）；宿主 `SessionActivity` 仅在前台有焦点且无菜单覆盖时申请 `View.requestPointerCapture()`，`WineView.onCapturedPointerEvent` 用子像素累加器经 `wine_relative_motion_event` 发送相对 `MOUSEEVENTF_MOVE` 自动产生 `WM_INPUT` (`RIM_TYPEMOUSE`) | Y700 纯净 CI `2026.11-m3.6`：`input64` / `input32` 实测 `ClipCursor` + `ShowCursor(FALSE)` 触发宿主 `amphora: pointer capture=true`、`WM_INPUT` 精准收到相对位移 `dx=42, dy=-17`、释放后触发 `capture=false`；新增 `SessionGamepadTest` 后 JVM 单测增至 **266 项**（sdk 233 / app 23 / ui 10） |

**已知说明**：物理蓝牙/USB 手柄按键与马达已接入 `InputManager` / `VibratorManager`，待有实体手柄外设上机复核；屏幕虚拟手柄叠加 UI 与二期 USB DS4/DualSense `UsbManager → raw_device_vtbl` 透传留待后续按需补齐。

## UBWC 硬件旋转直扫、FEX 安装器覆写与 P1 Wine 修复（`2026.11-m3.7`，完成，2026-11-30）

| 项 | 状态 | 证据 |
|---|---|---|
| 高通 UBWC 交换链 + Turnip `int[2]` 识别 + 3 级 fence 优先级 | 通过：`wineandroid.drv` 在高通 GPU（`0x5143`）上为 swapchain AHB 增加 `GRALLOC_USAGE_PRIVATE_ALLOC_UBWC`（`0x10000b00`，失败回退 `0xb00`，`WINE_ANDROID_SWAPCHAIN_UBWC=0` 可关），同时修复 Turnip `u_gralloc_fallback.c` 在现代 QTI gralloc/snapalloc 无 `gmsm` 时错读 `int[1]`（HAL 格式）导致的竖条纹花屏，改为读 `int[2] & 0x08000000`；针对直扫后 `getPreviousReleaseFenceFd` 返回真实 1–2 VSync DPU 退役 fence 的特性，非 FIFO 交换链增至 6 张并由 `PRESENT_RELEASE_DISPLAY` 区分宿主丢弃与显示退役，优先选取已触发或渲染 fence 图像 | Y700 纯净 CI `2026.11-m3.7`（`amphora-engine` CI `46290227064`，8m13s 发布）：720p `vktest64` 实测 `dumpsys SurfaceFlinger` 显示 `usesClientComposition=false`、`composition: 2/2 (DEVICE)`、`RGBA_8888_UBWC`、`compressed: true`、直走 `SDE Rot-inl-1/2`；截图核对零花屏；AIO 不限帧从初期直扫卡 301–360 FPS 恢复至 `aio64-dx12` **6,529 FPS** / `aio32-dx12` **7,468 FPS** / `aio64-vk` **3,290 FPS** / `aio32-vk` **3,243 FPS**（方块覆盖率 29–33%） |
| FEX 安装器自动关闭 `X87ReducedPrecision` | 通过：`amphora-engine` `scripts/runtime.sh` 在 `share/fex-emu/Config.json` 增加 `AppOverrides`（对 `*.tmp`、`setup*.exe`、`unins*.exe`、`*install*.exe` 及其大小写变体置 `"X87ReducedPrecision": "0"`），SDK `SettingsCatalog` 的 `fexToggle` 在默认值时不发 `FEX_*` 环境变量以避免覆盖 `Config.json` 覆写层（用户手动改动仍通过 env 最高优先级生效） | Y700 纯净 CI `2026.11-m3.7` 默认设置实测 32 位 x87 80 位精度探针：普通游戏 `x87game32.exe` 保持 64 位高速模式（`prec80=0`），其派生的 Inno 风格子进程 `inno_child.tmp` 与 `setup_x87.exe` 自动切至 80 位精确模式（`prec80=1`）；手动设 `fex.x87ReducedPrecision=off` 仍可强制游戏切至 80 位；新增 `EffectiveConfigTest` 用例后 JVM 单测增至 **267 项**（sdk 234 / app 23 / ui 10） |
| 3 项证据驱动 P1 Wine 修复 | 全部先在 Y700 复现再修复并经纯净 CI 验收：① `kernelbase` ARM64EC `GetNativeSystemInfo` 从误报 `12`（`ARM64`，会导致 .NET 6/Harmony 崩）修为 `9`（`AMD64`）；② `ntdll/signal_arm64ec.c` + `wow64/file.c` `NtReadFile` 写入 FEX 写保护 RWX 代码页从 `ERROR_NOACCESS (998)` 修为原子写触发 FEX JIT 失效解锁并重试成功（执行新写入代码 `42 → 99`，同时负向测试真实 `PAGE_EXECUTE_READ` 页仍返回 `998`）；③ `ntdll/unix/system.c` `NtPowerInformation(ProcessorInformation)` 500 ms 单调缓存，200 次调用耗时从 `12.77 / 11.15 ms` 降至 **`0.37 / 0.24 ms`**（64/32 位） | Y700 纯净 CI `2026.11-m3.7` 64/32 位 `p1test` 全部通过（`GetNativeSystemInfo=9`、`ReadFile` RWX `ok=1 got=6 v2=99`、负向 `RX` `ok=0 err=998`、`ProcessorInformation` 1.9 / 1.2 µs/call） |

## 网络/透明窗口/CJK 字体度量与双语 SDK 产品化（`2026.11-m3.8`，完成，2026-11-30）

| 项 | 状态 | 证据 |
|---|---|---|
| 4 项桌面软件通用修复（`ndis` / 分层透明穿透 / 字体同分 / CJK 纵向度量） | 通过：Wine `e2c9382476`（Android 11+ `if_nameindex() == NULL` 回退 `getifaddrs()` 防死锁）、`8f3187f468`（`wineandroid.drv` `NtUserSendHardwareInput(0, ...)` + `win32u` `WS_EX_LAYERED` `shape_bitmap` 透明像素穿透）、`0591d28b29`（`find_best_matching_face` 同分保留首个 scalable 字体避免落回系统可变字体）；`amphora-engine` `c25fb82` 将 `NotoSansCJK-Regular.ttc` 纵向度量对齐微软雅黑（`1058/262`） | Y700 纯净 CI `2026.11-m3.8`（`amphora-engine` CI `4632591…`，9m0s 发布，`amphora-wine-11.0-0591d28b292d-fex-1c4f04b-gfx-63659524`，sha256 `d9eb4e83…`）：`tools/device/smoke.sh full` **26/26 全部通过**（112 秒：`aio64-dx12` 6,831 FPS / `aio32-dx12` 7,218 FPS / `aio64-vk` 3,280 FPS / `aio32-vk` 3,247 FPS、`audio64/32`、`tls64/32`、`input64/32`、`font`、`cow`、`maps` 零 `libandroid.so`）；鲁大师完整性能测试总分 `179419`（不限帧显卡 `83242` / 总分 `195139`）无截断、无遮挡 |
| 开源 AAR 双语化（方案 B）、属性测试（PBT）与旗舰 UI/UX | 通过：`:sdk` / `:ui` / `:app` 全量切换至标准 Android XML 资源（英文默认 `values/strings.xml` + 简体中文 `values-zh-rCN/strings.xml`，`:sdk` `amphora_` 前缀 + `@StringRes` + 英文 canonical 兜底，Kotlin 源码 0 处中文硬编码）+ 应用内语言切换（API 33+ `LocaleManager` / API 30–32 跨 `:wine` 进程同步）；新增零依赖确定性带 shrinking 的属性测试套件（33 项测试 / ~8,000+ 用例）；实装 PE `.exe` 图标提取、`dxvk.conf` 4 项配置、`display.hud` 实时性能浮层、三层 `SessionActivity` 架构、SteamOS 风格 `SessionMenu 2.0`、`TrackpadPointer` 触控板模拟鼠标及直连 D17 后端的屏幕虚拟手柄叠加层 | `./gradlew spotlessCheck lint testDebugUnitTest assembleDebug` 全绿（`warningsAsErrors = true` 零告警，含三模块 XML key 一致性测试、`PeIconTest`、`TrackpadPointerTest` 与 33 项 PBT 全通过）；Y700 真机 `app.amphora/.MainActivity` 与 `smoke.sh full` 26/26 实测通过 |

## 原生 Android DNS 与网络接口修复（`2026.11-m3.9`，完成，2026-11-30）

| 项 | 状态 | 证据 |
|---|---|---|
| 宿主 `SessionNetwork` + 原生 Android `dnsapi.so`（零 `libandroid.so`） | 通过：SDK 新增 `SessionNetwork`（`ACCESS_NETWORK_STATE`，启动前快照 + `ConnectivityManager.registerDefaultNetworkCallback` 网络切换原子更新 `<prefix>/.amphora/resolv.conf`，通过 `WINE_ANDROID_RESOLV_CONF` 传入）；Wine `dlls/dnsapi/libresolv.c`（`4ceb8b9e7f`）新增纯 POSIX Bionic RFC 1035 解析器（`resolv_get_searchlist`/`get_serverlist`/`set_serverlist`/`query` + 完整 32 位 WoW64 thunk，支持 IPv4/IPv6 服务器、UDP + 截断/强制自动 TCP 回退、搜索域后缀与线程级服务器覆写），不链接/不 `dlopen` `libandroid.so` | Y700 纯净 CI `2026.11-m3.9`（`amphora-engine` CI `46382726986`，6m18s 发布，`amphora-wine-11.0-4ceb8b9e7f42-fex-1c4f04b-gfx-63659524`，sha256 `07d0f174…`）：`tools/dnstest/` 的 `dnstest64.exe`（修前 9/10 FAIL）与 `dnstest32.exe` 均 **11/11 PASS**（`DnsQueryConfig` 返回真实 DNS `192.168.6.1`/`114.114.114.114`、`GetNetworkParams`、`DnsQuery_A`/`W` UDP/NS/TCP/NXDOMAIN/显式服务器、`ws2_32` `getaddrinfo` `ai_canonname=(null)`）；`smoke.sh maps` 确认 `0 libandroid.so` |
| `nsiproxy` Android `/proc/net/route` SELinux 回退 | 通过：复现 `GetAdaptersAddresses()` 在 Android 16 上因 SELinux 拒绝打开 `/proc/net/route` 导致 `ipv4_forward_enumerate_all` 返 `STATUS_NOT_SUPPORTED`（`err=50`）；Wine `dlls/nsiproxy.sys/ip.c`（`e45a77ddca`）在 Android 上打开失败时保留已枚举的回环路由返回成功（与同文件 `ipv6_forward_enumerate_all` 一致） | Y700 纯净 CI `2026.11-m3.9`：`dnstest64`/`32` 中 `GetAdaptersAddresses()` 从 `err=50 adapters=0` 变为 `err=0 adapters=3 with_dns=3`；`tools/device/smoke.sh full` 全部 **30/30 通过**（133 秒） |

## OpenGL（Mesa WGL / Zink）与 `wine.windowsVersion`（`2026.11-m3.10`，云端全量通过，2026-12-01）

| 项 | 状态 | 证据 |
|---|---|---|
| OpenGL（Mesa WGL / Zink）+ `Component.OpenGl` | 通过（云端纯净 CI `2026.11-m3.10` 全检通过，待 Y700 Turnip 上机复测）：`amphora-engine` `5a3dbe4`（CI `46654581150`，9m37s 发布）复用 Mesa `26.3.1` 源码新增 `elements/mesa/wgl.bst` + `scripts/mesa-wgl.sh`，产出 ARM64EC + i386 PE `opengl32.dll` + `libgallium_wgl.dll`（静态链 libgcc/libstdc++，含 `detect-arch-mingw-arm64ec.patch` 与 `wgl-prefer-rgba8-for-android-swapchain.patch` 优先选 `R8G8B8{X,A}8_UNORM` 匹配 Android AHB 交换链，零 `libandroid.so`、零 `proton-wine` 补丁）；`recipe.json` 升至 `2026.11-m3.10`（`amphora-wine-11.0-4ceb8b9e7f42-fex-1c4f04b-gfx-d22d5684`，1740 文件 / 198.6 MiB 下载 / 978.6 MiB 解包，sha256 `0ef8bd18…`）并加入 `"opengl"` 组件，`:sdk` 自动链接 DLL 并设 `GALLIUM_DRIVER=zink` 与 `opengl32=n`，解锁 `gl.*` 及 `d3d.d3d11` / `d3d.d3d8` 的 `WineD3D` 选项 | 云端 CI（ReDroid 15 + Mesa 26.3.1 Lavapipe，经 `RunActivity` 官方下载校验安装纯净 `2026.11-m3.10`）：`tools/device/cloud-smoke.sh cloud` **22/22 全部通过**（209 秒）：`aio64-gl` 768 fps（27%）、`aio32-gl` 691 fps（30%）、`aio64-dx7` 246 fps（33%）、`aio32-dx7` 243 fps（30%），连同 64/32 位 `vk`/`dx8`–`dx12`、三架构 `vktest`、`hello64/32`、`winver` 全部正常出画并自退出；此前预演亦验证 `aio64/32-ddraw2d`、`WineD3D` DX11/DX8 与 `--gpuinfo`（`zink Vulkan 1.4`、`gl.versionOverride=4.5`、`gl.oldExtensions=on`） |
| `wine.windowsVersion`（`win10` / `win7` / `winxp`） | 通过：`:sdk` 新增 `PrefixVersionSetter` 与 `WineBoot.setWindowsVersion()`（无界面 `winecfg.exe /v <ver>` + `wineserver -w`，失败/取消执行 `wineserver -k`），`PrefixStore.prepare()` 经 `<prefix>/.amphora/winver` 标记按需更新并在不变时零开销；解除 `CatalogRuntime` 的 `planned` 占位并接入 `EffectiveConfig` / `SessionController` / `ConfigPanel`（`win=<ver>` 标签）；`smoke.sh full` 升至 35 项、`cloud-smoke.sh` 升至 22 项 | 云端纯净 CI `2026.11-m3.10`：`winver` 10.3s 实测 `win7`（`6.1`/`7601`/`Microsoft Windows 7`，64 位与 `Wow6432Node` 双节点 + `.amphora/winver=win7`）→ `win10`（`6.3`/`19045`），另单测验证 `winxp`（`5.1`/`2600`）；JVM 单测 **335 项**（sdk 298 / app 26 / ui 11，0 失败） |

## `VK_KHR_present_id{,2}` 与 `VK_KHR_present_wait{,2}`（`2026.11-m3.11`，云端全量通过，2026-12-01）

| 项 | 状态 | 证据 |
|---|---|---|
| 宿主展示 fence 回传 + Wine 并发 `present_wait{,2}` | 通过（云端纯净 CI `2026.11-m3.11` 全检通过，待 Y700 Turnip 上机复测）：Wine `c23fd998caa4`（`amphora-engine` `971f023`，CI `46708251690` 6m36s 发布，`amphora-wine-11.0-c23fd998caa4-fex-1c4f04b-gfx-d22d5684`，1740 文件 / 198.6 MiB 下载，sha256 `b7e724e1…`）扩展 `wineandroid.drv` 交换链协议加入 `PRESENT_COMPLETE`、`PRESENT_IMMEDIATE` 与 `present_id`：宿主 `present.c` 在 `OnComplete` 经 `ASurfaceTransactionStats_getPresentFenceFd`（API 29）回传真实上屏 fence（`FIFO`/`MAILBOX` 按显示扫描完成，`IMMEDIATE`/`unlimited` 被覆盖帧按 GPU render fence 立即完成保住不限帧跑分，切后台扣留帧同步完成防死锁）；`vulkan.c` 暴露 4 项扩展并包装 `vkGetPhysicalDeviceFeatures2[KHR]`、`SurfaceCapabilities2KHR` 与 `vkGetDeviceProcAddr` 门控，`vkCreateDevice` 临时剥离 feature 结构体不透传宿主 ICD，用 leader-follower `cond` + `eventfd`（`wake_fd` / `retire_fd`）消除并发 `Acquire`/`WaitForPresent` 唤醒竞态；零 `libandroid.so`、零 `win32u`/`winevulkan`/`:sdk` 改动 | 云端 CI（ReDroid 15 + Lavapipe）：`tools/vktest/presentwait.c` 64 位 `game`、32 位 WoW64 `game`、64 位 `screen`（强制 FIFO）三组全部 **30/30 `RESULT PASS (fails=0)`**（`IMMEDIATE` 30 帧突发 0–3 ms，`screen` 强制 FIFO 933 ms 锁定 30 Hz VSync，并发线程等待在 `oldSwapchain` 退役后 67–79 ms 内返回 `VK_ERROR_OUT_OF_DATE_KHR`）；`vkd3d-proton` 日志正式启用 **`Ensure maximum latency of 3 frames with KHR_present_wait.`** 且消除延迟警告；纯净 CI `2026.11-m3.11` 经 `RunActivity` 官方安装后 `tools/device/cloud-smoke.sh cloud` **22/22 全部通过**（234 秒：`aio64-dx12` 352 fps / `aio32-dx12` 368 fps / `aio64-gl` 747 fps / `aio32-gl` 692 fps / `aio64-dx7` 251 fps / `aio32-dx7` 227 fps） |

## 媒体解码（`winegstreamer` + `winedmo`，`2026.11-m3.12`，云端全量通过，2026-12-02）

| 项 | 状态 | 证据 |
|---|---|---|
| LGPL FFmpeg 7.1.1 + GStreamer 1.26.1 + `winegstreamer`/`winedmo` | 通过（云端纯净 CI `2026.11-m3.12` 全检通过，待 Y700 Turnip 上机复测）：`proton-wine` `222564058ef4`（3 文件，63 行 diff）在 Android 上跳过 `winegstreamer` 的 X11/EGL `gst_gl_display_new()`（走 CPU `videoconvert`，不碰系统 EGL/GLES，符合 D4）、仅在存在 `MEDIACONV_*` 时注册 `protonaudioconverterbin`（避免无 Steam `.foz` 缓存时劫持 `avdec_wmav*`），并让 `winedmo` 兼容 FFmpeg >= 5.1 的大端 PCM 字节序反转；`amphora-engine` `48bfbf8`（CI `46829100821`，9m34s 发布，`amphora-wine-11.0-222564058ef4-fex-1c4f04b-gfx-fc6492fb`，sha256 `fc73c13b…`，1795 文件 / 211.6 MiB 下载 / +13.0 MiB 相对 `m3.11` / 1056.8 MiB 解包）新增 GLib 2.82.4（静态 `libiconv`/`libffi`/`pcre2`/`proxy-libintl`）、LGPL FFmpeg 7.1.1（共享库 + 静态 NEON `dav1d` 1.5.1）、GStreamer 1.26.1（`core`/`base`/`good`/`bad`/`ugly` 仅 LGPL `asfdemux`/`libav`），Wine 启用 `--with-ffmpeg --with-gstreamer`，精简打包 24 个媒体 `.so` + 28 个 GStreamer 插件（全员 16 KB 对齐、无版本 Android SONAME、零系统库冲突），并写入 `amphora-runtime.json` 的 `"media"` 块与 `syslibs_hash`；`:sdk` 新增 `RuntimeManifest.MediaInfo`、`Recipe.Component.Media` 与 `EngineEnv` 的 `GST_PLUGIN_SYSTEM_PATH_1_0` / `WINE_GST_REGISTRY_DIR` 注入 | 云端 CI（ReDroid 15 + Lavapipe，经 `RunActivity` 官方下载校验安装纯净 `2026.11-m3.12`）：新增 `tools/mediatest/` 验证 64/32 位 Media Foundation `IMFSourceReader`（MP4 H.264 NV12 + AAC PCM、WMV2 NV12、MP3 PCM）与 `wmvcore.dll` `WMCreateSyncReader`（ASF 双流 WMV2 + WMAv2），`media64`（4.9s）与 `media32`（4.4s）均 **`RESULT PASS (pass=18 fail=0)`** 且自退出；连同原有 22 项（`aio64-dx12` 372 / `aio32-dx12` 352 / `aio64-gl` 742 / `aio32-gl` 675 / `aio64-dx7` 240 / `aio32-dx7` 230 / `winver` 10.6s 等）合并 **24/24 全部通过**；GitHub Actions `android`（`46832372917`，3m57s）与 `device-smoke`（`46832373165`，6m30s）均全绿；`smoke.sh full` 升至 37 项、`cloud-smoke.sh` 升至 24 项；JVM 单测 **336 项**（0 失败），`spotlessCheck lint testDebugUnitTest assembleDebug` 0 警告 |

## Proton Experimental `experimental-11.0-20261123b` 同步与自建构建机（`2026.12-m3.13`，2026-12-02）

| 项 | 状态 | 证据 |
|---|---|---|
| Proton Experimental tag 整体 rebase（`20261027b` → `20261123b`） | 通过（云端纯净 CI `2026.12-m3.13` 全量通过，待 Y700 Turnip 上机复测）：`proton-wine` 分支 `amphora/exp-11.0-20261123b`（`10830a822e2a`）将 88 个 Android 补丁**零冲突 rebase** 到 Valve `4c5e47d409a8`（+98 上游提交，原 `alert_fd` 补丁已进上游自动丢弃，剩 87 个干净提交）；`amphora-engine` `4313817` 同步更新 **FEX**（`1c4f04b` → `727948a` / `FEX-2611-79`，+154 提交）、**DXVK**（`a78a467` → `9e57fa0` / `v3.1.1-240`，+143 提交）、**vkd3d-proton**（`cae2e00` → `30b0eb9` / `v3.1-90` + 嵌套 `dxbc-spirv` `d82d9eaa`，+97 提交）；`recipe.json` 升至 `2026.12-m3.13`（`amphora-wine-11.0-10830a822e2a-fex-727948a-gfx-da65bca6`，sha256 `11e05660…`，1799 文件 / 212.1 MiB 下载 / 1010.1 MiB 解包） | `amphora-engine` CI `46843116806`（49s）发布正式 Release；`amphora` `1e5c02c` 触发 GitHub Actions `android`（`46843782847`，2m23s）与 `device-smoke`（`46843782304`，6m40s，**24/24 全部通过**）均全绿 |
| `amphora-engine` 22 核 GCP Spot 自建 runner | 已接入（`amphora-engine` `9db00ac`）：Spot `c3-standard-22`（22 vCPU / 86 GB RAM + 120 GB `pd-balanced`，`us-central1-a`）注册为 self-hosted runner `amphora-builder`；专用最小权限 GCP 服务账号 `amphora-ci-starter`（自定义角色 `amphoraBuilderStarter` 仅含 `compute.instances.{get,start}` 且 IAM 条件锁死到单机）写入仓库 Secret `GCP_BUILDER_SA_KEY`；`build.yml` 仅对 `main` 大构建（`fex`/`dxvk`/`vkd3d-proton`/`mesa`/`libs`/`sdk`/`tools`/`project.conf` 或 `[gcp]`）自动开机并在 Spot 缺货时无感回退 `ubuntu-24.04`，日常小构建与 `pull_request` 保持 `ubuntu-24.04`；跑完空闲 15 分钟自动关机 | 首跑对比：GitHub 4 核 `46836701302` 跑了 42 分钟仍未完成，`amphora-builder` 冷编全栈 ~10 分钟、热缓存 CI `46843116806` 全流程 **49 秒**完成并回写 GitHub 热缓存（磁盘仅占 16 GB / 14%） |

## 三仓库深度代码健康审计与加固（`2026.12-m3.14`，2026-12-02）

| 项 | 状态 | 证据 |
|---|---|---|
| `proton-wine` 补丁栈加固（`d00c742baa07`） | 已发布：① `wineaaudio.drv`（`7ad3a98c1f8`）：修复 `aaudio_get_position` 10.67 天有符号 64 位 QPC 乘法溢出与持 RT 锁调系统调用、在 `aaudio_open_backend` 校验 AAudio 实际授予格式/声道数防止 RT 回调缓冲区越界、修复 64 位 `duration`/`period` 与 `timer_loop` 溢出及卡顿重同步；② `wineandroid.drv` + `winebus.sys`（`8ddfe233235`）：`presenter` 新增 `wake_fd` 确保切后台立即唤醒并释放扣留帧、`bus_android.c` 在 `android_cs` 下保护 `wake_fd`/`eventfd` 生命周期、`gamepad_host.c` `recv()` 加 `gamepad_lock`、surface 丢失清理过期客户端 `ANativeWindow*`、补齐 JNI 异常清理与 `dlclose`/`FD_CLOEXEC`/`VK_NULL_HANDLE` 守卫；③ `dnsapi/libresolv.c`（`d00c742baa0`）：新增 `SOCK_NONBLOCK`/`MSG_DONTWAIT`/`EINTR` 重试与 IPv6 `%zone` `sin6_scope_id` 解析 | `amphora-engine` CI `46850652236`（6m8s，从 `TERMINATED` 自动拉起 22 核 `amphora-builder`）产出纯净正式 Release `amphora-wine-11.0-d00c742baa07-fex-727948a-gfx-d0343033`（sha256 `ba4fd82c…`，1799 文件 / 212.1 MiB 下载 / 1010.0 MiB 解包） |
| `amphora-engine` 跨 runner 缓存键修复与 CI/lint 加固（`25c249c`、`019bdfa`） | 全绿：修复 `gnutls.bst` 与 `ffmpeg.bst` 把 `%{max-jobs}` 展开进 BuildStream 缓存键导致 22 核 `amphora-builder` 与 4 核 `ubuntu-24.04` 缓存不互通的问题（改用 `JOBS: "%{max-jobs}"` + `environment-nocache: [JOBS]`）；`check-bst-inline-sh.py` 禁止直接展开 `%{max-jobs}`；`check-pins.py` 覆盖 GStreamer 6 要素 / FFmpeg / `WINE_UPSTREAM_TAG` / `SNAPSHOT_PREFIX` 校验；`snapshot.py` 仅当 `tools/ccache.bst` 在目标依赖图内才导出 ccache 并处理空树 digest；加固 `build.yml` 大构建路径匹配与精确快照清理 | `amphora-engine` CI：`build`（`46850652236`，6m8s）、`lavapipe`（`46850652169`，40s）、`lint`（`46852466209`，12s）全部通过；构建机已回落 `TERMINATED` |
| `:sdk` / `:ui` / `:app` / `tools/` 加固与配方升至 `2026.12-m3.14` | 通过：`WindowTree` 加固光标尺寸/热点边界并修复 `Surface`/`SurfaceTexture` 泄漏；`SessionActivity`/`SessionHost` 补齐 `onForeground()`、`fail()` 取消 `heartbeat`、`exit()` 释放 `SessionLock`、`Stage.Failed` 快速退出；`SessionNetwork` 串行化写入；`Files.writeAtomically` 改用唯一临时文件；`Downloader` 取消时异步断连；`RuntimeInstaller` 修复 `GZIPInputStream` 泄漏并校验 `wgl`/`media` 目录；`SessionController.end()` 防并发重入；`GameLibrary.add()` 锁内重判重名；`VirtualGamepadOverlay` 加固多指取消与重组安全；`Formats` 消除 `Long.MIN_VALUE` 溢出；`SystemScreen` 展示 GStreamer/FFmpeg 版本；`smoke.sh` 修复 `winver` 日志头解析并纳入 `presentwait64/32`（`full` 共 39 项）；加固 `presentwait.c` / `mediatest.c` | 本地 `./gradlew spotlessCheck lint testDebugUnitTest assembleDebug` 与 `shellcheck` 零警告全绿；GitHub Actions `android`（`46853433402`，4m9s）与 `device-smoke`（`46853433138`，7m21s，24 项全绿）全部通过 |

## Y700 真机 `39/39` 与云端 `31/31` 全绿、音频/着色器深度优化与目录拍板（`2026.12-m3.15`–`m3.16`，2026-12-03）

| 项 | 状态 | 证据 |
|---|---|---|
| `m3.14` 真机抓出的 2 个跨子系统 Bug 根治与 FEX `try_lock` 加固 | 通过：① `presentwait64/32` 退出 `SIGSEGV`：定位于 `wineandroid.drv/device.c` `release_native_window()` 未置空 `data->parent` 导致双重释放，`d1c038c01d9` 修复；② `media64` 100% 退出挂起：定位于 FEX `Module.cpp:SuspendAllThreads()` 持 `ThreadCreationMutex` 调阻塞式 `RtlWow64SuspendThread`，与 `MFShutdown()` 唤醒的退出线程在 `ThreadTerm()`（`InSyscallCallback = 1`）形成 AB-BA 死锁，`amphora-engine` `b19a346` + `1013067`（`elements/fex/patches/suspend-all-threads-unlock.patch`）同步修复 `ARM64EC` 与 `WOW64` 并在第 2 轮起改用 `try_lock` 封死挂起态持锁死锁窗口 | `amphora-engine` CI `47036787905`（2m46s，22 核 `amphora-builder`）发布纯净正式 Release `amphora-wine-11.0-217961957637-fex-727948a-gfx-4ba60615`（sha256 `4335ea79…`，1799 文件 / 177.3 MiB 下载 / 853.0 MiB 解包）；Y700 `smoke.sh full` 全部 **39/39 通过（184 秒）**：`presentwait64` 2.8s、`presentwait32` 2.9s、`media64` 2.3s（18/18）、`media32` 2.4s（18/18）均自行干净退出；云端 `device-smoke`（`47037553011`，8m14s）**31/31 全绿** |
| `wineaaudio.drv` 深度升级（防静音误扩容 + 保留 `-19` 优先级）与 `/etc/machine-id` 消噪 | 通过：① `9359994a92f` + `21796195763`：`eventfd` 按 RT 回调实际消耗驱动唤醒（消除 QPC 与 DAC 时钟漂移）、仅在恢复且缺口 `<= frames_per_burst * max_bursts` 时计一次 Wine 侧欠载并扩容（上限 12 bursts，500ms 冷却，杜绝静音间隙 250Hz 空转与延迟漂高）、64 帧线性淡入淡出消爆音、`getpriority() > -10` 只升不降保留 `wineserver` 的 `-19` 优先级、共享模式 4× 周期最小缓冲兜底；② `66882e201ea`：`server/token.c` Android 静默回退默认 SID | Y700 `audio64` 5.1s / `audio32` 4.9s 全通过；实测 `/proc/<pid>/task/*/stat` 确认 `audio_client_ti` 保持 **`nice = -19`**、`AudioTrack` `nice = -16`；`WINEDEBUG=-all,+aaudio` 运行 `audiotest64 --hold --seconds 6` 实测 `bumped buffer` **0 次**；会话日志 `/etc/machine-id` 报错归零；FFXIV 65s 默认 `audio.buffer=auto` 下 `AudioFlinger` 活跃音轨 **`Underruns=0`、`Flushed=0`** |
| DXVK 改走 `DXVK_CONFIG` 环境变量、编译线程默认 `4` 与 `13-SETTINGS-CATALOG.md` 拍板 | 通过：① `EffectiveConfig` 改用 `DXVK_CONFIG`（删 `DXVK_CONFIG_FILE` 写入、保留清理旧 `amphora-dxvk.conf`），彻底消除屏蔽游戏目录自带 `dxvk.conf` 的隐患；② 新增 `d3d.compilerThreads`（默认 `4（均衡）`），避免 8 核移动 SoC 冷编时 DXVK 默认 9 线程打满 696% CPU；③ 拍板 `d3d.ddraw` 默认 `Wine 内置（WineD3D→Zink）`（去掉 `planned`）与 `d3d.vram` 默认 `自动` | 云端 `device-smoke`（`47037553011`）端到端实证 `DXVK_CONFIG=dxvk.numCompilerThreads = 4` 与 `aio/dxvk.conf`（关 Lavapipe GPL）无缝合并，`aio64/32-dx8` 与全部 **31/31** 全绿；Y700 同条件热缓存 FFXIV 65–70s 对照：`4` 线程（`122–274%` CPU，`+2.2°C`，70s `66.6 FPS` / `SCORE: 1,035`，0 欠载）与 `auto (9)` 线程（`111–225%` CPU，`+2.0°C`，0 欠载）稳态无性能损失，同时封顶冷编 CPU 争抢；Y700 AIO 8s `dx7`（WineD3D→Zink）**5,483 / 4,762 fps**、`gl` **6,155 / 5,877 fps**；GravityMark 1.89 D3D12 **5,808 分 / 34.76 FPS** 达 Vulkan **5,924 分 / 35.45 FPS** 的 **98.0%**（`SurfaceFlinger` `2/2 DEVICE` + `RGBA_8888_UBWC`，`vkd3d-proton v3.1-90` 启用 `KHR_present_wait`）；Turnip 26.3.1 上报 `Heap 0: 11.9 GiB` / `11.10 GB` 并启用动态 `VK_EXT_memory_budget` |

## 三道防线进程清扫与 WGI 手柄 `NonRoamableId`（`2026.12-m3.17`，2026-12-03）

| 项 | 状态 | 证据 |
|---|---|---|
| SDK 纯 Kotlin 三道防线进程清理（`WineProcesses`） | 通过：总结旧项目清理方案取其精华（UID 沙箱 `/proc` 两阶段 `SIGTERM → SIGKILL` 兜底）、去其糟粕（不引入 JNI `PR_SET_CHILD_SUBREAPER`/常驻线程、不用模糊进程名黑名单、不写 `oom_score_adj`/反射 `Process.pid`）。新增 `WineProcesses`（保护 `ActivityManager.runningAppProcesses` + `Process.myPid()`，精准识别带 `AMPHORA_SESSION_ID`/`WINEPREFIX`/`linker64` 的活跃 Wine 进程与主线程死亡但工作线程仍活的 `state=Z, Threads>1` 多线程僵尸幽灵），配合 `WineServer.kill(force=true)`（`-k9`）在三处布防：① 主动结束会话（`SessionHost.end()` / `SessionController.end()`：`-k` → 宽限 → `-k9` + 清扫）；② 会话结束/异常退场（`SessionController.finalize()`：2s 自然落盘宽限后清扫）；③ 新会话启动前与 App 启动 `housekeeping()` 巡检清扫 | Y700 装机后首次启动自动一扫清空设备上自 11-29 残留 4 天的全部 **8 个多线程僵尸幽灵**（含占着 `AudioTrack 484` 与端口 10048 的 `7208(main,Z,thr=15)`、`winedevice.exe`/`rpcss.exe`/`tabtip.exe`/`svchost.exe`）；`smoke.sh full` 39 项与 Veloren 结束会话后 `/proc` 仅余 `app.amphora`、`AudioFlinger` 活跃音轨 **0 条**；新增 `WineProcessesTest` 与 `SessionControllerTest` 覆盖三道防线 |
| `windows.gaming.input` `NonRoamableId` + `2026.12-m3.17` 正式包 | 通过：Wine `c4dbaf0e8bdf`（`dlls/windows.gaming.input/provider.c`）为非 Steam Input 控制器按 `vid`/`pid`/`device_path` 返回稳定 `NonRoamableId`，修复 `gilrs_core` 等现代 WGI 游戏因 `E_NOTIMPL (0x80004001)` 跳过手柄的问题；`amphora-engine` `ec8524c`（22 核 CI `47047479885`，7m40s 发布）产出纯净正式 Release `amphora-wine-11.0-c4dbaf0e8bdf-fex-727948a-gfx-4ba60615`（sha256 `3a019985…`，1799 文件 / 177.3 MiB 下载 / 853.0 MiB 解包） | Y700 纯净 CI `2026.12-m3.17` 通过 `tools/device/smoke.sh full` 全部 **39/39 项（178 秒，0 失败）**；Veloren 接入虚拟手柄后 `gilrs_core` `E_NOTIMPL (0x80004001)` 报错彻底消失并正常枚举设备；结束会话后零残留进程、零残留音轨 |

## Runtime 与 SDK/APK 无损精简（`2026.12-m3.18`，2026-12-03）

| 项 | 状态 | 证据 |
|---|---|---|
| ARM64X PE 16 KB 对齐 + `.tar.xz` + Mesa/D3D `--gc-sections` | 云端 31/31 通过（待 Y700 真机复验）：① `proton-wine` `de619f07d17` 将 `tools/winegcc/winegcc.c` 与 `tools/winebuild/utils.c` 的 ARM64/ARM64EC 默认对齐从 64 KB（`0x10000`）改为 16 KB（`0x4000`），同时适配 Android 4 KB / 16 KB 页零拷贝 `mmap`；② `amphora-engine` `44285a1` + `5a27a75` 去掉 Mesa WGL `softpipe`、给 Mesa WGL/DXVK/vkd3d-proton 补齐 `-Wl,--gc-sections`，并将归档改为确定性 `xz -6 --threads=4 --block-size=24MiB`（8 MiB 字典，ART 堆安全）；③ `:sdk` 切为纯 Java `org.tukaani:xz:1.9`（零 JNI），由 `RuntimeArtifact.archiveName` 统一归档文件名 | `amphora-engine` 22 核 CI `47067363108`（7m38s）发布纯净正式 Release `amphora-wine-11.0-de619f07d173-fex-727948a-gfx-0114495a`（sha256 `0b6b8357…`）：**1799 文件不变**，下载 **81.9 MiB**（`85,891,532` B，较 `m3.17` **-95.4 MiB / -53.8%**），解包 **573.2 MiB**（`600,999,080` B，较 `m3.17` **-279.9 MiB / -32.8%**）；云端 `device-smoke`（`47069473217`，9m22s）端到端下载解压 `.tar.xz` 并通过全部 **31/31 项** |
| `:sdk` 剥离 `material-icons-extended` + APK 语言过滤 + CI Node 24 升级 | 通过：① [`OverlayIcons.kt`](../sdk/src/main/kotlin/app/amphora/sdk/internal/session/OverlayIcons.kt) 内联 `SessionOverlay` 仅用的 5 个图标，`:sdk` 移除 34 MB / 11,123 类的 `material-icons-extended` 传递依赖；② `AndroidApplicationConventionPlugin` 设 `localeFilters += setOf("en", "zh-rCN")` 裁掉 83 个无用语言资源（`resources.arsc` **837.2 KiB → 156.7 KiB，-81%**）；③ `amphora` 与 `amphora-engine` 全量工作流升级至 Node 24 原生 Action（`checkout@v7`、`cache@v6`、`upload-artifact@v7`、`setup-java@v6`、`setup-gradle@v5`），并修复 `amphora-engine` `Decide runner` 对比最近一次成功构建 | GitHub Actions `android`（`47069473317`，4m40s）、`device-smoke`（`47069473217`，9m22s）及 `amphora-engine` `build`/`lint`/`lavapipe`（`4dcf394`）全部全绿且零 Node 20 弃用警告 |

## 设备上的测试状态

- Y700 `HA262AAH`：装的是 **`2026.12-m3.17`**（debug 包，2026-12-03 经官方 GitHub Release SHA-256 校验安装了 **纯净 CI 发布版** `amphora-wine-11.0-c4dbaf0e8bdf-fex-727948a-gfx-4ba60615`，sha256 `3a019985…`，通过 `tools/device/smoke.sh full` 全部 **39/39 项**，178 秒；覆盖 64/32 位 GL/DX7–12、`winver`、`presentwait64/32`、`media64/32`、`audio64/32`、`tls64/32`、`dns64/32`、`input64/32`、`font`、`cow`、`maps`、`fsyncstress`、`p0test`，且结束后 `/proc` 零残留 Wine 进程、零活跃 `AudioTrack`）。同日实测 `WineProcesses` 清除 8 个历史多线程僵尸幽灵、Veloren WGI 手柄 `E_NOTIMPL` 消除，以及在 `m3.14`–`m3.16` 上实测 GravityMark 1.89（D3D12 **98.0%** Vulkan 帧率 + `SurfaceFlinger` `DEVICE` + `UBWC`）、FFXIV Dawntrail DX11 热缓存 `d3d.compilerThreads=4` vs `auto` 同条件对照、`audio_client_ti` `nice -19` 与 `bumped=0` 及 `AIO 8s` 全后端跑分；`2026.11-m3.3` 上已验证过每游戏着色器缓存与 `app-release.apk`（R8 混淆非 debuggable）会话判活。
- 云端 CI（ReDroid 15 + Mesa 26.3.1 Lavapipe，`tools/device/cloud-smoke.sh` / `.github/workflows/device-smoke.yml`）：2026-12-03 在 **`2026.12-m3.18`** 纯净 CI 发布版（`amphora-wine-11.0-de619f07d173-fex-727948a-gfx-0114495a.tar.xz`，sha256 `0b6b8357…`，81.9 MiB 下载 / 573.2 MiB 解包）上通过全部 **31/31 项**（GitHub Actions `device-smoke` `47069473217`，9m22s；`android` `47069473317`，4m40s 同步全绿，零 Node 20 弃用警告）。云端环境临时把 Turnip 换成 Lavapipe 并关了 DXVK GPL，不替代 Y700 上的 Turnip / KGSL / UBWC 验证。
- 设备测试资产（`/storage/emulated/0/Download/amphora-test/`）：冒烟套件 `x86/`（`hello64`/`hello32`）、`vk/`（`vktest-arm64`/`vktest64`/`vktest32`/`presentwait64`/`presentwait32`）、`aio/`（`AIO-Graphics-Test-64bit`/`32bit`，`amphora-dev` fork 2.1.0）、`audio/`（`audiotest64`/`32`）、`tls/`（`tlstest64`/`32`）、`input/`（`inputtest64`/`32`）、`font/`（`fonttest64`）、`cow/`（`cowtest64`）、`media/`（`mediatest64`/`32` + 合成样本 `h264_aac.mp4`/`wmv_wma.wmv`/`test.mp3`）；同步与 P0 专测 `bench/sync/`（`synctest64`、`fsyncstress64`、`p0test64`、`kernel32_sync_test`、`ntdll_sync_test`）；真负载基准与游戏 `bench/{gravitymark,gravitymark_orig,heaven}/`、`games/{ffxiv,veloren}/`。测试脚本每次启动都把这个游戏的按游戏设置整个换掉，所以它们的设置是最后一次测试留下的。
- M1 宿主 `app.amphora.next` 已不在设备上，`tools/probe/syscalls.c` 要重新跑得先装回提交 `4efaf0f` 的宿主。
