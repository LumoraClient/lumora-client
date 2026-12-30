package dev.lumora.social.server;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.lumora.social.Js;
import dev.lumora.social.Rules;
import dev.lumora.social.model.Profile;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.io.IOException;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.SecureRandom;
import java.security.Signature;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Keys and devices when things happen at the same time or the store fails, and what the REST service does with them. */
@Timeout(120)
class DeviceServiceTest extends ServerFixture {
    private static final List<String> CAPS = List.of("account", "privacy", "friend.meta", "status", "report", DeviceService.CAP);
    private static final long RESET = DeviceService.resetMs;
    private static final long ACTIVE = DeviceService.activeMs;
    private static final long PENDING = DeviceService.pendingMs;
    private static final SecureRandom RANDOM = new SecureRandom();
    private final List<TestPlayer> players = new ArrayList<>();

    /** A key pair, and what is signed with it. */
    private static final class Key {
        final KeyPair pair;
        final byte[] pub;

        Key() {
            try {
                pair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
            } catch (GeneralSecurityException e) {
                throw new AssertionError(e);
            }
            byte[] x509 = pair.getPublic().getEncoded();
            pub = Arrays.copyOfRange(x509, x509.length - 32, x509.length);
        }

        String sign(String label, byte[] content) {
            try {
                Signature s = Signature.getInstance("Ed25519");
                s.initSign(pair.getPrivate());
                s.update(KeyFormat.framed(label, content));
                return KeyFormat.text(s.sign());
            } catch (GeneralSecurityException e) {
                throw new AssertionError(e);
            }
        }

        String id() {
            return KeyFormat.deviceId(pub);
        }
    }

    private static byte[] random(int n) {
        byte[] b = new byte[n];
        RANDOM.nextBytes(b);
        return b;
    }

    /** A PC with the keys of its launcher and its game. */
    private static final class Pc {
        final String id = HexFormat.of().formatHex(random(16));
        final Key launcher = new Key();
        final Key game = new Key();

        List<DeviceList.Entry> entries() {
            return List.of(new DeviceList.Entry(launcher.id(), id, false, launcher.pub, 1),
                    new DeviceList.Entry(game.id(), id, true, game.pub, 1));
        }

        JsonArray proofs(TestPlayer on) {
            return Js.array(List.of(false, true), g -> {
                Key k = g ? game : launcher;
                return Js.obj().put("key", KeyFormat.text(k.pub)).put("kind", g ? "game" : "launcher").put("sig", k.sign("DeviceRegister",
                        new KeyFormat.Bytes().id(on.profile.uuid).id(id).u8(g ? 2 : 1).add(k.pub).add(challenge(on)).get())).json();
            });
        }

        JsonObject register(TestPlayer on, Key identity) {
            return Js.op("device.register").put("pc", id).put("name", "Second PC").put("identity", KeyFormat.text(identity.pub))
                    .put("nonce", KeyFormat.text(random(32))).put("devices", proofs(on)).json();
        }

        JsonObject hello(TestPlayer on) {
            return Js.op("device.hello").put("device", launcher.id()).put("sig", launcher.sign("DeviceHello",
                    new KeyFormat.Bytes().id(on.profile.uuid).id(launcher.id()).add(challenge(on)).get())).json();
        }
    }

    private static byte[] challenge(TestPlayer on) {
        return Base64.getDecoder().decode(Js.str(Js.obj(on.welcome, "e2ee"), "challenge", ""));
    }

    /** A list of these PCs, signed. */
    private static JsonObject list(String op, Profile p, Key identity, int generation, long number, Pc... pcs) {
        List<DeviceList.Entry> entries = new ArrayList<>();
        for (Pc pc : pcs) {
            entries.addAll(pc.entries());
        }
        entries.sort(Comparator.comparing(DeviceList.Entry::id));
        KeyFormat.Bytes b = new KeyFormat.Bytes().u8(1).id(p.uuid).u32(generation).add(identity.pub).u64(number).u64(1).u8(entries.size());
        entries.forEach(e -> b.id(e.id()).id(e.pc()).u8(e.game() ? 2 : 1).add(e.key()).u64(e.since()));
        return Js.op(op).put("list", KeyFormat.text(b.get())).put("sig", identity.sign("DeviceList", b.get())).json();
    }

