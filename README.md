# DSHN — DeepSeek Harness Native for Android

English | [中文说明](README.zh.md)

DSHN wraps [`@deepseek-ai/dsh`](https://github.com/deepseek-ai/dsh) in a native Android Material 3 application powered by a Rust native performance core, [`bxroot`](https://github.com/qiannianhuanxiang/bxroot) (`arm64-v8a`), Node.js `24.22.3`, `pnpm 10.34.9`, and a bundled Ubuntu `24.04.5` (ACP Slim) user-space runtime running **DSH `0.2.3-alpha.3`** — keeping all functional integrations strictly outside upstream DSH source (ACP, insert-only `--patch`, and Streamable HTTP / UDS MCP, with only one optional idempotent MIT `profile-resolution` boot fast-path) while delivering native chat UX with multimodal vision, **voice ASR / auto-TTS**, plugin management (including **Git plugin import**), live context & prompt cache-hit inspection, a Rust native POSIX PTY terminal, and an opt-in Device Bridge MCP server with selectable-resolution Android 14+–17 background virtual displays.

---

## Dual-Channel Co-installation (RC & Alpha Tracks)

DSHN maintains two isolated release tracks with **distinct package IDs, independent RSA-4096 signing keys, separate OAuth callback schemes, and isolated data directories**, so both apps install and run side-by-side on the same phone with zero collision:

| Dimension | **RC Stable Track** | **Alpha Preview Track (this branch)** |
|---|---|---|
| **Git Branch** | `feat/rust-perf-engine` | `preview/dsh-0.2.3-alpha.3` |
| **App Name / `applicationId`** | `DSHN` · `dev.dshn.app` | `DSHN Alpha` · `dev.dshn.app.alpha` |
| **Version / `versionCode`** | `0.4.0-rc.1` / `40001` (`0.4.x` series) | `0.5.0-alpha.1` / `50001` (`0.5.x` series) |
| **Bundled DSH Version** | **`0.2.2-rc.5`** (pure stable base) | **`0.2.3-alpha.3`** (upstream preview) |
| **Bundled Toolchain** | Ubuntu `24.04.5` + Node `24.22.3` + `pnpm 10.34.9` | Ubuntu `24.04.5` + Node `24.22.3` + `pnpm 10.34.9` |
| **OAuth Scheme / Icon** | `dshn://deepseek-account` · Blue icon | `dshn-alpha://deepseek-account` · Violet icon |
| **Release Signing Config** | `rcRelease` (`DSHN_RC_*`) | `alphaRelease` (`DSHN_ALPHA_*`) |
| **Feature Scope** | Full O1–O5 perf suite, redesigned Chat UI, native ACP vision, model tester & loopback handshake; **no** 0.2.3 voice (`RECORD_AUDIO` absent) or Git plugin importer | Everything in RC plus **DSH 0.2.3 voice ASR/TTS** and **Git plugin importer** |

---

## Performance Engine: Rust Core + O1–O5 Optimizations

**`perf`** stands for **Performance** (not the Linux `perf` profiler). On `v0.5.0-alpha.1`, DSHN combines an AArch64 Rust core with five targeted mobile optimizations (O1–O5):

1. **Rust Native Core (`libdshn_core.so`, 16 KB page-aligned, 2.18 MB)**: Moves four heavy hot paths out of JVM/Node — zero-copy APK slice `.tar.gz`/`.tar.zst` extraction with hardware SHA-256 & full-ancestor symlink escape checks (`extractor.rs`), `rustls` + `ring` cold-start Fast-Chat (`fast_chat.rs`), zero-copy RGBA→JPEG virtual display encoding with FNV-1a dirty-frame skipping (`frame.rs`), and **O2 native POSIX PTY (`pty.rs`)**.
2. **O1–O5 Mobile Tuning**:
   - **O1 Streamable HTTP Device Bridge MCP**: Connects directly to a loopback (`127.0.0.1`) ephemeral port guarded by a 256-bit constant-time token, eliminating a resident relay subprocess per session (static musl `dshn-mcp-relay` remains as UDS fallback).
   - **O2 Rust Native POSIX PTY**: Spawns `/bin/bash -il` directly on `/dev/ptmx` without a secondary Node 24 `dshn-pty-runner.mjs` wrapper — measured on device at **5.43 MB VmRSS and 1 thread** (~29 MB & 8 threads saved).
   - **O3 Virtualized & Frame-Coalesced Terminal Viewport**: Isolates input recomposition and virtualizes scrollback lines in `LazyColumn` — 3,000-line burst completes in **30 ms (100,000 lines/s)** with **2.50% janky frames, 0 missed Vsync, and 15 ms P95 frame time**.
   - **O4 Parallel Cold Start, Lazy DI & Asset Fast-Path**: Measured on `vivo V2352A` (Android 16) at **76.3 ms** hot start, **266.0 ms** cold start, and **~1.44 s** end-to-end cold launch to live ACP connection.
   - **O5 Virtualized Plugin List**: Migrates `PluginsScreen` to keyed `LazyColumn` rendering.
3. **R8 Release Shrinking**: Cuts DEX from 13 files (`54.71 MB`) down to **1 DEX (~`3 MB`, -94%)**, yielding a ~`131 MB` self-contained signed Release APK (~`6 MB` app core + `120 MB` bundled offline runtime assets).

> Full on-device benchmarks and 0.2.3 preview audit logs:
> - [2026-12-02 vivo V2352A (Android 16) Performance Benchmark Report](docs/device-tests/2026-12-02-vivo-v2352a-android16/README.md)
> - [2026-11-29 DSH 0.2.3 Preview Device Issue Log & Fixes](docs/device-tests/2026-11-29-dsh-0.2.3-preview-issues.md)
> - [2026-11-27 vivo V2618A (Android 17) Device Logs & Virtual Display Benchmarks](docs/device-tests/2026-11-27-vivo-v2618a-android17/)

---

## Hybrid Dual-Process Architecture

DSHN separates native Android workloads from the Ubuntu/Node runtime across **two isolated Android processes** (`:app` and `:runtime`) and **11 Gradle modules** (`:app` + 5 `:core:*` + 5 `:feature:*`):

```text
┌──────────────────── :app process (Native Android Bionic) ────────────────────┐
│  Jetpack Compose Material 3 UI (Chat / Context Inspector / Plugins / Shell)  │
│  ├─ libdshn_core.so (Rust JNI, Bionic, 16KB-aligned, 2.18 MB, zero-overhead) │
│  │    ├─ extractor.rs : zero-copy APK slice tar.gz/zst + hardware SHA-256    │
│  │    ├─ fast_chat.rs : rustls/ring SSE Fast-Chat (~0.25 s while booting)    │
│  │    ├─ frame.rs     : DirectByteBuffer → FNV-1a dirty-skip → Rust JPEG     │
│  │    └─ pty.rs       : native POSIX PTY (openpty/fork/TIOCSCTTY for bash)   │
│  ├─ DeviceBridgeHttpTransport (127.0.0.1 ephemeral port + 256-bit token, O1) │
│  ├─ DeviceBridgeMcpServer (private UDS: files/bridge/device-mcp.sock, 0600)  │
│  └─ VirtualDisplayController (opt-in Root su or Wireless ADB shell,v2,raw)   │
└──────────────────────────┬───────────────────────────┬───────────────────────┘
                           │ AIDL + HTTP/UDS           │ su / ADB shell,v2,raw
                           ▼                           ▼
┌───────── :runtime process (bxroot + Ubuntu 24.04 glibc) ────────┐ ┌─ app_process ─┐
│  specialUse ForegroundService — isolates crashes from UI        │ │ VirtualDisplay│
│  ├─ Native ARM64 execution (85%–100% bare-metal perf measured)  │ │ DisplayManager│
│  ├─ bxroot LD_PRELOAD path mapping (far lighter than proot)     │ │ ImageReader   │
│  ├─ Node 24.22.3 + pnpm 10.34.9 + DSH 0.2.3-alpha.3 (`acp`)     │ │ UiAutomation  │
│  ├─ dshn-session-bridge.mjs (--patch plugin, zero DSH edits):   │ │ InputManager  │
│  │    sessions, context/cache inspection, plugin manager, HITL  │ └───────────────┘
│  └─ /opt/dshn/dshn-mcp-relay (393 KB static musl, UDS fallback) │
└─────────────────────────────────────────────────────────────────┘
```

---

## Key Features

- **Redesigned Chat UI, Vision & Context Inspector**:
  - Top-bar status dot + single-line model & reasoning-effort picker (`ModelPickerMenu`), single-row composer, time-of-day greetings, and `AttachSheet` (gallery, camera via `FileProvider` without `CAMERA` permission, and workspace file upload) with native ACP vision (`imagePrompt=true`) and per-session attachment isolation.
  - Interactive composer context ring (`ContextInspectorMenu`) showing live context usage, token breakdown (`system` / `tools` / `messages`), prompt cache hit rate, expandable/copyable System Prompt sections, registered Tools, and discovered Skills.
  - Bounded cold-start Fast-Chat → ACP handoff (`FastChatHandoff`), multi-session history, archive & permanent delete, and `ask_user_question` dialogs.
- **Third-Party Model Tester & Loopback Handshake**:
  - Built-in `ModelCapabilityCatalog`, `ModelConfigTester`, and `COMPLETIONS_COMPAT_GATE` whitelist enforcement, plus seamless cleartext + `https→http` fallback + `NO_PROXY` support for local OpenAI-compatible servers (`localhost` / `127.0.0.1` / `::1`).
- **DSH Plugin Manager & Bundled `pnpm 10.34.9`**:
  - Ships pure-JS `pnpm 10.34.9` offline with auto-prepare retry on `missingPnpm`; toggle bundled official optional packages offline, install/remove npm or GitHub plugins, or import local `.tgz` / `.tar.gz` / `.zip` packages via SAF with Zip-Slip protection, 256 MB staging quota, and explicit pre-install confirmation dialogs.
- **Android 14+–17 Background Virtual Display**:
  - Privileged `VirtualDisplayAgent` via opt-in Root (`su`) or Wireless ADB (`shell,v2,raw:`) using `DisplayManager`, `UiAutomation`, `InputManager`, and Rust JPEG (`jpeg-encoder 0.6.1`) — bypassing OEM blocks on `overlay_display_devices`, with 5 persisted resolution presets, per-call confirmation, `audit.jsonl` logging, and 250 ms observe rate limiting.
- **Security & Sandbox Model**:
  - `bxroot` is a user-space compatibility layer, **not a security sandbox**. Only `/dev`, `/proc`, `/sys`, `files/bridge:/run/dshn-bridge` (`0700`), and an explicit optional workspace are bound (`/sdcard` and `files/security` are never bound).
  - All Device Bridge capabilities default **OFF**; `AdbArgvPolicy` and `RootCommandPolicy` enforce structured `argv` policies and hard-block both `dev.dshn.app/files/security` and `dev.dshn.app.alpha/files/security`.

See [docs/architecture/rust-perf-and-virtual-display.md](docs/architecture/rust-perf-and-virtual-display.md), [docs/architecture/modularization.md](docs/architecture/modularization.md), and [docs/device-tests/2026-12-02-vivo-v2352a-android16/README.md](docs/device-tests/2026-12-02-vivo-v2352a-android16/README.md) for deep-dive architecture and raw on-device benchmark data.

---

## Building, Signing & Testing

Requirements: JDK 21, Android SDK Platform 36 (`compileSdk 36`, `minSdk 30`, `arm64-v8a`). Prebuilt Rust `.so` binaries are checked in (compiler version, build script, and SHA-256 checksums are documented in [docs/architecture/rust-perf-and-virtual-display.md](docs/architecture/rust-perf-and-virtual-display.md)); rebuilding `rust/` requires Rust (`aarch64-linux-android` + `aarch64-unknown-linux-musl`) and Android NDK r27c.

```bash
# Run JVM unit tests and build keyless R8 devRelease
./gradlew testDebugUnitTest :app:assembleDevRelease

# Fast iteration without the bundled offline container assets (~6 MB APK)
./gradlew :app:assembleDevRelease -PdshnSkipBundledEnv=true

# Verify bundled offline asset manifest & SHA-256 checksums
node scripts/env/verify-env-assets.mjs
```

### Signed Release Build (`alphaRelease`)

Signing keystores and passwords are **never committed** to Git. Provide them via Gradle properties, environment variables, or gitignored `local.properties`:

```properties
DSHN_ALPHA_STORE_FILE=/path/to/dshn-alpha.jks
DSHN_ALPHA_STORE_PASSWORD=<store-password>
DSHN_ALPHA_KEY_ALIAS=dshn-alpha
DSHN_ALPHA_KEY_PASSWORD=<key-password>
```

Then run:

```bash
./gradlew :app:assembleRelease
# Output: app/build/outputs/apk/release/app-release.apk (dev.dshn.app.alpha, v0.5.0-alpha.1)
```

> Without `DSHN_ALPHA_*`, `devRelease` falls back to the local debug keystore so CI and keyless contributors can still build and test. The RC branch (`feat/rust-perf-engine`) uses independent `DSHN_RC_*` credentials.

---

## Acknowledgements

DSHN would not be possible without the outstanding upstream projects and authors below:

- **Upstream [`@deepseek-ai/dsh`](https://github.com/deepseek-ai/dsh) & the DeepSeek AI team**: For building DeepSeek Harness, its clean ACP interface, and extensible plugin/patch architecture that enable a full native Android client without modifying upstream agent logic.
- **[`bxroot`](https://github.com/qiannianhuanxiang/bxroot) & its author [@qiannianhuanxiang](https://github.com/qiannianhuanxiang)** (MIT License): For engineering a fast, 16 KB page-aligned user-space ARM64 Linux compatibility runtime (`ulx` loader + `LD_PRELOAD` path translation) that avoids `proot` `ptrace` traps and delivers near-native command and file I/O throughput on unrooted Android devices.
- **[DSH Sugar](https://github.com/xiaoxiao44443/DSH-Sugar) & its author [@xiaoxiao44443](https://github.com/xiaoxiao44443)** (MIT License): For the `profile-resolution` boot optimization concept and the Android 14+ background virtual display reference architecture.
- **Open-Source Ecosystem**: Thank you to the [Ubuntu](https://ubuntu.com/), [Node.js](https://nodejs.org/), [pnpm](https://pnpm.io/), [Agent Client Protocol (ACP)](https://agentclientprotocol.com/), [Rust](https://www.rust-lang.org/), and Android Jetpack Compose communities.

> Notice: DSHN is an independent, unofficial open-source community client (MIT License) and is not affiliated with, sponsored by, or endorsed by DeepSeek AI. See [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md) for vendored binaries and GPL written-offer notices, and [CHANGELOG.md](CHANGELOG.md) for full release notes.
