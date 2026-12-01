#!/usr/bin/env node
// Step 1 of the DSH env-pack build: materialize the full (un-slimmed) @deepseek-ai/dsh package
// with its production dependencies resolved for linux-arm64 + glibc, on any build host.
//
//   node scripts/env/prepare-dsh-stage.mjs --version 0.2.3-alpha.3 [--out build/env/dsh-stage]
//
// What it does:
//   1. `npm pack @deepseek-ai/dsh@<version>` from the official registry and checks the tarball's
//      sha512 against the registry's dist.integrity.
//   2. Extracts it (dropping the "package/" prefix) into --out.
//   3. Runs `npm install --omit=dev --os=linux --cpu=arm64 --libc=glibc --ignore-scripts` there,
//      so platform-specific optional packages (node-pty, sharp, koffi, ripgrep, ...) are the
//      linux-arm64 glibc builds and NO package install scripts run on the build host.
//   4. Copies the resolved package-lock.json next to the stage for auditing.
// Needs network access to the npm registry (~150 MB). Output feeds build-dsh-slim.mjs --stage.
import fs from "node:fs";
import path from "node:path";
import { parseArgs } from "node:util";
import { fileURLToPath } from "node:url";
import { npmOutput, npmRun } from "./lib/npm.mjs";
import { extractTarGz, verifyIntegrity } from "./lib/tar.mjs";

const repoRoot = path.resolve(path.dirname(fileURLToPath(import.meta.url)), "..", "..");
const { values: argv } = parseArgs({
  options: {
    version: { type: "string" },
    out: { type: "string" },
    registry: { type: "string", default: "https://registry.npmjs.org/" },
    force: { type: "boolean", default: false },
  },
});
if (!argv.version) {
  console.error("usage: node scripts/env/prepare-dsh-stage.mjs --version <dsh-version> [--out <dir>] [--registry <url>] [--force]");
  process.exit(2);
}

const version = argv.version.trim();
const outDir = path.resolve(argv.out ?? path.join(repoRoot, "build", "env", "dsh-stage"));
const workDir = path.resolve(outDir, "..", `.dsh-pack-${version}`);

if (fs.existsSync(outDir)) {
  if (!argv.force) {
    console.error(`${outDir} already exists; pass --force to rebuild it`);
    process.exit(1);
  }
  fs.rmSync(outDir, { recursive: true, force: true });
}
fs.rmSync(workDir, { recursive: true, force: true });
fs.mkdirSync(workDir, { recursive: true });

const spec = `@deepseek-ai/dsh@${version}`;
console.log(`[1/4] npm view ${spec}`);
const meta = JSON.parse(npmOutput(["view", spec, "version", "dist.integrity", "dist.tarball", "--json", `--registry=${argv.registry}`]));
if (meta.version !== version) throw new Error(`registry answered version ${meta.version}, expected ${version}`);

console.log(`[2/4] npm pack ${spec}`);
const packed = JSON.parse(npmOutput(["pack", spec, "--json", `--pack-destination=${workDir}`, `--registry=${argv.registry}`]));
const tgz = path.join(workDir, packed[0].filename);
verifyIntegrity(tgz, meta["dist.integrity"]);
console.log(`      ${path.basename(tgz)} integrity OK (${meta["dist.integrity"].slice(0, 23)}...)`);
extractTarGz(tgz, outDir, { strip: 1 });

console.log("[3/4] npm install --omit=dev --os=linux --cpu=arm64 --libc=glibc --ignore-scripts");
// Keep the published package.json byte-identical (npm may normalize it while writing the lockfile).
const pkgJsonPath = path.join(outDir, "package.json");
const publishedPkgJson = fs.readFileSync(pkgJsonPath);
npmRun(
  [
    "install",
    "--omit=dev",
    "--os=linux",
    "--cpu=arm64",
    "--libc=glibc",
    "--ignore-scripts",
    "--no-audit",
    "--no-fund",
    `--registry=${argv.registry}`,
  ],
  { cwd: outDir }
);
fs.writeFileSync(pkgJsonPath, publishedPkgJson);

console.log("[4/4] recording the resolved dependency graph");
const lock = path.join(outDir, "package-lock.json");
if (fs.existsSync(lock)) fs.copyFileSync(lock, path.join(path.dirname(outDir), `dsh-${version}-package-lock.json`));
fs.rmSync(workDir, { recursive: true, force: true });
console.log(`stage ready: ${outDir}`);
