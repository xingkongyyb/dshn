#!/usr/bin/env node
// Fetch a pure-JS npm CLI tool (e.g. pnpm) from the official registry as a bundled env archive.
//
//   node scripts/env/fetch-npm-tool.mjs --spec pnpm@10.34.9 [--out app/src/main/assets/env/pnpm-10.34.9.tgz.bin]
//
// The registry tarball is verified against the registry's sha512 dist.integrity. If every `bin`
// target in it is already executable (0755) the tarball is shipped byte-for-byte (so its sha512
// stays checkable against the registry, stripComponents=1); otherwise it is repacked
// deterministically with 0755 bins (stripComponents=0). Prints the bundle-manifest.json entries.
import fs from "node:fs";
import path from "node:path";
import { parseArgs } from "node:util";
import { fileURLToPath } from "node:url";
import { npmOutput } from "./lib/npm.mjs";
import { extractTarGz, packDeterministicTarGz, readTarGz, sha256File, verifyIntegrity } from "./lib/tar.mjs";

const DEFAULT_MTIME = 1795910400; // 2026-11-29T00:00:00Z, only used when repacking

const repoRoot = path.resolve(path.dirname(fileURLToPath(import.meta.url)), "..", "..");
const { values: argv } = parseArgs({
  options: {
    spec: { type: "string" },
    out: { type: "string" },
    registry: { type: "string", default: "https://registry.npmjs.org/" },
    "install-dir": { type: "string", default: "opt/node24/lib/node_modules" },
    "bin-dir": { type: "string", default: "opt/node24/bin" },
  },
});
if (!argv.spec) {
  console.error("usage: node scripts/env/fetch-npm-tool.mjs --spec <name>@<exact-version> [--out <file>]");
  process.exit(2);
}


const meta = JSON.parse(npmOutput(["view", argv.spec, "name", "version", "bin", "dist.integrity", "dist.tarball", "--json", `--registry=${argv.registry}`]));
const name = meta.name;
const version = meta.version;
if (!/^\d+\.\d+\.\d+$/.test(version) || !argv.spec.endsWith(`@${version}`)) {
  throw new Error(`pin an exact released version (registry answered ${name}@${version} for ${argv.spec})`);
}
const bins = typeof meta.bin === "string" ? { [name]: meta.bin } : meta.bin ?? {};
const out = path.resolve(argv.out ?? path.join(repoRoot, "app", "src", "main", "assets", "env", `${name}-${version}.tgz.bin`));
const work = path.join(repoRoot, "build", "env", `.fetch-${name}-${version}`);
fs.rmSync(work, { recursive: true, force: true });
fs.mkdirSync(work, { recursive: true });

const packed = JSON.parse(npmOutput(["pack", argv.spec, "--json", `--pack-destination=${work}`, `--registry=${argv.registry}`]));
const tgz = path.join(work, packed[0].filename);
verifyIntegrity(tgz, meta["dist.integrity"]);
console.log(`${name}@${version}: registry integrity OK (${meta["dist.integrity"]})`);

const entries = readTarGz(tgz);
const modeOf = new Map(entries.filter((e) => e.type === "file").map((e) => [e.path.replace(/^package\//, ""), e.mode]));
const binTargets = Object.values(bins).map((t) => t.replace(/^\.\//, ""));
for (const t of binTargets) if (!modeOf.has(t)) throw new Error(`bin target ${t} not found in tarball`);
const verbatim = binTargets.every((t) => (modeOf.get(t) & 0o111) !== 0);

let stripComponents;
if (verbatim) {
  fs.mkdirSync(path.dirname(out), { recursive: true });
  fs.copyFileSync(tgz, out);
  stripComponents = 1;
  console.log("bin targets are executable in the registry tarball: shipping it byte-for-byte");
} else {
  const tree = path.join(work, "tree");
  extractTarGz(tgz, tree, { strip: 1 });
  const binSet = new Set(binTargets);
  await packDeterministicTarGz({
    rootDir: tree,
    outFile: out,
    mtime: DEFAULT_MTIME,
    isExecutable: (rel) => binSet.has(rel),
  });
  stripComponents = 0;
  console.log("bin targets were not executable in the registry tarball: repacked with 0755 bins");
}
fs.rmSync(work, { recursive: true, force: true });

const sizeBytes = fs.statSync(out).size;
const sha256 = sha256File(out);
const assetPath = path.relative(path.join(repoRoot, "app", "src", "main", "assets"), out).split(path.sep).join("/");
const archive = {
  id: name,
  labelZh: `${name} ${version}（插件安装工具）`,
  labelEn: `${name} ${version} (plugin package manager)`,
  assetPath,
  targetSubdir: `${argv["install-dir"]}/${name}`,
  stripComponents,
  sizeBytes,
  sha256,
};
const symlinks = Object.entries(bins).map(([cmd, target]) => ({
  linkPath: `${argv["bin-dir"]}/${cmd}`,
  target: path.posix.relative(argv["bin-dir"], `${argv["install-dir"]}/${name}/${target.replace(/^\.\//, "")}`),
}));
console.log(`\n${out}\n  sizeBytes=${sizeBytes}\n  sha256=${sha256}\n`);
console.log("bundle-manifest.json archives[] entry:\n" + JSON.stringify(archive, null, 2));
console.log("bundle-manifest.json symlinks[] entries:\n" + JSON.stringify(symlinks, null, 2));
