# DSHN — DeepSeek Harness Native (原生安卓客户端)

[English](README.md) | 中文说明

DSHN 是基于 Android 原生 Jetpack Compose (Material 3)、Rust 原生性能核心与 [`bxroot`](https://github.com/qiannianhuanxiang/bxroot)（`arm64-v8a`）构建的 [`@deepseek-ai/dsh`](https://github.com/deepseek-ai/dsh) 原生安卓客户端。

它在 **功能集成不修改上游 DSH 源码** 的前提下（仅在容器侧保留 1 处可自动跳过的 MIT `profile-resolution` 启动加速热优化），开箱内置离线运行环境（Ubuntu `24.04.5` + Node.js `24.22.3` + `pnpm 10.34.9` + ACP Slim 裁剪版 **DSH `0.2.3-alpha.3`**），通过标准 **ACP 协议**、只增式 `--patch` Cordis 桥接插件与 **Streamable HTTP / UDS MCP 服务器**，在手机本地提供完整的 Agent 编码与对话体验、原生识图与文件上传、**语音听写 ASR / 自动朗读 TTS**、插件管理（含 **Git 仓库导入**）、上下文与缓存命中率透视、Rust 原生 POSIX PTY 终端，以及默认关闭的可选设备桥接与多分辨率后台虚拟屏能力。

---

## 双渠道版本与共存体系（RC / Alpha 独立签名双开）

DSHN 提供 **RC 稳定线** 与 **Alpha 预览线** 两条隔离分支，采用**独立包名、独立 RSA-4096 签名密钥、独立回调协议与独立数据目录**，可在同一台手机上同时安装并运行，互不冲突：

| 维度 | **RC 稳定线** | **Alpha 预览线（当前分支）** |
|---|---|---|
| **Git 分支** | `feat/rust-perf-engine` | `preview/dsh-0.2.3-alpha.3` |
| **应用名称 / 包名** | `DSHN` · `dev.dshn.app` | `DSHN Alpha` · `dev.dshn.app.alpha` |
| **版本号 / `versionCode`** | `0.4.0-rc.1` / `40001`（`0.4.x` 序列） | `0.5.0-alpha.1` / `50001`（`0.5.x` 序列） |
| **内置 DSH 版本** | **`0.2.2-rc.5`**（纯净稳定基线） | **`0.2.3-alpha.3`**（前沿预览版） |
| **内置工具链** | Ubuntu `24.04.5` + Node `24.22.3` + `pnpm 10.34.9` | Ubuntu `24.04.5` + Node `24.22.3` + `pnpm 10.34.9` |
| **OAuth 回调协议 / 图标** | `dshn://deepseek-account` · 蓝色图标 | `dshn-alpha://deepseek-account` · 紫色渐变图标 |
| **正式签名配置** | `rcRelease`（`DSHN_RC_*`） | `alphaRelease`（`DSHN_ALPHA_*`） |
| **特性边界** | 包含 O1–O5 性能优化、新版聊天 UI、原生多模态识图、模型测试器与本地回环无感握手；**不含** 0.2.3 语音（无 `RECORD_AUDIO` 权限）与 Git 插件导入器 | 在全部通用功能与 O1–O5 基础上，额外包含 **DSH 0.2.3 语音 ASR/TTS** 与 **Git 插件导入器** |

---

## 性能核心：Rust 原生引擎 + O1–O5 全链路优化

版本号与分支名里的 **`perf`** 是 **Performance（性能优化）** 的缩写（非 Linux `perf` 工具），在 **`v0.5.0-alpha.1`** 中完整同步了 O1–O5 全链路性能优化与独立签名双开：

1. **Rust 原生核心（`libdshn_core.so`，16 KB 页对齐，2.18 MB）**：将 4 个移动端高频热点下沉至 AArch64 Rust——离线环境 APK 零拷贝切片流式解压（`extractor.rs`，含硬件 SHA-256 与全祖先符号链接越界校验）、冷启动极速直连对话（`fast_chat.rs`）、后台虚拟屏零拷贝 RGBA→JPEG 编码（`frame.rs`、`jpeg-encoder 0.6.1`）以及 **O2 原生 POSIX PTY（`pty.rs`）**。
2. **O1–O5 五项专项提速**：
   - **O1 Streamable HTTP 设备桥 MCP**：容器内直接经宿主机 `127.0.0.1` 随机端口 + 256-bit 令牌通信，彻底消除每会话常驻中继子进程（静态 musl `dshn-mcp-relay` 仅保留作 UDS 兜底）。
   - **O2 Rust 原生 POSIX PTY**：直接 `openpty`/`fork` 启动 `/bin/bash -il`，取代 `node dshn-pty-runner.mjs` 包装进程，终端 bash 实测仅占 **5.43 MB VmRSS、1 线程**（省 ~29 MB 与 8 线程）。
   - **O3 虚拟化与合帧节流终端视口**：隔离输入重组作用域并用 `LazyColumn` 按行虚拟化，实机 3,000 行洪峰输出 **30 ms（100,000 行/秒）**、`dumpsys gfxinfo` 仅 **2.50% 掉帧 / 0 次 Vsync 丢失 / P95 15 ms**。
   - **O4 冷启动并行化 + 懒加载 DI + 资产快速路径**：`vivo V2352A`（Android 16）实测热启 **76.3 ms**、冷启 **266.0 ms**、冷启到 ACP 后端监听首连全链路 **~1.44 s**。
   - **O5 插件列表虚拟化**：`PluginsScreen` 改用稳定唯一键 `LazyColumn`，消除插件页滚动卡顿。
3. **R8 极致裁剪**：DEX 从 13 个 `54.71 MB` 降至 **1 个约 `3 MB`（-94%）**，完整离线 Release APK 约 `131 MB`（含 `120 MB` 内置 Ubuntu/Node/DSH/`pnpm` 环境包，App 本体仅约 `6 MB`）。

> 完整实机性能与预览版问题排查记录见：
> - [2026-12-02 vivo V2352A (Android 16) 深度性能基准报告](docs/device-tests/2026-12-02-vivo-v2352a-android16/README.md)
> - [2026-11-29 DSH 0.2.3 预览版实机问题清单与审计修复记录](docs/device-tests/2026-11-29-dsh-0.2.3-preview-issues.md)
> - [2026-11-27 vivo V2618A (Android 17) 实机基准与后台虚拟屏原始记录](docs/device-tests/2026-11-27-vivo-v2618a-android17/)

---

## 整体架构：双进程隔离 + 三层混合运行时

DSHN 采用 **「Android Bionic 原生层 + Ubuntu glibc 用户态容器 + 静态 musl 兜底中继」** 三段协同、**双进程隔离**（`:app` UI 进程与 `:runtime` 容器守护进程）以及 **11 个 Gradle 模块**（`:app` + 5 个 `:core:*` + 5 个 `:feature:*`）：

```text
┌─────────────────────── :app 进程 (Android Bionic 原生环境) ───────────────────────┐
│  Kotlin / Jetpack Compose UI (对话 / 插件管理 / 上下文透视 / 终端 / 设备桥 / 设置)  │
│  ├─ 11 模块解耦：:core:{data,security,runtime,bridge,ui} + :feature:{5 个页面模块}  │
│  ├─ Rust JNI 核心 libdshn_core.so (Bionic, 16KB 对齐, 2.18 MB, 零翻译零开销)       │
│  │    ├─ extractor.rs : APK 零拷贝切片流式解压 (.tar.gz/.tar.zst) + 硬件 SHA-256   │
│  │    ├─ fast_chat.rs : rustls + ring 极速直连 SSE 对话 (~0.25 s 可用)             │
│  │    ├─ frame.rs     : RGBA DirectByteBuffer → FNV-1a 脏帧跳过 → Rust JPEG        │
│  │    └─ pty.rs       : 原生 POSIX PTY (openpty/fork/TIOCSCTTY，直挂 /bin/bash)    │
│  ├─ DeviceBridgeHttpTransport (127.0.0.1 随机端口 + 256-bit Token, O1 主路径)      │
│  ├─ DeviceBridgeMcpServer (私有 UDS: files/bridge/device-mcp.sock, 0600, 兜底)     │
│  └─ VirtualDisplayController (经已授权 Root 或无线 ADB 驱动独立后台虚拟屏)          │
└─────────────────────────────┬──────────────────────────┬──────────────────────────┘
                              │ AIDL + HTTP/UDS          │ su / ADB shell,v2,raw
                              ▼                          ▼
┌─────────── :runtime 进程 (bxroot + Ubuntu 24.04 glibc) ──────────┐ ┌─ app_process ─┐
│  前台服务 (specialUse) 隔离守护，容器崩溃不影响主界面                │ │ 后台虚拟屏代理  │
│  ├─ CPU 指令：原生 ARM64，零指令集翻译（大核实测 85%–100% 裸机性能） │ │ DisplayManager│
│  ├─ 路径兼容：bxroot LD_PRELOAD 轻量拦截（远轻于 proot ptrace）     │ │ ImageReader   │
│  ├─ Node 24.22.3 + pnpm 10.34.9 + DSH 0.2.3-alpha.3 (`--profile acp`)│ │ UiAutomation  │
│  ├─ dshn-session-bridge.mjs (--patch 注入，不改 DSH 源码)：        │ │ InputManager  │
│  │    会话历史 / 上下文与缓存命中率透视 / 插件管理 / 提问与斜杠命令   │ └───────────────┘
│  └─ /opt/dshn/dshn-mcp-relay (393 KB 静态 musl Rust，UDS 兜底)     │
└──────────────────────────────────────────────────────────────────┘
```

---

## 核心功能

- **新版原生对话体验与多模态识图**：
  - **顶栏单行状态与模型选择器**：左侧状态圆点 +「模型 · 思考强度」一键下拉（宽屏双栏、手机二级菜单），内置按时段切换的问候语。
  - **单行输入栏与 `AttachSheet` 上传面板**：支持相册、相机（`FileProvider`，免 `CAMERA` 权限）与容器文件上传，原生支持 DSH ACP 多模态识图（`imagePrompt=true`），附件按会话严格隔离。
  - **交互式上下文与缓存命中率透视弹窗**：点击输入框旁的百分比圆环，查看上下文占用三段条（系统提示词 / 工具 / 消息）、Prompt 缓存命中率、可展开复制的 System Prompt、已挂载 Tools 及 Skills。
  - **多会话持久化、归档与永久删除**：经 `--patch` 插件 `dshn-session-bridge.mjs` 读取真实会话历史（损坏文件只读保护、不篡改原文件），支持冷启 Fast-Chat 有界衔接（`FastChatHandoff`）、斜杠命令与 `ask_user_question` 原生弹窗。
- **第三方模型配置测试器与本地回环无感握手**：
  - 内置 `ModelCapabilityCatalog` 与 `ModelConfigTester` / `ModelConfigTestDialog`，自动过滤协议不支持的兼容字段（严格对齐 `COMPLETIONS_COMPAT_GATE` 19 项白名单）。
  - 支持本机第三方 OpenAI 兼容服务端（`localhost` / `127.0.0.1` / `::1`）明文 HTTP、`https→http` 自动回退与容器 `NO_PROXY` 直连。
- **DSH 原生插件管理与内置 `pnpm 10.34.9`**：
  - 开箱预置纯 JS `pnpm 10.34.9`（遇 `missingPnpm` 自动补齐重试），支持离线开关官方内置可选插件包、安装/卸载 npm 或 GitHub 插件，以及经 SAF 导入本地 `.tgz` / `.tar.gz` / `.zip` 插件包（Zip-Slip 防护、256 MB 暂存上限与安装前全权限确认框）。
- **Android 14+–17 多分辨率后台虚拟屏**：
  - 经已授权 Root 或无线 ADB（`shell,v2,raw:`）启动独立 `VirtualDisplayAgent`，绕过 OriginOS 等厂商对 `overlay_display_devices` 的限制，支持 5 档持久化分辨率预设热切换、逐次确认、审计日志与 250 ms 观测限频。
- **Rust 原生隔离终端与安全默认值**：
  - 默认经 `libdshn_core.so` 原生 POSIX PTY 运行独立 `DSH_HOME=/root/.dsh-terminal` 容器 bash（支持实时按键与行输入切换、Android 16 IME 去重与扩展快捷键栏），授权 Root 后可切换宿主机 Root 终端。
  - 所有设备读屏、无障碍操作、后台虚拟屏、无线 ADB 与 Root 开关**默认全关**；`AdbArgvPolicy` 与 `RootCommandPolicy` 执行结构化 `argv` 校验，全模式硬禁访问 `dev.dshn.app/files/security` 与 `dev.dshn.app.alpha/files/security`。

详细架构与测试文档：
- [Rust 性能核心与后台虚拟屏架构文档](docs/architecture/rust-perf-and-virtual-display.md)
- [11 模块化分层架构与分支约定](docs/architecture/modularization.md)
- [2026-12-02 vivo V2352A 实机性能基准报告](docs/device-tests/2026-12-02-vivo-v2352a-android16/README.md)
- [项目总览与演进记录](PROJECT.md)

---

## 构建、签名与测试

环境要求：JDK 21、Android SDK Platform 36（`compileSdk 36`、`minSdk 30`、`arm64-v8a`）；预编译 Rust `.so` 已随仓库提供（工具链版本、复现脚本与最新 SHA-256 见 [rust-perf-and-virtual-display.md](docs/architecture/rust-perf-and-virtual-display.md)），如需重编 Rust 核心另需 Rust 工具链与 Android NDK r27c。

### 1. 常规单元测试与开发构建

```bash
# 运行全部 JVM 单元测试与无密钥开发期 R8 构建
./gradlew testDebugUnitTest :app:assembleDevRelease

# 开发期跳过内置离线环境资产打包（APK 约 6 MB）
./gradlew :app:assembleDevRelease -PdshnSkipBundledEnv=true

# 校验内置离线环境资产完整性（4 项清单 + SHA-256）
node scripts/env/verify-env-assets.mjs
```

### 2. Alpha 正式签名 Release 构建（`alphaRelease`）

正式发布签名密钥**不提交至仓库**，可通过 Gradle 属性、环境变量或本地未跟踪的 `local.properties` 提供：

```properties
DSHN_ALPHA_STORE_FILE=/path/to/dshn-alpha.jks
DSHN_ALPHA_STORE_PASSWORD=<store-password>
DSHN_ALPHA_KEY_ALIAS=dshn-alpha
DSHN_ALPHA_KEY_PASSWORD=<key-password>
```

配置后执行：

```bash
./gradlew :app:assembleRelease
# 产物: app/build/outputs/apk/release/app-release.apk (dev.dshn.app.alpha, v0.5.0-alpha.1)
```

> 若未配置 `DSHN_ALPHA_*`，`devRelease` 自动回退至本机 debug keystore（便于 CI 和无密钥开发者本地验证）；RC 分支 `feat/rust-perf-engine` 使用完全独立的 `DSHN_RC_*` 配置，与 Alpha 证书隔离。

---

## 致谢

DSHN 的诞生与落地离不开以下优秀开源项目与作者的卓越工作，谨致诚挚感谢：

- **上游 [@deepseek-ai/dsh](https://github.com/deepseek-ai/dsh) 与 DeepSeek AI 团队**：感谢打造强大的 DeepSeek Harness 智能体框架、开放的 ACP 协议与插件架构，让移动端原生客户端得以在免改上游核心的前提下提供完整智能体体验。
- **[bxroot](https://github.com/qiannianhuanxiang/bxroot) 及其作者 [@qiannianhuanxiang](https://github.com/qiannianhuanxiang)**（MIT 许可）：感谢打造高可靠、16 KB 页对齐的用户态 ARM64 Linux 兼容运行时（`ulx` 加载器 + `LD_PRELOAD` 路径映射），避免了传统 `proot` 的 `ptrace` 性能陷阱，让完整 Ubuntu 24.04 + Node.js 24 + DSH 免 Root 在手机上跑出接近原生的执行与 I/O 速度。
- **[DSH Sugar](https://github.com/xiaoxiao44443/DSH-Sugar) 及其作者 [@xiaoxiao44443](https://github.com/xiaoxiao44443)**（MIT 许可）：感谢开源分享 `profile-resolution` 启动热优化思路以及 Android 14+ 后台独立虚拟屏的参考设计。
- **底层生态与开源社区**：感谢 [Ubuntu](https://ubuntu.com/)、[Node.js](https://nodejs.org/)、[pnpm](https://pnpm.io/)、[Agent Client Protocol (ACP)](https://agentclientprotocol.com/)、[Rust](https://www.rust-lang.org/) 与 Android Jetpack Compose 社区的所有贡献者。

> 声明：DSHN 是独立的非官方开源社区客户端（MIT 许可），与 DeepSeek AI 无官方隶属或赞助关系；许可证、第三方声明与 Ubuntu rootfs GPL 源码书面提供条款见 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)，完整变更记录见 [CHANGELOG.md](CHANGELOG.md)。
