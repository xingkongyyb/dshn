#!/usr/bin/env node
// Offline checks for the bundled runtime environment archives.
//
//   node scripts/env/verify-env-assets.mjs
//       Check every archive listed in app/src/main/assets/env/bundle-manifest.json (presence, size, SHA-256).
//   node scripts/env/verify-env-assets.mjs --content <archive> [--strip N] [--out file.tsv]
//       Print the tab-separated content manifest (path, mode, size, sha256) of a .tgz/.tgz.bin.
//   node scripts/env/verify-env-assets.mjs --diff <a> <b> [--strip-a N] [--strip-b N]
//       Compare two archives (or .tsv content manifests) entry by entry, ignoring tar/gzip encoding.
import fs from "node:fs";
import path from "node:path";
import { parseArgs } from "node:util";
import { fileURLToPath } from "node:url";
import { contentManifest, readTarGz, sha256File } from "./lib/tar.mjs";

const repoRoot = path.resolve(path.dirname(fileURLToPath(import.meta.url)), "..", "..");
const { values: argv, positionals } = parseArgs({
  allowPositionals: true,
  options: {
    content: { type: "string" },
    out: { type: "string" },
    strip: { type: "string", default: "0" },
    diff: { type: "boolean", default: false },
    "strip-a": { type: "string", default: "0" },
    "strip-b": { type: "string", default: "0" },
    manifest: { type: "string" },
  },
});

function manifestOf(file, strip) {
  if (file.endsWith(".tsv")) return fs.readFileSync(file, "utf8").split("\n").filter(Boolean);
  return contentManifest(readTarGz(file), { stripComponents: Number(strip) });
}

if (argv.content) {
  const lines = manifestOf(argv.content, argv.strip);
  if (argv.out) fs.writeFileSync(argv.out, lines.join("\n") + "\n");
  else process.stdout.write(lines.join("\n") + "\n");
  console.error(`${lines.length} entries`);
} else if (argv.diff) {
  if (positionals.length !== 2) throw new Error("--diff needs exactly two archives / manifests");
  const [a, b] = positionals;
  const ma = new Map(manifestOf(a, argv["strip-a"]).map((l) => [l.split("\t")[0], l]));
  const mb = new Map(manifestOf(b, argv["strip-b"]).map((l) => [l.split("\t")[0], l]));
  const onlyA = [...ma.keys()].filter((k) => !mb.has(k));
  const onlyB = [...mb.keys()].filter((k) => !ma.has(k));
  const changed = [...ma.keys()].filter((k) => mb.has(k) && ma.get(k) !== mb.get(k));
  console.log(`a: ${a} (${ma.size} entries)\nb: ${b} (${mb.size} entries)`);
  console.log(`only in a: ${onlyA.length}, only in b: ${onlyB.length}, different: ${changed.length}`);
  for (const k of onlyA.slice(0, 50)) console.log(`  - ${k}`);
  for (const k of onlyB.slice(0, 50)) console.log(`  + ${k}`);
  for (const k of changed.slice(0, 50)) console.log(`  ~ ${ma.get(k)}\n    ${mb.get(k)}`);
  process.exit(onlyA.length + onlyB.length + changed.length === 0 ? 0 : 1);
} else {
  const manifestPath = path.resolve(argv.manifest ?? path.join(repoRoot, "app", "src", "main", "assets", "env", "bundle-manifest.json"));
  const manifest = JSON.parse(fs.readFileSync(manifestPath, "utf8"));
  const assetsDir = path.dirname(path.dirname(manifestPath)); // .../assets
  let bad = 0;
  console.log(`bundle ${manifest.bundleVersion}`);
  for (const a of manifest.archives ?? []) {
    const file = path.join(assetsDir, a.assetPath);
    if (!fs.existsSync(file)) {
      console.log(`  MISSING  ${a.id}: ${a.assetPath}`);
      bad++;
      continue;
    }
    const size = fs.statSync(file).size;
    const sha = sha256File(file);
    const ok = size === a.sizeBytes && sha === a.sha256;
    if (!ok) bad++;
    console.log(`  ${ok ? "OK      " : "MISMATCH"} ${a.id}: ${a.assetPath} size=${size}${size === a.sizeBytes ? "" : ` (manifest ${a.sizeBytes})`} sha256=${sha}${sha === a.sha256 ? "" : ` (manifest ${a.sha256})`}`);
  }
  process.exit(bad === 0 ? 0 : 1);
}
