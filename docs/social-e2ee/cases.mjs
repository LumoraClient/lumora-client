// Makes cases.json: fixed values that the Rust library and the Java tests both have to reproduce. It is written a third
// time here on purpose, with nothing from either of them: node docs/social-e2ee/cases.mjs
// Every key in it is a test key. Never use this code for real ones.
import { createCipheriv, createHash, createHmac, createPrivateKey, createPublicKey, sign } from "node:crypto";
import { writeFileSync } from "node:fs";

const hex = (b) => b.toString("hex");
const b64 = (b) => b.toString("base64");
const of = (...parts) => Buffer.concat(parts.map((p) => (typeof p === "number" ? Buffer.from([p]) : p)));
const u32 = (n) => { const b = Buffer.alloc(4); b.writeUInt32BE(n); return b; };
const u64 = (n) => { const b = Buffer.alloc(8); b.writeBigUInt64BE(BigInt(n)); return b; };
const sha256 = (b) => createHash("sha256").update(b).digest();
const sha512 = (b) => createHash("sha512").update(b).digest();
/** 32 bytes that anyone can make again. */
const seed = (name) => sha256(Buffer.from(`Lumora test ${name}`));

// RFC 9420, section 2.1.2
const vector = (b) => {
  if (b.length < 1 << 6) return of(b.length, b);
  if (b.length < 1 << 14) return of(0x40 | (b.length >> 8), b.length & 255, b);
  return of(u32((0x80000000 | b.length) >>> 0), b);
};
const labeled = (label, content) => of(vector(Buffer.from(`Lumora 1.0 ${label}`)), vector(content));
const hash = (label, content) => sha256(labeled(label, content));

const pair = (name) => {
  const s = seed(name);
  const key = createPrivateKey({ key: of(Buffer.from("302e020100300506032b657004220420", "hex"), s), format: "der", type: "pkcs8" });
  const pub = createPublicKey(key).export({ format: "der", type: "spki" }).subarray(-32);
  return { seed: s, key: pub, sign: (label, content) => sign(null, labeled(label, content), key) };
};
const deviceId = (key) => hash("DeviceId", key).subarray(0, 16);
const id = (name) => seed(name).subarray(0, 16);

const accounts = { alice: Buffer.from("069a79f444e94726a5befca90e38aaf5", "hex"), bob: Buffer.from("61699b2ed3274a019f1e0ea8c3f06bc6", "hex") };
const alice = pair("identity alice"), next = pair("identity alice 2"), bob = pair("identity bob");
const device = (name, pc, kind, since) => { const p = pair(`device ${name}`); return { ...p, id: deviceId(p.key), pc: id(`pc ${pc}`), kind, since }; };
const launcher1 = device("launcher 1", 1, 1, 1790000000000), game1 = device("game 1", 1, 2, 1790000000000);
const launcher2 = device("launcher 2", 2, 1, 1790000300000), game2 = device("game 2", 2, 2, 1790000300000);
const more = [3, 4, 5].flatMap((pc) => [device(`launcher ${pc}`, pc, 1, 1790000400000), device(`game ${pc}`, pc, 2, 1790000400000)]);

