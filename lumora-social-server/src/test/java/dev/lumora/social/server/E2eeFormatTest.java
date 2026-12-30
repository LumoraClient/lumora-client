package dev.lumora.social.server;

import org.bouncycastle.crypto.params.Ed25519PublicKeyParameters;
import org.bouncycastle.crypto.signers.Ed25519Signer;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** {@link E2ee} and {@link MlsPackage} against published test values, so that they are fit to judge the others. */
class E2eeFormatTest {
    private static final String ACCOUNT = SocialServerTest.MAX.uuid;
    private static final String OTHER = SocialServerTest.TOBY.uuid;
    private static final String PC = "0f".repeat(16);

    @Test
    void lengthsAreWrittenAsInRfc9420() {
        assertEquals("00", E2ee.hex(E2ee.vl(new byte[0])));
        assertEquals("3f", E2ee.hex(E2ee.vl(new byte[63])).substring(0, 2));
        assertEquals("4040", E2ee.hex(E2ee.vl(new byte[64])).substring(0, 4));
        assertEquals("7fff", E2ee.hex(E2ee.vl(new byte[16383])).substring(0, 4));
        assertEquals("80004000", E2ee.hex(E2ee.vl(new byte[16384])).substring(0, 8));
        assertEquals("0f" + E2ee.hex("Lumora 1.0 Test".getBytes(StandardCharsets.US_ASCII)) + "03010203",
                E2ee.hex(E2ee.content("Test", E2ee.hex("010203"))));
    }

    /** RFC 8032, section 7.1, test 1. */
    @Test
    void ed25519() {
        E2ee.Key k = new E2ee.Key(E2ee.hex("9d61b19deffd5a60ba844af492ec2cc44449c5697b326919703bac031cae7f60"));
        assertEquals("d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a", E2ee.hex(k.pub));
        byte[] signature = k.raw(new byte[0]);
        assertEquals("e5564300c360ac729086e2cc806e828a84877f1eb8e5d974d873e065224901555fb8821590a33bacc61e39701cf9b46bd25bf5f0595bbe24"
                + "655141438e7a100b", E2ee.hex(signature));
        assertTrue(E2ee.verifyRaw(k.pub, new byte[0], signature));
        assertFalse(E2ee.verifyRaw(k.pub, new byte[1], signature));
        assertFalse(E2ee.verifyRaw(k.pub, new byte[0], new byte[64]));
        assertFalse(E2ee.verifyRaw(k.pub, new byte[0], new byte[0]));
        assertFalse(E2ee.verifyRaw(k.pub, new byte[0], E2ee.malleable(signature)), "a second form of the same signature");
    }

    @Test
    void bouncyCastleChecksWhatTheJdkSigned() {
        E2ee.Key k = E2ee.Key.create();
        byte[] signature = k.sign("DeviceHello", E2ee.hex("0102"));
        Ed25519Signer s = new Ed25519Signer();
        s.init(false, new Ed25519PublicKeyParameters(k.pub));
        byte[] signed = E2ee.content("DeviceHello", E2ee.hex("0102"));
        s.update(signed, 0, signed.length);
        assertTrue(s.verifySignature(signature));
        assertFalse(E2ee.verify(k.pub, "DeviceRegister", E2ee.hex("0102"), signature), "for one purpose only");
    }

    /** RFC 5869, test case 1. */
    @Test
    void hkdf() {
        assertEquals("3cb25f25faacd57a90434f64d0362f2a2d2d0a90cf1a5a4c5db02d56ecc4c5bf34007208d5b887185865",
                E2ee.hex(E2ee.hkdf(E2ee.hex("0b".repeat(22)), E2ee.hex("000102030405060708090a0b0c"),
                        E2ee.hex("f0f1f2f3f4f5f6f7f8f9"), 42)));
    }

