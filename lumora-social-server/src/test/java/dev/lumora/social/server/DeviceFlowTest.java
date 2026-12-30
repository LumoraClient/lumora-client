package dev.lumora.social.server;

import com.google.gson.JsonObject;
import dev.lumora.social.Js;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What players do with their computers from beginning to end, also if the server is restarted or dies after every single
 * step: a client that got its answer never has to do something twice. {@link DeviceFlowPgTest} runs the same with PostgreSQL.
 */
@Timeout(180)
class DeviceFlowTest extends DeviceFixture {
    private static Set<String> devices(TestPc... pcs) {
        Set<String> all = new TreeSet<>();
        for (TestPc pc : pcs) {
            all.add(pc.device(E2ee.LAUNCHER));
            all.add(pc.device(E2ee.GAME));
        }
        return all;
    }

    private static Set<String> listed(E2ee.DeviceList l) {
        Set<String> all = new TreeSet<>();
        l.devices().forEach(d -> all.add(d.id()));
        return all;
    }

    private static List<String> pcs(TestPlayer on) throws Exception {
        return Js.list(on.ok("{'op':'device.all'}"), "pcs", p -> Js.str(p, "pc", "")).stream().sorted().toList();
    }

    @ParameterizedTest
    @EnumSource(Then.class)
    void fromTheFirstComputerToTheThird(Then then) throws Exception {
        start();
        friends(MAX, TOBY);
        this.then = then;

        // the first one
        TestPc a = new TestPc(MAX.uuid, "Windows-PC");
        Seat first = seat(MAX, a, E2ee.LAUNCHER);
        JsonObject e = TestPc.e2ee(first.on());
        assertEquals(32, TestPc.challenge(first.on()).length);
        assertNull(Js.obj(e, "identity"));
        assertNull(Js.obj(e, "pending"));
        assertNull(Js.obj(e, "reset"));
        assertFalse(Js.bool(e, "recovery", true));
        assertNull(TestPc.identityOf(connect(TOBY), MAX.uuid));
        a.create(first.on());
        step();
        assertArrayEquals(a.list.bytes(), TestPc.read(Js.obj(TestPc.e2ee(first.again()), "identity"), MAX.uuid).bytes());
        assertEquals("identity.exists", TestPc.code(first.on(), a.creation(first.on(), "identity.create", E2ee.Key.create(), 1)));
        first.hello();
        Seat firstGame = seat(MAX, a, E2ee.GAME);
        firstGame.hello();
        assertEquals(50, a.packages(first.on(), E2ee.LAUNCHER, 50, true));
        step();
        assertEquals(50, a.packages(firstGame.on(), E2ee.GAME, 50, true));
        step();
        assertEquals(devices(a), TestPc.claim(connect(TOBY), MAX.uuid).keySet());
        String written = a.backUp(first.on());
        step();
        assertTrue(Js.bool(TestPc.e2ee(first.again()), "recovery", false));

        // the second one, with the code
        TestPc b = new TestPc(MAX.uuid, "Windows-PC 2");
        Seat second = seat(MAX, b, E2ee.LAUNCHER);
        b.register(second.on());
        JsonObject told = then == Then.NOTHING ? Js.obj(first.on().await("device.pending", o -> true), "pending") : null;
        step();
        JsonObject pending = pending(first.again());
        assertTrue(told == null || told.equals(pending), told + " is not " + pending);
        assertEquals(b.id, Js.str(pending, "pc", ""));
        assertEquals("Windows-PC 2", Js.str(pending, "name", ""));
        assertNull(a.approve(pending, "0000-0000-0000-0000"));
        E2ee.DeviceList next = a.approve(pending, b.code().toLowerCase(java.util.Locale.ROOT).replace("-", " "));
        a.publish(first.on(), next);
        step();
        assertTrue(b.accept(TestPc.identityOf(second.on(), MAX.uuid)));
        assertNull(pending(second.again()));
        assertNull(b.identity, "it can use the account, but not let others in");
        second.hello();
        assertEquals(1, b.packages(second.on(), E2ee.LAUNCHER, 1, false));
        step();
        assertEquals(Set.of(a.device(E2ee.LAUNCHER), a.device(E2ee.GAME), b.device(E2ee.LAUNCHER)),
                TestPc.claim(connect(TOBY), MAX.uuid).keySet());

        // the third one, with the recovery key and without anybody else
        TestPc c = new TestPc(MAX.uuid, "Mac");
        Seat third = seat(MAX, c, E2ee.LAUNCHER);
        c.recover(third.on(), written);
        step();
        third.hello();
        assertArrayEquals(a.identity.seed, c.identity.seed);
        assertTrue(a.accept(TestPc.identityOf(first.on(), MAX.uuid)));
        assertEquals(devices(a, b, c), listed(a.list));
        assertEquals(List.of(a.id, b.id, c.id).stream().sorted().toList(), pcs(first.on()));

        // the second one goes; the new one does it, since it has the identity as well
        TestPlayer gone = second.on();
        third.on().ok("{'op':'device.revoke','pc':'" + b.id + "'}");
        gone.wire.awaitClosed();
        second.lost();
        step();
        assertEquals(devices(b), new TreeSet<>(TestPc.blocked(TestPc.identityOf(connect(TOBY), MAX.uuid))));
        assertEquals(devices(a), TestPc.claim(connect(TOBY), MAX.uuid).keySet());
        assertEquals("device.unknown", TestPc.code(second.on(), b.greeting(second.on(), E2ee.LAUNCHER)));
        c.publish(third.on(), c.list.without(b.id));
        step();
        JsonObject now = TestPc.identityOf(connect(TOBY), MAX.uuid);
        assertEquals(devices(a, c), listed(TestPc.read(now, MAX.uuid)));
        assertEquals(List.of(), TestPc.blocked(now));
        assertEquals("device.unknown", TestPc.code(second.again(), b.greeting(second.on(), E2ee.LAUNCHER)));
        assertEquals(List.of(a.id, c.id).stream().sorted().toList(), pcs(first.on()));
        first.on().ok("{'op':'device.rename','pc':'" + c.id + "','name':'Wohnzimmer'}");
        step();
        assertTrue(first.on().ok("{'op':'device.all'}").toString().contains("Wohnzimmer"));
        assertFalse(TestPc.identityOf(connect(TOBY), MAX.uuid).toString().contains("Wohnzimmer"), "the name is for the player only");
    }