// --- lists
const entry = (d) => of(d.id, d.pc, d.kind, d.key, u64(d.since));
const listBytes = (l) => of(l.version ?? 1, l.account, u32(l.generation), l.identity, u64(l.number), u64(l.time), l.count ?? l.devices.length, ...l.devices.map(entry));
const sorted = (devices) => [...devices].sort((a, b) => Buffer.compare(a.id, b.id));
const base = { account: accounts.alice, generation: 1, identity: alice.key, number: 1, time: 1790000000000, devices: sorted([launcher1, game1]) };
const valid = (name, l, by) => ({
  name, account: hex(l.account), generation: l.generation, identity: b64(l.identity), number: l.number, time: l.time,
  devices: l.devices.map((d) => ({ id: hex(d.id), pc: hex(d.pc), kind: d.kind, key: b64(d.key), since: d.since })),
  bytes: b64(listBytes(l)), signature: b64(by.sign("DeviceList", listBytes(l))),
});
const second = { ...base, number: 2, time: 1790000300000, devices: sorted([launcher1, game1, launcher2, game2]) };
const lists = [
  valid("first list, one PC", base, alice),
  valid("second list, two PCs", second, alice),
  valid("four PCs", { ...second, number: 3, devices: sorted([launcher1, game1, launcher2, game2, ...more.slice(0, 4)]) }, alice),
  valid("only a game", { ...base, number: 4, devices: [game1] }, alice),
  valid("next identity", { ...base, generation: 2, identity: next.key }, next),
  valid("largest numbers", { ...base, generation: 0x7fffffff, number: Number.MAX_SAFE_INTEGER }, alice),
  valid("another account", { ...base, account: accounts.bob, identity: bob.key }, bob),
];
const good = listBytes(base);
const two = base.devices;
const change = (part) => listBytes({ ...base, ...part });
const malformed = Object.entries({
  "nothing": Buffer.alloc(0),
  "version 0": change({ version: 0 }),
  "version 2": change({ version: 2 }),
  "last byte missing": good.subarray(0, -1),
  "only the head": good.subarray(0, 70),
  "one byte more": of(good, 0),
  "generation 0": change({ generation: 0 }),
  "generation of 2^31": change({ generation: 0x80000000 }),
  "number 0": change({ number: 0 }),
  "number of 2^63": change({ number: 1n << 63n }),
  "time of 2^63": change({ time: 1n << 63n }),
  "since of 2^63": change({ devices: [two[0], { ...two[1], since: 1n << 63n }] }),
  "no devices": change({ devices: [] }),
  "count too small": change({ count: 1 }),
  "count too large": change({ count: 3 }),
  "wrong order": change({ devices: [two[1], two[0]] }),
  "a device twice": change({ devices: [two[0], two[0]] }),
  "ID of another key": change({ devices: sorted([launcher1, { ...game1, key: game2.key }]) }),
  "kind 0": change({ devices: sorted([launcher1, { ...game1, kind: 0 }]) }),
  "kind 3": change({ devices: sorted([launcher1, { ...game1, kind: 3 }]) }),
  "two launchers on a PC": change({ devices: sorted([launcher1, { ...launcher2, pc: launcher1.pc }]) }),
  "five PCs": change({ devices: sorted([launcher1, launcher2, more[0], more[2], more[4]]) }),
  "nine devices": change({ devices: sorted([launcher1, game1, launcher2, game2, ...more.slice(0, 5)]) }),
}).map(([name, bytes]) => ({ name, bytes: b64(bytes) }));

const signature = alice.sign("DeviceList", good);
// S + L: the same equation holds, but only the smaller S is allowed (RFC 8032, section 5.1.7)
const L = (1n << 252n) + 27742317777372353535851937790883648493n;
const little = (b) => BigInt("0x" + hex(Buffer.from(b).reverse()));
const plusL = (sig) => of(sig.subarray(0, 32), Buffer.from((little(sig.subarray(32)) + L).toString(16).padStart(64, "0"), "hex").reverse());
const flipped = Buffer.from(signature); flipped[5] ^= 1;
const forged = Object.entries({
  "one bit changed": flipped,
  "S not reduced": plusL(signature),
  "empty": Buffer.alloc(0),
  "zeros": Buffer.alloc(64),
  "one byte short": signature.subarray(0, 63),
  "one byte more": of(signature, 0),
  "by another key": bob.sign("DeviceList", good),
  "for another purpose": alice.sign("Recovery", good),
}).map(([name, sig]) => ({ name, bytes: b64(good), signature: b64(sig) }));

// --- proofs
const challenge = seed("challenge");
const register = (d) => { const content = of(accounts.alice, d.pc, d.kind, d.key, challenge); return { label: "DeviceRegister", account: hex(accounts.alice), pc: hex(d.pc), kind: d.kind, seed: b64(d.seed), key: b64(d.key), challenge: b64(challenge), content: b64(content), signature: b64(d.sign("DeviceRegister", content)) }; };
const hello = (d) => { const content = of(accounts.alice, d.id, challenge); return { label: "DeviceHello", account: hex(accounts.alice), device: hex(d.id), seed: b64(d.seed), key: b64(d.key), challenge: b64(challenge), content: b64(content), signature: b64(d.sign("DeviceHello", content)) }; };
/** Label ResetCancel or Login */
const byIdentity = (label, i) => {
  const content = of(accounts.alice, i.key, challenge);
  return { label, account: hex(accounts.alice), seed: b64(i.seed), key: b64(i.key), challenge: b64(challenge), content: b64(content), signature: b64(i.sign(label, content)) };
};

// --- approval code
const CROCKFORD = "0123456789ABCDEFGHJKMNPQRSTVWXYZ";
const code = (...parts) => {
  let n = BigInt("0x" + hex(hash("ApprovalCode", of(...parts)).subarray(0, 10))), out = "";
  for (let i = 0; i < 16; i++) { out = CROCKFORD[Number(n & 31n)] + out; n >>= 5n; }
  return out.match(/.{4}/g).join("-");
};
const approval = (d, g, nonce) => {
  const shown = code(accounts.alice, alice.key, d.pc, d.key, g.key, nonce);
  return {
    account: hex(accounts.alice), identity: b64(alice.key), pc: hex(d.pc), launcherKey: b64(d.key), gameKey: b64(g.key), nonce: b64(nonce), code: shown,
    accepted: [shown, shown.toLowerCase(), shown.replaceAll("-", ""), ` ${shown.replaceAll("-", " ")} `, shown.replaceAll("0", "O").replaceAll("1", "l"), shown.replaceAll("0", "o").replaceAll("1", "I")],
    refused: ["", "-", shown.slice(0, -1), `${shown}0`, `U${shown.slice(1)}`, (shown[0] === "2" ? "3" : "2") + shown.slice(1), [...shown].reverse().join("")],
  };
};
// a code with 0 and 1 in it, so that the replaced letters are really tested
let approvalNonce = 0;
while (!/0.*1|1.*0/.test(code(accounts.alice, alice.key, launcher2.pc, launcher2.key, game2.key, seed(`nonce ${approvalNonce}`)))) approvalNonce++;

