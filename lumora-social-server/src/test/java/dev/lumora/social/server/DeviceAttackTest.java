package dev.lumora.social.server;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.lumora.social.Js;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Players, thieves of a Minecraft session and the server itself try to get a key where it does not belong. */
@Timeout(180)
class DeviceAttackTest extends DeviceFixture {
    /** A point of order 1: with it as the key, R = the same point and S = 0 fit every message. */
    private static final byte[] WEAK = E2ee.hex("01" + "00".repeat(31));
    private static final byte[] FITS_ALL = E2ee.bytes(WEAK, new byte[32]);

    private void unchanged(TestPc pc) throws Exception {
        try (TestPlayer t = connect(MAX)) {
            assertArrayEquals(pc.list.bytes(), TestPc.read(TestPc.identityOf(t, MAX.uuid), MAX.uuid).bytes());
        }
    }

    // ------------------------------------------------------------------ the list

    @Test
    void onlyTheIdentityMayChangeTheList() throws Exception {
        start();
        TestPc a = computer(MAX, "A");
        TestPc b = new TestPc(MAX.uuid, "B");
        TestPlayer t = a.hello(connect(MAX), E2ee.LAUNCHER);
        b.register(t);
        E2ee.DeviceList good = a.approve(pending(connect(MAX)), b.code());
        byte[] l = good.bytes();
        byte[] signature = a.identity.sign("DeviceList", l);
        byte[] flipped = signature.clone();
        flipped[40] ^= 1;
        for (byte[] wrong : List.of(new byte[0], new byte[64], new byte[63], flipped, E2ee.malleable(signature), FITS_ALL,
                E2ee.Key.create().sign("DeviceList", l), a.launcher.sign("DeviceList", l), b.launcher.sign("DeviceList", l),
                a.identity.sign("Recovery", l), a.identity.raw(l), a.identity.raw(E2ee.named("MLS 1.0 DeviceList", l)))) {
            JsonObject o = Js.op("device.list").put("list", E2ee.b64(l)).put("sig", E2ee.b64(wrong)).json();
            assertEquals("device.invalid", TestPc.code(t, o));
        }
        unchanged(a);
        a.publish(t, good); // the same one with the right signature
        unchanged(a);
    }

    /** Whoever stole only the session of Minecraft has no identity: the list and the backup stay out of reach. */
    @Test
    void aStolenSessionOfMinecraftIsNotEnough() throws Exception {
        start();
        TestPc a = computer(MAX, "A");
        String written;
        try (TestPlayer own = connect(MAX)) {
            written = a.backUp(own);
        }
        TestPc thief = new TestPc(MAX.uuid, "Dieb");
        TestPlayer t = connect(MAX, "launcher");
        thief.register(t);
        thief.identity = E2ee.Key.create();
        E2ee.DeviceList own = new E2ee.DeviceList(MAX.uuid, 1, thief.identity.pub, 2, 1, List.of(thief.devices(1)));
        assertEquals("device.invalid", TestPc.code(t, TestPc.signed("device.list", own, thief.identity)), "an identity of its own");
        E2ee.DeviceList theirs = a.list.with(thief.devices(1));
        assertEquals("device.invalid", TestPc.code(t, TestPc.signed("device.list", theirs, thief.identity)));
        assertEquals("identity.exists", TestPc.code(t, thief.creation(t, "identity.create", E2ee.Key.create(), 1)));

        thief.list = a.list;
        byte[] blob = E2ee.seal(E2ee.random(32), MAX.uuid, 1, thief.identity, E2ee.random(16), E2ee.random(24));
        String refused = TestPc.code(t, thief.backup(blob, TestPc.challenge(t)));
        assertEquals("device.invalid", refused, "would destroy the backup of the player");
        byte[] stored = E2ee.b64(Js.str(t.ok("{'op':'recovery.get'}"), "data", ""));
        assertNotNull(E2ee.open(E2ee.recoveryKey(written), MAX.uuid, 1, a.pinned, stored));
        assertNull(E2ee.open(E2ee.random(32), MAX.uuid, 1, a.pinned, stored), "of no use without the recovery key");

        for (String op : List.of("{'op':'keys.publish','packages':[]}", "{'op':'identity.reset.cancel'}")) {
            assertEquals("device.not_signed_in", t.code(op), op);
        }
        unchanged(a);
    }

