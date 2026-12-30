package dev.lumora.social.server;

import com.google.gson.JsonObject;
import dev.lumora.social.Conv;
import dev.lumora.social.Js;
import dev.lumora.social.model.Profile;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The whole way as in production: a request over HTTP, the real social server and what the connected players notice. */
@Timeout(120)
class RestHubTest {
    private static final Profile FOUNDER = SocialServerTest.MAX;
    private static final Profile TOBY = SocialServerTest.TOBY;
    private static final Profile SARAH = SocialServerTest.SARAH;
    private static final Profile MOD = new Profile("44444444444444444444444444444444", "Moderator");
    private static final String REPORTS = "admin/social/reports";
    private static final long GRACE = DeletionService.graceMs;
    private static final int REFRESH = Hub.rankRefreshSeconds;

    private static final HttpClient HTTP = HttpClient.newHttpClient();
    private static final AtomicInteger DATABASES = new AtomicInteger();
    private static TestPostgres postgres;

    @TempDir
    Path files;
    private final List<TestPlayer> players = new ArrayList<>();
    private final Map<Profile, String> sessions = new HashMap<>();
    private Main.Running server;
    private ReleaseStore store;
    private ReleaseService releases;

    @BeforeAll
    static void startDatabase() throws IOException {
        Log.quiet = true;
        postgres = new TestPostgres();
    }

    @AfterAll
    static void stopDatabase() throws IOException {
        if (postgres != null) {
            postgres.close();
        }
    }

    @BeforeEach
    void start() throws Exception {
        String url = postgres.create("lumora_rest_hub_" + DATABASES.incrementAndGet());
        Hub.rankRefreshSeconds = 1;
        InetSocketAddress any = new InetSocketAddress(InetAddress.getLoopbackAddress(), 0);
        server = Main.start(any, new PgStore(url, TestPostgres.USER, null), null, true, true);
        store = new ReleaseStore(url, TestPostgres.USER, null);
        releases = new ReleaseService(any, store, files, Map.of(), (n, s) -> null, true);
        releases.social(server.hub());
    }

    @AfterEach
    void stop() {
        DeletionService.graceMs = GRACE;
        Hub.rankRefreshSeconds = REFRESH;
        players.forEach(TestPlayer::close);
        if (releases != null) {
            releases.close();
        }
        if (server != null) {
            server.close();
        }
    }

    // ------------------------------------------------------------------ helpers

    private TestPlayer login(Profile p) throws IOException {
        TestPlayer t = TestPlayer.login(server.port(), p);
        players.add(t);
        return t;
    }

    /** The account must have signed in before. */
    private void rank(Profile p, String role) throws Exception {
        SocialServerTest.await(() -> {
            try {
                return store.setRole(p.uuid, role);
            } catch (SQLException e) {
                throw new AssertionError(e);
            }
        }, "account in the database");
        SocialServerTest.await(() -> role.equals(Js.str(server.hub().me(p.uuid), "rank", "")), "the social server to know the rank");
    }

