package dev.lumora.social;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import dev.lumora.social.model.Folder;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.DirectoryStream;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Notes and tags for friends and the names of folders. They never leave this computer: launcher and game share one file
 * per account, {@code <launcher folder>/social/<uuid>.json}. Both follow {@code docs/social-notes/README.md} and are checked
 * with the examples there; what one of them does not know, it keeps.
 * <p>
 * {@link #view} and the setters are safe on any thread and never touch the disk. {@link #sync} does, so it belongs on a
 * thread for that.
 */
public final class LocalNotes {
    static final int SCHEMA = 1;
    static final int FILE_MAX = 1024 * 1024;
    private static final long LOCK_WAIT_MS = 2000;
    private static final long LOCK_POLL_MS = 25;
    private static final long LOCK_STALE_MS = 10_000;

    public record Entry(String note, List<String> tags) {
        public static final Entry NONE = new Entry("", List.of());

        boolean isEmpty() {
            return note.isEmpty() && tags.isEmpty();
        }
    }

    /** Everything that is known now, unchangeable. */
    public static final class View {
        public static final View EMPTY = new View(Map.of(), Map.of());

        private final Map<String, Entry> friends;
        private final Map<Integer, String> folders;

        View(Map<String, Entry> friends, Map<Integer, String> folders) {
            this.friends = friends;
            this.folders = folders;
        }

        /** Never null. */
        public Entry friend(String uuid) {
            Entry e = friends.get(uuid);
            return e == null ? Entry.NONE : e;
        }

        /** The name of a folder, or "" if it has none here. */
        public String folder(int id) {
            return folders.getOrDefault(id, "");
        }

        Map<String, Entry> friends() {
            return Collections.unmodifiableMap(friends);
        }

        Map<Integer, String> folders() {
            return Collections.unmodifiableMap(folders);
        }
    }

    public enum Result {
        /** Nothing left to write. */
        OK,
        /** Not possible right now; the changes are kept and tried again with the next {@link #sync}. */
        LATER,
        /** A newer Lumora wrote the file: it can be read, but this version could break it. */
        READ_ONLY,
        /** The file would become too large: the last changes that do not fit are given up, the others are written. */
        FULL
    }

    /** One field: {@code value} null removes it. */
    private record Change(String section, String id, String field, JsonElement value) {
    }

    private final Path file;
    private final Path lock;
    /** Held while the disk is used; the rest is guarded by this, so that a slow disk never holds up a setter. */
    private final Object io = new Object();
    /** Changes not in the file yet, by what they change. */
    private final Map<String, Change> changes = new LinkedHashMap<>();
    // guarded by io
    private boolean readOnly;
    private long stamp = -1;
    private long size = -1;
    private volatile View view = View.EMPTY;

    public LocalNotes(Path dir, String uuid) {
        String u = Rules.uuid(uuid);
        if (u == null) {
            throw new IllegalArgumentException("uuid");
        }
        this.file = dir.resolve(u + ".json");
        this.lock = dir.resolve(u + ".json.lock");
    }

    /** The same object until something changes. */
    public View view() {
        return view;
    }

    public void setNote(String uuid, String note) {
        String n = Rules.clean(note, Rules.NOTE_MAX, true);
        change("friends", friend(uuid), "note", n.isEmpty() ? null : new JsonPrimitive(n));
    }

    public void setTags(String uuid, List<String> tags) {
        JsonArray a = new JsonArray();
        cleanTags(tags).forEach(t -> a.add(new JsonPrimitive(t)));
        change("friends", friend(uuid), "tags", a.size() == 0 ? null : a);
    }

    public void setFolderName(int id, String name) {
        if (Folder.id(id) == 0) {
            throw new IllegalArgumentException("folder " + id);
        }
        String n = Rules.clean(name, Rules.FOLDER_NAME_MAX, false);
        change("folders", String.valueOf(id), "name", n.isEmpty() ? null : new JsonPrimitive(n));
    }

    private static String friend(String uuid) {
        String u = Rules.uuid(uuid);
        if (u == null) {
            throw new IllegalArgumentException("uuid");
        }
        return u;
    }

    /** At most {@link Rules#TAGS_MAX} different tags, ignoring case. */
    public static List<String> cleanTags(List<String> tags) {
        List<String> out = new ArrayList<>();
        for (String t : tags) {
            String c = Rules.clean(t, Rules.TAG_MAX, false);
            if (!c.isEmpty() && out.size() < Rules.TAGS_MAX && out.stream().noneMatch(c::equalsIgnoreCase)) {
                out.add(c);
            }
        }
        return out;
    }

    private synchronized void change(String section, String id, String field, JsonElement value) {
        Change c = new Change(section, id, field, value);
        String key = section + "/" + id + "/" + field;
        changes.remove(key); // the order of the last changes
        changes.put(key, c);
        view = with(view, List.of(c)); // on the game's thread: only this entry, never the whole file
    }

    /** Whether something waits for {@link #sync}. */
    public synchronized boolean unsaved() {
        return !changes.isEmpty();
    }

    /**
     * Reads what the other side wrote, if the file changed, and writes the own changes. An error says nothing about the
     * content of the file.
     */
    public Result sync() {
        synchronized (io) {
            try {
                readIfChanged();
                if (!unsaved()) {
                    return Result.OK;
                }
                return readOnly ? Result.READ_ONLY : write();
            } catch (IOException | RuntimeException e) {
                return unsaved() ? Result.LATER : Result.OK;
            }
        }
    }

    /** Forgets everything of this account on this computer (the account was deleted). */
    public boolean delete() {
        synchronized (io) {
            synchronized (this) {
                changes.clear();
            }
            String token = null;
            try {
                if (!Files.isDirectory(file.getParent())) {
                    return true;
                }
                token = acquire();
                if (token == null) {
                    return false;
                }
                Files.deleteIfExists(file);
                sweep(".corrupt-");
                known(View.EMPTY, List.of());
                stamp = -1;
                size = -1;
                return true;
            } catch (IOException e) {
                return false;
            } finally {
                if (token != null) {
                    release(token);
                }
            }
        }
    }

    // ------------------------------------------------------------------ content

    /** The file says {@code read} now, {@code done} are settled; a change made in the meantime stays. */
    private synchronized void known(View read, List<Change> done) {
        changes.values().removeIf(c -> done.stream().anyMatch(d -> d == c));
        view = with(read, changes.values());
    }

    private synchronized List<Change> waiting() {
        return List.copyOf(changes.values());
    }

    /** {@code v} with changes, as {@link #read} would show them after {@link #apply}. */
    private static View with(View v, Collection<Change> changes) {
        if (changes.isEmpty()) {
            return v;
        }
        Map<String, Entry> friends = new HashMap<>(v.friends);
        Map<Integer, String> folders = new HashMap<>(v.folders);
        for (Change c : changes) {
            if (c.section.equals("folders")) {
                int id = folderId(c.id);
                if (c.value == null) {
                    folders.remove(id);
                } else {
                    folders.put(id, string(c.value));
                }
                continue;
            }
            Entry e = friends.getOrDefault(c.id, Entry.NONE);
            e = c.field.equals("note") ? new Entry(string(c.value), e.tags) : new Entry(e.note, tags(c.value));
            if (e.isEmpty()) {
                friends.remove(c.id);
            } else {
                friends.put(c.id, e);
            }
        }
        return new View(friends, folders);
    }

    private static List<String> tags(JsonElement e) {
        List<String> tags = new ArrayList<>();
        if (e != null && e.isJsonArray()) {
            e.getAsJsonArray().forEach(t -> tags.add(string(t)));
        }
        return List.copyOf(cleanTags(tags));
    }

    private static View read(JsonObject o) {
        Map<String, Entry> friends = new HashMap<>();
        Map<Integer, String> folders = new HashMap<>();
        for (Map.Entry<String, JsonElement> e : section(o, "friends").entrySet()) {
            if (e.getValue().isJsonObject() && e.getKey().equals(Rules.uuid(e.getKey()))) {
                JsonObject f = e.getValue().getAsJsonObject();
                Entry entry = new Entry(Rules.clean(string(f.get("note")), Rules.NOTE_MAX, true), tags(f.get("tags")));
                if (!entry.isEmpty()) {
                    friends.put(e.getKey(), entry);
                }
            }
        }
        for (Map.Entry<String, JsonElement> e : section(o, "folders").entrySet()) {
            int id = folderId(e.getKey());
            String name = e.getValue().isJsonObject()
                    ? Rules.clean(string(e.getValue().getAsJsonObject().get("name")), Rules.FOLDER_NAME_MAX, false) : "";
            if (id != 0 && !name.isEmpty()) {
                folders.put(id, name);
            }
        }
        return new View(friends, folders);
    }

    private static JsonObject section(JsonObject o, String key) {
        JsonObject s = Js.obj(o, key);
        return s == null ? new JsonObject() : s;
    }

    private static String string(JsonElement e) {
        return e != null && e.isJsonPrimitive() && e.getAsJsonPrimitive().isString() ? e.getAsString() : "";
    }

    private static int folderId(String key) {
        try {
            int id = Folder.id(Long.parseLong(key));
            return key.equals(String.valueOf(id)) ? id : 0;
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /** Changes one field and nothing else; an entry that has no field left goes away. */
    private static void apply(JsonObject o, Change c) {
        JsonObject s = Js.obj(o, c.section);
        JsonObject entry = s == null ? null : Js.obj(s, c.id);
        if (c.value == null) {
            if (entry != null && entry.remove(c.field) != null && entry.entrySet().isEmpty()) {
                s.remove(c.id);
            }
            return;
        }
        if (s == null) {
            s = new JsonObject();
            o.add(c.section, s);
        }
        if (entry == null) {
            entry = new JsonObject();
            s.add(c.id, entry);
        }
        entry.add(c.field, c.value);
    }

    // ------------------------------------------------------------------ disk

    /** What is in the file; {@code json} null if it is broken. */
    private record Content(JsonObject json, boolean readOnly) {
    }

    private void readIfChanged() throws IOException {
        long t;
        long s;
        try {
            t = Files.getLastModifiedTime(file).toMillis();
            s = Files.size(file);
        } catch (NoSuchFileException e) {
            t = -1;
            s = -1;
        }
        if (t == stamp && s == size) {
            return;
        }
        Content c = load();
        stamp = t;
        size = s;
        if (c.json != null) { // a broken file is only moved away while writing, nothing is lost until then
            readOnly = c.readOnly;
            known(read(c.json), List.of());
        }
    }

    private Content load() throws IOException {
        byte[] b;
        try (InputStream in = Files.newInputStream(file)) {
            b = in.readNBytes(FILE_MAX + 1);
        } catch (NoSuchFileException e) {
            return new Content(new JsonObject(), false);
        }
        if (b.length > FILE_MAX) {
            return new Content(new JsonObject(), true);
        }
        JsonObject o;
        try {
            o = Js.object(StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(b)).toString());
        } catch (CharacterCodingException | RuntimeException e) {
            return new Content(null, false);
        }
        JsonElement schema = o.get("schema");
        return new Content(o, schema != null && Js.num(o, "schema", Long.MAX_VALUE) > SCHEMA);
    }

    private Result write() throws IOException {
        Files.createDirectories(file.getParent());
        String token = acquire();
        if (token == null) {
            return Result.LATER;
        }
        try {
            sweep(".tmp");
            Content c = load();
            if (c.readOnly) {
                readOnly = true;
                known(read(c.json), List.of());
                return Result.READ_ONLY;
            }
            JsonObject o = c.json;
            if (o == null) {
                move(file, file.resolveSibling(file.getFileName() + ".corrupt-" + System.currentTimeMillis()));
                o = new JsonObject();
            }
            String before = o.toString();
            List<Change> mine = waiting();
            int fit = mine.size();
            JsonObject now;
            while (true) {
                now = fit == mine.size() ? o : Js.object(before);
                for (Change change : mine.subList(0, fit)) {
                    apply(now, change);
                }
                if (now.toString().equals(before)) {
                    break;
                }
                now.addProperty("schema", SCHEMA);
                byte[] out = now.toString().getBytes(StandardCharsets.UTF_8);
                if (out.length > FILE_MAX) {
                    fit--; // waiting would not help, and the launcher refuses it as well
                    continue;
                }
                if (!store(out, token)) {
                    return Result.LATER;
                }
                break;
            }
            known(read(now), mine);
            try {
                stamp = Files.getLastModifiedTime(file).toMillis();
                size = Files.size(file);
            } catch (NoSuchFileException e) {
                stamp = -1;
                size = -1;
            }
            return fit == mine.size() ? Result.OK : Result.FULL;
        } finally {
            release(token);
        }
    }

    /** Replaces the file as a whole; false if the lock is not ours any more. */
    private boolean store(byte[] content, String token) throws IOException {
        Path tmp = Files.createTempFile(file.getParent(), file.getFileName() + ".", ".tmp");
        try {
            try (FileChannel ch = FileChannel.open(tmp, StandardOpenOption.WRITE)) {
                ByteBuffer b = ByteBuffer.wrap(content);
                while (b.hasRemaining()) {
                    ch.write(b);
                }
                ch.force(true);
            }
            if (!token.equals(owner(lock))) {
                return false;
            }
            move(tmp, file);
            return true;
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    /** Windows refuses while a virus scanner looks at the file, so a few tries. */
    private static void move(Path from, Path to) throws IOException {
        for (int i = 0; ; i++) {
            try {
                try {
                    Files.move(from, to, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                } catch (AtomicMoveNotSupportedException e) {
                    Files.move(from, to, StandardCopyOption.REPLACE_EXISTING);
                }
                return;
            } catch (AccessDeniedException e) {
                if (i == 5) {
                    throw e;
                }
                pause();
            }
        }
    }

    private static void pause() throws IOException {
        try {
            Thread.sleep(LOCK_POLL_MS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("interrupted");
        }
    }

    /** Files of the last crash that end or go on like {@code kind}; only with the lock. */
    private void sweep(String kind) throws IOException {
        String name = file.getFileName().toString();
        try (DirectoryStream<Path> all = Files.newDirectoryStream(file.getParent(), name + ".*")) {
            for (Path p : all) {
                String n = p.getFileName().toString();
                if (kind.equals(".tmp") ? n.endsWith(kind) : n.startsWith(name + kind)) {
                    Files.deleteIfExists(p);
                }
            }
        }
    }

    // --- the lock is a file: Java and Rust would not see each other's locks of the system everywhere

    private String acquire() throws IOException {
        String token = UUID.randomUUID().toString();
        long end = System.nanoTime() + LOCK_WAIT_MS * 1_000_000;
        while (true) {
            try {
                Files.writeString(lock, token, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
                return token;
            } catch (FileAlreadyExistsException e) {
                if (takeStale()) {
                    continue;
                }
            } catch (AccessDeniedException e) {
                // Windows: the old lock is just being deleted
            }
            if (System.nanoTime() > end) {
                return null;
            }
            pause();
        }
    }

    /** Removes the lock of a program that crashed; only one of several can rename it. */
    private boolean takeStale() throws IOException {
        String owner = owner(lock);
        long age;
        try {
            age = Math.abs(System.currentTimeMillis() - Files.getLastModifiedTime(lock).toMillis());
        } catch (NoSuchFileException e) {
            return true;
        }
        if (age <= LOCK_STALE_MS) {
            return false;
        }
        Path mine = file.resolveSibling(file.getFileName() + "." + UUID.randomUUID() + ".tmp");
        try {
            Files.move(lock, mine, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            return false;
        }
        if (owner != null && !owner.equals(owner(mine))) {
            // somebody was faster and this is already the next lock
            try {
                Files.move(mine, lock);
            } catch (IOException e) {
                // its owner notices before it replaces the file
            }
            return false;
        }
        Files.deleteIfExists(mine);
        return true;
    }

    private static String owner(Path lock) {
        try {
            return Files.readString(lock);
        } catch (IOException e) {
            return null;
        }
    }

    private void release(String token) {
        try {
            if (token.equals(owner(lock))) {
                Files.deleteIfExists(lock);
            }
        } catch (IOException e) {
            // goes away as a stale one
        }
    }
}
