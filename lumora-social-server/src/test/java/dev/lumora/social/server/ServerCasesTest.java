package dev.lumora.social.server;

import com.google.gson.JsonObject;
import dev.lumora.social.Js;
import dev.lumora.social.model.Profile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;

import static dev.lumora.social.server.E2eeCases.ALL;
import static dev.lumora.social.server.E2eeCases.objects;
import static dev.lumora.social.server.E2eeCases.bytes;
import static dev.lumora.social.server.E2eeCases.number;
import static dev.lumora.social.server.E2eeCases.text;
import static dev.lumora.social.server.E2eeCases.texts;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What the library of the clients refuses the server refuses too, and the other way round: the same cases, and random ones. */
@Timeout(180)
class ServerCasesTest extends DeviceFixture {
    private static final Profile ALICE = new Profile(text(ALL.getAsJsonObject("accounts"), "alice"), "Alice");
    private static final Profile BOB = new Profile(text(ALL.getAsJsonObject("accounts"), "bob"), "Bob");
    private static final long SEED = Long.getLong("lumora.seed", 48);

    /** As {@link DeviceService} takes a list: too many devices is an answer of its own, but a refusal too. */
    private static DeviceList read(byte[] b) {
        DeviceList l = DeviceList.parse(b);
        return l == null || l.tooMany() ? null : l;
    }

    // ------------------------------------------------------------------ the checks themselves

    @Test
    void listsAndSignatures() {
        for (JsonObject c : E2eeCases.lists("valid")) {
            DeviceList l = read(bytes(c, "bytes"));
            assertNotNull(l, text(c, "name"));
            assertEquals(text(c, "account"), l.account());
            assertEquals(number(c, "generation"), l.generation());
            assertEquals(c.get("number").getAsLong(), l.number());
            assertEquals(c.get("time").getAsLong(), l.time());
            assertEquals(objects(c, "devices").stream().map(d -> text(d, "id") + text(d, "pc") + number(d, "kind") + text(d, "key")
                    + d.get("since").getAsLong()).toList(), l.entries().stream().map(e -> e.id() + e.pc() + (e.game() ? 2 : 1)
                    + KeyFormat.text(e.key()) + e.since()).toList());
            assertTrue(KeyFormat.signed(l.identity(), "DeviceList", bytes(c, "bytes"), bytes(c, "signature")), text(c, "name"));
        }
        for (JsonObject c : E2eeCases.lists("malformed")) {
            assertEquals(null, read(bytes(c, "bytes")), text(c, "name"));
        }
        for (JsonObject c : E2eeCases.lists("forged")) {
            DeviceList l = read(bytes(c, "bytes"));
            assertNotNull(l, text(c, "name"));
            assertFalse(KeyFormat.signed(l.identity(), "DeviceList", bytes(c, "bytes"), bytes(c, "signature")), text(c, "name"));
        }
    }

    @Test
    void proofsAndIds() {
        objects(ALL, "devices").forEach(d -> assertEquals(text(d, "id"), KeyFormat.deviceId(bytes(d, "key"))));
        for (JsonObject c : objects(ALL, "labeled")) {
            byte[] x = new byte[number(c, "length")];
            Arrays.fill(x, (byte) 'a');
            assertEquals(text(c, "sha256"), KeyFormat.text(KeyFormat.sha256(KeyFormat.framed(text(c, "label"), x))));
        }
        JsonObject proofs = ALL.getAsJsonObject("proofs");
        List<JsonObject> cases = new ArrayList<>(objects(proofs, "register"));
        cases.addAll(objects(proofs, "hello"));
        cases.addAll(objects(proofs, "resetCancel"));
        cases.addAll(objects(proofs, "login"));
        for (JsonObject c : cases) {
            assertTrue(KeyFormat.signed(bytes(c, "key"), text(c, "label"), bytes(c, "content"), bytes(c, "signature")));
            for (String label : List.of("DeviceList", "Recovery", "DeviceRegister", "DeviceHello", "ResetCancel", "Login")) {
                assertEquals(label.equals(text(c, "label")),
                        KeyFormat.signed(bytes(c, "key"), label, bytes(c, "content"), bytes(c, "signature")), label);
            }
        }
    }

