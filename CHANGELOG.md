# Changelog

## 0.4.0-rc.3 (2026-12-07, feat/rust-perf-engine · DSH 0.2.2-rc.5)

### Added — Context Inspector `tok/s` Speed Telemetry & Stitch Secondary UI Redesign
- **Generation Speed (`tok/s`) & TTFT in Context Inspector (`ContextInspectorMenu` + `GenerationSpeedTracker`)**:
  - Added per-session streaming speed tracking (`GenerationSpeedTracker`) reconciled against server-reported `outputTokens`, pausing the active generation clock during `tool_call` windows so long tool executions never dilute model `tok/s`.
  - Added a clean **`生成速度 xx.x tok/s`** telemetry row (with first-token latency `首字 x.xs` and session average when multiple turns exist) directly inside the Context Details summary card, leaving the main Chat screen untouched.
- **Secondary Screens Redesign via Google Stitch Design System (`.stitch/DESIGN.md`)**:
  - Extracted DSHN's native light/dark design language (`DSHN Native Mobile Design System`) into Stitch, generated mobile layouts for all key secondary screens, and translated them into Jetpack Compose while keeping the main Chat screen unchanged:
    - Upgraded shared secondary UI primitives (`core/ui`: `DshnIconWell`, `DshnHeroCard`, `DshnSegmentedControl`, `SecondaryScaffold`, `SettingsGroup`, `SettingsRow`, `SwitchRow`, `BundledEnvProgressCard`, `CheckRow`, `PermissionTierCards`, `AcpApprovalPolicyCards`).
    - Redesigned `SettingsHomeScreen`, `PluginsScreen` (bundled `pnpm` ready badge, 2-column install/import card, category segmented filter bar, tonal bundle rows), `ModelSettingsScreen`, `ThirdPartyProvidersSection`, `EnvironmentSettingsScreen` (runtime hero card + 2-column quick controls + bundled `pnpm` health row), `PermissionSettingsScreen`, `BackgroundSettingsScreen`, `DiagnosticsScreen` (framed obsidian console card), `AboutScreen` (with in-app upstream / `bxroot` / `DSH Sugar` acknowledgements), `TerminalScreen` (full-width segmented Ubuntu/Root mode switcher + framed obsidian viewport + ergonomic input dock), `DeviceBridgeScreen` / `DeviceLabScreen` (master control hero card + virtual display standby preview + pill segmented resolution presets), and `SetupScreen` (6-segment top progress bar + step counter pill + sticky bottom action dock).

### Fixed — Bundled Offline `pnpm 10.34.9`, Local Plugin Import & Bridge Self-Healing (R1)
- **Bundled Offline `pnpm 10.34.9` Auto-Staging (`EnvManager`, `EnvironmentCoordinator`, `RuntimeSessionCoordinator`)**:
  - Added `isBundledPnpmReady()` and `ensureBundledPnpmInstalled()` to extract APK-bundled `env/pnpm-10.34.9.tgz.bin` offline into `/opt/node24/lib/node_modules/pnpm`, wire `pnpm`/`pnpx` symlinks, and enforce `0755` executable bits.
  - `ensureRuntimeAssets()` now automatically restores bundled `pnpm` offline if missing on devices upgraded from older environments; `installPluginWithAutoPnpmChain()` and `installPnpm()` prioritize offline APK restoration before falling back to network `npm install -g pnpm@10.34.9`.
- **Local Plugin Import & Bridge Hardening (`LocalPluginImporter`, `dshn-session-bridge.mjs`, `PluginsScreen`)**:
  - Changed `OpenDocument` MIME filter to `*/*` so OEM file pickers (e.g. OriginOS) never gray out `.tgz` / `.tar.gz` archives.
  - Added streaming `.tgz`/`.tar.gz`/`.zip` `package.json` pre-validation (`name` + `dsh.bundle`) with clear diagnostics before invoking `pnpm`, fixed `.zip` intermediate directory `0755` permissions & executable script bits, and protected actively installed local plugins in `root/.dsh/profiles/acp/package.json` during quota eviction and staging cleanup.
  - Updated `dshn-session-bridge.mjs` to report `pnpmVersion` in `plugins.list`, automatically retry once with `approvedBuilds` when pnpm v10 pauses on build-script approvals after user confirmation, and surface detailed Chinese/English errors.