    private static JsonObject first(String op, TestPlayer on, Key identity, int generation, Pc pc) {
        JsonObject o = list(op, on.profile, identity, generation, 1, pc);
        o.addProperty("name", "First PC");
        o.add("devices", pc.proofs(on));
        return o;
    }

    private static JsonObject next(Key identity, long number, Pc... pcs) {
        return list("device.list", MAX, identity, 1, number, pcs);
    }

    @BeforeEach
    void begin() throws Exception {
        start();
        TestLimits.raise(api);
        TestLimits.set(api, "connections.max", 16);
    }

    @AfterEach
    void standard() {
        players.forEach(TestPlayer::close);
        DeviceService.resetMs = RESET;
        DeviceService.activeMs = ACTIVE;
        DeviceService.pendingMs = PENDING;
    }

    private TestPlayer on(Profile p) throws IOException {
        TestPlayer t = TestPlayer.login(server.port(), p, "launcher", CAPS);
        players.add(t);
        return t;
    }

    private static JsonObject ok(TestPlayer on, JsonObject request) throws IOException {
        JsonObject r = on.call(request);
        assertEquals("ok", Js.str(r, "op", ""), r.toString());
        return r;
    }

    private static String code(TestPlayer on, JsonObject request) throws IOException {
        JsonObject r = on.call(request);
        return Js.str(r, "op", "").equals("ok") ? "ok" : Js.str(r, "code", "error without a code");
    }

    private static JsonObject packages(String last, String... packages) {
        return Js.op("keys.publish").put("packages", Js.array(List.of(packages), Js::prim)).put("lastResort", last).json();
    }

    private static String somePackage() {
        return KeyFormat.text(random(300));
    }

    private static DeviceList listOf(TestPlayer on, Profile p) throws IOException {
        JsonObject identity = Js.obj(on.ok("{'op':'identity.get','uuid':'" + p.uuid + "'}"), "identity");
        return identity == null ? null : DeviceList.parse(Base64.getDecoder().decode(Js.str(identity, "list", "")));
    }

    private static void gone(TestPlayer t, String code, boolean retry) {
        JsonObject r = t.await("rejected", o -> true);
        assertEquals(code, Js.str(r, "code", ""));
        assertEquals(retry, Js.bool(r, "retry", !retry));
    }

    // ------------------------------------------------------------------ at the same time

    @Test
    void ofTwoListsWithTheSameNumberOneCounts() throws Exception {
        Key identity = new Key();
        Pc first = new Pc();
        TestPlayer a = on(MAX);
        TestPlayer b = on(MAX);
        ok(a, first("identity.create", a, identity, 1, first));
        long number = 1;
        for (int i = 0; i < 10; i++) {
            Pc more = new Pc();
            ok(a, more.register(a, identity));
            JsonObject with = next(identity, number + 1, first, more);
            JsonObject without = next(identity, number + 1, first);
            CompletableFuture<String> one = CompletableFuture.supplyAsync(() -> quietCode(a, with));
            CompletableFuture<String> two = CompletableFuture.supplyAsync(() -> quietCode(b, without));
            List<String> codes = List.of(one.get(), two.get());
            assertEquals(List.of("device.list_outdated", "ok"), codes.stream().sorted().toList());
            number++;
            assertEquals(codes.get(0).equals("ok") ? 4 : 2, listOf(a, MAX).entries().size());
            ok(a, next(identity, ++number, first));
        }
        restart();
        assertEquals(number, listOf(on(MAX), MAX).number());
    }

    private static String quietCode(TestPlayer on, JsonObject request) {
        try {
            return code(on, request);
        } catch (IOException e) {
            throw new AssertionError(e);
        }
    }

