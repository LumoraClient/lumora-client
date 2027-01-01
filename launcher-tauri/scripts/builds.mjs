// Lumora builds on the release server (docs/BUILD_UPDATES.md): publish and manage.
//
//   node scripts/builds.mjs publish --channel snapshot|production [--description text] [--notes file.md]
//        [--min-launcher version]                                             older launchers do not install it
//        A snapshot goes to the open one and keeps its id; a new one starts only after that version was released.
//   node scripts/builds.mjs promote <snapshot build id> [--notes file.md]     the tested files as a production draft
//   node scripts/builds.mjs status <channel>/<id> active|deprecated|withdrawn|blocked|archived
//   node scripts/builds.mjs recommend <channel>/<id>                          an older one: central rollback
//   node scripts/builds.mjs texts <channel>/<id> [--description text] [--notes file.md] [--bug text]...
//   node scripts/builds.mjs list [--channel ...]
//   node scripts/builds.mjs natives                                           the encryption library of this commit
//        from GitHub to build/native, for `gradlew :launcher:stageBundled`; no computer can build it for all systems.
//        Needs the GitHub CLI (gh), signed in, and a finished run of the workflow `build`.
//
// The launcher itself, from build/release (`gradlew :launcher:releaseDist`, signed with the release key):
//   node scripts/builds.mjs collect                                           puts the setups that GitHub built from this
//        commit for Windows, macOS and Linux into build/release-<version>, with one SHA256SUMS.txt. Sign that one with
//        packaging/SignRelease.java (docs/RELEASE.md). Needs gh and green runs of `build`, `macos` and `linux`.
//   node scripts/builds.mjs launcher [--notes file.md] [--prerelease]         uploads it as a draft
//   node scripts/builds.mjs launcher-status <version> active|withdrawn
//   node scripts/builds.mjs launcher-list
//
// The jars come from `gradlew :launcher:stageBundled`. Secrets are only read, never printed:
//   token  LUMORA_RELEASE_TOKEN or --token-file <file>
//   key    LUMORA_BUILD_KEY (base64) or --key <file>; production defaults to ~/.lumora-signing/release-ed25519.key
import { execFileSync } from "node:child_process";
import { createHash, createPrivateKey, createPublicKey, randomInt, sign, verify } from "node:crypto";
import { copyFileSync, existsSync, mkdirSync, mkdtempSync, readdirSync, readFileSync, renameSync, rmSync, statSync, writeFileSync } from "node:fs";
import { homedir, tmpdir } from "node:os";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";

const app = dirname(dirname(fileURLToPath(import.meta.url)));
const root = dirname(app);
const [command, ...rest] = process.argv.slice(2);
const words = [];
const options = {};
for (let i = 0; i < rest.length; i++) {
  if (rest[i] === "--allow-dirty" || rest[i] === "--prerelease") options[rest[i].slice(2)] = true;
  else if (rest[i].startsWith("--")) (options[rest[i].slice(2)] ??= []).push(rest[++i]);
  else words.push(rest[i]);
}
const option = (name) => options[name]?.at(-1);
const server = (option("server") ?? process.env.LUMORA_RELEASE_SERVER ?? "https://lumora.jardateien.de/api/v1").replace(/\/$/, "");
const local = /^http:\/\/(127\.0\.0\.1|localhost)(:|\/)/.test(server);
if (!server.startsWith("https://") && !local) fail("The release server needs https");

function fail(text) {
  console.error(text);
  process.exit(1);
}

function token() {
  const t = process.env.LUMORA_RELEASE_TOKEN ?? (option("token-file") && readFileSync(option("token-file"), "utf8"));
  return t?.trim() || fail("No token: LUMORA_RELEASE_TOKEN or --token-file");
}

async function call(method, path, body, raw) {
  const headers = { Authorization: `Bearer ${token()}` };
  const r = await fetch(`${server}/${path}`, { method, headers, body: raw ?? (body && JSON.stringify(body)), redirect: "error" });
  if (r.ok) return r.status === 204 ? null : r.json();
  const text = await r.text();
  let code = "";
  try {
    code = JSON.parse(text).error;
  } catch {
    // no JSON: the status says enough
  }
  fail(`${method} ${path}: HTTP ${r.status} ${code}`);
}