- **Bridge SHA-256 Content Self-Healing (Review Item R1)**:
  - Restored SHA-256 verification of `/opt/dshn` bridge scripts and `dshn-mcp-relay` in `EnvManager.ensureRuntimeAssets()` fast-path (`EnvManifest.stagedAssetSha256`) so same-length tampering inside the container is detected and overwritten from APK assets on startup.

## 0.4.0-rc.2 (2026-12-05, feat/rust-perf-engine · DSH 0.2.2-rc.5)

### Fixed — Image attachments
- **Album/camera attachments failed 100% with "图片加载失败：无法打开图片"**: the header pass used `inJustDecodeBounds = true`, where `BitmapFactory.decodeStream` always returns `null`, and that `null` was treated as "cannot open". The header is now judged only by `outWidth`/`outHeight` (`ImageAttachmentProcessor.readHeader`).
- **EXIF orientation**: portrait camera/album photos (JPEG/HEIF Orientation 2–8) were re-encoded unrotated and reached the model sideways; rotation/mirroring is now applied in the same pass as the downscale.
- **Single provider read**: each picked image is copied once into `cache/attach-tmp` (256 MB cap, stale files swept), so cloud-backed or one-shot providers are not re-read three times and HEIF EXIF parsing stays seekable.
- **Transparency**: PNG/WebP/GIF with alpha stay PNG when they fit; anything forced to JPEG is flattened onto white instead of turning transparent areas black. Format detection uses the decoded MIME type, not the file name.
- **Size cap is now a real cap**: when JPEG quality 52 is still above 3.5 MB the image is shrunk by 25 % and retried instead of being sent oversized.
- **Readable errors**: load failures carry zh/en reasons (missing file, no permission, unsupported format with MIME, out of memory, file too large); several failures in one pick are summarised in one banner, and coroutine cancellation no longer shows a bogus failure.
- **Retry / Regenerate dropped the images**: `retryLastPrompt` now resends the pictures still shown on the retried bubble instead of only "请分析这张图片".
- **Text-only model**: the album/camera entries now check `promptCapabilities.image` first and explain why images cannot be sent; DSH's English admission errors (`inline image prompts were not advertised…`, `model "…" does not declare image input`) are translated into actionable hints.
- **Thumbnails**: composer and chat-history thumbnails are decoded off the main thread at display size (LRU cached) instead of full-size on every recomposition.
- **Pending strip**: picker batches are serialized and folded into the latest list (never above 4), only the images actually sent are cleared, sending waits for attachments still decoding, and switching chats discards in-flight loads.
- Known gap: reopening a chat still shows `[Image: image/jpeg]` placeholders for earlier images (DSH stores them as attachments; fetching them needs a new bridge RPC).

## 0.4.0-rc.1 (2026-12-01, feat/rust-perf-engine · DSH 0.2.2-rc.5)

