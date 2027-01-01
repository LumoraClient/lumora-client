package dev.lumora.core.account;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.HexFormat;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The account files shared with the launcher, with made-up sessions. */
class AccountStoreTest {
    static final String ALEX = "11111111111141118111111111111111";
    static final String TOBY = "22222222222242228222222222222222";
    static final boolean WINDOWS = System.getProperty("os.name").startsWith("Windows");
    @TempDir
    Path auth;

    private AccountStore store() {
        return new AccountStore(auth, WINDOWS);
    }

    static StoredSession session(String name, String uuid) {
        return new StoredSession(name, uuid, "1", "access-" + name, System.currentTimeMillis() / 1000 + 3600, "refresh-" + name);
    }

    private static List<String> names(AccountStore s) throws IOException {
        return s.list().stream().map(AccountStore.Account::name).toList();
    }

    @Test
    void savesListsLoadsAndRemoves() throws Exception {
        AccountStore s = store();
        assertEquals(List.of(), names(s));
        s.save(session("Alex", ALEX));
        s.save(session("Toby", TOBY));
        assertEquals(List.of("Alex", "Toby"), names(s));
        assertEquals(session("Alex", ALEX).accessToken(), store().load(ALEX).accessToken());
        assertEquals("refresh-Alex", store().load(ALEX).refreshToken());
        s.save(session("Alex2", ALEX));
        assertEquals(List.of("Alex2", "Toby"), names(s), "a new name, no second entry");
        s.remove(ALEX);
        assertEquals(List.of("Toby"), names(s));
        assertNull(s.load(ALEX));
        assertFalse(Files.exists(auth.resolve("accounts").resolve(ALEX + ".bin")));
    }

    @Test
    void theAccountTheLauncherStartsNextStays() throws IOException {
        // as the launcher writes it, with dashes
        Files.writeString(auth.resolve("accounts.json"), """
                {"active":"11111111-1111-4111-8111-111111111111","accounts":[
                {"uuid":"11111111-1111-4111-8111-111111111111","username":"Alex","added":5,"lastUsed":6}]}""");
        AccountStore s = store();
        s.save(session("Toby", TOBY));
        s.save(session("Alex", ALEX));
        String json = Files.readString(auth.resolve("accounts.json"));
        assertTrue(json.contains("\"active\":\"11111111-1111-4111-8111-111111111111\""), json);
        assertEquals(5, s.list().get(0).added());
        assertEquals(List.of("Alex", "Toby"), names(s));
        s.remove(ALEX);
        assertTrue(Files.readString(auth.resolve("accounts.json")).contains("\"active\":\"" + TOBY + "\""), "another one when it is removed");
    }

    @Test
    void tokensAreNotReadableInTheFiles() throws IOException {
        store().save(session("Alex", ALEX));
        assertFalse(Files.readString(auth.resolve("accounts.json")).contains("access-"));
        assertFalse(session("Alex", ALEX).toString().contains("access-"));
        if (WINDOWS) {
            String raw = new String(Files.readAllBytes(auth.resolve("accounts").resolve(ALEX + ".bin")), StandardCharsets.ISO_8859_1);
            assertTrue(raw.startsWith("LMD1"));
            assertFalse(raw.contains("access-"));
        }
    }

    @Test
    void damagedFilesAreNeverWrittenOver() throws Exception {
        AccountStore s = store();
        s.save(session("Alex", ALEX));
        Path bin = auth.resolve("accounts").resolve(ALEX + ".bin");
        byte[] good = Files.readAllBytes(bin);
        good[good.length - 1] ^= 1;
        Files.write(bin, WINDOWS ? good : new byte[]{1, 2, 3});
        assertNull(s.load(ALEX));
        Files.writeString(auth.resolve("accounts.json"), "{broken");
        assertThrows(IOException.class, s::list);
        assertThrows(IOException.class, () -> s.save(session("Toby", TOBY)));
        assertThrows(IOException.class, () -> s.remove(ALEX));
        assertEquals("{broken", Files.readString(auth.resolve("accounts.json")));
        assertTrue(Files.exists(bin));
    }

    @Test
    void aUuidNeverLeavesTheFolder() throws Exception {
        assertNull(store().load("../../secret"));
        assertThrows(IOException.class, () -> store().remove("..\\accounts"));
    }

