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

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublisher;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The routes for accounts and moderation over HTTP, on a real PostgreSQL for the roles and a social server in memory. */
class RestApiTest {
    private static final long LATER = 4_102_444_800_000L;
    private static final String[] ME = {"GET me", "GET me/export", "DELETE me", "POST me/restore"};
    private static EmbeddedPostgres pg;
    private static final AtomicInteger DB = new AtomicInteger();
    private static final HttpClient HTTP = HttpClient.newHttpClient();

    /** Knows the accounts 1 to 9 and answers with what it was asked. */
    private static final class Social implements SocialApi {
        final Set<String> known = ConcurrentHashMap.newKeySet();
        final List<String> calls = new CopyOnWriteArrayList<>();
        volatile boolean down;
        volatile RuntimeException fails;
        volatile boolean pending;

        private void asked(String call) throws IOException {
            if (fails != null) {
                throw fails;
            }
            if (down) {
                throw new IOException("no database");
            }
            calls.add(call);
        }

        @Override
        public JsonObject me(String uuid) {
            return known.contains(uuid) ? obj("uuid", uuid) : null;
        }

        @Override
        public JsonObject export(String uuid) throws IOException {
            asked("export " + uuid);
            return obj("everything", uuid);
        }

        @Override
        public JsonObject devices(String uuid) {
            calls.add("devices " + uuid);
            return obj("pcs", "none");
        }

        @Override
        public void revokeDevice(String uuid, String pc) throws IOException {
            asked("revoke " + uuid + " " + pc);
            if (pc.equals(uuid(50))) {
                throw new Hub.Refusal("device.unknown");
            }
        }

        @Override
        public JsonObject sessions(String uuid) {
            calls.add("sessions " + uuid);
            return obj("sessions", "none");
        }

        @Override
        public boolean endSession(String uuid, String id) {
            calls.add("end " + uuid + " " + id);
            return id.equals(uuid(1));
        }

        @Override
        public long requestDeletion(String uuid) throws IOException {
            asked("delete " + uuid);
            pending = true;
            return LATER;
        }

        @Override
        public boolean cancelDeletion(String uuid) throws IOException {
            asked("keep " + uuid);
            boolean was = pending;
            pending = false;
            return was;
        }

        @Override
        public JsonObject sanctions(String uuid) throws IOException {
            asked("sanctions " + uuid);
            JsonArray list = new JsonArray();
            if (uuid.equals(uuid(2)) || uuid.equals(uuid(50))) {
                list.add(obj("kind", "mute"));
            }
            JsonObject o = new JsonObject();
            o.add("sanctions", list);
            return o;
        }

        @Override
        public JsonObject sanction(String by, String uuid, String kind, String reason, long expires) throws IOException {
            asked("sanction " + by + " " + uuid + " " + kind + " " + expires + " " + reason);
            return obj("kind", kind);
        }

        @Override
        public boolean lift(String by, long id) throws IOException {
            asked("lift " + by + " " + id);
            return id == 7;
        }

        @Override
        public JsonObject settings() {
            JsonObject o = new JsonObject();
            o.add("settings", new JsonArray());
            return o;
        }

        @Override
        public JsonObject reports(String by, boolean open, long before) throws IOException {
            asked("reports " + by + " " + open + " " + before);
            return obj("reports", "some");
        }

        @Override
        public JsonObject closeReport(String by, long id, String note) throws IOException {
            asked("close " + by + " " + id + " " + note);
            return id == 7 ? obj("status", "closed") : null;
        }

        @Override
        public JsonObject reportedFile(String by, long id, String file) throws IOException {
            asked("file " + by + " " + id + " " + file);
            return id == 7 ? obj("ticket", "some") : null;
        }

        @Override
        public JsonObject profile(String by, String uuid) {
            calls.add("profile " + by + " " + uuid);
            return known.contains(uuid) ? obj("profile", uuid) : null;
        }

        @Override
        public boolean clearProfile(String by, String uuid) throws IOException {
            asked("clear " + by + " " + uuid);
            return uuid.equals(uuid(2));
        }