### Changed — Channel Isolation, Signing & Version Re-numbering
- **Side-by-side Co-installation & Independent Signing**:
  - RC track (`DSHN`, `dev.dshn.app`, `dshn://deepseek-account`) now uses its own dedicated `rcRelease` signing config (`DSHN_RC_*`, completely independent from `DSHN Alpha`'s `dev.dshn.app.alpha` / `dshn-alpha://` / `DSHN_ALPHA_*` signing key) so both apps install and run side-by-side with zero package, OAuth callback, FileProvider, or UDS/HTTP port collision.
  - Hardened `RootCommandPolicy` to protect both `dev.dshn.app/files/security` and `dev.dshn.app.alpha/files/security`, and removed hardcoded `dev.dshn.app` package strings in `SetupSharedComponents` and `DeviceLabCards`.
- **Re-numbered Version**: `versionName = 0.4.0-rc.1`, `versionCode = 40001` (`0.4.x` RC track, cleanly separated from `0.5.x` Alpha track `500xx`).

### Added & Optimized (Pure DSH 0.2.2-rc.5, excluding 0.2.3-alpha voice & Git plugin importer)
- **Bundled `pnpm 10.34.9` & Env Safety**: bundled pure-JS `pnpm 10.34.9` (`0.3.2-u24.04.5-n24.22.3-dsh0.2.2-rc.5-pnpm10.34.9-acp-glibc`), auto-prepare-and-retry on `missingPnpm`, `needsBundledEnvUpgrade` overwrite-upgrade protection, `filterBridgePatchEntries`, reproducible `scripts/env/`, ACP close deadlock & detailed RPC error fixes, and process-tree cleanup on stop.
- **Third-Party Model Tester & Loopback Handshake**: `ModelCapabilityCatalog`, `ModelConfigTester`, `ModelConfigTestDialog`, `COMPLETIONS_COMPAT_GATE` whitelist fix (no invalid `supportsStrictTools`), and seamless local loopback (`127.0.0.1` / `localhost` / `::1`) cleartext + `https->http` fallback + `NO_PROXY`.
- **Chat Redesign & Native Vision**: top-bar model/effort picker, single-row composer, gallery/camera/file `AttachSheet` with session attachment isolation, time-of-day greetings, and native ACP multimodal image prompts.
- **O1–O5 Performance & Terminal Reliability**: Streamable HTTP Device Bridge MCP (eliminating resident relay subprocess), Rust native POSIX PTY (`pty.rs`), ordered PTY/root-shell writer & Android 16 live-key deduplication (`RawKeyInputReducer`), row-virtualized & frame-coalesced terminal viewport, parallel cold-start + lazy DI + `apkFingerprint` asset fast-path, and row-virtualized `PluginsScreen`.

## 0.4.0-perf (2026-11-27, feat/rust-perf-engine)

### Added — DSH Plugins Management, Interactive Context Inspector & Cleaner Model Picker
- **DSH Plugin Management (`PluginsScreen`, Drawer + Settings → Agent → Plugins)**:
  - Restored native plugin management backed by DSH `0.2.2-rc.5`'s `ctx.get("pluginManager")` service over `dshn-session-bridge.mjs` (`plugins.list`, `plugins.setEnabled`, `plugins.install`, `plugins.remove`, `plugins.installPnpm`).
  - Supports toggling all shipped official optional bundles offline, installing/removing external npm or GitHub bundles (`dsh plugin --profile acp add <spec>`), **importing local plugin packages** (`.tgz` / `.tar.gz` / `.zip` via Android SAF into `/root/.dsh/local-plugins/` with Zip-Slip protection & single-folder ZIP unwrapping, or container absolute paths), one-tap container `pnpm` bootstrap when absent, and a restart-runtime banner when ACP HMR is disabled.
- **Bounded Cold-Start Fast-Chat → ACP Context Handoff (`FastChatHandoff` + `SurfaceHistoryFold`)**:
  - Strictly scoped to the initial cold-start `STARTING` window before any ACP session attaches (`RuntimeSessionCoordinator.shouldUseFastChatFallback`, never hijacking session switches, restarts, stops, or bundled env installation).
  - Once healthy, `startRuntimeAndAttach` now tries resuming the previously selected session first (falling back to a new chat only if resume fails) and carries cold-start turns via a session-authenticated envelope (`[DSHN_FAST_CHAT_HANDOFF_V1 session=<sid> tag=<sha256_16hex>]`, bounded to 16 turns / 6,000 chars per turn / 24,000 chars total with explicit UI truncation notice), unpacked back into distinct turns on history reload only when the session binding verifies.
- **Security & Reliability Hardening (Review Checklist A1–A5, B1–B8, C1–C6)**:
  - **Plugin install confirmation & staging cap**: All plugin install flows (npm/GitHub/path spec, official on-demand bundle, and SAF local archive import) now require an explicit `ConfirmDialog` showing the parsed package name, source, and full-container script execution warning; `/root/.dsh/local-plugins/` enforces a 256 MB total staging quota with oldest-first eviction, deletes failed staging artifacts immediately, and provides a one-tap staging cleanup action.
  - **Virtual display audit & rate limiting**: All mutating `device_virtual_display_action` branches (`launch`, `tap`, `swipe`, `input`, `key`) and `device_virtual_display_open` now record `allowed_once` entries in `AuditLogger`; virtual display `observe` / `device_screenshot` / `device_screen_tree` enforce a 250 ms per-display rate limit; Root and ADB agent launches share `VirtualDisplayController.validateAgentPaths`; fallback Android Bitmap frame dedup in `VirtualDisplayAgent` now tracks timestamp and 64-bit FNV-1a hash separately (fixing dedup failure above 64 KB).
  - **Tar extractor ancestor symlink protection**: Both Rust (`extractor.rs`) and Kotlin (`TarGzExtractor.kt`) now walk every ancestor directory from `destDir` downward and reject writing through any symlink ancestor; Rust `normalize_relative_path` now treats `\` as a separator for parity with Kotlin.
  - **Context inspector race guard & `devRelease` build naming**: Invalidated in-flight `inspectActiveContext()` requests on session switch/close/create and verified active `sessionId` before applying responses; renamed `stagingRelease` to `devRelease` (`versionNameSuffix = "-dev"`) with explicit debug-keystore signing warnings.
- **Fixed Live Session Switching Errors & Added Chat Archive / Permanent Delete**:
  - Fixed `切换对话失败：null` when switching back to an already-live session: `RuntimeSupervisor` now tracks live ACP sessions and their per-session `configOptions` to re-attach instantaneously without tripping DSH ACP's `session is already active` rejection, and `RuntimeService` marshals all non-Binder exceptions into `IllegalStateException` so AIDL always preserves real error details; also filtered non-resumable `subagent` sessions from the top-level drawer and added read-only fallback on `cwd` mismatch.
  - Added conversation **Archive / Unarchive** (persisted in `SettingsStore.archivedSessionIds`, automatically closing live background agents and exposing compact `对话` / `已归档` filter chips in `SessionDrawer`) and **Permanent Delete** (closes live ACP handle first, removes the session directory and projection cache via `dshn-session-bridge.mjs` `sessions.delete` with strict subpath guards, and requires destructive `ConfirmDialog` confirmation).
- **CI Coverage Expansion (`.github/workflows/ci.yml`)**:
  - Extended GitHub Actions CI to run on both `main` and `feat/rust-perf-engine`, adding `dshn-dns-preload.cjs` syntax check, Rust unit tests (`cargo test -p dshn-core --lib --no-default-features`), `dshn-mcp-relay` compile check, and R8 `:app:assembleDevRelease -PdshnSkipBundledEnv=true` verification.
- **Selectable Virtual Display Resolutions (`VirtualDisplayResolutionPreset`)**:
  - Added 5 persisted presets (`540×960` Fast, `720×1280` Balanced, `900×1600` Sharp, `1080×1920` FHD, `1280×720` Landscape) in `SettingsStore`, `DeviceBridgeScreen`, `VirtualDisplayController`, `VirtualDisplayAgent`, and `DeviceBridgeMcpServer` (live-switches resolution cleanly when already running).
- **Fixed Output Truncation & Streaming Performance**:
  - Eliminated end-of-turn chunk truncation race between `AcpClient.updates` and `session/prompt` completion via ordered inline `onSessionUpdate` dispatch on the ACP stdout reader thread + unbounded FIFO `Channel.UNLIMITED` in `RuntimeController` (eliminating `MutableSharedFlow.tryEmit` buffer overflow drops).
  - Routed large `onSessionUpdate` payloads through `LargePayloadXfer` and removed redundant raw `tool_call_update.content` duplication over Binder to prevent silent `TransactionTooLargeException` drops; raised tool output preview limit from `2,400` to `16,000` chars with explicit truncation indicator.
  - Eliminated O(N²) `String.substring(i)` allocations in `MarkdownText.appendInline()` (now O(N) zero-copy via `Regex.matchAt`) and memoized per-block `inlineMarkdown` spans to prevent UI stalls during streaming.
- **Interactive Context Inspector Popup (`ContextInspectorMenu`, Chat Composer)**:
  - Tapping the composer's circular context percentage indicator opens a compact popup (matching `ModelPickerMenu`) showing live context window usage, token breakdown (`systemTokens` / `toolsTokens` / `messageTokens`), **prompt cache hit rate** (`cacheReadTokens / (uncachedInputTokens + cacheReadTokens + cacheWriteTokens)`, plus last-turn hit rate), expandable **System Prompt** sections & dynamic runtime contexts (with one-tap copy), registered **Tools** (built-in & MCP badges), and discovered **Skills**.
- **Cleaner Model Picker (`ModelPickerMenu`)**:
  - Removed verbose multi-line English model descriptions under model titles in `ModelList` for a cleaner single-line model selection menu.

### Added — Rust Native Core (`rust/dshn-core` & `rust/dshn-mcp-relay`)
- **Native Rust JNI Engine (`libdshn_core.so`, 16 KB page-aligned AArch64)**:
  - Single-pass streaming `.tar.gz` (`flate2`) and `.tar.zst` (`ruzstd`) archive extractor with SHA-256 verification, full-ancestor symlink escape checks, parent-directory deduplication cache, and direct POSIX `chmod`/`symlink`, reading uncompressed APK `.bin` slices zero-copy directly from `base.apk`.
  - Native Rust TLS + zero-copy SSE **Cold-Start Fast-Chat** client (`DshnNativeCore.runFastChatStream` via `ureq` + `rustls` + `ring` ARMv8 crypto), enabling fast direct-API chat during the initial container cold-start window.
  - Zero-copy RGBA `DirectByteBuffer` -> FNV-1a dirty-frame skip -> Rust JPEG encoder (`jpeg-encoder 0.6.1`, `DshnNativeCore.encodeVirtualFrame`) for Android 14+ Virtual Display preview & screenshots.
- **Static Rust MCP UDS Relay (`libdshn_mcp_relay.so`, `aarch64-unknown-linux-musl`, 390 KB)**:
  - Replaces spawning a full Node 24 V8 process (`/opt/node24/bin/node dshn-mcp-relay.mjs`) per ACP session inside `bxroot`.
- **Release & DevRelease R8 Build Types**:
  - Enabled `isMinifyEnabled = true`, `isShrinkResources = true`, `proguard-rules.pro`, `androidx.profileinstaller:1.4.1`, parallel/cached Gradle (`-Xmx4g`), `devRelease` (debug-signed R8 dev build), and `-PdshnSkipBundledEnv=true` fast-iteration switch.
- **Android 14+ Background Virtual Display (`VirtualDisplayAgent` + `VirtualDisplayController`)**:
  - Added privileged `app_process` virtual display helper (MIT-adapted from DSH Sugar) using `DisplayManager.createVirtualDisplay` (`SUPPORTS_TOUCH | TRUSTED | OWN_DISPLAY_GROUP | OWN_FOCUS`), `ImageReader`, `UiAutomation` (`FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES`), and direct Android 14+ `InputManager.injectInputEvent` — bypassing OEM blocks on `overlay_display_devices`.
  - Connects via either user-authorized Root (`su`) or Wireless ADB (`shell,v2,raw:` stream), and delegates RGBA `DirectByteBuffer` -> JPEG + dirty-frame hashing straight to Rust `libdshn_core.so`.
  - Added `device_virtual_display_open` / `device_virtual_display_action` MCP tools (plus automatic `display_id` routing in `device_screenshot`/`device_screen_tree`/`device_tap`/`device_swipe`/`device_input`) and an interactive live virtual-screen preview card in `DeviceBridgeScreen`.

### Changed — Cold-Start, Session & Streaming Performance
- Adapted MIT-licensed **DSH Sugar** `profile-resolution` fast-path patch into `EnvManager.applyDshProfileResolutionOptimization()` (eliminates ~46% redundant `lstat`/`realpathSync` during DSH boot; unit tested).
- Enabled Node 24 persistent V8 compile cache (`NODE_COMPILE_CACHE=/root/.cache/dshn-v8`) in `ContainerLauncher` with automatic zero-byte `pwritev` self-heal guard.
- Made Device Bridge MCP attachment on-demand (`RuntimeSupervisor`: skip mounting relay when `bridgeEnabled == false`).
- Moved `AppContainer` / `EnvironmentCoordinator` / `ContainerLauncher` / `EnvManager` disk & socket initialization off the UI main thread; eliminated redundant `fsync` when runtime assets are unchanged.
- Replaced `250 ms` polling in `waitForHealthyRuntime()` with zero-latency `StateFlow.first`, stepped `waitForBridgePing()` backoff (`30 -> 200 ms`), parallelized `refreshSessions()`, and added `40 ms` coalesced streaming token updates (0 ms TTFT penalty).
- Replaced reflection-based `android.system.Os` calls in `TarGzExtractor` with direct Android SDK calls + parent-directory deduplication cache.

### Fixed — Live Device Verification Fixes (vivo V2352A / Android 16)
- **Static Rust MCP Relay UDS Path**: Static `musl` binary `dshn-mcp-relay` now connects directly to `DSHN_DEVICE_MCP_HOST_SOCK` (`/data/data/dev.dshn.app/files/bridge/device-mcp.sock`) first, bypassing `bxroot`'s `LD_PRELOAD` path translation (fixes `os error 2` on `/run/dshn-bridge/device-mcp.sock`).
- **Virtual Display Preview Polling Mutex Starvation**: Replaced fire-and-forget 450 ms frame polling in `DeviceBridgeScreen` with suspending non-blocking `VirtualDisplayController.observeIfIdle` (`tryLock` + `wait_frame_ms = 0`), preventing background preview polling from starving `launchApp` / `tap` / `sendKey` / `close` operations on `opMutex`. Added automatic `127.0.0.1:5555` loopback fallback and actionable Chinese error prompts when Wireless ADB has not been connected yet.
- **DSH `0.2.2-rc.5` Credentials Schema Migration**: Added idempotent `EnvManager.migrateLegacyCredentialsYaml` supporting pre-release flat YAML, YAML document markers (`---`), nested `version:` fields, flow mappings, and missing `version: 1` headers with `0600` permissions.

## Unreleased (aistudio-refactor, 2026-11-24)

### Changed — Architecture
- Modularized DSHN into 11 Gradle modules (`:app`, 5 `:core:*` modules, 5 `:feature:*` modules) with explicit constructor-injection `AppContainer`, type-safe `navigation-compose` routes, and lazy `:app` process initialization (keeping `:runtime` isolated).

### Changed — Chat composer
- Model and reasoning effort are now one chip ("<model> · <effort>") that opens a compact dropdown instead of two bottom sheets: models and the current model's efforts side by side on screens ≥ 600×480 dp, or two levels (model → effort, with a back row) on phones. Picking another model switches immediately and then shows that model's efforts, since DSH only advertises efforts for the current model and resets the effort on a model switch. Known effort ids (off / low / high / max / default) get Chinese names and descriptions. Other config options use the same single-level dropdown. `RuntimeSessionCoordinator.setConfigOption` gained an `onResult` callback (new option list, or `null` when nothing was applied).

### Fixed — Post-modularization review fixes
- Re-evaluate `AppContainer.resolveInitialSetupRequired()` on every `MainActivity.onCreate` so finishing the setup wizard and reopening the app within the same cached process lands on Chat instead of looping back to Setup.
- Stop container PTY and host `uid=0` Root shell in `TerminalViewModel.onCleared()` when `MainActivity` finishes.
- Evaluate live `onboardingCompleted` at bundled-environment install completion in `EnvironmentCoordinator` so finishing setup while extraction is still running automatically starts the runtime once extraction succeeds.
- Use idempotent `popBackStack<SetupRoute>(inclusive = true)` when dismissing a re-opened Setup wizard to prevent double-tap back-stack over-popping.
- Guard `upgradeDshToVersion`, `createEnvSnapshot`, `restoreEnvSnapshot`, and `runSelfTest` with `isInstallBusy()` (plus duplicate-run guard in `runSelfTest`).
- Restored security-invariant KDoc comments in `RootCommandPolicy`, `TarGzExtractor`, and `SettingsStore`.

## 0.3.2 (2026-11-20)

### Added
- **Bundled runtime environment**: Ubuntu 24.04.5, Node.js 24.22.3 and DSH 0.2.2-rc.5 ship inside the APK (`assets/env/`) and are unpacked on first launch by `TarGzExtractor` / `EnvManager.installBundledEnvironment`, with progress shown in the setup wizard, chat and Settings › Runtime (install, retry, repair/reinstall). No computer is needed for first-time setup any more.

### Fixed — interaction logic (multi-agent review, verified fixes)
- Streaming, approvals and questions are tracked per chat: switching chats mid-reply no longer leaves sending stuck, background approvals are queued and announced, and a chat re-opened mid-reply reloads the full persisted turn when it finishes.
- Session operations (start, restart, stop, new, switch, reattach, close) are serialized; closing a chat blocks sending until it finishes, and a prompt is never dispatched into a chat that was closed or switched meanwhile.
- The bundled-environment installer is single-flight; restart, terminal and sending are blocked with an explanation while it runs.
- Setup wizard: progress survives process death, Back on a re-opened wizard returns to the app, changing the execution tier while running still asks for a restart.
- "Regenerate" replaces the previous answer instead of appending a second one; failed turns offer a retry banner; send explains why it is unavailable (loading, starting, stopping, installing).
- Session list: stale refreshes are dropped, "live" dots clear when the runtime stops, non-fatal read warnings are shown under the session.
- Snapshot restore treats a DEGRADED runtime as running.
- Empty-chat 2×2 suggestion cards now enforce uniform height (`IntrinsicSize.Max` + `fillMaxHeight` + `minLines = 2` subtitle) so cards stay aligned when subtitles wrap; composer config chips gain spacing before the send button and tighter chip padding so model & effort chips fit cleanly without clipping.
- Host Root terminal (`HostRootShellSession` + `TerminalScreen`): normalize bare LF (`\n`) pipe output to CRLF (`\r\n`) to eliminate staircase indentation, echo submitted commands (`# <cmd>`), and default Host Root mode to line-input mode (keeping live key mode default for Ubuntu PTY).

## 0.3.0 (2026-11-19)

### Changed — UI & interaction redesign
- **Chat-first navigation**: the five-tab bottom bar is replaced by a chat home screen with a left drawer (new chat, new chat in a folder, search, sessions grouped by day with per-row menu, shortcuts to Terminal / Device bridge / Settings and a runtime status line). Secondary screens use a back stack with animated transitions and system-back support; per-screen state is preserved.
- **First-run setup wizard** (`SetupScreen`): welcome → runtime environment check (with step-by-step rootfs preparation guide) → DeepSeek API key → execution tier → background permissions → summary. Existing configured installs skip it automatically; it can be re-run from Settings.
- **Chat screen**: status-aware top bar (runtime state, model), contextual banners (missing key, environment not ready, starting, stopped, error with log shortcut, degraded, read-only, interrupted turn), empty-state suggestion cards, Markdown rendering (code blocks with copy, lists, tables, quotes, links), collapsible thinking block, compact tool-call rows with status, copy / edit-and-resend / regenerate actions, auto-follow scrolling with a jump-to-bottom button, rounded composer with model and reasoning chips (bottom sheet picker), context-usage ring and slash-command suggestions. "New chat" reuses the current chat while it is still empty.
- **Settings** reorganized into grouped pages: Model & API key, Permissions & workspace (default folder for new chats), Background, Runtime environment (component checks, start/restart/stop, self-test, DSH update with confirmation, snapshots with restore confirmation), Logs & diagnostics, About.
- **Device bridge & Root** consolidated into one page with a master switch, dependent capability switches, confirmation before disabling per-call confirmation or enabling custom Root commands, accessibility / wireless ADB / Root authorization sections and a recent-activity list; the old Lab remains as an advanced "调试台".
- All new UI copy is bilingual through `tr(zh, en)` / `t(zh, en)`; refreshed DeepSeek-blue light and dark palettes and typography.
- **App icon**: new adaptive launcher icon (chat bubble with terminal prompt and spark) including a monochrome layer for themed icons, plus a matching in-app brand mark and splash background.

### Removed
- `SessionsScreen` (merged into the chat drawer).

## 0.2.0 (2026-11-19)

### Added
- **Opt-In Android Root Authorization (`su`) Subsystem**:
  - `RootAuthManager` (`dev.dshn.app.bridge`): detects standard Android `su` binaries across Magisk / KernelSU / SukiSU / APatch / custom paths, handles explicit user-consented authorization (`su -c id && getenforce`), tracks SELinux status & configurable session TTL (15m / 30m / 1h / manual revoke), and supports immediate revocation.
  - `RootCommandPolicy` (`dev.dshn.app.security`): dual-mode structured `argv` policy (`ALLOWLIST_ONLY` default + opt-in `CUSTOM_WITH_CONFIRM` with mandatory per-call confirmation), universal hard-blocks for catastrophic partition/root-fs commands, and strict secret isolation forbidding access to `dev.dshn.app/files/security/` (`secrets.enc`, `adb_identity.enc`, `audit.jsonl`) in all modes.
  - `DeviceBridgeMcpServer` (`0.2.0`): added fixed-catalog MCP tools `device_root_status` and `device_root_exec` (default OFF, 6-gate authorization + high-visibility red `ROOT (uid=0)` confirmation dialog + `audit.jsonl` logging).
  - `HostRootShellSession` & `TerminalScreen`: optional `Host Root (su)` shell mode alongside isolated Ubuntu Container PTY, gated behind active Root authorization and tagged with a red `HOST ROOT` pill.
  - `SettingsScreen` & `DeviceLabScreen`: full Root Authorization management card, policy/TTL selectors, one-click Root Phantom Process Killer fix (`device_config put activity_manager max_phantom_processes 2147483647`), and interactive Root policy trial bench.
- **DSH `0.2.2-rc.5` Adaptation**:
  - Updated target DSH baseline to `@deepseek-ai/dsh@0.2.2-rc.5` (Node `>= 24.9.0` engine check, default model `deepseek-flash`).
  - Added transactional in-app DSH upgrade flow (`EnvManager.upgradeDshToVersion`) with automatic pre-upgrade `~/.dsh` snapshot, required `--allow-scripts` installation, and post-upgrade self-test.
  - Added `CONTENT_REFUSED` refusal classification (`0.2.2-rc.3+`) across `AcpClient`, `RuntimeSupervisor`, `SurfaceHistoryFold`, and `MainViewModel`.
  - Added custom `DEEPSEEK_BASE_URL`, `DEEPSEEK_SEARCH_BASE_URL`, and `DSH_WEB_SEARCH_PROVIDER` (`Auto` / `deepseek-official` / `deepseek-search-api`) environment controls (`0.2.2-rc.4+`).
  - Added ACP `agentCapabilities` parsing (`promptCapabilities.image`, `httpMcp`, `sessionCapabilities`), multimodal `PromptBlock` support, clean `tool_call_update` text extraction, `retry` user source & image block history folding, and `session.vN.jsonl.zstd` rollback compatibility checks.
  - Updated `dshn-session-bridge.mjs` (`origin` / `agentPreset` metadata, non-subagent `findAgent`, `hasAgentTeam` / `hasAttachments` ping fields) and `dshn-pty-runner.mjs` (resilient multi-path `node-pty` resolution).

## 0.1.0 (2026-11-13)

### Added
- **Isolated `:runtime` Supervisor Process & `specialUse` ForegroundService**:
  - `RuntimeService` / `RuntimeSupervisor` running `dsh --profile acp --patch /opt/dshn/dshn-bridge.patch.yml` inside `bxroot`.
  - Single-writer `FileLock` + stale PID cleanup, continuous stderr ring log (`files/logs/runtime.log`), 5-second watchdog, bounded crash-loop restart (max 3 restarts in 60s), stdout corruption detection (`DEGRADED` state), and turn-active `PARTIAL_WAKE_LOCK`.
  - Interrupted-turn `TOOL_OUTCOME_UNKNOWN` reporting with retry affordance.
- **Insert-Only Session & Interactive Bridges (`assets/dshn/`)**:
  - `dshn-session-bridge.mjs` exposes `sessions.list`, `sessions.surface` (preserving corrupt files strictly read-only), `commands.list`, `commands.execute`, and `user-questions/request` over a private bind-mounted Unix domain socket (`/run/dshn-bridge/session-bridge.sock`).
  - Large Binder payloads (`@file:` transfer) avoid Android 1 MB Binder limits.
- **Device Bridge MCP Server (`dev.dshn.app.bridge`)**:
  - Local filesystem UDS server (`device-mcp.sock`) + zero-dep Node stdio relay (`dshn-mcp-relay.mjs`), mounted into ACP sessions via `mcpServers`.
  - Tools: `device_info`, `device_sensors`, `device_screen_tree` (wrapped in `<untrusted_screen_content>`), `device_screenshot` (API 30+), `device_tap`, `device_swipe`, `device_input`, `device_global_action`, `device_adb_exec`.
  - All bridge toggles default **OFF**, high-risk actions require per-call user confirmation with prompt-injection notice, `AdbArgvPolicy` enforces strict structured `argv` allowlisting returning `[POLICY_BLOCKED]`, and `AuditLogger` logs bounded JSONL audit events outside the container.
- **Multi-Tab Jetpack Compose Material 3 UI**:
  - **Chat**: ACP streaming thought/answer/tool cards, dynamic `configOptions` model/reasoning picker, context usage counter, slash command autocomplete, approval & interactive `ask_user_question` dialogs.
  - **Sessions**: List live/persisted/corrupt sessions, create with cwd, switch/resume with surface history fold replay, close with occupied protection.
  - **Terminal**: Real `node-pty` shell with ANSI VT buffer renderer, extra keys (`ESC`, `TAB`, `CTRL`, arrows, `:wq`), raw keystroke mode, and isolated `DSH_HOME=/root/.dsh-terminal`.
  - **Settings & Transactions**: AndroidKeyStore-encrypted API key storage (with same-UID container boundary disclosure), execution permission tiers, Device Bridge & NSD Wireless ADB controls, Android 13+ restricted settings & Phantom Process Killer guides, transactional `~/.dsh` snapshots with rollback schema check, container self-test, and sanitized diagnostics export.
- **OSS & CI**:
  - MIT `LICENSE`, `THIRD_PARTY_NOTICES.md`, bilingual `README.md` / `README.zh.md`, JVM unit tests, and GitHub Actions CI.