function property(name) {
  const line = readFileSync(join(root, "gradle.properties"), "utf8").split(/\r?\n/).find((l) => l.startsWith(`${name}=`));
  return line?.slice(name.length + 1).trim() ?? fail(`${name} is missing in gradle.properties`);
}

const git = (...args) => execFileSync("git", args, { cwd: root, encoding: "utf8" }).trim();
const b64 = (text) => Buffer.from(text.trim(), "base64");

function texts() {
  const o = {};
  if (option("description") !== undefined) o.description = option("description");
  if (option("notes")) o.notes = readFileSync(option("notes"), "utf8").trim();
  if (options.bug) o.knownBugs = options.bug.filter(Boolean);
  return o;
}

/** Signs a manifest with the key of its channel and checks it against the public key the launchers have. */
function signed(manifest) {
  const production = manifest.channel === "production";
  const file = option("key") ?? (production && !process.env.LUMORA_BUILD_KEY ? join(homedir(), ".lumora-signing", "release-ed25519.key") : null);
  const text = file ? (existsSync(file) ? readFileSync(file, "utf8") : fail(`Signing key not found: ${file}`)) : process.env.LUMORA_BUILD_KEY;
  if (!text) fail("No signing key: LUMORA_BUILD_KEY or --key");
  const key = createPrivateKey({ key: b64(text), format: "der", type: "pkcs8" });
  const bytes = Buffer.from(JSON.stringify(manifest));
  const signature = sign(null, bytes, key);
  if (!local && !trusted(manifest.channel).some((k) => verify(null, bytes, k, signature))) fail(`This key is not one the launcher accepts for ${manifest.channel}`);
  return { manifest: bytes.toString("base64"), signature: signature.toString("base64") };
}

function trusted(channel) {
  const lines = readFileSync(join(app, "resources", channel === "production" ? "update-key.pub" : "snapshot-keys.pub"), "utf8").split(/\r?\n/);
  return lines.filter((l) => l.trim() && !l.startsWith("#")).map((l) => createPublicKey({ key: b64(l), format: "der", type: "spki" }));
}

/** The encryption library (crates/lumora-e2ee-jni) for each system, as the launcher asks for it (lumora-builds, PLATFORM). */
const NATIVES = { "lumora-e2ee-windows-x64.dll": "windows-x64", "lumora-e2ee-macos.dylib": "macos", "lumora-e2ee-linux-x64.so": "linux-x64" };

/** Next to the libraries: the commit they were built from. */
const NATIVES_COMMIT = "COMMIT.txt";

/** The library of an earlier commit would go out unnoticed otherwise: `natives` was run before, or stageBundled was not after it. */
function nativesOfCommit(list) {
  const dir = join(app, "build", "native");
  const marked = join(dir, NATIVES_COMMIT);
  const commit = existsSync(marked) ? readFileSync(marked, "utf8").trim() : "an unknown commit";
  if (commit !== git("rev-parse", "HEAD")) fail(`The encryption library is from ${commit}: run builds.mjs natives and :launcher:stageBundled again`);
  for (const f of list.filter((f) => NATIVES[f.path])) {
    const hash = createHash("sha256").update(readFileSync(join(dir, f.path))).digest("hex");
    if (hash !== f.sha256) fail(`${f.path} is not the staged one: run :launcher:stageBundled again`);
  }
}

/** A build without the library would leave its players without encryption, unnoticed. */
function withNatives(list) {
  for (const [name, platform] of Object.entries(NATIVES)) {
    const there = list.some((f) => f.path === name && f.platform === platform);
    if (!there) fail(`${name} is missing: every build needs the encryption library (builds.mjs natives)`);
  }
  return list;
}

