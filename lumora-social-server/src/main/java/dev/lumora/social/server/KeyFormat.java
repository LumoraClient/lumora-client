package dev.lumora.social.server;

import java.io.ByteArrayOutputStream;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * What clients sign and how it is hashed, see "Schlüssel und Geräte" in docs/SOCIAL.md: the form of {@code SignContent} in
 * RFC 9420 with labels of its own, so that a signature for one purpose never counts for another one. The server only checks;
 * it holds no private key. Everything here is the same in the library of the clients.
 */
final class KeyFormat {
    static final int KEY = 32;
    static final int SIGNATURE = 64;
    static final int RANDOM = 32;
    private static final Pattern ID = Pattern.compile("[0-9a-f]{32}");
    /** What precedes the 32 bytes of an Ed25519 key in the X.509 form Java reads. */
    private static final byte[] X509 = HexFormat.of().parseHex("302a300506032b6570032100");
    private static final BigInteger P = BigInteger.TWO.pow(255).subtract(BigInteger.valueOf(19));
    /** The y of the points of a small order: with such a key a signature can fit any message. */
    private static final Set<BigInteger> SMALL = Set.of(BigInteger.ZERO, BigInteger.ONE, P.subtract(BigInteger.ONE),
            number(HexFormat.of().parseHex("c7176a703d4dd84fba3c0b760d10670f2a2053fa2c39ccc64ec7fd7792ac037a")),
            number(HexFormat.of().parseHex("26e8958fc2b227b045c3f489f2ef98f0d5dfac05d3c63339b13802886d53fc05")));

    private KeyFormat() {
    }

    /** Puts bytes together, numbers in big endian. */
    static final class Bytes {
        private final ByteArrayOutputStream out = new ByteArrayOutputStream();

        Bytes add(byte[] b) {
            out.writeBytes(b);
            return this;
        }

        /** A uuid or the id of a device or PC. */
        Bytes id(String hex) {
            return add(HexFormat.of().parseHex(hex));
        }

        Bytes u8(int v) {
            out.write(v);
            return this;
        }

        Bytes u32(long v) {
            return add(ByteBuffer.allocate(4).putInt((int) v).array());
        }

        Bytes u64(long v) {
            return add(ByteBuffer.allocate(8).putLong(v).array());
        }

        /** The length as in RFC 9420, 2.1.2, then the bytes. */
        private Bytes sized(byte[] b) {
            if (b.length < 1 << 6) {
                u8(b.length);
            } else if (b.length < 1 << 14) {
                add(ByteBuffer.allocate(2).putShort((short) (b.length | 1 << 14)).array());
            } else {
                u32(b.length | 1L << 31);
            }
            return add(b);
        }

        byte[] get() {
            return out.toByteArray();
        }
    }

    static byte[] framed(String label, byte[] content) {
        return new Bytes().sized(("Lumora 1.0 " + label).getBytes(StandardCharsets.UTF_8)).sized(content).get();
    }

    static byte[] sha256(byte[] b) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(b);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    static String deviceId(byte[] key) {
        return HexFormat.of().formatHex(sha256(framed("DeviceId", key)), 0, 16);
    }

    /**
     * Whether the owner of the key signed this for this purpose. As strict as the clients: only the one form of a key and of a
     * signature, and no key of a small order. Never under the lock of the hub.
     */
    static boolean signed(byte[] key, String label, byte[] content, byte[] signature) {
        if (key.length != KEY || signature.length != SIGNATURE || weak(key) || weak(signature)) {
            return false;
        }
        try {
            PublicKey k = KeyFactory.getInstance("Ed25519").generatePublic(new X509EncodedKeySpec(new Bytes().add(X509).add(key).get()));
            Signature s = Signature.getInstance("Ed25519");
            s.initVerify(k);
            s.update(framed(label, content));
            return s.verify(signature);
        } catch (GeneralSecurityException e) {
            return false;
        }
    }

    /** Whether the point in the first 32 bytes has a small order or is not written in its one form. */
    static boolean weak(byte[] point) {
        BigInteger y = number(point);
        return y.compareTo(P) >= 0 || SMALL.contains(y);
    }

    /** The first 32 bytes in little endian, without the bit that belongs to x. */
    private static BigInteger number(byte[] b) {
        byte[] n = new byte[KEY];
        for (int i = 0; i < KEY; i++) {
            n[KEY - 1 - i] = b[i];
        }
        n[0] &= 0x7f;
        return new BigInteger(1, n);
    }

    // ------------------------------------------------------------------ in JSON

    static boolean isId(String s) {
        return s != null && ID.matcher(s).matches();
    }

    static String text(byte[] b) {
        return Base64.getEncoder().encodeToString(b);
    }

    /** Only the one way to write these bytes; null for anything else, also if there are less or more than allowed. */
    static byte[] bytes(String s, int min, int max) {
        if (s == null || s.length() > (max + 2) / 3 * 4) {
            return null;
        }
        try {
            byte[] b = Base64.getDecoder().decode(s);
            return b.length >= min && b.length <= max && text(b).equals(s) ? b : null;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
