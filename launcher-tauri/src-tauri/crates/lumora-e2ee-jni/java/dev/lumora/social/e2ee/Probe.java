package dev.lumora.social.e2ee;

import java.io.ByteArrayOutputStream;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyFactory;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;
import java.util.Arrays;
import java.util.HexFormat;

/**
 * Loads the finished library and uses every function once (e2ee.yml). Arguments: the library, the folder written by the
 * example {@code probe}. With a third argument only the refusal without keys is checked.
 */
public final class Probe {
    private Probe() {
    }

    public static void main(String[] args) throws Exception {
        // like in the game: the classes come from a class loader that the thread knows nothing about
        URL classes = Probe.class.getProtectionDomain().getCodeSource().getLocation();
        try (var loader = new URLClassLoader(new URL[] {classes}, ClassLoader.getPlatformClassLoader())) {
            loader.loadClass(Probe.class.getName()).getMethod("run", String[].class).invoke(null, (Object) args);
        }
    }

    public static void run(String[] args) throws Exception {
        System.load(Path.of(args[0]).toAbsolutePath().toString());
        check(Native.abi() == Native.ABI, "abi");
        check(Native.selfTest(), "self test");
        files();
        Path dir = Path.of(args[1]).toAbsolutePath();
        refused("invalid", () -> Native.open("relative"));
        refused("unavailable", () -> Native.account(42));
        if (args.length > 2) {
            refused("unavailable", () -> Native.open(dir.toString()));
            System.out.println("OK: no keys, no database");
            return;
        }

        long handle = Native.open(dir.toString());
        // the keys can be read only once
        refused("unavailable", () -> Native.open(dir.toString()));
        byte[] own = Native.account(handle);
        check(Arrays.equals(own, filled(0x11, 16)), "account");
        byte[] device = Native.deviceId(handle);
        check(device.length == 16, "device ID");

        byte[] challenge = filled(0x55, 32);
        byte[] signature = Native.signHello(handle, challenge);
        byte[] der = concat(HexFormat.of().parseHex("302a300506032b6570032100"), Files.readAllBytes(dir.resolve("device.key")));
        Signature verifier = Signature.getInstance("Ed25519");
        verifier.initVerify(KeyFactory.getInstance("Ed25519").generatePublic(new X509EncodedKeySpec(der)));
        verifier.update(concat(vector("Lumora 1.0 DeviceHello".getBytes()), vector(concat(own, device, challenge))));
        check(verifier.verify(signature), "signature");
        refused("invalid", () -> Native.signHello(handle, new byte[31]));
        refused("invalid", () -> Native.signHello(handle, null));

        int before = Native.packageCount(handle);
        ByteBuffer packages = ByteBuffer.wrap(Native.keyPackages(handle, 3));
        for (int i = 0; i < 3; i++) {
            int length = packages.getInt();
            check(length > 100 && length <= 4096, "length of a package");
            packages.position(packages.position() + length);
        }
        check(!packages.hasRemaining() && Native.packageCount(handle) == before + 3, "packages");
        refused("invalid", () -> Native.keyPackages(handle, 51));
        refused("invalid", () -> Native.keyPackages(handle, -1));
        check(Arrays.equals(Native.lastResort(handle), Native.lastResort(handle)), "emergency package");

        byte[] friend = filled(0x22, 16);
        check(Native.trustState(handle, friend).length == 0, "unknown player");
        refused("not_trusted", () -> Native.safetyNumber(handle, friend));
        check(trust(handle, dir, own, "own") == Native.FIRST, "own identity");
        check(trust(handle, dir, friend, "friend") == Native.FIRST, "first time");
        check(trust(handle, dir, friend, "friend") == Native.SAME, "second time");
        refused("not_trusted", () -> Native.trustVerified(handle, friend, true));
        check(Native.safetyNumber(handle, friend).matches("\\d{60}"), "safety number");
        Native.trustVerified(handle, friend, true);
        state(handle, friend, Native.VERIFIED);
        check(trust(handle, dir, friend, "changed") == Native.CHANGED_VERIFIED, "changed");
        state(handle, friend, Native.UNACCEPTED | Native.WAS_VERIFIED);
        refused("not_trusted", () -> Native.trustVerified(handle, friend, true));
        check(trust(handle, dir, friend, "friend") == Native.BACK, "back");
        state(handle, friend, Native.UNACCEPTED | Native.WAS_VERIFIED);
        refused("not_trusted", () -> Native.trustKeep(handle, own));
        Native.trustKeep(handle, friend);
        state(handle, friend, Native.VERIFIED);
        refused("invalid", () -> Native.trustKeep(handle, friend));
        check(trust(handle, dir, friend, "changed") == Native.ROLLBACK, "refused");
        check(trust(handle, dir, friend, "friend") == Native.SAME, "kept");
        refused("not_trusted", () -> Native.trustAccept(handle, own));
        Native.trustAccept(handle, friend);
        state(handle, friend, Native.VERIFIED);
        refused("invalid", () -> trust(handle, dir, own, "friend"));
        refused("invalid", () -> Native.trustCheck(handle, friend, new byte[100_000], new byte[64], new byte[0]));

        Native.close(handle);
        Native.close(handle);
        refused("unavailable", () -> Native.packageCount(handle));
        System.out.println("OK: " + System.getProperty("os.name") + " " + System.getProperty("os.arch") + ", Java " + Runtime.version());
    }