    @Test
    void ofTwoNewIdentitiesAtOnceOneCounts() throws Exception {
        TestPlayer a = on(MAX);
        TestPlayer b = on(MAX);
        JsonObject one = first("identity.create", a, new Key(), 1, new Pc());
        JsonObject two = first("identity.create", b, new Key(), 1, new Pc());
        CompletableFuture<String> x = CompletableFuture.supplyAsync(() -> quietCode(a, one));
        CompletableFuture<String> y = CompletableFuture.supplyAsync(() -> quietCode(b, two));
        assertEquals(List.of("identity.exists", "ok"), List.of(x.get(), y.get()).stream().sorted().toList());
    }

    @Test
    void aNewIdentityEndsTheConnectionsOfTheOldDevices() throws Exception {
        DeviceService.activeMs = 0;
        Key identity = new Key();
        Pc first = new Pc();
        TestPlayer old = on(MAX);
        ok(old, first("identity.create", old, identity, 1, first));
        ok(old, first.hello(old));
        ok(old, packages(somePackage(), somePackage()));
        TestPlayer nobody = on(MAX); // is no device yet, so it stays
        Pc second = new Pc();
        JsonObject answer = ok(nobody, first("identity.reset", nobody, new Key(), 2, second));
        assertFalse(answer.has("due"));
        gone(old, "device.unknown", true);
        ok(nobody, second.hello(nobody));
        nobody.await("device.changed", o -> true);
        assertEquals(2, listOf(nobody, MAX).generation());
        TestPlayer again = on(MAX);
        assertEquals("device.unknown", code(again, first.hello(again)));
    }

    private static JsonObject cancel(TestPlayer on, Key identity, byte[] challenge) {
        return Js.op("identity.reset.cancel").put("sig", identity.sign("ResetCancel",
                new KeyFormat.Bytes().id(on.profile.uuid).add(identity.pub).add(challenge).get())).json();
    }

    /** A login is enough to block every PC and to ask for a new identity, but the identity is worth more. */
    @Test
    void aBlockedPcRefusesANewIdentity() throws Exception {
        Key identity = new Key();
        Pc first = new Pc();
        TestPlayer a = on(MAX);
        ok(a, first("identity.create", a, identity, 1, first));
        ok(a, first.hello(a));
        TestPlayer thief = on(MAX);
        ok(thief, Js.op("device.revoke").put("pc", first.id).json());
        gone(a, "device.unknown", true);
        Key theirs = new Key();
        Pc other = new Pc();
        assertTrue(Js.num(ok(thief, first("identity.reset", thief, theirs, 2, other)), "due", 0) > 0, "a blocked PC was there lately too");

        TestPlayer again = on(MAX);
        assertTrue(Js.num(Js.obj(Js.obj(again.welcome, "e2ee"), "reset"), "due", 0) > 0);
        assertEquals("device.unknown", code(again, first.hello(again)));
        assertEquals("device.not_signed_in", thief.code("{'op':'identity.reset.cancel'}"));
        assertEquals("device.invalid", thief.code("{'op':'identity.reset.cancel','sig':'AAAA'}"));
        assertEquals("device.invalid", code(thief, cancel(thief, theirs, challenge(thief))), "that one does not count yet");
        assertEquals("device.invalid", code(thief, cancel(again, identity, challenge(again))), "of another connection");
        assertEquals("device.invalid", code(again, cancel(again, identity, challenge(a))), "of an old connection");
        JsonObject elsewhere = Js.op("identity.reset.cancel").put("sig", identity.sign("Recovery",
                new KeyFormat.Bytes().id(MAX.uuid).add(identity.pub).add(challenge(again)).get())).json();
        assertEquals("device.invalid", code(again, elsewhere), "for another purpose");
        assertFalse(Js.obj(on(MAX).welcome, "e2ee").get("reset").isJsonNull());

        TestLimits.set(api, "rate.devices.signatures", 1);
        TestLimits.set(api, "rate.devices.changes", 5);
        for (int i = 0; i < 8; i++) {
            thief.code("{'op':'device.reject','pc':'" + first.id + "'}");
        }
        String limited = code(thief, cancel(thief, theirs, challenge(thief)));
        assertTrue(limited.startsWith("rate."), limited);
        ok(again, cancel(again, identity, challenge(again)));
        thief.await("identity.reset", o -> !o.has("due"));
        ok(again, cancel(again, identity, challenge(again)));
        restart();
        TestPlayer later = on(MAX);
        assertTrue(Js.obj(later.welcome, "e2ee").get("reset").isJsonNull());
        assertEquals(1, listOf(later, MAX).generation());
    }

