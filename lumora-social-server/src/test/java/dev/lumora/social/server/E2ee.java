package dev.lumora.social.server;

import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters;
import org.bouncycastle.math.ec.rfc8032.Ed25519;

import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.ChaCha20ParameterSpec;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.ByteArrayOutputStream;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.spec.EdECPrivateKeySpec;
import java.security.spec.NamedParameterSpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collection;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.stream.IntStream;
import java.util.stream.Stream;

/**
 * The formats of the end-to-end encryption, a second time: written from the agreement with nothing but the JDK and
 * BouncyCastle, and never from the Rust core or the server. Where one of them says something else, somebody misread it.
 */
final class E2ee {
    static final int LAUNCHER = 1;
    static final int GAME = 2;
    static final int BLOB = 89;
    private static final String LABEL = "Lumora 1.0 ";
    private static final String CROCKFORD = "0123456789ABCDEFGHJKMNPQRSTVWXYZ";
    private static final String BECH32 = "qpzry9x8gf2tvdw0s3jn54khce6mua7l";
    private static final int BECH32M = 0x2bc830a3;
    /** What stands before the 32 bytes of an Ed25519 key in its X.509 form. */
    private static final byte[] X509 = hex("302a300506032b6570032100");
    private static final BigInteger GROUP_ORDER = BigInteger.ONE.shiftLeft(252)
            .add(new BigInteger("27742317777372353535851937790883648493"));
    private static final BigInteger HUNDRED_THOUSAND = BigInteger.valueOf(100_000);
    private static final SecureRandom RANDOM = new SecureRandom();

    private E2ee() {
    }

    // ------------------------------------------------------------------ bytes

    static byte[] hex(String s) {
        return HexFormat.of().parseHex(s);
    }

    static String hex(byte[] b) {
        return HexFormat.of().formatHex(b);
    }

    static String b64(byte[] b) {
        return Base64.getEncoder().encodeToString(b);
    }

    static byte[] b64(String s) {
        return Base64.getDecoder().decode(s);
    }

    static byte[] random(int n) {
        byte[] b = new byte[n];
        RANDOM.nextBytes(b);
        return b;
    }

