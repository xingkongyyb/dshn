# DSHN Rust 原生性能核心与 Android 14+ 后台虚拟屏架构文档

> 适用分支：`feat/rust-perf-engine`（RC 稳定线 `0.4.0-rc.1`，`versionCode = 40001`；亦同步用于 Alpha 线 `preview/dsh-0.2.3-alpha.3` `0.5.0-alpha.1` / `50001`）
> 实机验证平台：`vivo V2352A`（高通骁龙 8s Gen 3，Android 16 / API 36）与 `vivo V2618A`（SM8850，Android 17 / API 37）
> 核心原则：**保留 `bxroot` 用户态容器、保留原有 `main` / `aistudio-refactor` 分支、所有功能集成不修改上游 DSH 源码**（仅容器启动时可选幂等应用 1 处 MIT 许可的 `profile-resolution` 引导加速，不匹配则自动跳过）

---

## 1. 背景、目标与 `perf` 含义

> **`perf` 是什么？**
> 分支 `feat/rust-perf-engine` 与版本 `0.4.0-perf` 中的 **`perf`** 是 **Performance（性能优化版）** 的简称（并非 Linux `perf` 采样工具）。它代表在不放弃完整 DSH/Linux 能力的前提下，把移动端最吃 CPU/内存/启动时间的环节全部重构提速。

在 `v0.3.2` 及模块化重构（`aistudio-refactor`）基础上，实机性能剖析暴露了 5 处关键瓶颈：

1. **包体与冷启动偏重**：Debug 构建未启用 R8 裁剪（APK `179.99 MB`，13 个 DEX 共 `54.71 MB`），且 `AppContainer` 在主线程执行文件与 Socket 初始化，冷启动耗时约 `471 ms`–`522 ms`。
2. **解压与文件 I/O 开销高**：离线环境（Ubuntu + Node 24 + DSH）解压走 JVM 流与反射调用 `android.system.Os`，首次释放慢且内存抖动明显。
3. **容器启动期间无法对话**：冷启需等待 `bxroot` → Node 24 → DSH ACP 初始化（数秒），期间用户只能干等。
4. **MCP 桥接额外起第二个 Node 24 进程**：旧版每个 ACP 会话都会在容器内再拉起一个完整 V8 进程跑 `dshn-mcp-relay.mjs`，浪费内存与启动时间。
5. **OriginOS 等厂商系统禁用 `overlay_display_devices`**：传统命令行虚拟屏方案失效，Agent 操控手机时会打断用户主屏。

`feat/rust-perf-engine` 围绕上述瓶颈引入了 **Rust 原生核心（JNI + 静态 musl）**、**R8 Release 裁剪**、**冷启动与 DSH 引导加速**、**Android 14+–17 后台虚拟屏**，并在不改上游源码的前提下经 `dshn-session-bridge.mjs` 扩展了 **DSH 原生插件管理** 与 **上下文 / 缓存命中率实时透视弹窗**。

---

## 2. 总体架构（Bionic 原生 + Ubuntu glibc 容器 + 静态 musl）

| 运行层 | 运行环境 / C 库 | 执行特点与开销说明 |
|---|---|---|
| **`:app` 主进程与 `libdshn_core.so`** | Android 原生 **Bionic** | 纯原生 `arm64-v8a`，**零翻译、零额外开销** |
| **`:runtime` 容器内的 Node 24 + DSH** | `bxroot` + Ubuntu 24.04 **glibc** | CPU 指令全原生 ARM64（**零架构翻译**）；仅文件/路径访问经过 `bxroot` 的 `LD_PRELOAD` 用户态轻度拦截（远轻于 `proot` 的 `ptrace` 拦截） |
| **`/opt/dshn/dshn-mcp-relay`** | 静态链接 **musl**（零 libc 依赖） | 393 KB 静态二进制，直连宿主机 UDS，消除每个会话多余的 Node V8 进程 |

