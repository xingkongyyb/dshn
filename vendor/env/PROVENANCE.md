# DSHN Bundled Runtime Environment Provenance

> Built: 2026-11-29 · Bundle Version: `0.3.4-u24.04.5-n24.22.3-dsh0.2.3-alpha.3-pnpm10.34.9-acp-glibc` · Architecture: `linux/arm64` (`arm64-v8a`)

All runtime archives embedded under `app/src/main/assets/env/` are sourced from official upstream releases, verified against official SHA-256 checksums, and streamed/verified again on-device during installation (`EnvManager.installBundledEnvironment` + `TarGzExtractor`).

## Bundled Components

| Component | Version | Official Source | Compressed Size | SHA-256 |
|---|---|---|---|---|
| **Ubuntu Base Rootfs** | `24.04.5` (`noble`, `arm64`) | `https://cdimage.ubuntu.com/ubuntu-base/releases/24.04/release/ubuntu-base-24.04.5-base-arm64.tar.gz` | 28.55 MB (`29,936,675` B) | `a91d5a93010193712d346d761372b7c9db6dfcf093893161c64ca107f05914f2` |
| **Node.js LTS (Krypton)** | `v24.22.3` (`linux-arm64`) | `https://nodejs.org/dist/v24.22.3/node-v24.22.3-linux-arm64.tar.gz` | 55.36 MB (`58,051,304` B) | `261af2af250dfd7e9f25cf151d1b2713a0adf8f10a9ad116c4947f68627affe8` |
| **DeepSeek Harness (ACP Slim)** | `@deepseek-ai/dsh@0.2.3-alpha.3` (`linux-arm64`, `glibc`) | `https://registry.npmjs.org/@deepseek-ai/dsh/-/dsh-0.2.3-alpha.3.tgz` (`npm install --os=linux --cpu=arm64 --libc=glibc --omit=dev`) | 32.31 MB (`33,877,044` B) | `01a153ad05de1b99a7b872d98645f05df67a61fc46add718461f8a3e317e32e0` |
| **pnpm** (plugin package manager) | `10.34.9` (pure JS, `bin/pnpm.cjs`, Node ≥ 18.12) | `https://registry.npmjs.org/pnpm/-/pnpm-10.34.9.tgz` — registry tarball shipped byte-for-byte; sha512 `9JtajqD97bRLs8DB1ldQkqU8KVDZW3rRXfEfF5dId6LeOgHAfpNOmyjOcW5RwJqUlixzBtCb4uHksYqMh2L9Mg==` = registry `dist.integrity` | 4.67 MB (`4,895,615` B) | `7e8a946108e7baab119e51d27c24d6178b46545422643dbc91e34e2f1ee32e0f` |
| **Mozilla Root CA Bundle** | Node.js `tls.rootCertificates` (120 CAs) | Exported from official Node.js root trust store | 0.17 MB (`179,722` B) | `30b7a0242d363aa77faa2b2bb71f802c7890765e3350f8a566c4fccf4b7ad4f2` |

