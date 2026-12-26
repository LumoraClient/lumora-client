package dev.lumora.social.server;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import dev.lumora.social.Rules;
import dev.lumora.social.model.Profile;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.sql.SQLException;
import java.util.Base64;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Pattern;

/**
 * The release API ({@code /api/v1}, docs/BUILD_UPDATES.md): which builds exist, their signed manifests and files, the
 * versions of the launcher itself and the addon store (docs/ADDON_STORE.md). It listens only on the local address, nginx in front adds TLS. Every request for a snapshot checks the role in the
 * database, so a role that was taken away counts at once and nothing the launcher claims matters.
 *
 * <p>Tokens are 256 random bits and exist here only as SHA-256; neither they nor request headers are ever logged.
 */
final class ReleaseService implements AutoCloseable {
    private static final long SESSION_MS = 3_600_000;
    private static final long CHALLENGE_MS = 120_000;
    private static final int MAX_JSON = 4 << 20;
    private static final long MAX_FILE = 512L << 20;
    private static final int CHALLENGES_PER_MINUTE = 20;
    private static final int MAX_CHALLENGES = 20_000;
    /** How long a file waits for its build. */
    static final long UNUSED_MS = 24 * 3_600_000L;
    private static final String SUMS = "SHA256SUMS.txt";
    private static final Pattern VERSION = Pattern.compile("[0-9][A-Za-z0-9.-]{0,39}");
    private static final SecureRandom RANDOM = new SecureRandom();

    /** Signed-in account or pipeline token of a request. */
    private record Caller(String uuid, String name, Set<String> permissions) {
        boolean may(String permission) {
            return permissions.contains(permission);
        }
    }

    private record Challenge(String name, long expires) {
    }

    private record Session(String uuid, String name, long expires) {
    }

    private record Window(long minute, int count) {
    }

    /** Ends the request with this status. */
    private static final class Refused extends Exception {
        final int status;

        Refused(int status, String code) {
            super(code, null, false, false);
            this.status = status;
        }
    }

    private final HttpServer http;
    private final ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor();
    private final ReleaseStore store;
    private final Path files;
    private final Map<String, PublicKey> keys;
    private final Hub.Verifier verifier;
    private final boolean dev;
    private final Map<String, Challenge> challenges = new ConcurrentHashMap<>();
    private final Map<String, Session> sessions = new ConcurrentHashMap<>();
    private final Map<String, Window> attempts = new ConcurrentHashMap<>();
    /** Held while files appear or disappear together with their row in the database. */
    private final Object disk = new Object();

    /**
     * @param keys public key per channel; a channel without one accepts no builds
     * @param dev  no Mojang check (tests, only on a loopback address)
     */
    ReleaseService(InetSocketAddress bind, ReleaseStore store, Path files, Map<String, PublicKey> keys, Hub.Verifier verifier, boolean dev) throws IOException {
        if (!bind.getAddress().isLoopbackAddress()) {
            throw new IllegalArgumentException("The release service only listens on a local address, behind a proxy with TLS");
        }
        this.store = store;
        this.files = Files.createDirectories(files);
        this.keys = Map.copyOf(keys);
        this.verifier = verifier;
        this.dev = dev;
        http = HttpServer.create(bind, 0);
        http.setExecutor(pool);
        http.createContext("/", this::handle);
        http.start();
        cleanUp();
    }

    int port() {
        return http.getAddress().getPort();
    }

    @Override
    public void close() {
        http.stop(1);
        pool.close();
        store.close();
    }

    private void handle(HttpExchange x) throws IOException {
        try (x) {
            try {
                route(x);
            } catch (Refused e) {
                JsonObject o = new JsonObject();
                o.addProperty("error", e.getMessage());
                json(x, e.status, o);
            } catch (SQLException e) {
                Log.warn("Releases: database: " + e.getMessage());
                x.sendResponseHeaders(503, -1);
            } catch (RuntimeException e) {
                Log.warn("Releases: " + x.getRequestMethod() + " failed: " + e);
                x.sendResponseHeaders(500, -1);
            }
        }
    }