    /** A list without a computer takes it away as well, without a word before. */
    @Test
    void aListWithoutAComputerTakesItAway() throws Exception {
        start();
        TestPc a = computer(MAX, "A");
        TestPc b = computer(MAX, "B", a);
        TestPlayer gone = b.hello(connect(MAX), E2ee.GAME);
        TestPlayer stays = a.hello(connect(MAX), E2ee.GAME);
        TestPlayer plain = connect(MAX);
        a.publish(stays, a.list.without(b.id));
        gone.wire.awaitClosed();
        assertEquals(devices(a), listed(TestPc.read(Js.obj(stays.await("device.changed", o -> true), "identity"), MAX.uuid)));
        assertEquals("device.unknown", TestPc.code(plain, b.greeting(plain, E2ee.GAME)));
        assertFalse(stays.wire.isClosed() || plain.wire.isClosed(), "only its own connections");
    }

    @Test
    void contactsAndOwnComputersAreTold() throws Exception {
        start();
        friends(MAX, TOBY);
        TestPlayer toby = connect(TOBY);
        TestPlayer sarah = connect(SARAH);
        TestPlayer own = connect(MAX);
        TestPc a = computer(MAX, "A");
        JsonObject first = toby.await("identity.changed", o -> MAX.uuid.equals(Js.str(o, "uuid", "")));
        assertArrayEquals(a.list.bytes(), TestPc.read(Js.obj(first, "identity"), MAX.uuid).bytes());
        own.await("device.changed", o -> o.has("identity"));
        TestPc b = computer(MAX, "B", a);
        own.await("device.pending", o -> Js.obj(o, "pending") == null);
        toby.await("identity.changed", o -> TestPc.read(Js.obj(o, "identity"), MAX.uuid).number() == 2);
        a.hello(own, E2ee.LAUNCHER).ok("{'op':'device.revoke','pc':'" + b.id + "'}");
        toby.await("identity.changed", o -> TestPc.blocked(Js.obj(o, "identity")).size() == 2);
        own.await("device.changed", o -> TestPc.blocked(Js.obj(o, "identity")).size() == 2);
        sarah.wire.sync();
        assertEquals(List.of(), sarah.all("identity.changed"), "nobody who may not write");
        assertEquals(List.of(), toby.all("device.changed"));
        assertEquals(List.of(), toby.all("device.pending"));
    }

