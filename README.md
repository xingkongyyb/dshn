# DSHN — DeepSeek Harness Native for Android

**English** | [简体中文](README.zh.md)

> **Run the full DeepSeek Harness (`@deepseek-ai/dsh`) coding & chat agent natively on Android.**  
> Default branch: `feat/rust-perf-engine` · RC release **`v0.4.0-rc.3`** (`dev.dshn.app` · bundled **`DSH 0.2.2-rc.5`** + **`pnpm 10.34.9`**)

DSHN is a native Android Material 3 (Jetpack Compose) client for [`@deepseek-ai/dsh`](https://github.com/deepseek-ai/dsh), powered by an AArch64 **Rust native core (`libdshn_core.so`)** and **[`bxroot`](https://github.com/qiannianhuanxiang/bxroot)**. Built for **Android 11–17 (`arm64-v8a`)**, it requires **no Root by default, no Termux, and no PC setup** — the APK bundles a complete offline Ubuntu `24.04.5` + Node.js `24.22.3` + `pnpm 10.34.9` + ACP Slim `DSH 0.2.2-rc.5` runtime while keeping all functional integrations **outside upstream DSH source** (standard ACP, insert-only `--patch` plugins, and MCP).

---

## Contents

- [First-Run Setup (6-Step Wizard)](#first-run-setup-6-step-wizard)
- [App Feature Guide](#app-feature-guide)
  - [1. Native Chat & Multimodal Vision](#1-native-chat--multimodal-vision)
  - [2. Three Model Credential Routes](#2-three-model-credential-routes)
  - [3. Plugin Manager (with Bundled pnpm 10.34.9)](#3-plugin-manager-with-bundled-pnpm-10349)
  - [4. Rust Native Isolated Terminal](#4-rust-native-isolated-terminal)
  - [5. Device Bridge & Background Virtual Display (Opt-In)](#5-device-bridge--background-virtual-display-opt-in)
  - [6. Settings & Runtime Maintenance](#6-settings--runtime-maintenance)
- [Dual-Channel Co-installation (RC & Alpha)](#dual-channel-co-installation-rc--alpha)
- [On-Device Benchmarks](#on-device-benchmarks)
- [Permissions & Security Model](#permissions--security-model)
- [Architecture Overview](#architecture-overview)
- [Building, Signing & Testing](#building-signing--testing)
- [Acknowledgements](#acknowledgements)
- [Documentation & Notices](#documentation--notices)

---

## First-Run Setup (6-Step Wizard)

Launching DSHN for the first time guides you through a 6-step setup flow (progress persists across process death and can be re-opened anytime under **Settings → Run setup again**):

1. **Welcome**: Overview of local container execution and security defaults.
2. **Offline Runtime**: One-tap Rust streaming extraction & SHA-256 verification of bundled Ubuntu `24.04.5`, Node.js `24.22.3`, `pnpm 10.34.9`, and `DSH 0.2.2-rc.5`.
3. **Model Credentials**: Sign in with a **DeepSeek Account**, enter an **Official DeepSeek API Key**, or skip to configure a **Third-Party OpenAI-Compatible Provider**.
4. **Execution Tier**: Choose container execution policy (`Workspace Write` / `Read Only` / `Full Access (Bash Enabled)`).
5. **Background Keep-Alive**: Optionally grant notifications and battery optimization exemption for long-running agent turns.
6. **Finish**: Starts the isolated `:runtime` service and lands on the Chat screen.

---

## App Feature Guide

### 1. Native Chat & Multimodal Vision

- **Status Top Bar & Unified Model Picker**: Live status indicator dot (ready / starting / error / stopped) combined with a compact **`Model · Reasoning Effort`** dropdown (side-by-side two-pane layout on tablets/wide screens; two-level picker on phones) and a quick **New Chat** button.
- **Session Drawer**:
  - Start a new chat in the default folder or in a **chosen container directory**;
  - Search sessions, browse by day, filter **Chats / Archived**, archive/unarchive, or permanently delete with destructive confirmation (corrupt session files render read-only without moving or mutating them);
  - Direct drawer shortcuts to **Plugins**, **Terminal**, **Device bridge & Root**, and **Settings**, plus a live runtime/DSH version footer.
- **Streaming Messages & Tool Cards**:
  - O(N) Markdown renderer (code blocks with one-tap copy, tables, quotes, links), collapsible thinking block, tool-call cards with up to 16,000-char output previews, copy / edit-and-resend / regenerate, auto-follow with jump-to-bottom button, and truncation-free streaming;
  - Native dialogs for ACP tool approval (`request_permission`) and interactive prompts (`ask_user_question`);
  - **Cold-Start Fast-Chat Handoff**: During the initial cold-start `STARTING` window before ACP attaches, Rust `rustls` Fast-Chat answers immediately and hands turns into DSH via a session-authenticated `FastChatHandoff` envelope (bounded to 16 turns / 24,000 chars).
- **Single-Row Composer & Attachments**:
  - **`+` Attach Sheet**:
    - **Album / Camera**: Camera capture uses `FileProvider` (**no `CAMERA` permission required**), sending native ACP multimodal vision prompts (`imagePrompt=true` verified on device);
    - **File**: Copies files into the active chat's `uploads/` directory with per-session attachment isolation;
  - **Approval Policy Chip**: Switch between **Ask once (remember in chat)**, **Ask each**, and **Auto-allow**, or revoke trusted tools/chats inline;
  - **Live Context, Cache & `tok/s` Speed Inspector**: Tap the composer percentage ring to inspect context usage (`system` / `tools` / `messages`), **prompt cache hit rate** (overall & last turn), **model generation speed (`tok/s`, TTFT, and session average, excluding tool-call wait windows)**, expandable/copyable System Prompt sections, mounted Tools (built-in / MCP), and discovered Skills;
  - Type `/` for slash-command autocomplete.

### 2. Three Model Credential Routes

Manage all three routes under **Settings → Model & API key**:

1. **DeepSeek Account Sign-In**: System-browser OAuth returning via `dshn://deepseek-account`.
2. **Official DeepSeek API Key**: Stored with AndroidKeyStore AES-GCM encryption; advanced controls for custom `DEEPSEEK_BASE_URL`, search gateway URL, and web search provider (`Auto` / `DeepSeek official` / `DeepSeek Search API`).
3. **Third-Party OpenAI-Compatible Providers**:
   - Configure custom providers, Base URLs, API keys, and per-model capabilities with `ModelCapabilityCatalog` and strict `COMPLETIONS_COMPAT_GATE` (19-field) whitelist filtering;
   - Built-in **Test Configuration** dialog (`ModelConfigTester`) verifying reachability, auth, chat completion, and vision;
   - **Seamless Local Loopback**: Supports cleartext HTTP, automatic `https→http` fallback, and container `NO_PROXY` bypass for local servers on `localhost` / `127.0.0.1` / `::1`.

### 3. Plugin Manager (with Bundled `pnpm 10.34.9`)

Accessible via Drawer → **Plugins** or **Settings → Plugins**, backed by DSH `0.2.2-rc.5`'s native `pluginManager`:

- Toggle all 16 bundled official optional plugin packages offline;
- Install/remove npm or GitHub plugins, or import local `.tgz` / `.tar.gz` / `.zip` archives via Android SAF (`*/*` picker compatibility for OEM ROMs, streaming `package.json` / `dsh.bundle` pre-validation, ZIP dir/exec permission fixes, Zip-Slip defense, and active-plugin protection during staging cleanup);
- Ships pure-JS **`pnpm 10.34.9`** offline with automatic offline staging on startup and pnpm v10 build-script approval retry;
- Every installation path shows an explicit confirmation dialog detailing package name, source, and full-container install script privileges.

### 4. Rust Native Isolated Terminal

Accessible via Drawer → **Terminal** or **Settings → Terminal**:

- **Ubuntu Container Shell (default)**: Spawns `/bin/bash -il` directly on `/dev/ptmx` via `libdshn_core.so`'s **Rust native POSIX PTY (`pty.rs`)** with isolated `DSH_HOME=/root/.dsh-terminal`;
- **Lightweight & Smooth**: Measured at **374 ms** shell spawn, **5.43 MB VmRSS / 1 thread** (saving ~29 MB & 8 threads over Node PTY wrappers), and `LazyColumn` virtualized rendering handling 3,000-line bursts in **30 ms**;
- **Mobile Input Ergonomics**: Scrollable extra-key bar (`ESC`, `TAB`, `CTRL`, `^C`, `^D`, arrows, `|`, `/`, `~`, `-`, `:wq`) and instant switch between **Live keys** (for `vim`/TUI, with Android 16 IME deduplication) and **Line input**;
- **Host Root Shell (opt-in)**: Locked by default; unlocked only after explicit Root authorization in Device Bridge.

### 5. Device Bridge & Background Virtual Display (Opt-In)

Accessible via **Device bridge & Root**. **All capabilities default OFF.** When enabled, DSHN exposes 13 fixed MCP tools over **Streamable HTTP MCP** (`127.0.0.1` ephemeral port + 256-bit constant-time token, zero resident relay subprocess; static musl UDS relay kept as fallback):

| Group | MCP Tools | Notes |
|---|---|---|
| **Info & Observe** | `device_info`, `device_sensors`, `device_screen_tree`, `device_screenshot` | Device metadata, sensors, accessibility tree & screenshots (250 ms observe rate limit) |
| **Main-Screen Actions** | `device_tap`, `device_swipe`, `device_input`, `device_global_action` | Requires opt-in Accessibility control; per-call confirmation enabled by default |
| **Background Virtual Display** | `device_virtual_display_open`, `device_virtual_display_action` | Launches privileged `VirtualDisplayAgent` via Root or Wireless ADB (bypassing OEM `overlay_display_devices` blocks on Android 14+–17); 5 resolution presets (`540×960` / `720×1280` / `900×1600` / `1080×1920` / `1280×720` landscape) with live Rust JPEG preview |
| **ADB / Root Channels** | `device_adb_exec`, `device_root_status`, `device_root_exec` | Wireless ADB discovery/pairing + structured `AdbArgvPolicy`; opt-in `su` (with configurable TTL) + `RootCommandPolicy` |

Includes an advanced **Device Lab** screen for step-by-step diagnostics, with full `audit.jsonl` logging.

### 6. Settings & Runtime Maintenance

- **General**: Appearance (`Light` / `Dark` / `System`), Language (`简体中文` / `English` / `System`).
- **Permissions & Workspace**: Execution tier (`Workspace Write` / `Read Only` / `Full Access (Bash Enabled)` — note `Full Access` is needed for `bash` on Android kernels without Landlock), default chat working directory, and optional explicit host workspace mount.
- **Background**: `specialUse` foreground service status, notification & battery optimization shortcuts, and Android 12+ Phantom Process Killer fix guide.
- **Runtime Environment**: Component health checks, start/restart/stop, container self-test, transactional repair/reinstall, two-phase `~/.dsh` snapshots & compatibility-checked rollback, and in-app DSH upgrade.
- **Logs & Diagnostics**: Live `:runtime` ring-buffer logs and one-tap diagnostic export.

---

## Dual-Channel Co-installation (RC & Alpha)

DSHN ships **RC Stable (default branch)** and **Alpha Preview** as two completely isolated apps with separate package IDs, RSA-4096 signing keys, and OAuth schemes so both run side-by-side on one device:

| Dimension | **RC Stable (default branch)** | **Alpha Preview** |
|---|---|---|
| **Git Branch** | `feat/rust-perf-engine` | `preview/dsh-0.2.3-alpha.3` |
| **App Name / `applicationId`** | `DSHN` · `dev.dshn.app` | `DSHN Alpha` · `dev.dshn.app.alpha` |
| **Version / `versionCode`** | **`0.4.0-rc.3`** / `40003` (`0.4.x`) | **`0.5.0-alpha.2`** / `50002` (`0.5.x`) |
| **Bundled DSH** | **`0.2.2-rc.5`** | **`0.2.3-alpha.3`** |
| **Bundled Toolchain** | Ubuntu `24.04.5` + Node `24.22.3` + `pnpm 10.34.9` | Ubuntu `24.04.5` + Node `24.22.3` + `pnpm 10.34.9` |
| **OAuth Scheme / Icon** | `dshn://deepseek-account` · Blue icon | `dshn-alpha://deepseek-account` · Violet gradient icon |
| **Signing Config** | `rcRelease` (`DSHN_RC_*`) | `alphaRelease` (`DSHN_ALPHA_*`) |
| **Feature Scope** | Stable RC: **excludes** 0.2.3 voice (`RECORD_AUDIO` absent) and Git plugin importer | Adds DSH 0.2.3 voice (ASR/TTS) and Git plugin importer |

---

## On-Device Benchmarks

Measured on **`vivo V2352A` (Snapdragon 8s Gen 3 / 16 GB RAM / Android 16)** running signed `v0.4.0-rc.1` (full report: [2026-12-02 Benchmark Report](docs/device-tests/2026-12-02-vivo-v2352a-android16/README.md); Android 17 `vivo V2618A` & virtual display benchmarks: [2026-11-27 Report](docs/device-tests/2026-11-27-vivo-v2618a-android17/)):

| Benchmark | Measured Result | Notes |
|---|---|---|
| **Startup Latency** | Hot **76.3 ms** · Cold **266.0 ms** · Cold → Live ACP **~1.44 s** | Container launches at `+270 ms` |
| **Memory Footprint** | Main **75.9 MB** PSS · `:runtime` **11.0 MB** PSS · Terminal bash **5.43 MB** (1 thread) | Background idle drops to 36.1 MB main / 63.0 MB container |
| **Container Commands** | `/bin/true` **7.05 ms** · `node -e` **45.75 ms** · `dsh --version` **127.6 ms** · `pnpm --version` **384.5 ms** | `find` over 12,748 files in **312.9 ms**; `grep` across all JS in **361 ms** |
| **File I/O Throughput** | 32 MB seq read **3,232 MB/s** · 16 MB `fsync` **602.2 MB/s** · 4 KB rand read **492,876 IOPS** | Cold 117.7 MB `node` binary read **872.5 MB/s**; 12,748 discrete files read in 2.28 s |
| **vs Host Big-Core Native** | `true × 30` (170 vs 175 ms), `fsync` (31 vs 31 ms), 4 KB read (25 vs 26 ms) | **85%–100%** bare-metal big-core throughput inside `libbxroot` |
| **Terminal Burst & UI FPS** | 3,000-line burst in **30 ms (100,000 lines/s)** | `gfxinfo`: **2.50% janky frames**, **0 missed Vsync**, P50 **8 ms** / P95 **15 ms** |

---

## Permissions & Security Model

- **Minimal Manifest Permissions (RC)**: Network/Wi-Fi, `specialUse` foreground service, wake lock, notifications, and battery-optimization exemption only — **no `RECORD_AUDIO`, no `CAMERA`, no location/contacts/broad storage**, and `android:allowBackup="false"`.
- **Container Boundary**: `bxroot` is a user-space compatibility layer, **not a security sandbox**. Only `/dev`, `/proc`, `/sys`, `files/bridge:/run/dshn-bridge` (`0700`), and an optional explicit workspace are bound; `/sdcard` and `files/security/` are never bound.
- **Secret Protection & Auditing**: API keys, ADB identities, and `audit.jsonl` live outside the container in `files/security/` encrypted with AndroidKeyStore AES-GCM. `RootCommandPolicy` hard-blocks both `dev.dshn.app/files/security` and `dev.dshn.app.alpha/files/security` in all modes.

---

## Architecture Overview

DSHN splits native Android UI/acceleration and the Ubuntu/Node agent across **two isolated processes** (`:app` and `:runtime`) and **11 Gradle modules** (`:app` + 5 `:core:*` + 5 `:feature:*`):

```text
┌──────────────────── :app process (Native Android Bionic) ────────────────────┐
│  Jetpack Compose Material 3 UI (Setup / Chat / Plugins / Shell / Settings)   │
│  ├─ libdshn_core.so (Rust JNI, 16KB-aligned, 2.18 MB, 9 JNI exports)         │
│  │    ├─ extractor.rs : zero-copy APK slice tar.gz/zst + hardware SHA-256    │
│  │    ├─ fast_chat.rs : rustls/ring cold-start SSE Fast-Chat                 │
│  │    ├─ frame.rs     : DirectByteBuffer → FNV-1a dirty-skip → Rust JPEG     │
│  │    └─ pty.rs       : native POSIX PTY (openpty/fork/TIOCSCTTY for bash)   │
│  ├─ DeviceBridgeHttpTransport (127.0.0.1 ephemeral port + 256-bit token, O1) │
│  ├─ DeviceBridgeMcpServer (private UDS: files/bridge/device-mcp.sock, 0600)  │
│  └─ VirtualDisplayController (opt-in Root su or Wireless ADB shell,v2,raw)   │
└──────────────────────────┬───────────────────────────┬───────────────────────┘
                           │ AIDL + HTTP/UDS           │ su / ADB shell,v2,raw
                           ▼                           ▼
┌───────── :runtime process (bxroot + Ubuntu 24.04 glibc) ────────┐ ┌─ app_process ─┐
│  specialUse ForegroundService (lock / 5s watchdog / restarts)   │ │ VirtualDisplay│
│  ├─ Native ARM64 execution + bxroot LD_PRELOAD path mapping     │ │ DisplayManager│
│  ├─ Node 24.22.3 + pnpm 10.34.9 + DSH 0.2.2-rc.5 (`acp`)        │ │ ImageReader   │
│  ├─ dshn-session-bridge.mjs (--patch plugin, zero DSH edits):   │ │ UiAutomation  │
│  │    sessions, context.inspect, plugins.*, commands, HITL      │ │ InputManager  │
│  └─ /opt/dshn/dshn-mcp-relay (393 KB static musl, UDS fallback) │ └───────────────┘
└─────────────────────────────────────────────────────────────────┘
```

---

## Building, Signing & Testing

Requirements: JDK 21, Android SDK Platform 36 (`compileSdk 36`, `minSdk 30`, `arm64-v8a`). Prebuilt Rust `.so` binaries are checked in (compiler version, build script, and SHA-256 checksums are in [Rust Core & Virtual Display Architecture](docs/architecture/rust-perf-and-virtual-display.md)); rebuilding `rust/` requires Rust (`aarch64-linux-android` + `aarch64-unknown-linux-musl`) and Android NDK r27c.

```bash
# Run JVM unit tests and build keyless R8 devRelease
./gradlew testDebugUnitTest :app:assembleDevRelease

# Fast iteration without the ~120 MB bundled offline container assets (~6 MB APK)
./gradlew :app:assembleDevRelease -PdshnSkipBundledEnv=true

# Run Rust host unit tests & relay compile check
cargo test --manifest-path rust/Cargo.toml -p dshn-core --lib --no-default-features
cargo check --manifest-path rust/Cargo.toml -p dshn-mcp-relay

# Verify bundled offline asset manifest & SHA-256 checksums
node scripts/env/verify-env-assets.mjs
```

### Signed RC Release Build (`rcRelease`)

Keystores and passwords are **never committed** to Git. Provide them via Gradle properties, environment variables, or gitignored `local.properties`:

```properties
DSHN_RC_STORE_FILE=/path/to/dshn-rc.jks
DSHN_RC_STORE_PASSWORD=<store-password>
DSHN_RC_KEY_ALIAS=dshn-rc
DSHN_RC_KEY_PASSWORD=<key-password>
```

Then run:

```bash
./gradlew :app:assembleRelease
# Output: app/build/outputs/apk/release/app-release.apk (dev.dshn.app, v0.4.0-rc.1)
```

> Without `DSHN_RC_*`, `devRelease` automatically falls back to the local debug keystore for CI and keyless builds. The Alpha branch (`preview/dsh-0.2.3-alpha.3`) uses independent `DSHN_ALPHA_*` credentials.

---

## Acknowledgements

DSHN would not be possible without the outstanding upstream projects and authors below:

- **Upstream [`@deepseek-ai/dsh`](https://github.com/deepseek-ai/dsh) & the DeepSeek AI team**: For building DeepSeek Harness, its clean ACP interface, and extensible plugin/patch architecture that enable a full native Android client without modifying upstream agent logic.
- **[`bxroot`](https://github.com/qiannianhuanxiang/bxroot) & its author [@qiannianhuanxiang](https://github.com/qiannianhuanxiang)** (MIT License): For engineering a fast, 16 KB page-aligned user-space ARM64 Linux compatibility runtime (`ulx` loader + `LD_PRELOAD` path translation) that avoids `proot` `ptrace` traps and delivers near-native command and file I/O throughput on unrooted Android devices.
- **[DSH Sugar](https://github.com/xiaoxiao44443/DSH-Sugar) & its author [@xiaoxiao44443](https://github.com/xiaoxiao44443)** (MIT License): For the `profile-resolution` boot optimization concept and the Android 14+ background virtual display reference architecture.
- **Open-Source Ecosystem**: Thank you to the [Ubuntu](https://ubuntu.com/), [Node.js](https://nodejs.org/), [pnpm](https://pnpm.io/), [Agent Client Protocol (ACP)](https://agentclientprotocol.com/), [Rust](https://www.rust-lang.org/), and Android Jetpack Compose communities.

> Notice: DSHN is an independent, unofficial open-source community client (MIT License) and is not affiliated with, sponsored by, or endorsed by DeepSeek AI. All trademarks belong to their respective owners; see [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).

---

## Documentation & Notices

- [2026-12-02 vivo V2352A (Android 16) `0.4.0-rc.1` Performance Benchmark Report](docs/device-tests/2026-12-02-vivo-v2352a-android16/README.md)
- [2026-12-02 `0.4.0-rc.1` Audit Report & Follow-Up Checklist](docs/reviews/2026-12-02-rc-0.4.0-rc.1.md)
- [Rust Core & Virtual Display Architecture](docs/architecture/rust-perf-and-virtual-display.md)
- [11-Module Architecture & Branch Conventions](docs/architecture/modularization.md)
- [Project Living Document](PROJECT.md) · [Changelog](CHANGELOG.md) · [Third-Party Notices & GPL Written Offer](THIRD_PARTY_NOTICES.md) · [AI Collaboration Rules](AGENTS.md)