    private void route(HttpExchange x) throws IOException, SQLException, Refused {
        String path = x.getRequestURI().getRawPath();
        if (!path.startsWith("/api/v1/")) {
            throw new Refused(404, "not_found");
        }
        String[] p = path.substring("/api/v1/".length()).split("/", -1);
        String route = x.getRequestMethod() + " " + p[0] + "/" + p.length;
        switch (route) {
            case "GET channels/1" -> channels(x);
            case "GET channels/3" -> {
                if (!p[2].equals("latest")) {
                    throw new Refused(404, "not_found");
                }
                read(x, p[1]);
                json(x, 200, found(store.latest(p[1])));
            }
            case "GET builds/1" -> {
                String query = x.getRequestURI().getRawQuery();
                String channel = query != null && query.startsWith("channel=") ? query.substring(8) : "production";
                Caller c = read(x, channel);
                JsonObject o = new JsonObject();
                o.add("builds", store.builds(channel, c.may(ReleaseStore.MANAGE)));
                json(x, 200, o);
            }
            case "GET builds/3" -> {
                Caller c = read(x, p[1]);
                json(x, 200, found(store.build(p[1], p[2], c.may(ReleaseStore.MANAGE))));
            }
            case "GET builds/4" -> {
                if (!p[3].equals("manifest")) {
                    throw new Refused(404, "not_found");
                }
                Caller c = read(x, p[1]);
                ReleaseStore.Signed m = found(store.manifest(p[1], p[2], c.may(ReleaseStore.MANAGE)));
                JsonObject o = new JsonObject();
                o.addProperty("manifest", Base64.getEncoder().encodeToString(m.manifest()));
                o.addProperty("signature", m.signature());
                json(x, 200, o);
            }
            case "GET files/2" -> file(x, p[1]);
            case "GET launcher/1" -> {
                JsonObject o = new JsonObject();
                o.add("releases", store.launchers(caller(x).may(ReleaseStore.MANAGE)));
                json(x, 200, o);
            }
            case "GET launcher/3" -> launcherFile(x, p[1], p[2]);
            case "GET addons/1" -> addons(x);
            case "GET addons/3" -> {
                if (!p[2].equals("icon")) {
                    throw new Refused(404, "not_found");
                }
                send(x, found(store.addonIcon(p[1])), false);
            }
            case "GET addons/4" -> {
                if (!p[3].equals("file")) {
                    throw new Refused(404, "not_found");
                }
                // a resumed download was counted when it began
                send(x, found(store.addonFile(p[1], p[2], x.getRequestHeaders().getFirst("Range") == null)), false);
            }
            case "POST session/2" -> {
                if (!p[1].equals("challenge")) {
                    throw new Refused(404, "not_found");
                }
                challenge(x);
            }
            case "POST session/1" -> session(x);
            default -> {
                if (!p[0].equals("admin")) {
                    throw new Refused(404, "not_found");
                }
                admin(x, p);
            }
        }
    }

    // ---------------------------------------------------------------- sign-in

    /** The random server id the account joins at Mojang, as on an online-mode server (see {@link Hub}). */
    private void challenge(HttpExchange x) throws IOException, Refused {
        long now = System.currentTimeMillis();
        String name = text(body(x), "name");
        if (!Rules.validName(name)) {
            throw new Refused(400, "invalid_name");
        }
        String real = x.getRequestHeaders().getFirst("X-Real-IP");
        String ip = real != null ? real : x.getRemoteAddress().getAddress().getHostAddress();
        challenges.values().removeIf(c -> c.expires < now);
        attempts.values().removeIf(w -> w.minute != now / 60_000);
        Window w = attempts.merge(ip, new Window(now / 60_000, 1), (a, b) -> a.minute == b.minute ? new Window(a.minute, a.count + 1) : b);
        if (w.count > CHALLENGES_PER_MINUTE || challenges.size() >= MAX_CHALLENGES) {
            throw new Refused(429, "too_many_requests");
        }
        String id = random(32); // 64 characters: never the hash of a Minecraft server, see Hub
        challenges.put(id, new Challenge(name, now + CHALLENGE_MS));
        JsonObject o = new JsonObject();
        o.addProperty("serverId", id);
        json(x, 200, o);
    }

