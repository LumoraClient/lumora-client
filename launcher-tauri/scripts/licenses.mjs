// Collects the licences shipped with the setup into build/licenses: the project's own texts and notices plus the
// licence files of every Rust crate in the launcher and of the npm packages in its page (from the local package
// folders, nothing is downloaded). Identical texts appear once with all their packages.
import { execFileSync } from "node:child_process";
import { cpSync, existsSync, mkdirSync, readdirSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";

const app = dirname(dirname(fileURLToPath(import.meta.url)));
const root = dirname(app);
const out = join(app, "build", "licenses");
const LICENSE = /^(licen[cs]e|copying|notice|copyright|unlicense)/i;

/** Crates that end up in the launcher of this system: normal dependencies, no build scripts or tests. */
function crates() {
  const targets = { darwin: ["aarch64-apple-darwin", "x86_64-apple-darwin"], linux: ["x86_64-unknown-linux-gnu"] }[process.platform] ?? ["x86_64-pc-windows-msvc"];
  const args = ["metadata", "--format-version", "1", "--locked", ...targets.flatMap((t) => ["--filter-platform", t]), "--manifest-path", join(app, "src-tauri", "Cargo.toml")];
  const m = JSON.parse(execFileSync("cargo", args, { maxBuffer: 256 * 1024 * 1024, encoding: "utf8" }));
  const nodes = new Map(m.resolve.nodes.map((n) => [n.id, n]));
  const packages = new Map(m.packages.map((p) => [p.id, p]));
  const seen = new Set();
  const todo = [m.resolve.root];
  while (todo.length) {
    const id = todo.pop();
    if (seen.has(id)) continue;
    seen.add(id);
    for (const d of nodes.get(id).deps) if (d.dep_kinds.some((k) => k.kind === null)) todo.push(d.pkg);
  }
  for (const own of m.workspace_members) seen.delete(own);
  return [...seen].map((id) => {
    const p = packages.get(id);
    return { name: p.name, version: p.version, license: p.license ?? "", from: p.repository ?? "", dir: dirname(p.manifest_path) };
  });
}

/** Packages whose code or fonts are in the built page. */
function npm() {
  const names = ["svelte", "@tauri-apps/api", "@fontsource/inter"];
  return names.map((n) => {
    const dir = join(app, "node_modules", n);
    const p = JSON.parse(readFileSync(join(dir, "package.json"), "utf8"));
    return { name: n, version: p.version, license: p.license ?? "", from: p.repository?.url ?? "", dir };
  });
}

const all = [...crates(), ...npm()].sort((a, b) => a.name.localeCompare(b.name) || a.version.localeCompare(b.version));
const texts = new Map();
for (const p of all) {
  for (const f of readdirSync(p.dir, { withFileTypes: true }).filter((f) => f.isFile() && LICENSE.test(f.name))) {
    const text = readFileSync(join(p.dir, f.name), "utf8").replaceAll("\r\n", "\n").trim();
    if (text) texts.set(text, [...(texts.get(text) ?? []), `${p.name} ${p.version}`]);
  }
}

rmSync(out, { recursive: true, force: true });
mkdirSync(out, { recursive: true });
cpSync(join(root, "LICENSE"), join(out, "LICENSE-GPL-3.0.txt"));
cpSync(join(root, "docs", "THIRD_PARTY_NOTICES.md"), join(out, "THIRD_PARTY_NOTICES.txt"));
for (const f of readdirSync(join(root, "packaging", "licenses"))) cpSync(join(root, "packaging", "licenses", f), join(out, f));
cpSync(join(app, "resources", "fonts", "OFL-Silkscreen.txt"), join(out, "OFL-Silkscreen.txt"));
// the page shows the emoji of the client
const emoji = join(root, "lumora-core", "src", "main", "resources", "assets", "lumora", "emoji");
cpSync(join(emoji, "NOTICE.txt"), join(out, "Emoji-NOTICE.txt"));
for (const f of readdirSync(emoji).filter((f) => f.startsWith("LICENSE-"))) cpSync(join(emoji, f), join(out, f));

const line = "=".repeat(78);
const list = all.map((p) => `${p.name} ${p.version}  -  ${p.license || "see text"}${p.from ? `  -  ${p.from}` : ""}`).join("\n");
const body = [...texts].map(([text, names]) => `${line}\n${[...new Set(names)].join(", ")}\n${line}\n\n${text}`).join("\n\n\n");
writeFileSync(join(out, "THIRD_PARTY_LAUNCHER.txt"), `Libraries in the Lumora Launcher\n\n${list}\n\n\n${body}\n`);
const without = all.filter((p) => !p.license && !existsSync(join(p.dir, "LICENSE")));
if (without.length) throw new Error(`No licence known for: ${without.map((p) => p.name).join(", ")}`);
console.log(`Licences: ${all.length} packages, ${texts.size} texts`);
