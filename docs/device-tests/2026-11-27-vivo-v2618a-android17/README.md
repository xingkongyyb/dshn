# vivo V2618A (Android 17 / API 37) 实机原始基准与验证留档（2026-11-27）

本目录保存 `feat/rust-perf-engine`（`v0.4.0-perf-dev` / `versionCode = 6`）在真机 **`vivo V2618A`**（Qualcomm SM8850，Android 17 / SDK 37，Kernel `6.12.58`，`1440×3200`）上的**未裁剪原始命令输出**，用于回应审查报告 `docs/reviews/2026-11-27-feat-rust-perf-engine.md` 的 **C5** 条目。

## 原始文件清单

| 文件 | 采集命令 | 核心实测结果 |
|---|---|---|
| [device-info.txt](device-info.txt) | `adb shell getprop` / `uname -a` / `wm size` / `dumpsys package dev.dshn.app` | `vivo V2618A`，Android 17 (API 37)，SM8850，`versionName=0.4.0-perf-dev` |
| [apk-size-breakdown.txt](apk-size-breakdown.txt) | .NET `ZipFile` 遍历 `app-devRelease.apk` | 总包 **`126,125,662 B` (`120.28 MB`)**；**1 个 `classes.dex` (`3.26 MB`)**；11 个 `.so` (`4.38 MB`)；5 个离线环境资产 (`114.83 MB`)；去离线包后 App 本体 **`5.46 MB`** |
| [cold-start-am-start.txt](cold-start-am-start.txt) | `am force-stop dev.dshn.app` 后执行 3 次 `am start -W -n dev.dshn.app/.MainActivity` | `LaunchState: COLD`：`TotalTime = 140 ms` / `115 ms` / `98 ms`（`WaitTime = 141 / 116 / 100 ms`） |
| [meminfo.txt](meminfo.txt) | 运行环境附着就绪后执行 `dumpsys meminfo dev.dshn.app` 与 `dev.dshn.app:runtime` | `:app` `TOTAL PSS = 104,495 KB` (`102.0 MB`，`RSS = 250,204 KB`)；`:runtime` `TOTAL PSS = 45,703 KB` (`44.6 MB`，`RSS = 134,232 KB`) |
| [virtual-display-bench.txt](virtual-display-bench.txt) | ADB shell (`uid=2000`) 执行 `app_process` 启动 `VirtualDisplayAgent --native-lib-dir ...` + `libdshn_core.so` | `rust_encoder=true`，`OPEN = 75.3 ms`，`EMPTY_POLL = 2.0 ms`，`LAUNCH Settings = 165.0 ms`，`OBSERVE #1 = 44.3 ms` (`58,083 B` JPEG + `42` UI 节点)，`OBSERVE #2 脏帧跳过 = 1.9 ms` (`unchanged=true`，`0 B` JPEG)，`TAP direct=true = 40.0 ms`，`CLOSE = 24.5 ms` |
| [plugin-install-confirm.png](plugin-install-confirm.png) | `adb shell screencap -p` 实机截屏 | 验证 **A5**：点击插件「安装」后弹出 `确认安装插件？` 对话框，明确展示包名、来源及容器完整权限脚本执行警告 |

## 预编译 Rust 二进制核对（C6）

本次实测安装包内的两个预编译 ARM64 库均由 `rustc 1.100.0 (0ef1bc386 2026-11-09)` + Android NDK `27.2.12479018`（r27c）执行 `rust/build-android.ps1` 重新编译生成：

- `libdshn_core.so` (`2,269,304 B`)：`d902ca622e2a8711faa0e2c5b6dc901ab71653f2be3e613a7481381c0754c446`
- `libdshn_mcp_relay.so` (`402,248 B`)：`b9f19c8a6dd1aadd3ac2f0dbe3a4bd70eff8dcd7be41002ffc3142d3f68b2ec3`

## UI 与自动化验证摘要

- **插件安装二次确认（A5）**：实机打开「侧边栏 → 插件 → 输入 `dsh_demo_plugin` → 点击安装」，UI 弹出 `确认安装插件？` 对话框，明确展示解析后的包名、来源（`npm 仓库`）及「安装插件会在容器内以完整权限执行安装脚本（如 postinstall / prepare）…」安全警告；点击取消未触发安装。
- **自动化测试**：4/4 JS 语法检查、5/5 Rust 宿主单元测试、`dshn-mcp-relay` musl 交叉检查、29 套 / 76 个 Gradle JVM 单元测试全部通过（0 失败 / 0 跳过）。