    private void session(HttpExchange x) throws IOException, SQLException, Refused {
        long now = System.currentTimeMillis();
        JsonObject b = body(x);
        String serverId = text(b, "serverId");
        Challenge c = challenges.remove(serverId); // valid once
        if (c == null || c.expires < now) {
            throw new Refused(401, "unknown_challenge");
        }
        Profile p;
        if (dev) {
            String uuid = Rules.uuid(text(b, "uuid"));
            p = uuid == null ? null : new Profile(uuid, c.name);
        } else {
            try {
                p = verifier.verify(c.name, serverId);
            } catch (IOException e) {
                Log.warn("Releases: Mojang check failed: " + e.getMessage());
                throw new Refused(502, "mojang_unreachable");
            }
        }
        if (p == null) {
            throw new Refused(401, "not_joined");
        }
        String token = random(32);
        sessions.values().removeIf(s -> s.expires < now);
        sessions.put(sha256(token), new Session(p.uuid, p.name, now + SESSION_MS));
        String role = store.role(p.uuid);
        JsonObject o = new JsonObject();
        o.addProperty("token", token);
        o.addProperty("expiresIn", SESSION_MS / 1000);
        o.addProperty("role", role);
        JsonArray perms = new JsonArray();
        store.permissions(role).stream().sorted().forEach(perms::add);
        o.add("permissions", perms);
        json(x, 200, o);
    }

    private Caller caller(HttpExchange x) throws SQLException, Refused {
        String h = x.getRequestHeaders().getFirst("Authorization");
        if (h == null) {
            return new Caller(null, "anonymous", Set.of());
        }
        if (!h.startsWith("Bearer ")) {
            throw new Refused(401, "invalid_token");
        }
        String hash = sha256(h.substring(7));
        long now = System.currentTimeMillis();
        Session s = sessions.get(hash);
        if (s != null && s.expires > now) {
            return new Caller(s.uuid, s.name, store.permissions(store.role(s.uuid)));
        }
        String[] t = store.token(hash, now);
        if (t == null) {
            throw new Refused(401, "invalid_token");
        }
        // whoever manages builds also uploads them and reads snapshots (to promote one)
        return new Caller(null, "token " + t[0], t[1].equals(ReleaseStore.MANAGE)
                ? Set.of(ReleaseStore.MANAGE, ReleaseStore.UPLOAD, ReleaseStore.SNAPSHOT_ACCESS) : Set.of(t[1]));
    }

    private Caller need(HttpExchange x, String permission) throws SQLException, Refused {
        Caller c = caller(x);
        if (!c.may(permission)) {
            throw new Refused(c.uuid == null && c.permissions.isEmpty() ? 401 : 403, "not_allowed");
        }
        return c;
    }

    /** The caller, if they may read this channel. */
    private Caller read(HttpExchange x, String channel) throws SQLException, Refused {
        return switch (channel) {
            case "production" -> caller(x);
            case "snapshot" -> need(x, ReleaseStore.SNAPSHOT_ACCESS);
            default -> throw new Refused(404, "not_found");
        };
    }

    // ---------------------------------------------------------------- reading

    private void channels(HttpExchange x) throws IOException, SQLException, Refused {
        Caller c = caller(x);
        JsonArray list = new JsonArray();
        for (String id : new String[]{"production", "snapshot"}) {
            if (id.equals("production") || c.may(ReleaseStore.SNAPSHOT_ACCESS)) {
                JsonObject o = new JsonObject();
                o.addProperty("id", id);
                o.add("latest", store.latest(id));
                list.add(o);
            }
        }
        JsonObject o = new JsonObject();
        o.add("channels", list);
        json(x, 200, o);
    }

