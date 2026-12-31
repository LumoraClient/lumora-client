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
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.sql.SQLException;
import java.util.HexFormat;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * What all parts of the HTTP API ({@code /api/v1}) share: the connection, the sign-in and who is asking. The parts add
 * their routes with {@link #add}. It listens only on the local address, nginx in front adds TLS.
 *
 * <p>Tokens are 256 random bits and exist here only as SHA-256; neither they nor request headers are ever logged.
 */
final class RestApi implements AutoCloseable {
    private static final String BASE = "/api/v1/";
    private static final long SESSION_MS = 3_600_000;
    private static final long CHALLENGE_MS = 120_000;
    /** For those who may manage builds. */
    private static final int MAX_JSON = 4 << 20;
    /** For everybody else: a name or an ID. Many large ones at once would fill the memory. */
    private static final int MAX_SIGN_IN = 4 << 10;
    /** Requests at once, three times as many as there may be transfers of files. They go when nobody needs them. */
    private static final int THREADS = 400;
    private static final int CHALLENGES_PER_MINUTE = 20;
    private static final int MAX_CHALLENGES = 20_000;
    private static final SecureRandom RANDOM = new SecureRandom();

    /** The routes below one word of the path. */
    @FunctionalInterface
    interface Area {
        /** @param path the parts of the path after {@code /api/v1/}, not decoded */
        void route(HttpExchange x, String[] path) throws IOException, SQLException, Refused;
    }

    /** Signed-in account or pipeline token (no uuid) of a request. */
    record Caller(String uuid, String name, Set<String> permissions) {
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
    static final class Refused extends Exception {
        private static final long serialVersionUID = 1L;
        final int status;
        final transient String[] args;

        Refused(int status, String code, String... args) {
            super(code, null, false, false);
            this.status = status;
            this.args = args;
        }
    }

    private final InetSocketAddress bind;
    private final ReleaseStore store;
    private final Hub.Verifier verifier;
    private final boolean dev;
    private final ExecutorService pool = pool();
    private final Map<String, Area> areas = new ConcurrentHashMap<>();
    private final Map<String, Challenge> challenges = new ConcurrentHashMap<>();
    private final Map<String, Session> sessions = new ConcurrentHashMap<>();
    private final Map<String, Window> attempts = new ConcurrentHashMap<>();
    private HttpServer http;

    /** @param dev no Mojang check (tests, only on a loopback address) */
    RestApi(InetSocketAddress bind, ReleaseStore store, Hub.Verifier verifier, boolean dev) {
        if (!bind.getAddress().isLoopbackAddress()) {
            throw new IllegalArgumentException("The release service only listens on a local address, behind a proxy with TLS");
        }
        this.bind = bind;
        this.store = store;
        this.verifier = verifier;
        this.dev = dev;
        add("session", this::signIn);
    }

    /**
     * Not virtual threads: the HTTP server of Java waits for clients inside of "synchronized", and up to Java 23 that keeps
     * the processor from every other virtual thread. A few slow transfers would stop the chat for everybody.
     */
    private static ExecutorService pool() {
        ThreadPoolExecutor p = new ThreadPoolExecutor(THREADS, THREADS, 30, TimeUnit.SECONDS, new LinkedBlockingQueue<>(),
                Thread.ofPlatform().daemon().name("http-", 0).factory());
        p.allowCoreThreadTimeOut(true);
        return p;
    }

    /** @param path the first part of the path, or the first two ({@code admin/social}), which then go before the first alone */
    void add(String path, Area area) {
        areas.put(path, area);
    }

    void start() throws IOException {
        http = HttpServer.create(bind, 0);
        http.setExecutor(pool);
        http.createContext("/", this::handle);
        http.start();
    }

    int port() {
        return http.getAddress().getPort();
    }

    @Override
    public void close() {
        http.stop(1);
        pool.close();
    }

    private void handle(HttpExchange x) throws IOException {
        try (x) {
            try {
                String path = x.getRequestURI().getRawPath();
                if (!path.startsWith(BASE)) {
                    throw new Refused(404, "not_found");
                }
                String[] p = path.substring(BASE.length()).split("/", -1);
                Area area = p.length > 1 ? areas.get(p[0] + "/" + p[1]) : null;
                found(area != null ? area : areas.get(p[0])).route(x, p);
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

    // ---------------------------------------------------------------- sign-in

    private void signIn(HttpExchange x, String[] p) throws IOException, SQLException, Refused {
        boolean post = x.getRequestMethod().equals("POST");
        if (post && p.length == 1) {
            session(x);
        } else if (post && p.length == 2 && p[1].equals("challenge")) {
            challenge(x);
        } else {
            throw new Refused(404, "not_found");
        }
    }

    /** The random server id the account joins at Mojang, as on an online-mode server (see {@link Hub}). */
    private void challenge(HttpExchange x) throws IOException, Refused {
        long now = System.currentTimeMillis();
        String name = text(body(x, MAX_SIGN_IN), "name");
        if (!Rules.validName(name)) {
            throw new Refused(400, "invalid_name");
        }
        InetAddress real = WsServer.realAddress(x.getRequestHeaders().getFirst("X-Real-IP"));
        String ip = WsServer.place(real != null ? real : x.getRemoteAddress().getAddress()).getHostAddress();
        challenges.values().removeIf(c -> c.expires < now);
        attempts.values().removeIf(w -> w.minute != now / 60_000);
        Window w = attempts.merge(ip, new Window(now / 60_000, 1), (a, b) -> a.minute == b.minute ? new Window(a.minute, a.count + 1) : b);
        if (w.count > CHALLENGES_PER_MINUTE || challenges.size() >= MAX_CHALLENGES) {
            throw new Refused(429, "too_many_requests");
        }
        String id = Rules.newLoginId(RANDOM);
        challenges.put(id, new Challenge(name, now + CHALLENGE_MS));
        JsonObject o = new JsonObject();
        o.addProperty("serverId", id);
        json(x, 200, o);
    }

    private void session(HttpExchange x) throws IOException, SQLException, Refused {
        long now = System.currentTimeMillis();
        JsonObject b = body(x, MAX_SIGN_IN);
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

    /** Who is asking, with the permissions of their role at this moment. */
    Caller caller(HttpExchange x) throws SQLException, Refused {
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
            return new Caller(s.uuid, s.name, permissions(s.uuid));
        }
        String[] t = store.token(hash, now);
        if (t == null) {
            throw new Refused(401, "invalid_token");
        }
        // whoever manages builds also uploads them and reads snapshots (to promote one)
        return new Caller(null, "token " + t[0], t[1].equals(ReleaseStore.MANAGE)
                ? Set.of(ReleaseStore.MANAGE, ReleaseStore.UPLOAD, ReleaseStore.SNAPSHOT_ACCESS) : Set.of(t[1]));
    }

    /**
     * The account of this session. Unlike {@link #caller} it does not need the role: a banned account has a session
     * too. A pipeline token is nobody's account.
     */
    String account(HttpExchange x) throws SQLException, Refused {
        String h = x.getRequestHeaders().getFirst("Authorization");
        if (h == null || !h.startsWith("Bearer ")) {
            throw new Refused(401, "invalid_token");
        }
        String hash = sha256(h.substring(7));
        long now = System.currentTimeMillis();
        Session s = sessions.get(hash);
        if (s != null && s.expires > now) {
            return s.uuid;
        }
        throw store.token(hash, now) == null ? new Refused(401, "invalid_token") : new Refused(403, "not_allowed");
    }

    /** What the role of this account may do at this moment; nothing special for a banned or deleted one. */
    Set<String> permissions(String uuid) throws SQLException {
        return store.permissions(store.role(uuid));
    }

    // ---------------------------------------------------------------- helpers

    static <T> T found(T t) throws Refused {
        if (t == null) {
            throw new Refused(404, "not_found");
        }
        return t;
    }

    /** Only once it is clear that the caller may send so much. */
    static JsonObject body(HttpExchange x) throws IOException, Refused {
        return body(x, MAX_JSON);
    }

    private static JsonObject body(HttpExchange x, int max) throws IOException, Refused {
        byte[] b = x.getRequestBody().readNBytes(max + 1);
        if (b.length > max) {
            throw new Refused(413, "too_large");
        }
        try {
            return b.length == 0 ? new JsonObject() : JsonParser.parseString(new String(b, StandardCharsets.UTF_8)).getAsJsonObject();
        } catch (RuntimeException e) {
            throw new Refused(400, "invalid_json");
        }
    }

    static String text(JsonObject o, String key) throws Refused {
        JsonElement e = o.get(key);
        if (e == null || !e.isJsonPrimitive()) {
            throw new Refused(400, "missing_" + key);
        }
        return e.getAsString();
    }

    static void json(HttpExchange x, int status, JsonObject o) throws IOException {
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

    static MessageDigest digest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