```text
┌──────────────────────── :app 进程 (Android Bionic · Kotlin/Compose) ─────────┐
│  MainActivity / ChatScreen (上下文透视弹窗) / PluginsScreen / DeviceBridge    │
│  ├─ RuntimeSessionCoordinator (40ms 流式聚合 + 仅冷启窗口 Rust 极速直连)        │
│  ├─ DshnNativeCore ──JNI──▶ libdshn_core.so (Rust, 16KB 对齐, 2.16 MB)        │
│  │    ├─ extractor.rs  : 零拷贝 APK 切片流式解压 (.tar.gz / .tar.zst) + SHA256│
│  │    ├─ fast_chat.rs  : 原生 rustls/ring TLS + 零拷贝 SSE 极速直连           │
│  │    └─ frame.rs      : RGBA DirectByteBuffer → FNV-1a 脏帧跳过 → Rust JPEG  │
│  ├─ DeviceBridgeMcpServer (宿主机 UDS: files/bridge/device-mcp.sock, 0600)    │
│  └─ VirtualDisplayController (Root su 或 Wireless ADB shell,v2,raw 双向管道)  │
└───────────────────────────┬──────────────────────────┬───────────────────────┘
                            │ AIDL + UDS               │ su / ADB shell,v2,raw
                            ▼                          ▼
┌────────── :runtime 进程 (bxroot + Ubuntu glibc) ────────┐  ┌─ app_process (uid 0/2000) ─┐
│  libbxroot.so + Ubuntu 24.04 + Node 24 + DSH 0.2.2-rc.5│  │ VirtualDisplayAgent.java   │
│  ├─ NODE_COMPILE_CACHE=/root/.cache/dshn-v8 (带自愈)    │  │ ├─ DisplayManager 独立虚拟屏 │
│  ├─ DSH Sugar profile-resolution 幂等加速补丁           │  │ ├─ ImageReader RGBA Surface│
│  ├─ dshn-session-bridge.mjs (--patch 桥接：历史/提问/   │  │ ├─ 加载 libdshn_core.so    │
│  │    context.inspect 上下文与缓存命中率 / plugins.*)   │  │ ├─ UiAutomation 界面树      │
│  └─ /opt/dshn/dshn-mcp-relay (393KB 静态 Rust musl)     │  │ └─ InputManager 直接触控   │
│       └─ 直连 DSHN_DEVICE_MCP_HOST_SOCK ──▶ 宿主机 UDS  │  └────────────────────────────┘
└─────────────────────────────────────────────────────────┘
```

---

## 3. Rust 原生引擎（`rust/`）

Cargo 工作区位于 [rust/Cargo.toml](../../rust/Cargo.toml)，包含两个独立 crate，均以 `max-page-size=16384` 编译以满足 Android 15+/16/17 的 **16 KB 页大小对齐** 要求。

### 3.1 `dshn-core` → `app/src/main/jniLibs/arm64-v8a/libdshn_core.so`（`2.18 MB`）

