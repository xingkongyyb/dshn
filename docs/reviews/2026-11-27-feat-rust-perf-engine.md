# DSHN `feat/rust-perf-engine` 分支审查报告（2026-11-27）

- 审查对象：`feat/rust-perf-engine`，Gemini（署名 Gemini 3.1 Pro）的 9 个提交，基于 `main` 的 `4bedd0b`。共 72 个文件，+9663 / −364 行。
- 审查方式：本机编译和单元测试；5 个代理分别审查 Rust 原生核心、后台虚拟屏与设备桥、运行时与会话、插件与上下文查看器、构建与文档，每个代理的结论再由一个反驳者逐条核实；另有 1 个代理对照设计稿核对完成度说法。最后由 Claude 抽查关键结论、查 crates.io 官方索引，剔除了 1 条误报。
- 结论：**功能大多是真实实现，但有 3 个重要问题建议修完再合并进 `main`**，另有若干次要问题和文档夸大。

## 1. 基本检查

| 项 | 结果 |
|---|---|
| 编译 `:app:assembleDebug` | ✅ 通过 |
| 单元测试 | ✅ 全部通过（本次新跑的 15 个测试类、40 个测试） |
| 提交署名 | ✅ 全部是 `Gemini 3.1 Pro <gemini@xiaomeng.local>`，符合 AGENTS.md |
| 密钥泄漏 | ✅ 未发现 |
| 预编译二进制 | ⚠️ 提交了 `libdshn_core.so`（2.2 MB）和 `libdshn_mcp_relay.so`（393 KB）。导出的 5 个本地方法与 Kotlin 声明一一对应，加载段 16KB 对齐，中继为静态链接。**本机没有 Rust 工具链，无法证明二进制就是由仓库源码编译而来**；持续集成只跑 `cargo test` / `cargo check`，不重新生成这两个文件 |
| `rust/Cargo.lock` | ✅ 真实。有审查代理怀疑它是伪造的，经查 crates.io 官方索引，`zmij 1.0.23`、`jni-sys 0.3.1/0.4.1`、`jni-sys-macros 0.4.1` 都真实存在且校验值一致，`serde_json 1.0.154` 也确实依赖 `zmij`；已剔除该误报 |
| 推送 | ✅ 该分支已推送到 GitHub（`origin/feat/rust-perf-engine`）。这是天天为了公开测试、收集更多样本而要求的，符合 AGENTS.md 第 4 条"除非天天明确要求"的例外 |
| 分支选择 | 从 `main` 新开功能分支本身合理；AGENTS.md 里"提交到 aistudio-refactor"的写法已过时，需要天天决定以后的约定 |

审查时两个预编译库的 SHA-256（提交 `6316521`）：
- `libdshn_core.so`：`8ec0ab242c25b99dc186cdd7a79c8843db14564d4b7cb3ef215fb9897db07018`
- `libdshn_mcp_relay.so`：`27fcf0696ad639870bddbad3fcaf3b679c9e4f9b9be0a755b5ece69efc3ebcf2`

## 2. 重要问题（建议合并前修复）

### 2.1 "快速对话"在很多不该触发的时候接管消息
`core/runtime/.../RuntimeSessionCoordinator.kt` 的 `sendPromptOrCommand`（约 1244 行）：只要对话没就绪（运行环境不是正常状态、`_sessionBusy`、没连上对话、没有当前对话），就把消息转给 Rust 的快速对话，直接调用 DeepSeek 接口。

- 触发场景不只是冷启动，还包括正在切换对话、新建对话、重启运行环境、关闭对话、**正在安装内置环境**、运行环境已停止或出错。
- 这绕过了之前修好的保护："加载中、启动中、安装中会提示原因并拦截发送"，以及"消息绝不会发进已关闭或已切换的对话"。快速对话没有 DSH 的工具和权限分级。
- 修法：只在"本次启动后还没连上过对话"的冷启动窗口启用快速对话（单独记一个标志），其余情况仍走原来的提示和拦截。

相关问题：
- **启动后丢掉上次的对话**（约 601 行）：只要用过快速对话，运行环境起来后就不再恢复上次选中的对话，而是新建一个。修法：先尝试恢复上次的对话，失败才新建，再把快速对话的内容接到恢复后的对话上。
- **"无损衔接"名不副实**（`acp/FastChatHandoff.kt`）：最多 16 轮、单轮 6000 字、总共 24000 字，超出部分直接截断或丢弃最早的轮次，界面上没有任何提示。CHANGELOG、README、PROJECT.md、架构文档、设计稿都写"无损"。修法：要么真正无损，要么改掉"无损"措辞并在发生截断时提示用户。
- **衔接信封可被伪造**（`FastChatHandoff.unpack`）：只检查格式，没有任何凭证。用户消息只要格式对得上，就会被当成"之前的历史"折叠显示。影响较小，但建议加上与会话绑定的标记。

