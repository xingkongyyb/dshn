# DSHN — DeepSeek Harness Native

[English](README.md) | **简体中文**

> **把完整的 DeepSeek Harness（DSH）编码与对话智能体装进原生安卓应用。**  
> 当前默认分支：`feat/rust-perf-engine` · RC 版本 **`v0.4.0-rc.3`**（`dev.dshn.app` · 内置 **`DSH 0.2.2-rc.5`** + **`pnpm 10.34.9`**）

DSHN 是一款基于 **Jetpack Compose (Material 3)**、**Rust 原生核心（`libdshn_core.so`）** 与 **[`bxroot`](https://github.com/qiannianhuanxiang/bxroot)** 构建的 [`@deepseek-ai/dsh`](https://github.com/deepseek-ai/dsh) 原生安卓客户端。它面向 **Android 11–17（`arm64-v8a`）**，**默认免 Root、免 Termux、无需电脑**——安装包已自带离线 Ubuntu `24.04.5` + Node.js `24.22.3` + `pnpm 10.34.9` + ACP Slim 裁剪版 `DSH 0.2.2-rc.5`，开箱即用，并在功能集成层面**零修改上游 DSH 源码**（完全通过标准 ACP 协议、只增式 `--patch` 桥接与 MCP 服务器对接）。

---

## 目录

- [快速上手（6 步首启向导）](#快速上手6-步首启向导)
- [应用功能全景](#应用功能全景)
  - [1. 原生对话与多模态识图](#1-原生对话与多模态识图)
  - [2. 三种模型接入方式](#2-三种模型接入方式)
  - [3. 插件管理（内置 pnpm 10.34.9）](#3-插件管理内置-pnpm-10349)
  - [4. Rust 原生隔离终端](#4-rust-原生隔离终端)
  - [5. 设备桥与后台虚拟屏（默认关闭）](#5-设备桥与后台虚拟屏默认关闭)
  - [6. 设置与运维维护](#6-设置与运维维护)
- [双渠道共存（RC 与 Alpha 双开）](#双渠道共存rc-与-alpha-双开)
- [真机实测性能](#真机实测性能)
- [权限清单与安全边界](#权限清单与安全边界)
- [技术架构简览](#技术架构简览)
- [自行构建、签名与测试](#自行构建签名与测试)
- [致谢](#致谢)
- [延伸文档与许可](#延伸文档与许可)

---

## 快速上手（6 步首启向导）

首次打开 DSHN 会进入内置的 6 步设置向导（进度在后台被杀后自动恢复，日后可随时在「设置 → 重新运行设置向导」重开）：

1. **欢迎**：了解本地容器智能体模式与安全边界。
2. **离线运行环境**：一键将 APK 内置的 Ubuntu `24.04.5`、Node.js `24.22.3`、`pnpm 10.34.9` 与 `DSH 0.2.2-rc.5` 经 Rust 流式校验（SHA-256）并解压至应用私有目录。
3. **模型凭证**：可直接使用 **DeepSeek 官方账号登录**、粘贴 **DeepSeek 官方 API Key**，或跳过并在设置中配置**第三方 OpenAI 兼容服务端**。
4. **执行权限档位**：选择默认容器执行模式（`Workspace Write` / `Read Only` / `Full Access (Bash Enabled)`）。
5. **后台保活**：按需授予通知权限与电池优化豁免，降低长任务在息屏时被系统清理的概率。
6. **完成**：自动启动后台 `:runtime` 服务并进入对话主页。

---

## 应用功能全景

### 1. 原生对话与多模态识图

- **顶栏状态与模型切换**：左侧实时状态圆点（绿就绪 / 黄启动中 / 红出错 / 灰未启动）+「**模型 · 思考强度**」一体化胶囊下拉菜单（平板/宽屏左右双栏，手机两级切换，思考强度中文化展示）；右侧一键「新对话」（空对话直接复用）。
- **左侧会话抽屉**：
  - 支持在默认目录或**指定容器目录**新建对话；
  - 支持对话搜索、按日期分组、**对话 / 已归档**筛选、单条归档与永久删除（带破坏性确认框；损坏的会话文件以只读形式展示，绝不篡改原文件）；
  - 底部快捷直达 **插件**、**终端**、**设备桥与 Root**、**设置**，并显示当前运行环境与 DSH 版本。
- **富文本消息与工具交互**：
  - O(N) Markdown 渲染（代码块一键复制、表格、引用、链接）、可折叠深度思考区、工具调用状态与最大 16,000 字符输出预览；
  - 支持单条复制、编辑重发、重新生成、长流式输出防截断、自动跟随与一键回底；
  - 原生弹窗响应 DSH 的工具审批（`request_permission`）与交互式提问（`ask_user_question`）；
  - **冷启窗口极速直连（Fast-Chat）**：初次冷启动且容器尚未连上 ACP 前，可由 Rust 原生 `rustls` 客户端先行回复，容器就绪后自动通过会话绑定的结构化信封（`FastChatHandoff`，上限 16 轮 / 24,000 字）衔接进 DSH 会话。
- **单行输入栏与多模态附件**：
  - **`+` 上传面板**：
    - **相册 / 相机**：相机通过 `FileProvider` 调用系统拍照（**免申请 `CAMERA` 权限**），直接走 DSH ACP 原生多模态识图（实机验证 `imagePrompt=true`）；
    - **文件**：自动复制到当前会话工作目录的 `uploads/` 下并附加容器路径，严格按会话隔离；
  - **审批策略胶囊**：直接在输入框旁切换「**按需确认**（本对话记住）」「**逐次确认**」「**自动允许**」，并可随时按工具或按对话撤销免确认授权；
  - **上下文、缓存命中率与 `tok/s` 生成速度透视**：点击输入栏百分比圆环，实时查看上下文窗口占用三段条（系统提示词 / 工具 / 消息）、**Prompt 缓存命中率**（总命中率与上轮命中率）、**实时生成速度（`tok/s`、首字延迟 TTFT 与会话均值，自动剔除工具执行耗时）**、可展开复制的 System Prompt、已注册 Tools（内置 / MCP）以及已发现 Skills；
  - 输入 `/` 自动弹出斜杠命令补全菜单。

### 2. 三种模型接入方式

在「**设置 → 模型与 API Key**」中可同时维护并在顶栏自由切换：

1. **DeepSeek 官方账号**：经系统浏览器 OAuth 登录并回调 `dshn://deepseek-account`，免手动管理 Key。
2. **DeepSeek 官方 API Key**：经 Android Keystore AES-GCM 加密存储；高级选项支持自定义 `DEEPSEEK_BASE_URL`、搜索网关地址与联网搜索方式（自动 / DeepSeek 官方消息搜索 / DeepSeek Search API）。
3. **第三方 OpenAI 兼容服务商**：
   - 支持添加多个自定义供应商、Base URL、API Key 与模型条目，内置 `ModelCapabilityCatalog` 并严格按 DSH `COMPLETIONS_COMPAT_GATE` 19 项白名单过滤不兼容字段；
   - 提供「**测试配置**」（`ModelConfigTester`）对话框，一键实测网络连通、鉴权、对话与多模态识图；
   - **本机服务无感直连**：针对本机部署的推理服务（`localhost` / `127.0.0.1` / `::1`），自动放行回环明文 HTTP、支持 `https→http` 自动回退并向容器注入 `NO_PROXY` 绕过系统代理。

### 3. 插件管理（内置 `pnpm 10.34.9`）

入口位于左侧抽屉「**插件**」或「**设置 → 插件管理**」，直接对接 DSH `0.2.2-rc.5` 的 `pluginManager` 服务：

- **内置可选插件**：离线一键启用 / 停用随 DSH 附带的 16 个官方可选插件包；
- **外部与本地导入**：支持输入 npm 包名、GitHub 仓库安装/卸载，或通过 Android 系统文件选择器导入本地 `.tgz` / `.tar.gz` / `.zip` 插件包（开放 `*/*` 避免厂商选择器灰显 `.tgz`、流式预校验 `package.json` 与 `dsh.bundle`、修复 ZIP 权限与可执行位、防御 Zip-Slip、清理/配额自动保护已安装本地插件）；
- **内置纯 JS `pnpm 10.34.9`**：新安装包离线自带并自动释放，无需联网下载即可就绪；兼容 pnpm v10 构建脚本审批流程，检测到 `missingPnpm` 时优先离线恢复并重试；
- **安装前强确认**：任何安装路径均先弹窗展示包名、来源，并明示安装脚本将在容器内以完整权限运行。

### 4. Rust 原生隔离终端

入口位于左侧抽屉「**终端**」或「**设置 → 终端**」：

- **Ubuntu 容器 Shell（默认）**：经 `libdshn_core.so` 的 **Rust 原生 POSIX PTY（`pty.rs`）** 直接在 `/dev/ptmx` 上拉起 `/bin/bash -il`，使用独立 `DSH_HOME=/root/.dsh-terminal`，与主对话会话互不干扰；
- **极轻资源占用与流畅刷屏**：实机测试拉起 bash 仅需 **374 ms**、仅占 **5.43 MB 内存与 1 线程**；输出区采用 `LazyColumn` 行虚拟化与合帧节流，3,000 行瞬时刷屏仅耗时 **30 ms**；
- **手机端友好输入**：配备横向扩展快捷键栏（`ESC`、`TAB`、`CTRL`、`^C`、`^D`、方向键、`|`、`/`、`~`、`-`、`:wq`），可一键切换「**实时按键模式**」（适合 `vim` / TUI，内置 Android 16 IME 去重）与「**行输入模式**」；
- **宿主机 Root Shell（可选）**：默认锁定，仅在设备桥中显式授权 Root 后开放，支持以 `uid=0` 操作宿主机。

### 5. 设备桥与后台虚拟屏（默认关闭）

入口位于左侧抽屉或「**设置 → 设备桥与 Root**」。**所有能力默认全关**，开启后通过 **Streamable HTTP MCP**（`127.0.0.1` 随机端口 + 256-bit 恒定时间令牌，无常驻中继子进程；保留静态 musl UDS 中继作兜底）向 DSH 暴露 13 个固定设备工具：

| 分组 | MCP 工具 | 说明 |
|---|---|---|
| **信息与观测** | `device_info`、`device_sensors`、`device_screen_tree`、`device_screenshot` | 读取设备状态、传感器、无障碍界面树与截屏（观测调用含 250 ms 限频） |
| **主屏交互** | `device_tap`、`device_swipe`、`device_input`、`device_global_action` | 需显式开启无障碍操控权限，变更类动作默认逐次弹窗确认 |
| **后台虚拟屏** | `device_virtual_display_open`、`device_virtual_display_action` | 经已授权 Root 或无线 ADB 启动独立 `VirtualDisplayAgent`，绕过 OriginOS 等系统对 `overlay_display_devices` 的禁用，不打扰主屏；支持 5 档分辨率预设（`540×960` / `720×1280` / `900×1600` / `1080×1920` / `1280×720` 横屏）热切换与 Rust JPEG 实时预览 |
| **ADB / Root 通道** | `device_adb_exec`、`device_root_status`、`device_root_exec` | 无线 ADB 局域网发现/配对与结构化 `AdbArgvPolicy` 白名单；可选 `su` 授权（可设 TTL 时效）与 `RootCommandPolicy` 校验 |

页面内还提供高级「**调试台（Device Lab）**」用于单步测试各项设备能力，所有调用均记录至私有审计日志 `audit.jsonl`。

### 6. 设置与运维维护

- **常规**：外观（浅色 / 深色 / 跟随系统）、界面语言（简体中文 / English / 跟随系统）。
- **执行权限与工作目录**：切换容器执行档位（`Workspace Write` / `Read Only` / `Full Access (Bash Enabled)`，注：部分 Android 内核不支持 Landlock 时运行 `bash` 需开启 `Full Access`）、配置默认对话工作目录与可选显式宿主机挂载目录。
- **后台运行**：前台服务（`specialUse`）保活状态、通知权限、电池优化白名单，以及 Android 12+ 幽灵进程限制（`PhantomProcessKiller`）修复指引。
- **运行环境**：实时查看 Ubuntu / Node / DSH / `pnpm` / 桥接状态，支持容器启停重启、一键自检、事务化修复/重装、两阶段 `~/.dsh` 快照与兼容回滚、以及在线升级 DSH。
- **日志与诊断**：查看 `:runtime` 环形日志与错误详情，一键导出脱敏诊断包。

---

## 双渠道共存（RC 与 Alpha 双开）

DSHN 维护 **RC 稳定线（本分支）** 与 **Alpha 预览线** 两条独立通道，采用不同包名、不同 RSA-4096 签名密钥与不同回调协议，**可在同一部手机上同时安装、并发运行、零冲突**：

| 对比项 | **RC 稳定线（默认分支）** | **Alpha 预览线** |
|---|---|---|
| **Git 分支** | `feat/rust-perf-engine` | `preview/dsh-0.2.3-alpha.3` |
| **应用名称 / 包名** | `DSHN` · `dev.dshn.app` | `DSHN Alpha` · `dev.dshn.app.alpha` |
| **版本号 / `versionCode`** | **`0.4.0-rc.3`** / `40003`（`0.4.x`） | **`0.5.0-alpha.2`** / `50002`（`0.5.x`） |
| **内置 DSH 版本** | **`0.2.2-rc.5`** | **`0.2.3-alpha.3`** |
| **内置工具链** | Ubuntu `24.04.5` + Node `24.22.3` + `pnpm 10.34.9` | Ubuntu `24.04.5` + Node `24.22.3` + `pnpm 10.34.9` |
| **OAuth 回调 / 图标** | `dshn://deepseek-account` · 蓝色图标 | `dshn-alpha://deepseek-account` · 紫色渐变图标 |
| **正式签名配置** | `rcRelease`（`DSHN_RC_*`） | `alphaRelease`（`DSHN_ALPHA_*`） |
| **差异特性** | 纯净稳定线：**不含** 0.2.3 语音（无麦克风权限）与 Git 插件导入器 | 额外包含 DSH 0.2.3 语音（ASR/TTS）与 Git 插件导入器 |

---

## 真机实测性能

以下数据均在 **vivo V2352A（高通骁龙 8s Gen 3 / 16 GB RAM / Android 16）** 上对 `v0.4.0-rc.1` 正式签名版实测测得，原始记录见 [2026-12-02 实机基准报告](docs/device-tests/2026-12-02-vivo-v2352a-android16/README.md)（Android 17 `vivo V2618A` 与虚拟屏基准见 [2026-11-27 报告](docs/device-tests/2026-11-27-vivo-v2618a-android17/)）：

| 测试维度 | 实测指标 | 说明 |
|---|---|---|
| **应用启动** | 热启 **76.3 ms** · 冷启 **266.0 ms** · 全链路 ACP 就绪 **~1.44 s** | 冷启首帧后 `+270 ms` 即拉起容器 |
| **内存占用** | 前台主进程 **75.9 MB** PSS · `:runtime` **11.0 MB** PSS · 终端 bash **5.43 MB**（1 线程） | 后台静置时主进程回落至 36.1 MB、容器 63.0 MB |
| **容器内命令执行** | `/bin/true` **7.05 ms** · `node -e` **45.75 ms** · `dsh --version` **127.6 ms** · `pnpm --version` **384.5 ms** | `find` 扫 12,748 个文件仅 **312.9 ms**；`grep` 扫全包 JS 仅 **361 ms** |
| **文件读写吞吐** | 32 MB 顺序读 **3,232 MB/s** · 16 MB `fsync` 落盘 **602.2 MB/s** · 4 KB 随机读 **492,876 IOPS** | 117.7 MB `node` 二进制冷读 **872.5 MB/s**；12,748 离散文件全量读 2.28 s |
| **对比宿主机大核原生** | `true × 30`（170 vs 175 ms）、`fsync`（31 vs 31 ms）、4 KB 读（25 vs 26 ms） | `libbxroot` 容器保持宿主机大核 **85%–100%** 裸机性能 |
| **终端刷屏与帧率** | 3,000 行洪峰输出 **30 ms（100,000 行/秒）** | `gfxinfo` 仅 **2.50% 掉帧**、**0 次 Vsync 丢失**、P50 **8 ms** / P95 **15 ms** |

---

## 权限清单与安全边界

- **最小权限声明（RC 版 `AndroidManifest.xml`）**：仅声明网络/Wi-Fi、前台服务（`specialUse`）、唤醒锁、通知与电池优化豁免；**不申请 `RECORD_AUDIO`（麦克风）、`CAMERA`（相机）、定位、通讯录或全盘存储权限**，且禁止 Android 系统备份导出（`android:allowBackup="false"`）。
- **明确容器边界**：`bxroot` 是用户态路径兼容层，**不是安全沙箱**。容器仅挂载 `/dev`、`/proc`、`/sys`、`files/bridge:/run/dshn-bridge`（`0700`）与用户显式选择的工作区；`/sdcard` 与应用密钥目录 `files/security/` 永不挂载。
- **双包密钥保护与审计**：敏感 API Key、ADB 身份与审计日志均存放在容器外 `files/security/` 并由 AndroidKeyStore AES-GCM 加密；`RootCommandPolicy` 在所有模式下硬禁访问 `dev.dshn.app/files/security` 与 `dev.dshn.app.alpha/files/security`。

---

## 技术架构简览

DSHN 采用 **双进程隔离（`:app` UI 进程 + `:runtime` 容器守护进程）** 与 **11 个 Gradle 模块（`:app` + 5 个 `:core:*` + 5 个 `:feature:*`）**：

```text
┌─────────────────────── :app 进程 (Android Bionic 原生环境) ───────────────────────┐
│  Jetpack Compose Material 3 UI（向导 / 对话 / 插件 / 终端 / 设备桥 / 分组设置）     │
│  ├─ Rust JNI 核心 libdshn_core.so (16KB 对齐, 2.18 MB, 9 个 JNI 导出函数)          │
│  │    ├─ extractor.rs : APK 零拷贝切片流式解压 (.tar.gz/.tar.zst) + 硬件 SHA-256   │
│  │    ├─ fast_chat.rs : rustls + ring 冷启窗口极速直连 SSE 对话                     │
│  │    ├─ frame.rs     : DirectByteBuffer → FNV-1a 脏帧跳过 → Rust JPEG             │
│  │    └─ pty.rs       : 原生 POSIX PTY (openpty/fork/TIOCSCTTY，直挂 /bin/bash)    │
│  ├─ DeviceBridgeHttpTransport (127.0.0.1 随机端口 + 256-bit 令牌, O1 主路径)       │
│  ├─ DeviceBridgeMcpServer (私有 UDS: files/bridge/device-mcp.sock, 0600, 兜底)     │
│  └─ VirtualDisplayController (经已授权 Root 或无线 ADB 驱动独立后台虚拟屏)          │
└─────────────────────────────┬──────────────────────────┬──────────────────────────┘
                              │ AIDL + HTTP/UDS          │ su / ADB shell,v2,raw
                              ▼                          ▼
┌─────────── :runtime 进程 (bxroot + Ubuntu 24.04 glibc) ──────────┐ ┌─ app_process ─┐
│  specialUse 前台服务守护（单写锁 / 5s 看门狗 / 有界重启）          │ │ 后台虚拟屏代理  │
│  ├─ 原生 ARM64 执行 + bxroot LD_PRELOAD 轻度路径映射               │ │ DisplayManager│
│  ├─ Node 24.22.3 + pnpm 10.34.9 + DSH 0.2.2-rc.5 (`--profile acp`)│ │ ImageReader   │
│  ├─ dshn-session-bridge.mjs (--patch 注入，不改 DSH 源码)：        │ │ UiAutomation  │
│  │    会话历史 / context.inspect / plugins.* / 斜杠命令 / 提问     │ │ InputManager  │
│  └─ /opt/dshn/dshn-mcp-relay (393 KB 静态 musl，UDS 兜底)         │ └───────────────┘
└──────────────────────────────────────────────────────────────────┘
```

---

## 自行构建、签名与测试

环境要求：JDK 21、Android SDK Platform 36（`compileSdk 36`、`minSdk 30`、`arm64-v8a`）。预编译 Rust `.so` 已随仓库提供（精确版本、复现脚本与 SHA-256 见 [Rust 性能核心文档](docs/architecture/rust-perf-and-virtual-display.md)）；如需重编 `rust/`，另需 Rust 工具链与 Android NDK r27c。

### 1. 单元测试与开发构建

```bash
# 运行全部 JVM 单元测试与无密钥 R8 开发包
./gradlew testDebugUnitTest :app:assembleDevRelease

# 开发期跳过约 120 MB 的离线环境资产（APK 约 6 MB）
./gradlew :app:assembleDevRelease -PdshnSkipBundledEnv=true

# 校验 Rust 核心单测与静态中继编译
cargo test --manifest-path rust/Cargo.toml -p dshn-core --lib --no-default-features
cargo check --manifest-path rust/Cargo.toml -p dshn-mcp-relay

# 校验内置离线环境资产完整性（Ubuntu / Node / DSH / pnpm）
node scripts/env/verify-env-assets.mjs
```

### 2. RC 正式签名构建（`rcRelease`）

正式发布签名密钥**不入仓库**，通过 Gradle 属性、环境变量或本地未跟踪的 `local.properties` 提供：

```properties
DSHN_RC_STORE_FILE=/path/to/dshn-rc.jks
DSHN_RC_STORE_PASSWORD=<store-password>
DSHN_RC_KEY_ALIAS=dshn-rc
DSHN_RC_KEY_PASSWORD=<key-password>
```

配置后构建正式签名 Release APK：

```bash
./gradlew :app:assembleRelease
# 输出: app/build/outputs/apk/release/app-release.apk (dev.dshn.app, v0.4.0-rc.1)
```

> 未配置 `DSHN_RC_*` 时，`devRelease` 自动回退至本机 debug keystore，便于 CI 与开发者快速编译；Alpha 分支 `preview/dsh-0.2.3-alpha.3` 使用完全独立的 `DSHN_ALPHA_*` 签名配置。

---

## 致谢

DSHN 的诞生与落地离不开以下优秀开源项目与作者的卓越工作，谨致诚挚感谢：

- **上游 [@deepseek-ai/dsh](https://github.com/deepseek-ai/dsh) 与 DeepSeek AI 团队**：感谢打造强大的 DeepSeek Harness 智能体框架、开放的 ACP 协议与插件架构，让移动端原生客户端得以在免改上游核心的前提下提供完整智能体体验。
- **[bxroot](https://github.com/qiannianhuanxiang/bxroot) 及其作者 [@qiannianhuanxiang](https://github.com/qiannianhuanxiang)**（MIT 许可）：感谢打造高可靠、16 KB 页对齐的用户态 ARM64 Linux 兼容运行时（`ulx` 加载器 + `LD_PRELOAD` 路径映射），避免了传统 `proot` 的 `ptrace` 性能陷阱，让完整 Ubuntu 24.04 + Node.js 24 + DSH 免 Root 在手机上跑出接近原生的执行与 I/O 速度。
- **[DSH Sugar](https://github.com/xiaoxiao44443/DSH-Sugar) 及其作者 [@xiaoxiao44443](https://github.com/xiaoxiao44443)**（MIT 许可）：感谢开源分享 `profile-resolution` 启动热优化思路以及 Android 14+ 后台独立虚拟屏的参考设计。
- **底层生态与开源社区**：感谢 [Ubuntu](https://ubuntu.com/)、[Node.js](https://nodejs.org/)、[pnpm](https://pnpm.io/)、[Agent Client Protocol (ACP)](https://agentclientprotocol.com/)、[Rust](https://www.rust-lang.org/) 与 Android Jetpack Compose 社区的所有贡献者。

> 声明：DSHN 是独立的非官方开源社区客户端（MIT 许可），与 DeepSeek AI 无官方隶属或赞助关系；相关商标与版权归各自所有者所有，详见 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)。

---

## 延伸文档与许可

- [2026-12-02 vivo V2352A (Android 16) `0.4.0-rc.1` 实机性能基准报告](docs/device-tests/2026-12-02-vivo-v2352a-android16/README.md)
- [2026-12-02 `0.4.0-rc.1` 代码审查报告与后续修改清单](docs/reviews/2026-12-02-rc-0.4.0-rc.1.md)
- [Rust 性能核心与后台虚拟屏架构文档](docs/architecture/rust-perf-and-virtual-display.md)
- [11 模块化分层架构与分支约定](docs/architecture/modularization.md)
- [项目总览与演进记录](PROJECT.md) · [变更日志](CHANGELOG.md) · [许可证与第三方开源声明](THIRD_PARTY_NOTICES.md) · [AI 协作提交规范](AGENTS.md)