| 模块 | 职责 | 关键实现 |
|---|---|---|
| [extractor.rs](../../rust/dshn-core/src/extractor.rs) | 离线环境高速流式解压 | 直接对 `base.apk` 未压缩 `.bin` 资产切片做 `File` 偏移读取（免二次拷贝），单趟完成 SHA-256 校验、`flate2` 或 `ruzstd` 解压、全祖先路径符号链接越界拦截、`\`/`/` 一致化规范、父目录缓存去重及原生 POSIX `chmod`/`symlink` |
| [fast_chat.rs](../../rust/dshn-core/src/fast_chat.rs) | 容器冷启窗口极速直连对话 | `ureq` + `rustls` + `ring`（ARMv8 硬件加密指令）直连 DeepSeek API，零拷贝 SSE 行解析实时回调 Kotlin；**仅在初次冷启动 `STARTING` 窗口且尚未附着过 ACP 会话时触发**；容器就绪后优先恢复上次选中的对话，再由会话绑定的 `FastChatHandoff`（上限 16 轮 / 单轮 6,000 字 / 总计 24,000 字，超限时界面明确提示）衔接进首个 DSH ACP prompt，并在历史重载时校验会话标记后经 `SurfaceHistoryFold` 还原为独立消息 |
| [frame.rs](../../rust/dshn-core/src/frame.rs) | 后台虚拟屏零拷贝帧编码 | JNI 直接读取 `ImageReader` 的 `DirectByteBuffer`，计算 64-bit FNV-1a 哈希；帧未变化时返回 `null`（0 拷贝、0 编码、0 传输）；变化时最近邻缩放并使用标量 Rust JPEG 编码器（`jpeg-encoder 0.6.1`）输出 |
| [pty.rs](../../rust/dshn-core/src/pty.rs) | **O2 原生 POSIX PTY 终端** | 在 `/dev/ptmx` 上直接 `openpty` / `fork` / `setsid` / `ioctl(TIOCSCTTY)` / `execve` 启动容器 `/bin/bash -il`（`fork` 后仅调用异步信号安全函数），彻底取代旧版 `node dshn-pty-runner.mjs` 包装进程，实机终端 bash 仅占 `5.43 MB` VmRSS 与 1 线程（省 ~29 MB、8 线程） |
| [lib.rs](../../rust/dshn-core/src/lib.rs) | JNI 导出桥（共 9 个 JNI 函数） | `DshnNativeCore.kt` 统一封装；支持 `System.getProperty("dshn.native.lib.dir")` 显式 `System.load()`，使独立 `app_process` 也能直接加载 `libdshn_core.so` |

> **说明**：`fast-chat` 设为 Cargo 默认 feature，宿主机纯 Rust 单测可使用 `cargo test -p dshn-core --lib --no-default-features`（无需宿主机 C 编译器），Android 交叉编译时通过 NDK r27c `clang` 全量启用 `fast-chat` + `ring`。

### 3.2 设备桥传输：O1 Streamable HTTP MCP（主路径）+ `dshn-mcp-relay`（UDS 兜底，`393 KB`）

- **O1 Streamable HTTP MCP（`DeviceBridgeHttpTransport`）**：`0.4.0-rc.1` / `0.5.0-alpha.1` 默认优先在宿主机 `127.0.0.1` 随机端口暴露受 256-bit 恒定时间比较令牌保护的 Streamable HTTP MCP 端点，由 DSH 容器直连，彻底消除每会话常驻中继子进程。
- **静态 musl 中继兜底（`app/src/main/jniLibs/arm64-v8a/libdshn_mcp_relay.so`）**：编译目标为 `aarch64-unknown-linux-musl` 静态可执行文件，`EnvManager.ensureRuntimeAssets()` 同步到容器内 `/opt/dshn/dshn-mcp-relay` 作为 UDS 兜底路径（并保留 `.mjs` 作二级兜底）。`RuntimeSupervisor` 注入 `DSHN_DEVICE_MCP_HOST_SOCK`，[rust/dshn-mcp-relay/src/main.rs](../../rust/dshn-mcp-relay/src/main.rs) 优先直连宿主机 UDS 路径，再回退到 `DSHN_DEVICE_MCP_SOCK`。

---

## 4. Android 14+–17 后台虚拟屏架构

### 4.1 绕过厂商限制的原理

OriginOS（vivo / iQOO）禁用了 `settings put global overlay_display_devices`。DSHN 借鉴 MIT 开源项目 [DSH Sugar](https://github.com/xiaoxiao44443/DSH-Sugar) 的思路，通过权限通道（已授权 Root `su` 或无线 ADB `shell,v2,raw:`）以 `uid 0` / `uid 2000 (shell)` 启动独立 `app_process` 进程 [VirtualDisplayAgent.java](../../core/bridge/src/main/java/dev/dshn/app/bridge/virtualdisplay/VirtualDisplayAgent.java)：

1. 直接调用 `DisplayManager.createVirtualDisplay("DSHN Virtual", width, height, dpi, imageReader.getSurface(), flags, ...)`，附加 `SUPPORTS_TOUCH | TRUSTED | OWN_DISPLAY_GROUP | OWN_FOCUS` 标志创建真正受系统信任的独立虚拟屏。
2. 帧采集接入 `ImageReader` + Rust `libdshn_core.so` 零拷贝编码 + FNV-1a 脏帧跳过。
3. 界面树读取通过 `UiAutomation` 连接并传入 `FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES`，避免干扰用户现有的无障碍服务。
4. 触控注入直接使用 Android 14+ `InputManager.injectInputEvent`（指定 `displayId`）实现毫秒级后台定向点击与滑动，完全不打扰主屏。

### 4.2 协议、MCP 工具与 UI 交互

- **行协议**：`VirtualDisplayAgent` 与 [VirtualDisplayController.kt](../../core/bridge/src/main/java/dev/dshn/app/bridge/VirtualDisplayController.kt) 通过 `DSHN_VD:{...}` JSON 行通信，支持 `open` / `launch` / `observe` / `tap` / `swipe` / `input` / `key` / `close`。
- **MCP 工具**：[DeviceBridgeMcpServer.kt](../../core/bridge/src/main/java/dev/dshn/app/bridge/DeviceBridgeMcpServer.kt) 新增 `device_virtual_display_open` 与 `device_virtual_display_action`，且原有 `device_screenshot` / `device_screen_tree` / `device_tap` / `device_swipe` / `device_input` 均支持传入 `display_id` 自动路由至后台虚拟屏。
- **无线 ADB 自动回环兜底**：未手动连接无线 ADB 端点时，自动探测 `127.0.0.1:5555`（并给出清晰中文排障指引）。
- **无饥饿实时预览与多分辨率切换**：[DeviceBridgeScreen.kt](../../feature/bridge/src/main/java/dev/dshn/feature/bridge/DeviceBridgeScreen.kt) 内的实时预览卡片通过 `suspend` 串行轮询 `observeIfIdle()`（内部使用 `opMutex.tryLock()` + `wait_frame_ms = 0`），保证预览刷新永远不会排队阻塞 `launchApp` / `tap` / `sendKey` / `close`；支持 5 档持久化分辨率预设（`540×960` / `720×1280` / `900×1600` / `1080×1920` / `1280×720` 横屏）且运行中切换自动重建并恢复前台应用。

---

## 5. 启动、打包与运行时优化

| 优化项 | 位置 | 效果 |
|---|---|---|
| **R8 裁剪与资源收缩** | `app/build.gradle.kts` + `app/proguard-rules.pro` + `profileinstaller:1.4.1` | 新增 `devRelease`（原 `stagingRelease`，使用本机 debug keystore 签名且带 `-dev` 后缀，**不能与正式 `release` 或他机构建互相覆盖安装**）与 `release` 构建类型；DEX 从 13 个 `54.71 MB` 降至 **1 个约 `3.1 MB`（-94%）**，APK 从 `179.99 MB` 降至 **约 `120–126 MB`** |
| **Node 24 V8 编译缓存** | `ContainerLauncher.kt` | 启用 `NODE_COMPILE_CACHE=/root/.cache/dshn-v8`，内置 DSH Sugar 记录的 `pwritev` 零字节缓存自愈保护（检测到 ≥5 个 0 字节文件自动禁用） |
| **DSH `profile-resolution` 加速** | `EnvManager.kt` | 幂等应用 MIT 许可的 DSH Sugar 补丁，非 linked 安装场景跳过冗余 `lstat`/`realpathSync` |
| **按需挂载 MCP Relay** | `RuntimeSupervisor.kt` | `bridgeEnabled == false` 时不挂载设备桥 MCP 进程，减少容器启动和常驻开销 |
| **主线程瘦身、防截断有序流式与 Markdown 优化** | `AppContainer.kt`、`AcpClient.kt`、`RuntimeSupervisor.kt`、`RuntimeController.kt`、`RuntimeSessionCoordinator.kt`、`MarkdownText.kt` | 文件/Socket 初始化移出主线程；资源无变更跳过冗余 `fsync`；`waitForHealthyRuntime()` 用 `StateFlow.first` 替换 `250 ms` 轮询；ACP stdout 内联有序分发 + 无界 FIFO `Channel` + `LargePayloadXfer` 彻底消除尾块截断与 Binder 溢出；流式文本 `40 ms` 批量刷新（首字零延迟）且 `MarkdownText.appendInline` 改为 O(N) `Regex.matchAt` + 分块记忆化 |
| **DSH `0.2.2-rc.5` 凭据迁移** | `EnvManager.kt` | 幂等将旧版扁平 `/root/.dsh/.credentials.yaml`（及 `/root/.dsh-terminal/.credentials.yaml`）迁移为 `version: 1` + `refs:` 结构，兼容 BOM、`---` 标记、嵌套 `version:`、单行 `{...}` 与 `0600` 权限 |

---

## 6. 双机真机实测数据

> **原始实测留档**：最新一轮 `vivo V2618A`（Android 17）的原始命令输出（`am start -W` 3 次冷启动、`dumpsys meminfo`、APK/DEX 拆解清单与实机截图）已完整归档至 [docs/device-tests/2026-11-27-vivo-v2618a-android17/](../device-tests/2026-11-27-vivo-v2618a-android17/)，可供独立核查。

### 6.1 Android 17 旗舰机：`vivo V2618A`（SM8850，Android 17 / API 37，1440×3200）

| 指标 | 旧版 `v0.3.2`（同机实测） | 新版 `v0.4.0-perf`（`acb7a8b` 实测） | 变化 |
|---|---|---|---|
| **冷启动 `MainActivity`** | `471 ms`（首冷）/ `258 ms`（次冷） | **`95 ms` / `89 ms` / `95 ms`**（最新原始复测见 `docs/device-tests/`） | **进入 ~100 ms 级（快 ~3×–5×）** |
| **主进程内存 `TOTAL PSS`** | `126.8 MB`（RSS `300.8 MB`） | **`88.7 MB`**（RSS `237.6 MB`；最新复测见 `docs/device-tests/`） | **-38.1 MB（-30%）** |
| **MCP Relay 进程** | 额外 Node 24 V8（`dshn-mcp-relay.mjs`） | **393 KB 静态 Rust `dshn-mcp-relay`** | 消除额外 V8 进程 |
| **完整 `DSH 0.2.2-rc.5` ACP 就绪** | `3.50 s` | **`2.99 s`**（初次冷启窗口支持 Rust 极速直连） | 更快且开屏可聊 |
| **运行日志（`日志与诊断`）** | 含旧版中继/凭据报错 | **仅 4 行，0 报错、0 警告** | `[acp] initialize ok` + `session-bridge.sock healthy` |
| **真实 Agent 端到端** | — | **8/8 工具绿勾通过**（7× `bash` + 1× `mcp__dshn-device-bridge__device_info`） | 跨容器静态 Rust MCP 正常读回本机参数 |

**Android 17（API 37）后台虚拟屏实测（`720×1280 @300dpi`）**：
- `OPEN` 建屏：**`37.0 ms`**（`display_id=6`，`rust_encoder=true`，`ui_tree_available=true`，`direct_touch_available=true`）
- `EMPTY_POLL (wait_frame_ms=0)`：**`3.3 ms`**（无锁饥饿）
- `LAUNCH com.android.settings`：**`164.4 ms`**（后台打开 `SettingsHomepageActivity`）
- `OBSERVE #1`（Rust JPEG `jpeg-encoder 0.6.1` + 界面树）：**`39.9 ms`**（`58.1 KB` 清晰暗色设置页 + **42 个 UI 节点**）
- `OBSERVE #2`（FNV-1a 脏帧跳过）：**`3.7 ms`**（`unchanged=true`，`0 B` 图像回传）
- `TAP` 直接触控注入：**`40.7 ms`**（`direct: true`）；`CLOSE`：**`22.8 ms`**

