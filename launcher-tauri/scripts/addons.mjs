// The addon store of the Lumora client (docs/ADDON_STORE.md): publish and manage.
//
//   node launcher-tauri/scripts/addons.mjs publish <addon.jar> [--icon picture.png] [--notes "text" | --notes-file file.md]
//   node launcher-tauri/scripts/addons.mjs list
//   node launcher-tauri/scripts/addons.mjs withdraw <id> [version]      out of the store (without a version: the whole addon)
//   node launcher-tauri/scripts/addons.mjs restore <id> <version>
//
// Id, name, version and everything else come from the lumora-addon.json in the jar. A published version is live at once
// and never changes: a correction needs a new version number. Publishing the same jar again renews picture and notes.
// Secrets are only read, never printed:
//   token  LUMORA_RELEASE_TOKEN or --token-file <file>; default ~/.lumora-signing/release-admin.token
//   key    --key <file>; default ~/.lumora-signing/release-ed25519.key (it signs which file is meant, so that not even
//          the server can bring other code into the players' games)
import { createHash, createPrivateKey, createPublicKey, sign, verify } from "node:crypto";
import { existsSync, readFileSync } from "node:fs";
import { homedir } from "node:os";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";
import { inflateRawSync } from "node:zlib";

const app = dirname(dirname(fileURLToPath(import.meta.url)));
const [command, ...rest] = process.argv.slice(2);
const words = [];
const options = {};
for (let i = 0; i < rest.length; i++) {
  if (rest[i].startsWith("--")) options[rest[i].slice(2)] = rest[++i] ?? fail(`${rest[i - 1]} needs a value`);
  else words.push(rest[i]);
}
const server = (options.server ?? process.env.LUMORA_RELEASE_SERVER ?? "https://lumora.jardateien.de/api/v1").replace(/\/$/, "");
const local = /^http:\/\/(127\.0\.0\.1|localhost)(:|\/)/.test(server);
if (!server.startsWith("https://") && !local) fail("The server needs https");

function fail(text) {
  console.error(text);
  process.exit(1);
}

const secret = (name) => join(homedir(), ".lumora-signing", name);
const read = (file, what) => (existsSync(file) ? readFileSync(file) : fail(`${what} not found: ${file}`));
const sha256 = (data) => createHash("sha256").update(data).digest("hex");

function token() {
  if (process.env.LUMORA_RELEASE_TOKEN && !options["token-file"]) return process.env.LUMORA_RELEASE_TOKEN.trim();
  return read(options["token-file"] ?? secret("release-admin.token"), "Token").toString().trim();
}

const REASONS = {
  version_exists: "this version is already in the store with another file: raise the version number of the addon",
  invalid_icon: "the picture has to be a PNG of at most 512 x 512 pixels and 256 KB",
  not_allowed: "this token may not publish addons",
  invalid_token: "the token is not valid (any more)",
};

async function call(method, path, body, raw) {
  const r = await fetch(`${server}/${path}`, { method, headers: { Authorization: `Bearer ${token()}` }, body: raw ?? (body && JSON.stringify(body)), redirect: "error" });
  if (r.ok) return r.status === 204 ? null : r.json();
  let code = "";
  try {
    code = JSON.parse(await r.text()).error;
  } catch {
    // no JSON: the status says enough
  }
  fail(`${method} ${path}: HTTP ${r.status} ${REASONS[code] ?? code}`);
}

/** One file of a zip archive, from its central directory. */
function unzip(zip, name) {
  let end = zip.length - 22;
  while (end >= 0 && zip.readUInt32LE(end) !== 0x06054b50) end--;
  if (end < 0) return null;
  let at = zip.readUInt32LE(end + 16);
  for (let n = zip.readUInt16LE(end + 10); n > 0; n--) {
    if (zip.readUInt32LE(at) !== 0x02014b50) return null;
    const [method, packed, nameLength] = [zip.readUInt16LE(at + 10), zip.readUInt32LE(at + 20), zip.readUInt16LE(at + 28)];
    if (zip.toString("utf8", at + 46, at + 46 + nameLength) === name) {
      const header = zip.readUInt32LE(at + 42);
      const start = header + 30 + zip.readUInt16LE(header + 26) + zip.readUInt16LE(header + 28);
      const data = zip.subarray(start, start + packed);
      return method === 0 ? data : inflateRawSync(data, { maxOutputLength: 65536 });
    }
    at += 46 + nameLength + zip.readUInt16LE(at + 30) + zip.readUInt16LE(at + 32);
  }
  return null;
}