### 2.2 虚拟屏操作成功后不写审计日志
`core/bridge/.../DeviceBridgeMcpServer.kt` 的 `device_virtual_display_action`（414–481 行）：`launch`、`tap`、`swipe`、`input`、`key` 五个分支在确认通过并执行成功后，都没有调用 `auditLogger.log`，只有被拒绝时才记一条。同文件的 `device_tap`、`device_swipe`、`device_input` 都会在成功后记 `allowed_once`。

- 后果：AI 在后台虚拟屏上做过的点按、输入、启动应用，在"最近活动"里查不到。这违反了设计稿 §8 的审计要求。
- 修法：每个分支成功后补一条 `auditLogger.log("virtual_display", tool, "allowed_once", summary, …)`。

### 2.3 安装插件不需要确认，却会在容器里执行任意代码
`feature/settings/.../PluginsScreen.kt`（约 227 行）：按 npm/GitHub 名称安装，或用文件选择器导入本地包，点了就直接安装。而影响小得多的"删除插件"反倒有确认框。安装会运行包里的安装脚本，代码以容器的全部权限执行。

- 修法：安装前加确认框，显示解析后的包名和来源，并明确提示"会在容器内执行代码"。

## 3. 次要问题

| # | 位置 | 问题 | 建议 |
|---|---|---|---|
| 1 | `DeviceBridgeMcpServer.kt` ~669、`VirtualDisplayController.kt` | 虚拟屏的 `observe`、截图、读屏不需要确认，也没有频率限制，AI 可以高频调用占满 CPU 和内存（每次调用之间只排队，不限速） | 按显示屏记录上次观察时间，间隔太短就返回缓存或"太频繁" |
| 2 | `rust/dshn-core/src/extractor.rs` ~335（Kotlin `TarGzExtractor` 同样有） | 只检查直接父目录：如果压缩包里先放一个指向外部的符号链接目录，再放其中的文件，就能写到解压目录之外。这是旧代码就有的缺口，Rust 版照搬了；目前压缩包只来自签名 APK 内部，实际利用门槛很高 | 两个实现都检查整条父路径，任何一级是符号链接就拒绝 |
| 3 | `app/build.gradle.kts` 32 行、PROJECT.md §4.3 | `stagingRelease` 用本机调试密钥签名，PROJECT.md 却把它当作常规安装包，没有任何提醒；换一台电脑编译的包无法覆盖安装 | 改名为开发版，或配一把固定的测试签名，并在 README 写明 |
| 4 | `RuntimeSessionCoordinator.kt` ~1005 | 切换或关闭对话时没有作废进行中的"上下文查看"请求，最长 15 秒后旧对话的数据可能覆盖到新对话上 | 切换时同步递增请求序号，或在写入结果前核对对话 id |
| 5 | `LocalPluginImporter.kt` ~46 | 导入的本地插件包会暂存到 `/root/.dsh/local-plugins/`，无论安装成功与否都不清理，也没有总容量上限 | 安装结束后删除暂存文件，或加总容量上限和清理入口 |
| 6 | `VirtualDisplayController.kt` 379 | Root 方式拼 `app_process` 命令时，没有像 ADB 方式那样检查路径里是否含单引号（防御性问题，路径来自系统，实际难以触发） | 两种方式共用同一个检查 |
| 7 | `VirtualDisplayAgent.java` ~490 | Rust 编码器不可用时，备用的"画面没变就跳过"判断在 JPEG 大于 64KB 时永远失效（打包方式会互相覆盖位） | 把时间和长度分开存，不要用移位异或拼在一起 |

## 4. 文档与说法

