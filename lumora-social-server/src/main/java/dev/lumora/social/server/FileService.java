package dev.lumora.social.server;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.sun.net.httpserver.HttpExchange;
import dev.lumora.social.Js;
import dev.lumora.social.server.LimitService.Limit;
import dev.lumora.social.server.Persistence.StoredFile;
import dev.lumora.social.server.RestApi.Refused;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Files of encrypted messages, see {@code docs/social-e2ee/CHAT.md}. They arrive encrypted; the key is in the message, so the
 * server knows neither what a file is nor which chat it belongs to, only who sent it, when, and its rounded size.
 *
 * <p>What an account may do is decided here, over its WebSocket. It gets a ticket for one transfer of one file, and only with that
 * the bytes themselves go over HTTP ({@code /api/v1/social/files/{id}}). Tickets are 256 random bits, kept only as SHA-256.
 */
final class FileService implements RestApi.Area {
    static final String CAP = "files";
    private static final long MB = 1 << 20;
    private static final long DAY = 24L * 3600 * 1000;
    /** How long a transfer may wait and take (changed by tests). */
    static long ticketMs = 10 * 60_000;
    /** How long a file stays that is part of a report. */
    private static final long HELD_MS = 180 * DAY;
    /** Never fills the disk the database is on. */
    private static final long FREE_MIN = 3L << 30;
    private static final int TRANSFERS = 128;
    /** Of one account, or a few could keep out everybody else. Clients load no more than this at once. */
    private static final int TRANSFERS_EACH = 8;
    /** Bytes in a second; whoever is slower for the whole file is given up. */
    private static final int SLOWEST = 32 << 10;
    /** What a transfer may take longer than that (changed by tests). */
    static long graceMs = 30_000;
    /** Uploads of one account that are not finished. */
    private static final int OPEN_MAX = 20;
    private static final int DROP_MAX = 100;

    private record Ticket(String who, String file, boolean upload, long until) {
    }

    private record Use(long at, long bytes) {
    }

    private final Hub hub;
    private final Semaphore transfers = new Semaphore(TRANSFERS);
    /** Account to its transfers that are going on. */
    private final Map<String, Integer> running = new ConcurrentHashMap<>();
    // guarded by the hub's lock
    private final Map<String, StoredFile> files = new HashMap<>();
    /** Announced, but the bytes are not here yet. */
    private final Map<String, StoredFile> expected = new HashMap<>();
    private final Map<String, Ticket> tickets = new HashMap<>();
    /** What an account uploaded and downloaded in the last 24 hours. */
    private final Map<String, ArrayDeque<Use>> up = new HashMap<>();
    private final Map<String, ArrayDeque<Use>> down = new HashMap<>();
    /** Files on the disk nobody needs any more. */
    private final Set<String> trash = new HashSet<>();
    private long total;
    /** Null: this server takes no files. */
    private volatile Path dir;
    private volatile boolean tight;

    FileService(Hub hub) {
        this.hub = hub;
        hub.onFor("file.new", CAP, Limit.RATE_FILES, this::announce);
        hub.onFor("file.open", CAP, Limit.RATE_FILES_OPEN, this::open);
        hub.onFor("file.drop", CAP, Limit.RATE_FILES, this::drop);
    }

    void load() throws IOException {
        for (StoredFile f : hub.store.files()) {
            files.put(f.id(), f);
            total += f.size();
            if (f.owner() != null && f.created() > System.currentTimeMillis() - DAY) {
                up.computeIfAbsent(f.owner(), k -> new ArrayDeque<>()).add(new Use(f.created(), f.size()));
            }
        }
    }

    /** From now on files can be sent. Before the first player connects, or those who did would not know. */
    void open(Path dir, RestApi http) throws IOException {
        Files.createDirectories(dir);
        sweep(dir);
        this.dir = dir;
        http.add("social", this);
        look();
    }

    boolean ready() {
        return dir != null;
    }

    /** What a restart or a failure left behind. */
    private void sweep(Path dir) throws IOException {
        try (DirectoryStream<Path> parts = Files.newDirectoryStream(dir, Files::isDirectory)) {
            for (Path part : parts) {
                try (DirectoryStream<Path> all = Files.newDirectoryStream(part)) {
                    for (Path f : all) {
                        boolean known;
                        synchronized (hub) {
                            known = files.containsKey(f.getFileName().toString());
                        }
                        if (!known) {
                            Files.deleteIfExists(f);
                        }
                    }
                }
            }
        }
    }

