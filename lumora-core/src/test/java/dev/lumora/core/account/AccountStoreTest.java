package dev.lumora.core.account;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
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
    void savesListsLoadsAndRemoves() throws IOException {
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
    void damagedFilesAreNeverWrittenOver() throws IOException {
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
    void aUuidNeverLeavesTheFolder() {
        assertNull(store().load("../../secret"));
        assertThrows(IOException.class, () -> store().remove("..\\accounts"));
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
