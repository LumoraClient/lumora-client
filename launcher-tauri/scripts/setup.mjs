// Builds the setup: launcher-tauri/build/LumoraLauncher-<version>-setup.exe (npm run setup). The version is
// lumora.version of gradle.properties; the bundled Lumora jars have to be there (gradlew :launcher-app:stageBundled).
// `gradlew :launcher-app:tauriSetup` does both.
import { spawnSync } from "node:child_process";
import { copyFileSync, existsSync, mkdirSync, readFileSync, readdirSync, rmSync, statSync } from "node:fs";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";

const app = dirname(dirname(fileURLToPath(import.meta.url)));
const root = dirname(app);
const version = /^lumora\.version=(.+)$/m.exec(readFileSync(join(root, "gradle.properties"), "utf8"))?.[1].trim();
if (!version) throw new Error("lumora.version is missing in gradle.properties");
const bundled = join(root, "launcher-app", "build", "bundled", "bundled-mods.json");
if (!existsSync(bundled)) throw new Error("The Lumora jars are missing: run gradlew :launcher-app:stageBundled first");
for (const jar of Object.keys(JSON.parse(readFileSync(bundled, "utf8")))) {
  if (!existsSync(join(dirname(bundled), jar))) throw new Error(`Bundled jar missing: ${jar}`);
}

function run(args) {
  const r = spawnSync(process.execPath, args, { cwd: app, stdio: "inherit" });
  if (r.status !== 0) process.exit(r.status ?? 1);
}

run([join(app, "scripts", "licenses.mjs")]);
const out = join(app, "src-tauri", "target", "release", "bundle", "nsis");
rmSync(out, { recursive: true, force: true });
const config = JSON.stringify({ version });
run([join(app, "node_modules", "@tauri-apps", "cli", "tauri.js"), "build", "--ci", "--bundles", "nsis", "--config", "src-tauri/tauri.setup.conf.json", "--config", config]);

const made = readdirSync(out).filter((f) => f.endsWith("-setup.exe"));
if (made.length !== 1) throw new Error(`Expected one setup in ${out}, found: ${made.join(", ") || "none"}`);
const dir = join(app, "build");
mkdirSync(dir, { recursive: true });
for (const f of readdirSync(dir)) if (/^LumoraLauncher-.*-setup\.exe$/.test(f)) rmSync(join(dir, f));
const target = join(dir, `LumoraLauncher-${version}-setup.exe`);
copyFileSync(join(out, made[0]), target);
console.log(`Setup: ${target} (${Math.round(statSync(target).size / 1048576)} MB)`);
