package dev.lumora.social;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The file launcher and game share; {@code docs/social-notes/cases.json} is also checked by the launcher. */
class LocalNotesTest {
    private static final String ME = "00000000000040008000000000000001";
    private static final String A = "0123456789abcdef0123456789abcdef";
    private static final String B = "fedcba9876543210fedcba9876543210";

    @TempDir
    Path dir;

    private Path file() {
        return dir.resolve(ME + ".json");
    }

    private List<String> files() throws IOException {
        try (Stream<Path> s = Files.list(dir)) {
            return s.map(p -> p.getFileName().toString()).sorted().toList();
        }
    }

    private static List<String> strings(JsonElement a) {
        List<String> l = new ArrayList<>();
        a.getAsJsonArray().forEach(e -> l.add(e.getAsString()));
        return l;
    }

    @Test
    void examplesSharedWithTheLauncher(@TempDir Path root) throws IOException {
        JsonArray cases = JsonParser.parseString(Files.readString(Path.of("..", "docs", "social-notes", "cases.json"))).getAsJsonArray();
        assertTrue(cases.size() > 10);
        int n = 0;
        for (JsonElement e : cases) {
            JsonObject c = e.getAsJsonObject();
            String name = c.get("name").getAsString();
            dir = Files.createDirectory(root.resolve("case" + n++));
            String before = Js.str(c, "before", null);
            if (before != null) {
                Files.writeString(file(), before);
            }
            LocalNotes notes = new LocalNotes(dir, ME);
            for (JsonElement ce : c.getAsJsonArray("changes")) {
                JsonObject change = ce.getAsJsonObject();
                if (change.has("folder")) {
                    notes.setFolderName(change.get("folder").getAsInt(), change.get("name").getAsString());
                } else if (change.has("note")) {
                    notes.setNote(change.get("friend").getAsString(), change.get("note").getAsString());
                } else {
                    notes.setTags(change.get("friend").getAsString(), strings(change.get("tags")));
                }
            }
            assertEquals(c.get("result").getAsString(), notes.sync().name().toLowerCase(java.util.Locale.ROOT), name);
            if (c.has("after")) {
                assertEquals(c.get("after"), JsonParser.parseString(Files.readString(file())), name);
            } else if (before != null) {
                assertEquals(before, Files.readString(file()), name);
            } else {
                assertEquals(List.of(), files(), name);
            }
            List<String> corrupt = files().stream().filter(f -> f.contains(".corrupt-")).toList();
            assertEquals(Js.bool(c, "corrupt", false) ? 1 : 0, corrupt.size(), name);
            if (!corrupt.isEmpty()) {
                assertEquals(before, Files.readString(dir.resolve(corrupt.get(0))), name);
            }
            assertTrue(files().stream().noneMatch(f -> f.endsWith(".tmp") || f.endsWith(".lock")), name);

            JsonObject view = c.getAsJsonObject("view");
            for (LocalNotes shown : c.get("result").getAsString().equals("ok") ? List.of(notes, read()) : List.of(notes)) {
                Map<String, LocalNotes.Entry> friends = new TreeMap<>();
                view.getAsJsonObject("friends").entrySet().forEach(f -> {
                    JsonObject v = f.getValue().getAsJsonObject();
                    friends.put(f.getKey(), new LocalNotes.Entry(v.get("note").getAsString(), strings(v.get("tags"))));
                });
                Map<Integer, String> folders = new TreeMap<>();
                view.getAsJsonObject("folders").entrySet().forEach(f -> folders.put(Integer.parseInt(f.getKey()), f.getValue().getAsString()));
                assertEquals(friends, new TreeMap<>(shown.view().friends()), name);
                assertEquals(folders, new TreeMap<>(shown.view().folders()), name);
            }
        }
    }

    private LocalNotes read() {
        LocalNotes n = new LocalNotes(dir, ME);
        n.sync();
        return n;
    }

    @Test
    void bothSidesKeepTheChangesOfTheOther() {
        LocalNotes game = read();
        LocalNotes launcher = read();
        game.setNote(A, "vom Spiel");
        launcher.setTags(A, List.of("vom Launcher"));
        assertEquals(LocalNotes.Result.OK, game.sync());
        assertEquals(LocalNotes.Result.OK, launcher.sync());
        launcher.setNote(B, "x");
        launcher.sync();
        game.sync();
        assertEquals(new LocalNotes.Entry("vom Spiel", List.of("vom Launcher")), game.view().friend(A));
        assertEquals("x", game.view().friend(B).note());
        LocalNotes.View v = game.view();
        game.sync();
        assertSame(v, game.view(), "nothing new: nothing to draw anew");
    }

