package dev.lumora.social.server;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;

import static dev.lumora.social.server.E2eeCases.ALL;
import static dev.lumora.social.server.E2eeCases.objects;
import static dev.lumora.social.server.E2eeCases.bytes;
import static dev.lumora.social.server.E2eeCases.number;
import static dev.lumora.social.server.E2eeCases.text;
import static dev.lumora.social.server.E2eeCases.texts;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The shared values, calculated once more by {@link E2ee}, which was written from the agreement alone. If one differs, find out
 * who is wrong instead of adapting either side.
 */
class E2eeCasesTest {
    @Test
    void hashes() {
        for (JsonObject c : objects(ALL, "labeled")) {
            byte[] x = new byte[number(c, "length")];
            Arrays.fill(x, (byte) 'a');
            assertEquals(text(c, "sha256"), E2ee.b64(E2ee.hash(text(c, "label"), x)), x.length + " bytes");
        }
    }

    @Test
    void keysAndIds() {
        for (JsonObject d : objects(ALL, "devices")) {
            assertEquals(text(d, "key"), new E2ee.Key(bytes(d, "seed")).text());
            assertEquals(text(d, "id"), E2ee.deviceId(bytes(d, "key")));
        }
        for (JsonObject i : objects(ALL, "identities")) {
            assertEquals(text(i, "key"), new E2ee.Key(bytes(i, "seed")).text());
        }
    }

    @Test
    void lists() {
        for (JsonObject c : E2eeCases.lists("valid")) {
            String name = text(c, "name");
            List<E2ee.Device> devices = objects(c, "devices").stream().map(d -> new E2ee.Device(text(d, "id"), text(d, "pc"),
                    number(d, "kind"), bytes(d, "key"), d.get("since").getAsLong())).toList();
            E2ee.DeviceList l = new E2ee.DeviceList(text(c, "account"), number(c, "generation"), bytes(c, "identity"),
                    c.get("number").getAsLong(), c.get("time").getAsLong(), devices);
            byte[] b = bytes(c, "bytes");
            assertArrayEquals(b, l.bytes(), name);
            assertArrayEquals(b, l.bytes(devices), name + " is in order");
            E2ee.DeviceList read = E2ee.DeviceList.parse(b, bytes(c, "signature"), l.account());
            assertArrayEquals(b, read.bytes(), name);
            assertEquals(l.generation(), read.generation(), name);
            assertEquals(l.number(), read.number(), name);
            E2ee.Key identity = List.of(0, 1, 2).stream().map(E2eeCases::identity).filter(k -> Arrays.equals(k.pub, l.identity()))
                    .findFirst().orElseThrow();
            assertEquals(text(c, "signature"), E2ee.b64(identity.sign("DeviceList", b)), name);
            String other = text(ALL.getAsJsonObject("accounts"), l.account().equals(text(ALL.getAsJsonObject("accounts"), "bob"))
                    ? "alice" : "bob");
            assertThrows(IllegalArgumentException.class, () -> E2ee.DeviceList.parse(b, bytes(c, "signature"), other), name);
        }
    }

    @Test
    void wrongLists() {
        for (JsonObject c : E2eeCases.lists("malformed")) {
            assertThrows(IllegalArgumentException.class, () -> E2ee.DeviceList.parse(bytes(c, "bytes")), text(c, "name"));
        }
        for (JsonObject c : E2eeCases.lists("forged")) {
            E2ee.DeviceList l = E2ee.DeviceList.parse(bytes(c, "bytes")); // the form is right
            assertThrows(IllegalArgumentException.class, () -> E2ee.DeviceList.parse(bytes(c, "bytes"), bytes(c, "signature"), l.account()),
                    text(c, "name"));
        }
    }

    @Test
    void proofs() {
        JsonObject proofs = ALL.getAsJsonObject("proofs");
        for (JsonObject c : objects(proofs, "register")) {
            proof(c, new E2ee.Key(bytes(c, "seed")), E2ee.register(text(c, "account"), text(c, "pc"), number(c, "kind"), bytes(c, "key"),
                    bytes(c, "challenge")));
        }
        for (JsonObject c : objects(proofs, "hello")) {
            proof(c, new E2ee.Key(bytes(c, "seed")), E2ee.hello(text(c, "account"), text(c, "device"), bytes(c, "challenge")));
        }
        for (JsonObject c : objects(proofs, "resetCancel")) {
            proof(c, new E2ee.Key(bytes(c, "seed")), E2ee.resetCancel(text(c, "account"), bytes(c, "key"), bytes(c, "challenge")));
        }
        for (JsonObject c : objects(proofs, "login")) {
            proof(c, new E2ee.Key(bytes(c, "seed")), E2ee.login(text(c, "account"), bytes(c, "key"), bytes(c, "challenge")));
        }
    }

