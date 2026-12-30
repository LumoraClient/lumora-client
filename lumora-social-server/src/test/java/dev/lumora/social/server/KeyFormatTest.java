package dev.lumora.social.server;

import com.google.gson.JsonObject;
import dev.lumora.social.Js;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.math.BigInteger;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The server takes and refuses exactly what the library of the clients does: {@code docs/social-e2ee/cases.json}. */
class KeyFormatTest {
    private static JsonObject cases;

    @BeforeAll
    static void read() throws IOException {
        cases = Js.object(Files.readString(Path.of("..", "docs", "social-e2ee", "cases.json")));
    }

    private static byte[] bytes(JsonObject o, String key) {
        return Base64.getDecoder().decode(Js.str(o, key, "?"));
    }

    private static List<JsonObject> all(JsonObject o, String key) {
        List<JsonObject> l = Js.list(o, key, x -> x);
        assertFalse(l.isEmpty(), key);
        return l;
    }

    @Test
    void hashes() {
        for (JsonObject c : all(cases, "labeled")) {
            byte[] content = new byte[(int) Js.num(c, "length", -1)];
            Arrays.fill(content, (byte) 'a');
            assertArrayEquals(bytes(c, "sha256"), KeyFormat.sha256(KeyFormat.framed(Js.str(c, "label", ""), content)), c.toString());
        }
        for (JsonObject c : all(cases, "devices")) {
            assertEquals(Js.str(c, "id", ""), KeyFormat.deviceId(bytes(c, "key")));
        }
    }

    @Test
    void validLists() {
        for (JsonObject c : all(Js.obj(cases, "lists"), "valid")) {
            String name = Js.str(c, "name", "");
            DeviceList l = DeviceList.parse(bytes(c, "bytes"));
            assertNotNull(l, name);
            assertFalse(l.tooMany(), name);
            assertEquals(Js.str(c, "account", ""), l.account(), name);
            assertEquals(Js.num(c, "generation", 0), l.generation(), name);
            assertArrayEquals(bytes(c, "identity"), l.identity(), name);
            assertEquals(Js.num(c, "number", 0), l.number(), name);
            assertEquals(Js.num(c, "time", 0), l.time(), name);
            List<JsonObject> devices = all(c, "devices");
            assertEquals(devices.size(), l.entries().size(), name);
            for (int i = 0; i < devices.size(); i++) {
                JsonObject d = devices.get(i);
                DeviceList.Entry e = l.entries().get(i);
                assertEquals(Js.str(d, "id", ""), e.id(), name);
                assertEquals(Js.str(d, "pc", ""), e.pc(), name);
                assertEquals(Js.num(d, "kind", 0) == 2, e.game(), name);
                assertArrayEquals(bytes(d, "key"), e.key(), name);
                assertEquals(Js.num(d, "since", 0), e.since(), name);
            }
            assertTrue(KeyFormat.signed(l.identity(), "DeviceList", bytes(c, "bytes"), bytes(c, "signature")), name);
        }
    }

    @Test
    void malformedLists() {
        for (JsonObject c : all(Js.obj(cases, "lists"), "malformed")) {
            DeviceList l = DeviceList.parse(bytes(c, "bytes"));
            assertTrue(l == null || l.tooMany(), Js.str(c, "name", "")); // the player is told of too many PCs, but it is refused
        }
    }

    /** One of them has the same signature with an S that is not reduced. */
    @Test
    void forgedLists() {
        for (JsonObject c : all(Js.obj(cases, "lists"), "forged")) {
            DeviceList l = DeviceList.parse(bytes(c, "bytes"));
            assertNotNull(l, "only the signature is wrong");
            assertFalse(KeyFormat.signed(l.identity(), "DeviceList", bytes(c, "bytes"), bytes(c, "signature")), Js.str(c, "name", ""));
        }
    }