    @Test
    void aNewComputerCanBeRefusedAndReplaced() throws Exception {
        start();
        TestPc a = computer(MAX, "A");
        TestPlayer old = a.hello(connect(MAX, "launcher"), E2ee.LAUNCHER);
        TestPc b = new TestPc(MAX.uuid, "B");
        TestPc c = new TestPc(MAX.uuid, "C");
        TestPlayer fresh = connect(MAX, "launcher");
        b.register(fresh);
        E2ee.DeviceList withB = a.approve(Js.obj(old.await("device.pending", o -> true), "pending"), b.code());
        c.register(fresh); // the newer one takes the place
        JsonObject pending = Js.obj(old.await("device.pending", o -> c.id.equals(Js.str(Js.obj(o, "pending"), "pc", ""))), "pending");
        refused(old, TestPc.signed("device.list", withB, a.identity));
        old.code("{'op':'device.reject','pc':'" + b.id + "'}"); // does not wait any more: nothing to do, or a refusal
        assertEquals(c.id, Js.str(pending(connect(MAX)), "pc", ""));
        old.ok("{'op':'device.reject','pc':'" + c.id + "'}");
        fresh.await("device.pending", o -> Js.obj(o, "pending") == null);
        refused(old, TestPc.signed("device.list", a.approve(pending, c.code()), a.identity));
        assertEquals(1, TestPc.read(TestPc.identityOf(old, MAX.uuid), MAX.uuid).number());

        c.register(fresh); // and once more, which works
        fresh.ok("{'op':'device.reject','pc':'" + c.id + "'}"); // the player changed their mind on the new one
        c.register(fresh);
        a.publish(old, a.approve(pending(connect(MAX)), c.code()));
        assertTrue(c.accept(TestPc.identityOf(fresh, MAX.uuid)));
    }

    @Test
    void waitingEndsByItself() throws Exception {
        start();
        TestPc a = computer(MAX, "A");
        DeviceService.pendingMs = 1;
        TestPc b = new TestPc(MAX.uuid, "B");
        TestPlayer fresh = connect(MAX);
        b.register(fresh);
        SocialServerTest.await(() -> {
            try (TestPlayer t = connect(MAX)) {
                return pending(t) == null;
            } catch (java.io.IOException e) {
                throw new AssertionError(e);
            }
        }, "the end of the ten minutes");
        E2ee.DeviceList l = a.list.with(b.devices(1));
        refused(fresh, TestPc.signed("device.list", l, a.identity));
        assertEquals(1, TestPc.read(TestPc.identityOf(fresh, MAX.uuid), MAX.uuid).number());
    }

    // ------------------------------------------------------------------ a new identity

    /** Nobody is there who could refuse it. */
    @Test
    void withoutAnotherActiveComputerANewIdentityCountsAtOnce() throws Exception {
        DeviceService.activeMs = 0;
        start();
        friends(MAX, TOBY);
        TestPc lost = computer(MAX, "A");
        TestPlayer t = connect(MAX);
        String written = lost.backUp(t);
        TestPc fresh = new TestPc(MAX.uuid, "B");
        assertEquals(0, Js.num(fresh.reset(t), "due", 0));
        checkReplaced(lost, fresh, written);
    }