    private static void proof(JsonObject c, E2ee.Key key, byte[] content) {
        assertEquals(text(c, "content"), E2ee.b64(content));
        assertEquals(text(c, "signature"), E2ee.b64(key.sign(text(c, "label"), content)));
        assertTrue(E2ee.verify(key.pub, text(c, "label"), content, bytes(c, "signature")));
    }

    @Test
    void approvalCodes() {
        for (JsonObject c : objects(ALL, "approval")) {
            String code = E2ee.approvalCode(text(c, "account"), bytes(c, "identity"), text(c, "pc"), bytes(c, "launcherKey"),
                    bytes(c, "gameKey"), bytes(c, "nonce"));
            assertEquals(text(c, "code"), code);
            texts(c, "accepted").forEach(t -> assertEquals(code, E2ee.typed(t), "typed: " + t));
            texts(c, "refused").forEach(t -> assertNotEquals(code, E2ee.typed(t), "typed: " + t));
        }
    }

    @Test
    void recovery() {
        JsonObject c = ALL.getAsJsonObject("recovery");
        byte[] key = bytes(c, "key");
        assertEquals(text(c, "text"), E2ee.recoveryText(key));
        texts(c, "accepted").forEach(t -> assertArrayEquals(key, E2ee.recoveryKey(t), t));
        texts(c, "refused").forEach(t -> assertThrows(IllegalArgumentException.class, () -> E2ee.recoveryKey(t), t));

        String account = text(c, "account");
        int generation = number(c, "generation");
        E2ee.Key identity = new E2ee.Key(bytes(c, "identitySeed"));
        assertEquals(text(c, "identity"), identity.text());
        byte[] blob = bytes(c, "blob");
        assertEquals(text(c, "blob"), E2ee.b64(E2ee.seal(key, account, generation, identity, bytes(c, "salt"), bytes(c, "nonce"))));
        E2ee.Key open = E2ee.open(key, account, generation, identity.pub, blob);
        assertNotNull(open);
        assertArrayEquals(identity.seed, open.seed);
        for (String wrong : texts(c, "refusedBlobs")) {
            assertNull(E2ee.open(key, account, generation, identity.pub, E2ee.b64(wrong)), wrong);
        }
        assertNull(E2ee.open(key, account, generation + 1, identity.pub, blob));
        assertNull(E2ee.open(key, text(ALL.getAsJsonObject("accounts"), "bob"), generation, identity.pub, blob));
        JsonObject proof = c.getAsJsonObject("proof");
        proof(proof, identity, E2ee.recovery(account, generation, blob, bytes(proof, "challenge")));
    }

    @Test
    void safetyNumbers() {
        for (JsonObject c : objects(ALL, "safetyNumbers")) {
            assertEquals(text(c, "number"), E2ee.safetyNumber(text(c, "own"), bytes(c, "ownIdentity"), text(c, "other"),
                    bytes(c, "otherIdentity")));
        }
        JsonObject signal = ALL.getAsJsonObject("signal");
        List<String> halves = List.of("alice", "bob").stream().map(signal::getAsJsonObject)
                .map(p -> E2ee.fingerprint(text(p, "id").getBytes(StandardCharsets.US_ASCII), bytes(p, "identity"))).sorted().toList();
        assertEquals(text(signal, "number"), String.join("", halves));
    }

    @Test
    void keysForTheGame() {
        JsonObject c = ALL.getAsJsonObject("gameKeys");
        byte[] magic = "LE2K".getBytes(StandardCharsets.US_ASCII);
        byte[] all = E2ee.bytes(magic, (byte) 1, text(c, "account"), bytes(c, "game"), bytes(c, "trust"));
        assertEquals(85, all.length);
        assertEquals(text(c, "stdin"), E2ee.b64(all));
    }
}