    private HttpResponse<String> send(Profile as, String route, JsonObject body) throws Exception {
        String[] r = route.split(" ", 2);
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + releases.port() + "/api/v1/" + r[1]))
                .method(r[0], body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body.toString()));
        if (as != null) {
            b.header("Authorization", "Bearer " + session(as));
        }
        return HTTP.send(b.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private String session(Profile p) throws Exception {
        String known = sessions.get(p);
        if (known == null) {
            JsonObject challenge = Js.object(send(null, "POST session/challenge", Js.obj().put("name", p.name).json()).body());
            JsonObject session = Js.object(send(null, "POST session", Js.obj().put("serverId", Js.str(challenge, "serverId", ""))
                    .put("uuid", p.uuid).json()).body());
            known = Js.str(session, "token", null);
            assertNotNull(known, session.toString());
            sessions.put(p, known);
        }
        return known;
    }

    private JsonObject data(Profile as, String route, JsonObject body) throws Exception {
        HttpResponse<String> r = send(as, route, body);
        assertEquals(200, r.statusCode(), () -> route + ": " + r.body());
        return Js.obj(Js.object(r.body()), "data");
    }

    private JsonObject data(Profile as, String route) throws Exception {
        return data(as, route, null);
    }

    private void refused(int status, String code, Profile as, String route, JsonObject body) throws Exception {
        HttpResponse<String> r = send(as, route, body);
        assertEquals(status + " " + code, r.statusCode() + " " + Js.str(Js.obj(Js.object(r.body()), "error"), "code", ""), route);
    }

    private static JsonObject sanction(String kind, String reason, long expires) {
        return Js.obj().put("kind", kind).put("reason", reason).put("expires", expires).json();
    }

    private static String sanctions(Profile p) {
        return "admin/social/users/" + p.uuid + "/sanctions";
    }

    private static String message(Profile from, Profile to, String text) {
        return "{'op':'msg.send','conv':'" + Conv.dm(from.uuid, to.uuid) + "','text':'" + text + "','nonce':'" + System.nanoTime() + "'}";
    }

    // ------------------------------------------------------------------ the own account

    @Test
    void thePlayerSeesAndTakesAlongWhatIsStored() throws Exception {
        TestPlayer toby = login(TOBY);
        TestPlayer sarah = login(SARAH);
        TestPlayer.befriend(toby, sarah);
        toby.ok(message(TOBY, SARAH, "Hallo Sarah"));
        sarah.ok(message(SARAH, TOBY, "Geheimes von Sarah"));
        toby.ok("{'op':'status.text.set','text':'Baue gerade','emoji':'house','until':0}");
        toby.ok("{'op':'privacy.set','key':'server','level':'nobody'}");

        JsonObject me = data(TOBY, "GET me");
        assertEquals(TOBY.name, Js.str(me, "name", ""));
        assertTrue(me.get("deletion").isJsonNull());
        String export = data(TOBY, "GET me/export").toString();
        assertTrue(export.contains("Hallo Sarah") && export.contains("Baue gerade") && export.contains("house"), export);
        assertFalse(export.contains("Geheimes von Sarah"));
        assertEquals(401, send(null, "GET me", null).statusCode());
    }

    /** For somebody whose session was stolen: sees what is open and blocked, from the website or the launcher. */
    @Test
    void computersAndConnectionsAreShownAndEnded() throws Exception {
        TestPlayer game = login(TOBY);
        TestPc pc = new TestPc(TOBY.uuid, "Tobys PC").create(game);
        pc.hello(game, E2ee.GAME);
        TestPlayer other = login(TOBY);
        TestPlayer sarah = login(SARAH);
        List<JsonObject> pcs = Js.list(data(TOBY, "GET me/devices"), "pcs", x -> x);
        assertEquals(List.of("Tobys PC"), pcs.stream().map(p -> Js.str(p, "name", "")).toList());
        assertEquals("active", Js.str(pcs.get(0), "state", ""));
        for (JsonObject d : Js.list(pcs.get(0), "devices", x -> x)) {
            assertEquals(0, Js.num(d, "lastActive", -1) % (24 * 3_600_000), "nothing more precise than the day");
        }
        Map<String, String> open = new HashMap<>();
        Js.list(data(TOBY, "GET me/sessions"), "sessions", x -> x).forEach(s -> open.put(Js.str(s, "id", ""), Js.str(s, "device", "")));
        String mine = Js.str(TestPc.e2ee(game), "session", "");
        String theirs = Js.str(TestPc.e2ee(other), "session", "");
        assertEquals(Map.of(mine, pc.device(E2ee.GAME), theirs, ""), open);
        assertEquals("{\"pcs\":[]}", data(SARAH, "GET me/devices").toString(), "only the own ones");

        // neither without a session nor those of somebody else
        for (String route : List.of("GET me/devices", "GET me/sessions", "DELETE me/devices/" + pc.id, "DELETE me/sessions/" + mine)) {
            assertEquals(401, send(null, route, null).statusCode(), route);
        }
        refused(404, "not_found", SARAH, "DELETE me/devices/" + pc.id, null);
        refused(404, "not_found", SARAH, "DELETE me/sessions/" + mine, null);
        for (String wrong : List.of("x", "0".repeat(32))) {
            refused(404, "not_found", TOBY, "DELETE me/devices/" + wrong, null);
            refused(404, "not_found", TOBY, "DELETE me/sessions/" + wrong, null);
        }
        sarah.wire.sync();
        assertFalse(game.wire.isClosed() || other.wire.isClosed());

        data(TOBY, "DELETE me/sessions/" + theirs);
        assertEquals("account.session_ended", Js.str(other.wire.expect("rejected"), "code", ""));
        other.wire.awaitClosed();
        data(TOBY, "DELETE me/devices/" + pc.id);
        assertEquals("device.unknown", Js.str(game.wire.expect("rejected"), "code", ""));
        game.wire.awaitClosed();
        assertEquals(2, TestPc.blocked(TestPc.identityOf(login(TOBY), TOBY.uuid)).size());
        assertEquals("blocked", Js.str(Js.list(data(TOBY, "GET me/devices"), "pcs", x -> x).get(0), "state", ""));
        assertFalse(sarah.wire.isClosed());
    }

    @Test
    void aDeletionIsToldAndTakenBackAndCarriedOut() throws Exception {
        TestPlayer toby = login(TOBY);
        TestPlayer sarah = login(SARAH);
        TestPlayer.befriend(toby, sarah);
        toby.ok("{'op':'report','uuid':'" + SARAH.uuid + "','reason':'other','text':'Bleibt offen'}");
        long due = Js.num(data(TOBY, "DELETE me"), "due", 0);
        assertTrue(due > System.currentTimeMillis() + GRACE / 2);
        toby.await("account", o -> Js.num(Js.obj(o, "deletion"), "due", 0) == due);
        assertTrue(Js.bool(data(TOBY, "POST me/restore"), "restored", false));
        toby.await("account", o -> o.get("deletion").isJsonNull());

        DeletionService.graceMs = 100;
        data(TOBY, "DELETE me");
        assertEquals("account.deleted", Js.str(toby.wire.expect("rejected"), "code", ""));
        toby.wire.awaitClosed();
        sarah.await("friends", o -> o.getAsJsonArray("friends").isEmpty());
        SocialServerTest.await(() -> {
            try {
                return !store.setRole(TOBY.uuid, "user"); // false once the account is gone
            } catch (SQLException e) {
                throw new AssertionError(e);
            }
        }, "the end of the deletion");
        login(MOD);
        rank(MOD, "team");
        JsonObject open = data(MOD, "GET " + REPORTS + "?status=open");
        assertTrue(open.toString().contains("Bleibt offen"), open.toString());
        assertFalse(open.toString().contains(TOBY.uuid) || open.toString().contains(TOBY.name), "without who reported: " + open);
    }

    // ------------------------------------------------------------------ moderation

    @Test
    void punishmentsWorkAtOnceAndEndAtOnce() throws Exception {
        TestPlayer toby = login(TOBY);
        TestPlayer sarah = login(SARAH);
        login(MOD);
        rank(MOD, "team");
        TestPlayer.befriend(toby, sarah);

        long later = System.currentTimeMillis() + 3_600_000;
        long mute = Js.num(data(MOD, "POST " + sanctions(TOBY), sanction("mute", "Bitte freundlicher", later)), "id", 0);
        toby.await("account", o -> Js.num(o, "mutedUntil", 0) == later);
        assertEquals("account.muted_until", toby.code(message(TOBY, SARAH, "Hallo")));
        assertTrue(data(TOBY, "GET me").toString().contains("Bitte freundlicher"), "why");
        assertEquals("account.muted_until", toby.code("{'op':'status.text.set','text':'Trotzdem','emoji':'','until':0}"));
        toby.ok("{'op':'status.text.set','text':'','emoji':'','until':0}"); // taking something away is always possible
        toby.ok("{'op':'report','uuid':'" + SARAH.uuid + "','reason':'insult','text':'Sie hat angefangen'}");
        assertTrue(Js.bool(data(MOD, "DELETE admin/social/sanctions/" + mute), "lifted", false));
        toby.ok(message(TOBY, SARAH, "Hallo"));

        long ban = Js.num(data(MOD, "POST " + sanctions(TOBY), sanction("ban", "Cheats", 0)), "id", 0);
        assertEquals("account.banned", Js.str(toby.wire.expect("rejected"), "code", ""));
        toby.wire.awaitClosed();
        try (WireClient c = WireClient.open(server.port(), o -> { })) {
            c.send(Js.op("hello").put("v", 1).put("profile", TOBY.json()).put("client", "game").put("version", "test").toString());
            c.expect("challenge");
            c.send("{\"op\":\"login\"}");
            assertEquals("account.banned", Js.str(c.expect("rejected"), "code", ""));
        }
        assertEquals(2, Js.list(data(MOD, "GET " + sanctions(TOBY)), "sanctions", s -> s).size());
        assertTrue(data(TOBY, "GET me").toString().contains("Cheats"), "a banned player may still see why");
        data(MOD, "DELETE admin/social/sanctions/" + ban);
        assertNotNull(login(TOBY));
        // not against somebody of the own rank or above
        login(FOUNDER);
        rank(FOUNDER, "founder");
        refused(400, "sanction.rank", MOD, "POST " + sanctions(FOUNDER), sanction("ban", "x", 0));
        refused(403, "not_allowed", SARAH, "POST " + sanctions(TOBY), sanction("ban", "x", 0));
    }

    @Test
    void aLimitCountsFromTheNextRequestOn() throws Exception {
        login(MOD);
        rank(MOD, "team");
        TestPlayer founder = login(FOUNDER);
        rank(FOUNDER, "founder");
        founder.ok("{'op':'group.create','name':'Eins'}");
        JsonObject one = Js.obj().put("key", "groups.max").put("value", 1).json();
        refused(403, "not_allowed", MOD, "PATCH admin/social/settings", one);
        founder.ok("{'op':'group.create','name':'Zwei'}");
        data(FOUNDER, "PATCH admin/social/settings", one);
        assertFalse("ok".equals(founder.code("{'op':'group.create','name':'Drei'}")));
        assertEquals(2, founder.all("group").stream().map(o -> Js.str(Js.obj(o, "group"), "id", "")).distinct().count());
    }

    // ------------------------------------------------------------------ reports

    private List<Long> reports(String query) throws Exception {
        return Js.list(data(MOD, "GET " + REPORTS + query), "reports", r -> Js.num(r, "id", 0));
    }

    @Test
    void reportsReachTheTeamAndNobodyElse() throws Exception {
        TestPlayer toby = login(TOBY);
        TestPlayer sarah = login(SARAH);
        TestPlayer founder = login(FOUNDER);
        login(MOD);
        rank(MOD, "team");
        TestPlayer.befriend(toby, sarah);
        sarah.wire.sync();
        int told = sarah.told.size();

        long first = Js.num(toby.ok("{'op':'report','uuid':'" + SARAH.uuid + "','reason':'insult','text':'Beleidigt mich'}"), "id", 0);
        assertTrue(first > 0);
        assertFalse("ok".equals(toby.code("{'op':'report','uuid':'" + SARAH.uuid + "','reason':'spam','text':'Nochmal'}")),
                "one open each");
        assertFalse("ok".equals(toby.code("{'op':'report','uuid':'" + TOBY.uuid + "','reason':'spam','text':''}")), "not oneself");
        assertFalse("ok".equals(toby.code("{'op':'report','uuid':'" + "9".repeat(32) + "','reason':'spam','text':''}")));
        assertFalse("ok".equals(toby.code("{'op':'report','uuid':'" + FOUNDER.uuid + "','reason':'boring','text':''}")));
        long second = Js.num(founder.ok("{'op':'report','uuid':'" + SARAH.uuid + "','reason':'skin','text':''}"), "id", 0);
        assertTrue(second > first);

        // the newest first, in pages
        assertEquals(List.of(second, first), reports("?status=open"));
        assertEquals(List.of(first), reports("?status=open&before=" + second));
        assertEquals(List.of(), reports("?status=open&before=" + first));
        JsonObject entry = Js.list(data(MOD, "GET " + REPORTS + "?status=open"), "reports", r -> r).get(1);
        for (String part : List.of(TOBY.uuid, SARAH.uuid, "insult", "Beleidigt mich")) {
            assertTrue(entry.toString().contains(part), part + " in " + entry);
        }

        JsonObject close = Js.obj().put("status", "closed").put("note", "Verwarnt, siehe Chat").json();
        for (Profile p : List.of(TOBY, SARAH)) {
            refused(403, "not_allowed", p, "GET " + REPORTS + "?status=open", null);
            refused(403, "not_allowed", p, "PATCH " + REPORTS + "/" + first, close);
        }
        refused(400, "invalid_request", MOD, "GET " + REPORTS + "?status=lost", null);
        refused(400, "invalid_request", MOD, "PATCH " + REPORTS + "/" + first, Js.obj().put("status", "gone").put("note", "").json());
        data(MOD, "PATCH " + REPORTS + "/" + first, close);
        refused(404, "not_found", MOD, "PATCH " + REPORTS + "/" + 999, close);
        assertEquals(List.of(second), reports("?status=open"));
        assertTrue(reports("?status=closed").contains(first));

        // who reported sees the own words, not those of the team; who was reported sees nothing at all
        String mine = data(TOBY, "GET me/export").toString();
        assertTrue(mine.contains("Beleidigt mich"), mine);
        assertFalse(mine.contains("Verwarnt, siehe Chat") || mine.contains(MOD.uuid), mine);
        String theirs = data(SARAH, "GET me/export").toString();
        assertFalse(theirs.contains("Beleidigt mich") || theirs.contains("Verwarnt, siehe Chat") || theirs.contains("insult"), theirs);
        sarah.wire.sync();
        assertEquals(told + 1, sarah.told.size(), () -> "told about it: " + sarah.told.subList(told, sarah.told.size()));

        toby.ok("{'op':'report','uuid':'" + SARAH.uuid + "','reason':'spam','text':'Wieder'}"); // the first one is closed
        int[] accepted = {2};
        for (int i = 0; i < 8; i++) {
            Profile other = new Profile(String.format("%032x", 0xb0 + i), "Other" + i);
            login(other);
            String code = toby.code("{'op':'report','uuid':'" + other.uuid + "','reason':'spam','text':''}");
            accepted[0] += code.equals("ok") ? 1 : 0;
        }
        assertEquals(5, accepted[0], "reports of one player in a day");
    }
}
