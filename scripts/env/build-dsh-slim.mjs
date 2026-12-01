#!/usr/bin/env node
// Step 2 of the DSH env-pack build: prune a full @deepseek-ai/dsh stage (from prepare-dsh-stage.mjs)
// down to what `dsh --profile acp` on Android actually reaches, verify it, and pack it into the
// deterministic archive shipped as app/src/main/assets/env/dsh-<version>-linux-arm64.tgz.bin.
//
//   node scripts/env/build-dsh-slim.mjs --stage build/env/dsh-stage
//        [--out <file>] [--work build/env/dsh-slim] [--bridge-patch app/src/main/assets/dshn/dshn-bridge.patch.yml]
//        [--mtime <epoch-seconds>] [--content-out <file>] [--skip-dump-config]
//
// Reproducibility: entry order is byte-wise, owner/uid/gid are fixed, every entry gets the same
// mtime (--mtime, else $SOURCE_DATE_EPOCH, else DEFAULT_MTIME below) and Node's gzip header carries
// no timestamp, so the same stage always yields a byte-identical archive. The tab-separated content
// manifest (--content-out) lists path/mode/size/sha256 of every entry for diffing two builds.
//
// Originally written for DSH 0.2.3-alpha.3 by Gemini (2026-11-29); parameterized for the repo.
import fs from "node:fs";
import path from "node:path";
import { execFileSync } from "node:child_process";
import { parseArgs } from "node:util";
import { fileURLToPath, pathToFileURL } from "node:url";
import { contentManifest, packDeterministicTarGz, readTarGz } from "./lib/tar.mjs";

// 2026-11-29T00:00:00Z. Changing it changes the archive SHA-256; keep it in sync with PROVENANCE.md.
const DEFAULT_MTIME = 1795910400;

const repoRoot = path.resolve(path.dirname(fileURLToPath(import.meta.url)), "..", "..");
const { values: argv } = parseArgs({
  options: {
    stage: { type: "string" },
    out: { type: "string" },
    work: { type: "string" },
    "bridge-patch": { type: "string" },
    mtime: { type: "string" },
    "content-out": { type: "string" },
    "skip-dump-config": { type: "boolean", default: false },
  },
});
if (!argv.stage) {
  console.error("usage: node scripts/env/build-dsh-slim.mjs --stage <full dsh stage dir> [options]");
  process.exit(2);
}

const STAGE = path.resolve(argv.stage);
const rootPkg = JSON.parse(fs.readFileSync(path.join(STAGE, "package.json"), "utf8"));
if (rootPkg.name !== "@deepseek-ai/dsh") throw new Error(`${STAGE} is not an @deepseek-ai/dsh package (name=${rootPkg.name})`);
const DSH_VERSION = rootPkg.version;
const SLIM = path.resolve(argv.work ?? path.join(repoRoot, "build", "env", "dsh-slim"));
const OUT_TGZ = path.resolve(argv.out ?? path.join(repoRoot, "build", "env", `dsh-${DSH_VERSION}-linux-arm64.tgz.bin`));
const BRIDGE_PATCH = path.resolve(argv["bridge-patch"] ?? path.join(repoRoot, "app", "src", "main", "assets", "dshn", "dshn-bridge.patch.yml"));
const CONTENT_OUT = path.resolve(argv["content-out"] ?? OUT_TGZ.replace(/\.tgz\.bin$/, "") + ".content.tsv");
const MTIME = Number(argv.mtime ?? process.env.SOURCE_DATE_EPOCH ?? DEFAULT_MTIME);
if (!Number.isInteger(MTIME) || MTIME < 0) throw new Error(`invalid --mtime / SOURCE_DATE_EPOCH: ${argv.mtime ?? process.env.SOURCE_DATE_EPOCH}`);
for (const p of [SLIM, OUT_TGZ]) {
  if (p === STAGE || p.startsWith(STAGE + path.sep)) throw new Error(`${p} must not be inside the stage`);
}
console.log(`DSH ${DSH_VERSION}: stage=${STAGE}\n  work=${SLIM}\n  out=${OUT_TGZ}\n  mtime=${MTIME}`);

const nmStage = path.join(STAGE, "node_modules");
const { parse: parseYaml } = await import(pathToFileURL(path.join(nmStage, "yaml", "dist", "index.js")).href);