    @Test
    void manyWritersLoseNothing() throws Exception {
        List<Thread> all = new ArrayList<>();
        for (int t = 0; t < 4; t++) {
            int first = t * 25 + 1;
            Thread w = new Thread(() -> {
                LocalNotes n = new LocalNotes(dir, ME);
                for (int i = first; i < first + 25; i++) {
                    n.setFolderName(i, "f" + i);
                    while (n.sync() != LocalNotes.Result.OK) {
                        Thread.onSpinWait();
                    }
                }
            });
            all.add(w);
            w.start();
        }
        for (Thread w : all) {
            w.join(60_000);
            assertFalse(w.isAlive());
        }
        assertEquals(100, read().view().folders().size());
        assertEquals(List.of(ME + ".json"), files());
    }

    @Test
    void aLockOfSomebodyElseIsRespectedUntilItIsStale() throws IOException {
        Path lock = dir.resolve(ME + ".json.lock");
        Files.writeString(lock, "other");
        LocalNotes n = new LocalNotes(dir, ME);
        n.setNote(A, "x");
        assertEquals(LocalNotes.Result.LATER, n.sync());
        assertTrue(n.unsaved());
        assertEquals("x", n.view().friend(A).note(), "shown anyway");
        assertFalse(Files.exists(file()), "never without the lock");
        assertEquals("other", Files.readString(lock));
        Files.setLastModifiedTime(lock, FileTime.fromMillis(System.currentTimeMillis() - 60_000));
        assertEquals(LocalNotes.Result.OK, n.sync());
        assertFalse(n.unsaved());
        assertEquals(List.of(ME + ".json"), files());
    }

    @Test
    void aTooLargeFileIsLeftAlone() throws IOException {
        String big = "{\"schema\":1,\"x\":\"" + "y".repeat(LocalNotes.FILE_MAX) + "\"}";
        Files.writeString(file(), big);
        LocalNotes n = read();
        n.setNote(A, "x");
        assertEquals(LocalNotes.Result.READ_ONLY, n.sync());
        assertEquals(big, Files.readString(file()));
    }

    /** Waiting would never help: the change is refused as in the launcher, what fits is written. */
    @Test
    void changesThatDoNotFitAreGivenUp() throws IOException {
        Files.writeString(file(), "{\"schema\":1,\"x\":\"" + "y".repeat(LocalNotes.FILE_MAX - 300) + "\"}");
        LocalNotes n = read();
        n.setNote(A, "short");
        n.setNote(B, "z".repeat(400));
        assertEquals(400, n.view().friend(B).note().length(), "shown until the file is written");
        assertEquals(LocalNotes.Result.FULL, n.sync());
        assertFalse(n.unsaved(), "does not wait for ever");
        assertEquals("", n.view().friend(B).note());
        assertEquals("short", read().view().friend(A).note());
        n.setNote(A, "");
        assertEquals(LocalNotes.Result.OK, n.sync(), "less always fits");
        assertEquals(List.of(ME + ".json"), files());
    }

    /** Runs on the game's thread: a change touches its own entry, whatever else is in the file. */
    @Test
    void aChangeReplacesOnlyItsEntry() {
        LocalNotes n = read();
        n.setNote(B, "b");
        n.setFolderName(3, "Folder");
        n.sync();
        LocalNotes.Entry b = n.view().friend(B);
        n.setNote(A, "one\ntwo");
        n.setTags(A, List.of("x", "X", " y "));
        assertEquals(new LocalNotes.Entry("one\ntwo", List.of("x", "y")), n.view().friend(A));
        assertSame(b, n.view().friend(B), "not read again");
        assertEquals("Folder", n.view().folder(3));
        n.setNote(A, "");
        n.setTags(A, List.of());
        n.setFolderName(3, "");
        assertSame(LocalNotes.Entry.NONE, n.view().friend(A));
        assertEquals("", n.view().folder(3));
        assertEquals(LocalNotes.Result.OK, n.sync());
        assertEquals("b", read().view().friend(B).note());
    }

    @Test
    void deletingTheAccountRemovesEverything() throws IOException {
        Files.writeString(dir.resolve(ME + ".json.corrupt-1"), "{");
        Files.writeString(dir.resolve(B + ".json"), "{}");
        LocalNotes n = new LocalNotes(dir, ME);
        n.setNote(A, "x");
        n.sync();
        assertTrue(n.delete());
        assertEquals(List.of(B + ".json"), files(), "another account keeps its notes");
        assertSame(LocalNotes.Entry.NONE, n.view().friend(A));
        assertTrue(new LocalNotes(dir.resolve("missing"), ME).delete());
    }
}
