// Minimal, dependency-free tar.gz helpers for the DSHN env-pack scripts.
//
// Writer: deterministic POSIX ustar + PAX ("x" path records) with fixed uid/gid/owner,
// a caller-supplied mtime, byte-wise sorted entries and exact 0755/0644 modes, so the
// same input tree and mtime always produce a byte-identical archive.
// Reader: enough of ustar/PAX/GNU to read npm tarballs and our own archives.
import fs from "node:fs";
import path from "node:path";
import zlib from "node:zlib";
import crypto from "node:crypto";

/** Locale-independent order (UTF-16 code units), unlike localeCompare. */
export function byteOrder(a, b) {
  return a < b ? -1 : a > b ? 1 : 0;
}

function paxRecord(key, value) {
  const payload = ` ${key}=${value}\n`;
  let len = Buffer.byteLength(payload) + 1;
  for (;;) {
    const line = `${len}${payload}`;
    const byteLen = Buffer.byteLength(line);
    if (byteLen === len) return Buffer.from(line, "utf8");
    len = byteLen;
  }
}

function header(nameStr, mode, size, typeChar, mtimeSec) {
  const hdr = Buffer.alloc(512, 0);
  const nameBytes = Buffer.from(nameStr, "utf8");
  // Long or non-ASCII names are carried by a preceding PAX "path" record; the ustar
  // name field only holds a truncated placeholder then.
  nameBytes.subarray(0, 100).copy(hdr, 0);
  hdr.write(mode.toString(8).padStart(7, "0") + "\0", 100, 8, "ascii");
  hdr.write("0000000\0", 108, 8, "ascii");
  hdr.write("0000000\0", 116, 8, "ascii");
  hdr.write(size.toString(8).padStart(11, "0") + "\0", 124, 12, "ascii");
  hdr.write(mtimeSec.toString(8).padStart(11, "0") + "\0", 136, 12, "ascii");
  hdr.fill(0x20, 148, 156);
  hdr[156] = typeChar.charCodeAt(0);
  hdr.write("ustar\0", 257, 6, "ascii");
  hdr.write("00", 263, 2, "ascii");
  hdr.write("root", 265, 4, "ascii");
  hdr.write("root", 297, 4, "ascii");
  let sum = 0;
  for (let i = 0; i < 512; i++) sum += hdr[i];
  hdr.write(sum.toString(8).padStart(6, "0") + "\0 ", 148, 8, "ascii");
  return hdr;
}

const ZERO = Buffer.alloc(512, 0);

/**
 * Pack `rootDir` into a deterministic .tar.gz at `outFile`.
 * @param {object} o
 * @param {string} o.rootDir directory whose contents become the archive root
 * @param {string} o.outFile output path
 * @param {number} o.mtime fixed mtime (seconds) for every entry
 * @param {(rel: string, abs: string) => boolean} o.isExecutable decides 0755 vs 0644 for files
 * @returns {Promise<{sha256: string, sizeBytes: number, dirs: number, files: number, rawBytes: number}>}
 */
export function packDeterministicTarGz({ rootDir, outFile, mtime, isExecutable }) {
  if (!Number.isInteger(mtime) || mtime < 0) throw new Error(`invalid mtime ${mtime}`);
  fs.mkdirSync(path.dirname(outFile), { recursive: true });
  return new Promise((resolve, reject) => {
    const hash = crypto.createHash("sha256");
    let sizeBytes = 0;
    let dirs = 0;
    let files = 0;
    let rawBytes = 0;
    // Node's gzip writes MTIME=0 and a fixed OS byte, so the wrapper is deterministic too.
    const gzip = zlib.createGzip({ level: 9 });
    const out = fs.createWriteStream(outFile);
    gzip.on("data", (chunk) => {
      hash.update(chunk);
      sizeBytes += chunk.length;
    });
    gzip.on("error", reject);
    out.on("error", reject);
    out.on("finish", () => resolve({ sha256: hash.digest("hex"), sizeBytes, dirs, files, rawBytes }));
    gzip.pipe(out);

    const padded = (buf) => {
      gzip.write(buf);
      const rem = buf.length % 512;
      if (rem !== 0) gzip.write(ZERO.subarray(0, 512 - rem));
    };
    const needsPax = (name) => Buffer.byteLength(name, "utf8") > 100 || /[^\x20-\x7e]/.test(name);

    const walk = (absDir, relPrefix) => {
      const entries = fs.readdirSync(absDir, { withFileTypes: true }).sort((a, b) => byteOrder(a.name, b.name));
      for (const ent of entries) {
        const abs = path.join(absDir, ent.name);
        const rel = relPrefix ? `${relPrefix}/${ent.name}` : ent.name;
        if (ent.isDirectory()) {
          const dirName = rel + "/";
          if (needsPax(dirName)) {
            const pax = paxRecord("path", dirName);
            gzip.write(header(`PaxHeaders/${ent.name}`.slice(0, 99), 0o644, pax.length, "x", mtime));
            padded(pax);
          }
          gzip.write(header(dirName, 0o755, 0, "5", mtime));
          dirs++;
          walk(abs, rel);
        } else if (ent.isFile()) {
          const data = fs.readFileSync(abs);
          const mode = isExecutable(rel, abs) ? 0o755 : 0o644;
          if (needsPax(rel)) {
            const pax = paxRecord("path", rel);
            gzip.write(header(`PaxHeaders/${ent.name}`.slice(0, 99), 0o644, pax.length, "x", mtime));
            padded(pax);
          }
          gzip.write(header(rel, mode, data.length, "0", mtime));
          if (data.length > 0) padded(data);
          files++;
          rawBytes += data.length;
        }
        // Symlinks and other node types are intentionally not packed.
      }
    };

    try {
      walk(rootDir, "");
      gzip.end(Buffer.alloc(1024, 0));
    } catch (e) {
      reject(e);
    }
  });
}