    private void look() throws IOException {
        tight = Files.getFileStore(dir).getUsableSpace() < FREE_MIN;
    }

    private Path path(String id) {
        return dir.resolve(id.substring(0, 2)).resolve(id);
    }

    /** Bytes of an encrypted file of this size: filled up so that only the first few bits of the size show ("Padmé"), and its tag. */
    static long sealed(long size) {
        long n = Math.max(512, size);
        int exponent = 63 - Long.numberOfLeadingZeros(n);
        long step = 1L << exponent - (32 - Integer.numberOfLeadingZeros(exponent));
        return (n + step - 1) / step * step + 16;
    }

    // ------------------------------------------------------------------ over the WebSocket

    private void check() {
        if (dir == null) {
            throw new Hub.Refusal("file.off");
        }
    }

    private static String id(JsonObject o) {
        String id = Js.str(o, "id", null);
        if (!KeyFormat.isId(id)) {
            throw new Hub.Refusal("chat.invalid");
        }
        return id;
    }

    private String ticket(String who, String file, boolean upload) {
        String t = RestApi.random(32);
        tickets.put(RestApi.sha256(t), new Ticket(who, file, upload, System.currentTimeMillis() + ticketMs));
        return t;
    }

    /** Refused if the account moved too many bytes in 24 hours. */
    private void use(Map<String, ArrayDeque<Use>> used, String me, long now, long bytes, Limit limit, String code) {
        ArrayDeque<Use> q = used.computeIfAbsent(me, k -> new ArrayDeque<>());
        while (!q.isEmpty() && now - q.peekFirst().at > DAY) {
            q.removeFirst();
        }
        // in sizes players know: what was filled up does not count against them
        long max = hub.limits.get(limit) * MB * 9 / 8;
        long sum = bytes + q.stream().mapToLong(Use::bytes).sum();
        if (sum > max) {
            long at = now;
            for (Iterator<Use> it = q.iterator(); it.hasNext() && sum > max; ) {
                Use u = it.next();
                sum -= u.bytes;
                at = u.at;
            }
            throw new Hub.Refusal(code, hub.limits.text(limit)).retryAfter(at + DAY + 1 - now);
        }
        q.addLast(new Use(now, bytes));
    }

    private Js.Obj announce(Hub.Request r) {
        check();
        hub.accounts.checkMuted(r.me());
        long size = Js.num(r.body(), "size", 0);
        byte[] hash = KeyFormat.bytes(Js.str(r.body(), "hash", null), 32, 32);
        if (hash == null || size < sealed(1)) {
            throw new Hub.Refusal("chat.invalid");
        }
        if (size > sealed(hub.limits.get(Limit.FILE_SIZE) * MB)) {
            throw new Hub.Refusal("file.too_large", hub.limits.text(Limit.FILE_SIZE));
        }
        long waiting = expected.values().stream().mapToLong(StoredFile::size).sum();
        if (tight || total + waiting + size > hub.limits.get(Limit.FILES_TOTAL) * 1024 * MB) {
            throw new Hub.Refusal("file.server_full");
        }
        if (expected.values().stream().filter(f -> r.me().equals(f.owner())).count() >= OPEN_MAX) {
            throw new Hub.Refusal("rate.files");
        }
        long now = System.currentTimeMillis();
        use(up, r.me(), now, size, Limit.FILES_DAY, "file.day_full");
        String id = RestApi.random(16);
        expected.put(id, new StoredFile(id, r.me(), size, hash, now, now + hub.limits.get(Limit.FILES_KEEP) * DAY, false));
        return r.ok().put("id", id).put("ticket", ticket(r.me(), id, true));
    }

    /** Whoever knows the ID was told it in a message, and without that message the file says nothing. */
    private Js.Obj open(Hub.Request r) {
        check();
        long now = System.currentTimeMillis();
        StoredFile f = files.get(id(r.body()));
        if (f == null || f.expires() <= now) {
            throw new Hub.Refusal("file.gone");
        }
        use(down, r.me(), now, f.size(), Limit.FILES_DOWN, "file.downloads_full");
        return r.ok().put("size", f.size()).put("ticket", ticket(r.me(), f.id(), false));
    }

