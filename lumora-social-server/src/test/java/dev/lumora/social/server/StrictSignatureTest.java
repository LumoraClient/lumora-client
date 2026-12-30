package dev.lumora.social.server;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Random;

import static dev.lumora.social.server.E2eeCases.bytes;
import static dev.lumora.social.server.E2eeCases.text;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Signatures that are right by the formula of Ed25519, but use a second way to write a point or a point of a small order. The
 * library of the clients refuses them, so the server has to as well: else it would hand out lists nobody accepts. They are made
 * here with the plain formulas, because no library makes them.
 */
@Timeout(180)
class StrictSignatureTest {
    private static final BigInteger P = BigInteger.TWO.pow(255).subtract(BigInteger.valueOf(19));
    private static final BigInteger L = BigInteger.TWO.pow(252).add(new BigInteger("27742317777372353535851937790883648493"));
    private static final BigInteger D = BigInteger.valueOf(-121665).multiply(BigInteger.valueOf(121666).modInverse(P)).mod(P);
    private static final BigInteger ROOT = BigInteger.TWO.modPow(P.shiftRight(2), P); // of -1

    private record Point(BigInteger x, BigInteger y) {
        private static final Point NEUTRAL = new Point(BigInteger.ZERO, BigInteger.ONE);

        /** One of the two points with this y. */
        static Point at(BigInteger y, boolean odd) {
            BigInteger y2 = y.multiply(y);
            BigInteger x2 = y2.subtract(BigInteger.ONE).multiply(D.multiply(y2).add(BigInteger.ONE).modInverse(P)).mod(P);
            BigInteger x = x2.modPow(P.add(BigInteger.valueOf(3)).shiftRight(3), P);
            if (!x.multiply(x).mod(P).equals(x2)) {
                x = x.multiply(ROOT).mod(P);
            }
            assertEquals(x2, x.multiply(x).mod(P), "not on the curve");
            return new Point(x.testBit(0) == odd ? x : P.subtract(x), y);
        }

        Point add(Point o) {
            BigInteger a = x.multiply(o.y);
            BigInteger b = y.multiply(o.x);
            BigInteger c = y.multiply(o.y).add(x.multiply(o.x));
            BigInteger e = D.multiply(x.multiply(o.x).mod(P)).multiply(y.multiply(o.y).mod(P)).mod(P);
            return new Point(a.add(b).multiply(BigInteger.ONE.add(e).modInverse(P)).mod(P),
                    c.multiply(BigInteger.ONE.subtract(e).modInverse(P)).mod(P));
        }

        Point times(BigInteger n) {
            Point r = NEUTRAL;
            for (int i = n.bitLength() - 1; i >= 0; i--) {
                r = r.add(r);
                if (n.testBit(i)) {
                    r = r.add(this);
                }
            }
            return r;
        }
    }

    private static final Point BASE = Point.at(BigInteger.valueOf(4).multiply(BigInteger.valueOf(5).modInverse(P)).mod(P), false);
    /** Of the order 8. */
    private static final Point TORSION = Point.at(number(E2ee.hex("26e8958fc2b227b045c3f489f2ef98f0d5dfac05d3c63339b13802886d53fc05")),
            false);

    /**
     * {@code scalar * BASE + torsion * TORSION}, written in one way.
     * @param strict it is the only right way, and the order is not small
     */
    private record Written(BigInteger scalar, int torsion, byte[] bytes, boolean strict) {
        @Override
        public String toString() {
            return E2ee.hex(bytes) + " (torsion " + torsion + ")";
        }
    }

    private static final List<Written> SMALL = new ArrayList<>();
    private static final List<Written> LARGE = new ArrayList<>();

    private static BigInteger number(byte[] little) {
        byte[] b = little.clone();
        for (int i = 0; i < b.length; i++) {
            b[i] = little[b.length - 1 - i];
        }
        return new BigInteger(1, b);
    }

    private static byte[] little(BigInteger n) {
        byte[] b = new byte[32];
        for (int i = 0; i < 32; i++) {
            b[i] = n.shiftRight(8 * i).byteValue();
        }
        return b;
    }

