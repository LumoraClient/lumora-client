package dev.lumora.social.server;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.lumora.social.Js;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * A computer of a player with the keys of its launcher and its game, doing what the real clients have to do: it believes
 * nothing the server says about keys without checking it. Requests go over any connection of the account.
 */
final class TestPc {
    final String account;
    final String id;
    final String name;
    final E2ee.Key launcher;
    final E2ee.Key game;
    /** Only where it was made, or where the recovery key was typed in. */
    E2ee.Key identity;
    /** The public key of the identity this computer has settled on. */
    byte[] pinned;
    /** For the code; made here and never taken from the server. */
    byte[] nonce;
    /** The newest list it has accepted. */
    E2ee.DeviceList list;

    TestPc(String account, String name) {
        this(account, name, E2ee.hex(E2ee.random(16)), E2ee.Key.create(), E2ee.Key.create());
    }

    TestPc(String account, String name, String id, E2ee.Key launcher, E2ee.Key game) {
        this.account = account;
        this.name = name;
        this.id = id;
        this.launcher = launcher;
        this.game = game;
    }

    E2ee.Key key(int kind) {
        return kind == E2ee.GAME ? game : launcher;
    }

    String device(int kind) {
        return E2ee.deviceId(key(kind).pub);
    }

    static String kind(int kind) {
        return kind == E2ee.GAME ? "game" : "launcher";
    }

    /** Its two entries in a list. */
    E2ee.Device[] devices(long since) {
        return new E2ee.Device[]{E2ee.Device.of(id, E2ee.LAUNCHER, launcher.pub, since), E2ee.Device.of(id, E2ee.GAME, game.pub, since)};
    }

    /** The random bytes of this connection, which every proof has to hold. */
    static byte[] challenge(TestPlayer on) {
        return E2ee.b64(Js.str(e2ee(on), "challenge", ""));
    }

    static JsonObject e2ee(TestPlayer on) {
        return Js.obj(on.welcome, "e2ee");
    }

    /** Both keys with the proof that this computer has them. */
    JsonArray proofs(byte[] challenge) {
        return Js.array(List.of(E2ee.LAUNCHER, E2ee.GAME), k -> proof(k, key(k).sign("DeviceRegister",
                E2ee.register(account, id, k, key(k).pub, challenge))));
    }

    JsonObject proof(int kind, byte[] signature) {
        return Js.obj().put("key", key(kind).text()).put("kind", kind(kind)).put("sig", E2ee.b64(signature)).json();
    }

    static JsonObject signed(String op, E2ee.DeviceList list, E2ee.Key identity) {
        byte[] b = list.bytes();
        return Js.op(op).put("list", E2ee.b64(b)).put("sig", E2ee.b64(identity.sign("DeviceList", b))).json();
    }

    // ------------------------------------------------------------------ the first computer, or a new identity

    /** The request for an identity with this computer alone; it counts here only once {@link #settle} says so. */
    JsonObject creation(TestPlayer on, String op, E2ee.Key identity, int generation) {
        return creation(challenge(on), op, identity, generation);
    }

    JsonObject creation(byte[] challenge, String op, E2ee.Key identity, int generation) {
        long now = System.currentTimeMillis();
        JsonObject o = signed(op, new E2ee.DeviceList(account, generation, identity.pub, 1, now, List.of(devices(now))), identity);
        o.addProperty("name", name);
        o.add("devices", proofs(challenge));
        return o;
    }

    void settle(E2ee.Key identity, JsonObject request) {
        this.identity = identity;
        pinned = identity.pub;
        list = E2ee.DeviceList.parse(E2ee.b64(Js.str(request, "list", "")));
    }

    TestPc create(TestPlayer on) throws IOException {
        E2ee.Key k = E2ee.Key.create();
        JsonObject o = creation(on, "identity.create", k, 1);
        ok(on, o);
        settle(k, o);
        return this;
    }

    /** Asks for the next identity of the account; what the server answered. */
    JsonObject reset(TestPlayer on) throws IOException {
        E2ee.DeviceList old = current(on);
        E2ee.Key k = E2ee.Key.create();
        JsonObject o = creation(on, "identity.reset", k, old.generation() + 1);
        JsonObject answer = ok(on, o);
        settle(k, o);
        return answer;
    }