// Extract package name from a specifier like "@deepseek-ai/dsh-plugin-manager/tools" -> "@deepseek-ai/dsh-plugin-manager"
function pkgNameFromSpecifier(spec) {
  if (!spec || typeof spec !== "string") return null;
  if (spec.startsWith(".") || spec.startsWith("/") || spec.startsWith("node:") || spec.startsWith("file:")) return null;
  if (spec.startsWith("@")) {
    const parts = spec.split("/");
    return parts.length >= 2 ? `${parts[0]}/${parts[1]}` : null;
  }
  return spec.split("/")[0];
}

// Collect all plugin package names from a cordis.patch.yml object
function extractPatchPluginNames(doc, out) {
  if (!doc) return;
  if (Array.isArray(doc)) {
    for (const item of doc) extractPatchPluginNames(item, out);
    return;
  }
  if (typeof doc === "object") {
    if (typeof doc.name === "string") {
      const pkg = pkgNameFromSpecifier(doc.name);
      if (pkg) out.add(pkg);
    }
    if (Array.isArray(doc.insert)) extractPatchPluginNames(doc.insert, out);
    if (Array.isArray(doc.children)) extractPatchPluginNames(doc.children, out);
  }
}

// Check if an optional/native platform package is incompatible with linux-arm64-glibc.
// NEVER prune pure-JS @deepseek-ai/dsh-* helper packages (e.g. @deepseek-ai/dsh-win32-process)
// that are statically imported at top level even on Linux!
function isIncompatiblePlatformPkg(name) {
  const lower = name.toLowerCase();
  if (lower.includes("libreoffice-kit")) return true; // desktop office wasm/binary, never used on Android ACP
  if (lower.includes("sherpa-onnx")) return true; // local voice model engine, not mounted in ACP
  if (lower.startsWith("@deepseek-ai/dsh-")) {
    // Only skip explicit desktop/web-client-only UI packages if somehow pulled in
    if (lower.startsWith("@deepseek-ai/dsh-client-ui-") || lower === "@deepseek-ai/dsh-web-frontend") return true;
    return false;
  }
  if (/(win32|darwin|freebsd|sunos|openbsd|netbsd|cygwin)/.test(lower)) return true;
  if (/(x64|x86_64|ia32|armhf|armv7|s390x|ppc64|riscv64|loong64)/.test(lower)) return true;
  if (lower.includes("musl")) return true;
  return false;
}

// 1. Determine root packages reachable from ACP + CLI + SDK + Terminal + Base + Plugin Manager
const seeds = new Set([
  // CLI & boot core
  "@deepseek-ai/cordis",
  "@deepseek-ai/cordis-plugin-group",
  "@deepseek-ai/cordis-plugin-include",
  "@deepseek-ai/cordis-plugin-loader",
  "@deepseek-ai/cordis-plugin-timer",
  "@deepseek-ai/schemastery",
  "@deepseek-ai/dsh-app-boot",
  "@deepseek-ai/dsh-official-bundles",
  "@deepseek-ai/dsh-home-paths",
  "@deepseek-ai/dsh-launch-environment",
  "@deepseek-ai/dsh-atomic-write",
  "@deepseek-ai/dsh-http-proxy",
  "@deepseek-ai/dsh-cmdline",
  // ACP & Base & SDK & Headless & Terminal profiles
  "@deepseek-ai/dsh-base",
  "@deepseek-ai/dsh-acp-app",
  "@deepseek-ai/dsh-acp",
  "@deepseek-ai/dsh-headless",
  "@deepseek-ai/dsh-sdk-app",
  "@deepseek-ai/dsh-sdk-minimal",
  "@deepseek-ai/dsh-terminal",
  "@deepseek-ai/dsh-terminal-bash",
  // Optional lightweight persistence / utilities
  "@deepseek-ai/dsh-session-persistence-sqlite",
  "@deepseek-ai/dsh-plugin-manager",
  "@deepseek-ai/dsh-hmr",
  "@deepseek-ai/dsh-settings",
  "@deepseek-ai/dsh-config-editor",
  "@deepseek-ai/dsh-schedule",
  "@deepseek-ai/dsh-tool-schedule",
  "@deepseek-ai/dsh-tool-present",
  "@deepseek-ai/dsh-tool-str-replace-editor",
  "@deepseek-ai/dsh-tool-bash-persistent",
  "@deepseek-ai/dsh-session-reference",
  "@deepseek-ai/dsh-time-context",
  "@deepseek-ai/dsh-persona",
  "@deepseek-ai/dsh-agent-preset",
  "@deepseek-ai/dsh-agent-tool-presentation",
  // Preview voice input (DeepSeek Cloud ASR) & voice output (DeepSeek Cloud TTS)
  "@deepseek-ai/dsh-experimental-speech-to-text",
  "@deepseek-ai/dsh-speech-to-text-deepseek",
  "@deepseek-ai/dsh-text-to-speech",
  "@deepseek-ai/dsh-text-to-speech-deepseek",
  "@deepseek-ai/dsh-client-store",
  // Root non-scoped CLI deps
  "commander",
  "js-yaml",
  "node-addon-require-builtin",
]);

