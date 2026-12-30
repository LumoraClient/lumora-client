package dev.lumora.social.server;

import com.google.gson.JsonObject;
import dev.lumora.social.Js;
import dev.lumora.social.model.Profile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** KeyPackages: each is given out once, only to those who may write, and nobody can use up those of somebody else. */
@Timeout(180)
class KeyClaimTest extends DeviceFixture {
    private static final Profile NOBODY = new Profile("99999999999999999999999999999999", "Nobody");

    private static JsonObject claim(String uuid) {
        return TestPlayer.json("{'op':'keys.claim','uuid':'" + uuid + "'}");
    }

    private static List<String> data(JsonObject answer) {
        return Js.list(answer, "packages", p -> Js.str(p, "data", ""));
    }

    private static String packages(TestPlayer t, int kind, TestPc pc, int n) throws Exception {
        return Long.toString(pc.packages(t, kind, n, false));
    }

    /** How many packages a device has, by what is stored. */
    private int left(TestPc pc, int kind) throws Exception {
        return store.packages(List.of(pc.device(kind)), 0).get(pc.device(kind));
    }

    // ------------------------------------------------------------------ once each

    @Test
    void everyPackageIsGivenOutOnceAlsoIfManyAskAtOnce() throws Exception {
        start();
        TestLimits.set(api, "friends.max", 100);
        TestLimits.set(api, "keys.packages.day.max", 50);
        TestPlayer owner = connect(MAX);
        List<TestPlayer> friends = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            TestPlayer f = connect(new Profile(String.format("%032x", 0xe0000 + i), "Claim" + i));
            TestPlayer.befriend(f, owner);
            friends.add(f);
        }
        TestPc a = computer(MAX, "A");
        a.hello(owner, E2ee.LAUNCHER);
        assertEquals(50, a.packages(owner, E2ee.LAUNCHER, 50, true));
        List<CompletableFuture<JsonObject>> asked = new ArrayList<>();
        for (int round = 0; round < 7; round++) {
            for (TestPlayer f : friends) {
                asked.add(f.wire.request(claim(MAX.uuid)));
            }
        }
        List<String> single = new ArrayList<>();
        List<String> last = new ArrayList<>();
        for (CompletableFuture<JsonObject> f : asked) {
            JsonObject answer = WireClient.answer(f, "keys.claim");
            List<JsonObject> p = Js.list(answer, "packages", x -> x);
            assertEquals(1, p.size(), answer.toString());
            (Js.bool(p.get(0), "lastResort", false) ? last : single).add(Js.str(p.get(0), "data", ""));
        }
        assertEquals(50, single.size());
        assertEquals(50, new HashSet<>(single).size());
        assertEquals(20, last.size(), "when they are used up, the one of last resort");
        assertEquals(1, new HashSet<>(last).size());
    }

    /** What was given out is gone, whatever happens to the server right after. */
    @Test
    void aCrashGivesNoPackageOutAgain() throws Exception {
        start();
        friends(MAX, TOBY);
        TestPc a = computer(MAX, "A");
        Seat owner = seat(MAX, a, E2ee.GAME);
        owner.hello();
        assertEquals(6, a.packages(owner.on(), E2ee.GAME, 6, true));
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < 3; i++) {
            for (int j = 0; j < 2; j++) {
                List<String> d = data(TestPc.ok(connect(TOBY), claim(MAX.uuid)));
                assertEquals(1, d.size());
                assertTrue(seen.add(d.get(0)), "given out twice");
            }
            crash();
        }
        JsonObject p = Js.list(TestPc.ok(connect(TOBY), claim(MAX.uuid)), "packages", x -> x).get(0);
        assertTrue(Js.bool(p, "lastResort", false), "all six are gone");
        // and the owner cannot give one a second time either
        for (String again : seen) {
            assertEquals("keys.invalid", TestPc.code(owner.on(), TestPc.packages(List.of(again), null)));
        }
    }

    @Test
    void theOwnerIsAskedForMore() throws Exception {
        start();
        friends(MAX, TOBY);
        TestPc a = computer(MAX, "A");
        TestPlayer launcher = a.hello(connect(MAX, "launcher"), E2ee.LAUNCHER);
        assertEquals(0, Js.num(launcher.await("keys.low", o -> true), "count", -1));
        TestPlayer game = a.hello(connect(MAX), E2ee.GAME);
        game.await("keys.low", o -> true);
        assertEquals("26", packages(game, E2ee.GAME, a, 26));
        TestPlayer again = a.hello(connect(MAX), E2ee.GAME);
        again.wire.sync();
        assertEquals(List.of(), again.all("keys.low"), "26 are enough");
        TestPlayer toby = connect(TOBY);
        for (int i = 0; i < 2; i++) {
            assertEquals(Set.of(a.device(E2ee.GAME)), TestPc.claim(toby, MAX.uuid).keySet());
        }
        assertEquals(24, Js.num(game.await("keys.low", o -> Js.num(o, "count", 0) == 24), "count", 0));
        launcher.wire.sync();
        assertTrue(launcher.all("keys.low").stream().allMatch(o -> Js.num(o, "count", -1) == 0), "each only about itself");
        assertEquals(List.of(), toby.all("keys.low"));
        assertEquals("50", packages(game, E2ee.GAME, a, 50), "never more than fifty");
    }

    /** Many friends together must not make a device forget the private parts of packages somebody still uses. */
    @Test
    void aDeviceGivesOutOnlySoManyADay() throws Exception {
        start();
        friends(MAX, TOBY);
        TestPc a = computer(MAX, "A");
        a.packages(a.hello(connect(MAX), E2ee.GAME), E2ee.GAME, 50, true);
        TestLimits.set(api, "keys.packages.day.max", 3);
        for (int i = 0; i < 5; i++) {
            JsonObject p = Js.list(TestPc.ok(connect(TOBY), claim(MAX.uuid)), "packages", x -> x).get(0);
            assertEquals(i >= 3, Js.bool(p, "lastResort", false), "number " + i);
            crash();
        }
        assertEquals(47, left(a, E2ee.GAME));
    }

    /** Only for some devices, and none that belong to somebody else. */
    @Test
    void onlyTheDevicesAskedFor() throws Exception {
        start();
        friends(MAX, TOBY);
        TestPc a = computer(MAX, "A");
        TestPc b = computer(MAX, "B", a);
        for (TestPc pc : List.of(a, b)) {
            pc.packages(pc.hello(connect(MAX), E2ee.GAME), E2ee.GAME, 5, true);
        }
        TestPc c = computer(TOBY, "C");
        String asked = "{'op':'keys.claim','uuid':'" + MAX.uuid + "','devices':['" + b.device(E2ee.GAME) + "','" + c.device(E2ee.GAME) + "']}";
        List<JsonObject> p = Js.list(connect(TOBY).ok(asked), "packages", x -> x);
        assertEquals(List.of(b.device(E2ee.GAME)), p.stream().map(x -> Js.str(x, "device", "")).toList());
        assertEquals(5, left(a, E2ee.GAME));
        assertEquals("device.invalid", connect(TOBY).code("{'op':'keys.claim','uuid':'" + MAX.uuid + "','devices':'x'}"));
        // the own other devices as well
        assertEquals(1, Js.list(connect(MAX).ok(asked), "packages", x -> x).size());
    }

    /** Whoever hides for good gives everybody the same, and an invisible player the same as one who is offline. */
    @Test
    void packagesDoNotTellWhoIsThere() throws Exception {
        start();
        friends(MAX, TOBY);
        TestPc a = computer(MAX, "A");
        TestPlayer max = a.hello(connect(MAX), E2ee.GAME);
        a.packages(max, E2ee.GAME, 3, true);
        String first = E2ee.b64(claimLast(max)); // takes one of the others too
        TestPlayer toby = connect(TOBY);
        max.ok("{'op':'settings.set','presenceMode':'invisible'}");
        max.wire.sync();
        int low = max.all("keys.low").size();
        assertEquals(2, a.packages(max, E2ee.GAME, 20, true), "as if the player had not been there");
        assertFalse(Js.bool(Js.list(TestPc.ok(toby, claim(MAX.uuid)), "packages", x -> x).get(0), "lastResort", true));
        assertEquals(1, left(a, E2ee.GAME));
        assertFalse(Js.bool(Js.list(TestPc.ok(toby, claim(MAX.uuid)), "packages", x -> x).get(0), "lastResort", true));
        assertEquals(List.of(first), data(TestPc.ok(toby, claim(MAX.uuid))), "still the old one of last resort");
        max.wire.sync();
        assertEquals(low, max.all("keys.low").size(), "nobody asks for new ones");
        long keep = DeviceService.lastResortMs;
        DeviceService.lastResortMs = 0; // as if it was three weeks old
        try {
            a.packages(max, E2ee.GAME, 0, true);
        } finally {
            DeviceService.lastResortMs = keep;
        }
        assertFalse(List.of(first).equals(data(TestPc.ok(toby, claim(MAX.uuid)))));

        max.ok("{'op':'settings.set','presenceMode':'online'}");
        assertEquals(20, a.packages(max, E2ee.GAME, 20, false));
        max.ok("{'op':'privacy.set','key':'online','level':'nobody'}");
        assertTrue(Js.bool(Js.list(TestPc.ok(toby, claim(MAX.uuid)), "packages", x -> x).get(0), "lastResort", false));
        assertEquals(20, left(a, E2ee.GAME));
    }

    /** The last resort of the game of a player, as an own connection gets it. */
    private byte[] claimLast(TestPlayer t) throws Exception {
        TestLimits.set(api, "keys.packages.day.max", 1);
        List<JsonObject> p = List.of();
        for (int i = 0; i < 2; i++) {
            p = Js.list(TestPc.ok(t, claim(t.profile.uuid)), "packages", x -> x);
        }
        TestLimits.set(api, "keys.packages.day.max", 25);
        assertTrue(Js.bool(p.get(0), "lastResort", false));
        return E2ee.b64(Js.str(p.get(0), "data", ""));
    }

    // ------------------------------------------------------------------ what may be published

    @Test
    void onlyAFewNewPackagesOfASensibleSize() throws Exception {
        start();
        TestPc a = computer(MAX, "A");
        TestPlayer t = a.hello(connect(MAX), E2ee.GAME);
        String good = E2ee.b64(MlsPackage.create(MAX.uuid, a.game, false));
        List<String> many = new ArrayList<>();
        for (int i = 0; i < 51; i++) {
            many.add(E2ee.b64(MlsPackage.create(MAX.uuid, a.game, false)));
        }
        for (JsonObject wrong : List.of(TestPc.packages(many, null), TestPc.packages(List.of(good, good), null),
                TestPc.packages(List.of(good, ""), null), TestPc.packages(List.of(good, "x"), null), TestPc.packages(List.of(good), ""),
                TestPc.packages(List.of(good, E2ee.b64(new byte[4097])), null), TestPc.packages(List.of(good), E2ee.b64(new byte[4097])),
                TestPc.packages(List.of(good), good))) {
            assertEquals("keys.invalid", TestPc.code(t, wrong), WireClient.cut(wrong));
        }
        assertEquals(0, left(a, E2ee.GAME), "all or nothing");
        // as large as allowed: the server does not look into it, who gets it will
        byte[] large = E2ee.random(4096);
        TestPc.ok(t, TestPc.packages(List.of(good, E2ee.b64(large)), null));
        assertEquals("keys.invalid", TestPc.code(t, TestPc.packages(List.of(good), null)), "once is enough");

        // the same package from another device or account
        TestPc other = computer(TOBY, "T");
        TestPlayer toby = other.hello(connect(TOBY), E2ee.GAME);
        assertEquals("keys.invalid", TestPc.code(toby, TestPc.packages(List.of(good), null)));
    }

    /** Who gets a broken or foreign package finds out; the server cannot know. */
    @Test
    void aWrongPackageHarmsNobodyWhoChecks() throws Exception {
        start();
        friends(MAX, TOBY);
        TestPc a = computer(MAX, "A");
        TestPlayer t = a.hello(connect(MAX), E2ee.GAME);
        byte[] cut = java.util.Arrays.copyOf(MlsPackage.create(MAX.uuid, a.game, false), 100);
        byte[] signature = MlsPackage.create(MAX.uuid, a.game, false);
        signature[signature.length - 1] ^= 1;
        List<byte[]> wrong = List.of(cut, signature, MlsPackage.create(MAX.uuid, a.launcher, false),
                MlsPackage.create(MAX.uuid, E2ee.Key.create(), false), MlsPackage.create(TOBY.uuid, a.game, false), E2ee.random(300));
        for (byte[] w : wrong) {
            TestPc.ok(t, TestPc.packages(List.of(E2ee.b64(w)), null));
        }
        TestPlayer toby = connect(TOBY);
        E2ee.DeviceList list = TestPc.read(TestPc.identityOf(toby, MAX.uuid), MAX.uuid);
        for (int i = 0; i < wrong.size(); i++) {
            JsonObject p = Js.list(TestPc.ok(toby, claim(MAX.uuid)), "packages", x -> x).get(0);
            E2ee.Device owner;
            try {
                owner = MlsPackage.read(E2ee.b64(Js.str(p, "data", ""))).owner(list, List.of(), System.currentTimeMillis());
            } catch (IllegalArgumentException e) {
                continue;
            }
            assertTrue(owner == null || !owner.id().equals(Js.str(p, "device", "")), p.toString());
        }
    }

    @Test
    void packagesEndAfterAMonth() throws Exception {
        start();
        friends(MAX, TOBY);
        TestPc a = computer(MAX, "A");
        TestPlayer t = a.hello(connect(MAX), E2ee.GAME);
        assertEquals(3, a.packages(t, E2ee.GAME, 3, true));
        TestPlayer toby = connect(TOBY);
        assertEquals(1, TestPc.claim(toby, MAX.uuid).size());
        DeviceService.packageMs = 1;
        SocialServerTest.await(() -> {
            try {
                return data(TestPc.ok(toby, claim(MAX.uuid))).isEmpty();
            } catch (java.io.IOException e) {
                throw new AssertionError(e);
            }
        }, "the end of the packages");
    }

    @Test
    void aNewLastResortReplacesTheOldOne() throws Exception {
        start();
        friends(MAX, TOBY);
        TestPc a = computer(MAX, "A");
        TestPlayer t = a.hello(connect(MAX), E2ee.GAME);
        TestPlayer toby = connect(TOBY);
        List<String> given = new ArrayList<>();
        for (int i = 0; i < 2; i++) {
            String last = E2ee.b64(MlsPackage.create(MAX.uuid, a.game, true));
            TestPc.ok(t, TestPc.packages(List.of(), last));
            for (int j = 0; j < 2; j++) {
                assertEquals(List.of(last), data(TestPc.ok(toby, claim(MAX.uuid))));
            }
            given.add(last);
        }
        assertEquals(2, new HashSet<>(given).size());
    }

    // ------------------------------------------------------------------ who gets some

    /** Word for word what is said about a player who has no keys, and about one who does not exist. */
    @Test
    void whoMayNotWriteLearnsNothing() throws Exception {
        start();
        friends(MAX, TOBY);
        TestPc a = computer(MAX, "A");
        TestPlayer owner = a.hello(connect(MAX), E2ee.GAME);
        assertEquals(5, a.packages(owner, E2ee.GAME, 5, true));
        connect(MOD); // has no keys
        TestPlayer toby = connect(TOBY);
        TestPlayer sarah = connect(SARAH);
        TestPlayer.befriend(sarah, connect(MOD));
        String none = answer(sarah, "identity.get", MOD.uuid);
        String noPackages = answer(sarah, "keys.claim", MOD.uuid);
        assertTrue(none.contains("null") && noPackages.contains("[]"), none + noPackages);
        for (String uuid : List.of(MAX.uuid, NOBODY.uuid)) {
            assertEquals(none, answer(sarah, "identity.get", uuid));
            assertEquals(noPackages, answer(sarah, "keys.claim", uuid));
        }
        assertNotNull(TestPc.identityOf(toby, MAX.uuid));
        // blocked, in both directions, although they were friends
        for (TestPlayer by : List.of(owner, toby)) {
            String other = by == owner ? TOBY.uuid : MAX.uuid;
            by.ok("{'op':'block','uuid':'" + other + "'}");
            assertEquals(none, answer(toby, "identity.get", MAX.uuid));
            assertEquals(noPackages, answer(toby, "keys.claim", MAX.uuid));
            by.ok("{'op':'unblock','uuid':'" + other + "'}");
            TestPlayer.befriend(toby, owner);
            assertEquals(1, TestPc.claim(toby, MAX.uuid).size());
        }
        owner.ok("{'op':'friend.remove','uuid':'" + TOBY.uuid + "'}");
        assertEquals(none, answer(toby, "identity.get", MAX.uuid));
        assertEquals(noPackages, answer(toby, "keys.claim", MAX.uuid));
        assertEquals(3, left(a, E2ee.GAME), "nobody else took one");
    }

    private static String answer(TestPlayer t, String op, String uuid) throws Exception {
        JsonObject o = t.ok("{'op':'" + op + "','uuid':'" + uuid + "'}").deepCopy();
        o.remove("rid");
        return o.toString();
    }

    /** One friend alone cannot leave the player with nothing but the last resort. */
    @Test
    void nobodyUsesUpThePackagesOfAnotherOne() throws Exception {
        start();
        friends(MAX, TOBY);
        TestPlayer.befriend(connect(SARAH), connect(MAX));
        TestPc a = computer(MAX, "A");
        TestPlayer owner = a.hello(connect(MAX), E2ee.GAME);
        a.packages(owner, E2ee.GAME, 50, true);
        TestLimits.set(api, "rate.keys.claims.player", 20); // the standard
        List<TestPlayer> connections = List.of(connect(TOBY), connect(TOBY), connect(TOBY));
        int got = 0;
        String refused = null;
        for (int i = 0; i < 60; i++) {
            JsonObject r = connections.get(i % 3).call(claim(MAX.uuid));
            if (Js.str(r, "op", "").equals("ok")) {
                got += data(r).size();
            } else {
                refused = Js.str(r, "code", "");
            }
        }
        assertEquals(20, got, "over all connections");
        assertTrue(refused != null && refused.startsWith("rate."), refused);
        assertEquals(1, TestPc.claim(connect(SARAH), MAX.uuid).size(), "others are not limited by that");
        assertEquals(29, left(a, E2ee.GAME));
    }

    /** The limit must not tell either that there is something to take. */
    @Test
    void theLimitTellsNothingAboutAStranger() throws Exception {
        start();
        computer(MAX, "A");
        connect(MOD);
        TestLimits.set(api, "rate.keys.claims.player", 3);
        TestPlayer sarah = connect(SARAH);
        List<List<String>> codes = new ArrayList<>();
        for (String uuid : List.of(MAX.uuid, MOD.uuid, NOBODY.uuid)) {
            List<String> l = new ArrayList<>();
            for (int i = 0; i < 5; i++) {
                l.add(TestPc.code(sarah, claim(uuid)));
            }
            codes.add(l);
        }
        assertEquals(codes.get(0), codes.get(1));
        assertEquals(codes.get(0), codes.get(2));
    }

    // ------------------------------------------------------------------ punished, invisible

    @Test
    void aBanEndsEverythingAndAMuteNothing() throws Exception {
        start();
        friends(MAX, TOBY);
        TestPc a = computer(MAX, "A");
        TestPlayer owner = a.hello(connect(MAX), E2ee.GAME);
        a.packages(owner, E2ee.GAME, 5, false);
        connect(MOD);
        restart();
        rank(MOD, "founder");
        restart();
        TestPlayer toby = connect(TOBY);
        api.sanction(MOD.uuid, MAX.uuid, "mute", "x", System.currentTimeMillis() + 3_600_000);
        owner = connect(MAX);
        a.hello(owner, E2ee.GAME);
        assertEquals("6", packages(owner, E2ee.GAME, a, 1));
        assertEquals(1, TestPc.claim(toby, MAX.uuid).size());
        api.sanction(MOD.uuid, MAX.uuid, "ban", "x", System.currentTimeMillis() + 3_600_000);
        owner.wire.awaitClosed();
        assertEquals("account.banned", rejected(MAX));
    }

    /** What changes while a player is invisible is told when they show themselves; asked for, it is always the truth. */
    @Test
    void anInvisiblePlayerIsNotGivenAwayByNewKeys() throws Exception {
        start();
        friends(MAX, TOBY);
        TestPc a = computer(MAX, "A");
        TestPlayer max = a.hello(connect(MAX), E2ee.LAUNCHER);
        max.ok("{'op':'settings.set','presenceMode':'invisible'}");
        TestPlayer toby = connect(TOBY);
        toby.wire.sync();
        int before = toby.told.size();
        TestPc b = computer(MAX, "B", a);
        a.packages(max, E2ee.LAUNCHER, 50, true);
        max.ok("{'op':'device.revoke','pc':'" + b.id + "'}");
        a.publish(max, a.list.without(b.id));
        max.wire.sync();
        toby.wire.sync();
        assertEquals(1, toby.told.size() - before, "only the answer to the question: " + toby.told);
        assertArrayEquals(a.list.bytes(), TestPc.read(TestPc.identityOf(toby, MAX.uuid), MAX.uuid).bytes());
        max.ok("{'op':'settings.set','presenceMode':'online'}");
        JsonObject told = toby.await("identity.changed", o -> true);
        assertArrayEquals(a.list.bytes(), TestPc.read(Js.obj(told, "identity"), MAX.uuid).bytes());
        assertEquals(1, toby.all("identity.changed").size(), "once, with the newest state");
    }

    /** Clients that do not know any of this hear nothing of it. */
    @Test
    void anOldClientHearsNothing() throws Exception {
        start();
        friends(MAX, TOBY);
        List<String> caps = List.of("account", "privacy", "friend.meta", "status", "report");
        try (TestPlayer old = TestPlayer.login(server.port(), MAX, "game", caps);
             TestPlayer toby = TestPlayer.login(server.port(), TOBY, "launcher", List.of())) {
            TestPc a = computer(MAX, "A");
            a.hello(connect(MAX), E2ee.GAME);
            computer(MAX, "B", a);
            old.wire.sync();
            toby.wire.sync();
            for (TestPlayer t : List.of(old, toby)) {
                assertFalse(t.welcome.has("e2ee"), t.welcome.toString());
                for (String op : List.of("device.changed", "device.pending", "identity.changed", "identity.reset", "keys.low")) {
                    assertEquals(List.of(), t.all(op));
                }
            }
        }
    }

    @Test
    void theExportHoldsTheKeysAndADeletionTakesThem() throws Exception {
        start();
        friends(MAX, TOBY);
        TestPc a = computer(MAX, "Mein Rechner");
        TestPlayer t = a.hello(connect(MAX), E2ee.GAME);
        a.backUp(t);
        a.packages(t, E2ee.GAME, 3, true);
        String blob = Js.str(t.ok("{'op':'recovery.get'}"), "data", "");
        String all = api.export(MAX.uuid).toString();
        for (String part : List.of("Mein Rechner", E2ee.b64(a.pinned), a.game.text(), a.launcher.text(), a.id, blob)) {
            assertTrue(all.replace("\\u003d", "=").contains(part), part + " is missing in " + all);
        }
        assertFalse(api.export(TOBY.uuid).toString().contains(a.game.text()));
        long grace = DeletionService.graceMs;
        DeletionService.graceMs = 100;
        try {
            api.requestDeletion(MAX.uuid);
            SocialServerTest.await(() -> api.me(MAX.uuid) == null, "the deletion");
        } finally {
            DeletionService.graceMs = grace;
        }
        TestPlayer toby = connect(TOBY);
        assertNull(TestPc.identityOf(toby, MAX.uuid));
        assertEquals(List.of(), data(TestPc.ok(toby, claim(MAX.uuid))));
        restart();
        TestPlayer fresh = connect(MAX);
        assertNull(Js.obj(TestPc.e2ee(fresh), "identity"));
        assertFalse(Js.bool(TestPc.e2ee(fresh), "recovery", true));
        new TestPc(MAX.uuid, "Neu").create(fresh); // generation 1 again: contacts are warned by the key, not by the number
    }
}