    // ------------------------------------------------------------------ a further computer

    /** Settles on the identity the server names now and asks to be let in, with fresh random bytes. */
    TestPc register(TestPlayer on) throws IOException {
        pinned = current(on).identity();
        nonce = E2ee.random(32);
        ok(on, registration(on));
        return this;
    }

    JsonObject registration(TestPlayer on) {
        return Js.op("device.register").put("pc", id).put("name", name).put("identity", E2ee.b64(pinned)).put("nonce", E2ee.b64(nonce))
                .put("devices", proofs(challenge(on))).json();
    }

    /** What this computer shows, from nothing but its own values. */
    String code() {
        return E2ee.approvalCode(account, pinned, id, launcher.pub, game.pub, nonce);
    }

    /**
     * What the player does on a computer with the identity: types the code. The next list if the keys the server passed on
     * give the same code, else null, and nothing is signed.
     */
    E2ee.DeviceList approve(JsonObject pending, String typed) {
        List<JsonObject> d = Js.list(pending, "devices", x -> x);
        byte[] l = keyOf(d, "launcher");
        byte[] g = keyOf(d, "game");
        String pc = Js.str(pending, "pc", "");
        if (d.size() != 2 || l == null || g == null || !Arrays.equals(identity.pub, E2ee.b64(Js.str(pending, "identity", "")))
                || !E2ee.approvalCode(account, identity.pub, pc, l, g, E2ee.b64(Js.str(pending, "nonce", ""))).equals(E2ee.typed(typed))) {
            return null;
        }
        long now = System.currentTimeMillis();
        return list.with(E2ee.Device.of(pc, E2ee.LAUNCHER, l, now), E2ee.Device.of(pc, E2ee.GAME, g, now));
    }

    private static byte[] keyOf(List<JsonObject> devices, String kind) {
        return devices.stream().filter(d -> kind.equals(Js.str(d, "kind", ""))).map(d -> E2ee.b64(Js.str(d, "key", ""))).findFirst()
                .orElse(null);
    }

    /** Signs a list with the identity of this computer and sends it. */
    void publish(TestPlayer on, E2ee.DeviceList next) throws IOException {
        ok(on, signed("device.list", next, identity));
        list = next;
    }