    private Path path(String sha256) {
        return files.resolve(sha256.substring(0, 2)).resolve(sha256);
    }

    private void file(HttpExchange x, String sha256) throws IOException, SQLException, Refused {
        if (!ReleaseManifest.SHA256.matcher(sha256).matches()) {
            throw new Refused(404, "not_found");
        }
        Set<String> in = store.channelsOf(sha256);
        if (!in.contains("production")) {
            Caller c = caller(x);
            if (!(in.contains("snapshot") && c.may(ReleaseStore.SNAPSHOT_ACCESS)) && !c.may(ReleaseStore.MANAGE)) {
                // the same answer whether the file exists or not
                throw new Refused(403, "not_allowed");
            }
        }
        send(x, sha256, in.contains("production"));
    }

    /** A file of a launcher version, under the same names as on its GitHub release. */
    private void launcherFile(HttpExchange x, String version, String name) throws IOException, SQLException, Refused {
        boolean all = caller(x).may(ReleaseStore.MANAGE);
        if (name.equals(SUMS) || name.equals(SUMS + ".sig")) {
            ReleaseStore.Signed s = found(store.launcherSums(version, all));
            byte[] b = name.equals(SUMS) ? s.manifest() : s.signature().getBytes(StandardCharsets.UTF_8);
            x.getResponseHeaders().set("Content-Type", "text/plain; charset=utf-8");
            x.getResponseHeaders().set("Cache-Control", "no-store");
            x.sendResponseHeaders(200, b.length);
            x.getResponseBody().write(b);
            return;
        }
        send(x, found(store.launcherFile(version, name, all)), false);
    }

    /** The addon store. Clients ask often: without a change the answer is only a status. */
    private void addons(HttpExchange x) throws IOException, SQLException, Refused {
        JsonObject o = new JsonObject();
        o.add("addons", store.addons(caller(x).may(ReleaseStore.MANAGE)));
        JsonObject same = o.deepCopy(); // a download alone is no reason for everybody to fetch the list again
        same.getAsJsonArray("addons").forEach(a -> a.getAsJsonObject().remove("downloads"));
        String tag = '"' + sha256(same.toString()).substring(0, 32) + '"';
        x.getResponseHeaders().set("ETag", tag);
        String known = x.getRequestHeaders().getFirst("If-None-Match");
        if (known != null && (known.startsWith("W/") ? known.substring(2) : known).equals(tag)) {
            x.sendResponseHeaders(304, -1);
            return;
        }
        json(x, 200, o);
    }

    private void send(HttpExchange x, String sha256, boolean everyone) throws IOException, Refused {
        Path f = path(sha256);
        if (!Files.isRegularFile(f)) {
            throw new Refused(404, "not_found");
        }
        long size = Files.size(f);
        long from = 0;
        String range = x.getRequestHeaders().getFirst("Range");
        if (range != null && range.matches("bytes=\\d{1,15}-")) {
            from = Long.parseLong(range.substring(6, range.length() - 1));
            if (from >= size) {
                x.getResponseHeaders().set("Content-Range", "bytes */" + size);
                throw new Refused(416, "range");
            }
        }
        var h = x.getResponseHeaders();
        h.set("Content-Type", "application/octet-stream");
        h.set("Accept-Ranges", "bytes");
        h.set("Cache-Control", everyone ? "public, max-age=31536000, immutable" : "private, no-store");
        if (from > 0) {
            h.set("Content-Range", "bytes " + from + "-" + (size - 1) + "/" + size);
        }
        x.sendResponseHeaders(from > 0 ? 206 : 200, size - from);
        try (FileChannel c = FileChannel.open(f)) {
            c.position(from);
            Channels.newInputStream(c).transferTo(x.getResponseBody());
        }
    }

    // ---------------------------------------------------------------- publishing