// --- recovery: Bech32m (BIP 350), HKDF (RFC 5869), XChaCha20-Poly1305 (draft-irtf-cfrg-xchacha)
const BECH = "qpzry9x8gf2tvdw0s3jn54khce6mua7l";
const bech = (prefix, data, constant) => {
  const values = [];
  let bits = 0, acc = 0;
  for (const byte of data) { acc = (acc << 8) | byte; bits += 8; while (bits >= 5) { bits -= 5; values.push((acc >> bits) & 31); acc &= (1 << bits) - 1; } }
  if (bits) values.push((acc << (5 - bits)) & 31);
  const polymod = (v) => v.reduce((c, x) => { const top = c >>> 25; c = ((c & 0x1ffffff) << 5) ^ x; [0x3b6a57b2, 0x26508e6d, 0x1ea119fa, 0x3d4233dd, 0x2a1462b3].forEach((g, i) => { if ((top >> i) & 1) c ^= g; }); return c; }, 1);
  const chars = [...prefix].map((c) => c.charCodeAt(0));
  const check = polymod([...chars.map((c) => c >> 5), 0, ...chars.map((c) => c & 31), ...values, 0, 0, 0, 0, 0, 0]) ^ constant;
  return prefix + "1" + [...values, ...[0, 1, 2, 3, 4, 5].map((i) => (check >> (5 * (5 - i))) & 31)].map((v) => BECH[v]).join("");
};
const BECH32M = 0x2bc830a3;
const hkdf = (secret, salt, info) => createHmac("sha256", createHmac("sha256", salt).update(secret).digest()).update(of(info, 1)).digest();
const hchacha = (key, nonce) => {
  const s = new Uint32Array(16);
  s.set([0x61707865, 0x3320646e, 0x79622d32, 0x6b206574]);
  for (let i = 0; i < 8; i++) s[4 + i] = key.readUInt32LE(4 * i);
  for (let i = 0; i < 4; i++) s[12 + i] = nonce.readUInt32LE(4 * i);
  const rotate = (x, n) => (x << n) | (x >>> (32 - n));
  const quarter = (a, b, c, d) => {
    s[a] += s[b]; s[d] = rotate(s[d] ^ s[a], 16); s[c] += s[d]; s[b] = rotate(s[b] ^ s[c], 12);
    s[a] += s[b]; s[d] = rotate(s[d] ^ s[a], 8); s[c] += s[d]; s[b] = rotate(s[b] ^ s[c], 7);
  };
  for (let i = 0; i < 10; i++) {
    quarter(0, 4, 8, 12); quarter(1, 5, 9, 13); quarter(2, 6, 10, 14); quarter(3, 7, 11, 15);
    quarter(0, 5, 10, 15); quarter(1, 6, 11, 12); quarter(2, 7, 8, 13); quarter(3, 4, 9, 14);
  }
  const out = Buffer.alloc(32);
  [0, 1, 2, 3, 12, 13, 14, 15].forEach((from, i) => out.writeUInt32LE(s[from], 4 * i));
  return out;
};
// draft-irtf-cfrg-xchacha-03, section 2.2.1
if (hex(hchacha(Buffer.from([...Array(32).keys()]), Buffer.from("000000090000004a0000000031415927", "hex"))) !== "82413b4227b27bfed30e42508a877d73a0f9e4d58a74a853c12ec41326d3ecdc") throw new Error("HChaCha20");
const xchacha = (key, nonce, plain, aad) => {
  const c = createCipheriv("chacha20-poly1305", hchacha(key, nonce.subarray(0, 16)), of(Buffer.alloc(4), nonce.subarray(16)), { authTagLength: 16 });
  c.setAAD(aad, { plaintextLength: plain.length });
  return of(c.update(plain), c.final(), c.getAuthTag());
};
const secret = seed("recovery key"), salt = seed("recovery salt").subarray(0, 16), nonce = seed("recovery nonce").subarray(0, 24);
const blob = of(1, salt, nonce, xchacha(hkdf(secret, salt, Buffer.from("Lumora 1.0 Recovery")), nonce, alice.seed, of(1, accounts.alice, u32(1), alice.key)));
const text = bech("lumora", secret, BECH32M);
const damaged = Buffer.from(blob); damaged[60] ^= 1;
const content = of(accounts.alice, u32(1), sha256(blob), challenge);
const recovery = {
  key: b64(secret), text,
  accepted: [text, text.toUpperCase(), ` ${text.match(/.{1,8}/g).join(" ")}\n`],
  refused: ["", "lumora1", text.slice(0, -1), `${text}q`, text.slice(0, -1) + (text.endsWith("q") ? "p" : "q"), text[0].toUpperCase() + text.slice(1),
    bech("lumora", secret, 1), bech("lumara", secret, BECH32M), bech("lumora", secret.subarray(0, 31), BECH32M), bech("lumora", of(secret, 0), BECH32M)],
  account: hex(accounts.alice), generation: 1, identitySeed: b64(alice.seed), identity: b64(alice.key), salt: b64(salt), nonce: b64(nonce), blob: b64(blob),
  refusedBlobs: [Buffer.alloc(0), blob.subarray(0, 88), of(blob, 0), of(2, blob.subarray(1)), damaged].map(b64),
  proof: { label: "Recovery", challenge: b64(challenge), content: b64(content), signature: b64(alice.sign("Recovery", content)) },
};