## Packaging, Trimming & Security Notes
- **Upstream archive integrity & optional startup fast-path**: The bundled `@deepseek-ai/dsh@0.2.3-alpha.3` archive files and `package.json` are shipped verbatim without source patches. All DSHN functional integrations (chat, history, plugins, context inspector, MCP device bridge, preview voice STT/TTS) stay strictly outside DSH source via ACP, insert-only `--patch`, and MCP. At container startup, `EnvManager.applyDshProfileResolutionOptimization()` optionally applies 1 idempotent, MIT-licensed DSH Sugar boot optimization to `@deepseek-ai/dsh-app-boot` (updated for `0.2.3-alpha.3`'s `bundlePlugins` map; automatically skipped if upstream layout changes).
- **ACP Reachability Pruning (`422` packages kept / static ESM import verified)**: Computed exact transitive closure of `dsh --profile acp` + CLI/SDK/Cordis/tools/skills/MCP/PTY + preview DeepSeek Cloud STT/TTS (`@deepseek-ai/dsh-experimental-speech-to-text`, `@deepseek-ai/dsh-speech-to-text-deepseek`, `@deepseek-ai/dsh-text-to-speech`, `@deepseek-ai/dsh-text-to-speech-deepseek`), keeping all statically imported `@deepseek-ai/dsh-*` modules including `@deepseek-ai/dsh-win32-process` (`422` top-level packages, `124.49 MB` raw / `32.31 MB` compressed, verified zero missing static ESM imports). Trimmed desktop/web/local-ONNX/office/cross-platform packages unreachable in native Android ACP mode (`@deepseek-ai/libreoffice-kit-*`, `sherpa-onnx-linux-arm64`, `@deepseek-ai/dsh-client-ui-*`, `@deepseek-ai/dsh-web-frontend`, `@deepseek-ai/dsh-cua*`, non-linux-arm64/musl prebuilds, `.map`, `.d.ts`, and duplicate `@deepseek-ai/*/src`).
- **Verified `ELF-aarch64` (`0755`) glibc native modules**:
  - `node-addon-require-builtin-linux-arm64-gnu/prebuilt/linux-arm64-gnu-napi-v9.node`
  - `node-pty/prebuilds/linux-arm64/pty.node`
  - `@koromix/koffi-linux-arm64/linux_arm64/koffi.node`
  - `@deepseek-ai/node-addon-system-linux-arm64/bin/glibc/system.node` & `landlock-run`
  - `@img/sharp-linux-arm64/lib/sharp-linux-arm64-0.35.5.node` & `@img/sharp-libvips-linux-arm64/lib/libvips-cpp.so.8.18.7`
  - `@vscode/ripgrep-linux-arm64/bin/rg`
- **bxroot DNS compatibility**: `assets/dshn/dshn-dns-preload.cjs` (loaded via `NODE_OPTIONS=--require=/opt/dshn/dshn-dns-preload.cjs`) transparently falls back to Node c-ares + `/etc/resolv.conf` when glibc internal `getaddrinfo` returns `EAI_AGAIN` under `LD_PRELOAD` `bxroot`.
- **Uncompressed APK asset storage**: Bundled archives use `.tgz.bin` with `androidResources { noCompress += listOf("gz", "tgz", "bin") }` so Android `aapt2` stores them verbatim (`STORED`).
- **Bundled pnpm**: `@deepseek-ai/dsh-plugin-manager` installs every external/Git/local/on-demand plugin by running `pnpm add` in the profile, so the env ships pnpm 10.34.9 (`opt/node24/lib/node_modules/pnpm`, symlinks `opt/node24/bin/pnpm` / `pnpx`). pnpm 10 is the newest line that is still a pure-JS package; pnpm ≥ 12 ships per-platform native executables. The bridge's manual repair path (`plugins.installPnpm`) pins the same version.

## Reproducing the archives

Requirements: Node.js ≥ 24 with npm ≥ 11, network access to `registry.npmjs.org`. Run everything from the repo root; outputs go to `build/env/` (git-ignored) unless `--out` says otherwise.

```bash
# 0. What is in app/src/main/assets/env right now (size + SHA-256 against bundle-manifest.json, offline)
node scripts/env/verify-env-assets.mjs

# 1. Ubuntu base and Node.js are the official tarballs renamed to .tgz.bin: download them from the URLs
#    in the table above into app/src/main/assets/env/ and re-run step 0.

# 2. pnpm: the registry tarball itself (sha512 checked against dist.integrity, then copied byte-for-byte)
node scripts/env/fetch-npm-tool.mjs --spec pnpm@10.34.9

# 3. DSH slim archive
node scripts/env/prepare-dsh-stage.mjs --version 0.2.3-alpha.3      # npm pack + integrity check + npm install --omit=dev --os=linux --cpu=arm64 --libc=glibc --ignore-scripts
node scripts/env/build-dsh-slim.mjs --stage build/env/dsh-stage     # prune, verify, pack -> build/env/dsh-0.2.3-alpha.3-linux-arm64.tgz.bin + .content.tsv
node scripts/env/verify-env-assets.mjs --diff app/src/main/assets/env/dsh-0.2.3-alpha.3-linux-arm64.tgz.bin build/env/dsh-0.2.3-alpha.3-linux-arm64.tgz.bin
```

- `prepare-dsh-stage.mjs` never runs package install scripts on the build host (`--ignore-scripts`) and saves the resolved `package-lock.json` as `build/env/dsh-<version>-package-lock.json`.
- `build-dsh-slim.mjs` packs with byte-wise entry order, fixed `root` owner/uid/gid, one pinned mtime (`--mtime`, else `$SOURCE_DATE_EPOCH`, else `1795910400` = 2026-11-29T00:00:00Z) and a timestamp-free gzip header, so the same stage always yields the same bytes. `--skip-dump-config` skips the optional `dsh --dump-config` dry run, which executes the staged DSH with the build host's Node.
- `verify-env-assets.mjs --diff` compares two archives entry by entry (path, mode, size, SHA-256), independent of tar/gzip encoding.

### Verification record (2026-11-29, Claude Opus 5.5)

- Fresh stage from the registry (`@deepseek-ai/dsh@0.2.3-alpha.3`, sha512 matches `dist.integrity`; 726 packages installed with `--ignore-scripts`) → `build-dsh-slim.mjs`: 422 top-level packages kept, all 100 Linux ACP/base plugin rows present, zero missing static ESM imports, 8/8 ELF64 AArch64 binaries; 15,886 entries, 124.48 MB raw, `33,835,802` B, SHA-256 `d4bf70857d1834e58c21d2da880b58d1a0e6e3c5acf19fb501073d5f7cf3467a`. A second build from the same stage produced the identical SHA-256.
- Against the shipped `dsh-0.2.3-alpha.3-linux-arm64.tgz.bin` (`01a153ad…`, packed on 2026-11-29 by the earlier ad-hoc script with wall-clock mtimes, so its own bytes cannot be reproduced): same 15,886 paths; 15,878 entries byte-identical; the only difference is the 8 files of `node_modules/ws`. The shipped archive carries **ws 8.23.1**, while `@deepseek-ai/dsh@0.2.3-alpha.3` pins `"ws": "8.21.3"` exactly (`@deepseek-ai/dsh-api-gateway` asks `^8.21.3`), which is what the scripted build installs. 8.23.1 is API-compatible and adds upstream hardening (e.g. `maxPendingAutoPongs`, releasing the frame mask buffer). The shipped archive was left unchanged; switching to the scripted build would align ws with DSH's pin and change the `dsh` entry's `sizeBytes`/`sha256` in `bundle-manifest.json`.
