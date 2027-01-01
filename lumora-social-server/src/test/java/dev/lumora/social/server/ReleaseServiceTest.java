package dev.lumora.social.server;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The release API over HTTP on a real PostgreSQL. */
class ReleaseServiceTest {
    private static EmbeddedPostgres pg;
    private static KeyPair production;
    private static KeyPair snapshot;
    private static final AtomicInteger DB = new AtomicInteger();
    private static final HttpClient HTTP = HttpClient.newHttpClient();

    @TempDir
    Path dir;
    private String url;
    private ReleaseStore store;
    private ReleaseService service;

    @BeforeAll
    static void prepare() throws Exception {
        pg = EmbeddedPostgres.builder().start();
        production = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        snapshot = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
    }

    @AfterAll
    static void stop() throws Exception {
        pg.close();
    }

    @BeforeEach
    void start() throws Exception {
        String db = "releases_" + DB.incrementAndGet();
        try (Connection c = pg.getPostgresDatabase().getConnection(); Statement st = c.createStatement()) {
            st.execute("CREATE DATABASE " + db);
        }
        url = pg.getJdbcUrl("postgres", db);
        new PgStore(url, "postgres", null).close();
        store = new ReleaseStore(url, "postgres", null);
        service = new ReleaseService(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), store, dir,
                Map.of("production", production.getPublic(), "snapshot", snapshot.getPublic()), (n, s) -> null, true);
    }

    @AfterEach
    void end() {
        service.close();
    }

    private static String uuid(int n) {
        return String.format("%032x", n);
    }

    private HttpResponse<byte[]> send(String method, String path, String token, byte[] body, String... headers) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + service.port() + "/api/v1/" + path))
                .method(method, body == null ? BodyPublishers.noBody() : BodyPublishers.ofByteArray(body));
        if (token != null) {
            b.header("Authorization", "Bearer " + token);
        }
        if (headers.length > 0) {
            b.headers(headers);
        }
        return HTTP.send(b.build(), HttpResponse.BodyHandlers.ofByteArray());
    }

    private int get(String path, String token) throws Exception {
        return send("GET", path, token, null).statusCode();
    }

    private JsonObject json(HttpResponse<byte[]> r) {
        assertEquals(200, r.statusCode(), () -> new String(r.body(), StandardCharsets.UTF_8));
        return JsonParser.parseString(new String(r.body(), StandardCharsets.UTF_8)).getAsJsonObject();
    }

    private HttpResponse<byte[]> post(String path, String token, JsonObject o) throws Exception {
        return send("POST", path, token, o.toString().getBytes(StandardCharsets.UTF_8));
    }

    private static JsonObject obj(String... kv) {
        JsonObject o = new JsonObject();
        for (int i = 0; i < kv.length; i += 2) {
            o.addProperty(kv[i], kv[i + 1]);
        }
        return o;
    }

    @Test
    void nobodySendsMuchBeforeTheSignIn() throws Exception {
        assertEquals(413, post("session/challenge", null, obj("name", "x".repeat(5000))).statusCode());
        assertEquals(413, post("session", null, obj("serverId", "0".repeat(5000))).statusCode());
        assertEquals(400, post("session/challenge", null, obj("name", "x".repeat(3000))).statusCode());
    }

    /** One network of IPv6 has more addresses than anybody can count. */
    @Test
    void signInsAreCountedForTheNetwork() throws Exception {
        byte[] body = obj("name", "Player1").toString().getBytes(StandardCharsets.UTF_8);
        int limited = 0;
        for (int i = 1; i <= 45; i++) { // more than twice what is allowed: a new minute may begin meanwhile
            if (send("POST", "session/challenge", null, body, "X-Real-IP", "2001:db8:1:2::" + i).statusCode() == 429) {
                limited++;
            }
        }
        assertTrue(limited > 0, "never refused");
        assertEquals(200, send("POST", "session/challenge", null, body, "X-Real-IP", "2001:db8:1:3::1").statusCode());
    }

    /** A signed-in account with this role. */
    private String account(int n, String role) throws Exception {
        try (Connection c = DriverManager.getConnection(url, "postgres", null); Statement st = c.createStatement()) {
            st.execute("INSERT INTO users (uuid, name, first_seen, last_seen) VALUES ('" + uuid(n) + "', 'Player" + n + "', 0, 0) ON CONFLICT DO NOTHING");
        }
        assertTrue(store.setRole(uuid(n), role));
        String id = json(post("session/challenge", null, obj("name", "Player" + n))).get("serverId").getAsString();
        assertTrue(id.matches("0[0-9a-f]{39}"), "cannot be the hash of a Minecraft server");
        JsonObject s = json(post("session", null, obj("serverId", id, "uuid", uuid(n))));
        assertEquals(role, s.get("role").getAsString());
        assertEquals(401, post("session", null, obj("serverId", id, "uuid", uuid(n))).statusCode(), "a challenge counts once");
        return s.get("token").getAsString();
    }

    private String pipeline(String permission) throws Exception {
        String t = ReleaseService.random(32);
        store.saveToken(ReleaseService.sha256(t), permission, permission, 0, Long.MAX_VALUE);
        return t;
    }

    private static byte[] manifest(String channel, String id, long number, String path, byte[] file) {
        return ("{\"manifestVersion\":1,\"channel\":\"" + channel + "\",\"buildId\":\"" + id + "\",\"buildNumber\":" + number
                + ",\"version\":\"1.0\",\"created\":\"2026-12-23T00:00:00Z\",\"dataSchemaVersion\":1,\"files\":[{\"path\":\"" + path
                + "\",\"sha256\":\"" + sha(file) + "\",\"size\":" + file.length + "}]}").getBytes(StandardCharsets.UTF_8);
    }

    private static String sha(byte[] b) {
        return ReleaseService.sha256(new String(b, StandardCharsets.UTF_8));
    }

    private static JsonObject signed(byte[] manifest, KeyPair key) throws Exception {
        Signature s = Signature.getInstance("Ed25519");
        s.initSign(key.getPrivate());
        s.update(manifest);
        return obj("manifest", Base64.getEncoder().encodeToString(manifest), "signature", Base64.getEncoder().encodeToString(s.sign()));
    }

    private HttpResponse<byte[]> publish(String token, String channel, String id, long number, String content) throws Exception {
        byte[] file = content.getBytes(StandardCharsets.UTF_8);
        assertEquals(204, send("PUT", "admin/files/" + sha(file), token, file).statusCode());
        return post("admin/builds", token, signed(manifest(channel, id, number, "a.jar", file), channel.equals("production") ? production : snapshot));
    }

    @Test
    void snapshotsOnlyForGremiumTeamAndFounder() throws Exception {
        json(publish(pipeline(ReleaseStore.UPLOAD), "snapshot", "b401os", 1, "snap"));
        String file = "files/" + sha("snap".getBytes(StandardCharsets.UTF_8));
        List<String> paths = List.of("channels/snapshot/latest", "builds?channel=snapshot", "builds/snapshot/b401os", "builds/snapshot/b401os/manifest", file);
        int n = 1;
        for (String role : List.of("user", "lac_plus", "gremium", "team", "founder")) {
            boolean allowed = !role.equals("user") && !role.equals("lac_plus");
            String token = account(n++, role);
            for (String p : paths) {
                assertEquals(allowed ? 200 : 403, get(p, token), role + " " + p);
            }
            assertEquals(allowed ? 2 : 1, json(send("GET", "channels", token, null)).getAsJsonArray("channels").size());
            assertEquals(role.equals("founder") ? 200 : 403, post("admin/builds/snapshot/b401os/texts", token, obj("notes", "x")).statusCode(), "publishing is another right");
        }
        for (String p : paths) {
            assertTrue(List.of(401, 403).contains(get(p, null)), p);
            assertEquals(p.equals(file) ? 401 : 401, get(p, "made-up"), p);
        }
        // a role that was taken away counts at once
        String team = account(4, "team");
        store.setRole(uuid(4), "user");
        assertEquals(403, get(paths.get(0), team));
    }

    @Test
    void productionNeedsApprovalAndNeverChanges() throws Exception {
        String ci = pipeline(ReleaseStore.UPLOAD);
        String founder = account(1, "founder");
        json(publish(ci, "production", "0.3.3", 33, "three"));
        assertEquals("draft", json(publish(ci, "production", "0.3.3", 33, "three")).get("status").getAsString(), "registering again is harmless");
        assertEquals(409, publish(ci, "production", "0.3.3", 33, "other").statusCode());
        assertEquals(409, publish(ci, "production", "0.3.9", 33, "other").statusCode(), "build number used");
        assertEquals(404, get("channels/production/latest", null));
        assertEquals(404, get("builds/production/0.3.3/manifest", null), "a draft is invisible");
        assertEquals(403, get("files/" + sha("three".getBytes()), null));
        assertEquals(200, get("builds/production/0.3.3/manifest", founder));
        assertEquals(403, post("admin/builds/production/0.3.3/status", ci, obj("status", "active")).statusCode(), "the pipeline cannot release");
        json(post("admin/builds/production/0.3.3/status", founder, obj("status", "active")));
        assertEquals(400, post("admin/builds/production/0.3.3/status", founder, obj("status", "draft")).statusCode());

        json(publish(ci, "production", "0.3.4", 34, "four"));
        json(post("admin/builds/production/0.3.4/status", founder, obj("status", "active")));
        assertEquals("0.3.4", latest());
        // central rollback, and the next release ends it
        json(post("admin/builds/production/0.3.3/recommend", founder, new JsonObject()));
        assertEquals("0.3.3", latest());
        json(publish(ci, "production", "0.3.5", 35, "five"));
        json(post("admin/builds/production/0.3.5/status", founder, obj("status", "active")));
        assertEquals("0.3.5", latest());
        JsonObject texts = obj("notes", "Neu");
        JsonArray bugs = new JsonArray();
        bugs.add("Absturz");
        texts.add("knownBugs", bugs);
        json(post("admin/builds/production/0.3.5/texts", founder, texts));
        json(post("admin/builds/production/0.3.5/status", founder, obj("status", "blocked")));
        assertEquals("0.3.4", latest());
        JsonObject b = json(send("GET", "builds?channel=production", null, null)).getAsJsonArray("builds").get(0).getAsJsonObject();
        assertEquals("0.3.5 blocked [\"Absturz\"]", b.get("buildId").getAsString() + " " + b.get("status").getAsString() + " " + b.get("knownBugs"));
        try (Connection c = DriverManager.getConnection(url, "postgres", null); Statement st = c.createStatement();
             ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM audit_logs WHERE action LIKE 'build_%'")) {
            rs.next();
            assertEquals(9, rs.getInt(1), "every change is recorded");
        }
    }

    private String latest() throws Exception {
        return json(send("GET", "channels/production/latest", null, null)).get("buildId").getAsString();
    }

    @Test
    void refusesWrongUploads() throws Exception {
        String ci = pipeline(ReleaseStore.UPLOAD);
        byte[] a = "a".getBytes();
        assertEquals(401, send("PUT", "admin/files/" + sha(a), null, a).statusCode());
        assertEquals(403, send("PUT", "admin/files/" + sha(a), account(1, "team"), a).statusCode());
        assertEquals(400, send("PUT", "admin/files/" + sha(a), ci, "b".getBytes()).statusCode());
        assertEquals(400, send("PUT", "admin/files/..%2f..%2fx", ci, a).statusCode());
        JsonObject ask = JsonParser.parseString("{\"sha256\":[\"" + sha(a) + "\"]}").getAsJsonObject();
        assertEquals(1, json(post("admin/files/missing", ci, ask)).getAsJsonArray("missing").size());
        assertEquals(409, post("admin/builds", ci, signed(manifest("snapshot", "abc12", 1, "a.jar", a), snapshot)).statusCode(), "file not uploaded");
        assertEquals(204, send("PUT", "admin/files/" + sha(a), ci, a).statusCode());
        assertEquals(0, json(post("admin/files/missing", ci, ask)).getAsJsonArray("missing").size());
        assertEquals(400, post("admin/builds", ci, signed(manifest("production", "1.0", 1, "a.jar", a), snapshot)).statusCode(), "snapshot key for production");
        for (String path : List.of("../a.jar", "/a", "C:/a", "a//b", "nul.jar", "a.", ".a")) {
            assertEquals(400, post("admin/builds", ci, signed(manifest("snapshot", "abc12", 1, path, a), snapshot)).statusCode(), path);
        }
        // the name join at Mojang is needed outside of tests
        ReleaseService real = new ReleaseService(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), new ReleaseStore(url, "postgres", null), dir, Map.of(), (n, s) -> null, false);
        ReleaseService dev = service;
        service = real;
        String id = json(post("session/challenge", null, obj("name", "Player1"))).get("serverId").getAsString();
        assertEquals(401, post("session", null, obj("serverId", id, "uuid", uuid(1))).statusCode());
        real.close();
        service = dev;
        assertThrows(IllegalArgumentException.class, () -> new ReleaseService(new InetSocketAddress("0.0.0.0", 0), store, dir, Map.of(), (n, s) -> null, false));
    }

    @Test
    void filesCanBeResumedAndChallengesAreLimited() throws Exception {
        String founder = account(1, "founder");
        json(publish(founder, "production", "1.0", 1, "0123456789"));
        json(post("admin/builds/production/1.0/status", founder, obj("status", "active")));
        String file = "files/" + sha("0123456789".getBytes());
        HttpResponse<byte[]> r = send("GET", file, null, null, "Range", "bytes=4-");
        assertEquals(206, r.statusCode());
        assertEquals("bytes 4-9/10", r.headers().firstValue("Content-Range").orElseThrow());
        assertArrayEquals("456789".getBytes(), r.body());
        assertEquals(416, send("GET", file, null, null, "Range", "bytes=10-").statusCode());
        assertEquals(200, get(file, null));
        boolean limited = false;
        for (int i = 0; i < 45 && !limited; i++) {
            limited = post("session/challenge", null, obj("name", "Player9")).statusCode() == 429;
        }
        assertTrue(limited);
        assertFalse(ReleaseManifest.validId("../x"));
    }

    private static JsonObject launcher(String version, String sums, KeyPair key) throws Exception {
        JsonObject o = signed(sums.getBytes(StandardCharsets.UTF_8), key);
        o.add("sums", o.remove("manifest"));
        o.addProperty("version", version);
        o.addProperty("notes", "Neu");
        return o;
    }

    private String text(String path, String token) throws Exception {
        HttpResponse<byte[]> r = send("GET", path, token, null);
        assertEquals(200, r.statusCode(), path);
        return new String(r.body(), StandardCharsets.UTF_8);
    }

    @Test
    void launcherVersionsNeedTheReleaseKeyAndApproval() throws Exception {
        String ci = pipeline(ReleaseStore.UPLOAD);
        String founder = account(1, "founder");
        byte[] setup = "setup".getBytes();
        String name = "LumoraLauncher-0.4.0-setup.exe";
        String sums = sha(setup) + "  " + name + "\n" + sha("zip".getBytes()) + "  LumoraSocialServer-0.4.0.zip\n";
        assertEquals(409, post("admin/launcher", ci, launcher("0.4.0", sums, production)).statusCode(), "file not uploaded");
        assertEquals(204, send("PUT", "admin/files/" + sha(setup), ci, setup).statusCode());
        assertEquals(401, post("admin/launcher", null, launcher("0.4.0", sums, production)).statusCode());
        assertEquals(403, post("admin/launcher", account(2, "team"), launcher("0.4.0", sums, production)).statusCode());
        assertEquals(400, post("admin/launcher", ci, launcher("0.4.0", sums, snapshot)).statusCode(), "the key of the pipeline");
        assertEquals(400, post("admin/launcher", ci, launcher("0.4.1", sums, production)).statusCode(), "an old list as a new version");
        assertEquals(400, post("admin/launcher", ci, launcher("../0.4.0", sums, production)).statusCode());
        assertEquals(204, post("admin/launcher", ci, launcher("0.4.0", sums, production)).statusCode());
        assertEquals(204, post("admin/launcher", ci, launcher("0.4.0", sums, production)).statusCode(), "a draft can be replaced");

        // nobody sees the draft except who may release it
        assertEquals(0, json(send("GET", "launcher", null, null)).getAsJsonArray("releases").size());
        assertEquals(0, json(send("GET", "launcher", ci, null)).getAsJsonArray("releases").size());
        assertEquals(1, json(send("GET", "launcher", founder, null)).getAsJsonArray("releases").size());
        for (String file : List.of(name, "SHA256SUMS.txt", "SHA256SUMS.txt.sig")) {
            assertEquals(404, get("launcher/0.4.0/" + file, null), file);
        }
        assertEquals(403, post("admin/launcher/0.4.0/status", ci, obj("status", "active")).statusCode());
        assertEquals(404, post("admin/launcher/0.4.9/status", founder, obj("status", "active")).statusCode());
        assertEquals(204, post("admin/launcher/0.4.0/status", founder, obj("status", "active")).statusCode());

        assertEquals("[{\"version\":\"0.4.0\",\"prerelease\":false,\"status\":\"active\",\"notes\":\"Neu\",\"files\":[{\"name\":\"" + name + "\",\"size\":5}]}]",
                json(send("GET", "launcher", null, null)).get("releases").toString());
        assertEquals("setup", text("launcher/0.4.0/" + name, null));
        assertEquals("tup", new String(send("GET", "launcher/0.4.0/" + name, null, null, "Range", "bytes=2-").body()));
        assertEquals(sums, text("launcher/0.4.0/SHA256SUMS.txt", null));
        assertTrue(ReleaseManifest.signed(sums.getBytes(), text("launcher/0.4.0/SHA256SUMS.txt.sig", null), production.getPublic()));
        assertEquals(404, get("launcher/0.4.0/LumoraSocialServer-0.4.0.zip", null), "not a file of the launcher");
        assertEquals(204, post("admin/launcher", ci, launcher("0.4.0", sums, production)).statusCode(), "the same again is harmless");
        assertEquals(409, post("admin/launcher", ci, launcher("0.4.0", sums + "\n", production)).statusCode(), "released: never changes");
        assertEquals(204, post("admin/launcher/0.4.0/status", founder, obj("status", "withdrawn")).statusCode());
        assertEquals(404, get("launcher/0.4.0/" + name, null));
    }

    @Test
    void aLauncherVersionHasFilesForEverySystem() throws Exception {
        String ci = pipeline(ReleaseStore.UPLOAD);
        String founder = account(1, "founder");
        StringBuilder sums = new StringBuilder();
        List<String> names = List.of("LumoraLauncher-0.6.0-setup.exe", "LumoraLauncher-0.6.0.dmg", "LumoraLauncher-0.6.0.AppImage", "LumoraLauncher-0.6.0.deb");
        for (String name : names) {
            byte[] content = name.getBytes();
            assertEquals(204, send("PUT", "admin/files/" + sha(content), ci, content).statusCode());
            sums.append(sha(content)).append("  ").append(name).append('\n');
        }
        sums.append(sha("other".getBytes())).append("  LumoraLauncher-0.6.0.rpm\n");
        assertEquals(204, post("admin/launcher", ci, launcher("0.6.0", sums.toString(), production)).statusCode());
        assertEquals(204, post("admin/launcher/0.6.0/status", founder, obj("status", "active")).statusCode());
        for (String name : names) {
            assertEquals(name, text("launcher/0.6.0/" + name, null));
        }
        assertEquals(404, get("launcher/0.6.0/LumoraLauncher-0.6.0.rpm", null));
    }

    private void sql(String sql) throws Exception {
        try (Connection c = DriverManager.getConnection(url, "postgres", null); Statement st = c.createStatement()) {
            st.execute(sql);
        }
    }

    private boolean onDisk(String content) {
        String sha = sha(content.getBytes(StandardCharsets.UTF_8));
        return java.nio.file.Files.exists(dir.resolve(sha.substring(0, 2)).resolve(sha));
    }

    @Test
    void theOpenSnapshotGoesOnUntilItsVersionIsReleased() throws Exception {
        String ci = pipeline(ReleaseStore.UPLOAD);
        String founder = account(1, "founder");
        assertEquals(403, get("admin/snapshot", account(2, "team")));
        assertTrue(json(send("GET", "admin/snapshot", ci, null)).get("buildId").isJsonNull(), "nothing open yet");
        json(publish(ci, "snapshot", "abc12", 3, "old"));
        json(post("admin/builds/snapshot/abc12/status", founder, obj("status", "blocked")));
        assertEquals("abc12", json(send("GET", "admin/snapshot", ci, null)).get("buildId").getAsString());
        json(publish(ci, "production", "1.0", 1, "shared"));
        byte[] setup = "setup".getBytes();
        assertEquals(204, send("PUT", "admin/files/" + sha(setup), ci, setup).statusCode());
        assertEquals(204, post("admin/launcher", ci, launcher("0.4.0", sha(setup) + "  LumoraLauncher-0.4.0-setup.exe\n", production)).statusCode());
        for (String unused : List.of("waiting", "asked", "never")) {
            assertEquals(204, send("PUT", "admin/files/" + sha(unused.getBytes()), ci, unused.getBytes()).statusCode());
        }
        // everything so far was uploaded two days ago, except one file; the pipeline has just asked for another one
        sql("UPDATE release_files SET added = added - 172800000 WHERE sha256 <> '" + sha("waiting".getBytes()) + "'");
        JsonObject ask = JsonParser.parseString("{\"sha256\":[\"" + sha("asked".getBytes()) + "\"]}").getAsJsonObject();
        assertEquals(0, json(post("admin/files/missing", ci, ask)).getAsJsonArray("missing").size());

        assertEquals(409, publish(ci, "snapshot", "other", 5, "content 5").statusCode(), "only one is open");
        JsonObject now = json(publish(ci, "snapshot", "abc12", 5, "content 5"));
        assertEquals("abc12 5 active", now.get("buildId").getAsString() + " " + now.get("buildNumber") + " " + now.get("status").getAsString());
        assertEquals(1, json(send("GET", "builds?channel=snapshot", founder, null)).getAsJsonArray("builds").size());
        assertEquals(409, publish(ci, "snapshot", "abc12", 5, "changed").statusCode(), "the same number with other content");
        assertFalse(onDisk("old") || onDisk("never"));
        assertTrue(onDisk("shared") && onDisk("setup") && onDisk("waiting") && onDisk("asked") && onDisk("content 5"));
        assertEquals(200, get("builds/production/1.0", founder));

        // an older pipeline that ends later changes nothing
        assertEquals("superseded", json(publish(ci, "snapshot", "abc12", 4, "late")).get("status").getAsString());
        assertEquals("5", json(send("GET", "builds/snapshot/abc12", founder, null)).get("buildNumber").getAsString());
        // a file that was forgotten can come again
        json(publish(ci, "snapshot", "abc12", 6, "old"));
        assertTrue(onDisk("old"));

        // an older version, and a draft of this one, leave the snapshot open
        json(post("admin/builds/production/1.0/status", founder, obj("status", "active")));
        json(publish(ci, "production", "1.1", 6, "old"));
        assertEquals(200, get("builds/snapshot/abc12", founder));
        json(post("admin/builds/production/1.1/status", founder, obj("status", "active")));
        assertEquals(404, get("builds/snapshot/abc12", founder), "released");
        assertTrue(json(send("GET", "admin/snapshot", ci, null)).get("buildId").isJsonNull());
        assertTrue(onDisk("old"), "the released version has the same file");
        assertEquals("superseded", json(publish(ci, "snapshot", "late1", 6, "old")).get("status").getAsString(), "already released");
        json(publish(ci, "snapshot", "new34", 7, "next"));
        assertEquals("new34", json(send("GET", "admin/snapshot", ci, null)).get("buildId").getAsString());
    }
}