    private static byte[] write(BigInteger y, boolean odd) {
        return little(odd ? y.setBit(255) : y);
    }

    @BeforeAll
    static void points() {
        assertEquals(Point.NEUTRAL, BASE.times(L));
        assertEquals(Point.NEUTRAL, TORSION.times(BigInteger.valueOf(8)));
        assertNotEquals(Point.NEUTRAL, TORSION.times(BigInteger.valueOf(4)));
        BigInteger scalar = new BigInteger(250, new Random(7)).setBit(249);
        Point large = BASE.times(scalar);
        for (int t = 0; t < 8; t++) {
            Point small = TORSION.times(BigInteger.valueOf(t));
            Point p = large.add(small);
            LARGE.add(new Written(scalar, t, write(p.y, p.x.testBit(0)), true));
            for (BigInteger y = small.y; y.bitLength() <= 255; y = y.add(P)) {
                for (boolean odd : new boolean[]{false, true}) {
                    // where x is 0 the bit for it means nothing, and somebody not strict overlooks it
                    if (odd == small.x.testBit(0) || small.x.signum() == 0) {
                        SMALL.add(new Written(BigInteger.ZERO, t, write(y, odd), false));
                    }
                }
            }
        }
        assertEquals(14, SMALL.size());
    }

    /** SHA-512 of all that is signed, as it goes into the formula. */
    private static BigInteger challenge(byte[] r, byte[] key, byte[] message) throws Exception {
        return number(MessageDigest.getInstance("SHA-512").digest(E2ee.bytes(r, key, message))).mod(L);
    }

    private static byte[] framed(byte[] content) {
        return KeyFormat.framed("DeviceList", content);
    }

    @Test
    void theFormulasHereAreRight() throws Exception {
        E2ee.Key key = new E2ee.Key(new byte[32]);
        byte[] h = Arrays.copyOf(MessageDigest.getInstance("SHA-512").digest(key.seed), 32);
        assertArrayEquals(key.pub, encoded(BASE.times(secret(h))));
        // one a library made, taken apart
        byte[] message = framed("x".getBytes(StandardCharsets.UTF_8));
        byte[] signature = key.raw(message);
        byte[] r = Arrays.copyOf(signature, 32);
        BigInteger k = challenge(r, key.pub, message);
        Point sum = Point.at(number(key.pub).clearBit(255), number(key.pub).testBit(255)).times(k)
                .add(Point.at(number(r).clearBit(255), number(r).testBit(255)));
        assertEquals(BASE.times(number(Arrays.copyOfRange(signature, 32, 64))), sum);
    }

    private static byte[] encoded(Point p) {
        return write(p.y, p.x.testBit(0));
    }

    /** The number of a key, from the first half of the hash of its seed. */
    private static BigInteger secret(byte[] half) {
        byte[] b = half.clone();
        b[0] &= (byte) 248;
        b[31] &= 127;
        b[31] |= 64;
        return number(b);
    }

    /** Every kind of key with every kind of R; which of them the formula accepts depends on the message. */
    @Test
    void onlyWhatIsRightAndStrictCounts() throws Exception {
        List<Written> all = new ArrayList<>(LARGE);
        all.addAll(SMALL);
        int accepted = 0;
        int refused = 0;
        for (Written key : all) {
            for (Written r : all) {
                for (int i = 0; i < 24; i++) {
                    byte[] content = {(byte) i};
                    byte[] message = framed(content);
                    BigInteger k = challenge(r.bytes, key.bytes, message);
                    BigInteger s = r.scalar.add(k.multiply(key.scalar)).mod(L);
                    boolean formula = (r.torsion + k.mod(BigInteger.valueOf(8)).intValue() * key.torsion) % 8 == 0;
                    boolean strict = formula && key.strict && r.strict;
                    byte[] signature = E2ee.bytes(r.bytes, little(s));
                    String what = "key " + key + ", R " + r + ", message " + i;
                    assertEquals(strict, KeyFormat.signed(key.bytes, "DeviceList", content, signature), what);
                    if (!strict || key.torsion == 0) { // with other keys BouncyCastle decides by chance
                        assertEquals(strict, E2ee.verifyRaw(key.bytes, message, signature), what);
                    }
                    if (strict) {
                        accepted++;
                        byte[] more = E2ee.bytes(r.bytes, little(s.add(L)));
                        assertFalse(KeyFormat.signed(key.bytes, "DeviceList", content, more), what + ", S + L");
                    } else if (formula) {
                        refused++;
                    }
                }
            }
        }
        assertTrue(accepted > 100 && refused > 500, accepted + " accepted, " + refused + " only right by the formula");
    }