    /** Neither refuse a new identity in the name of the player, nor keep the player from doing it, nor get a computer in. */
    @Test
    void aStolenSessionCannotStopTheOwner() throws Exception {
        start();
        TestPc a = computer(MAX, "A");
        TestPlayer owner = connect(MAX);
        TestPlayer stolen = connect(MAX);
        stolen.ok("{'op':'device.revoke','pc':'" + a.id + "'}");
        TestPc thief = new TestPc(MAX.uuid, "Dieb");
        thief.reset(stolen); // its identity does not count yet
        byte[] c = TestPc.challenge(stolen);
        byte[] right = E2ee.resetCancel(MAX.uuid, a.pinned, c);
        for (byte[] wrong : List.of(new byte[0], new byte[64], thief.identity.sign("ResetCancel", right),
                thief.identity.sign("ResetCancel", E2ee.resetCancel(MAX.uuid, thief.pinned, c)), a.launcher.sign("ResetCancel", right),
                a.identity.sign("Recovery", right), a.identity.raw(right), E2ee.malleable(a.identity.sign("ResetCancel", right)),
                a.identity.sign("ResetCancel", E2ee.resetCancel(MAX.uuid, a.pinned, TestPc.challenge(owner))),
                a.identity.sign("ResetCancel", E2ee.resetCancel(TOBY.uuid, a.pinned, c)),
                a.identity.sign("ResetCancel", E2ee.resetCancel(MAX.uuid, thief.pinned, c)))) {
            JsonObject o = Js.op("identity.reset.cancel").put("sig", E2ee.b64(wrong)).json();
            assertEquals("device.invalid", TestPc.code(stolen, o));
        }
        assertEquals("device.not_signed_in", stolen.code("{'op':'identity.reset.cancel'}"));
        assertNotNull(Js.obj(TestPc.e2ee(connect(MAX)), "reset"));
        // in with the computer of the thief, signed by the identity that is to come
        TestPc second = new TestPc(MAX.uuid, "Dieb 2");
        second.register(stolen);
        E2ee.DeviceList l = a.list.with(second.devices(1));
        assertEquals("device.invalid", TestPc.code(stolen, TestPc.signed("device.list", l, thief.identity)));
        unchanged(a);

        // uses up everything the account may do
        TestLimits.set(api, "rate.devices.signatures", 1);
        TestLimits.set(api, "rate.devices.changes", 5);
        for (int i = 0; i < 40; i++) {
            stolen.code("{'op':'device.reject','pc':'" + a.id + "'}");
            TestPc.code(stolen, thief.cancel(stolen));
        }
        TestPc.ok(owner, a.cancel(owner));
        assertNull(Js.obj(TestPc.e2ee(connect(MAX)), "reset"));
        unchanged(a);
    }

    /** The owner has lost every computer and waits for a new identity: somebody else puts another one in its place. */
    @Test
    void aRequestInPlaceOfTheOwnOneIsNoticed() throws Exception {
        start();
        computer(MAX, "A");
        TestPlayer owner = connect(MAX, "launcher");
        TestPc fresh = new TestPc(MAX.uuid, "B");
        fresh.reset(owner);
        owner.await("identity.reset", o -> E2ee.b64(fresh.pinned).equals(Js.str(o, "identity", "")));
        TestPc thief = new TestPc(MAX.uuid, "Dieb");
        thief.reset(connect(MAX));
        owner.await("identity.reset", o -> E2ee.b64(thief.pinned).equals(Js.str(o, "identity", "")));
        assertEquals(E2ee.b64(thief.pinned), Js.str(Js.obj(TestPc.e2ee(connect(MAX)), "reset"), "identity", ""));
    }