    @ParameterizedTest
    @EnumSource(Then.class)
    void aNewIdentityWaitsAndCanBeRefused(Then then) throws Exception {
        start();
        friends(MAX, TOBY);
        TestPc a = computer(MAX, "A");
        Seat old = seat(MAX, a, E2ee.GAME);
        old.hello();
        this.then = then;
        TestPc thief = new TestPc(MAX.uuid, "Dieb");
        TestPlayer stolen = connect(MAX, "launcher"); // somebody who has only the session of Minecraft
        long before = System.currentTimeMillis();
        long due = Js.num(thief.reset(stolen), "due", 0);
        assertTrue(due >= before + 23 * 3_600_000L && due <= System.currentTimeMillis() + 25 * 3_600_000L, "due " + due);
        JsonObject told = old.on().await("identity.reset", o -> true);
        assertEquals(due, Js.num(told, "due", 0));
        assertEquals(E2ee.b64(thief.pinned), Js.str(told, "identity", ""), "whose it is");
        step();
        JsonObject waiting = Js.obj(TestPc.e2ee(old.again()), "reset");
        assertEquals(due, Js.num(waiting, "due", 0));
        assertEquals(E2ee.b64(thief.pinned), Js.str(waiting, "identity", ""));
        assertArrayEquals(a.list.bytes(), TestPc.read(TestPc.identityOf(connect(TOBY), MAX.uuid), MAX.uuid).bytes(), "nothing yet");
        stolen = connect(MAX, "launcher");
        assertEquals("device.unknown", TestPc.code(stolen, thief.greeting(stolen, E2ee.LAUNCHER)));
        assertEquals("device.not_signed_in", stolen.code("{'op':'identity.reset.cancel'}"));
        old.hello();
        old.on().ok("{'op':'identity.reset.cancel'}");
        step();
        assertNull(Js.obj(TestPc.e2ee(old.again()), "reset"));
        assertArrayEquals(a.list.bytes(), TestPc.read(TestPc.identityOf(connect(TOBY), MAX.uuid), MAX.uuid).bytes());
    }

    /** Somebody who has only the session of Minecraft blocks every computer and asks for a new identity: the owner wins. */
    @ParameterizedTest
    @EnumSource(Then.class)
    void theOwnerWinsAgainstAStolenSession(Then then) throws Exception {
        start();
        friends(MAX, TOBY);
        TestPc a = computer(MAX, "A");
        TestPc b = computer(MAX, "B", a); // without the identity
        TestPlayer game = b.hello(connect(MAX), E2ee.GAME);
        this.then = then;
        TestPc thief = new TestPc(MAX.uuid, "Dieb");
        TestPlayer stolen = connect(MAX);
        long before = System.currentTimeMillis();
        for (TestPc pc : List.of(a, b)) {
            stolen.ok("{'op':'device.revoke','pc':'" + pc.id + "'}");
        }
        game.wire.awaitClosed();
        step();
        stolen = connect(MAX);
        long due = Js.num(thief.reset(stolen), "due", 0);
        assertTrue(due >= before + 23 * 3_600_000L, "blocking the computers must not end the waiting: " + due);
        step();

        // the computer of the owner is blocked, sees both and refuses
        TestPlayer owner = connect(MAX, "launcher");
        assertEquals(due, Js.num(Js.obj(TestPc.e2ee(owner), "reset"), "due", 0));
        assertEquals(devices(a, b), new TreeSet<>(TestPc.blocked(Js.obj(TestPc.e2ee(owner), "identity"))));
        assertEquals("device.unknown", TestPc.code(owner, a.greeting(owner, E2ee.LAUNCHER)));
        TestPc.ok(owner, a.cancel(owner));
        step();
        assertNull(Js.obj(TestPc.e2ee(connect(MAX)), "reset"));

        // the same computer with new keys: it lets itself in and leaves the old ones out
        TestPc again = new TestPc(MAX.uuid, "A", a.id, E2ee.Key.create(), E2ee.Key.create());
        owner = connect(MAX, "launcher");
        again.register(owner);
        step();
        again.identity = a.identity;
        owner = connect(MAX, "launcher");
        long now = System.currentTimeMillis();
        again.publish(owner, a.list.next(now, List.of(again.devices(now))));
        step();
        TestPlayer t = again.hello(connect(MAX), E2ee.GAME);
        assertEquals(1, again.packages(t, E2ee.GAME, 1, false));
        TestPlayer toby = connect(TOBY);
        E2ee.DeviceList seen = TestPc.read(TestPc.identityOf(toby, MAX.uuid), MAX.uuid);
        assertArrayEquals(a.pinned, seen.identity(), "contacts are not warned");
        assertEquals(devices(again), listed(seen));
        assertEquals(Set.of(again.device(E2ee.GAME)), TestPc.claim(toby, MAX.uuid).keySet());
        assertEquals("device.unknown", TestPc.code(t, a.greeting(t, E2ee.GAME)), "blocked for good");
    }