    /**
     * Whether this computer may take a list the server names: signed by the identity it has settled on, not older than what it
     * knows, and with exactly its own keys.
     */
    boolean accept(JsonObject identity) {
        try {
            E2ee.DeviceList l = read(identity, account);
            if (!Arrays.equals(l.identity(), pinned) || list != null && l.number() < list.number()
                    || list != null && l.number() == list.number() && !Arrays.equals(l.bytes(), list.bytes())) {
                return false;
            }
            List<E2ee.Device> own = l.devices().stream().filter(d -> d.pc().equals(id)).toList();
            if (own.size() != 2 || !own.stream().allMatch(d -> Arrays.equals(d.key(), key(d.kind()).pub))) {
                return false;
            }
            list = l;
            return true;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    // ------------------------------------------------------------------ the recovery key

    /** Gives the server the encrypted identity; what the player writes down. */
    String backUp(TestPlayer on) throws IOException {
        byte[] key = E2ee.random(32);
        ok(on, backup(E2ee.seal(key, account, list.generation(), identity, E2ee.random(16), E2ee.random(24)), challenge(on)));
        return E2ee.recoveryText(key);
    }

    JsonObject backup(byte[] blob, byte[] challenge) {
        return Js.op("recovery.put").put("data", E2ee.b64(blob))
                .put("sig", E2ee.b64(identity.sign("Recovery", E2ee.recovery(account, list.generation(), blob, challenge)))).json();
    }

    /** Lets itself in with the recovery key and has the identity from then on. */
    TestPc recover(TestPlayer on, String typed) throws IOException {
        register(on);
        E2ee.DeviceList l = current(on);
        E2ee.Key k = E2ee.open(E2ee.recoveryKey(typed), account, l.generation(), pinned,
                E2ee.b64(Js.str(on.ok("{'op':'recovery.get'}"), "data", "")));
        if (k == null) {
            throw new AssertionError("the backup does not open");
        }
        identity = k;
        list = l;
        publish(on, l.with(devices(System.currentTimeMillis())));
        return this;
    }

    /** Refuses a new identity somebody asked for: with the one of now, also if this computer is blocked. */
    JsonObject cancel(TestPlayer on) {
        return Js.op("identity.reset.cancel").put("sig", E2ee.b64(identity.sign("ResetCancel",
                E2ee.resetCancel(account, identity.pub, challenge(on))))).json();
    }

    /** For a login: the proof that this is a computer with the identity, from the challenge the server sent. */
    JsonElement login(JsonObject challenge) {
        return Js.prim(E2ee.b64(identity.sign("Login", E2ee.login(account, identity.pub, E2ee.b64(Js.str(challenge, "e2ee", ""))))));
    }

    // ------------------------------------------------------------------ as a device

    JsonObject greeting(TestPlayer on, int kind) {
        return greeting(challenge(on), kind);
    }

    JsonObject greeting(byte[] challenge, int kind) {
        return Js.op("device.hello").put("device", device(kind))
                .put("sig", E2ee.b64(key(kind).sign("DeviceHello", E2ee.hello(account, device(kind), challenge)))).json();
    }

    /** From now on the connection counts as this device. */
    TestPlayer hello(TestPlayer on, int kind) throws IOException {
        ok(on, greeting(on, kind));
        return on;
    }

    /** Gives the server packages for the device of the connection; how many it has now. */
    long packages(TestPlayer on, int kind, int count, boolean lastResort) throws IOException {
        List<String> all = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            all.add(E2ee.b64(MlsPackage.create(account, key(kind), false)));
        }
        return Js.num(ok(on, packages(all, lastResort ? E2ee.b64(MlsPackage.create(account, key(kind), true)) : null)), "count", -1);
    }

    static JsonObject packages(List<String> packages, String lastResort) {
        Js.Obj o = Js.op("keys.publish").put("packages", Js.array(packages, Js::prim));
        return (lastResort == null ? o : o.put("lastResort", lastResort)).json();
    }

    // ------------------------------------------------------------------ what the server says about others

    /** The list of an account, checked. */
    static E2ee.DeviceList read(JsonObject identity, String account) {
        return E2ee.DeviceList.parse(E2ee.b64(Js.str(identity, "list", "")), E2ee.b64(Js.str(identity, "sig", "")), account);
    }

    static List<String> blocked(JsonObject identity) {
        List<String> l = new ArrayList<>();
        identity.getAsJsonArray("blocked").forEach(e -> l.add(e.getAsString()));
        return l;
    }

    static JsonObject identityOf(TestPlayer on, String uuid) throws IOException {
        return Js.obj(on.ok("{'op':'identity.get','uuid':'" + uuid + "'}"), "identity");
    }

    private E2ee.DeviceList current(TestPlayer on) throws IOException {
        return read(identityOf(on, account), account);
    }

    /** One package for each device of a player, each checked against the list; by device. */
    static Map<String, MlsPackage> claim(TestPlayer on, String uuid) throws IOException {
        JsonObject identity = identityOf(on, uuid);
        Map<String, MlsPackage> all = new TreeMap<>();
        for (JsonObject p : Js.list(on.ok("{'op':'keys.claim','uuid':'" + uuid + "'}"), "packages", x -> x)) {
            MlsPackage k = MlsPackage.read(E2ee.b64(Js.str(p, "data", "")));
            E2ee.Device d = k.owner(read(identity, uuid), blocked(identity), System.currentTimeMillis());
            if (d == null || !d.id().equals(Js.str(p, "device", "")) || k.lastResort != Js.bool(p, "lastResort", false)
                    || all.put(d.id(), k) != null) {
                throw new AssertionError("a package nobody may use: " + p);
            }
        }
        return all;
    }

    static JsonObject ok(TestPlayer on, JsonObject request) throws IOException {
        JsonObject r = on.call(request);
        if (!"ok".equals(Js.str(r, "op", ""))) {
            throw new AssertionError(on.profile + ": " + WireClient.cut(request) + " was refused: " + r);
        }
        return r;
    }

    static String code(TestPlayer on, JsonObject request) throws IOException {
        JsonObject r = on.call(request);
        return Js.str(r, "op", "").equals("ok") ? "ok" : Js.str(r, "code", "error without a code");
    }
}