    @Test
    void oldAndForkedListsAreRefused() throws Exception {
        start();
        TestPc a = computer(MAX, "A");
        TestPlayer t = a.hello(connect(MAX), E2ee.LAUNCHER);
        E2ee.DeviceList first = a.list;
        TestPc b = computer(MAX, "B", a);
        E2ee.DeviceList second = a.list;
        for (E2ee.DeviceList l : List.of(first, second, new E2ee.DeviceList(MAX.uuid, 1, a.pinned, 2, 5, first.devices()),
                new E2ee.DeviceList(MAX.uuid, 1, a.pinned, 4, 5, second.devices()),
                new E2ee.DeviceList(MAX.uuid, 1, a.pinned, Long.MAX_VALUE, 5, second.devices()))) {
            assertEquals("device.list_outdated", TestPc.code(t, TestPc.signed("device.list", l, a.identity)), "number " + l.number());
        }
        for (int generation : new int[]{2, Integer.MAX_VALUE}) {
            E2ee.DeviceList l = new E2ee.DeviceList(MAX.uuid, generation, a.pinned, 3, 5, second.devices());
            assertEquals("device.invalid", TestPc.code(t, TestPc.signed("device.list", l, a.identity)));
        }
        unchanged(a);
        // two computers with the identity change it at the same time: one of them has to look again
        TestPlayer other = connect(MAX);
        JsonObject one = TestPc.signed("device.list", second.next(7, second.devices()), a.identity);
        JsonObject two = TestPc.signed("device.list", second.without(b.id), a.identity);
        var answers = Stream.of(t.wire.request(one), other.wire.request(two)).map(f -> {
            try {
                return WireClient.answer(f, "device.list");
            } catch (java.io.IOException e) {
                throw new AssertionError(e);
            }
        }).map(r -> Js.str(r, "code", "ok")).sorted().toList();
        assertEquals(List.of("device.list_outdated", "ok"), answers);
    }

    /** Once taken away, always gone: neither its old list nor a new one or a new request brings it back. */
    @Test
    void aRevokedComputerNeverComesBack() throws Exception {
        start();
        TestPc a = computer(MAX, "A");
        TestPc b = computer(MAX, "B", a);
        TestPlayer t = a.hello(connect(MAX), E2ee.LAUNCHER);
        E2ee.DeviceList with = a.list;
        t.ok("{'op':'device.revoke','pc':'" + b.id + "'}");
        TestPlayer lost = connect(MAX);
        assertEquals("device.unknown", TestPc.code(lost, b.greeting(lost, E2ee.LAUNCHER)));
        a.publish(t, a.list.without(b.id));
        assertEquals("device.list_outdated", TestPc.code(lost, TestPc.signed("device.list", with, a.identity)), "the old list once more");
        E2ee.DeviceList back = a.list.with(b.devices(1));
        refused(lost, TestPc.signed("device.list", back, a.identity));
        // it asks again, with the same keys, or with one of them
        b.pinned = a.pinned;
        b.nonce = E2ee.random(32);
        assertEquals("device.invalid", TestPc.code(lost, b.registration(lost)));
        refused(lost, TestPc.signed("device.list", back, a.identity));
        TestPc mixed = new TestPc(MAX.uuid, "C");
        mixed.pinned = a.pinned;
        mixed.nonce = E2ee.random(32);
        JsonObject request = mixed.registration(lost);
        JsonArray devices = new JsonArray();
        devices.add(mixed.proofs(TestPc.challenge(lost)).get(0));
        byte[] proof = b.game.sign("DeviceRegister", E2ee.register(MAX.uuid, mixed.id, E2ee.GAME, b.game.pub, TestPc.challenge(lost)));
        devices.add(b.proof(E2ee.GAME, proof));
        request.add("devices", devices);
        assertEquals("device.invalid", TestPc.code(lost, request));
        restart();
        t = connect(MAX);
        refused(t, TestPc.signed("device.list", back, a.identity));
        unchanged(a);
    }

    @Test
    void onlyTheWaitingComputerCanBeNewInTheList() throws Exception {
        start();
        TestPc a = computer(MAX, "A");
        TestPc strange = computer(TOBY, "T");
        TestPlayer t = a.hello(connect(MAX), E2ee.LAUNCHER);
        TestPc unknown = new TestPc(MAX.uuid, "X");
        refused(t, TestPc.signed("device.list", a.list.with(unknown.devices(1)), a.identity));
        TestPc b = new TestPc(MAX.uuid, "B");
        b.register(t);
        E2ee.Device[] waiting = b.devices(1);
        E2ee.Device other = E2ee.Device.of(b.id, E2ee.GAME, E2ee.Key.create().pub, 1);
        E2ee.Device swapped = E2ee.Device.of(b.id, E2ee.GAME, b.launcher.pub, 1);
        E2ee.Device swapped2 = E2ee.Device.of(b.id, E2ee.LAUNCHER, b.game.pub, 1);
        E2ee.Device elsewhere = E2ee.Device.of(a.id, E2ee.GAME, b.game.pub, 1);
        for (E2ee.DeviceList l : List.of(a.list.with(waiting[0]), a.list.with(waiting[1]), a.list.with(waiting[0], other),
                a.list.with(swapped, swapped2), a.list.with(waiting[0], elsewhere), a.list.with(strange.devices(1)),
                a.list.with(waiting[0], waiting[1], unknown.devices(1)[0]),
                a.list.without(a.id).next(1, List.of(waiting)))) {
            assertFalse("ok".equals(TestPc.code(t, TestPc.signed("device.list", l, a.identity))), l.toString());
        }
        unchanged(a);
        // what is in the list already keeps its key, place and time
        E2ee.Device launcher = a.list.devices().stream().filter(d -> d.kind() == E2ee.LAUNCHER).findFirst().orElseThrow();
        for (E2ee.Device changed : List.of(E2ee.Device.of(b.id, E2ee.LAUNCHER, launcher.key(), launcher.since()),
                E2ee.Device.of(a.id, E2ee.GAME, launcher.key(), launcher.since()),
                E2ee.Device.of(a.id, E2ee.LAUNCHER, launcher.key(), launcher.since() + 1))) {
            assertEquals("device.invalid", TestPc.code(t, TestPc.signed("device.list", a.list.next(1, List.of(changed)), a.identity)));
        }
        unchanged(a);
        a.publish(t, a.list.with(waiting));
    }