    /** The computer with the identity is gone, but the recovery key is not. */
    @Test
    void theRecoveryKeyRefusesANewIdentity() throws Exception {
        start();
        TestPc a = computer(MAX, "A");
        TestPlayer t = connect(MAX);
        String written = a.backUp(t);
        TestPlayer stolen = connect(MAX);
        stolen.ok("{'op':'device.revoke','pc':'" + a.id + "'}");
        assertNotEquals(0, Js.num(new TestPc(MAX.uuid, "Dieb").reset(stolen), "due", 0));
        TestPc fresh = new TestPc(MAX.uuid, "B").recover(t, written);
        assertNotEquals(0, Js.num(Js.obj(TestPc.e2ee(connect(MAX)), "reset"), "due", 0), "a list alone does not refuse it");
        TestPc.ok(t, fresh.cancel(t));
        stolen.await("identity.reset", o -> !o.has("due") && !o.has("identity"));
        assertNull(Js.obj(TestPc.e2ee(connect(MAX)), "reset"));
        fresh.hello(t, E2ee.LAUNCHER);
    }

    @Test
    void aNewIdentityNobodyRefusesCounts() throws Exception {
        start();
        friends(MAX, TOBY);
        TestPc a = computer(MAX, "A");
        TestPlayer old = a.hello(connect(MAX), E2ee.GAME);
        a.packages(old, E2ee.GAME, 3, true);
        String written = a.backUp(old);
        TestPlayer toby = connect(TOBY);
        DeviceService.resetMs = 1;
        TestPc fresh = new TestPc(MAX.uuid, "B");
        TestPlayer t = connect(MAX, "launcher");
        assertNotEquals(0, Js.num(fresh.reset(t), "due", 0));
        toby.await("identity.changed", o -> TestPc.read(Js.obj(o, "identity"), MAX.uuid).generation() == 2);
        checkReplaced(a, fresh, written);
    }

    /** It is due while the server is down. */
    @Test
    void aNewIdentityCountsAfterARestartAsWell() throws Exception {
        start();
        friends(MAX, TOBY);
        TestPc a = computer(MAX, "A");
        TestPlayer t = a.hello(connect(MAX), E2ee.GAME);
        String written = a.backUp(t);
        DeviceService.resetMs = 3_000;
        TestPc fresh = new TestPc(MAX.uuid, "B");
        long due = Js.num(fresh.reset(connect(MAX)), "due", 0);
        stop();
        SocialServerTest.await(() -> System.currentTimeMillis() > due, "the time");
        start();
        TestPlayer toby = connect(TOBY);
        SocialServerTest.await(() -> {
            try {
                return TestPc.read(TestPc.identityOf(toby, MAX.uuid), MAX.uuid).generation() == 2;
            } catch (java.io.IOException e) {
                throw new AssertionError(e);
            }
        }, "the new identity");
        checkReplaced(a, fresh, written);
    }

    /** Nothing of the old identity is left, and the new computer works. */
    private void checkReplaced(TestPc old, TestPc fresh, String written) throws Exception {
        TestPlayer toby = connect(TOBY);
        E2ee.DeviceList l = TestPc.read(TestPc.identityOf(toby, MAX.uuid), MAX.uuid);
        assertArrayEquals(fresh.list.bytes(), l.bytes());
        assertEquals(2, l.generation());
        assertEquals(1, l.number());
        assertNotEquals(E2ee.safetyNumber(MAX.uuid, old.pinned, TOBY.uuid, new byte[32]),
                E2ee.safetyNumber(MAX.uuid, l.identity(), TOBY.uuid, new byte[32]), "contacts see it");
        assertEquals(Set.of(), TestPc.claim(toby, MAX.uuid).keySet());
        TestPlayer t = connect(MAX);
        assertNull(Js.obj(TestPc.e2ee(t), "reset"));
        assertFalse(Js.bool(TestPc.e2ee(t), "recovery", true), "the backup held the old identity");
        assertEquals("device.unknown", TestPc.code(t, old.greeting(t, E2ee.GAME)));
        assertEquals("device.invalid", TestPc.code(t, TestPc.signed("device.list", old.list.next(1, old.list.devices()), old.identity)));
        assertFalse(old.accept(TestPc.identityOf(t, MAX.uuid)), "the old computer does not follow by itself");
        fresh.hello(t, E2ee.GAME);
        assertEquals(1, fresh.packages(t, E2ee.GAME, 1, false));
        assertEquals(Set.of(fresh.device(E2ee.GAME)), TestPc.claim(toby, MAX.uuid).keySet());
        assertNotEquals(written, fresh.backUp(t));
    }
}