    private void admin(HttpExchange x, String[] p) throws IOException, SQLException, Refused {
        String m = x.getRequestMethod();
        if (m.equals("PUT") && p.length == 3 && p[1].equals("files")) {
            need(x, ReleaseStore.UPLOAD);
            upload(x, p[2]);
        } else if (m.equals("POST") && p.length == 3 && p[1].equals("files") && p[2].equals("missing")) {
            need(x, ReleaseStore.UPLOAD);
            missing(x);
        } else if (m.equals("POST") && p.length == 2 && p[1].equals("builds")) {
            register(x, need(x, ReleaseStore.UPLOAD));
        } else if (m.equals("GET") && p.length == 2 && p[1].equals("snapshot")) {
            need(x, ReleaseStore.UPLOAD); // only the id: the pipeline may not read the build
            JsonObject o = new JsonObject();
            o.addProperty("buildId", store.openSnapshot());
            json(x, 200, o);
        } else if (m.equals("POST") && p.length == 2 && p[1].equals("launcher")) {
            registerLauncher(x, need(x, ReleaseStore.UPLOAD));
        } else if (m.equals("POST") && p.length == 4 && p[1].equals("launcher") && p[3].equals("status")) {
            Caller c = need(x, ReleaseStore.MANAGE);
            String s = text(body(x), "status");
            if (!s.equals("active") && !s.equals("withdrawn")) {
                throw new Refused(400, "invalid_status");
            }
            if (!store.setLauncherStatus(p[2], s, c.uuid, c.name)) {
                throw new Refused(404, "not_found");
            }
            Log.info("Releases: launcher " + p[2] + " is now " + s + ", by " + c.name);
            x.sendResponseHeaders(204, -1);
        } else if (m.equals("POST") && p.length == 2 && p[1].equals("addons")) {
            // live at once and in everybody's game: not for the token of the build pipeline
            publishAddon(x, need(x, ReleaseStore.MANAGE));
        } else if (m.equals("POST") && p.length == 5 && p[1].equals("addons") && p[4].equals("status")) {
            Caller c = need(x, ReleaseStore.MANAGE);
            String s = text(body(x), "status");
            if (!s.equals("active") && !s.equals("withdrawn")) {
                throw new Refused(400, "invalid_status");
            }
            if (!store.setAddonStatus(p[2], p[3], s, c.uuid, c.name)) {
                throw new Refused(404, "not_found");
            }
            Log.info("Addons: " + p[2] + "/" + p[3] + " is now " + s + ", by " + c.name);
            x.sendResponseHeaders(204, -1);
        } else if (m.equals("POST") && p.length == 5 && p[1].equals("builds")) {
            Caller c = need(x, ReleaseStore.MANAGE);
            JsonObject b = body(x);
            boolean ok = switch (p[4]) {
                case "status" -> {
                    String s = text(b, "status");
                    if (!ReleaseStore.STATUS.contains(s)) {
                        throw new Refused(400, "invalid_status");
                    }
                    yield store.setStatus(p[2], p[3], s, c.uuid, c.name);
                }
                case "recommend" -> store.recommend(p[2], p[3], c.uuid, c.name);
                case "texts" -> store.setTexts(p[2], p[3], texts(b), c.uuid, c.name);
                default -> false;
            };
            if (!ok) {
                throw new Refused(404, "not_found");
            }
            Log.info("Releases: " + p[4] + " of " + p[2] + "/" + p[3] + " changed by " + c.name);
            if (p[4].equals("status")) {
                cleanUp();
            }
            json(x, 200, found(store.build(p[2], p[3], true)));
        } else {
            throw new Refused(404, "not_found");
        }
    }