    @Test
    void aListInAnotherFormIsRefusedEvenIfSigned() throws Exception {
        start();
        TestPc a = computer(MAX, "A");
        TestPlayer t = a.hello(connect(MAX), E2ee.LAUNCHER);
        for (byte[] l : E2eeFormatTest.wrongForms(a.list.next(1, a.list.devices()))) {
            assertEquals("device.invalid", TestPc.code(t, Js.op("device.list").put("list", E2ee.b64(l))
                    .put("sig", E2ee.b64(a.identity.sign("DeviceList", l))).json()), E2ee.hex(l));
        }
        E2ee.DeviceList next = a.list.next(1, a.list.devices());
        JsonObject good = TestPc.signed("device.list", next, a.identity);
        for (String wrong : List.of("", "!", "%00", Js.str(good, "list", "") + "=", Js.str(good, "list", "") + "\n",
                Js.str(good, "list", "").replace('A', '-'), "A".repeat(60_000))) {
            JsonObject o = good.deepCopy();
            o.addProperty("list", wrong);
            assertEquals("device.invalid", TestPc.code(t, o), WireClient.cut(wrong));
        }
        unchanged(a);
    }

    @Test
    void theListOfAnAccountCountsForNoOtherOne() throws Exception {
        start();
        TestPc max = computer(MAX, "A");
        TestPlayer toby = connect(TOBY);
        // word for word, and with a list for Toby that names the identity and devices of Max
        assertEquals("device.invalid", TestPc.code(toby, as("identity.create", max.list, max, toby)));
        E2ee.DeviceList stolen = new E2ee.DeviceList(TOBY.uuid, 1, max.pinned, 1, 1, max.list.devices());
        assertEquals("device.invalid", TestPc.code(toby, as("identity.create", stolen, max, toby)));
        TestPc own = computer(TOBY, "T");
        assertEquals("device.invalid", TestPc.code(toby, TestPc.signed("device.list", max.list.next(1, max.list.devices()), max.identity)));
        // greeting with a device of somebody else
        assertEquals("device.unknown", TestPc.code(toby, max.greeting(toby, E2ee.GAME)));
        // a key belongs to one account for good
        TestPc copy = new TestPc(TOBY.uuid, "Kopie");
        copy.pinned = own.pinned;
        copy.nonce = E2ee.random(32);
        JsonObject request = copy.registration(toby);
        JsonArray devices = new JsonArray();
        for (int kind : new int[]{E2ee.LAUNCHER, E2ee.GAME}) {
            devices.add(max.proof(kind, max.key(kind).sign("DeviceRegister",
                    E2ee.register(TOBY.uuid, copy.id, kind, max.key(kind).pub, TestPc.challenge(toby)))));
        }
        request.add("devices", devices);
        assertEquals("device.invalid", TestPc.code(toby, request));
        toby.ok("{'op':'device.revoke','pc':'" + own.id + "'}");
        assertFalse("ok".equals(toby.code("{'op':'device.revoke','pc':'" + max.id + "'}")), "of somebody else");
        assertFalse("ok".equals(toby.code("{'op':'device.rename','pc':'" + max.id + "','name':'x'}")));
        unchanged(max);
        assertEquals(List.of(), TestPc.blocked(TestPc.identityOf(connect(MAX), MAX.uuid)));
    }