function parseOctal(buf, start, len) {
  const s = buf.toString("ascii", start, start + len).replace(/\0.*$/, "").trim();
  return s ? parseInt(s, 8) : 0;
}

function parsePax(buf) {
  const out = {};
  let i = 0;
  while (i < buf.length) {
    const sp = buf.indexOf(0x20, i);
    if (sp < 0) break;
    const len = parseInt(buf.toString("ascii", i, sp), 10);
    if (!len) break;
    const rec = buf.toString("utf8", sp + 1, i + len - 1);
    const eq = rec.indexOf("=");
    if (eq > 0) out[rec.slice(0, eq)] = rec.slice(eq + 1);
    i += len;
  }
  return out;
}

/**
 * Read every entry of a .tar.gz (or plain .tar) file.
 * @returns {{path: string, type: "file"|"dir"|"symlink"|"other", mode: number, size: number, data: Buffer|null, linkname: string}[]}
 */
export function readTarGz(file) {
  let buf = fs.readFileSync(file);
  if (buf[0] === 0x1f && buf[1] === 0x8b) buf = zlib.gunzipSync(buf, { maxOutputLength: 2 ** 32 - 1 });
  const entries = [];
  let off = 0;
  let pax = null;
  let longName = null;
  while (off + 512 <= buf.length) {
    const h = buf.subarray(off, off + 512);
    if (h.every((b) => b === 0)) break;
    const size = parseOctal(h, 124, 12);
    const type = String.fromCharCode(h[156] || 0x30);
    const dataStart = off + 512;
    const data = buf.subarray(dataStart, dataStart + size);
    off = dataStart + Math.ceil(size / 512) * 512;
    if (type === "x") { pax = parsePax(data); continue; }
    if (type === "g") continue;
    if (type === "L") { longName = data.toString("utf8").replace(/\0+$/, ""); continue; }
    let name = h.toString("utf8", 0, 100).replace(/\0.*$/s, "");
    const prefix = h.toString("utf8", 345, 500).replace(/\0.*$/s, "");
    if (prefix) name = `${prefix}/${name}`;
    if (longName) name = longName;
    if (pax?.path) name = pax.path;
    const linkname = pax?.linkpath ?? h.toString("utf8", 157, 257).replace(/\0.*$/s, "");
    pax = null;
    longName = null;
    const mode = parseOctal(h, 100, 8) & 0o7777;
    const kind = type === "0" || type === "\0" || type === "7" ? "file" : type === "5" ? "dir" : type === "2" ? "symlink" : "other";
    entries.push({ path: name, type: kind, mode, size, data: kind === "file" ? Buffer.from(data) : null, linkname });
  }
  return entries;
}

/**
 * Content manifest, independent of tar/gzip encoding details: one tab-separated line per entry,
 * "<path>\tfile\t<mode>\t<size>\t<sha256>", "<path>\tdir" or "<path>\tsymlink\t<target>", sorted by path.
 */
export function contentManifest(entries, { stripComponents = 0 } = {}) {
  const rows = [];
  for (const e of entries) {
    let p = e.path.replace(/\/+$/, "");
    if (stripComponents > 0) {
      const parts = p.split("/");
      if (parts.length <= stripComponents) continue;
      p = parts.slice(stripComponents).join("/");
    }
    if (e.type === "file") {
      const sha = crypto.createHash("sha256").update(e.data).digest("hex");
      rows.push([p, `${p}\tfile\t${(e.mode & 0o777).toString(8)}\t${e.size}\t${sha}`]);
    } else if (e.type === "dir") {
      rows.push([p, `${p}\tdir`]);
    } else if (e.type === "symlink") {
      rows.push([p, `${p}\tsymlink\t${e.linkname}`]);
    }
  }
  return rows.sort((a, b) => byteOrder(a[0], b[0])).map((r) => r[1]);
}

/** Extract a .tgz (npm pack output) into destDir, dropping the first `strip` path components. */
export function extractTarGz(file, destDir, { strip = 0 } = {}) {
  const entries = readTarGz(file);
  const root = path.resolve(destDir);
  for (const e of entries) {
    const parts = e.path.split("/").filter(Boolean);
    if (parts.length <= strip) continue;
    const rel = parts.slice(strip);
    if (rel.some((p) => p === ".." || p === ".")) throw new Error(`unsafe path in archive: ${e.path}`);
    const target = path.resolve(root, ...rel);
    if (!target.startsWith(root + path.sep)) throw new Error(`path escapes destination: ${e.path}`);
    if (e.type === "dir") fs.mkdirSync(target, { recursive: true });
    else if (e.type === "file") {
      fs.mkdirSync(path.dirname(target), { recursive: true });
      fs.writeFileSync(target, e.data, { mode: e.mode & 0o777 || 0o644 });
    }
    // npm tarballs carry no symlinks; anything else is ignored on purpose.
  }
  return entries.length;
}

export function sha256File(file) {
  return crypto.createHash("sha256").update(fs.readFileSync(file)).digest("hex");
}

/** "sha512-<base64>" npm integrity check for a file. */
export function verifyIntegrity(file, integrity) {
  const m = /^sha512-(.+)$/.exec(integrity ?? "");
  if (!m) throw new Error(`unsupported integrity string: ${integrity}`);
  const actual = crypto.createHash("sha512").update(fs.readFileSync(file)).digest("base64");
  if (actual !== m[1]) throw new Error(`integrity mismatch for ${file}: expected ${integrity}, got sha512-${actual}`);
}