    private void upload(HttpExchange x, String sha256) throws IOException, SQLException, Refused {
        if (!ReleaseManifest.SHA256.matcher(sha256).matches()) {
            throw new Refused(400, "invalid_hash");
        }
        Path target = path(sha256);
        if (store.fileSize(sha256) < 0 || !Files.isRegularFile(target)) {
            Files.createDirectories(target.getParent());
            Path tmp = Files.createTempFile(target.getParent(), "upload", ".tmp");
            try {
                MessageDigest d = digest();
                long size = 0;
                try (InputStream in = x.getRequestBody(); OutputStream out = Files.newOutputStream(tmp)) {
                    byte[] buf = new byte[1 << 16];
                    for (int n; (n = in.read(buf)) > 0; ) {
                        size += n;
                        if (size > MAX_FILE) {
                            throw new Refused(413, "too_large");
                        }
                        d.update(buf, 0, n);
                        out.write(buf, 0, n);
                    }
                }
                if (size == 0 || !HexFormat.of().formatHex(d.digest()).equals(sha256)) {
                    throw new Refused(400, "checksum_mismatch");
                }
                synchronized (disk) {
                    Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                    store.addFile(sha256, size);
                }
            } finally {
                Files.deleteIfExists(tmp);
            }
        }
        x.sendResponseHeaders(204, -1);
    }

    /** Which of these files the server does not have yet, so that only those are uploaded. */
    private void missing(HttpExchange x) throws IOException, SQLException, Refused {
        JsonElement asked = body(x).get("sha256");
        if (asked == null || !asked.isJsonArray() || asked.getAsJsonArray().size() > 4096) {
            throw new Refused(400, "invalid_request");
        }
        JsonArray out = new JsonArray();
        for (JsonElement e : asked.getAsJsonArray()) {
            String sha = e.isJsonPrimitive() ? e.getAsString() : "";
            if (!ReleaseManifest.SHA256.matcher(sha).matches()) {
                throw new Refused(400, "invalid_hash");
            }
            synchronized (disk) {
                long size = store.fileSize(sha);
                if (size < 0 || !Files.isRegularFile(path(sha))) {
                    out.add(sha);
                } else {
                    store.addFile(sha, size); // its build comes next: the clean-up leaves it alone
                }
            }
        }
        JsonObject o = new JsonObject();
        o.add("missing", out);
        json(x, 200, o);
    }

    /** Snapshots are available at once; production builds start as a draft and need someone who may release them. */
    private void register(HttpExchange x, Caller c) throws IOException, SQLException, Refused {
        JsonObject b = body(x);
        byte[] bytes;
        ReleaseManifest m;
        String signature = text(b, "signature");
        try {
            bytes = Base64.getDecoder().decode(text(b, "manifest"));
            m = new ReleaseManifest(bytes);
        } catch (IllegalArgumentException e) {
            throw new Refused(400, "invalid_manifest: " + e.getMessage());
        }
        PublicKey key = keys.get(m.channel);
        if (key == null || !ReleaseManifest.signed(bytes, signature, key)) {
            throw new Refused(400, "invalid_signature");
        }
        String status = m.channel.equals("snapshot") ? "active" : "draft";
        switch (store.register(m, bytes, signature.strip(), status, texts(b), c.uuid, c.name)) {
            case NEW -> {
                Log.info("Releases: " + m.channel + "/" + m.buildId + " registered by " + c.name + " (" + status + ")");
                cleanUp();
            }
            case SAME -> { }
            case SUPERSEDED -> {
                Log.info("Releases: " + m.channel + "/" + m.buildId + " not registered, a newer one is there");
                JsonObject o = new JsonObject();
                o.addProperty("buildId", m.buildId);
                o.addProperty("status", "superseded");
                json(x, 200, o);
                return;
            }
            case CONFLICT -> throw new Refused(409, "build_exists");
            // a new one may start when the version of the open one is released
            case SNAPSHOT_OPEN -> throw new Refused(409, "snapshot_open");
            case FILE_MISSING -> throw new Refused(409, "file_missing");
        }
        json(x, 200, found(store.build(m.channel, m.buildId, true)));
    }