    /** The message of the player with these files is deleted, or was never sent. */
    private Js.Obj drop(Hub.Request r) {
        List<String> ids = Js.strings(r.body(), "ids");
        if (ids.size() > DROP_MAX) {
            throw new Hub.Refusal("chat.invalid");
        }
        for (String id : ids) {
            StoredFile f = files.get(id);
            if (f != null && r.me().equals(f.owner()) && !f.held()) {
                remove(f);
            }
        }
        return null; // whose the others are is nobody's business
    }

    private void remove(StoredFile f) {
        files.remove(f.id());
        total -= f.size();
        trash.add(f.id());
        hub.store.forgetFile(f.id());
        hub.changed();
    }

    private void replace(StoredFile f) {
        files.put(f.id(), f);
        hub.store.saveFile(f);
        hub.changed();
    }

    // ------------------------------------------------------------------ for reports

    /** These are part of a report: they stay until somebody could look at them, whatever the player does. */
    void hold(JsonArray refs) {
        refs.forEach(ref -> {
            StoredFile f = files.get(Js.str(ref.getAsJsonObject(), "id", ""));
            if (f != null) {
                long until = Math.max(f.expires(), System.currentTimeMillis() + HELD_MS);
                replace(new StoredFile(f.id(), f.owner(), f.size(), f.hash(), f.created(), until, true));
            }
        });
    }

    /** A ticket to download it for a moderator, whose right was checked; null if the file is gone. */
    Js.Obj forModerator(String who, String id) {
        StoredFile f = dir == null ? null : files.get(id);
        return f == null ? null : Js.obj().put("size", f.size()).put("ticket", ticket(who, id, false));
    }

    // ------------------------------------------------------------------ over HTTP

    @Override
    public void route(HttpExchange x, String[] p) throws IOException, Refused {
        boolean put = x.getRequestMethod().equals("PUT");
        if (p.length != 3 || !p[1].equals("files") || !KeyFormat.isId(p[2]) || !put && !x.getRequestMethod().equals("GET")) {
            throw new Refused(404, "not_found");
        }
        String h = x.getRequestHeaders().getFirst("Authorization");
        if (h == null || !h.startsWith("Bearer ")) {
            throw new Refused(401, "invalid_ticket");
        }
        StoredFile f;
        String who;
        synchronized (hub) {
            // valid once
            Ticket t = tickets.remove(RestApi.sha256(h.substring(7)));
            if (t == null || t.until < System.currentTimeMillis() || !t.file.equals(p[2]) || t.upload != put) {
                throw new Refused(401, "invalid_ticket");
            }
            f = (put ? expected : files).get(p[2]);
            who = t.who;
        }
        RestApi.found(f);
        if (!begin(who)) {
            if (put) {
                failed(f);
            }
            throw new Refused(503, "busy");
        }
        Deadline end = new Deadline(f.size());
        try {
            if (put) {
                receive(x, f);
            } else {
                send(x, f);
            }
        } finally {
            end.over();
            running.computeIfPresent(who, (k, n) -> n > 1 ? n - 1 : null);
            transfers.release();
        }
    }

    /** Transfers that are going on. */
    int transfers() {
        return TRANSFERS - transfers.availablePermits();
    }

    /** Takes a place for a transfer of this account, if there is one. */
    private boolean begin(String who) {
        if (!transfers.tryAcquire()) {
            return false;
        }
        if (running.merge(who, 1, Integer::sum) > TRANSFERS_EACH) {
            running.computeIfPresent(who, (k, n) -> n - 1);
            transfers.release();
            return false;
        }
        return true;
    }

    /** Ends the connection of this thread when it takes longer than anybody needs: a byte now and then would keep its place. */
    private final class Deadline {
        private final Thread transfer = Thread.currentThread();
        private final Future<?> alarm;
        private boolean done;

        Deadline(long size) {
            alarm = hub.after(graceMs + size * 1000 / SLOWEST, this::end);
        }

        private synchronized void end() {
            if (!done) {
                transfer.interrupt(); // whatever it reads or writes is closed by that
            }
        }

        synchronized void over() {
            done = true;
            alarm.cancel(false);
        }
    }