        @Override
        public void changeSetting(String by, String key, long value) throws IOException {
            asked("setting " + by + " " + key + " " + value);
        }
    }

    @TempDir
    Path dir;
    private String url;
    private ReleaseStore store;
    private ReleaseService service;
    private Social social;

    @BeforeAll
    static void prepare() throws Exception {
        pg = EmbeddedPostgres.builder().start();
    }

    @AfterAll
    static void stop() throws Exception {
        pg.close();
    }

    @BeforeEach
    void start() throws Exception {
        String db = "rest_" + DB.incrementAndGet();
        try (Connection c = pg.getPostgresDatabase().getConnection(); Statement st = c.createStatement()) {
            st.execute("CREATE DATABASE " + db);
        }
        url = pg.getJdbcUrl("postgres", db);
        new PgStore(url, "postgres", null).close();
        store = new ReleaseStore(url, "postgres", null);
        service = new ReleaseService(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), store, dir, Map.of(), (n, s) -> null, true);
        social = new Social();
        for (int i = 1; i < 10; i++) {
            social.known.add(uuid(i));
        }
        service.social(social);
    }

    @AfterEach
    void end() {
        service.close();
    }

    // ---------------------------------------------------------------- helpers

    private static String uuid(int n) {
        return String.format("%032x", n);
    }

    private static JsonObject obj(String... kv) {
        JsonObject o = new JsonObject();
        for (int i = 0; i < kv.length; i += 2) {
            o.addProperty(kv[i], kv[i + 1]);
        }
        return o;
    }

    private HttpResponse<String> send(String route, String token, BodyPublisher body) throws Exception {
        String[] r = route.split(" ", 2);
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + service.port() + "/api/v1/" + r[1])).method(r[0], body);
        if (token != null) {
            b.header("Authorization", "Bearer " + token);
        }
        return HTTP.send(b.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private HttpResponse<String> send(String route, String token, String body) throws Exception {
        return send(route, token, BodyPublishers.ofString(body, StandardCharsets.UTF_8));
    }

    private HttpResponse<String> send(String route, String token) throws Exception {
        return send(route, token, BodyPublishers.noBody());
    }

    private static void safe(HttpResponse<String> r) {
        assertEquals("no-store", r.headers().firstValue("Cache-Control").orElse(null));
        assertEquals("nosniff", r.headers().firstValue("X-Content-Type-Options").orElse(null));
        assertTrue(r.headers().firstValue("Access-Control-Allow-Origin").isEmpty());
    }

    private static JsonObject data(HttpResponse<String> r) {
        assertEquals(200, r.statusCode(), r::body);
        safe(r);
        JsonObject o = JsonParser.parseString(r.body()).getAsJsonObject();
        assertEquals(Set.of("data"), o.keySet());
        return o.getAsJsonObject("data");
    }

    private static void refused(HttpResponse<String> r, int status, String code, String... args) {
        JsonArray a = new JsonArray();
        for (String s : args) {
            a.add(s);
        }
        assertEquals(status + " {\"error\":{\"code\":\"" + code + "\",\"args\":" + a + "}}", r.statusCode() + " " + r.body());
        assertTrue(r.headers().firstValue("Content-Disposition").isEmpty());
        safe(r);
    }

    private void sql(String sql) throws Exception {
        try (Connection c = DriverManager.getConnection(url, "postgres", null); Statement st = c.createStatement()) {
            st.execute(sql);
        }
    }

    /** A new session of this account. */
    private String session(int n) throws Exception {
        String id = JsonParser.parseString(send("POST session/challenge", null, obj("name", "Player" + n).toString()).body())
                .getAsJsonObject().get("serverId").getAsString();
        HttpResponse<String> r = send("POST session", null, obj("serverId", id, "uuid", uuid(n)).toString());
        assertEquals(200, r.statusCode(), r::body);
        return JsonParser.parseString(r.body()).getAsJsonObject().get("token").getAsString();
    }

    private String account(int n, String role) throws Exception {
        sql("INSERT INTO users (uuid, name, first_seen, last_seen) VALUES ('" + uuid(n) + "', 'Player" + n + "', 0, 0) ON CONFLICT DO NOTHING");
        assertTrue(store.setRole(uuid(n), role));
        return session(n);
    }

    private String pipeline(String permission) throws Exception {
        String t = ReleaseService.random(32);
        store.saveToken(ReleaseService.sha256(t), permission, permission, 0, Long.MAX_VALUE);
        return t;
    }

    private static String users(int n) {
        return "admin/social/users/" + uuid(n) + "/sanctions";
    }

    private static String sanction(String kind, String reason, long expires) {
        JsonObject o = obj("kind", kind, "reason", reason);
        o.addProperty("expires", expires);
        return o.toString();
    }

    // ---------------------------------------------------------------- the own account

    @Test
    void everybodyReachesTheirOwnAccountOnly() throws Exception {
        String one = account(1, "user");
        assertEquals(uuid(1), data(send("GET me", one)).get("uuid").getAsString());
        HttpResponse<String> export = send("GET me/export", one);
        assertEquals(uuid(1), data(export).get("everything").getAsString());
        assertEquals("attachment; filename=\"lumora-social-export.json\"", export.headers().firstValue("Content-Disposition").orElse(null));
        assertEquals(LATER, data(send("DELETE me", one)).get("due").getAsLong());
        assertTrue(data(send("POST me/restore", one)).get("restored").getAsBoolean());
        assertFalse(data(send("POST me/restore", one)).get("restored").getAsBoolean(), "nothing to take back");
        assertEquals(List.of("export " + uuid(1), "delete " + uuid(1), "keep " + uuid(1), "keep " + uuid(1)), social.calls);

        // signed in, but never used Lumora Social or already deleted
        String stranger = session(40);
        for (String route : ME) {
            refused(send(route, stranger), 404, "not_found");
        }
        assertEquals(4, social.calls.size());
    }

    @Test
    void theOwnPcsAndConnections() throws Exception {
        String one = account(1, "user");
        assertEquals("none", data(send("GET me/devices", one)).get("pcs").getAsString());
        assertEquals("none", data(send("GET me/sessions", one)).get("sessions").getAsString());
        assertTrue(data(send("DELETE me/devices/" + uuid(7), one)).get("revoked").getAsBoolean());
        refused(send("DELETE me/devices/" + uuid(50), one), 404, "not_found");
        assertTrue(data(send("DELETE me/sessions/" + uuid(1), one)).get("ended").getAsBoolean());
        refused(send("DELETE me/sessions/" + uuid(2), one), 404, "not_found");
        assertEquals(List.of("devices " + uuid(1), "sessions " + uuid(1), "revoke " + uuid(1) + " " + uuid(7),
                "revoke " + uuid(1) + " " + uuid(50), "end " + uuid(1) + " " + uuid(1), "end " + uuid(1) + " " + uuid(2)), social.calls);
        for (String route : List.of("DELETE me/devices", "DELETE me/sessions", "GET me/devices/" + uuid(7), "POST me/devices",
                "DELETE me/devices/" + uuid(7) + "/x", "DELETE me/other/" + uuid(7))) {
            refused(send(route, one), 404, "not_found");
        }
    }

    @Test
    void aBannedAccountKeepsItsRightsToItsDataAndLosesAllOthers() throws Exception {
        String founder = account(1, "founder");
        data(send("GET admin/social/settings", founder));
        assertEquals(200, send("GET builds?channel=snapshot", founder).statusCode());
        sql("INSERT INTO account_sanctions (uuid, kind, reason, issued, expires) VALUES ('" + uuid(1) + "', 'ban', 'x', 0, " + LATER + ")");
        refused(send("GET admin/social/settings", founder), 403, "not_allowed");
        refused(send("GET " + users(2), founder), 403, "not_allowed");
        assertEquals(403, send("GET builds?channel=snapshot", founder).statusCode(), "the session that is already open, too");
        for (String token : List.of(founder, session(1))) {
            for (String route : ME) {
                data(send(route, token));
            }
        }
        for (String over : List.of("lifted = 1", "lifted = NULL, expires = 1", "kind = 'mute', expires = NULL")) {
            sql("UPDATE account_sanctions SET " + over);
            data(send("GET admin/social/settings", founder));
        }
        sql("UPDATE account_sanctions SET kind = 'ban'");
        assertEquals("user", store.role(uuid(1)), "for good");
        sql("DELETE FROM account_sanctions");
        assertTrue(store.setBanned(uuid(1), true));
        refused(send("GET admin/social/settings", founder), 403, "not_allowed");
        data(send("GET me", founder));
        assertTrue(store.setBanned(uuid(1), false));
        data(send("GET admin/social/settings", founder));
        sql("DELETE FROM users WHERE uuid = '" + uuid(1) + "'");
        refused(send("GET admin/social/settings", founder), 403, "not_allowed");
        assertEquals(403, send("GET builds?channel=snapshot", founder).statusCode());
    }

    // ---------------------------------------------------------------- moderation

    @Test
    void theTeamModeratesAndTheFounderChangesTheLimits() throws Exception {
        String team = account(1, "team");
        String founder = account(3, "founder");
        assertEquals(1, data(send("GET " + users(2), team)).getAsJsonArray("sanctions").size());
        assertEquals(0, data(send("GET " + users(4), team)).getAsJsonArray("sanctions").size());
        assertEquals(1, data(send("GET " + users(50), team)).getAsJsonArray("sanctions").size(), "deleted, its punishment is still there");
        assertEquals("ban", data(send("POST " + users(2), team, sanction("ban", " Spam\u200b \n im\u00a7c  Chat ", LATER))).get("kind").getAsString());
        data(send("POST admin/social/users/00000000-0000-0000-0000-000000000002/sanctions", team, sanction("warning", "x", 0)));
        String emoji = "\ud83d\ude00".repeat(500);
        data(send("POST " + users(2), team, sanction("mute", emoji, 0)));
        assertTrue(data(send("DELETE admin/social/sanctions/7", team)).get("lifted").getAsBoolean());
        String by = uuid(1) + " " + uuid(2);
        assertEquals(List.of("sanctions " + uuid(2), "sanctions " + uuid(4), "sanctions " + uuid(50), "sanction " + by + " ban " + LATER + " Spam im Chat",
                "sanction " + by + " warning 0 x", "sanction " + by + " mute 0 " + emoji, "lift " + uuid(1) + " 7"), social.calls);

        refused(send("GET admin/social/settings", team), 403, "not_allowed");
        refused(send("PATCH admin/social/settings", team, "{\"key\":\"a\",\"value\":1}"), 403, "not_allowed");
        social.calls.clear();
        assertTrue(data(send("GET admin/social/settings", founder)).has("settings"));
        assertTrue(data(send("PATCH admin/social/settings", founder, "{\"key\":\"groups.max\",\"value\":-3}")).has("settings"));
        data(send("GET " + users(2), founder));
        assertEquals(List.of("setting " + uuid(3) + " groups.max -3", "sanctions " + uuid(2)), social.calls);
        // a role that was taken away counts at once
        store.setRole(uuid(1), "gremium");
        refused(send("GET " + users(2), team), 403, "not_allowed");
    }

    @Test
    void nobodyElseGetsIn() throws Exception {
        Map<String, String> routes = Map.of("GET " + users(2), "", "POST " + users(2), sanction("ban", "x", 0), "DELETE admin/social/sanctions/7", "",
                "GET admin/social/settings", "", "PATCH admin/social/settings", "{\"key\":\"a\",\"value\":1}",
                "GET admin/social/reports?status=open", "", "PATCH admin/social/reports/7", "{\"status\":\"closed\",\"note\":\"\"}",
                "POST admin/social/reports/7/files/" + uuid(5), "");
        for (String role : List.of("user", "lac_plus", "gremium")) {
            String token = account(1, role);
            for (Map.Entry<String, String> r : routes.entrySet()) {
                refused(send(r.getKey(), token, r.getValue()), 403, "not_allowed");
            }
        }
        List<String> tokens = List.of(pipeline(ReleaseStore.MANAGE), pipeline(ReleaseStore.UPLOAD), pipeline(AccountApi.MODERATE), pipeline(AccountApi.SETTINGS));
        for (Map.Entry<String, String> r : routes.entrySet()) {
            refused(send(r.getKey(), null, r.getValue()), 401, "invalid_token");
            refused(send(r.getKey(), "made-up", r.getValue()), 401, "invalid_token");
            for (String token : tokens) {
                refused(send(r.getKey(), token, r.getValue()), 403, "not_allowed");
            }
        }
        for (String route : ME) {
            refused(send(route, null), 401, "invalid_token");
            refused(send(route, "made-up"), 401, "invalid_token");
            for (String token : tokens) {
                refused(send(route, token), 403, "not_allowed");
            }
        }
        assertEquals(List.of(), social.calls);
    }

    @Test
    void theTeamLooksAtReports() throws Exception {
        String team = account(1, "team");
        String reports = "admin/social/reports";
        assertEquals("some", data(send("GET " + reports + "?status=open", team)).get("reports").getAsString());
        data(send("GET " + reports + "?status=closed&before=12", team));
        assertEquals("closed", data(send("PATCH " + reports + "/7", team, "{\"status\":\"closed\",\"note\":\" Ok\\nverwarnt \"}"))
                .get("status").getAsString());
        assertEquals(List.of("reports " + uuid(1) + " true " + Long.MAX_VALUE, "reports " + uuid(1) + " false 12",
                "close " + uuid(1) + " 7 Ok\nverwarnt"), social.calls);
        refused(send("PATCH " + reports + "/8", team, "{\"status\":\"closed\",\"note\":\"\"}"), 404, "not_found");
        social.calls.clear();
        String file = uuid(5);
        assertEquals("some", data(send("POST " + reports + "/7/files/" + file, team)).get("ticket").getAsString());
        assertEquals(List.of("file " + uuid(1) + " 7 " + file), social.calls);
        refused(send("POST " + reports + "/8/files/" + file, team), 404, "not_found");
        social.calls.clear();
        refused(send("POST " + reports + "/7/files/x", team), 400, "invalid_request");
        refused(send("GET " + reports + "/7/files/" + file, team), 404, "not_found");
        for (String query : List.of("", "?", "?status=", "?status=all", "?before=1", "?before=1&status=open", "?status=open&before=0",
                "?status=open&before=-1", "?status=open&before=1.5", "?status=open&before=9999999999999999999", "?status=open&x=1",
                "?status=open&status=closed", "?status=open%20")) {
            refused(send("GET " + reports + query, team), 400, "invalid_request");
        }
        for (String body : List.of("", "{}", "{\"status\":\"closed\"}", "{\"note\":\"\"}", "{\"status\":\"open\",\"note\":\"\"}",
                "{\"status\":\"closed\",\"note\":5}", "{\"status\":\"closed\",\"note\":\"\",\"by\":\"x\"}",
                "{\"status\":\"closed\",\"note\":\"" + "x".repeat(501) + "\"}")) {
            refused(send("PATCH " + reports + "/7", team, body), 400, "invalid_request");
        }
        refused(send("PATCH " + reports + "/x", team, "{\"status\":\"closed\",\"note\":\"\"}"), 400, "invalid_request");
        for (String route : List.of("POST " + reports, "PATCH " + reports, "GET " + reports + "/7", "DELETE " + reports + "/7")) {
            refused(send(route, team), 404, "not_found");
        }
        assertEquals(List.of(), social.calls);
    }

    @Test
    void theTeamLooksAtAProfileAndTakesItAway() throws Exception {
        String team = account(1, "team");
        String profile = "admin/social/users/" + uuid(2) + "/profile";
        assertEquals(uuid(2), data(send("GET " + profile, team)).get("profile").getAsString());
        assertTrue(data(send("DELETE " + profile, team)).get("cleared").getAsBoolean());
        assertEquals(List.of("profile " + uuid(1) + " " + uuid(2), "clear " + uuid(1) + " " + uuid(2)), social.calls);
        refused(send("GET admin/social/users/" + uuid(40) + "/profile", team), 404, "not_found");
        refused(send("DELETE admin/social/users/" + uuid(3) + "/profile", team), 404, "not_found");
        social.calls.clear();
        refused(send("GET admin/social/users/x/profile", team), 400, "invalid_request");
        refused(send("POST " + profile, team), 404, "not_found");
        String player = account(4, "user");
        refused(send("GET " + profile, player), 403, "not_allowed");
        refused(send("DELETE " + profile, player), 403, "not_allowed");
        assertEquals(List.of(), social.calls);
    }

    // ---------------------------------------------------------------- wrong requests

    @Test
    void unknownPathsAndIds() throws Exception {
        String founder = account(1, "founder");
        for (String route : List.of("POST me", "PUT me", "OPTIONS me", "GET me/", "GET me/restore", "POST me/export", "DELETE me/export", "GET me/export/x",
                "GET me/other", "GET admin/social", "GET admin/social/", "GET admin/social/other", "POST admin/social/settings", "GET admin/social/settings/x",
                "DELETE " + users(2), "GET " + users(2) + "/1", "GET admin/social/users/" + uuid(2), "GET admin/social/sanctions/7",
                "DELETE admin/social/sanctions", "DELETE admin/social/sanctions/7/x", "GET admin/social/x/" + uuid(2) + "/sanctions")) {
            refused(send(route, founder), 404, "not_found");
        }
        for (String id : List.of("", "x", "0", "-1", "1.0", "1e3", "07", "%31", "99999999999999999999")) {
            refused(send("DELETE admin/social/sanctions/" + id, founder), 400, "invalid_request");
        }
        for (String id : List.of("", "Player2", "%00", uuid(2) + "0", uuid(2).replace('2', 'g'), "..")) {
            refused(send("GET admin/social/users/" + id + "/sanctions", founder), 400, "invalid_request");
        }
        social.calls.clear();
        refused(send("DELETE admin/social/sanctions/8", founder), 404, "not_found");
        refused(send("GET " + users(40), founder), 404, "not_found");
        refused(send("POST " + users(40), founder, sanction("ban", "x", 0)), 404, "not_found");
        assertEquals(List.of("lift " + uuid(1) + " 8", "sanctions " + uuid(40)), social.calls);
    }

    @Test
    void brokenBodies() throws Exception {
        String team = account(1, "team");
        String start = "{\"kind\":\"ban\",\"reason\":\"x\",\"expires\":";
        for (String body : List.of("", " ", "null", "[]", "1", "{", "{}", "\u0000", "{\"kind\":\"ban\",\"reason\":\"x\"}", start + "0,\"uuid\":\"x\"}",
                sanction("kick", "x", 0), sanction("", "x", 0), sanction("ban", "", 0), sanction("ban", " \u00a7a\u200b\n ", 0),
                sanction("ban", "x".repeat(501), 0), sanction("ban", "x".repeat(500) + " y", 0),
                sanction("ban", "x", -1), sanction("ban", "x", 1), start + "\"0\"}", start + "null}", start + "true}", start + "[0]}", start + "1.5}",
                start + "1e400}", start + "9e999999999}", start + "99999999999999999999}", start + "0} {}", start + "0}x", start + "0,}",
                "{'kind':'ban','reason':'x','expires':0}", "{\"kind\":\"ban\",\"reason\":5,\"expires\":0}", "{\"kind\":[\"ban\"],\"reason\":\"x\",\"expires\":0}",
                "{\"kind\":\"ban\",\"reason\":{},\"expires\":0}", "[".repeat(8000), start + "[".repeat(8000) + "]".repeat(8000) + "}")) {
            refused(send("POST " + users(2), team, body), 400, "invalid_request");
        }
        refused(send("POST " + users(2), team, BodyPublishers.ofByteArray(new byte[]{(byte) 0xff, (byte) 0xfe, 0, 1})), 400, "invalid_request");
        byte[] large = sanction("ban", "x".repeat(AccountApi.MAX_BODY), 0).getBytes(StandardCharsets.UTF_8);
        refused(send("POST " + users(2), team, BodyPublishers.ofByteArray(large)), 413, "too_large");
        refused(send("POST " + users(2), team, BodyPublishers.ofInputStream(() -> new ByteArrayInputStream(large))), 413, "too_large");
        refused(send("POST me/restore", team, BodyPublishers.ofByteArray(large)), 413, "too_large");

        String founder = account(3, "founder");
        for (String body : List.of("{}", "{\"key\":\"a\"}", "{\"key\":\"\",\"value\":1}", "{\"key\":\"a b\",\"value\":1}", "{\"key\":\"" + "a".repeat(65) + "\",\"value\":1}",
                "{\"key\":1,\"value\":1}", "{\"key\":\"a\",\"value\":\"1\"}", "{\"key\":\"a\",\"value\":1.0}", "{\"key\":\"a\",\"value\":null}",
                "{\"key\":\"a\",\"value\":1,\"by\":\"x\"}")) {
            refused(send("PATCH admin/social/settings", founder, body), 400, "invalid_request");
        }
        assertEquals(List.of(), social.calls);
    }

    // ---------------------------------------------------------------- failures

    @Test
    void refusalsKeepTheirCode() throws Exception {
        String founder = account(1, "founder");
        social.fails = new Hub.Refusal("setting.range", "1", "\"5\"");
        refused(send("PATCH admin/social/settings", founder, "{\"key\":\"a\",\"value\":1}"), 400, "setting.range", "1", "\"5\"");
        refused(send("POST " + users(2), founder, sanction("ban", "x", 0)), 400, "setting.range", "1", "\"5\"");
        refused(send("DELETE me", founder), 400, "setting.range", "1", "\"5\"");
        social.fails = new Hub.Refusal("player.unknown");
        refused(send("GET " + users(2), founder), 404, "not_found");
        social.fails = new Hub.Refusal("not_allowed");
        refused(send("DELETE admin/social/sanctions/7", founder), 403, "not_allowed");
        social.fails = new IllegalStateException("private");
        refused(send("GET me/export", founder), 500, "internal");
    }

    @Test
    void withoutTheDatabase() throws Exception {
        String founder = account(1, "founder");
        social.down = true;
        for (String route : List.of("GET me/export", "DELETE me", "POST me/restore", "GET " + users(2), "DELETE admin/social/sanctions/7")) {
            refused(send(route, founder), 503, "store_unavailable");
        }
        refused(send("POST " + users(2), founder, sanction("ban", "x", 0)), 503, "store_unavailable");
        refused(send("PATCH admin/social/settings", founder, "{\"key\":\"a\",\"value\":1}"), 503, "store_unavailable");
        social.down = false;
        sql("ALTER TABLE role_permissions RENAME TO away");
        refused(send("GET admin/social/settings", founder), 503, "store_unavailable");
        data(send("GET me", founder)); // needs no role
        sql("ALTER TABLE away RENAME TO role_permissions");
        data(send("GET admin/social/settings", founder));
    }

    // ---------------------------------------------------------------- limits

    private void limited(HttpResponse<String> r, long atMost) {
        String wait = r.headers().firstValue("Retry-After").orElse("none");
        refused(r, 429, "rate_limited", wait);
        assertTrue(Long.parseLong(wait) >= 1 && Long.parseLong(wait) <= atMost, wait);
    }

    @Test
    void limitsCountPerAccountOverAllSessions() throws Exception {
        String[] mine = {account(1, "team"), session(1)};
        String other = account(2, "team");
        for (int i = 0; i < 5; i++) {
            data(send("GET me/export", mine[i % 2]));
        }
        limited(send("GET me/export", mine[0]), 3600);
        limited(send("GET me/export", mine[1]), 3600);
        limited(send("GET me/export", session(1)), 3600);
        data(send("GET me/export", other));

        for (int i = 0; i < 10; i++) { // both together
            data(send(i % 2 == 0 ? "DELETE me" : "POST me/restore", mine[i % 2]));
        }
        limited(send("DELETE me", mine[0]), 3600);
        limited(send("POST me/restore", mine[1]), 3600);
        data(send("POST me/restore", other));
        data(send("GET me", mine[0]));
        data(send("GET " + users(2), mine[0]));
        assertEquals(5 + 1 + 10 + 1 + 1, social.calls.size(), "a request over the limit does nothing");
    }

    @Test
    void limitsPerMinute() throws Exception {
        String team = account(1, "team");
        // the window may end in between on a slow machine, then it begins again once
        for (String route : List.of("GET me", "GET " + users(2))) {
            HttpResponse<String> r = send(route, team);
            int n = 1;
            for (; r.statusCode() == 200 && n <= 130; n++) {
                r = send(route, team);
            }
            limited(r, 60);
            assertTrue(n >= 61, route + " " + n);
        }
        // without the right it counts as well
        String user = account(2, "user");
        HttpResponse<String> r = send("GET admin/social/settings", user);
        for (int n = 0; r.statusCode() == 403 && n < 130; n++) {
            r = send("GET admin/social/settings", user);
        }
        limited(r, 60);
    }

    @Test
    void windowsEndAndAreForgotten() {
        RateLimits l = new RateLimits();
        RateLimits.Limit two = new RateLimits.Limit("two", 2, 10_000);
        RateLimits.Limit one = new RateLimits.Limit("one", 1, 3_600_000);
        assertEquals(0, l.take("a", two, 0));
        assertEquals(0, l.take("a", two, 9_000));
        assertEquals(1, l.take("a", two, 9_001));
        assertEquals(1, l.take("a", two, 9_999));
        assertEquals(0, l.take("a", two, 10_000));
        assertEquals(0, l.take("b", two, 10_000));
        assertEquals(0, l.take("a", one, 10_000));
        assertEquals(3600, l.take("a", one, 10_000));
        for (int i = 0; i < 1000; i++) {
            assertEquals(0, l.take("c" + i, two, 20_000));
        }
        assertEquals(1003, l.size());
        assertEquals(3530, l.take("a", one, 80_000));
        assertEquals(1, l.size(), "only the window that is still open");
    }

    // ---------------------------------------------------------------- the routes that were there before

    @Test
    void theOtherRoutesAnswerAsBefore() throws Exception {
        HttpResponse<String> r = send("GET other", null);
        assertEquals("404 {\"error\":\"not_found\"}", r.statusCode() + " " + r.body());
        assertTrue(r.headers().firstValue("X-Content-Type-Options").isEmpty());
        r = send("GET builds?channel=snapshot", null);
        assertEquals("401 {\"error\":\"not_allowed\"}", r.statusCode() + " " + r.body());
        r = send("GET channels", "made-up");
        assertEquals("401 {\"error\":\"invalid_token\"}", r.statusCode() + " " + r.body());
        r = send("GET session", null);
        assertEquals("404 {\"error\":\"not_found\"}", r.statusCode() + " " + r.body());
        r = send("POST session/other", null, "{}");
        assertEquals("404 {\"error\":\"not_found\"}", r.statusCode() + " " + r.body());
        r = send("POST session", null, "[");
        assertEquals("400 {\"error\":\"invalid_json\"}", r.statusCode() + " " + r.body());
    }

    @Test
    void withoutTheSocialServerThereAreNoRoutes() throws Exception {
        String founder = account(1, "founder");
        try (ReleaseService alone = new ReleaseService(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), new ReleaseStore(url, "postgres", null),
                dir, Map.of(), (n, s) -> null, true)) {
            ReleaseService with = service;
            service = alone;
            for (String route : List.of("GET me", "GET admin/social/settings")) {
                HttpResponse<String> r = send(route, founder);
                assertEquals("404 {\"error\":\"not_found\"}", r.statusCode() + " " + r.body());
            }
            service = with;
        }
    }
}