    /** One after the other: bytes as they are, a text as hex, Byte, Short, Integer and Long in big endian. */
    static byte[] bytes(Object... parts) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (Object p : parts) {
            out.writeBytes(switch (p) {
                case byte[] b -> b;
                case String s -> hex(s);
                case Byte b -> new byte[]{b};
                case Short n -> ByteBuffer.allocate(2).putShort(n).array();
                case Integer n -> ByteBuffer.allocate(4).putInt(n).array();
                case Long n -> ByteBuffer.allocate(8).putLong(n).array();
                default -> throw new IllegalArgumentException(p.getClass().toString());
            });
        }
        return out.toByteArray();
    }

    /** With the length in front, as in RFC 9420 section 2.1.2. */
    static byte[] vl(byte[] x) {
        if (x.length < 1 << 6) {
            return bytes((byte) x.length, x);
        }
        return x.length < 1 << 14 ? bytes((short) (x.length | 1 << 14), x) : bytes(x.length | 1 << 31, x);
    }

    /** What is signed or hashed: nothing can stand for something of another purpose. */
    static byte[] content(String label, byte[] x) {
        return named(LABEL + label, x);
    }

    static byte[] named(String label, byte[] x) {
        return bytes(vl(label.getBytes(StandardCharsets.US_ASCII)), vl(x));
    }

    static byte[] sha256(byte[] x) {
        return digest("SHA-256", x);
    }

    static byte[] hash(String label, byte[] x) {
        return sha256(content(label, x));
    }

    private static byte[] digest(String name, byte[]... parts) {
        try {
            MessageDigest d = MessageDigest.getInstance(name);
            for (byte[] p : parts) {
                d.update(p);
            }
            return d.digest();
        } catch (GeneralSecurityException e) {
            throw new AssertionError(e);
        }
    }

    // ------------------------------------------------------------------ signatures

    /** An Ed25519 key: of an identity, or of a device. */
    static class Key {
        final byte[] seed;
        final byte[] pub;

        Key(byte[] seed) {
            this.seed = seed;
            pub = new Ed25519PrivateKeyParameters(seed).generatePublicKey().getEncoded();
        }

        /** For one that signs elsewhere. */
        Key(byte[] seed, byte[] pub) {
            this.seed = seed;
            this.pub = pub;
        }

        static Key create() {
            return new Key(random(32));
        }

        byte[] sign(String label, byte[] x) {
            return raw(content(label, x));
        }

        byte[] raw(byte[] x) {
            try {
                Signature s = Signature.getInstance("Ed25519");
                s.initSign(KeyFactory.getInstance("Ed25519").generatePrivate(new EdECPrivateKeySpec(NamedParameterSpec.ED25519, seed)));
                s.update(x);
                return s.sign();
            } catch (GeneralSecurityException e) {
                throw new AssertionError(e);
            }
        }

        String text() {
            return b64(pub);
        }
    }

    static boolean verify(byte[] pub, String label, byte[] x, byte[] signature) {
        return verifyRaw(pub, content(label, x), signature);
    }

    static boolean verifyRaw(byte[] pub, byte[] x, byte[] signature) {
        try {
            // BouncyCastle also refuses keys of a small order, the JDK does not; for R it has to be asked
            if (pub.length != 32 || signature.length != 64 || !Ed25519.validatePublicKeyPartial(signature, 0)
                    || !Ed25519.verify(signature, 0, pub, 0, x, 0, x.length)) {
                return false;
            }
            Signature s = Signature.getInstance("Ed25519");
            s.initVerify(KeyFactory.getInstance("Ed25519").generatePublic(new X509EncodedKeySpec(bytes(X509, pub))));
            s.update(x);
            return s.verify(signature);
        } catch (GeneralSecurityException e) {
            return false;
        }
    }

    /** The same signature with S + L: right by the formula, and refused by everybody who checks strictly. */
    static byte[] malleable(byte[] signature) {
        byte[] s = Arrays.copyOfRange(signature, 32, 64);
        byte[] sum = reversed(new BigInteger(1, reversed(s)).add(GROUP_ORDER).toByteArray());
        return bytes(Arrays.copyOf(signature, 32), Arrays.copyOf(sum, 32));
    }

    private static byte[] reversed(byte[] b) {
        byte[] r = new byte[b.length];
        for (int i = 0; i < b.length; i++) {
            r[i] = b[b.length - 1 - i];
        }
        return r;
    }

    // ------------------------------------------------------------------ devices

    static String deviceId(byte[] key) {
        return hex(Arrays.copyOf(hash("DeviceId", key), 16));
    }

    /** @param id @param pc hex */
    record Device(String id, String pc, int kind, byte[] key, long since) {
        static Device of(String pc, int kind, byte[] key, long since) {
            return new Device(deviceId(key), pc, kind, key, since);
        }
    }

    /** The devices of an account, as its identity signs them. */
    record DeviceList(String account, int generation, byte[] identity, long number, long time, List<Device> devices) {
        private static final int HEAD = 70;

        /** As they are to be: sorted by id. */
        byte[] bytes() {
            return bytes(devices.stream().sorted((a, b) -> a.id.compareTo(b.id)).toList());
        }

        /** With the devices in the order given, right or not. */
        byte[] bytes(List<Device> order) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            out.writeBytes(E2ee.bytes((byte) 1, account, generation, identity, number, time, (byte) order.size()));
            order.forEach(d -> out.writeBytes(E2ee.bytes(d.id, d.pc, (byte) d.kind, d.key, d.since)));
            return out.toByteArray();
        }

        /** Exactly this form, or an IllegalArgumentException. */
        static DeviceList parse(byte[] b) {
            require(b.length > HEAD && b[0] == 1 && b.length == HEAD + 73 * b[HEAD - 1], "length or version");
            ByteBuffer in = ByteBuffer.wrap(b, 1, b.length - 1);
            String account = hex(take(in, 16));
            int generation = in.getInt();
            byte[] identity = take(in, 32);
            long number = in.getLong();
            long time = in.getLong();
            int count = in.get();
            // numbers with the highest bit set are negative here, and not allowed
            require(generation >= 1 && number >= 1 && time >= 0 && count >= 1 && count <= 8, "numbers");
            List<Device> devices = new ArrayList<>();
            Set<String> kinds = new HashSet<>();
            Set<String> pcs = new HashSet<>();
            for (int i = 0; i < count; i++) {
                Device d = new Device(hex(take(in, 16)), hex(take(in, 16)), in.get(), take(in, 32), in.getLong());
                require(d.id.equals(deviceId(d.key)), "id of a device");
                require((d.kind == LAUNCHER || d.kind == GAME) && d.since >= 0, "kind or time");
                require(i == 0 || devices.get(i - 1).id.compareTo(d.id) < 0, "order");
                require(kinds.add(d.pc + d.kind), "two of a kind");
                pcs.add(d.pc);
                devices.add(d);
            }
            require(pcs.size() <= 4, "computers");
            return new DeviceList(account, generation, identity, number, time, devices);
        }

        /** Signed by the identity it names, for this account. */
        static DeviceList parse(byte[] b, byte[] signature, String account) {
            DeviceList l = parse(b);
            require(l.account.equals(account), "account");
            require(verify(l.identity, "DeviceList", b, signature), "signature");
            return l;
        }

        DeviceList next(long time, Collection<Device> devices) {
            return new DeviceList(account, generation, identity, number + 1, time, List.copyOf(devices));
        }

        DeviceList with(Device... more) {
            return next(time + 1, Stream.concat(devices.stream(), Stream.of(more)).toList());
        }

        DeviceList without(String pc) {
            return next(time + 1, devices.stream().filter(d -> !d.pc.equals(pc)).toList());
        }
    }

    private static byte[] take(ByteBuffer in, int n) {
        byte[] b = new byte[n];
        in.get(b);
        return b;
    }

    static void require(boolean ok, String what) {
        if (!ok) {
            throw new IllegalArgumentException("invalid " + what);
        }
    }

    static byte[] register(String account, String pc, int kind, byte[] key, byte[] challenge) {
        return bytes(account, pc, (byte) kind, key, challenge);
    }

    static byte[] hello(String account, String device, byte[] challenge) {
        return bytes(account, device, challenge);
    }

    static byte[] resetCancel(String account, byte[] identity, byte[] challenge) {
        return bytes(account, identity, challenge);
    }

    /** What a login brings to get in although all places are taken. */
    static byte[] login(String account, byte[] identity, byte[] challenge) {
        return bytes(account, identity, challenge);
    }

    // ------------------------------------------------------------------ the code for a new computer

    static String approvalCode(String account, byte[] identity, String pc, byte[] launcher, byte[] game, byte[] nonce) {
        BigInteger n = new BigInteger(1, Arrays.copyOf(hash("ApprovalCode", bytes(account, identity, pc, launcher, game, nonce)), 10));
        StringBuilder b = new StringBuilder();
        for (int i = 15; i >= 0; i--) {
            b.append(CROCKFORD.charAt(n.shiftRight(5 * i).intValue() & 31)).append(i % 4 == 0 && i > 0 ? "-" : "");
        }
        return b.toString();
    }

    /** What a player may type for the same code. */
    static String typed(String code) {
        return code.toUpperCase(java.util.Locale.ROOT).replaceAll("[\\s-]", "").replace('O', '0').replace('I', '1').replace('L', '1')
                .replaceAll("(.{4})(?!$)", "$1-");
    }

    // ------------------------------------------------------------------ the recovery key

    static String recoveryText(byte[] key) {
        return bech32m("lumora", key);
    }

    static byte[] recoveryKey(String text) {
        byte[] key = fromBech32m("lumora", text.replaceAll("\\s", ""));
        require(key.length == 32, "recovery key");
        return key;
    }

    static String bech32m(String hrp, byte[] data) {
        int[] values = regroup(data);
        int[] all = Arrays.copyOf(values, values.length + 6);
        int check = polymod(hrp, all) ^ BECH32M;
        StringBuilder b = new StringBuilder(hrp).append('1');
        for (int v : values) {
            b.append(BECH32.charAt(v));
        }
        for (int i = 0; i < 6; i++) {
            b.append(BECH32.charAt(check >>> 5 * (5 - i) & 31));
        }
        return b.toString();
    }

    static byte[] fromBech32m(String hrp, String text) {
        String lower = text.toLowerCase(java.util.Locale.ROOT);
        require(text.equals(lower) || text.equals(text.toUpperCase(java.util.Locale.ROOT)), "mixed case");
        require(lower.startsWith(hrp + "1") && lower.length() >= hrp.length() + 7, "prefix");
        int[] v = lower.substring(hrp.length() + 1).chars().map(BECH32::indexOf).toArray();
        require(Arrays.stream(v).allMatch(x -> x >= 0), "letter");
        require(polymod(hrp, v) == BECH32M, "checksum");
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int bits = 0;
        int n = 0;
        for (int i = 0; i < v.length - 6; i++) {
            bits = (bits << 5 | v[i]) & 0xFFF;
            n += 5;
            if (n >= 8) {
                n -= 8;
                out.write(bits >>> n);
            }
        }
        require(n < 5 && (bits & (1 << n) - 1) == 0, "padding");
        return out.toByteArray();
    }

    private static int[] regroup(byte[] data) {
        int[] out = new int[(data.length * 8 + 4) / 5];
        for (int bit = 0; bit < data.length * 8; bit++) {
            out[bit / 5] |= (data[bit / 8] >>> 7 - bit % 8 & 1) << 4 - bit % 5;
        }
        return out;
    }

    private static int polymod(String hrp, int[] data) {
        int[] g = {0x3b6a57b2, 0x26508e6d, 0x1ea119fa, 0x3d4233dd, 0x2a1462b3};
        int chk = 1;
        int[] all = Stream.of(hrp.chars().map(c -> c >>> 5), IntStream.of(0), hrp.chars().map(c -> c & 31), Arrays.stream(data))
                .flatMapToInt(s -> s).toArray();
        for (int v : all) {
            int top = chk >>> 25;
            chk = (chk & 0x1ffffff) << 5 ^ v;
            for (int i = 0; i < 5; i++) {
                chk ^= (top >>> i & 1) != 0 ? g[i] : 0;
            }
        }
        return chk;
    }

    static byte[] hkdf(byte[] key, byte[] salt, byte[] info, int length) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(salt, "HmacSHA256"));
            mac.init(new SecretKeySpec(mac.doFinal(key), "HmacSHA256"));
            byte[] out = {};
            byte[] t = {};
            for (int i = 1; out.length < length; i++) {
                t = mac.doFinal(bytes(t, info, (byte) i));
                out = bytes(out, t);
            }
            return Arrays.copyOf(out, length);
        } catch (GeneralSecurityException e) {
            throw new AssertionError(e);
        }
    }

    /** Both directions; null if the text or what belongs to it was changed. */
    static byte[] xchacha20poly1305(boolean seal, byte[] key, byte[] nonce, byte[] aad, byte[] x) {
        try {
            Cipher c = Cipher.getInstance("ChaCha20-Poly1305");
            c.init(seal ? Cipher.ENCRYPT_MODE : Cipher.DECRYPT_MODE, new SecretKeySpec(hchacha20(key, nonce), "ChaCha20"),
                    new IvParameterSpec(bytes(0, Arrays.copyOfRange(nonce, 16, 24))));
            c.updateAAD(aad);
            return c.doFinal(x);
        } catch (javax.crypto.AEADBadTagException e) {
            return null;
        } catch (GeneralSecurityException e) {
            throw new AssertionError(e);
        }
    }

    /**
     * The JDK knows no XChaCha20. The key it derives is a block of ChaCha20 before the start is added to it (section 2.2 of
     * draft-irtf-cfrg-xchacha), so the start is taken off again.
     */
    private static byte[] hchacha20(byte[] key, byte[] nonce) throws GeneralSecurityException {
        ByteBuffer n = ByteBuffer.wrap(nonce).order(ByteOrder.LITTLE_ENDIAN);
        Cipher c = Cipher.getInstance("ChaCha20");
        c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "ChaCha20"),
                new ChaCha20ParameterSpec(Arrays.copyOfRange(nonce, 4, 16), n.getInt(0)));
        ByteBuffer block = ByteBuffer.wrap(c.doFinal(new byte[64])).order(ByteOrder.LITTLE_ENDIAN);
        ByteBuffer sigma = ByteBuffer.wrap("expand 32-byte k".getBytes(StandardCharsets.US_ASCII)).order(ByteOrder.LITTLE_ENDIAN);
        ByteBuffer out = ByteBuffer.allocate(32).order(ByteOrder.LITTLE_ENDIAN);
        for (int i = 0; i < 16; i += 4) {
            out.putInt(i, block.getInt(i) - sigma.getInt(i));
            out.putInt(16 + i, block.getInt(48 + i) - n.getInt(i));
        }
        return out.array();
    }

    static byte[] seal(byte[] recoveryKey, String account, int generation, Key identity, byte[] salt, byte[] nonce) {
        return bytes((byte) 1, salt, nonce, xchacha20poly1305(true, blobKey(recoveryKey, salt), nonce,
                bytes((byte) 1, account, generation, identity.pub), identity.seed));
    }

    /** The identity in a backup; null if it is not the one of this key, account, generation and public key. */
    static Key open(byte[] recoveryKey, String account, int generation, byte[] identity, byte[] blob) {
        if (blob.length != BLOB || blob[0] != 1) {
            return null;
        }
        byte[] seed = xchacha20poly1305(false, blobKey(recoveryKey, Arrays.copyOfRange(blob, 1, 17)), Arrays.copyOfRange(blob, 17, 41),
                bytes((byte) 1, account, generation, identity), Arrays.copyOfRange(blob, 41, BLOB));
        Key k = seed == null ? null : new Key(seed);
        return k != null && Arrays.equals(k.pub, identity) ? k : null;
    }

    private static byte[] blobKey(byte[] recoveryKey, byte[] salt) {
        return hkdf(recoveryKey, salt, (LABEL + "Recovery").getBytes(StandardCharsets.US_ASCII), 32);
    }

    static byte[] recovery(String account, int generation, byte[] blob, byte[] challenge) {
        return bytes(account, generation, sha256(blob), challenge);
    }

    // ------------------------------------------------------------------ the safety number

    static String safetyNumber(String account, byte[] identity, String other, byte[] otherIdentity) {
        String a = fingerprint(hex(account), identity);
        String b = fingerprint(hex(other), otherIdentity);
        return a.compareTo(b) < 0 ? a + b : b + a;
    }

    /** The numeric fingerprint of Signal, version 0 with 5200 rounds. */
    static String fingerprint(byte[] id, byte[] identity) {
        byte[] h = bytes((short) 0, identity, id);
        for (int i = 0; i < 5200; i++) {
            h = digest("SHA-512", h, identity);
        }
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < 30; i += 5) {
            b.append(String.format("%05d", new BigInteger(1, Arrays.copyOfRange(h, i, i + 5)).mod(HUNDRED_THOUSAND).intValue()));
        }
        return b.toString();
    }
}