function descriptor(jar, file) {
  try {
    const text = unzip(jar, "lumora-addon.json");
    if (text) return JSON.parse(text.toString());
  } catch {
    // reported below
  }
  return fail(`${file} is no Lumora addon (no readable lumora-addon.json)`);
}

function signed(statement) {
  const key = createPrivateKey({ key: Buffer.from(read(options.key ?? secret("release-ed25519.key"), "Signing key").toString().trim(), "base64"), format: "der", type: "pkcs8" });
  const bytes = Buffer.from(JSON.stringify(statement));
  const signature = sign(null, bytes, key);
  const trusted = readFileSync(join(app, "resources", "update-key.pub"), "utf8").split(/\r?\n/).filter((l) => l.trim() && !l.startsWith("#"));
  if (!local && !trusted.some((l) => verify(null, bytes, createPublicKey({ key: Buffer.from(l.trim(), "base64"), format: "der", type: "spki" }), signature))) {
    fail("This is not the release key: the client would refuse the addon");
  }
  return { statement: bytes.toString("base64"), signature: signature.toString("base64") };
}

async function publish(file) {
  const jar = read(file, "Addon");
  const d = descriptor(jar, file);
  if (/\$\{/.test(d.version)) fail("The version in lumora-addon.json was not filled in: use the built jar");
  const files = [jar];
  const request = signed({ type: "lumora-addon", id: d.id, version: d.version, sha256: sha256(jar), size: jar.length });
  if (options.icon) {
    files.push(read(options.icon, "Picture"));
    request.icon = sha256(files[1]);
  }
  if (options["notes-file"]) request.notes = read(options["notes-file"], "Notes").toString().trim();
  else if (options.notes !== undefined) request.notes = options.notes;
  const { missing } = await call("POST", "admin/files/missing", { sha256: files.map(sha256) });
  for (const f of files) if (missing.includes(sha256(f))) await call("PUT", `admin/files/${sha256(f)}`, null, f);
  await call("POST", "admin/addons", request);
  console.log(`${d.name ?? d.id} ${d.version} is in the store (${(jar.length / 1024).toFixed(0)} KB)`);
}

const addons = async () => (await call("GET", "addons")).addons;

async function list() {
  for (const a of await addons()) {
    console.log(`${a.id}  ${a.name}  ${a.downloads} downloads${a.icon ? "" : "  no picture"}`);
    for (const v of a.versions) console.log(`    ${v.version}  ${v.status}  ${new Date(v.published).toISOString().slice(0, 10)}  API ${v.api}  Minecraft ${v.minecraft.join(", ")}`);
  }
}

async function status(id, version, to) {
  const a = (await addons()).find((x) => x.id === id) ?? fail(`There is no addon ${id} in the store`);
  const versions = version ? [version] : a.versions.filter((v) => v.status !== to).map((v) => v.version);
  for (const v of versions) await call("POST", `admin/addons/${encodeURIComponent(id)}/${encodeURIComponent(v)}/status`, { status: to });
  console.log(`${id} ${versions.join(", ")}: ${to}`);
}

switch (command) {
  case "publish":
    await publish(words[0] ?? fail("Which jar?"));
    break;
  case "list":
    await list();
    break;
  case "withdraw":
    await status(words[0] ?? fail("Which addon?"), words[1], "withdrawn");
    break;
  case "restore":
    await status(words[0] ?? fail("Which addon?"), words[1] ?? fail("Which version?"), "active");
    break;
  default:
    fail("publish | list | withdraw | restore (see the top of this file)");
}
