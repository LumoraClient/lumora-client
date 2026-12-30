package dev.lumora.social.server;

import org.bouncycastle.mls.codec.KeyPackage;
import org.bouncycastle.mls.codec.MLSInputStream;
import org.bouncycastle.mls.codec.MLSMessage;
import org.bouncycastle.mls.codec.MLSOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * KeyPackages of the Rust library read here and by BouncyCastle, and the ones of both given to the Rust library. Runs between
 * the two halves of its example {@code exchange} (e2ee.yml), with their folder in {@code -Dlumora.exchange=...}.
 */
@EnabledIfSystemProperty(named = "lumora.exchange", matches = ".+")
class E2eeExchangeTest {
    /** As in exchange.rs. */
    private static final String ACCOUNT = "11".repeat(16);
    private static final long DAY = 86_400;

    private final Path dir = Path.of(System.getProperty("lumora.exchange", "."));

    private static E2ee.DeviceList list(E2ee.Device d) {
        return new E2ee.DeviceList(ACCOUNT, 1, E2ee.Key.create().pub, 1, 1, List.of(d));
    }

    private static E2ee.Device device(byte[] key) {
        return E2ee.Device.of("07".repeat(16), E2ee.GAME, key, 1);
    }

    @Test
    void javaReadsTheOnesOfRust() throws Exception {
        byte[] key = Files.readAllBytes(dir.resolve("rust.key"));
        E2ee.Device d = device(key);
        for (String name : List.of("0", "1", "2", "3", "4", "last")) {
            byte[] b = Files.readAllBytes(dir.resolve("rust-" + name + ".package"));
            MlsPackage p = MlsPackage.read(b);
            assertEquals(d, p.owner(list(d), List.of(), System.currentTimeMillis()), name);
            assertNull(p.owner(list(d), List.of(d.id()), System.currentTimeMillis()), "blocked");
            assertEquals(name.equals("last"), p.lastResort);
            assertEquals(0, p.notBefore % DAY + p.notAfter % DAY, "whole days only: it must not tell when the player was there");
            if (!p.lastResort) { // BouncyCastle 1.87 does not know the extension
                E2eeBouncyCastleTest.check(b, ACCOUNT, key);
            }
            for (int i = 0; i < b.length; i += 7) {
                byte[] changed = b.clone();
                changed[i] ^= 1;
                assertThrows(IllegalArgumentException.class, () -> MlsPackage.read(changed), name + ", a byte changed");
            }
        }
    }

    @Test
    void rustGetsTheOnesOfJava() throws Exception {
        E2ee.Key k = E2ee.Key.create();
        E2ee.Device d = device(k.pub);
        Files.write(dir.resolve("java.key"), k.pub);
        for (int i = 0; i < 3; i++) {
            write("java-" + i, MlsPackage.create(ACCOUNT, k, false));
            write("java-bouncycastle-" + i, E2eeBouncyCastleTest.create(ACCOUNT, k));
        }
        write("java-last", MlsPackage.create(ACCOUNT, k, true));

        byte[] good = E2eeBouncyCastleTest.create(ACCOUNT, k);
        long now = System.currentTimeMillis() / 1000;
        byte[] own = MlsPackage.credential(ACCOUNT, d.id());
        for (int i = 0; i < good.length; i += 11) {
            byte[] changed = good.clone();
            changed[i] ^= 1;
            write("bad-byte-" + i, changed);
        }
        write("bad-cut", Arrays.copyOf(good, good.length - 1));
        write("bad-longer", Arrays.copyOf(good, good.length + 1));
        write("bad-message", MLSOutputStream.encode(MLSMessage.keyPackage((KeyPackage) MLSInputStream.decode(good, KeyPackage.class))));
        write("bad-other-key", MlsPackage.create(ACCOUNT, E2ee.Key.create(), false));
        write("bad-other-account", MlsPackage.create("22".repeat(16), k, false));
        write("bad-other-device", MlsPackage.create(k, MlsPackage.credential(ACCOUNT, "33".repeat(16)), now - DAY, now + DAY, false));
        write("bad-no-credential", MlsPackage.create(k, new byte[0], now - DAY, now + DAY, false));
        write("bad-expired", MlsPackage.create(k, own, now - 3 * DAY, now - DAY, false));
        byte[] tooLong = MlsPackage.create(k, own, now - DAY, now + 40 * DAY, false);
        write("bad-too-long", tooLong);
        write("bad-too-early", MlsPackage.create(k, own, now + 2 * DAY, now + 3 * DAY, false));
        // Java decides the same
        assertNull(MlsPackage.read(tooLong).owner(list(d), List.of(), now * 1000));
        assertNotNull(MlsPackage.read(good).owner(list(d), List.of(), now * 1000));
    }

    private void write(String name, byte[] bytes) throws IOException {
        Files.write(dir.resolve(name + ".package"), bytes);
    }
}