/** The staged jars with what needs them: Minecraft versions (one jar may serve several) and mod loader variant. */
function files() {
  const dir = join(app, "build", "bundled");
  const index = join(dir, "bundled-mods.json");
  if (!existsSync(index)) fail("The Lumora jars are missing: run gradlew :launcher:stageBundled first");
  const catalog = JSON.parse(readFileSync(join(app, "resources", "profiles.json"), "utf8"));
  const usedBy = {};
  for (const p of catalog.profiles) {
    for (const id of p.mods) {
      const name = catalog.artifacts.find((a) => a.id === id)?.fileName ?? fail(`Unknown artifact ${id}`);
      (usedBy[name] ??= []).push(p.minecraftVersion);
    }
  }
  return Object.entries(JSON.parse(readFileSync(index, "utf8"))).map(([name, sha512]) => {
    const file = join(dir, name);
    const data = readFileSync(file);
    if (createHash("sha512").update(data).digest("hex") !== sha512) fail(`${name} does not match bundled-mods.json`);
    const entry = { path: name, sha256: createHash("sha256").update(data).digest("hex"), size: statSync(file).size, type: "client" };
    if (NATIVES[name]) return { file, entry: { ...entry, type: "native", platform: NATIVES[name] } };
    if (!name.endsWith(".jar")) fail(`Unknown file ${name} in ${dir}`);
    const variant = /^lumora-client-mc(.+)-(fabric|forge)\.jar$/.exec(name);
    if (variant) return { file, entry: { ...entry, minecraft: [variant[1]], loader: variant[2] } };
    if (name.startsWith("lumora-client-")) return { file, entry: { ...entry, minecraft: usedBy[name] ?? fail(`No profile uses ${name}`) } };
    return { file, entry: { ...entry, type: name === "lumora-loader.jar" ? "loader" : "addon" } };
  });
}

function manifest(channel, buildId, buildNumber, list) {
  return {
    manifestVersion: 1,
    channel,
    buildId,
    buildNumber,
    version: property("lumora.version"),
    commit: git("rev-parse", "HEAD"),
    created: new Date().toISOString(),
    ...(option("min-launcher") && { minLauncherVersion: option("min-launcher") }),
    dataSchemaVersion: Number(property("lumora.dataSchemaVersion")),
    minecraftVersions: [...new Set(list.filter((f) => !f.loader).flatMap((f) => f.minecraft ?? []))],
    files: list,
  };
}

const randomId = () => Array.from({ length: 6 }, () => "abcdefghijklmnopqrstuvwxyz0123456789"[randomInt(36)]).join("");

async function register(m) {
  const b = await call("POST", "admin/builds", { ...signed(m), ...texts() });
  console.log(`${m.channel}/${m.buildId} (#${m.buildNumber}, ${m.files.length} files): ${b.status}`);
  if (b.status === "draft") console.log(`Release it with: node scripts/builds.mjs status ${m.channel}/${m.buildId} active`);
}

/** The id of the open snapshot; a new one if its version was released. */
async function snapshotId() {
  const r = await fetch(`${server}/admin/snapshot`, { headers: { Authorization: `Bearer ${token()}` }, redirect: "error" });
  if (r.ok) return (await r.json()).buildId ?? randomId();
  return r.status === 404 ? randomId() : fail(`GET admin/snapshot: HTTP ${r.status}`); // 404: a server without this
}

async function publish() {
  const channel = option("channel");
  if (channel !== "snapshot" && channel !== "production") fail("--channel snapshot or production");
  if (git("status", "--porcelain", "--untracked-files=no") && !options["allow-dirty"]) fail("There are uncommitted changes: a build has to match its commit");
  if (git("rev-parse", "--is-shallow-repository") === "true") fail("The whole history is needed for the build number");
  const list = files();
  nativesOfCommit(withNatives(list.map((f) => f.entry)));
  const number = Number(git("rev-list", "--count", "HEAD"));
  const m = manifest(channel, channel === "production" ? property("lumora.version") : await snapshotId(), number, list.map((f) => f.entry));
  signed(m); // a missing key ends this before anything is uploaded
  await upload(list.map((f) => ({ file: f.file, sha256: f.entry.sha256, size: f.entry.size })));
  await register(m);
}

/** Uploads what the server does not have yet. */
async function upload(list) {
  const { missing } = await call("POST", "admin/files/missing", { sha256: list.map((f) => f.sha256) });
  const files = list.filter((f) => missing.includes(f.sha256));
  console.log(`Uploading ${files.length} of ${list.length} files (${(files.reduce((s, f) => s + f.size, 0) / 1048576).toFixed(1)} MB)`);
  for (const f of files) await call("PUT", `admin/files/${f.sha256}`, null, readFileSync(f.file));
}