    @Test
    void proofs() {
        JsonObject proofs = Js.obj(cases, "proofs");
        for (JsonObject c : all(proofs, "register")) {
            byte[] content = new KeyFormat.Bytes().id(Js.str(c, "account", "")).id(Js.str(c, "pc", "")).u8((int) Js.num(c, "kind", 0))
                    .add(bytes(c, "key")).add(bytes(c, "challenge")).get();
            checkProof(c, bytes(c, "key"), content);
        }
        for (JsonObject c : all(proofs, "hello")) {
            checkProof(c, bytes(c, "key"), new KeyFormat.Bytes().id(Js.str(c, "account", "")).id(Js.str(c, "device", ""))
                    .add(bytes(c, "challenge")).get());
        }
        for (String kind : List.of("resetCancel", "login")) {
            for (JsonObject c : all(proofs, kind)) {
                checkProof(c, bytes(c, "key"), new KeyFormat.Bytes().id(Js.str(c, "account", "")).add(bytes(c, "key"))
                        .add(bytes(c, "challenge")).get());
            }
        }
        JsonObject r = Js.obj(cases, "recovery");
        JsonObject c = Js.obj(r, "proof");
        checkProof(c, bytes(r, "identity"), new KeyFormat.Bytes().id(Js.str(r, "account", "")).u32(Js.num(r, "generation", 0))
                .add(KeyFormat.sha256(bytes(r, "blob"))).add(bytes(c, "challenge")).get());
    }

    private static void checkProof(JsonObject c, byte[] key, byte[] content) {
        String label = Js.str(c, "label", "");
        assertArrayEquals(bytes(c, "content"), content, label);
        assertTrue(KeyFormat.signed(key, label, content, bytes(c, "signature")), label);
        assertFalse(KeyFormat.signed(key, label + "2", content, bytes(c, "signature")), "for this purpose only");
        content[content.length - 1] ^= 1;
        assertFalse(KeyFormat.signed(key, label, content, bytes(c, "signature")), "for this connection only");
    }

    /** With a key of a small order there are signatures that fit any message. */
    @Test
    void weakPoints() {
        byte[] one = new byte[32];
        one[0] = 1;
        byte[] signature = new byte[64];
        signature[0] = 1; // R is the neutral element and S is 0: right for every message if the key is neutral too
        assertFalse(KeyFormat.signed(one, "DeviceList", new byte[]{1}, signature));
        BigInteger p = BigInteger.ONE.shiftLeft(255).subtract(BigInteger.valueOf(19));
        for (String y : List.of("0", "1", p.subtract(BigInteger.ONE).toString(), p.toString(), p.add(BigInteger.ONE).toString(),
                "2707385501144840649318225287225658788936804267575313519463743609750303402022",
                "55188659117513257062467267217118295137698188065244968500265048394206261417927")) {
            for (int sign = 0; sign < 2; sign++) {
                byte[] point = little(new BigInteger(y));
                point[31] |= (byte) (sign << 7);
                assertTrue(KeyFormat.weak(point), HexFormat.of().formatHex(point));
            }
        }
        for (JsonObject c : all(cases, "devices")) {
            assertFalse(KeyFormat.weak(bytes(c, "key")));
        }
    }

    private static byte[] little(BigInteger n) {
        byte[] b = new byte[32];
        for (int i = 0; i < 32; i++) {
            b[i] = n.shiftRight(8 * i).byteValue();
        }
        return b;
    }

    @Test
    void onlyOneWayToWriteBytes() {
        assertArrayEquals(new byte[]{1}, KeyFormat.bytes("AQ==", 1, 1));
        for (String s : List.of("", "AQ", "AR==", "AQ==\n", " AQ==", "A-==", "AQI=", "AQIDBA==")) {
            assertNull(KeyFormat.bytes(s, 1, 1), s);
        }
        assertNull(KeyFormat.bytes(null, 0, 1));
        assertTrue(KeyFormat.isId("0123456789abcdef0123456789abcdef"));
        for (String s : List.of("", "0123456789ABCDEF0123456789ABCDEF", "0123456789abcdef0123456789abcde",
                "0123456789abcdef0123456789abcdef\n")) {
            assertFalse(KeyFormat.isId(s), s);
        }
    }
}