    /** draft-irtf-cfrg-xchacha, section A.3.1. */
    @Test
    void xchacha20poly1305() {
        byte[] key = new byte[32];
        byte[] nonce = new byte[24];
        for (int i = 0; i < 32; i++) {
            key[i] = (byte) (0x80 + i);
        }
        for (int i = 0; i < 24; i++) {
            nonce[i] = (byte) (0x40 + i);
        }
        byte[] aad = E2ee.hex("50515253c0c1c2c3c4c5c6c7");
        byte[] text = ("Ladies and Gentlemen of the class of '99: If I could offer you only one tip for the future, sunscreen "
                + "would be it.").getBytes(StandardCharsets.US_ASCII);
        byte[] sealed = E2ee.xchacha20poly1305(true, key, nonce, aad, text);
        assertEquals("bd6d179d3e83d43b9576579493c0e939572a1700252bfaccbed2902c21396cbb731c7f1b0b4aa6440bf3a82f4eda7e39ae64c6708c54c216"
                + "cb96b72e1213b4522f8c9ba40db5d945b11b69b982c1bb9e3f3fac2bc369488f76b2383565d3fff921f9664c97637da9768812f615c68b13b52e"
                + "c0875924c1c7987947deafd8780acf49", E2ee.hex(sealed));
        assertArrayEquals(text, E2ee.xchacha20poly1305(false, key, nonce, aad, sealed));
        assertNull(E2ee.xchacha20poly1305(false, key, nonce, new byte[0], sealed));
    }

    /** BIP-350. */
    @Test
    void bech32m() {
        assertEquals("a1lqfn3a", E2ee.bech32m("a", new byte[0]));
        String all = "abcdef1l7aum6echk45nj3s0wdvt2fg8x9yrzpqzd3ryx";
        assertEquals("ffbbcdeb38bdab49ca307b9ac5a928398a418820", E2ee.hex(E2ee.fromBech32m("abcdef", all)));
        assertEquals(all, E2ee.bech32m("abcdef", E2ee.fromBech32m("abcdef", all.toUpperCase(java.util.Locale.ROOT))));
        for (String wrong : List.of("a12uel5l", "A1lqfn3a", "a1lqfn3", "a1lqfn3b", "b1lqfn3a", "a1", "")) {
            assertThrows(IllegalArgumentException.class, () -> E2ee.fromBech32m("a", wrong), wrong);
        }
    }

    @Test
    void aTypingMistakeInTheRecoveryKeyIsFound() {
        byte[] key = E2ee.random(32);
        String text = E2ee.recoveryText(key);
        assertTrue(text.startsWith("lumora1") && text.length() == 7 + 52 + 6, text);
        assertArrayEquals(key, E2ee.recoveryKey(text));
        assertArrayEquals(key, E2ee.recoveryKey(text.toUpperCase(java.util.Locale.ROOT)));
        for (int i = 7; i < text.length(); i++) {
            String wrong = text.substring(0, i) + (text.charAt(i) == 'q' ? 'p' : 'q') + text.substring(i + 1);
            assertThrows(IllegalArgumentException.class, () -> E2ee.recoveryKey(wrong), wrong);
        }
    }

    /** The values libsignal publishes for its numeric fingerprints, version 1. */
    @Test
    void safetyNumber() {
        String alice = E2ee.fingerprint("+14152222222".getBytes(StandardCharsets.US_ASCII),
                E2ee.hex("0506863bc66d02b40d27b8d49ca7c09e9239236f9d7d25d6fcca5ce13c7064d868"));
        String bob = E2ee.fingerprint("+14153333333".getBytes(StandardCharsets.US_ASCII),
                E2ee.hex("05f781b6fb32fed9ba1cf2de978d4d5da28dc34046ae814402b5c0dbd96fda907b"));
        assertEquals("300354477692869396892869876765458257569162576843440918079131", alice + bob);

        byte[] a = E2ee.Key.create().pub;
        byte[] b = E2ee.Key.create().pub;
        String number = E2ee.safetyNumber(ACCOUNT, a, OTHER, b);
        assertTrue(number.matches("[0-9]{60}"), number);
        assertEquals(number, E2ee.safetyNumber(OTHER, b, ACCOUNT, a), "both see the same");
        assertNotEquals(number, E2ee.safetyNumber(OTHER, a, ACCOUNT, b), "the keys belong to their accounts");
    }

