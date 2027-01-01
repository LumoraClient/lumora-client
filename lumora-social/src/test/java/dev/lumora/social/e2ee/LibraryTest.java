package dev.lumora.social.e2ee;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.lumora.social.Js;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Which file may be loaded, and what counts as an answer of the library or an identity of the server. */
class LibraryTest {
    /** SHA-256 of "abc". */
    private static final String ABC = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad";

    private static Map<String, String> properties(Path home) throws IOException {
        Path file = Files.createDirectories(home.resolve("native")).resolve("lumora-e2ee.dll");
        Files.writeString(file, "abc");
        Map<String, String> p = new HashMap<>();
        p.put("os.name", "Windows 11");
        p.put("lumora.dir", home.toAbsolutePath().toString());
        p.put("lumora.e2ee.library", file.toAbsolutePath().toString());
        p.put("lumora.e2ee.sha256", ABC);
        p.put("lumora.e2ee.dir", home.resolve("e2ee").toString());
        p.put("lumora.e2ee.keys", "stdin");
        return p;
    }

    private static void refused(Library.Reason why, Map<String, String> p, String key, String value) {
        Map<String, String> changed = new HashMap<>(p);
        changed.put(key, value);
        assertEquals(why, assertThrows(Library.Unavailable.class, () -> Library.file(changed::get), key + "=" + value).reason);
    }

    @Test
    void onlyTheFileOfTheLauncherIsLoaded(@TempDir Path dir) throws Exception {
        Path home = dir.resolve("lumora");
        Map<String, String> p = properties(home);
        assertEquals(home.resolve("native/lumora-e2ee.dll").toRealPath(), Library.file(p::get));
        p.put("os.name", "Mac OS X");
        assertNotNull(Library.file(p::get));
        p.put("os.name", "Linux");
        assertNotNull(Library.file(p::get));
        refused(Library.Reason.SYSTEM, p, "os.name", "FreeBSD");
        refused(Library.Reason.SYSTEM, p, "os.name", null);
        for (String key : List.of("lumora.e2ee.dir", "lumora.e2ee.keys")) {
            refused(Library.Reason.LAUNCHER, p, key, null);
            refused(Library.Reason.LAUNCHER, p, key, " ");
        }
        for (String key : List.of("lumora.dir", "lumora.e2ee.library", "lumora.e2ee.sha256")) {
            refused(Library.Reason.MISSING, p, key, null);
            refused(Library.Reason.MISSING, p, key, " ");
        }
        refused(Library.Reason.LAUNCHER, p, "lumora.e2ee.keys", "0123");
        refused(Library.Reason.HASH, p, "lumora.e2ee.sha256", "00" + ABC.substring(2));
        refused(Library.Reason.PATH, p, "lumora.e2ee.library", "native/lumora-e2ee.dll");
        refused(Library.Reason.PATH, p, "lumora.e2ee.library", home.toAbsolutePath() + "/native/../native/lumora-e2ee.dll");
        refused(Library.Reason.PATH, p, "lumora.e2ee.library", home.resolve("native").toAbsolutePath().toString());
        refused(Library.Reason.MISSING, p, "lumora.e2ee.library", home.resolve("native/other.dll").toAbsolutePath().toString());
        Path beside = Files.writeString(home.resolve("lumora-e2ee.dll"), "abc");
        refused(Library.Reason.PATH, p, "lumora.e2ee.library", beside.toAbsolutePath().toString());
        Path similar = Files.createDirectories(home.resolve("native2")).resolve("lumora-e2ee.dll");
        Files.writeString(similar, "abc");
        refused(Library.Reason.PATH, p, "lumora.e2ee.library", similar.toAbsolutePath().toString());
    }

    @Test
    void errorsHaveFixedCodes() {
        assertEquals("io", new E2eeException("a secret").code);
        assertEquals("io", new E2eeException(null).getMessage());
        assertEquals(Library.Reason.LOCKED, Library.reason(new E2eeException("locked")));
        assertEquals(Library.Reason.FAILED, Library.reason(new E2eeException("invalid")));
    }