// --- safety numbers: libsignal, rust/protocol/src/fingerprint.rs
const half = (who, key) => {
  let h = sha512(of(0, 0, key, who, key));
  for (let i = 1; i < 5200; i++) h = sha512(of(h, key));
  return [0, 5, 10, 15, 20, 25].map((i) => String(h.readUIntBE(i, 5) % 100000).padStart(5, "0")).join("");
};
const number = (a, aKey, b, bKey) => [half(a, aKey), half(b, bKey)].sort().join("");
const signal = {
  // published with libsignal
  alice: { id: "+14152222222", identity: Buffer.from("0506863bc66d02b40d27b8d49ca7c09e9239236f9d7d25d6fcca5ce13c7064d868", "hex") },
  bob: { id: "+14153333333", identity: Buffer.from("05f781b6fb32fed9ba1cf2de978d4d5da28dc34046ae814402b5c0dbd96fda907b", "hex") },
  number: "300354477692869396892869876765458257569162576843440918079131",
};
if (number(Buffer.from(signal.alice.id), signal.alice.identity, Buffer.from(signal.bob.id), signal.bob.identity) !== signal.number) throw new Error("Signal");
const safety = (a, aKey, b, bKey) => ({ own: hex(a), ownIdentity: b64(aKey), other: hex(b), otherIdentity: b64(bKey), number: number(a, aKey, b, bKey) });

const cases = {
  about: "Made by cases.mjs, formats in README.md. UUIDs and IDs are hex, all other bytes Base64. Only test keys.",
  accounts: { alice: hex(accounts.alice), bob: hex(accounts.bob) },
  // content: that many bytes 0x61
  labeled: [0, 1, 63, 64, 65, 16383, 16384].map((length) => ({ label: "DeviceId", length, sha256: b64(hash("DeviceId", Buffer.alloc(length, 0x61))) })),
  devices: [launcher1, game1, launcher2, game2].map((d) => ({ seed: b64(d.seed), key: b64(d.key), id: hex(d.id), pc: hex(d.pc), kind: d.kind, since: d.since })),
  identities: [alice, next, bob].map((i) => ({ seed: b64(i.seed), key: b64(i.key) })),
  lists: { valid: lists, malformed, forged },
  proofs: { register: [register(launcher1), register(game1)], hello: [hello(launcher1), hello(game1)], resetCancel: [alice, next].map((i) => byIdentity("ResetCancel", i)), login: [alice, next].map((i) => byIdentity("Login", i)) },
  approval: [approval(launcher2, game2, seed(`nonce ${approvalNonce}`)), approval(launcher1, game1, Buffer.alloc(32))],
  recovery,
  safetyNumbers: [safety(accounts.alice, alice.key, accounts.bob, bob.key), safety(accounts.bob, bob.key, accounts.alice, alice.key), safety(accounts.alice, next.key, accounts.bob, bob.key)],
  signal: { ...signal, alice: { ...signal.alice, identity: b64(signal.alice.identity) }, bob: { ...signal.bob, identity: b64(signal.bob.identity) } },
  gameKeys: (() => { const g = seed("game.db"), t = seed("trust.db"); return { account: hex(accounts.alice), game: b64(g), trust: b64(t), stdin: b64(of(Buffer.from("LE2K"), 1, accounts.alice, g, t)) }; })(),
};
writeFileSync(new URL("cases.json", import.meta.url), JSON.stringify(cases, null, 1) + "\n");