    /** Signs in with what this makes of the challenge, null for nothing; the welcome, or null if there was no place. */
    private JsonObject signIn(Function<byte[], String> proof, List<WireClient> open) throws IOException {
        WireClient w = WireClient.open(server.port(), o -> {
        });
        open.add(w);
        w.send(Js.op("hello").put("v", Rules.PROTOCOL).put("profile", MAX.json()).put("client", "launcher")
                .put("caps", Js.array(CAPS, Js::prim)).toString());
        JsonObject challenge = w.expect("challenge");
        String sig = proof.apply(Base64.getDecoder().decode(Js.str(challenge, "e2ee", "")));
        w.send((sig == null ? Js.op("login") : Js.op("login").put("e2eeSig", sig)).toString());
        JsonObject r = w.nextOfLogin();
        if (Js.str(r, "op", "").equals("welcome")) {
            assertEquals(Js.str(challenge, "e2ee", ""), Js.str(Js.obj(r, "e2ee"), "challenge", ""));
            return r;
        }
        assertEquals("account.too_many_connections", Js.str(r, "code", ""));
        assertFalse(Js.bool(r, "retry", true));
        return null;
    }

    private static String login(Key identity, Profile p, byte[] challenge) {
        return identity.sign("Login", new KeyFormat.Bytes().id(p.uuid).add(identity.pub).add(challenge).get());
    }

    /** Whoever stole the session can take all places, but not keep out who has the identity. */
    @Test
    void theIdentityGetsAPlace() throws Exception {
        Key identity = new Key();
        Pc first = new Pc();
        TestPlayer a = on(MAX);
        ok(a, first("identity.create", a, identity, 1, first));
        TestPlayer friend = on(TOBY);
        TestPlayer.befriend(a, friend);
        a.close();
        SocialServerTest.await(() -> Js.list(api.sessions(MAX.uuid), "sessions", x -> x).isEmpty(), "the end");
        TestLimits.set(api, "connections.max", 3);
        TestPlayer device = on(MAX);
        ok(device, first.hello(device));
        TestPlayer one = on(MAX);
        TestPlayer two = on(MAX);
        List<WireClient> open = new ArrayList<>();
        try {
            byte[] other = random(32);
            for (Function<byte[], String> wrong : List.<Function<byte[], String>>of(c -> null, c -> "", c -> "AAAA",
                    c -> login(new Key(), MAX, c), c -> login(identity, TOBY, c), c -> login(identity, MAX, other),
                    c -> login(first.launcher, MAX, c), c -> identity.sign("ResetCancel",
                            new KeyFormat.Bytes().id(MAX.uuid).add(identity.pub).add(c).get()))) {
                assertNull(signIn(wrong, open));
            }
            friend.told.clear();
            assertNotNull(signIn(c -> login(identity, MAX, c), open));
            gone(one, "account.too_many_connections", false);
            two.ok("{'op':'device.all'}");
            assertNotNull(signIn(c -> login(identity, MAX, c), open));
            gone(two, "account.too_many_connections", false);
            assertNull(signIn(c -> login(identity, MAX, c), open), "all of them proved something");
            device.ok("{'op':'device.all'}");
            assertEquals(3, Js.list(api.sessions(MAX.uuid), "sessions", x -> x).size());
            friend.ok("{'op':'device.all'}");
            assertTrue(friend.all("presence").stream().noneMatch(o -> o.toString().contains("OFFLINE")), "never away");
        } finally {
            open.forEach(WireClient::close);
        }
    }

