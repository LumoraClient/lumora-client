// Builds the setup: launcher-tauri/build/LumoraLauncher-<version>-setup.exe (npm run setup), on macOS the disk image
// LumoraLauncher-<version>.dmg with one app for Apple Silicon and Intel, on Linux (x64) LumoraLauncher-<version>.AppImage
// and LumoraLauncher-<version>.deb; both need the libraries of the system they were built on or newer. The version is
// lumora.version of gradle.properties; the bundled Lumora jars have to be there (gradlew :launcher:stageBundled).
// `gradlew :launcher:setup` does both.
import { spawnSync } from "node:child_process";
import { copyFileSync, existsSync, mkdirSync, readFileSync, readdirSync, rmSync, statSync } from "node:fs";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";

const kinds = {
  win32: { bundles: "nsis", folder: ["release", "bundle"], made: { nsis: "-setup.exe" }, args: [] },
  // both targets in one app: "rustup target add aarch64-apple-darwin x86_64-apple-darwin"
  darwin: { bundles: "app,dmg", folder: ["universal-apple-darwin", "release", "bundle"], made: { dmg: ".dmg" }, args: ["--target", "universal-apple-darwin"] },
  linux: { bundles: "appimage,deb", folder: ["release", "bundle"], made: { appimage: ".AppImage", deb: ".deb" }, args: [] },
};
const kind = kinds[process.platform];
if (!kind) throw new Error("The setup can only be built on Windows, macOS and Linux");
const app = dirname(dirname(fileURLToPath(import.meta.url)));
const root = dirname(app);
const version = /^lumora\.version=(.+)$/m.exec(readFileSync(join(root, "gradle.properties"), "utf8"))?.[1].trim();
if (!version) throw new Error("lumora.version is missing in gradle.properties");
const bundled = join(app, "build", "bundled", "bundled-mods.json");
if (!existsSync(bundled)) throw new Error("The Lumora jars are missing: run gradlew :launcher:stageBundled first");
for (const jar of Object.keys(JSON.parse(readFileSync(bundled, "utf8")))) {
  if (!existsSync(join(dirname(bundled), jar))) throw new Error(`Bundled jar missing: ${jar}`);
}

// Linux has none: there is no safe place for the keys yet
const native = { win32: "lumora-e2ee-windows-x64.dll", darwin: "lumora-e2ee-macos.dylib" }[process.platform];
if (native && !(native in JSON.parse(readFileSync(bundled, "utf8")))) {
  throw new Error(`${native} is missing: put it into build/native (docs/BUILD.md), then gradlew :launcher:stageBundled`);
}

function run(args) {
  const r = spawnSync(process.execPath, args, { cwd: app, stdio: "inherit" });
  if (r.status !== 0) process.exit(r.status ?? 1);
}

run([join(app, "scripts", "licenses.mjs")]);
const out = join(app, "src-tauri", "target", ...kind.folder);
for (const folder of Object.keys(kind.made)) rmSync(join(out, folder), { recursive: true, force: true });
const config = JSON.stringify({ version });
run([join(app, "node_modules", "@tauri-apps", "cli", "tauri.js"), "build", "--ci", ...kind.args, "--bundles", kind.bundles, "--config", "src-tauri/tauri.setup.conf.json", "--config", config]);

const dir = join(app, "build");
mkdirSync(dir, { recursive: true });
for (const [folder, ending] of Object.entries(kind.made)) {
  const made = readdirSync(join(out, folder)).filter((f) => f.endsWith(ending));
  if (made.length !== 1) throw new Error(`Expected one ${ending} in ${join(out, folder)}, found: ${made.join(", ") || "none"}`);
  for (const f of readdirSync(dir)) if (f.startsWith("LumoraLauncher-") && f.endsWith(ending)) rmSync(join(dir, f));
  const target = join(dir, `LumoraLauncher-${version}${ending}`);
  copyFileSync(join(out, folder, made[0]), target);
  console.log(`Setup: ${target} (${Math.round(statSync(target).size / 1048576)} MB)`);
}