### 6.2 Android 16 实机：`vivo V2352A`（iQOO Z9 Turbo，Android 16 / API 36）

| 指标 | 旧版 Debug | 新版 `v0.4.0-perf`（R8 `devRelease`） | 变化 |
|---|---|---|---|
| **APK 体积** | `179.99 MB` | **`120.10 MB`**（最新全功能 `devRelease` 见 `docs/device-tests/`） | **-54~60 MB** |
| **DEX 体积与数量** | `13 DEX` / `54.71 MB` | **`1 DEX` / `3.02 MB`** | **-94.5%** |
| **冷启动 `MainActivity`** | `522 ms`（中位） | **`237 ms`–`256 ms`** | **>2× 提速** |
| **主进程内存 `TOTAL PSS`** | — | **`73.4 MB`**（Dalvik Heap `3.2 MB`；`:runtime` `9.5 MB`） | 极低常驻内存 |
| **极速直连可用时间** | 需等容器 | **`0.25 s`**（`libdshn_core.so` 在 `+126 ms` 加载完成） | 几乎零等待 |
| **后台虚拟屏** | `overlay_display_devices` 被禁用 | **`Display #8` / `#11` 正常运行**（Rust JPEG `78 ms` / 脏帧跳过 `0.0 ms` / 41 UI 节点 / 应用内一键通过 `127.0.0.1:5555` 拉起） | 绕过 OriginOS 限制 |