    /** A proof for an identity that does not count any more is none. */
    @Test
    void theOldIdentityKeepsNoPlace() throws Exception {
        DeviceService.activeMs = 0;
        Key old = new Key();
        Key next = new Key();
        TestPlayer a = on(MAX);
        ok(a, first("identity.create", a, old, 1, new Pc()));
        TestLimits.set(api, "connections.max", 2);
        List<WireClient> open = new ArrayList<>();
        try {
            assertNotNull(signIn(c -> login(old, MAX, c), open));
            Pc pc = new Pc();
            ok(a, first("identity.reset", a, next, 2, pc));
            ok(a, pc.hello(a));
            assertNull(signIn(c -> login(old, MAX, c), open));
            assertNotNull(signIn(c -> login(next, MAX, c), open));
            a.ok("{'op':'device.all'}");
            open.get(0).awaitClosed();
        } finally {
            open.forEach(WireClient::close);
        }
    }

    /** Clients that know nothing of keys see no difference, and what they send does not count. */
    @Test
    void anOldClientGetsTheOldChallenge() throws Exception {
        Key identity = new Key();
        TestPlayer a = on(MAX);
        ok(a, first("identity.create", a, identity, 1, new Pc()));
        TestLimits.set(api, "connections.max", 2);
        try (TestPlayer b = TestPlayer.login(server.port(), MAX, "game", List.of());
             WireClient w = WireClient.open(server.port(), o -> {
             })) {
            w.send(Js.op("hello").put("v", Rules.PROTOCOL).put("profile", MAX.json()).put("client", "game").toString());
            assertEquals(Set.of("op", "serverId", "dev"), w.expect("challenge").keySet());
            w.send(Js.op("login").put("e2eeSig", login(identity, MAX, random(32))).toString());
            assertEquals("account.too_many_connections", Js.str(w.expect("rejected"), "code", ""));
            assertFalse(b.welcome.has("e2ee"));
        }
    }

    /** Without a proof there is no place in the lane, so nobody can fill it with that. */
    @Test
    void aRefusalWithoutProofDoesNotWait() throws Exception {
        Key identity = new Key();
        Pc first = new Pc();
        TestPlayer a = on(MAX);
        TestPlayer thief = on(MAX);
        ok(a, first("identity.create", a, identity, 1, first));
        assertTrue(Js.num(ok(thief, first("identity.reset", thief, new Key(), 2, new Pc())), "due", 0) > 0);
        CountDownLatch hold = new CountDownLatch(1);
        store.hold = hold;
        try {
            CompletableFuture<JsonObject> slow = thief.wire.request(Js.op("device.rename").put("pc", first.id).put("name", "Other").json());
            for (int i = 0; i < 40; i++) {
                assertEquals("device.not_signed_in", thief.code("{'op':'identity.reset.cancel'}"));
            }
            CompletableFuture<JsonObject> refused = a.wire.request(cancel(a, identity, challenge(a)));
            store.hold = null;
            hold.countDown();
            assertEquals("ok", Js.str(slow.get(20, TimeUnit.SECONDS), "op", ""));
            assertEquals("ok", Js.str(refused.get(20, TimeUnit.SECONDS), "op", ""));
            thief.await("identity.reset", o -> !o.has("due"));
        } finally {
            store.hold = null;
            hold.countDown();
        }
    }