    @Test
    void theApprovalCodeCoversEverythingAndForgivesSpellings() {
        byte[][] v = {E2ee.random(32), E2ee.random(32), E2ee.random(32), E2ee.random(32)};
        String code = E2ee.approvalCode(ACCOUNT, v[0], PC, v[1], v[2], v[3]);
        assertTrue(code.matches("([0-9A-HJKMNP-TV-Z]{4}-){3}[0-9A-HJKMNP-TV-Z]{4}"), code);
        List<String> others = new ArrayList<>(List.of(E2ee.approvalCode(OTHER, v[0], PC, v[1], v[2], v[3]),
                E2ee.approvalCode(ACCOUNT, v[0], "f0".repeat(16), v[1], v[2], v[3]),
                E2ee.approvalCode(ACCOUNT, v[0], PC, v[2], v[1], v[3])));
        for (byte[] part : v) {
            part[31] ^= 1;
            others.add(E2ee.approvalCode(ACCOUNT, v[0], PC, v[1], v[2], v[3]));
            part[31] ^= 1;
        }
        assertEquals(7, others.stream().filter(c -> !c.equals(code)).distinct().count());
        assertEquals("0011-1ABC-DEFG-HJKM", E2ee.typed(" oO-il1a bcdefghjkm "));
        assertEquals(code, E2ee.typed(code.toLowerCase(java.util.Locale.ROOT).replace("-", "").replace('0', 'o').replace('1', 'l')));
    }

    @Test
    void aBackupOpensOnlyWithEverythingThatBelongsToIt() {
        E2ee.Key identity = E2ee.Key.create();
        byte[] key = E2ee.random(32);
        byte[] blob = E2ee.seal(key, ACCOUNT, 3, identity, E2ee.random(16), E2ee.random(24));
        assertEquals(E2ee.BLOB, blob.length);
        assertArrayEquals(identity.seed, E2ee.open(key, ACCOUNT, 3, identity.pub, blob).seed);
        assertNull(E2ee.open(E2ee.random(32), ACCOUNT, 3, identity.pub, blob));
        assertNull(E2ee.open(key, OTHER, 3, identity.pub, blob));
        assertNull(E2ee.open(key, ACCOUNT, 2, identity.pub, blob));
        assertNull(E2ee.open(key, ACCOUNT, 3, E2ee.Key.create().pub, blob));
        for (int i = 0; i < blob.length; i++) {
            byte[] changed = blob.clone();
            changed[i] ^= 1;
            assertNull(E2ee.open(key, ACCOUNT, 3, identity.pub, changed), "byte " + i);
        }
    }

    // ------------------------------------------------------------------ lists of devices

    private static E2ee.DeviceList list(E2ee.Key identity, int pcs) {
        List<E2ee.Device> devices = new ArrayList<>();
        for (int i = 0; i < pcs; i++) {
            String pc = E2ee.hex(E2ee.random(16));
            devices.add(E2ee.Device.of(pc, E2ee.LAUNCHER, E2ee.Key.create().pub, 1));
            devices.add(E2ee.Device.of(pc, E2ee.GAME, E2ee.Key.create().pub, 1));
        }
        return new E2ee.DeviceList(ACCOUNT, 1, identity.pub, 1, 2, devices);
    }

    @Test
    void aListIsReadInExactlyOneForm() {
        E2ee.Key identity = E2ee.Key.create();
        E2ee.DeviceList l = list(identity, 4);
        byte[] b = l.bytes();
        assertEquals(70 + 8 * 73, b.length);
        byte[] signature = identity.sign("DeviceList", b);
        assertArrayEquals(b, E2ee.DeviceList.parse(b, signature, ACCOUNT).bytes());
        assertThrows(IllegalArgumentException.class, () -> E2ee.DeviceList.parse(b, signature, OTHER));
        for (int i = 0; i < b.length; i++) {
            byte[] changed = b.clone();
            changed[i] ^= 1;
            assertThrows(IllegalArgumentException.class, () -> E2ee.DeviceList.parse(changed, signature, ACCOUNT), "byte " + i);
        }
        for (byte[] wrong : wrongForms(l)) {
            assertThrows(RuntimeException.class, () -> E2ee.DeviceList.parse(wrong));
        }
    }