### 6.3 Android 16 `0.4.0-rc.1` 深度容器与终端实机基准（2026-12-02 · `vivo V2352A`）

针对完成 O1–O5 优化与独立签名后的正式 Release 包（`dev.dshn.app`，`0.4.0-rc.1` / `40001`），在同一台 `vivo V2352A`（Snapdragon 8s Gen 3，Android 16）上进行了全链路实机基准压测，完整数据见 [docs/device-tests/2026-12-02-vivo-v2352a-android16/README.md](../device-tests/2026-12-02-vivo-v2352a-android16/README.md)：

- **启动与全链路**：热启 **`76.3 ms`**、冷启 **`266.0 ms`**、冷启到 ACP 后端端口首连全链路 **`~1.44 s`**（其中后端容器拉起至就绪 `1.166 s`）。
- **O2 Rust PTY + O3 虚拟化视口**：拉起 `/bin/bash -il` **`374 ms`**，终端进程仅占 **`5.43 MB`** VmRSS 与 **1 线程**；3,000 行（~147 KB）瞬时洪峰输出 **`30 ms`（100,000 行/秒）**，`dumpsys gfxinfo` 仅 **2.50% 掉帧、0 次 Vsync 丢失、P50 8 ms / P95 15 ms**。
- **容器内命令与文件 I/O**：`/bin/true` 均值 `7.05 ms`、`node -e '1+1'` `45.75 ms`、`dsh --version` `127.62 ms`、`pnpm --version` `384.54 ms`（V8 编译缓存提速 +13.4%）；32 MB 顺序读（1M 块）`3,232 MB/s`、16 MB `fsync` 落盘 `602.2 MB/s`、4 KB 随机读 `492,876 IOPS`；`find` 遍历 12,748 个 `@deepseek-ai/dsh` 文件仅 `312.9 ms`、`grep -rl` 扫全部 JS 命中 533 文件仅 `361 ms`。
- **同口径大核原生对照（`taskset 80` CPU7）**：容器内 `true × 30`（`170 ms` vs `175 ms`）、`dd` 16 MB `fsync`（`31 ms` vs `31 ms`）与 32 MB 4 KB 块顺序读（`25 ms` vs `26 ms`）均保持宿主机大核原生的 **85%–100%** 性能。