    @Test
    void answersOfTheWrongFormAreErrors() throws Exception {
        List<byte[]> two = NativeStore.split(new byte[]{0, 0, 0, 1, 9, 0, 0, 0, 2, 8, 7}, 2);
        assertArrayEquals(new byte[]{8, 7}, two.get(1));
        assertEquals(List.of(), NativeStore.split(new byte[0], 2));
        for (byte[] bad : new byte[][]{{0, 0, 0}, {0, 0, 0, 0}, {0, 0, 0, 2, 1}, {-1, -1, -1, -1, 1}, {0, 0, 0, 1, 1, 0, 0, 0, 1, 1, 5}}) {
            assertThrows(E2eeException.class, () -> NativeStore.split(bad, 5));
        }
        assertThrows(E2eeException.class, () -> NativeStore.split(new byte[]{0, 0, 0, 1, 9, 0, 0, 0, 1, 8}, 1), "more than asked for");

        assertNull(NativeStore.known(new byte[0]));
        assertEquals(new DeviceStore.Known(true, false, false), NativeStore.known(new byte[]{1, 1}));
        assertEquals(new DeviceStore.Known(false, true, true), NativeStore.known(new byte[]{1, 6}));
        for (byte[] bad : new byte[][]{null, {1}, {2, 1}, {1, 8}, {1, 1, 0}}) {
            assertThrows(E2eeException.class, () -> NativeStore.known(bad));
        }
    }

    @Test
    void onlyAListedDeviceThatIsNotBlockedMaySignIn() {
        String mine = "0123456789abcdef".repeat(2);
        String other = "ab".repeat(16);
        byte[] list = FakeStore.list("me 1", other, mine);
        assertTrue(new IdentityData(list, new byte[64], new byte[0]).admits(mine));
        assertTrue(new IdentityData(list, new byte[64], HexFormat.of().parseHex(other)).admits(mine));
        assertFalse(new IdentityData(list, new byte[64], HexFormat.of().parseHex(other + mine)).admits(mine));
        assertFalse(new IdentityData(FakeStore.list("me 1", other), new byte[64], new byte[0]).admits(mine));
        for (int length : new int[]{0, 69, 70, list.length - 1, list.length + 1}) {
            assertFalse(new IdentityData(Arrays.copyOf(list, length), new byte[64], new byte[0]).admits(mine), "length " + length);
        }
    }

    @Test
    void identitiesHaveExactlyOneForm() {
        String sig = Base64.getEncoder().encodeToString(new byte[64]);
        JsonArray blocked = new JsonArray();
        blocked.add(Js.prim("ab".repeat(16)));
        IdentityData d = IdentityData.read(Js.obj().put("list", "AQ==").put("sig", sig).put("blocked", blocked).json());
        assertArrayEquals(new byte[]{1}, d.list());
        assertEquals(16, d.blocked().length);
        for (String list : new String[]{"AQ", "AR==", "A Q==", "AQ==\n", "", "-_8=", "A".repeat(4000)}) {
            assertNull(IdentityData.read(Js.obj().put("list", list).put("sig", sig).put("blocked", blocked).json()), list);
        }
        assertNull(IdentityData.read(Js.obj().put("list", "AQ==").put("sig", "AQ==").put("blocked", blocked).json()));
        assertNull(IdentityData.read(Js.obj().put("list", "AQ==").put("sig", sig).json()), "nobody says who is blocked");
        JsonArray upper = new JsonArray();
        upper.add(Js.prim("AB".repeat(16)));
        assertNull(IdentityData.read(Js.obj().put("list", "AQ==").put("sig", sig).put("blocked", upper).json()));
        assertNull(IdentityData.read(new JsonObject()));
        assertNull(IdentityData.read(null));
    }
}