    /**
     * A version of the launcher: the list of checksums with the signature of the release key, as on GitHub, and which
     * of the listed files are here. It starts as a draft.
     */
    private void registerLauncher(HttpExchange x, Caller c) throws IOException, SQLException, Refused {
        JsonObject b = body(x);
        String version = text(b, "version");
        String signature = text(b, "signature").strip();
        String notes = b.has("notes") ? text(b, "notes") : "";
        byte[] sums;
        try {
            sums = Base64.getDecoder().decode(text(b, "sums"));
        } catch (IllegalArgumentException e) {
            throw new Refused(400, "invalid_sums");
        }
        if (!VERSION.matcher(version).matches() || notes.length() > 20_000) {
            throw new Refused(400, "invalid_request");
        }
        PublicKey key = keys.get("production");
        if (key == null || !ReleaseManifest.signed(sums, signature, key)) {
            throw new Refused(400, "invalid_signature");
        }
        Map<String, String> listed = new HashMap<>();
        for (String line : new String(sums, StandardCharsets.UTF_8).split("\\R")) {
            String[] f = line.strip().split("\\s+\\*?", 2);
            // the version is part of the names, so a signed list cannot be passed off as another version
            if (f.length == 2 && ReleaseManifest.SHA256.matcher(f[0]).matches()
                    && (f[1].equals("LumoraLauncher-" + version + "-setup.exe") || f[1].equals("LumoraLauncher-" + version + ".dmg"))) {
                listed.put(f[1], f[0]);
            }
        }
        if (listed.isEmpty()) {
            throw new Refused(400, "no_launcher_in_sums");
        }
        boolean prerelease = b.has("prerelease") && b.get("prerelease").getAsBoolean();
        switch (store.registerLauncher(version, prerelease, notes, new ReleaseStore.Signed(sums, signature), listed, c.uuid, c.name)) {
            case NEW -> Log.info("Releases: launcher " + version + " registered by " + c.name + " (draft)");
            case SAME -> { }
            case CONFLICT -> throw new Refused(409, "version_exists");
            case FILE_MISSING -> throw new Refused(409, "file_missing");
        }
        x.sendResponseHeaders(204, -1);
    }

    /**
     * A version of an addon whose jar is already here: a statement about exactly this file, signed with the release key
     * (which is not on this server), so that nobody but its owner can bring code into the players' games.
     */
    private void publishAddon(HttpExchange x, Caller c) throws IOException, SQLException, Refused {
        JsonObject b = body(x);
        String signature = text(b, "signature").strip();
        String notes = b.has("notes") ? text(b, "notes") : null;
        String icon = b.has("icon") ? text(b, "icon") : null;
        byte[] statement;
        try {
            statement = Base64.getDecoder().decode(text(b, "statement"));
        } catch (IllegalArgumentException e) {
            throw new Refused(400, "invalid_statement");
        }
        PublicKey key = keys.get("production");
        if (key == null || !ReleaseManifest.signed(statement, signature, key)) {
            throw new Refused(400, "invalid_signature");
        }
        if (notes != null && notes.length() > 20_000) {
            throw new Refused(400, "too_long");
        }
        JsonObject s;
        try {
            s = JsonParser.parseString(new String(statement, StandardCharsets.UTF_8)).getAsJsonObject();
        } catch (RuntimeException e) {
            throw new Refused(400, "invalid_statement");
        }
        String sha256 = text(s, "sha256");
        if (!text(s, "type").equals("lumora-addon") || !ReleaseManifest.SHA256.matcher(sha256).matches()) {
            throw new Refused(400, "invalid_statement");
        }
        if (icon != null && !ReleaseManifest.SHA256.matcher(icon).matches()) {
            throw new Refused(400, "invalid_icon");
        }
        JsonObject d;
        ReleaseStore.Registered r;
        synchronized (disk) { // the clean-up does not take the files away in between
            Path jar = path(sha256);
            if (!Files.isRegularFile(jar) || icon != null && !Files.isRegularFile(path(icon))) {
                throw new Refused(409, "file_missing");
            }
            try {
                d = AddonJar.read(jar);
            } catch (IllegalArgumentException e) {
                throw new Refused(400, "invalid_addon: " + e.getMessage());
            }
            if (!text(s, "id").equals(text(d, "id")) || !text(s, "version").equals(text(d, "version"))
                    || !text(s, "size").equals(Long.toString(Files.size(jar)))) {
                throw new Refused(400, "statement_mismatch");
            }
            if (icon != null && !AddonJar.icon(path(icon))) {
                throw new Refused(400, "invalid_icon");
            }
            r = store.publishAddon(d, sha256, new ReleaseStore.Signed(statement, signature), notes, icon, c.uuid, c.name);
        }
        switch (r) {
            case NEW -> Log.info("Addons: " + text(d, "id") + "/" + text(d, "version") + " published by " + c.name);
            case SAME -> { }
            case CONFLICT -> throw new Refused(409, "version_exists");
            case FILE_MISSING -> throw new Refused(409, "file_missing");
        }
        x.sendResponseHeaders(204, -1);
    }