---

## 7. 构建与复现指南

### 7.1 预编译 Rust 二进制溯源与重编（C6 核对信息）

仓库检入的两个预编译库均由以下确切工具链与命令直接从本仓库 `rust/` 源码交叉编译生成：

- **编译器版本**：`rustc 1.100.0 (0ef1bc386 2026-11-09)` / `cargo 1.100.0 (3acc79c0c 2026-11-05)`
- **Android NDK**：`27.2.12479018`（NDK r27c）
- **目标架构与页对齐**：`aarch64-linux-android`（`libdshn_core.so`，`-Wl,-z,max-page-size=16384`）与 `aarch64-unknown-linux-musl`（`libdshn_mcp_relay.so`，`+crt-static` + `-z max-page-size=16384`）
- **复现命令**：

```powershell
# Windows 路径若包含中文用户名，务必使用纯 ASCII 路径存放 Rust/NDK/Gradle 临时目录
$env:ANDROID_NDK_ROOT = "C:\gemini\.android-tools\ndk\27.2.12479018"
$env:CARGO_TARGET_DIR = "C:\gemini\.gradle-tmp\dshn-rust-target"
powershell -NoProfile -ExecutionPolicy Bypass -File .\rust\build-android.ps1
```

**当前检入产物与 SHA-256 校验值**（可直接用 `Get-FileHash -Algorithm SHA256` 或 `sha256sum` 核对）：

