package dev.lumora.social.server;

import org.bouncycastle.crypto.params.X25519PrivateKeyParameters;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;

/** An MLS KeyPackage (RFC 9420, sections 7.2 and 10) as far as Lumora uses it, written and read without an MLS library. */
final class MlsPackage {
    static final int LARGEST = 4096;
    /** MLS_128_DHKEMX25519_AES128GCM_SHA256_Ed25519. */
    static final int SUITE = 1;
    static final int LAST_RESORT = 0x000A;
    /** In seconds: valid from a day before, for clocks that are wrong, and never longer than this. */
    static final long BEFORE = 86_400;
    static final long LIFETIME = 30 * 86_400;
    static final long LONGEST = 31 * 86_400;
    private static final int BASIC = 1;
    private static final byte KEY_PACKAGE = 1;

    final byte[] initKey;
    final byte[] encryptionKey;
    final byte[] signatureKey;
    final byte[] credential;
    /** In seconds. */
    final long notBefore;
    final long notAfter;
    final boolean lastResort;

    private MlsPackage(byte[] initKey, byte[] encryptionKey, byte[] signatureKey, byte[] credential, long notBefore, long notAfter,
            boolean lastResort) {
        this.initKey = initKey;
        this.encryptionKey = encryptionKey;
        this.signatureKey = signatureKey;
        this.credential = credential;
        this.notBefore = notBefore;
        this.notAfter = notAfter;
        this.lastResort = lastResort;
    }

    static byte[] credential(String account, String device) {
        return E2ee.bytes((byte) 1, account, device);
    }

    /** A new one of this device, from yesterday on for 31 whole days: the exact time would tell when the player was there. */
    static byte[] create(String account, E2ee.Key device, boolean lastResort) {
        long today = Math.floorDiv(System.currentTimeMillis() / 1000, 86_400L) * 86_400;
        return create(device, credential(account, E2ee.deviceId(device.pub)), today - BEFORE, today + LIFETIME, lastResort);
    }

    static byte[] create(E2ee.Key device, byte[] credential, long notBefore, long notAfter, boolean lastResort) {
        byte[] extension = lastResort ? E2ee.bytes((short) LAST_RESORT) : new byte[0];
        byte[] leaf = E2ee.bytes(E2ee.vl(x25519()), E2ee.vl(device.pub), (short) BASIC, E2ee.vl(credential),
                E2ee.vl(E2ee.bytes((short) 1)), E2ee.vl(E2ee.bytes((short) SUITE)), E2ee.vl(extension), E2ee.vl(new byte[0]),
                E2ee.vl(E2ee.bytes((short) BASIC)), KEY_PACKAGE, notBefore, notAfter, E2ee.vl(new byte[0]));
        byte[] signedLeaf = E2ee.bytes(leaf, E2ee.vl(device.raw(E2ee.named("MLS 1.0 LeafNodeTBS", leaf))));
        byte[] all = E2ee.bytes((short) 1, (short) SUITE, E2ee.vl(x25519()), signedLeaf,
                E2ee.vl(lastResort ? E2ee.bytes((short) LAST_RESORT, (byte) 0) : new byte[0]));
        return E2ee.bytes(all, E2ee.vl(device.raw(E2ee.named("MLS 1.0 KeyPackageTBS", all))));
    }

    private static byte[] x25519() {
        return new X25519PrivateKeyParameters(E2ee.random(32), 0).generatePublicKey().getEncoded();
    }

    /** Reads one and checks both signatures; an IllegalArgumentException if anything is not as it has to be. */
    static MlsPackage read(byte[] bytes) {
        ByteBuffer in = ByteBuffer.wrap(bytes);
        try {
            E2ee.require(bytes.length <= LARGEST, "size");
            E2ee.require(in.getShort() == 1, "version");
            E2ee.require(in.getShort() == SUITE, "suite");
            byte[] initKey = opaque(in);
            int leafStart = in.position();
            byte[] encryptionKey = opaque(in);
            byte[] signatureKey = opaque(in);
            E2ee.require(in.getShort() == BASIC, "credential");
            byte[] credential = opaque(in);
            List<Integer> versions = shorts(opaque(in));
            List<Integer> suites = shorts(opaque(in));
            shorts(opaque(in)); // extensions
            shorts(opaque(in)); // proposals
            List<Integer> credentials = shorts(opaque(in));
            E2ee.require(versions.contains(1) && suites.contains(SUITE) && credentials.contains(BASIC), "capabilities");
            E2ee.require(in.get() == KEY_PACKAGE, "source");
            long notBefore = in.getLong();
            long notAfter = in.getLong();
            opaque(in);
            byte[] leaf = Arrays.copyOfRange(bytes, leafStart, in.position());
            E2ee.require(E2ee.verifyRaw(signatureKey, E2ee.named("MLS 1.0 LeafNodeTBS", leaf), opaque(in)), "signature of the leaf");
            boolean lastResort = false;
            for (ByteBuffer e = ByteBuffer.wrap(opaque(in)); e.hasRemaining(); ) {
                lastResort |= e.getShort() == LAST_RESORT;
                opaque(e);
            }
            byte[] all = Arrays.copyOf(bytes, in.position());
            E2ee.require(E2ee.verifyRaw(signatureKey, E2ee.named("MLS 1.0 KeyPackageTBS", all), opaque(in)), "signature");
            E2ee.require(!in.hasRemaining(), "end");
            E2ee.require(initKey.length == 32 && encryptionKey.length == 32 && !Arrays.equals(initKey, encryptionKey), "keys");
            return new MlsPackage(initKey, encryptionKey, signatureKey, credential, notBefore, notAfter, lastResort);
        } catch (java.nio.BufferUnderflowException | IndexOutOfBoundsException e) {
            throw new IllegalArgumentException("cut off", e);
        }
    }

    /**
     * The device of a list this belongs to, or null: what everybody has to check who is given one by the server.
     *
     * @param blocked ids of devices the server has blocked already
     */
    E2ee.Device owner(E2ee.DeviceList list, Collection<String> blocked, long now) {
        if (now / 1000 < notBefore || now / 1000 > notAfter || notBefore < 0 || notAfter - notBefore > LONGEST) {
            return null;
        }
        for (E2ee.Device d : list.devices()) {
            if (Arrays.equals(d.key(), signatureKey) && Arrays.equals(credential, credential(list.account(), d.id()))) {
                return blocked.contains(d.id()) ? null : d;
            }
        }
        return null;
    }

    private static List<Integer> shorts(byte[] b) {
        E2ee.require(b.length % 2 == 0, "list");
        List<Integer> l = new ArrayList<>();
        for (ByteBuffer in = ByteBuffer.wrap(b); in.hasRemaining(); ) {
            l.add(in.getShort() & 0xFFFF);
        }
        return l;
    }

    /** With a length as in RFC 9420 section 2.1.2, which has to be the shortest one. */
    private static byte[] opaque(ByteBuffer in) {
        int first = in.get(in.position()) & 0xFF;
        int length = switch (first >>> 6) {
            case 0 -> in.get();
            case 1 -> in.getShort() & 0x3FFF;
            case 2 -> in.getInt() & 0x3FFFFFFF;
            default -> throw new IllegalArgumentException("invalid length");
        };
        E2ee.require(first < 64 || length >= (first < 128 ? 64 : 1 << 14), "length");
        E2ee.require(length <= in.remaining(), "length");
        byte[] b = new byte[length];
        in.get(b);
        return b;
    }
}