    /** An own request that was replaced by one of somebody else can be told apart. */
    @Test
    void aRequestNamesItsIdentity() throws Exception {
        TestPlayer a = on(MAX);
        ok(a, first("identity.create", a, new Key(), 1, new Pc()));
        for (Key k : List.of(new Key(), new Key())) {
            long due = Js.num(ok(a, first("identity.reset", a, k, 2, new Pc())), "due", 0);
            String key = KeyFormat.text(k.pub);
            JsonObject told = a.await("identity.reset", o -> key.equals(Js.str(o, "identity", "")));
            assertEquals(due, Js.num(told, "due", 0));
            JsonObject reset = Js.obj(Js.obj(on(MAX).welcome, "e2ee"), "reset");
            assertEquals(key, Js.str(reset, "identity", ""));
            assertEquals(due, Js.num(reset, "due", 0));
        }
    }

    @Test
    void afterTheWaitTheOldIdentityRefusesNothing() throws Exception {
        DeviceService.resetMs = 1000;
        Key old = new Key();
        Key next = new Key();
        TestPlayer a = on(MAX);
        ok(a, first("identity.create", a, old, 1, new Pc()));
        assertTrue(Js.num(ok(a, first("identity.reset", a, next, 2, new Pc())), "due", 0) > 0);
        a.await("identity.reset", o -> !o.has("due"));
        assertEquals(2, listOf(a, MAX).generation());
        assertEquals("device.invalid", code(a, cancel(a, old, challenge(a))));
        ok(a, cancel(a, next, challenge(a)));
        assertEquals(2, listOf(a, MAX).generation());
    }

    /** Nobody could refuse it while the account is locked. */
    @Test
    void aBannedAccountGetsNoNewIdentity() throws Exception {
        DeviceService.resetMs = 3000;
        Key identity = new Key();
        TestPlayer a = on(MAX);
        ok(a, first("identity.create", a, identity, 1, new Pc()));
        assertTrue(Js.num(ok(a, first("identity.reset", a, new Key(), 2, new Pc())), "due", 0) > 0);
        on(MOD);
        rank(MOD, "team");
        long ban = Js.num(api.sanction(MOD.uuid, MAX.uuid, "ban", "test", 0), "id", 0);
        Thread.sleep(5000);
        assertTrue(api.lift(MOD.uuid, ban));
        a = on(MAX);
        assertEquals(1, listOf(a, MAX).generation());
        assertTrue(Js.obj(a.welcome, "e2ee").get("reset").isJsonNull());
    }

    @Test
    void aPcThatWasReplacedCannotBeLetInAnyMore() throws Exception {
        Key identity = new Key();
        Pc first = new Pc();
        Pc second = new Pc();
        Pc third = new Pc();
        TestPlayer a = on(MAX);
        ok(a, first("identity.create", a, identity, 1, first));
        ok(a, second.register(a, identity));
        ok(a, third.register(a, identity));
        assertEquals("device.pending_expired", code(a, next(identity, 2, first, second)));
        assertEquals("device.invalid", code(a, next(identity, 2, first, new Pc())));
        ok(a, next(identity, 2, first, third));
        assertTrue(Js.obj(on(MAX).welcome, "e2ee").get("pending").isJsonNull());
    }

    // ------------------------------------------------------------------ the store

    @Test
    void whatCannotBeStoredDoesNotCount() throws Exception {
        Key identity = new Key();
        Pc first = new Pc();
        TestPlayer a = on(MAX);
        TestPlayer b = on(TOBY);
        TestPlayer.befriend(a, b);
        ok(a, first("identity.create", a, identity, 1, first));
        ok(a, first.hello(a));
        ok(a, packages(somePackage(), somePackage()));
        store.broken = true;
        assertEquals("server.internal", code(a, next(identity, 2, first)));
        assertEquals("server.internal", code(a, packages(null, somePackage())));
        assertEquals("server.internal", code(b, claimOf(MAX)), "a package that may be given out again");
        store.broken = false;
        assertEquals(1, listOf(b, MAX).number());
        List<JsonObject> got = Js.list(ok(b, claimOf(MAX)), "packages", x -> x);
        assertEquals(1, got.size());
        assertFalse(Js.bool(got.get(0), "lastResort", true), "the one package is still there");
        ok(a, next(identity, 2, first));
    }