    /** The request of an identity with a list of somebody else's, everything else as right as can be. */
    private static JsonObject as(String op, E2ee.DeviceList l, TestPc pc, TestPlayer on) {
        JsonObject o = TestPc.signed(op, l, pc.identity);
        o.addProperty("name", "Kopie");
        o.add("devices", pc.proofs(TestPc.challenge(on)));
        return o;
    }

    @Test
    void notMoreThanFourComputers() throws Exception {
        start();
        TestPc a = computer(MAX, "A");
        for (int i = 2; i <= 4; i++) {
            a.accept(TestPc.identityOf(connect(MAX), MAX.uuid));
            computer(MAX, "PC " + i, a);
        }
        TestPc fifth = new TestPc(MAX.uuid, "PC 5");
        TestPlayer t = a.hello(connect(MAX), E2ee.LAUNCHER);
        fifth.pinned = a.pinned;
        fifth.nonce = E2ee.random(32);
        String asked = TestPc.code(t, fifth.registration(t));
        String signed = TestPc.code(t, TestPc.signed("device.list", a.list.with(fifth.devices(1)), a.identity));
        assertEquals("device.too_many", asked.equals("ok") ? signed : asked);
        assertFalse(signed.equals("ok"));
        unchanged(a);
        E2ee.DeviceList l = a.list.without(a.list.devices().stream().filter(d -> !d.pc().equals(a.id)).findFirst().orElseThrow().pc());
        a.publish(t, l);
        fifth.register(t);
        a.publish(t, a.approve(pending(connect(MAX)), fifth.code()));
        unchanged(a);
    }

    // ------------------------------------------------------------------ proofs

    @Test
    void aProofCountsForItsConnectionAndPurposeOnly() throws Exception {
        start();
        TestPc a = computer(MAX, "A");
        TestPlayer t = connect(MAX);
        TestPlayer other = connect(MAX);
        assertFalse(java.util.Arrays.equals(TestPc.challenge(t), TestPc.challenge(other)));
        JsonObject heard = a.greeting(other, E2ee.GAME);
        assertEquals("device.invalid", TestPc.code(t, heard), "the challenge of another connection");
        a.hello(other, E2ee.GAME);
        other.close();
        assertEquals("device.invalid", TestPc.code(connect(MAX), heard), "played back later");
        String device = a.device(E2ee.GAME);
        byte[] right = E2ee.hello(MAX.uuid, device, TestPc.challenge(t));
        byte[] good = a.game.sign("DeviceHello", right);
        for (byte[] wrong : List.of(new byte[0], new byte[64], a.launcher.sign("DeviceHello", right), a.identity.sign("DeviceHello", right),
                a.game.sign("DeviceRegister", right), a.game.raw(right), E2ee.malleable(good),
                a.game.sign("DeviceHello", E2ee.hello(TOBY.uuid, device, TestPc.challenge(t))),
                a.game.sign("DeviceHello", E2ee.hello(MAX.uuid, a.device(E2ee.LAUNCHER), TestPc.challenge(t))))) {
            assertEquals("device.invalid", TestPc.code(t, Js.op("device.hello").put("device", device).put("sig", E2ee.b64(wrong)).json()));
        }
        assertEquals("device.not_signed_in", t.code("{'op':'keys.publish','packages':[]}"));
        a.hello(t, E2ee.GAME);

        TestPc b = new TestPc(MAX.uuid, "B");
        b.pinned = a.pinned;
        b.nonce = E2ee.random(32);
        for (JsonArray devices : List.of(b.proofs(E2ee.random(32)), b.proofs(TestPc.challenge(other)), a.proofs(TestPc.challenge(t)),
                new JsonArray(), one(b, t, 0), one(b, t, 1), twice(b, t))) {
            JsonObject request = b.registration(t);
            request.add("devices", devices);
            assertEquals("device.invalid", TestPc.code(t, request), devices.toString());
        }
        // proven for another computer or as the other kind
        TestPc copy = new TestPc(MAX.uuid, "C");
        copy.pinned = a.pinned;
        copy.nonce = b.nonce;
        JsonObject request = copy.registration(t);
        request.addProperty("pc", b.id);
        assertEquals("device.invalid", TestPc.code(t, request));
        for (JsonObject d : Js.list(request, "devices", x -> x)) {
            d.addProperty("kind", "game".equals(Js.str(d, "kind", "")) ? "launcher" : "game");
        }
        request.addProperty("pc", copy.id);
        assertEquals("device.invalid", TestPc.code(t, request));
        assertNull(pending(connect(MAX)));
    }

