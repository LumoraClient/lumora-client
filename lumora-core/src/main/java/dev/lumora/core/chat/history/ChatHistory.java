package dev.lumora.core.chat.history;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.zip.CRC32;

/**
 * The saved chats in {@code config/lumora/chat-history/<account>/<server>.jsonl}: only on this computer, one file per
 * account and server (or world). All file work runs in order on one background thread; new messages are written every
 * two seconds and when the game closes.
 */
public final class ChatHistory {
    private static final long FLUSH_MS = 2000;
    private static final long RETRY_MS = 10_000;
    static final String SUFFIX = ".jsonl";
    /** Left behind when the game crashes while a file is written new. */
    private static final String TEMPORARY = SUFFIX + ".tmp";
    /** From this size on a file is also shortened when it has doubled, however few lines it has. */
    private static final long LARGE = 32L * 1024 * 1024;
    /** Unsaved text (characters) kept while a file cannot be written. */
    private static final int MAX_PENDING = 8 * 1024 * 1024;

    /** Where the messages of one session go. */
    public record Target(Path file, String server) {
    }

    private static final class Pending {
        final StringBuilder text = new StringBuilder();
        int lines;
        String server = "";
        int limit;
        boolean failed;
    }

    private final Path root;
    private final Consumer<String> warn;
    private final ScheduledThreadPoolExecutor io;
    // only touched on the background thread
    private final Map<Path, Pending> pending = new HashMap<>();
    private final Map<Path, Integer> written = new HashMap<>();
    /** Size of a large file after it was shortened. */
    private final Map<Path, Long> shortened = new HashMap<>();
    private boolean flushPlanned;

    public ChatHistory(Path root, Consumer<String> warn) {
        this.root = root;
        this.warn = warn;
        this.io = new ScheduledThreadPoolExecutor(1, r -> {
            Thread t = new Thread(r, "Lumora chat history");
            t.setDaemon(true);
            return t;
        });
        io.setKeepAliveTime(20, TimeUnit.SECONDS);
        io.allowCoreThreadTimeOut(true);
    }

    /** The file for an account and a server address or world. */
    public Target target(String account, String server) {
        return new Target(root.resolve(fileName(account == null || account.isBlank() ? "unknown" : account.replace("-", "")))
                .resolve(fileName(server) + SUFFIX), server);
    }

    /** "Play.Example.net:25565" and "play.example.net" are the same server. */
    public static String serverKey(String address) {
        String a = address == null ? "" : address.strip().toLowerCase(Locale.ROOT);
        while (a.endsWith(".")) {
            a = a.substring(0, a.length() - 1);
        }
        return a.endsWith(":25565") ? a.substring(0, a.length() - 6) : a;
    }