    /** All 19 coordinates with a second way to write them, whether there is such a point or not, and their neighbours. */
    @Test
    void everySecondWayToWriteAPointIsRefused() throws Exception {
        E2ee.Key key = new E2ee.Key(new byte[32]);
        byte[] content = {1};
        for (boolean odd : new boolean[]{false, true}) {
            for (int i = 0; i < 19; i++) {
                byte[] b = write(P.add(BigInteger.valueOf(i)), odd);
                assertTrue(KeyFormat.weak(b), E2ee.hex(b));
                assertEquals(i < 2, KeyFormat.weak(write(BigInteger.valueOf(i), odd)), i + " in its one form");
                byte[] signature = E2ee.bytes(b, little(BigInteger.valueOf(5)));
                assertFalse(KeyFormat.signed(key.pub, "DeviceList", content, signature));
                assertFalse(KeyFormat.signed(b, "DeviceList", content, key.sign("DeviceList", content)));
                assertFalse(KeyFormat.signed(b, "DeviceList", content, signature));
            }
            for (int i = 2; i < 20; i++) {
                assertFalse(KeyFormat.weak(write(P.subtract(BigInteger.valueOf(i)), odd)), "the largest ones");
            }
            // only the last bytes decide, no other one may differ
            for (int i = 1; i < 32; i++) {
                byte[] b = write(P.add(BigInteger.TWO), odd);
                b[i] ^= 1;
                assertFalse(KeyFormat.weak(b), E2ee.hex(b));
            }
        }
    }

    /** The lists of the cases, signed by their real identity in every way that is not strict. */
    @Test
    void listsWithSuchSignaturesAreForged() throws Exception {
        int forged = 0;
        for (JsonObject c : E2eeCases.lists("valid")) {
            byte[] list = bytes(c, "bytes");
            byte[] pub = DeviceList.parse(list).identity();
            for (int which = 0; which < 2; which++) {
                E2ee.Key identity = E2eeCases.identity(which);
                if (!Arrays.equals(identity.pub, pub)) {
                    continue;
                }
                BigInteger a = secret(Arrays.copyOf(MessageDigest.getInstance("SHA-512").digest(identity.seed), 32));
                for (Written r : SMALL) {
                    byte[] signature = E2ee.bytes(r.bytes, little(challenge(r.bytes, pub, framed(list)).multiply(a).mod(L)));
                    assertFalse(KeyFormat.signed(pub, "DeviceList", list, signature), text(c, "name") + ", R " + r);
                    assertFalse(E2ee.verify(pub, "DeviceList", list, signature), text(c, "name") + ", R " + r);
                    forged += r.torsion == 0 ? 1 : 0;
                }
            }
        }
        assertTrue(forged > 0);
        for (JsonObject c : E2eeCases.lists("forged")) {
            byte[] list = bytes(c, "bytes");
            byte[] pub = DeviceList.parse(list).identity();
            assertFalse(KeyFormat.signed(pub, "DeviceList", list, bytes(c, "signature")), text(c, "name"));
            assertFalse(E2ee.verify(pub, "DeviceList", list, bytes(c, "signature")), text(c, "name"));
        }
        assertEquals(SMALL.size(), new HashSet<>(SMALL.stream().map(w -> E2ee.hex(w.bytes)).toList()).size());
    }
}