    private static JsonArray one(TestPc pc, TestPlayer on, int i) {
        JsonArray a = new JsonArray();
        a.add(pc.proofs(TestPc.challenge(on)).get(i));
        return a;
    }

    private static JsonArray twice(TestPc pc, TestPlayer on) {
        JsonArray a = one(pc, on, 0);
        a.add(a.get(0).deepCopy());
        return a;
    }

    @Test
    void aBackupCountsForItsConnectionAndIdentityOnly() throws Exception {
        start();
        TestPc a = computer(MAX, "A");
        TestPlayer t = connect(MAX);
        TestPlayer other = connect(MAX);
        byte[] blob = E2ee.seal(E2ee.random(32), MAX.uuid, 1, a.identity, E2ee.random(16), E2ee.random(24));
        JsonObject old = a.backup(blob, TestPc.challenge(other));
        TestPc.ok(other, old);
        assertEquals("device.invalid", TestPc.code(t, old), "the challenge of another connection");
        String written = a.backUp(t); // a new recovery key
        other.close();
        assertEquals("device.invalid", TestPc.code(connect(MAX), old), "brings back the key the player has replaced");
        byte[] c = TestPc.challenge(t);
        for (byte[] content : List.of(E2ee.recovery(MAX.uuid, 2, blob, c), E2ee.recovery(TOBY.uuid, 1, blob, c),
                E2ee.recovery(MAX.uuid, 1, new byte[E2ee.BLOB], c))) {
            assertEquals("device.invalid", TestPc.code(t, Js.op("recovery.put").put("data", E2ee.b64(blob))
                    .put("sig", E2ee.b64(a.identity.sign("Recovery", content))).json()));
        }
        byte[] version = blob.clone();
        version[0] = 2;
        for (byte[] wrong : List.of(new byte[0], new byte[E2ee.BLOB - 1], java.util.Arrays.copyOf(blob, E2ee.BLOB + 1), new byte[40_000],
                version)) {
            assertEquals("device.invalid", TestPc.code(t, a.backup(wrong, c)), wrong.length + " bytes");
        }
        byte[] stored = E2ee.b64(Js.str(t.ok("{'op':'recovery.get'}"), "data", ""));
        assertNotNull(E2ee.open(E2ee.recoveryKey(written), MAX.uuid, 1, a.pinned, stored));
        TestPlayer toby = connect(TOBY);
        assertNull(Js.str(toby.ok("{'op':'recovery.get'}"), "data", null), "only the own one");
        TestPc none = new TestPc(TOBY.uuid, "T");
        none.identity = E2ee.Key.create();
        none.list = new E2ee.DeviceList(TOBY.uuid, 1, none.identity.pub, 1, 1, List.of(none.devices(1)));
        assertEquals("identity.missing", TestPc.code(toby, none.backup(blob, TestPc.challenge(toby))));
    }

    /** Keys with which a signature fits everything would let anybody speak for the account. */
    @Test
    void weakKeysAreRefused() throws Exception {
        start();
        assertFalse(E2ee.verifyRaw(WEAK, new byte[]{1, 2, 3}, FITS_ALL), "the clients do not take it either");
        TestPlayer t = connect(MAX);
        TestPc a = new TestPc(MAX.uuid, "A");
        E2ee.DeviceList l = new E2ee.DeviceList(MAX.uuid, 1, WEAK, 1, 1, List.of(a.devices(1)));
        JsonObject o = Js.op("identity.create").put("list", E2ee.b64(l.bytes())).put("sig", E2ee.b64(FITS_ALL)).put("name", "A")
                .put("devices", a.proofs(TestPc.challenge(t))).json();
        assertEquals("device.invalid", TestPc.code(t, o));
        E2ee.Key identity = E2ee.Key.create();
        JsonObject weakDevice = TestPc.signed("identity.create", new E2ee.DeviceList(MAX.uuid, 1, identity.pub, 1, 1,
                List.of(a.devices(1)[0], E2ee.Device.of(a.id, E2ee.GAME, WEAK, 1))), identity);
        weakDevice.addProperty("name", "A");
        JsonArray devices = one(a, t, 0);
        devices.add(Js.obj().put("key", E2ee.b64(WEAK)).put("kind", "game").put("sig", E2ee.b64(FITS_ALL)).json());
        weakDevice.add("devices", devices);
        assertEquals("device.invalid", TestPc.code(t, weakDevice));
        assertNull(TestPc.identityOf(t, MAX.uuid));
    }

