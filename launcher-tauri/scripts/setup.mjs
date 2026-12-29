// Builds the setup: launcher-tauri/build/LumoraLauncher-<version>-setup.exe (npm run setup), on macOS the disk image
// LumoraLauncher-<version>.dmg with one app for Apple Silicon and Intel. The version is
// lumora.version of gradle.properties; the bundled Lumora jars have to be there (gradlew :launcher:stageBundled).
// `gradlew :launcher:setup` does both.
import { spawnSync } from "node:child_process";
import { copyFileSync, existsSync, mkdirSync, readFileSync, readdirSync, rmSync, statSync } from "node:fs";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";

const kinds = {
  win32: { bundles: "nsis", folder: ["release", "bundle", "nsis"], made: "-setup.exe", args: [] },
  // both targets in one app: "rustup target add aarch64-apple-darwin x86_64-apple-darwin"
  darwin: { bundles: "app,dmg", folder: ["universal-apple-darwin", "release", "bundle", "dmg"], made: ".dmg", args: ["--target", "universal-apple-darwin"] },
};
const kind = kinds[process.platform];
if (!kind) throw new Error("The setup can only be built on Windows and macOS");
const app = dirname(dirname(fileURLToPath(import.meta.url)));
const root = dirname(app);
const version = /^lumora\.version=(.+)$/m.exec(readFileSync(join(root, "gradle.properties"), "utf8"))?.[1].trim();
if (!version) throw new Error("lumora.version is missing in gradle.properties");
const bundled = join(app, "build", "bundled", "bundled-mods.json");
if (!existsSync(bundled)) throw new Error("The Lumora jars are missing: run gradlew :launcher:stageBundled first");
for (const jar of Object.keys(JSON.parse(readFileSync(bundled, "utf8")))) {
  if (!existsSync(join(dirname(bundled), jar))) throw new Error(`Bundled jar missing: ${jar}`);
}

const native = { win32: "lumora-e2ee-windows-x64.dll", darwin: "lumora-e2ee-macos.dylib" }[process.platform];
if (!(native in JSON.parse(readFileSync(bundled, "utf8")))) {
  throw new Error(`${native} is missing: put it into build/native (docs/BUILD.md), then gradlew :launcher:stageBundled`);
}

function run(args) {
  const r = spawnSync(process.execPath, args, { cwd: app, stdio: "inherit" });
  if (r.status !== 0) process.exit(r.status ?? 1);
}

run([join(app, "scripts", "licenses.mjs")]);
const out = join(app, "src-tauri", "target", ...kind.folder);
rmSync(out, { recursive: true, force: true });
const config = JSON.stringify({ version });
run([join(app, "node_modules", "@tauri-apps", "cli", "tauri.js"), "build", "--ci", ...kind.args, "--bundles", kind.bundles, "--config", "src-tauri/tauri.setup.conf.json", "--config", config]);

const made = readdirSync(out).filter((f) => f.endsWith(kind.made));
if (made.length !== 1) throw new Error(`Expected one setup in ${out}, found: ${made.join(", ") || "none"}`);
const dir = join(app, "build");
mkdirSync(dir, { recursive: true });
for (const f of readdirSync(dir)) if (f.startsWith("LumoraLauncher-") && f.endsWith(kind.made)) rmSync(join(dir, f));
const target = join(dir, `LumoraLauncher-${version}${kind.made}`);
copyFileSync(join(out, made[0]), target);
console.log(`Setup: ${target} (${Math.round(statSync(target).size / 1048576)} MB)`);