    /** Also if the change itself leaves the identity alone: the account may have been deleted and made again. */
    @Test
    void aChangeOnlyCountsForTheIdentityItWasMadeFrom() throws Exception {
        Key identity = new Key();
        Pc first = new Pc();
        TestPlayer a = on(MAX);
        TestPlayer b = on(TOBY);
        ok(a, first("identity.create", a, identity, 1, first));
        ok(b, first("identity.create", b, new Key(), 1, new Pc()));
        Keyring one = store.keyring(MAX.uuid);
        Keyring other = store.keyring(TOBY.uuid); // the same generation and number, but another key
        byte[] data = new byte[89];
        data[0] = 1;
        assertThrows(IOException.class, () -> store.saveKeyring(MAX.uuid, other, other.withRecovery(data)));
        assertThrows(IOException.class, () -> store.saveKeyring(MAX.uuid, Keyring.NONE, Keyring.NONE.withRecovery(data)));
        ok(a, next(identity, 2, first));
        assertThrows(IOException.class, () -> store.saveKeyring(MAX.uuid, one, one.withRecovery(data)));
        assertNull(store.keyring(MAX.uuid).recovery());
        Keyring now = store.keyring(MAX.uuid);
        store.saveKeyring(MAX.uuid, now, now.withRecovery(data));
        assertArrayEquals(data, store.keyring(MAX.uuid).recovery());
    }

    private static JsonObject claimOf(Profile p) {
        return Js.op("keys.claim").put("uuid", p.uuid).json();
    }

    /** The database has it, but the answer got lost: then it counts, and everybody hears of it. */
    @Test
    void whatIsStoredCountsWithoutAnAnswer() throws Exception {
        TestPlayer a = on(MAX);
        TestPlayer b = on(TOBY);
        TestPlayer.befriend(a, b);
        store.lostAnswer = true;
        JsonObject create = first("identity.create", a, new Key(), 1, new Pc());
        assertEquals("server.internal", code(a, create));
        assertEquals("identity.exists", code(a, create));
        assertEquals(1, listOf(b, MAX).number());
        a.await("device.changed", o -> o.get("identity").isJsonObject());
        b.await("identity.changed", o -> MAX.uuid.equals(Js.str(o, "uuid", "")));
    }

    @Test
    void theSameLastResortChangesNothing() throws Exception {
        Pc first = new Pc();
        TestPlayer a = on(MAX);
        ok(a, first("identity.create", a, new Key(), 1, first));
        ok(a, first.hello(a));
        assertEquals(0, Js.num(a.await("keys.low", o -> true), "count", -1));
        String last = somePackage();
        String one = somePackage();
        assertEquals(1, Js.num(ok(a, packages(last, one)), "count", -1));
        assertEquals(1, Js.num(ok(a, packages(last)), "count", -1));
        assertEquals("keys.invalid", code(a, packages(null)));
        assertEquals("keys.invalid", code(a, packages(null, somePackage(), one)), "one of them is known");
        assertEquals("keys.invalid", code(a, packages(one)), "no last resort any more");
        assertEquals("keys.invalid", code(a, Js.op("keys.publish").put("lastResort", last).json()), "no packages at all");
        assertEquals(1, Js.num(ok(a, packages(last)), "count", -1), "all or none");
    }

    // ------------------------------------------------------------------ for the launcher over REST