    @Test
    void anIdentityBeginsInExactlyOneWay() throws Exception {
        start();
        TestPlayer t = connect(MAX);
        TestPc a = new TestPc(MAX.uuid, "A");
        TestPc b = new TestPc(MAX.uuid, "B");
        E2ee.Key k = E2ee.Key.create();
        for (E2ee.DeviceList l : List.of(new E2ee.DeviceList(MAX.uuid, 1, k.pub, 2, 1, List.of(a.devices(1))),
                new E2ee.DeviceList(MAX.uuid, 2, k.pub, 1, 1, List.of(a.devices(1))),
                new E2ee.DeviceList(TOBY.uuid, 1, k.pub, 1, 1, List.of(a.devices(1))),
                new E2ee.DeviceList(MAX.uuid, 1, k.pub, 1, 1, List.of(a.devices(1)[0])),
                new E2ee.DeviceList(MAX.uuid, 1, k.pub, 1, 1, List.of(b.devices(1))),
                new E2ee.DeviceList(MAX.uuid, 1, k.pub, 1, 1, Stream.of(a.devices(1), b.devices(1)).flatMap(Stream::of).toList()))) {
            JsonObject o = a.creation(t, "identity.create", k, 1);
            JsonObject wrong = TestPc.signed("identity.create", l, k);
            o.add("list", wrong.get("list"));
            o.add("sig", wrong.get("sig"));
            assertFalse("ok".equals(TestPc.code(t, o)), l.toString());
        }
        assertEquals("identity.missing", TestPc.code(t, a.creation(t, "identity.reset", k, 1)));
        a.pinned = k.pub;
        a.nonce = E2ee.random(32);
        assertFalse("ok".equals(TestPc.code(t, a.registration(t))), "nobody could let it in");
        assertNull(TestPc.identityOf(t, MAX.uuid));
        a.create(t);
        // the next identity has to be the next one
        for (int generation : new int[]{1, 3}) {
            assertFalse("ok".equals(TestPc.code(t, b.creation(t, "identity.reset", E2ee.Key.create(), generation))));
        }
        unchanged(a);
        // the only computer keeps its own keys: nobody else has to be asked
        E2ee.Key next = E2ee.Key.create();
        JsonObject o = a.creation(t, "identity.reset", next, 2);
        assertFalse(TestPc.ok(t, o).has("due"));
        a.settle(next, o);
        unchanged(a);
    }

    // ------------------------------------------------------------------ the server as the attacker

    /** What a server that wants its own key in the list could pass on: every change gives another code, and nothing is signed. */
    @Test
    void aServerThatChangesTheRequestGetsNoSignature() throws Exception {
        start();
        TestPc a = computer(MAX, "A");
        TestPc b = new TestPc(MAX.uuid, "B");
        TestPlayer t = connect(MAX);
        b.register(t);
        JsonObject honest = pending(connect(MAX));
        String code = b.code();
        assertNotNull(a.approve(honest, code));
        for (String key : List.of("pc", "identity", "nonce")) {
            JsonObject o = honest.deepCopy();
            o.addProperty(key, key.equals("pc") ? E2ee.hex(E2ee.random(16)) : E2ee.b64(E2ee.random(32)));
            assertNull(a.approve(o, code), key);
        }
        for (int i = 0; i < 2; i++) {
            JsonObject o = honest.deepCopy();
            o.getAsJsonArray("devices").get(i).getAsJsonObject().addProperty("key", E2ee.Key.create().text());
            assertNull(a.approve(o, code), "key " + i);
        }
        JsonObject swapped = honest.deepCopy();
        for (JsonObject d : Js.list(swapped, "devices", x -> x)) {
            d.addProperty("kind", "game".equals(Js.str(d, "kind", "")) ? "launcher" : "game");
        }
        assertNull(a.approve(swapped, code), "launcher and game exchanged");
        unchanged(a);
    }