    /** Lists out of a few values that are right or just wrong, some of them with changed bytes: both sides decide the same. */
    @Test
    void theServerAndTheClientsReadTheSameLists() {
        System.out.println("ServerCasesTest: seed " + SEED + " (-Dlumora.seed=...)");
        Random random = new Random(SEED);
        long[] numbers = {0, 1, 1, 1, 2, Integer.MAX_VALUE, 1L << 31, Long.MAX_VALUE, Long.MIN_VALUE, -1};
        List<byte[]> keys = new ArrayList<>();
        List<String> pcs = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            byte[] b = new byte[32];
            random.nextBytes(b);
            keys.add(b);
            pcs.add(E2ee.hex(Arrays.copyOf(b, 16)));
        }
        int accepted = 0;
        for (int i = 0; i < 30_000; i++) {
            List<E2ee.Device> devices = new ArrayList<>();
            int count = random.nextInt(11);
            for (int j = 0; j < count; j++) {
                byte[] key = keys.get(random.nextInt(8) == 0 ? random.nextInt(12) : j);
                long since = random.nextInt(20) == 0 ? numbers[random.nextInt(numbers.length)] : 5;
                devices.add(E2ee.Device.of(pcs.get(random.nextInt(8) == 0 ? random.nextInt(12) : j / 2),
                        random.nextInt(20) == 0 ? random.nextInt(4) : j % 2 + 1, key, since));
            }
            boolean usual = random.nextInt(4) > 0;
            E2ee.DeviceList l = new E2ee.DeviceList(MAX.uuid, usual ? 1 : (int) numbers[random.nextInt(numbers.length)], keys.get(0),
                    usual ? 1 : numbers[random.nextInt(numbers.length)], usual ? 1 : numbers[random.nextInt(numbers.length)], devices);
            byte[] b = random.nextInt(10) == 0 ? l.bytes(devices) : l.bytes();
            if (random.nextInt(6) == 0) {
                b[random.nextInt(b.length)] ^= (byte) (1 << random.nextInt(8));
            } else if (random.nextInt(20) == 0) {
                b = Arrays.copyOf(b, random.nextInt(b.length + 100));
            }
            boolean client = true;
            try {
                E2ee.DeviceList.parse(b);
            } catch (IllegalArgumentException e) {
                client = false;
            }
            assertEquals(client, read(b) != null, i + ": " + E2ee.hex(b));
            accepted += client ? 1 : 0;
        }
        assertTrue(accepted > 1000 && accepted < 29_000, accepted + " accepted: the lists are not a test any more");
    }

    // ------------------------------------------------------------------ over a connection

    private static JsonObject list(String op, JsonObject c, String signature) {
        return Js.op(op).put("list", text(c, "bytes")).put("sig", signature).json();
    }

    /** With this computer, whose proofs are made for this connection. */
    private static JsonObject first(TestPlayer on, String op, JsonObject c, String signature, TestPc pc) {
        JsonObject o = list(op, c, signature);
        o.addProperty("name", pc.name);
        o.add("devices", pc.proofs(TestPc.challenge(on)));
        return o;
    }

    private static JsonObject valid(String name) {
        return E2eeCases.lists("valid").stream().filter(c -> text(c, "name").equals(name)).findFirst().orElseThrow();
    }

    private static void holds(TestPlayer on, JsonObject c) throws IOException {
        JsonObject identity = TestPc.identityOf(on, text(c, "account"));
        assertEquals(text(c, "bytes"), Js.str(identity, "list", ""));
        assertEquals(text(c, "signature"), Js.str(identity, "sig", ""));
    }

    @Test
    void theServerTakesTheCasesAndNothingElse() throws Exception {
        start();
        TestPlayer t = connect(ALICE, "launcher");
        TestPc one = E2eeCases.pc(ALICE.uuid, 0);
        TestPc two = E2eeCases.pc(ALICE.uuid, 1);
        E2ee.Key identity = E2eeCases.identity(0);
        JsonObject list = valid("first list, one PC");

        // no identity yet: the wrong ones with a right signature, the forged ones as they are
        for (JsonObject c : E2eeCases.lists("malformed")) {
            JsonObject o = first(t, "identity.create", c, E2ee.b64(identity.sign("DeviceList", bytes(c, "bytes"))), one);
            assertEquals("device.invalid", TestPc.code(t, o), text(c, "name"));
        }
        for (JsonObject c : E2eeCases.lists("forged")) {
            assertEquals("device.invalid", TestPc.code(t, first(t, "identity.create", c, text(c, "signature"), one)), text(c, "name"));
        }
        assertEquals(null, TestPc.identityOf(t, ALICE.uuid));
        TestPc.ok(t, first(t, "identity.create", list, text(list, "signature"), one));
        holds(t, list);

        // the second computer, with the random bytes and the code of the cases
        JsonObject approval = objects(ALL, "approval").get(0);
        two.pinned = identity.pub;
        two.nonce = bytes(approval, "nonce");
        TestPlayer u = connect(ALICE, "launcher");
        TestPc.ok(u, two.registration(u));
        assertEquals(text(approval, "code"), two.code());
        one.settle(identity, list(list));
        JsonObject pending = Js.obj(t.await("device.pending", o -> o.get("pending").isJsonObject()), "pending");
        for (String typed : texts(approval, "refused")) {
            assertEquals(null, one.approve(pending, typed), typed);
        }
        for (String typed : texts(approval, "accepted")) {
            assertNotNull(one.approve(pending, typed), typed);
        }

        for (JsonObject c : E2eeCases.lists("malformed")) {
            String code = TestPc.code(t, list("device.list", c, E2ee.b64(identity.sign("DeviceList", bytes(c, "bytes")))));
            // that there are too many the server says once the rest is right
            assertTrue(List.of("device.invalid", "device.too_many", "device.list_outdated").contains(code), text(c, "name") + ": " + code);
        }
        for (JsonObject c : E2eeCases.lists("forged")) {
            assertEquals("device.invalid", TestPc.code(t, list("device.list", c, text(c, "signature"))), text(c, "name"));
        }
        holds(t, list);
        JsonObject next = valid("second list, two PCs");
        TestPc.ok(t, list("device.list", next, text(next, "signature")));
        holds(t, next);
        // two computers that did not ask, and a number that skips one
        assertEquals("device.invalid", TestPc.code(t, list("device.list", valid("four PCs"), text(valid("four PCs"), "signature"))));
        JsonObject skips = valid("only a game");
        assertEquals("device.list_outdated", TestPc.code(t, list("device.list", skips, text(skips, "signature"))));
        holds(t, next);

        // a new identity that counts at once
        JsonObject other = valid("next identity");
        DeviceService.activeMs = 0;
        TestPc.ok(t, first(t, "identity.reset", other, text(other, "signature"), one));
        holds(t, other);
    }

    private static JsonObject list(JsonObject c) {
        return list("device.list", c, text(c, "signature"));
    }

    @Test
    void theServerTakesTheBackupOfTheCases() throws Exception {
        start();
        TestPlayer t = connect(ALICE, "launcher");
        TestPc pc = E2eeCases.pc(ALICE.uuid, 0);
        JsonObject list = valid("first list, one PC");
        TestPc.ok(t, first(t, "identity.create", list, text(list, "signature"), pc));
        pc.settle(E2eeCases.identity(0), list(list));
        JsonObject c = ALL.getAsJsonObject("recovery");
        byte[] challenge = TestPc.challenge(t);
        for (String wrong : texts(c, "refusedBlobs")) {
            byte[] b = E2ee.b64(wrong);
            // what is wrong inside only somebody with the key can see
            boolean form = b.length == E2ee.BLOB && b[0] == 1;
            assertEquals(form ? "ok" : "device.invalid", TestPc.code(t, pc.backup(b, challenge)), wrong);
        }
        // signed for the connection in the cases, not for this one
        JsonObject old = pc.backup(bytes(c, "blob"), challenge);
        old.addProperty("sig", text(c.getAsJsonObject("proof"), "signature"));
        assertEquals("device.invalid", TestPc.code(t, old));
        TestPc.ok(t, pc.backup(bytes(c, "blob"), challenge));
        byte[] stored = E2ee.b64(Js.str(t.ok("{'op':'recovery.get'}"), "data", ""));
        assertArrayEquals(bytes(c, "blob"), stored);
        assertNotNull(E2ee.open(E2ee.recoveryKey(text(c, "text")), ALICE.uuid, 1, bytes(c, "identity"), stored));
    }

    /** The cases use the same devices for both accounts; on a server a device only ever belongs to one. */
    @Test
    void aDeviceBelongsToOneAccount() throws Exception {
        start();
        TestPlayer bob = connect(BOB, "launcher");
        JsonObject list = valid("another account");
        TestPc.ok(bob, first(bob, "identity.create", list, text(list, "signature"), E2eeCases.pc(BOB.uuid, 0)));
        holds(bob, list);
        TestPlayer alice = connect(ALICE, "launcher");
        JsonObject own = valid("first list, one PC");
        TestPc pc = E2eeCases.pc(ALICE.uuid, 0);
        assertEquals("device.invalid", TestPc.code(alice, first(alice, "identity.create", own, text(own, "signature"), pc)));
        assertEquals("device.invalid", TestPc.code(alice, first(alice, "identity.create", list, text(list, "signature"), pc)));
        assertEquals(null, TestPc.identityOf(alice, ALICE.uuid));
    }
}