    private void receive(HttpExchange x, StoredFile f) throws IOException, Refused {
        boolean done = false;
        Path target = path(f.id());
        Path tmp = target.resolveSibling(f.id() + ".tmp");
        try {
            Files.createDirectories(target.getParent());
            MessageDigest d = RestApi.digest();
            long size = 0;
            try (InputStream in = x.getRequestBody(); OutputStream out = Files.newOutputStream(tmp)) {
                byte[] buf = new byte[1 << 16];
                for (int n; (n = in.read(buf)) > 0; ) {
                    size += n;
                    if (size > f.size()) {
                        throw new Refused(413, "too_large");
                    }
                    d.update(buf, 0, n);
                    out.write(buf, 0, n);
                }
            }
            if (size != f.size() || !MessageDigest.isEqual(d.digest(), f.hash())) {
                throw new Refused(400, "checksum_mismatch");
            }
            Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            CompletableFuture<Void> stored = new CompletableFuture<>();
            synchronized (hub) {
                if (expected.remove(f.id()) == null) {
                    trash.add(f.id()); // the account was deleted meanwhile, or it took too long
                    throw new Refused(404, "not_found");
                }
                total += f.size();
                replace(f);
                hub.whenStored(() -> stored.complete(null));
            }
            done = true;
            stored.get(20, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new Refused(503, "busy");
        } catch (ExecutionException | TimeoutException e) {
            throw new Refused(503, "store_unavailable"); // it is written later; without a message nobody asks for it
        } finally {
            Files.deleteIfExists(tmp);
            if (!done) {
                failed(f);
            }
        }
        x.sendResponseHeaders(204, -1);
    }

    /** An upload that came to nothing does not count for the day. */
    private void failed(StoredFile f) {
        synchronized (hub) {
            expected.remove(f.id());
            ArrayDeque<Use> q = up.get(f.owner());
            if (q != null) {
                q.removeFirstOccurrence(new Use(f.created(), f.size()));
            }
        }
    }

    private void send(HttpExchange x, StoredFile f) throws IOException, Refused {
        try (InputStream in = Files.newInputStream(path(f.id()))) {
            x.getResponseHeaders().set("Content-Type", "application/octet-stream");
            x.getResponseHeaders().set("Cache-Control", "no-store");
            x.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
            x.sendResponseHeaders(200, f.size());
            in.transferTo(x.getResponseBody());
        } catch (NoSuchFileException e) {
            throw new Refused(404, "not_found");
        }
    }

    // ------------------------------------------------------------------ regularly

    /** Every minute, off the lock. Must not throw, or the timer stops. */
    void clean() {
        if (dir == null) {
            return;
        }
        try {
            List<String> gone;
            long now = System.currentTimeMillis();
            synchronized (hub) {
                tickets.values().removeIf(t -> t.until < now);
                // twice the time: one that started late may still run
                expected.values().stream().filter(f -> f.created() + 2 * ticketMs < now).toList().forEach(this::failed);
                files.values().stream().filter(f -> f.expires() <= now).toList().forEach(this::remove);
                for (Map<String, ArrayDeque<Use>> used : List.of(up, down)) {
                    used.values().removeIf(q -> q.isEmpty() || now - q.peekLast().at > DAY);
                }
                gone = new ArrayList<>(trash);
                trash.clear();
            }
            for (String id : gone) {
                Files.deleteIfExists(path(id));
            }
            look();
        } catch (IOException | RuntimeException e) {
            // what is left goes with the next start
            Log.warn("Removing files failed: " + e.getClass().getName());
        }
    }

    /** What a report needs stays, without the name of the account. */
    void forgetAccount(String uuid) {
        expected.values().removeIf(f -> uuid.equals(f.owner()));
        up.remove(uuid);
        down.remove(uuid);
        for (StoredFile f : files.values().stream().filter(f -> uuid.equals(f.owner())).toList()) {
            if (f.held()) {
                replace(new StoredFile(f.id(), null, f.size(), f.hash(), f.created(), f.expires(), true));
            } else {
                remove(f);
            }
        }
    }

    JsonArray export(String uuid) {
        return Js.array(files.values().stream().filter(f -> uuid.equals(f.owner())).sorted((a, b) -> Long.compare(a.created(), b.created())).toList(),
                f -> Js.obj().put("id", f.id()).put("size", f.size()).put("created", f.created()).put("expires", f.expires()).json());
    }
}
