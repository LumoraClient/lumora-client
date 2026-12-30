package dev.lumora.social.server;

import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import dev.lumora.social.Js;
import dev.lumora.social.model.Profile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Somebody has the session of Minecraft but not the identity, and takes what a login can take: every connection, every turn. */
@Timeout(180)
class StolenSessionTest extends DeviceFixture {
    private static final int PLACES = 6;
    private static final List<String> OLD = List.of(); // what clients 0.4.6 say they understand

    private TestPc begin() throws Exception {
        start();
        TestPc a = computer(MAX, "A");
        SocialServerTest.await(() -> sessions(MAX) == 0, "the end of the first connection");
        TestLimits.set(api, "connections.max", PLACES);
        return a;
    }

    private int sessions(Profile p) {
        return Js.list(api.sessions(p.uuid), "sessions", x -> x).size();
    }

    /** Every place, in turn by a new client and by one of 0.4.6. */
    private List<TestPlayer> takeAll() throws IOException {
        List<TestPlayer> all = new ArrayList<>();
        for (int i = sessions(MAX); i < PLACES; i++) {
            all.add(i % 2 == 0 ? connect(MAX) : connect(MAX, OLD));
        }
        return all;
    }

    /** The answer to a login: "welcome", or why not. The connection ends. */
    private String tried(List<String> caps, Function<JsonObject, JsonElement> proof) throws IOException {
        try (WireClient c = WireClient.open(server.port(), o -> { })) {
            c.logIn(MAX, "launcher", caps, proof);
            JsonObject o = c.nextOfLogin();
            if (Js.str(o, "op", "").equals("rejected")) {
                assertFalse(Js.bool(o, "retry", true), o.toString());
            }
            return Js.str(o, "code", Js.str(o, "op", ""));
        }
    }

    private static void stillThere(List<TestPlayer> all) throws IOException {
        for (TestPlayer t : all) {
            t.wire.sync();
        }
    }

    // ------------------------------------------------------------------ every connection

    @Test
    void theOwnerGetsInAndTheThiefDoesNot() throws Exception {
        TestPc a = begin();
        List<TestPlayer> thief = takeAll();
        thief.get(0).ok("{'op':'device.revoke','pc':'" + a.id + "'}");
        TestPc theirs = new TestPc(MAX.uuid, "Dieb");
        theirs.reset(thief.get(0));
        assertEquals("account.too_many_connections", tried(TestPlayer.CAPS, null));
        assertEquals("account.too_many_connections", tried(OLD, null));

        TestPlayer owner = connect(MAX, a);
        JsonObject end = thief.get(0).wire.expect("rejected");
        assertEquals("account.too_many_connections", Js.str(end, "code", ""));
        assertFalse(Js.bool(end, "retry", true), "or two of them would push each other out again and again");
        thief.get(0).wire.awaitClosed();
        stillThere(thief.subList(1, PLACES));
        assertEquals(PLACES, sessions(MAX));

        // with a login alone nobody is pushed out, whatever comes with it
        for (int i = 0; i < 2 * PLACES; i++) {
            assertEquals("account.too_many_connections", tried(i % 2 == 0 ? TestPlayer.CAPS : OLD, null));
            assertEquals("account.too_many_connections", tried(TestPlayer.CAPS, theirs::login));
        }
        stillThere(thief.subList(1, PLACES));
        assertEquals(E2ee.b64(theirs.pinned), Js.str(Js.obj(TestPc.e2ee(owner), "reset"), "identity", ""));
        TestPc.ok(owner, a.cancel(owner));
        assertArrayEquals(a.list.bytes(), TestPc.read(TestPc.identityOf(owner, MAX.uuid), MAX.uuid).bytes());
        assertNull(Js.obj(TestPc.e2ee(connect(MAX, a)), "reset"));
    }

    /** One after the other, the oldest first; what has proven to be a device or to have the identity stays. */
    @Test
    void onlyWhoProvedNothingHasToGo() throws Exception {
        TestPc a = begin();
        TestPlayer game = a.hello(connect(MAX), E2ee.GAME);
        List<TestPlayer> thief = takeAll();
        List<TestPlayer> owners = new ArrayList<>(List.of(game));
        for (TestPlayer next : thief) {
            owners.add(connect(MAX, a));
            next.wire.awaitClosed();
            assertEquals(PLACES, sessions(MAX));
            stillThere(owners);
            stillThere(thief.subList(thief.indexOf(next) + 1, thief.size()));
        }
        assertEquals("account.too_many_connections", tried(TestPlayer.CAPS, a::login), "as always when all of them are the own ones");
        stillThere(owners);
    }

