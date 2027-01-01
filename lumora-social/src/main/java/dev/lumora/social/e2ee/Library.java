package dev.lumora.social.e2ee;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.UnaryOperator;

/**
 * Loads the native library the launcher put beside the game, once per process: the keys come through the standard input,
 * and Windows and Java hold on to a loaded file. Only a file in the folder of the launcher with the announced hash is
 * loaded. Between checking and loading other programs of the same user could still change it; nothing here prevents that.
 * Without the library everything else works and nothing takes its place.
 */
public final class Library {
    /** Why there are no keys in this game. */
    public enum Reason {
        /** Not on this operating system. */
        SYSTEM,
        /** The launcher gave none: too old, or nothing was set up. */
        LAUNCHER,
        /** The file is not where it may be. */
        PATH,
        /** There is no file, or the launcher named none. */
        MISSING,
        /** Not the file the launcher checked. */
        HASH,
        /** The operating system or Java does not load it. */
        BLOCKED,
        /** Made for another Lumora build. */
        VERSION,
        SELF_TEST,
        /** The launcher did not hand over the keys. */
        KEYS,
        /** Another game with this account has them. */
        LOCKED,
        /** Written by a newer Lumora build. */
        NEWER,
        DAMAGED,
        /** They belong to another account than the one that is playing. */
        ACCOUNT,
        FAILED
    }

    /** There are no keys in this game. */
    public static final class Unavailable extends Exception {
        private static final long serialVersionUID = 1L;

        public final Reason reason;

        public Unavailable(Reason reason) {
            super(reason.name(), null, false, false);
            this.reason = reason;
        }
    }

    private static final AtomicBoolean TRIED = new AtomicBoolean();
    private static final long SIZE_MAX = 64L << 20;

    private Library() {
    }

    /** Loads, checks and opens. Slow; the second call in a process always fails. */
    public static DeviceStore open() throws Unavailable {
        if (!TRIED.compareAndSet(false, true)) {
            throw new Unavailable(Reason.FAILED);
        }
        Path file = file(System::getProperty);
        try {
            System.load(file.toString());
        } catch (LinkageError | SecurityException e) {
            throw new Unavailable(Reason.BLOCKED);
        }
        try {
            if (Native.abi() != Native.ABI) {
                throw new Unavailable(Reason.VERSION);
            }
            if (!Native.selfTest()) {
                throw new Unavailable(Reason.SELF_TEST);
            }
            return new NativeStore(Native.open(System.getProperty("lumora.e2ee.dir")));
        } catch (E2eeException e) {
            throw new Unavailable(reason(e));
        } catch (LinkageError e) { // a function is missing
            throw new Unavailable(Reason.VERSION);
        } catch (RuntimeException e) {
            throw new Unavailable(Reason.FAILED);
        }
    }

    static Reason reason(E2eeException e) {
        return switch (e.code) {
            case "unavailable" -> Reason.KEYS;
            case "locked" -> Reason.LOCKED;
            case "newer" -> Reason.NEWER;
            case "corrupt" -> Reason.DAMAGED;
            default -> Reason.FAILED;
        };
    }

    /** The checked file that {@code property} (the system properties) names. */
    static Path file(UnaryOperator<String> property) throws Unavailable {
        String os = property.apply("os.name");
        String system = os == null ? "" : os.toLowerCase(Locale.ROOT);
        if (!system.startsWith("windows") && !system.startsWith("mac") && !system.startsWith("linux")) {
            throw new Unavailable(Reason.SYSTEM);
        }
        String name = property.apply("lumora.e2ee.library");
        String hash = property.apply("lumora.e2ee.sha256");
        String home = property.apply("lumora.dir");
        String dir = property.apply("lumora.e2ee.dir");
        if (blank(dir) || !"stdin".equals(property.apply("lumora.e2ee.keys"))) {
            throw new Unavailable(Reason.LAUNCHER);
        }
        if (blank(name) || blank(hash) || blank(home)) { // set up, but the launcher could not prepare the file
            throw new Unavailable(Reason.MISSING);
        }
        try {
            Path given = Path.of(name);
            if (!given.isAbsolute() || !given.equals(given.normalize())) {
                throw new Unavailable(Reason.PATH);
            }
            // links are followed on both sides: what counts is where the file really is
            Path file = given.toRealPath();
            if (!file.startsWith(Path.of(home).resolve("native").toRealPath()) || !Files.isRegularFile(file)
                    || Files.size(file) > SIZE_MAX) {
                throw new Unavailable(Reason.PATH);
            }
            if (!sha256(file).equals(hash.toLowerCase(Locale.ROOT))) {
                throw new Unavailable(Reason.HASH);
            }
            return file;
        } catch (NoSuchFileException e) {
            throw new Unavailable(Reason.MISSING);
        } catch (InvalidPathException e) {
            throw new Unavailable(Reason.PATH);
        } catch (IOException e) { // a virus scanner holds it, no rights
            throw new Unavailable(Reason.BLOCKED);
        }
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }

    private static String sha256(Path file) throws IOException {
        MessageDigest d;
        try {
            d = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e); // every Java has it
        }
        byte[] buffer = new byte[1 << 16];
        try (InputStream in = Files.newInputStream(file)) {
            for (int n; (n = in.read(buffer)) > 0; ) {
                d.update(buffer, 0, n);
            }
        }
        return HexFormat.of().formatHex(d.digest());
    }
}
