// Run npm without going through a shell where possible (avoids Node's DEP0190 warning on Windows,
// where npm is a .cmd shim): `node <npm-cli.js> ...` on Windows, plain `npm ...` elsewhere.
import fs from "node:fs";
import path from "node:path";
import { execFileSync } from "node:child_process";

function invocation() {
  if (process.platform !== "win32") return { cmd: "npm", pre: [], shell: false };
  const candidates = [
    process.env.npm_execpath,
    path.join(path.dirname(process.execPath), "node_modules", "npm", "bin", "npm-cli.js"),
  ].filter(Boolean);
  const cli = candidates.find((p) => p.endsWith("npm-cli.js") && fs.existsSync(p));
  return cli ? { cmd: process.execPath, pre: [cli], shell: false } : { cmd: "npm.cmd", pre: [], shell: true };
}

/** Run npm and return its stdout (stderr is passed through). */
export function npmOutput(args, opts = {}) {
  const { cmd, pre, shell } = invocation();
  return execFileSync(cmd, [...pre, ...args], { stdio: ["ignore", "pipe", "inherit"], encoding: "utf8", shell, ...opts });
}

/** Run npm with inherited stdio. */
export function npmRun(args, opts = {}) {
  const { cmd, pre, shell } = invocation();
  execFileSync(cmd, [...pre, ...args], { stdio: "inherit", shell, ...opts });
}
