package dev.lumora.social.alerts;

import com.google.gson.JsonObject;
import dev.lumora.social.Js;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/**
 * {@code <launcher folder>/social/notifications.json}, for all accounts of this computer. Whoever writes last wins: two
 * programs would have to change it in the same moment, and nothing is lost but a click. The file is replaced as a whole, so
 * nobody ever reads half of it.
 * <p>
 * {@link #get} and {@link #set} never touch the disk, {@link #sync} does and belongs on a thread for that.
 */
public final class AlertFile {
    public static final String NAME = "notifications.json";
    private static final int MAX = 64 * 1024;

    private final Path file;
    private volatile AlertSettings now = AlertSettings.STANDARD;
    /** What {@link #sync} has to write, null for nothing; guarded by this. */
    private AlertSettings unsaved;
    // only in sync
    private long stamp = -1;
    private long size = -1;

    public AlertFile(Path dir) {
        file = dir.resolve(NAME);
    }

    public AlertSettings get() {
        return now;
    }

    public synchronized void set(AlertSettings s) {
        now = s;
        unsaved = s;
    }

    public synchronized boolean unsaved() {
        return unsaved != null;
    }

    /** Writes what was changed here, else reads what the launcher changed. False if it could not be written now. */
    public boolean sync() {
        synchronized (file) {
            AlertSettings mine;
            synchronized (this) {
                mine = unsaved;
            }
            try {
                if (mine == null) {
                    read();
                    return true;
                }
                JsonObject o = load();
                if (Js.num(o, "schema", 0) > AlertSettings.SCHEMA) {
                    done(mine); // counts until the game ends; a newer version has the file
                    return true;
                }
                mine.write(o);
                write(o);
                done(mine);
                return true;
            } catch (IOException e) {
                return mine == null;
            }
        }
    }

    private synchronized void done(AlertSettings written) {
        if (unsaved == written) {
            unsaved = null;
        }
    }

    private void read() throws IOException {
        long t;
        long s;
        try {
            t = Files.getLastModifiedTime(file).toMillis();
            s = Files.size(file);
        } catch (NoSuchFileException e) {
            return;
        }
        if (t == stamp && s == size) {
            return;
        }
        AlertSettings read = AlertSettings.read(load());
        stamp = t;
        size = s;
        synchronized (this) {
            if (unsaved == null) {
                now = read;
            }
        }
    }

    /** An empty object if there is no file or nothing useful in it. */
    private JsonObject load() throws IOException {
        byte[] b;
        try (InputStream in = Files.newInputStream(file)) {
            b = in.readNBytes(MAX + 1);
        } catch (NoSuchFileException e) {
            return new JsonObject();
        }
        try {
            return b.length > MAX ? new JsonObject() : Js.object(new String(b, StandardCharsets.UTF_8));
        } catch (RuntimeException broken) {
            return new JsonObject();
        }
    }

    private void write(JsonObject o) throws IOException {
        Files.createDirectories(file.getParent());
        Path tmp = Files.createTempFile(file.getParent(), NAME + ".", ".tmp");
        try {
            Files.writeString(tmp, o.toString());
            try {
                Files.move(tmp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(tmp);
        }
        stamp = Files.getLastModifiedTime(file).toMillis();
        size = Files.size(file);
    }
}