    /** The same bytes as in the test of the launcher ({@code secret.rs}): key 00 to 1f, nonce 40 to 57. */
    private static final String FROM_THE_LAUNCHER = "4c4d4b31404142434445464748494a4b4c4d4e4f5051525354555657af1b7003b5921777e291a5848ddd"
            + "09f7ea9881e6662c3afe480bdf74383512a127c8335f64a3b524ce83c5743bebebc0aa5a4cd95eb485ad87cd39d66e00671ae3242e6a68eaeb6e168ce470b0";

    private static byte[] testKey() {
        byte[] key = new byte[32];
        for (int i = 0; i < key.length; i++) {
            key[i] = (byte) i;
        }
        return key;
    }

    @Test
    void subkeyOfTheDraft() {
        // draft-irtf-cfrg-xchacha-03, 2.2.1
        byte[] nonce = HexFormat.of().parseHex("000000090000004a0000000031415927");
        assertEquals("82413b4227b27bfed30e42508a877d73a0f9e4d58a74a853c12ec41326d3ecdc",
                HexFormat.of().formatHex(Sealed.subkey(testKey(), nonce)));
    }

    @Test
    void readsWhatTheLauncherEncryptedWithTheKeyring() throws Exception {
        Path bin = Files.createDirectories(auth.resolve("accounts")).resolve(ALEX + ".bin");
        byte[] data = HexFormat.of().parseHex(FROM_THE_LAUNCHER);
        Files.write(bin, data);
        assertEquals("Alex", new AccountStore(auth, false, AccountStoreTest::testKey).load(ALEX).name());
        assertNull(new AccountStore(auth, false, () -> new byte[32]).load(ALEX), "another key");
        AccountStore locked = new AccountStore(auth, false, () -> {
            throw new IOException("locked");
        });
        assertThrows(LoginException.class, () -> locked.load(ALEX));
        assertThrows(IOException.class, () -> locked.save(session("Toby", TOBY)));
        assertFalse(Files.exists(auth.resolve("accounts").resolve(TOBY + ".bin")), "never unencrypted beside encrypted ones");
        data[data.length - 1] ^= 1;
        Files.write(bin, data);
        assertNull(new AccountStore(auth, false, AccountStoreTest::testKey).load(ALEX), "changed");
    }

    @Test
    @DisabledOnOs(OS.WINDOWS)
    void writesEncryptedWhereTheLauncherDoes() throws Exception {
        AccountStore s = new AccountStore(auth, false, AccountStoreTest::testKey);
        Path dir = Files.createDirectories(auth.resolve("accounts"));
        s.save(session("Toby", TOBY));
        assertTrue(Files.readString(dir.resolve(TOBY + ".bin")).startsWith("LMP1"), "a system without a keyring");
        Files.write(dir.resolve(ALEX + ".bin"), HexFormat.of().parseHex(FROM_THE_LAUNCHER));
        s.save(session("Toby", TOBY));
        String raw = Files.readString(dir.resolve(TOBY + ".bin"), StandardCharsets.ISO_8859_1);
        assertTrue(raw.startsWith("LMK1") && !raw.contains("access-"));
        assertEquals("access-Toby", s.load(TOBY).accessToken());
        assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(dir.resolve(TOBY + ".bin"))));
    }

    /** What the launcher's test {@code real_keyring_for_the_game} has left, with its key in a real keyring (linux.yml). */
    @Test
    @EnabledIfEnvironmentVariable(named = "LUMORA_TEST_KEYRING", matches = ".+")
    void readsAndWritesWithTheRealKeyring() throws Exception {
        assertTrue(Keyring.usable());
        AccountStore s = new AccountStore(Path.of(System.getenv("LUMORA_TEST_KEYRING")), false);
        assertEquals("access-Alex", s.load(ALEX).accessToken());
        s.save(session("Toby", TOBY));
        assertEquals("access-Toby", s.load(TOBY).accessToken());
        assertThrows(IOException.class, () -> Keyring.key("dev.lumora.nothing"));
    }

    @Test
    @EnabledOnOs(OS.WINDOWS)
    void windowsEncryptsForThisPurposeOnly() throws IOException {
        byte[] salt = "a".getBytes(StandardCharsets.UTF_8);
        byte[] data = Dpapi.protect("text".getBytes(StandardCharsets.UTF_8), salt, "test");
        assertArrayEquals("text".getBytes(StandardCharsets.UTF_8), Dpapi.unprotect(data, salt));
        assertThrows(IOException.class, () -> Dpapi.unprotect(data, "b".getBytes(StandardCharsets.UTF_8)));
    }
}