    @Test
    void whileThereIsRoomNothingChanges() throws Exception {
        TestPc a = begin();
        TestPlayer old = connect(MAX, OLD); // a game with 0.4.6
        TestPlayer game = connect(MAX);
        for (int i = 0; i < 3; i++) {
            connect(MAX, a);
        }
        // a wrong proof is none, and no reason to refuse
        assertEquals("welcome", tried(TestPlayer.CAPS, c -> Js.prim("x")));
        SocialServerTest.await(() -> sessions(MAX) == PLACES - 1, "the end of the last one");
        connect(MAX, a);
        stillThere(List.of(old, game));
        connect(MAX, a);
        assertEquals("account.too_many_connections", Js.str(old.wire.expect("rejected"), "code", ""));
        stillThere(List.of(game));
    }

    @Test
    void aWrongProofPushesNobodyOut() throws Exception {
        TestPc a = begin();
        List<TestPlayer> thief = takeAll();
        TestPc theirs = new TestPc(MAX.uuid, "Dieb");
        theirs.reset(thief.get(0));
        byte[] foreign = TestPc.challenge(thief.get(0));
        List<Function<byte[], byte[]>> wrong = List.of(c -> new byte[0], c -> new byte[64], c -> new byte[65],
                c -> theirs.identity.sign("Login", E2ee.login(MAX.uuid, theirs.pinned, c)),
                c -> theirs.identity.sign("Login", E2ee.login(MAX.uuid, a.pinned, c)),
                c -> a.launcher.sign("Login", E2ee.login(MAX.uuid, a.pinned, c)),
                c -> a.identity.sign("Login", E2ee.login(MAX.uuid, a.pinned, foreign)),
                c -> a.identity.sign("Login", E2ee.login(TOBY.uuid, a.pinned, c)),
                c -> a.identity.sign("Login", E2ee.login(MAX.uuid, theirs.pinned, c)),
                c -> a.identity.sign("ResetCancel", E2ee.login(MAX.uuid, a.pinned, c)),
                c -> a.identity.raw(E2ee.login(MAX.uuid, a.pinned, c)),
                c -> E2ee.malleable(a.identity.sign("Login", E2ee.login(MAX.uuid, a.pinned, c))));
        for (Function<byte[], byte[]> w : wrong) {
            assertEquals("account.too_many_connections", tried(TestPlayer.CAPS, c ->
                    Js.prim(E2ee.b64(w.apply(E2ee.b64(Js.str(c, "e2ee", "")))))), "wrong proof " + wrong.indexOf(w));
        }
        for (JsonElement w : List.of(JsonNull.INSTANCE, new JsonPrimitive(1), Js.prim("%"), new JsonObject(), Js.prim("A".repeat(9_000)))) {
            assertEquals("account.too_many_connections", tried(TestPlayer.CAPS, c -> w));
        }
        // the proof for a login is no proof for anything else
        TestPlayer t = thief.get(0);
        JsonObject cancel = Js.op("identity.reset.cancel").put("sig", E2ee.b64(a.identity.sign("Login",
                E2ee.login(MAX.uuid, a.pinned, TestPc.challenge(t))))).json();
        assertEquals("device.invalid", TestPc.code(t, cancel));
        stillThere(thief);
        assertEquals(PLACES, sessions(MAX));
    }

    /** The identity was replaced: the old one does not get in any more, the new one does. */
    @Test
    void theIdentityOfNowCounts() throws Exception {
        TestPc a = begin();
        DeviceService.activeMs = 0;
        TestPc fresh = new TestPc(MAX.uuid, "B");
        TestPlayer t = connect(MAX);
        assertFalse(fresh.reset(t).has("due"));
        takeAll();
        assertEquals("account.too_many_connections", tried(TestPlayer.CAPS, a::login));
        connect(MAX, fresh);
        t.wire.awaitClosed();
    }