    /** The new computer settled on an identity before it made its code; a list of any other one lets nobody in. */
    @Test
    void theNewComputerTakesNoListOfAnotherIdentity() throws Exception {
        start();
        TestPc a = computer(MAX, "A");
        TestPc b = new TestPc(MAX.uuid, "B");
        TestPlayer t = connect(MAX);
        b.register(t);
        E2ee.Key server = E2ee.Key.create();
        List<JsonObject> lies = new ArrayList<>();
        E2ee.DeviceList real = a.list.with(b.devices(1));
        E2ee.DeviceList own = new E2ee.DeviceList(MAX.uuid, 1, server.pub, 2, 1, real.devices());
        lies.add(TestPc.signed("x", own, server)); // an identity of its own, everything else right
        lies.add(TestPc.signed("x", real, server)); // the right one named, but not signed by it
        lies.add(TestPc.signed("x", a.list, a.identity)); // it was not let in
        TestPc c = new TestPc(MAX.uuid, "C");
        lies.add(TestPc.signed("x", a.list.with(c.devices(1)), a.identity)); // somebody else was
        lies.add(TestPc.signed("x", a.list.with(b.devices(1)[0], E2ee.Device.of(b.id, E2ee.GAME, server.pub, 1)), a.identity));
        lies.add(TestPc.signed("x", new E2ee.DeviceList(TOBY.uuid, 1, a.pinned, 2, 1, real.devices()), a.identity));
        for (JsonObject lie : lies) {
            assertFalse(b.accept(lie), lie.toString());
        }
        a.publish(t, a.approve(pending(connect(MAX)), b.code()));
        JsonObject truth = TestPc.identityOf(t, MAX.uuid);
        assertTrue(b.accept(truth));
        // later on neither an older list nor another one with the same number
        E2ee.DeviceList second = b.list;
        a.publish(t, a.list.next(9, a.list.devices()));
        assertTrue(b.accept(TestPc.identityOf(t, MAX.uuid)));
        assertFalse(b.accept(truth), "an old list");
        assertFalse(b.accept(TestPc.signed("x", second.next(10, second.devices()), a.identity)), "another one with this number");
    }

    /** The server refuses a request that was made for an identity that is not the one of now. */
    @Test
    void aRequestForAnOldIdentityHasToBeginAnew() throws Exception {
        DeviceService.activeMs = 0;
        start();
        computer(MAX, "A");
        TestPlayer t = connect(MAX);
        TestPc b = new TestPc(MAX.uuid, "B");
        b.register(t);
        TestPc c = new TestPc(MAX.uuid, "C");
        c.reset(t);
        assertNull(pending(connect(MAX)), "it waited for the old identity");
        assertEquals("device.list_outdated", TestPc.code(t, b.registration(t)));
        String before = b.code();
        b.register(t);
        assertFalse(before.equals(b.code()));
        c.publish(t, c.approve(pending(connect(MAX)), b.code()));
        assertTrue(b.accept(TestPc.identityOf(t, MAX.uuid)));
    }

    // ------------------------------------------------------------------ how often

    @Test
    void guessingHasAnEnd() throws Exception {
        start();
        TestPc a = computer(MAX, "A");
        TestPlayer t = connect(MAX);
        a.backUp(t);
        TestLimits.set(api, "rate.devices.signatures", 3);
        TestLimits.set(api, "rate.devices.recovery", 2);
        E2ee.DeviceList l = a.list.next(1, a.list.devices());
        JsonObject wrong = TestPc.signed("device.list", l, E2ee.Key.create());
        List<String> codes = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            codes.add(TestPc.code(t, wrong));
        }
        assertEquals(List.of("device.invalid", "device.invalid", "device.invalid"), codes.subList(0, 3));
        assertTrue(codes.get(3).startsWith("rate.") && codes.get(4).startsWith("rate."), codes.toString());
        t.ok("{'op':'recovery.get'}");
        t.ok("{'op':'recovery.get'}");
        assertTrue(connect(MAX).code("{'op':'recovery.get'}").startsWith("rate."), "over all connections");
        assertEquals("ok", connect(TOBY).code("{'op':'recovery.get'}"), "for each account");
    }

    @Test
    void namesAreShortAndPlain() throws Exception {
        start();
        TestPc a = computer(MAX, "A");
        TestPlayer t = connect(MAX);
        for (String wrong : List.of("", " ", "\\u0000\\u202e", "x".repeat(33))) {
            assertFalse("ok".equals(t.code("{'op':'device.rename','pc':'" + a.id + "','name':'" + wrong + "'}")), wrong);
        }
        t.ok("{'op':'device.rename','pc':'" + a.id + "','name':'" + "x".repeat(32) + "'}");
        // nothing that could make another computer out of it on the screen
        t.ok("{'op':'device.rename','pc':'" + a.id + "','name':' My\\n\\u202e PC\\u0000 '}");
        assertEquals(List.of("My PC"), Js.list(t.ok("{'op':'device.all'}"), "pcs", p -> Js.str(p, "name", "")));
    }
}