// Parse cordis.patch.yml from all core profile bundles
for (const bundleName of [
  "@deepseek-ai/dsh-base",
  "@deepseek-ai/dsh-acp-app",
  "@deepseek-ai/dsh-headless",
  "@deepseek-ai/dsh-sdk-app",
  "@deepseek-ai/dsh-sdk-minimal",
  "@deepseek-ai/dsh-cmdline",
  "@deepseek-ai/dsh-terminal",
  "@deepseek-ai/dsh-terminal-bash",
]) {
  const patchPath = path.join(nmStage, bundleName, "cordis.patch.yml");
  if (fs.existsSync(patchPath)) {
    const raw = fs.readFileSync(patchPath, "utf8");
    // Strip custom !!js tags so YAML parser reads structure cleanly
    const safeRaw = raw.replace(/!!js\s+/g, "");
    try {
      extractPatchPluginNames(parseYaml(safeRaw), seeds);
    } catch (e) {
      // Fallback regex scan for package names
      for (const m of raw.matchAll(/name:\s*['"]?(@?[A-Za-z0-9_.-]+(?:\/[A-Za-z0-9_.-]+)?)['"]?/g)) {
        const pkg = pkgNameFromSpecifier(m[1]);
        if (pkg) seeds.add(pkg);
      }
    }
  }
}

// Scan root @deepseek-ai/dsh/lib/*.js for static imports
const rootLibDir = path.join(STAGE, "lib");
for (const ent of fs.readdirSync(rootLibDir, { withFileTypes: true })) {
  if (!ent.isFile() || !ent.name.endsWith(".js")) continue;
  const txt = fs.readFileSync(path.join(rootLibDir, ent.name), "utf8");
  for (const m of txt.matchAll(/(?:from|import)\s*\(?\s*["']([^"']+)["']/g)) {
    const pkg = pkgNameFromSpecifier(m[1]);
    if (pkg && !isIncompatiblePlatformPkg(pkg)) seeds.add(pkg);
  }
}

// Remove Windows-only PowerShell plugins (disabled on Linux via process.platform !== 'win32')
const WIN_ONLY = [
  "@deepseek-ai/dsh-pwsh-local",
  "@deepseek-ai/dsh-pwsh-sandbox",
  "@deepseek-ai/dsh-tool-pwsh",
  "@deepseek-ai/dsh-tool-pwsh-persistent",
];
for (const winOnly of WIN_ONLY) seeds.delete(winOnly);

// Transitive BFS over dependencies + linux-arm64 optionalDependencies + peerDependencies (if installed)
const kept = new Set();
const queue = [...seeds];

function resolveStagePkgDir(pkgName) {
  const dir = path.join(nmStage, pkgName);
  return fs.existsSync(path.join(dir, "package.json")) ? dir : null;
}

while (queue.length > 0) {
  const name = queue.shift();
  if (!name || kept.has(name) || isIncompatiblePlatformPkg(name)) continue;
  const dir = resolveStagePkgDir(name);
  if (!dir) continue;
  kept.add(name);

  let pkgJson;
  try {
    pkgJson = JSON.parse(fs.readFileSync(path.join(dir, "package.json"), "utf8"));
  } catch {
    continue;
  }

  const nextDeps = new Set([
    ...Object.keys(pkgJson.dependencies || {}),
    ...Object.keys(pkgJson.optionalDependencies || {}),
  ]);
  // Also include installed non-UI peerDependencies that aren't heavy desktop packages
  for (const peer of Object.keys(pkgJson.peerDependencies || {})) {
    if (peer.startsWith("@deepseek-ai/dsh-client-ui-") || peer === "react" || peer === "react-dom") continue;
    if (resolveStagePkgDir(peer)) nextDeps.add(peer);
  }
  for (const dep of nextDeps) {
    if (!kept.has(dep) && !isIncompatiblePlatformPkg(dep)) {
      queue.push(dep);
    }
  }
}

console.log(`Reachable kept top-level packages: ${kept.size}`);

// 2. Copy root + kept packages into SLIM, hoisting duplicate nested exact-version packages & pruning junk
if (fs.existsSync(SLIM)) fs.rmSync(SLIM, { recursive: true, force: true });
fs.mkdirSync(path.join(SLIM, "node_modules"), { recursive: true });

let hoistedDupCount = 0;
let strippedFileCount = 0;

function shouldSkipRelative(pkgName, relPosix) {
  // Strip source maps and TypeScript declaration files
  if (relPosix.endsWith(".map") || relPosix.endsWith(".d.ts") || relPosix.endsWith(".d.mts") || relPosix.endsWith(".d.cts")) {
    return true;
  }
  // Strip duplicate TypeScript sources inside @deepseek-ai/* (lib/ has compiled JS)
  if (pkgName.startsWith("@deepseek-ai/") && (relPosix === "src" || relPosix.startsWith("src/"))) {
    return true;
  }
  // Strip non-linux-arm64 or musl native prebuilds
  if (pkgName === "node-pty" && relPosix.startsWith("prebuilds/")) {
    if (!relPosix.startsWith("prebuilds/linux-arm64")) return true;
  }
  if (pkgName === "@deepseek-ai/node-addon-system-linux-arm64" && (relPosix === "bin/musl" || relPosix.startsWith("bin/musl/"))) {
    return true;
  }
  if (pkgName === "@koromix/koffi-linux-arm64" && (relPosix === "musl_arm64" || relPosix.startsWith("musl_arm64/"))) {
    return true;
  }
  if (pkgName === "koffi" && relPosix.startsWith("build/koffi/")) {
    if (!relPosix.startsWith("build/koffi/linux_arm64")) return true;
  }
  // Strip C/C++ build artifacts and test dirs inside native addon packages
  if (pkgName === "node-pty" && (relPosix === "deps" || relPosix.startsWith("deps/") || relPosix === "build" || relPosix.startsWith("build/"))) {
    return true;
  }
  return false;
}

function copyFilteredDir(srcDir, dstDir, opts = {}) {
  fs.mkdirSync(dstDir, { recursive: true });
  for (const ent of fs.readdirSync(srcDir, { withFileTypes: true })) {
    const src = path.join(srcDir, ent.name);
    const dst = path.join(dstDir, ent.name);
    if (opts.isRootDocs && ent.name === "assets") continue;
    if (ent.isDirectory()) {
      copyFilteredDir(src, dst, opts);
    } else if (ent.isFile()) {
      if (ent.name.endsWith(".map") || ent.name.endsWith(".d.ts")) {
        strippedFileCount++;
        continue;
      }
      fs.copyFileSync(src, dst);
    }
  }
}

// Copy root files/dirs (package.json, lib/, LICENSE, README*, docs/ excluding assets PNG/SVG)
for (const ent of fs.readdirSync(STAGE, { withFileTypes: true })) {
  if (ent.name === "node_modules" || ent.name === "package-lock.json" || ent.name === "src") continue;
  const src = path.join(STAGE, ent.name);
  const dst = path.join(SLIM, ent.name);
  if (ent.isDirectory()) {
    copyFilteredDir(src, dst, { isRootDocs: ent.name === "docs" });
  } else if (ent.isFile()) {
    fs.copyFileSync(src, dst);
  }
}

// Build top-level version map for deduplication of nested node_modules
const topVersions = new Map();
const sourceDirOverrides = new Map();
for (const name of kept) {
  try {
    const pj = JSON.parse(fs.readFileSync(path.join(nmStage, name, "package.json"), "utf8"));
    topVersions.set(name, pj.version);
  } catch {}
}
// Hoist pinned zod@4.6.6 once to top-level (all other dependents accept ^4.0.0 / ^4.2.0), eliminating nested duplicates
const pinnedZodDir = path.join(nmStage, "@deepseek-ai", "dsh-agent-loop", "node_modules", "zod");
if (fs.existsSync(path.join(pinnedZodDir, "package.json"))) {
  const zpj = JSON.parse(fs.readFileSync(path.join(pinnedZodDir, "package.json"), "utf8"));
  if (zpj.version === "4.6.6") {
    topVersions.set("zod", "4.6.6");
    sourceDirOverrides.set("zod", pinnedZodDir);
    console.log("Hoisting zod@4.6.6 to top-level node_modules/zod");
  }
}

function copyPackage(pkgName, srcPkgDir, dstPkgDir, relBase = "") {
  fs.mkdirSync(dstPkgDir, { recursive: true });
  for (const ent of fs.readdirSync(srcPkgDir, { withFileTypes: true })) {
    const rel = relBase ? `${relBase}/${ent.name}` : ent.name;
    if (shouldSkipRelative(pkgName, rel)) {
      strippedFileCount++;
      continue;
    }
    const src = path.join(srcPkgDir, ent.name);
    const dst = path.join(dstPkgDir, ent.name);
    if (ent.isDirectory()) {
      if (ent.name === "node_modules") {
        copyNestedNodeModules(src, dst);
      } else {
        copyPackage(pkgName, src, dst, rel);
      }
    } else if (ent.isFile()) {
      fs.copyFileSync(src, dst);
    }
  }
}

function copyNestedNodeModules(srcNm, dstNm) {
  let keptAny = false;
  for (const ent of fs.readdirSync(srcNm, { withFileTypes: true })) {
    if (!ent.isDirectory() || ent.name === ".bin") continue;
    if (ent.name.startsWith("@")) {
      const scopeSrc = path.join(srcNm, ent.name);
      for (const sub of fs.readdirSync(scopeSrc, { withFileTypes: true })) {
        if (!sub.isDirectory()) continue;
        const fullName = `${ent.name}/${sub.name}`;
        if (isIncompatiblePlatformPkg(fullName)) continue;
        const subSrc = path.join(scopeSrc, sub.name);
        if (canSkipNestedAsHoisted(fullName, subSrc)) {
          hoistedDupCount++;
          continue;
        }
        if (!keptAny) { fs.mkdirSync(dstNm, { recursive: true }); keptAny = true; }
        copyPackage(fullName, subSrc, path.join(dstNm, fullName));
      }
    } else {
      const fullName = ent.name;
      if (isIncompatiblePlatformPkg(fullName)) continue;
      const subSrc = path.join(srcNm, fullName);
      if (canSkipNestedAsHoisted(fullName, subSrc)) {
        hoistedDupCount++;
        continue;
      }
      if (!keptAny) { fs.mkdirSync(dstNm, { recursive: true }); keptAny = true; }
      copyPackage(fullName, subSrc, path.join(dstNm, fullName));
    }
  }
}

function canSkipNestedAsHoisted(pkgName, pkgDir) {
  const topVer = topVersions.get(pkgName);
  if (!topVer) return false;
  try {
    const pj = JSON.parse(fs.readFileSync(path.join(pkgDir, "package.json"), "utf8"));
    return pj.version === topVer;
  } catch {
    return false;
  }
}

for (const name of [...kept].sort()) {
  const srcDir = sourceDirOverrides.get(name) ?? path.join(nmStage, name);
  copyPackage(name, srcDir, path.join(SLIM, "node_modules", name));
}

console.log(`Hoisted/deduplicated nested packages: ${hoistedDupCount}, stripped files/dirs: ${strippedFileCount}`);

// 3. Verify EVERY plugin row in dsh-base & dsh-acp-app exists in SLIM (excluding win32-only pwsh rows)
const winOnlySet = new Set(WIN_ONLY);
const requiredAcpPkgs = new Set();
for (const b of ["@deepseek-ai/dsh-base", "@deepseek-ai/dsh-acp-app"]) {
  const raw = fs.readFileSync(path.join(SLIM, "node_modules", b, "cordis.patch.yml"), "utf8");
  extractPatchPluginNames(parseYaml(raw.replace(/!!js\s+/g, "")), requiredAcpPkgs);
}
const missingAcp = [];
for (const p of requiredAcpPkgs) {
  if (winOnlySet.has(p)) continue;
  if (!fs.existsSync(path.join(SLIM, "node_modules", p, "package.json"))) {
    missingAcp.push(p);
  }
}
if (missingAcp.length > 0) {
  throw new Error(`MISSING required ACP/base packages in SLIM: ${missingAcp.join(", ")}`);
}
console.log(`Verified all ${requiredAcpPkgs.size - [...requiredAcpPkgs].filter((p) => winOnlySet.has(p)).length} Linux ACP/base plugin packages exist in SLIM.`);

// 3b. Verify ZERO missing static ESM imports across ALL @deepseek-ai/* packages in SLIM
const missingStaticImports = [];
const dsScopeDir = path.join(SLIM, "node_modules", "@deepseek-ai");
for (const pkgEnt of fs.readdirSync(dsScopeDir, { withFileTypes: true })) {
  if (!pkgEnt.isDirectory()) continue;
  const pkgName = `@deepseek-ai/${pkgEnt.name}`;
  const pkgDir = path.join(dsScopeDir, pkgEnt.name);
  const libDir = path.join(pkgDir, "lib");
  if (!fs.existsSync(libDir)) continue;
  const stack = [libDir];
  while (stack.length > 0) {
    const cur = stack.pop();
    for (const ent of fs.readdirSync(cur, { withFileTypes: true })) {
      const full = path.join(cur, ent.name);
      if (ent.isDirectory()) stack.push(full);
      else if (ent.isFile() && /\.(m?js|cjs)$/.test(ent.name)) {
        const src = fs.readFileSync(full, "utf8");
        for (const m of src.matchAll(/(?:^|\n)\s*import\s+(?:[^"']*\s+from\s+)?["']([^"']+)["']/g)) {
          const dep = pkgNameFromSpecifier(m[1]);
          if (!dep) continue;
          if (dep.includes("libreoffice-kit") || dep.includes("sherpa-onnx")) continue;
          // Only flag imports that actually existed in full STAGE (skips browser-only peer subpaths like dsh-client-store)
          const existsInStage = fs.existsSync(path.join(nmStage, dep, "package.json"));
          if (!existsInStage) continue;
          const existsTop = fs.existsSync(path.join(SLIM, "node_modules", dep, "package.json"));
          const existsNested = fs.existsSync(path.join(pkgDir, "node_modules", dep, "package.json"));
          if (!existsTop && !existsNested) {
            missingStaticImports.push(`${pkgName} -> ${dep}`);
          }
        }
      }
    }
  }
}
if (missingStaticImports.length > 0) {
  throw new Error(`MISSING static ESM imports in SLIM:\n  ${[...new Set(missingStaticImports)].join("\n  ")}`);
}
console.log("Verified ZERO missing static ESM imports across all @deepseek-ai/* packages in SLIM.");

// 4. Verify all expected linux-arm64 ELF binaries exist and are ELF64 AArch64 (machine 0xB7)
const expectedElfs = [
  "node_modules/node-addon-require-builtin-linux-arm64-gnu/prebuilt/linux-arm64-gnu-napi-v9.node",
  "node_modules/node-pty/prebuilds/linux-arm64/pty.node",
  "node_modules/@koromix/koffi-linux-arm64/linux_arm64/koffi.node",
  "node_modules/@deepseek-ai/node-addon-system-linux-arm64/bin/glibc/system.node",
  "node_modules/@deepseek-ai/node-addon-system-linux-arm64/bin/landlock-run",
  "node_modules/@img/sharp-linux-arm64/lib/sharp-linux-arm64-0.35.5.node",
  "node_modules/@img/sharp-libvips-linux-arm64/lib/libvips-cpp.so.8.18.7",
  "node_modules/@vscode/ripgrep-linux-arm64/bin/rg",
];
for (const rel of expectedElfs) {
  const full = path.join(SLIM, rel);
  if (!fs.existsSync(full)) throw new Error(`Missing expected ELF-aarch64 binary: ${rel}`);
  const hdr = Buffer.alloc(20);
  const fd = fs.openSync(full, "r");
  fs.readSync(fd, hdr, 0, 20, 0);
  fs.closeSync(fd);
  const isElf64 = hdr[0] === 0x7f && hdr[1] === 0x45 && hdr[2] === 0x4c && hdr[3] === 0x46 && hdr[4] === 2;
  const machine = hdr.readUInt16LE(18);
  if (!isElf64 || machine !== 0xb7) {
    throw new Error(`Invalid ELF64 AArch64 header for ${rel}: isElf64=${isElf64}, machine=0x${machine.toString(16)}`);
  }
}
console.log(`Verified all ${expectedElfs.length} ELF64 AArch64 native binaries.`);

// 5. Optional dry run of `dsh --profile acp --dump-config` with our bridge + a sample provider patch.
//    This executes the (linux-arm64) DSH tree with the build host's Node; it only resolves config.
if (argv["skip-dump-config"]) {
  console.log("Skipped --dump-config dry run (--skip-dump-config).");
} else {
  const testDshHome = path.join(path.dirname(SLIM), "dsh-dump-config-home");
  if (fs.existsSync(testDshHome)) fs.rmSync(testDshHome, { recursive: true, force: true });
  fs.mkdirSync(testDshHome, { recursive: true });
  const sampleProvidersPatch = path.join(testDshHome, "dshn-providers.patch.yml");
  fs.writeFileSync(sampleProvidersPatch, `- id: llm-pi-ai
  config:
    providers:
      "dshn-tp-openai":
        displayName: "OpenAI"
        api: "openai-completions"
        baseURL: "https://api.openai.com/v1"
        apiKeyEnv: "DSHN_TP_OPENAI_API_KEY"
        defaultInput:
          - "text"
        models:
          - id: "gpt-4o"
            name: "GPT-4o"
- id: acp
  config:
    provider: "deepseek-account"
    model: "deepseek-flash"
`);
  try {
    const dumpOut = execFileSync(
      process.execPath,
      [path.join(SLIM, "lib/bin.js"), "--profile", "acp", "--patch", BRIDGE_PATCH, "--patch", sampleProvidersPatch, "--dump-config"],
      { encoding: "utf8", env: { ...process.env, DSH_HOME: testDshHome }, maxBuffer: 16 * 1024 * 1024 }
    );
    if (!dumpOut.includes("dshn-session-bridge") || !dumpOut.includes("dshn-tp-openai") || !dumpOut.includes("deepseek-account")) {
      throw new Error("dump-config output missing expected bridge or provider rows!");
    }
    console.log(`LIVE --dump-config PASSED (${dumpOut.length} chars).`);
  } finally {
    fs.rmSync(testDshHome, { recursive: true, force: true });
  }
}

// 6. Pack SLIM into a deterministic POSIX ustar+PAX tar.gz with exact 0755/0644 modes
function isExecutableFile(relPosix, fullPath) {
  if (relPosix === "lib/bin.js" || (relPosix.endsWith("/bin.js") && relPosix.includes("@deepseek-ai/cordis"))) return true;
  if (relPosix.endsWith(".node") || /\.so(\.\d+)*$/.test(relPosix)) return true;
  if (relPosix.endsWith("/bin/rg") || relPosix.endsWith("/bin/landlock-run") || relPosix.endsWith("/spawn-helper")) return true;
  if (relPosix.endsWith(".sh")) return true;
  // Also check shebang or ELF header
  try {
    const buf = Buffer.alloc(4);
    const fd = fs.openSync(fullPath, "r");
    const n = fs.readSync(fd, buf, 0, 4, 0);
    fs.closeSync(fd);
    if (n === 4 && buf[0] === 0x7f && buf[1] === 0x45 && buf[2] === 0x4c && buf[3] === 0x46) return true;
    if (n >= 2 && buf[0] === 0x23 && buf[1] === 0x21) return true; // #!
  } catch {}
  return false;
}

const packed = await packDeterministicTarGz({ rootDir: SLIM, outFile: OUT_TGZ, mtime: MTIME, isExecutable: isExecutableFile });
const manifestLines = contentManifest(readTarGz(OUT_TGZ));
fs.writeFileSync(CONTENT_OUT, manifestLines.join("\n") + "\n");
console.log(`\nPACKED: ${OUT_TGZ}`);
console.log(`  dirs=${packed.dirs}, files=${packed.files}, rawBytes=${(packed.rawBytes / (1024 * 1024)).toFixed(2)} MB`);
console.log(`  sizeBytes=${packed.sizeBytes} (${(packed.sizeBytes / (1024 * 1024)).toFixed(2)} MB)`);
console.log(`  sha256=${packed.sha256}`);
console.log(`  content manifest: ${CONTENT_OUT} (${manifestLines.length} entries)`);
console.log("Copy the archive to app/src/main/assets/env/ and update sizeBytes/sha256 in bundle-manifest.json if you ship it.");