    @Test
    void theOwnerAlsoGetsInAmongManyTries() throws Exception {
        TestPc a = begin();
        takeAll();
        int owners = 3;
        AtomicInteger thieves = new AtomicInteger();
        List<CompletableFuture<Void>> all = new ArrayList<>();
        List<TestPlayer> in = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            boolean owner = i % 7 == 3;
            CompletableFuture<Void> done = new CompletableFuture<>();
            all.add(done);
            Thread.ofVirtual().start(() -> {
                try {
                    if (owner) {
                        TestPlayer t = TestPlayer.login(server.port(), MAX, "launcher", a::login);
                        synchronized (in) {
                            in.add(t);
                        }
                    } else if (tried(TestPlayer.CAPS, null).equals("welcome")) {
                        thieves.incrementAndGet();
                    }
                    done.complete(null);
                } catch (IOException | RuntimeException | AssertionError e) {
                    done.completeExceptionally(e);
                }
            });
        }
        try {
            for (CompletableFuture<Void> f : all) {
                f.get(60, TimeUnit.SECONDS);
            }
            assertEquals(owners, in.size());
            stillThere(in);
            assertEquals(0, thieves.get(), "there never was a free place");
            assertEquals(PLACES, sessions(MAX));
        } finally {
            in.forEach(TestPlayer::close);
        }
    }

    /** Clients of 0.4.6 get what they always got, and new ones the random bytes they have to sign, the same as after the login. */
    @Test
    void onlyNewClientsHearOfIt() throws Exception {
        begin();
        for (List<String> caps : List.of(OLD, List.of("account", "privacy"), TestPlayer.CAPS)) {
            boolean knows = caps.contains("e2ee.keys");
            try (WireClient c = WireClient.open(server.port(), o -> { })) {
                JsonObject challenge = c.logIn(MAX, "game", caps, null);
                assertEquals(knows ? Set.of("op", "serverId", "dev", "e2ee") : Set.of("op", "serverId", "dev"), challenge.keySet());
                JsonObject welcome = c.expect("welcome");
                assertEquals(knows, welcome.has("e2ee"));
                if (knows) {
                    assertEquals(32, E2ee.b64(Js.str(challenge, "e2ee", "")).length);
                    assertEquals(Js.str(Js.obj(welcome, "e2ee"), "challenge", ""), Js.str(challenge, "e2ee", ""));
                }
            }
        }
    }

    // ------------------------------------------------------------------ every turn

    /** What has no proof is refused before it waits for anything; what has one waits, and is done. */
    @Test
    void refusalsWithoutAProofTakeNoTurn() throws Exception {
        TestPc a = begin();
        TestPlayer owner = connect(MAX, a);
        TestPlayer stolen = connect(MAX);
        TestPc theirs = new TestPc(MAX.uuid, "Dieb");
        theirs.reset(stolen);
        CompletableFuture<Runnable> held = store.holdNext();
        CompletableFuture<JsonObject> first = stolen.wire.request(TestPlayer.json("{'op':'device.rename','pc':'" + a.id + "','name':'x'}"));
        Runnable go = held.get(30, TimeUnit.SECONDS);
        CompletableFuture<JsonObject> refusal;
        try {
            for (int i = 0; i < 40; i++) { // more than may wait
                assertEquals("device.not_signed_in", stolen.code("{'op':'identity.reset.cancel'}"));
            }
            refusal = owner.wire.request(a.cancel(owner));
            owner.wire.sync();
            assertFalse(refusal.isDone());
        } finally {
            go.run();
        }
        assertEquals("ok", Js.str(WireClient.answer(first, "device.rename"), "op", ""));
        assertEquals("ok", Js.str(WireClient.answer(refusal, "identity.reset.cancel"), "op", ""));
        assertNull(Js.obj(TestPc.e2ee(connect(MAX)), "reset"));
    }

    /** With wrong proofs the turns can be used up for a moment: the owner is told when to try again, and then it counts. */
    @Test
    void whoIsToldToWaitGetsItsTurn() throws Exception {
        TestPc a = begin();
        TestPlayer owner = connect(MAX, a);
        TestPlayer stolen = connect(MAX);
        TestPc theirs = new TestPc(MAX.uuid, "Dieb");
        theirs.reset(stolen);
        CompletableFuture<Runnable> held = store.holdNext();
        List<CompletableFuture<JsonObject>> flood = new ArrayList<>();
        flood.add(stolen.wire.request(TestPlayer.json("{'op':'device.rename','pc':'" + a.id + "','name':'x'}")));
        Runnable go = held.get(30, TimeUnit.SECONDS);
        JsonObject answer;
        try {
            for (int i = 0; i < 40; i++) {
                flood.add(stolen.wire.request(theirs.cancel(stolen)));
            }
            stolen.wire.sync();
            answer = owner.wire.call(a.cancel(owner));
            assertEquals("rate.changes", Js.str(answer, "code", ""));
            assertTrue(Js.num(answer, "retryAfter", 0) > 0, answer.toString());
        } finally {
            go.run();
        }
        for (int i = 0; i < 5 && !"ok".equals(Js.str(answer, "op", "")); i++) { // as the launcher does it
            TimeUnit.MILLISECONDS.sleep(Js.num(answer, "retryAfter", 1000));
            answer = owner.wire.call(a.cancel(owner));
        }
        assertEquals("ok", Js.str(answer, "op", ""), answer.toString());
        for (CompletableFuture<JsonObject> f : flood.subList(1, flood.size())) {
            assertTrue(Set.of("device.invalid", "rate.changes").contains(Js.str(WireClient.answer(f, "wrong proof"), "code", "")));
        }
        assertNull(Js.obj(TestPc.e2ee(connect(MAX)), "reset"));
    }

    // ------------------------------------------------------------------ an account that comes back

    /** The account is deleted and made again while a change of the old one is on its way: nothing of the old one gets into the new. */
    @ParameterizedTest
    @ValueSource(strings = {"device.rename", "device.register", "device.revoke", "recovery.put", "identity.reset", "device.list"})
    void aChangeOfADeletedAccountIsLost(String op) throws Exception {
        begin();
        TestPc a = new TestPc(TOBY.uuid, "Alt").create(connect(TOBY));
        TestPlayer t = connect(TOBY);
        TestPc other = new TestPc(TOBY.uuid, "Alt 2");
        if (op.equals("device.list")) {
            other.register(t);
        } else {
            other.pinned = a.pinned;
            other.nonce = E2ee.random(32);
        }
        JsonObject change = switch (op) {
            case "device.rename" -> TestPlayer.json("{'op':'device.rename','pc':'" + a.id + "','name':'Neuer Name'}");
            case "device.register" -> other.registration(t);
            case "device.revoke" -> TestPlayer.json("{'op':'device.revoke','pc':'" + a.id + "'}");
            case "recovery.put" -> a.backup(E2ee.seal(E2ee.random(32), TOBY.uuid, 1, a.identity, E2ee.random(16), E2ee.random(24)),
                    TestPc.challenge(t));
            case "identity.reset" -> other.creation(t, op, E2ee.Key.create(), 2);
            default -> TestPc.signed(op, a.list.with(other.devices(System.currentTimeMillis())), a.identity);
        };
        CompletableFuture<Runnable> held = store.holdNext();
        CompletableFuture<JsonObject> answer = t.wire.request(change);
        Runnable go = held.get(30, TimeUnit.SECONDS);
        TestPc fresh = new TestPc(TOBY.uuid, "Neu");
        long grace = DeletionService.graceMs;
        try {
            DeletionService.graceMs = 100;
            api.requestDeletion(TOBY.uuid);
            t.wire.awaitClosed();
            assertThrows(IOException.class, () -> WireClient.answer(answer, op), "nobody hears that it was done");
            DeletionService.graceMs = grace;
            TestPlayer[] back = new TestPlayer[1];
            SocialServerTest.await(() -> {
                try {
                    back[0] = connect(TOBY);
                    return true;
                } catch (IOException e) {
                    return false; // is still being deleted
                }
            }, "the end of the deletion");
            assertNull(Js.obj(TestPc.e2ee(back[0]), "identity"));
            api.requestDeletion(TOBY.uuid); // both only so that the new account is stored before the old change goes on
            api.cancelDeletion(TOBY.uuid);
            t = back[0];
        } finally {
            DeletionService.graceMs = grace;
            go.run();
        }
        fresh.create(t);
        for (int i = 0; i < 2; i++) {
            t = connect(TOBY);
            JsonObject e2ee = TestPc.e2ee(t);
            assertArrayEquals(fresh.list.bytes(), TestPc.read(Js.obj(e2ee, "identity"), TOBY.uuid).bytes());
            assertEquals(List.of(), TestPc.blocked(Js.obj(e2ee, "identity")));
            assertNull(Js.obj(e2ee, "pending"));
            assertNull(Js.obj(e2ee, "reset"));
            assertFalse(Js.bool(e2ee, "recovery", true));
            List<JsonObject> pcs = Js.list(t.ok("{'op':'device.all'}"), "pcs", x -> x);
            assertEquals(List.of("Neu"), pcs.stream().map(p -> Js.str(p, "name", "")).toList());
            assertNotNull(fresh.hello(t, E2ee.LAUNCHER));
            restart();
        }
        // and the old keys are free or gone, but never count for the new account
        TestPlayer now = connect(TOBY);
        assertEquals("device.unknown", TestPc.code(now, a.greeting(now, E2ee.GAME)));
    }
}