    @Test
    void pcsAndConnectionsOfTheAccount() throws Exception {
        Key identity = new Key();
        Pc first = new Pc();
        Pc second = new Pc();
        TestPlayer a = on(MAX);
        TestPlayer other = on(MAX);
        TestPlayer b = on(TOBY);
        ok(a, first("identity.create", a, identity, 1, first));
        ok(other, second.register(other, identity));
        assertEquals(List.of("active", "pending"), states());
        ok(a, next(identity, 2, first, second));
        ok(other, second.hello(other));

        List<JsonObject> sessions = Js.list(api.sessions(MAX.uuid), "sessions", x -> x);
        assertEquals(2, sessions.size());
        String session = Js.str(Js.obj(other.welcome, "e2ee"), "session", "");
        JsonObject s = sessions.stream().filter(x -> session.equals(Js.str(x, "id", ""))).findFirst().orElseThrow();
        assertEquals("launcher", Js.str(s, "kind", ""));
        assertEquals(second.launcher.id(), Js.str(s, "device", ""));
        assertFalse(api.sessions(MAX.uuid).toString().contains("127.0.0.1"));
        assertFalse(api.endSession(TOBY.uuid, session), "of somebody else");

        refused("device.unknown", () -> api.revokeDevice(TOBY.uuid, second.id));
        refused("device.unknown", () -> api.revokeDevice(MAX.uuid, "x"));
        api.revokeDevice(MAX.uuid, second.id);
        gone(other, "device.unknown", true);
        assertEquals(List.of("active", "blocked"), states());
        ok(a, next(identity, 3, first));
        assertEquals(List.of("active"), states());

        String own = Js.str(Js.obj(a.welcome, "e2ee"), "session", "");
        assertTrue(api.endSession(MAX.uuid, own));
        gone(a, "account.session_ended", false);
        assertFalse(api.endSession(MAX.uuid, own));
        assertTrue(Js.list(api.devices(TOBY.uuid), "pcs", x -> x).isEmpty());
        b.ok("{'op':'device.all'}");
    }

    private List<String> states() {
        return Js.list(api.devices(MAX.uuid), "pcs", x -> Js.str(x, "state", "")).stream().sorted().toList();
    }

    /** The device it removes may be its own; it still gets its answer. */
    @Test
    void aPcRemovesItself() throws Exception {
        Pc first = new Pc();
        TestPlayer a = on(MAX);
        ok(a, first("identity.create", a, new Key(), 1, first));
        ok(a, first.hello(a));
        ok(a, Js.op("device.revoke").put("pc", first.id).json());
        gone(a, "device.unknown", true);
    }

    // ------------------------------------------------------------------ limits

    @Test
    void wrongSignaturesHaveALimitOfTheirOwn() throws Exception {
        Key identity = new Key();
        Pc first = new Pc();
        TestPlayer a = on(MAX);
        ok(a, first("identity.create", a, identity, 1, first));
        TestLimits.set(api, "rate.devices.signatures", 2);
        JsonObject wrong = next(identity, 2, first);
        wrong.addProperty("sig", new Key().sign("DeviceList", Base64.getDecoder().decode(Js.str(wrong, "list", ""))));
        assertEquals("device.invalid", code(a, wrong));
        assertEquals("device.invalid", code(a, wrong));
        String limited = code(a, wrong);
        assertTrue(limited.startsWith("rate."), limited);
        assertEquals(limited, code(a, next(identity, 2, first)), "also the right one tells nothing now");
        assertEquals(1, listOf(a, MAX).number());
    }

    @Test
    void withoutAnIdentityThereIsNothing() throws Exception {
        TestPlayer a = on(MAX);
        JsonObject e2ee = Js.obj(a.welcome, "e2ee");
        assertTrue(e2ee.get("identity").isJsonNull());
        assertFalse(Js.bool(e2ee, "recovery", true));
        assertNull(listOf(a, MAX));
        assertTrue(a.ok("{'op':'recovery.get'}").get("data").isJsonNull());
        assertEquals("identity.missing", code(a, new Pc().register(a, new Key())));
        assertEquals("identity.missing", code(a, next(new Key(), 1, new Pc())));
        assertEquals("device.not_signed_in", code(a, packages(null, somePackage())));
        assertEquals("device.not_signed_in", a.code("{'op':'identity.reset.cancel'}"));
        assertEquals("identity.missing", code(a, cancel(a, new Key(), challenge(a))));
    }
}
