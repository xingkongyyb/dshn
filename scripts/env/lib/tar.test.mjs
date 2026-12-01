// Run: node --test scripts/env/lib/tar.test.mjs
import { test } from "node:test";
import assert from "node:assert/strict";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import { byteOrder, contentManifest, extractTarGz, packDeterministicTarGz, readTarGz } from "./tar.mjs";

function fixtureTree() {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), "dshn-tar-"));
  const root = path.join(dir, "tree");
  fs.mkdirSync(path.join(root, "lib", "nested"), { recursive: true });
  fs.writeFileSync(path.join(root, "lib", "bin.js"), "#!/usr/bin/env node\nconsole.log(1)\n");
  fs.writeFileSync(path.join(root, "lib", "nested", "b.txt"), "b");
  fs.writeFileSync(path.join(root, "Z.md"), "upper");
  fs.writeFileSync(path.join(root, "a.md"), "lower");
  fs.writeFileSync(path.join(root, "lib", "nested", "中文名.json"), "{}");
  fs.writeFileSync(path.join(root, "lib", "nested", "x".repeat(120) + ".js"), "long");
  return { dir, root };
}

const isExec = (rel) => rel === "lib/bin.js";

test("same tree and mtime give byte-identical archives; a different mtime changes the bytes", async () => {
  const { dir, root } = fixtureTree();
  const a = await packDeterministicTarGz({ rootDir: root, outFile: path.join(dir, "a.tgz"), mtime: 1795910400, isExecutable: isExec });
  const b = await packDeterministicTarGz({ rootDir: root, outFile: path.join(dir, "b.tgz"), mtime: 1795910400, isExecutable: isExec });
  const c = await packDeterministicTarGz({ rootDir: root, outFile: path.join(dir, "c.tgz"), mtime: 1795910401, isExecutable: isExec });
  assert.equal(a.sha256, b.sha256);
  assert.notEqual(a.sha256, c.sha256);
  fs.rmSync(dir, { recursive: true, force: true });
});

test("archives read back with long/non-ASCII names, modes and content intact", async () => {
  const { dir, root } = fixtureTree();
  const out = path.join(dir, "a.tgz");
  await packDeterministicTarGz({ rootDir: root, outFile: out, mtime: 0, isExecutable: isExec });
  const entries = readTarGz(out);
  const files = Object.fromEntries(entries.filter((e) => e.type === "file").map((e) => [e.path, e]));
  assert.equal(files["lib/bin.js"].mode, 0o755);
  assert.equal(files["a.md"].mode, 0o644);
  assert.equal(files[`lib/nested/${"x".repeat(120)}.js`].data.toString(), "long");
  assert.equal(files["lib/nested/中文名.json"].data.toString(), "{}");
  // Byte-wise order: "Z.md" sorts before "a.md".
  const top = entries.map((e) => e.path).filter((p) => !p.includes("/") || p.endsWith("/") && p.split("/").length === 2);
  assert.deepEqual(top, [...top].sort(byteOrder));

  const back = path.join(dir, "back");
  extractTarGz(out, back);
  assert.deepEqual(contentManifest(readTarGz(out)), contentManifest(entries));
  assert.equal(fs.readFileSync(path.join(back, "lib", "nested", "b.txt"), "utf8"), "b");
  fs.rmSync(dir, { recursive: true, force: true });
});

test("contentManifest strips leading components and sorts by path", () => {
  const entries = [
    { path: "package/b.js", type: "file", mode: 0o644, size: 1, data: Buffer.from("b") },
    { path: "package/", type: "dir", mode: 0o755, size: 0, data: null },
    { path: "package/a.js", type: "file", mode: 0o755, size: 1, data: Buffer.from("a") },
  ];
  const lines = contentManifest(entries, { stripComponents: 1 });
  assert.equal(lines.length, 2);
  assert.ok(lines[0].startsWith("a.js\tfile\t755\t1\t"));
  assert.ok(lines[1].startsWith("b.js\tfile\t644\t1\t"));
});