| 文件 | 大小 | SHA-256 |
|---|---|---|
| `app/src/main/jniLibs/arm64-v8a/libdshn_core.so` | `2,287,784` B (`2.18 MB`) | `87761c4867e6561317754c7bbd7e066f6146f1eae0efe9c73d4bcf50c552f2b6` |
| `app/src/main/jniLibs/arm64-v8a/libdshn_mcp_relay.so` | `402,248` B (`393 KB`) | `b9f19c8a6dd1aadd3ac2f0dbe3a4bd70eff8dcd7be41002ffc3142d3f68b2ec3` |

### 7.2 单元测试与 APK 构建

```bash
# 1. Rust 宿主单元测试与中继编译检查
cargo test --manifest-path rust/Cargo.toml -p dshn-core --lib --no-default-features
cargo check --manifest-path rust/Cargo.toml -p dshn-mcp-relay

# 2. Android JVM 单元测试 + R8 devRelease 打包（本机开发测试签名，不可覆盖正式 release）
./gradlew testDebugUnitTest :app:assembleDevRelease
# 产物: app/build/outputs/apk/devRelease/app-devRelease.apk

# 3. 开发期快速迭代（跳过 115 MB 离线环境资产打包，APK 约 5 MB）
./gradlew :app:assembleDevRelease -PdshnSkipBundledEnv=true
```

> **Windows 中文用户名构建注意**：`aapt2.exe` 与 NDK `clang.exe` 遇到非 ASCII 临时目录可能异常退出（`0xc0000142`），需传入 ASCII 路径的 `GRADLE_OPTS="-Dfile.encoding=UTF-8 -Djava.io.tmpdir=C:/gemini/.gradle-tmp"` 与 `-Pandroid.aapt2FromMavenOverride=<ASCII路径>/aapt2.exe`。

---

## 8. 真机踩坑记录

| 问题 | 根因 | 解决方案 |
|---|---|---|
| 静态 Rust `dshn-mcp-relay` 报 `os error 2` 找不到 `/run/dshn-bridge/device-mcp.sock` | 静态 musl 程序无动态链接器，`bxroot` 的 `LD_PRELOAD` 不会改写路径 | `RuntimeSupervisor` 注入宿主机绝对路径 `DSHN_DEVICE_MCP_HOST_SOCK`，中继优先直连 |
| `VirtualDisplayAgent` 在 `app_process` 中 `rust_encoder=false` | `app_process` 默认 `java.library.path` 不含 App `lib/arm64` | 启动时传 `--native-lib-dir`，`DshnNativeCore` 读取 `dshn.native.lib.dir` 调用 `System.load(absPath)` |
| 应用内点「启动虚拟屏」后点「打开应用」无响应 | `DeviceBridgeScreen` 每 `450 ms` fire-and-forget 轮询 `observe()`，空屏时每次阻塞 `900 ms` 导致 `opMutex` 排队饿死用户操作 | 新增 `wait_frame_ms=0` 与非阻塞 `observeIfIdle()`（`opMutex.tryLock()`），UI 改为 `suspend` 串行轮询 |
| `DSH 0.2.2-rc.5` 启动报 `.credentials.yaml uses the pre-release flat layout` | 旧版扁平格式缺少 `version: 1` 与 `refs:`；首次迁移判断未屏蔽缩进内 `version:` 与前导 `---` | `EnvManager.migrateLegacyCredentialsYamlText` 改为仅检测顶层无缩进键，兼容 BOM / `---` / `{...}` / 缺失 `version: 1`，并保持 `0600` 权限 |
| Windows 宿主机跑 `cargo test` 编译 `ring` 缺少 `gcc.exe` | 宿主环境仅装有 NDK `clang` 用于 Android 交叉编译 | 将 `fast-chat` 设为默认 feature，宿主机单测加 `--no-default-features` |

---

## 9. 分支说明与开源致谢

- 本分支 **`feat/rust-perf-engine`** 基于 `aistudio-refactor`（模块化 11 子模块架构）演进，**原样保留** `main`、`aistudio-refactor` 及 `bxroot` 运行时。
- 开源组件与许可证详情见 [THIRD_PARTY_NOTICES.md](../../THIRD_PARTY_NOTICES.md)（特别致谢 MIT 开源项目 [DSH Sugar](https://github.com/xiaoxiao44443/DSH-Sugar) 的 `profile-resolution` 加速思路与 Android 14+ 虚拟屏参考设计）。