    private static void files() throws Exception {
        byte[] data = filled(0x33, 5000);
        ByteBuffer sealed = ByteBuffer.wrap(Native.sealFile("Liste.txt".getBytes("UTF-8"), data));
        byte[] about = new byte[sealed.getInt()];
        sealed.get(about);
        byte[] file = new byte[sealed.remaining()];
        sealed.get(file);
        // the server gives the ID, here it is only zeros
        check(new String(about, "UTF-8").contains("\"Liste.txt\"") && file.length > data.length, "sealed file");
        check(Arrays.equals(Native.openFile(about, file, false), data), "file");
        refused("invalid", () -> Native.openFile(about, file, true));
        file[9] ^= 1;
        refused("invalid", () -> Native.openFile(about, file, false));
        refused("invalid", () -> Native.sealFile(new byte[0], new byte[0]));
        refused("corrupt", () -> Native.sealFile("x.png".getBytes("UTF-8"), HexFormat.of().parseHex("89504e470d0a1a0a00")));
    }

    private static int trust(long handle, Path dir, byte[] uuid, String name) throws Exception {
        return Native.trustCheck(handle, uuid, Files.readAllBytes(dir.resolve(name + ".list")),
                Files.readAllBytes(dir.resolve(name + ".sig")), new byte[0]);
    }

    private static void state(long handle, byte[] uuid, int bits) throws E2eeException {
        check(Arrays.equals(Native.trustState(handle, uuid), new byte[] {1, (byte) bits}), "state " + bits);
    }

    private interface Call {
        void run() throws Exception;
    }

    private static void refused(String code, Call call) throws Exception {
        try {
            call.run();
        } catch (E2eeException e) {
            check(e.code.equals(code), "expected " + code + ", got " + e.code);
            return;
        }
        throw new AssertionError("not refused: " + code);
    }

    private static void check(boolean ok, String what) {
        if (!ok) {
            throw new AssertionError(what);
        }
    }

    private static byte[] filled(int value, int length) {
        byte[] out = new byte[length];
        Arrays.fill(out, (byte) value);
        return out;
    }

    /** RFC 9420, section 2.1.2 */
    private static byte[] vector(byte[] bytes) {
        byte[] head = bytes.length < 64 ? new byte[] {(byte) bytes.length}
                : new byte[] {(byte) (0x40 | bytes.length >> 8), (byte) bytes.length};
        return concat(head, bytes);
    }

    private static byte[] concat(byte[]... parts) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] part : parts) {
            out.writeBytes(part);
        }
        return out.toByteArray();
    }
}