    /** Lists nobody may take, even if the identity has signed them. */
    static List<byte[]> wrongForms(E2ee.DeviceList l) {
        byte[] b = l.bytes();
        List<byte[]> all = new ArrayList<>();
        all.add(new byte[0]);
        all.add(Arrays.copyOf(b, b.length - 1));
        all.add(Arrays.copyOf(b, b.length + 1));
        all.add(Arrays.copyOf(b, 70));
        byte[] version = b.clone();
        version[0] = 2;
        all.add(version);
        byte[] none = Arrays.copyOf(b, 70);
        none[69] = 0;
        all.add(none);
        List<E2ee.Device> sorted = E2ee.DeviceList.parse(b).devices();
        List<E2ee.Device> order = new ArrayList<>(sorted);
        Collections.reverse(order);
        all.add(l.bytes(order));
        E2ee.Device first = sorted.get(0);
        all.add(l.bytes(List.of(first, first)));
        String id = "00".repeat(16); // not the one of the key
        all.add(l.bytes(List.of(new E2ee.Device(id, first.pc(), first.kind(), first.key(), 1))));
        for (int kind : new int[]{0, 3, 255}) {
            all.add(l.bytes(List.of(new E2ee.Device(first.id(), first.pc(), kind, first.key(), 1))));
        }
        E2ee.Device twin = E2ee.Device.of(first.pc(), first.kind(), E2ee.Key.create().pub, 1);
        all.add(new E2ee.DeviceList(l.account(), l.generation(), l.identity(), l.number(), l.time(), List.of(first, twin)).bytes());
        for (int generation : new int[]{0, Integer.MIN_VALUE, -1}) {
            all.add(new E2ee.DeviceList(l.account(), generation, l.identity(), l.number(), l.time(), sorted).bytes());
        }
        for (long number : new long[]{0, Long.MIN_VALUE, -1}) {
            all.add(new E2ee.DeviceList(l.account(), l.generation(), l.identity(), number, l.time(), sorted).bytes());
        }
        all.add(new E2ee.DeviceList(l.account(), l.generation(), l.identity(), l.number(), Long.MIN_VALUE, sorted).bytes());
        all.add(l.bytes(List.of(new E2ee.Device(first.id(), first.pc(), first.kind(), first.key(), Long.MIN_VALUE))));
        return all;
    }

    // ------------------------------------------------------------------ KeyPackages

    @Test
    void aKeyPackageBelongsToOneDeviceOfTheList() {
        E2ee.Key identity = E2ee.Key.create();
        E2ee.Key device = E2ee.Key.create();
        E2ee.Device d = E2ee.Device.of(PC, E2ee.GAME, device.pub, 1);
        E2ee.DeviceList l = new E2ee.DeviceList(ACCOUNT, 1, identity.pub, 1, 1, List.of(d));
        long now = System.currentTimeMillis();
        for (boolean lastResort : new boolean[]{false, true}) {
            byte[] b = MlsPackage.create(ACCOUNT, device, lastResort);
            assertTrue(b.length < 500, "small: " + b.length);
            MlsPackage p = MlsPackage.read(b);
            assertEquals(lastResort, p.lastResort);
            assertEquals(d, p.owner(l, List.of(), now));
            assertNull(p.owner(l, List.of(d.id()), now), "blocked");
            assertNull(p.owner(l, List.of(), now + 31 * 86_400_000L), "expired");
            assertNull(p.owner(list(identity, 1), List.of(), now), "of a device that is not in the list");
            for (int i = 0; i < b.length; i++) {
                byte[] changed = b.clone();
                changed[i] ^= 1;
                assertThrows(IllegalArgumentException.class, () -> MlsPackage.read(changed), "byte " + i);
                int end = i;
                assertThrows(IllegalArgumentException.class, () -> MlsPackage.read(Arrays.copyOf(b, end)), "cut at " + i);
            }
        }
        // signed by the device, but in the name of another account or device
        long s = now / 1000;
        for (byte[] credential : List.of(MlsPackage.credential(OTHER, d.id()), MlsPackage.credential(ACCOUNT, PC), new byte[0])) {
            assertNull(MlsPackage.read(MlsPackage.create(device, credential, s - 1, s + 1000, false)).owner(l, List.of(), now));
        }
        byte[] own = MlsPackage.credential(ACCOUNT, d.id());
        long longest = s - 5 + MlsPackage.LONGEST;
        assertEquals(d, MlsPackage.read(MlsPackage.create(device, own, s - 5, longest, false)).owner(l, List.of(), now));
        for (long[] time : new long[][]{{s - 5, longest + 1}, {s + 60, s + 100}, {s - 100, s - 60}, {0, -1}, {-1, s + 60}}) {
            assertNull(MlsPackage.read(MlsPackage.create(device, own, time[0], time[1], false)).owner(l, List.of(), now), time[1] + "");
        }
    }
}