/** The files of the launcher a player downloads: for Windows, macOS and Linux. */
const packages = (version) => ["-setup.exe", ".dmg", ".AppImage", ".deb"].map((ending) => `LumoraLauncher-${version}${ending}`);

/** The setup and the packages for the other systems with the signed list that the GitHub release has too. */
async function launcher() {
  const dir = option("release-dir") ?? join(root, "build", "release");
  const read = (name) => (existsSync(join(dir, name)) ? readFileSync(join(dir, name)) : fail(`${name} is missing: run gradlew :launcher:releaseDist with the release key first`));
  const version = property("lumora.version");
  const sums = read("SHA256SUMS.txt");
  const signature = read("SHA256SUMS.txt.sig").toString().trim();
  if (!local && !trusted("production").some((k) => verify(null, sums, k, b64(signature)))) fail("The signature of SHA256SUMS.txt is not valid");
  const list = [];
  for (const line of sums.toString().split("\n")) {
    const [sha256, name] = line.trim().split(/\s+/);
    if (!packages(version).includes(name)) continue;
    const data = read(name);
    if (createHash("sha256").update(data).digest("hex") !== sha256) fail(`${name} does not match SHA256SUMS.txt`);
    list.push({ file: join(dir, name), sha256, size: data.length });
  }
  if (!list.length) fail(`SHA256SUMS.txt has no launcher ${version}`);
  await upload(list);
  const notes = option("notes") ? readFileSync(option("notes"), "utf8").trim() : "";
  await call("POST", "admin/launcher", { version, prerelease: !!options.prerelease, notes, sums: sums.toString("base64"), signature });
  console.log(`Launcher ${version}: draft. Release it with: node scripts/builds.mjs launcher-status ${version} active`);
}

async function launcherList() {
  for (const r of (await call("GET", "launcher")).releases) console.log(`${r.version}  ${r.status}${r.prerelease ? "  pre-release" : ""}  ${r.files.map((f) => f.name).join(", ")}`);
}

/** The same files as a tested snapshot, signed again as production; nothing is uploaded. */
async function promote(id) {
  const s = await call("GET", `builds/snapshot/${encodeURIComponent(id)}/manifest`);
  const bytes = Buffer.from(s.manifest, "base64");
  if (!local && !trusted("snapshot").some((k) => verify(null, bytes, k, Buffer.from(s.signature, "base64")))) fail("The signature of the snapshot is not valid");
  const m = JSON.parse(bytes.toString());
  withNatives(m.files);
  await register({ ...m, channel: "production", buildId: m.version, created: new Date().toISOString() });
}

const gh = (...args) => execFileSync("gh", args, { cwd: root, encoding: "utf8", maxBuffer: 1 << 24 });

/** The newest successful run of each of these workflows for exactly this commit. */
function runsOf(commit, ...workflows) {
  const query = `repos/{owner}/{repo}/actions/runs?head_sha=${commit}&status=success&per_page=100`;
  const runs = JSON.parse(gh("api", query)).workflow_runs;
  return workflows.map((name) => {
    // a pull request may come from elsewhere
    const run = runs.find((r) => r.name === name && r.head_sha === commit && ["push", "workflow_dispatch"].includes(r.event));
    return run ?? fail(`No successful run of the workflow "${name}" for ${commit}`);
  });
}