    /** Files nothing uses any more, at the start and after every new or released build. */
    private void cleanUp() {
        try {
            int files = 0;
            synchronized (disk) {
                for (String sha256 : store.cleanUp(System.currentTimeMillis() - UNUSED_MS)) {
                    if (Files.deleteIfExists(path(sha256))) {
                        files++;
                    }
                }
            }
            if (files > 0) {
                Log.info("Releases: " + files + " unused files deleted");
            }
        } catch (SQLException | IOException e) {
            Log.warn("Releases: clean-up: " + e.getMessage());
        }
    }

    /** Only the known text fields, checked. */
    private static JsonObject texts(JsonObject b) throws Refused {
        JsonObject o = new JsonObject();
        for (String k : new String[]{"description", "notes"}) {
            if (b.has(k)) {
                String v = text(b, k);
                if (v.length() > 20_000) {
                    throw new Refused(400, "too_long");
                }
                o.addProperty(k, v);
            }
        }
        if (b.has("knownBugs")) {
            JsonArray bugs = new JsonArray();
            if (!b.get("knownBugs").isJsonArray() || b.getAsJsonArray("knownBugs").size() > 100) {
                throw new Refused(400, "invalid_request");
            }
            for (JsonElement e : b.getAsJsonArray("knownBugs")) {
                if (!e.isJsonPrimitive() || e.getAsString().length() > 500) {
                    throw new Refused(400, "invalid_request");
                }
                bugs.add(e.getAsString());
            }
            o.add("knownBugs", bugs);
        }
        return o;
    }

    // ---------------------------------------------------------------- helpers

    private static <T> T found(T t) throws Refused {
        if (t == null) {
            throw new Refused(404, "not_found");
        }
        return t;
    }

    private static JsonObject body(HttpExchange x) throws IOException, Refused {
        byte[] b = x.getRequestBody().readNBytes(MAX_JSON + 1);
        if (b.length > MAX_JSON) {
            throw new Refused(413, "too_large");
        }
        try {
            return b.length == 0 ? new JsonObject() : JsonParser.parseString(new String(b, StandardCharsets.UTF_8)).getAsJsonObject();
        } catch (RuntimeException e) {
            throw new Refused(400, "invalid_json");
        }
    }

    private static String text(JsonObject o, String key) throws Refused {
        JsonElement e = o.get(key);
        if (e == null || !e.isJsonPrimitive()) {
            throw new Refused(400, "missing_" + key);
        }
        return e.getAsString();
    }

    private static void json(HttpExchange x, int status, JsonObject o) throws IOException {
        byte[] b = o.toString().getBytes(StandardCharsets.UTF_8);
        x.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        x.getResponseHeaders().set("Cache-Control", "no-store");
        x.sendResponseHeaders(status, b.length);
        x.getResponseBody().write(b);
    }

    static String random(int bytes) {
        byte[] b = new byte[bytes];
        RANDOM.nextBytes(b);
        return HexFormat.of().formatHex(b);
    }

    static String sha256(String text) {
        return HexFormat.of().formatHex(digest().digest(text.getBytes(StandardCharsets.UTF_8)));
    }

    private static MessageDigest digest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