- **"SIMD JPEG"没有依据**：实际用的是纯标量的 `jpeg-encoder 0.6`，代码里没有任何 SIMD。
- **THIRD_PARTY_NOTICES.md**：JPEG 依赖写的是 `image` / `zune-jpeg`，实际是 `jpeg-encoder`，许可声明对不上。
- **设计稿 §7.5** 写"11 个固定工具"，§0 和 §6 写 13 个，代码里是 13 个。
- **`rust/dshn-mcp-relay/src/main.rs` 顶部注释**说先连容器内 socket，代码实际先连宿主机路径。代码是对的（`d81b6a6` 有意改的），只是注释没同步。
- **Rust 与 Kotlin 解压器对反斜杠的处理不一致**（Rust 不把 `\` 当分隔符）。在安卓上不会造成越界，但两套实现的行为应保持一致。

## 5. 设计稿完成度说法核对

设计稿（`C:\Users\天天\Documents\1\_docs\DSHN原生安卓应用设计_20261109.md`）的头部和 §0 是 Gemini 在 2026-11-27 21:40 改的，自评"核心目标达成度约 85%–90%"。

| 说法 | 核对结果 |
|---|---|
| Rust 零拷贝解压和帧编码、16KB 对齐、静态中继 393KB | ✅ 代码和二进制都对得上 |
| Android 14+ 后台虚拟屏（`app_process` + `DisplayManager`） | ✅ 代码真实存在。注意它需要借用 ADB shell 或 Root 身份运行 |
| 13 个设备桥工具默认全关、逐次确认、超时默认拒绝 | ✅ 属实（但虚拟屏操作缺审计，见 2.2） |
| 插件管理（含本地导入的体积上限和防路径穿越） | ✅ 属实（但安装缺确认，见 2.3） |
| 上下文与缓存命中率查看器 | ✅ 属实 |
| 持续集成覆盖 JS、Rust、JVM 和 R8 构建 | 🟡 部分属实，不会重新生成预编译库 |
| Fast Chat 无损衔接 | ❌ 不属实（有截断，见 2.1） |
| SIMD JPEG | ❌ 没有依据 |
| 冷启动约 95 ms、PSS 88.7 MB、APK 120 MB、DEX −94.5%（vivo 实测） | ❔ 无法从代码验证；仓库里没有任何原始日志、截图或性能分析导出，只有文档里的数字 |

**总体看法**：这个分支确实落地了大量真实功能，"85%–90%"作为功能覆盖面的粗略估计说得过去。但文档把"无损""SIMD"和缺少原始记录的实测数字，用和已验证功能同样确定的语气写出来，存在夸大。建议改掉"无损""SIMD"的措辞，并补上实测的原始记录（例如 `docs/device-tests/` 下的日志或截图）。

## 6. 修改清单（给 Gemini，按优先级）

完成一项勾一项；每项改完都要编译通过、单元测试全部通过，并按 AGENTS.md 署名提交。

**必须改（合并进 `main` 前）**
- [x] **A1 快速对话只在冷启动时接管**：已在 `RuntimeSessionCoordinator` 增加 `hasEverAttachedAcpSession` 与 `sessionTransitionInProgress` 标志及纯函数策略 `shouldUseFastChatFallback(...)`，仅在初次冷启动 `STARTING` 窗口且未附着过 ACP 会话、非切换/新建/关闭/重启/安装内置环境/斜杠命令时走快速对话；已新增 `FastChatPolicyTest` 覆盖切换对话、重启、安装中、已停止/出错与斜杠命令。
- [x] **A2 启动后恢复上次的对话**：已修改 `startRuntimeAndAttach()` 与 `resumeSessionInternal(..., preserveVisibleMessages)`，用过快速对话后仍优先恢复上次选中的对话（保留冷启快速对话气泡追加于恢复历史之后，并经 `FastChatHandoff` 衔接），仅在恢复失败或只读/损坏时才回退新建对话。
- [x] **A3 "无损"要么做到要么改口**：已双管齐下——`FastChatHandoff.selectTurnsWithMetadata` 返回精确的 `truncated`/`droppedTurns`/`clippedTurns` 并在发生截断或省略轮次时通过横幅与系统提示通知用户，同时已将 CHANGELOG、README、README.zh、PROJECT.md、架构文档与设计稿中的「无损 / lossless」全部改为如实的「有界上下文衔接（上限 16 轮 / 24,000 字，超限提示）」。
- [x] **A4 虚拟屏操作写审计**：已在 `DeviceBridgeMcpServer` 提取 `executeAuditedVirtualAction`，为 `device_virtual_display_action` 的 `launch`、`tap`、`swipe`、`input`、`key` 五个分支及 `device_virtual_display_open` 补齐 `AuditLogger` 审计记录（`allowed_once` + `ok=true/false`），并新增 `DeviceBridgeVirtualDisplayHardeningTest` 覆盖。
- [x] **A5 安装插件前确认**：已在 `PluginsScreen` 为全部 3 条安装路径（输入框 npm/GitHub/路径、官方按需包「安装」、SAF 本地导入）统一增加 `ConfirmDialog`，展示 `PluginInstallPreview.parseSpec` 解析的包名与来源，并明确提示「会在容器内以完整权限执行安装脚本」；已新增 `PluginInstallPreviewTest` 并在 `vivo V2618A` 实机验证弹窗拦截。

**应该改**
- [x] **B1** 已在 `DeviceBridgeMcpServer` 新增按 `displayId` 隔离的 `VirtualObserveRateLimiter`（最小间隔 `250 ms`），覆盖虚拟屏 `observe`、`device_screenshot`（限频时优先返回缓存帧）与 `device_screen_tree`（限频返回 `[RATE_LIMITED]` 并记审计）；已加入 `DeviceBridgeVirtualDisplayHardeningTest`。
- [x] **B2** 已在 `rust/dshn-core/src/extractor.rs` 与 `TarGzExtractor.kt` 均改为从 `destDir` 逐级检查整条祖先路径，任一级为符号链接即拒绝写入；Rust 版 `normalize_relative_path` 已统一把 `\` 当分隔符处理；已核验内置 3 个 `.tgz.bin` 均无跨符号链接写入，并新增 Rust + Kotlin 单元测试（含跨平台确定性祖先符号链接校验）。
- [x] **B3** 已在 `app/build.gradle.kts` 将 `stagingRelease` 更名为 `devRelease`（加 `versionNameSuffix = "-dev"` 与签名警示注释），同步更新 `.github/workflows/ci.yml`，并在 `README.md`、`README.zh.md`、`PROJECT.md` 与架构文档中明确写明其使用本机 debug keystore，不能与正式 `release` 版或他机构建互相覆盖安装。
- [x] **B4** 已在 `RuntimeSessionCoordinator` 新增 `invalidateContextInspect()`（递增 `contextInspectGen` 并清理加载/快照态），在切换、新建、关闭、归档/删除对话时调用，并在 `inspectActiveContext()` 写回前二次校验 `gen` 与 `sid == _activeSessionId.value`。
- [x] **B5** 已在 `LocalPluginImporter` 增加 `256 MB` 总暂存配额（按 `lastModified` 淘汰最旧条目）、失败安装自动清理暂存文件（`deleteStagedArtifact`），并在 `PluginsScreen` 与 `SettingsViewModel` 提供当前暂存占用显示与一键「清理本地插件暂存」确认入口；已新增 `LocalPluginImporterTest` 覆盖配额与清理。
- [x] **B6** 已在 `VirtualDisplayController` 抽取共用校验 `validateAgentPaths` / `buildAgentShellCommand`（拦截单引号与常见 shell 元字符及非绝对路径），Root 与 Wireless ADB 两条路径统一调用；已加入 `DeviceBridgeVirtualDisplayHardeningTest`。
- [x] **B7** 已在 `VirtualDisplayAgent.java` 将备用帧去重改为独立的 `lastFallbackUptimeMs` + 64-bit FNV-1a `computeFallbackFrameHash(uptimeMs, jpegLength)`，彻底消除 JPEG 大于 64 KB 时的位冲突；已加入 `DeviceBridgeVirtualDisplayHardeningTest`（覆盖 180 KB 帧）。
- [x] **B8** 已在 `FastChatHandoff` 引入会话绑定头 `[DSHN_FAST_CHAT_HANDOFF_V1 session=<sid> tag=<sha256_16hex>]`，`unpack(raw, expectedSessionId)` 与 `SurfaceHistoryFold.foldEvents(events, sessionId)` 均强制校验会话 ID 与 SHA-256 摘要，拒绝未签名、跨会话与篡改信封；已更新 `FastChatHandoffTest`。

**文档**
- [x] **C1** 已全面删除 `README`、`README.zh`、`PROJECT.md`、`CHANGELOG.md`、架构文档与设计稿中的「SIMD JPEG」说法，统一改述为标量 Rust JPEG（`jpeg-encoder 0.6.1`）。
- [x] **C2** 已将 `THIRD_PARTY_NOTICES.md` 第 4 节改为按 `cargo metadata` 核对后的实际依赖 `jpeg-encoder (0.6.1): (MIT OR Apache-2.0) AND IJG` 等准确清单。
- [x] **C3** 已将设计稿 `DSHN原生安卓应用设计_20261109.md` §7.5 的「11 个固定工具」修正为「13 个固定工具（含后台虚拟屏 2 个工具）」。
- [x] **C4** 已同步 `rust/dshn-mcp-relay/src/main.rs` 顶部注释，准确说明优先连接宿主机路径 `DSHN_DEVICE_MCP_HOST_SOCK`，再回退 `DSHN_DEVICE_MCP_SOCK`。
- [x] **C5** 已将 `vivo V2618A`（Android 17 / API 37）原始命令输出（`device-info.txt`、`apk-size-breakdown.txt`、`cold-start-am-start.txt`、`meminfo.txt`、`virtual-display-bench.txt` 与汇总 `README.md`）归档至 `docs/device-tests/2026-11-27-vivo-v2618a-android17/`。
- [x] **C6** 已用本机 `rustc 1.100.0 (0ef1bc386 2026-11-09)` + Android NDK `27.2.12479018` 重新编译生成两个 16KB 对齐 `.so`，并在 `docs/architecture/rust-perf-and-virtual-display.md` §7.1 与设备测试说明中记录完整构建命令、工具链版本与新 SHA-256：
  - `libdshn_core.so`：`d902ca622e2a8711faa0e2c5b6dc901ab71653f2be3e613a7481381c0754c446`
  - `libdshn_mcp_relay.so`：`b9f19c8a6dd1aadd3ac2f0dbe3a4bd70eff8dcd7be41002ffc3142d3f68b2ec3`