/** The files of a release, all from the same commit. Nothing is signed or uploaded. */
function collect() {
  const version = property("lumora.version");
  const [build, macos, linux] = runsOf(git("rev-parse", "HEAD"), "build", "macos", "linux");
  const hash = (file) => createHash("sha256").update(readFileSync(file)).digest("hex");
  const fresh = mkdtempSync(join(tmpdir(), "lumora-release-"));
  const load = (run, name) => {
    const dir = join(fresh, name);
    gh("run", "download", String(run.id), "--name", name, "--dir", dir);
    return dir;
  };
  const windows = load(build, "lumora-launcher-setup");
  const list = new Map();
  for (const line of readFileSync(join(windows, "SHA256SUMS.txt"), "utf8").trim().split(/\r?\n/)) {
    const [sha256, name] = line.trim().split(/\s+/);
    if (hash(join(windows, name)) !== sha256) fail(`${name} does not match SHA256SUMS.txt`);
    list.set(name, join(windows, name));
  }
  for (const dir of [load(macos, "lumora-launcher-macos"), load(linux, "lumora-launcher-linux")]) {
    for (const name of readdirSync(dir)) list.set(name, join(dir, name));
  }
  const expected = [...packages(version), "LumoraClient.exe", `LumoraSocialServer-${version}.zip`];
  const missing = expected.filter((n) => !list.has(n));
  const other = [...list.keys()].filter((n) => !expected.includes(n));
  if (missing.length || other.length) fail(`Missing: ${missing.join(", ") || "none"}; unexpected: ${other.join(", ") || "none"}`);

  const dir = join(root, "build", `release-${version}`);
  rmSync(dir, { recursive: true, force: true });
  mkdirSync(dir, { recursive: true });
  for (const name of expected) copyFileSync(list.get(name), join(dir, name));
  writeFileSync(join(dir, "SHA256SUMS.txt"), expected.map((n) => `${hash(join(dir, n))}  ${n}\n`).join(""));
  rmSync(fresh, { recursive: true, force: true });
  console.log(`${expected.join("\n")}\nfrom the runs ${build.id}, ${macos.id} and ${linux.id} in ${dir}. Not signed yet: packaging/SignRelease.java`);
}

/** The library as GitHub built and tested it from exactly this commit. */
function natives() {
  const commit = git("rev-parse", "HEAD");
  const [run] = runsOf(commit, "build");
  const dir = join(app, "build", "native");
  const fresh = `${dir}.new`;
  rmSync(fresh, { recursive: true, force: true });
  mkdirSync(fresh, { recursive: true });
  gh("run", "download", String(run.id), "--name", "lumora-e2ee", "--dir", fresh);
  const lines = readFileSync(join(fresh, "SHA256SUMS.txt"), "utf8").trim().split(/\r?\n/);
  const sums = new Map(lines.map((l) => l.trim().split(/\s+\*?/).reverse()));
  for (const name of Object.keys(NATIVES)) {
    const hash = createHash("sha256").update(readFileSync(join(fresh, name))).digest("hex");
    if (sums.get(name) !== hash) fail(`${name} does not match SHA256SUMS.txt`);
  }
  const other = readdirSync(fresh).filter((f) => !NATIVES[f] && f !== "SHA256SUMS.txt");
  if (other.length) fail(`Unexpected files: ${other.join(", ")}`);
  writeFileSync(join(fresh, NATIVES_COMMIT), `${commit}\n`);
  rmSync(dir, { recursive: true, force: true });
  renameSync(fresh, dir);
  console.log(`${Object.keys(NATIVES).join(", ")} from run ${run.id} in ${dir}`);
}

const target = () => (/^(production|snapshot)\/[A-Za-z0-9._-]+$/.test(words[0] ?? "") ? words[0] : fail("Expected <channel>/<build id>"));
const show = (b) => console.log(`${b.buildId}  #${b.buildNumber}  ${b.version}  ${b.status}${b.recommended ? "  recommended" : ""}`);

switch (command) {
  case "publish":
    await publish();
    break;
  case "promote":
    await promote(words[0] ?? fail("Expected the snapshot's build id"));
    break;
  case "status":
    show(await call("POST", `admin/builds/${target()}/status`, { status: words[1] }));
    break;
  case "recommend":
    show(await call("POST", `admin/builds/${target()}/recommend`, {}));
    break;
  case "texts":
    show(await call("POST", `admin/builds/${target()}/texts`, texts()));
    break;
  case "list":
    (await call("GET", `builds?channel=${option("channel") === "snapshot" ? "snapshot" : "production"}`)).builds.forEach(show);
    break;
  case "natives":
    natives();
    break;
  case "collect":
    collect();
    break;
  case "launcher":
    await launcher();
    break;
  case "launcher-status":
    if (!/^[0-9][A-Za-z0-9.-]*$/.test(words[0] ?? "")) fail("Expected a version");
    await call("POST", `admin/launcher/${words[0]}/status`, { status: words[1] });
    await launcherList();
    break;
  case "launcher-list":
    await launcherList();
    break;
  default:
    fail("publish | promote | status | recommend | texts | list | natives | collect | launcher | launcher-status | launcher-list (see above in this file)");
}