    /** A safe file name that stays readable; the checksum keeps names apart that only differ in left out characters. */
    static String fileName(String name) {
        String s = name.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9._-]+", "_").replaceAll("^\\.+|\\.+$", "");
        if (s.length() > 60) {
            s = s.substring(0, 60);
        }
        if (s.equals(name) && !s.isEmpty() && !s.matches("(?:con|prn|aux|nul|com\\d|lpt\\d)(?:\\..*)?")) {
            return s;
        }
        CRC32 crc = new CRC32();
        crc.update(name.getBytes(StandardCharsets.UTF_8));
        return (s.isEmpty() ? "chat" : "_".equals(s) ? "chat" : s.matches("(?:con|prn|aux|nul|com\\d|lpt\\d)(?:\\..*)?") ? "_" + s : s)
                + "-" + String.format("%08x", crc.getValue());
    }

    /** Reads a saved chat in the background; {@code done} runs on the background thread. */
    public void load(Target t, int limit, Consumer<List<HistoryFile.Line>> done) {
        run(() -> {
            flushNow();
            List<HistoryFile.Line> lines;
            try {
                lines = HistoryFile.read(t.file(), limit);
            } catch (IOException e) {
                warn.accept("Chat history could not be read: " + e);
                lines = List.of();
            }
            done.accept(lines);
        });
    }

    /** Adds a line; {@code line} is built on the background thread (null: nothing is added). */
    public void append(Target t, int limit, Supplier<HistoryFile.Line> line) {
        run(() -> {
            HistoryFile.Line l = line.get();
            if (l == null) {
                return;
            }
            Pending p = pending.computeIfAbsent(t.file(), k -> new Pending());
            p.text.append(HistoryFile.encode(l)).append('\n');
            p.lines++;
            p.server = t.server();
            p.limit = limit;
            plan(FLUSH_MS);
        });
    }

    private void flushNow() {
        flushPlanned = false;
        for (var i = pending.entrySet().iterator(); i.hasNext(); ) {
            Map.Entry<Path, Pending> e = i.next();
            Path file = e.getKey();
            Pending p = e.getValue();
            try {
                write(file, p);
                i.remove();
            } catch (IOException ex) {
                written.remove(file); // part of it may be there: look at the file again
                if (!p.failed) {
                    p.failed = true;
                    warn.accept("Chat history could not be saved, trying again: " + ex);
                }
                if (p.text.length() > MAX_PENDING) {
                    i.remove();
                }
            }
        }
        if (!pending.isEmpty() && !io.isShutdown()) {
            plan(RETRY_MS);
        }
    }

    private void plan(long millis) {
        if (!flushPlanned) {
            flushPlanned = true;
            io.schedule(this::flushNow, millis, TimeUnit.MILLISECONDS);
        }
    }

    private void write(Path file, Pending p) throws IOException {
        boolean fresh = !Files.exists(file);
        Integer before = written.get(file);
        int old = before != null ? before : fresh ? 0 : count(file);
        Files.createDirectories(file.getParent());
        String start = fresh ? HistoryFile.header(p.server) + "\n" : before == null && !endsWithLine(file) ? "\n" : "";
        // getBytes replaces half characters (a cut emoji) instead of failing
        Files.write(file, (start + p.text).getBytes(StandardCharsets.UTF_8), StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        int lines = old + p.lines;
        written.put(file, lines);
        long size = Files.size(file);
        if (lines > 2L * p.limit + 200 || size > Math.max(LARGE, 2 * shortened.getOrDefault(file, 0L))) {
            // twice as long as needed: keep only what would be restored
            try {
                List<HistoryFile.Line> keep = HistoryFile.read(file, p.limit);
                HistoryFile.write(file, p.server, keep);
                written.put(file, keep.size());
                shortened.put(file, Files.size(file));
            } catch (IOException ex) {
                shortened.put(file, size); // the messages are saved, only not shortened
                warn.accept("Chat history could not be shortened: " + ex);
            }
        }
    }

    /** False after a crash in the middle of a line: the next one must not continue it. */
    private static boolean endsWithLine(Path file) throws IOException {
        try (java.nio.channels.SeekableByteChannel c = Files.newByteChannel(file)) {
            if (c.size() == 0) {
                return true;
            }
            java.nio.ByteBuffer last = java.nio.ByteBuffer.allocate(1);
            c.position(c.size() - 1).read(last);
            return last.get(0) == '\n';
        }
    }

    private static int count(Path file) throws IOException {
        int n = 0;
        byte[] buffer = new byte[64 * 1024];
        try (java.io.InputStream in = Files.newInputStream(file)) {
            int r;
            while ((r = in.read(buffer)) > 0) {
                for (int i = 0; i < r; i++) {
                    if (buffer[i] == '\n') {
                        n++;
                    }
                }
            }
        }
        return n;
    }

    /** Deletes one saved chat. */
    public void delete(Target t) {
        run(() -> {
            pending.remove(t.file());
            written.remove(t.file());
            remove(t.file());
            remove(t.file().resolveSibling(t.file().getFileName() + ".tmp"));
        });
    }

    /** Deletes every saved chat of every account (only Lumora's own files in the folder). */
    public void deleteAll() {
        run(() -> {
            pending.clear();
            written.clear();
            if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) {
                return;
            }
            try (DirectoryStream<Path> accounts = Files.newDirectoryStream(root)) {
                for (Path account : accounts) {
                    if (!Files.isDirectory(account, LinkOption.NOFOLLOW_LINKS)) {
                        continue;
                    }
                    boolean empty = true;
                    try (DirectoryStream<Path> files = Files.newDirectoryStream(account)) {
                        for (Path f : files) {
                            String name = f.getFileName().toString();
                            if (name.endsWith(SUFFIX) || name.endsWith(TEMPORARY)) {
                                remove(f);
                            } else {
                                empty = false;
                            }
                        }
                    }
                    if (empty) {
                        remove(account);
                    }
                }
            } catch (IOException e) {
                warn.accept("Chat history could not be deleted: " + e);
            }
        });
    }

    private void remove(Path p) {
        try {
            Files.deleteIfExists(p);
        } catch (IOException e) {
            warn.accept("Chat history could not be deleted: " + e);
        }
    }

    /** Writes everything now and waits for it (the game closes); gives up after {@code millis}. */
    public void flush(long millis) {
        try {
            Future<?> f = io.submit(this::flushNow);
            f.get(millis, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException | RejectedExecutionException e) {
            warn.accept("Chat history could not be saved: " + e);
        }
    }

    private void run(Runnable r) {
        io.execute(() -> {
            try {
                r.run();
            } catch (RuntimeException | LinkageError e) {
                warn.accept("Chat history: " + e);
            }
        });
    }
}
