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

import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A database a server of phase 1 (schema version 6) filled loses nothing with version 7, and that server can take over again
 * afterwards: {@code phase1-statements.sql} holds what it sends, word for word. The same for a server of phase 2 (version 7) and
 * {@code phase2-statements.sql}.
 */
@Timeout(180)
class MigrationTest {
    private static final Profile MAX = SocialServerTest.MAX;
    private static final Profile TOBY = SocialServerTest.TOBY;
    private static final Profile SARAH = SocialServerTest.SARAH;
    private static final Profile BANNED = new Profile("44444444444444444444444444444444", "Gesperrt");
    private static final Profile LEAVING = new Profile("55555555555555555555555555555555", "Leaving");
    private static final Profile LATER = new Profile("66666666666666666666666666666666", "Later");
    private static final String DM = Conv.dm(MAX.uuid, TOBY.uuid);
    private static final long SEEN = 1_700_000_000_000L;
    private static final long DAY = 24 * 3_600_000L;
    private static final String[] PHASE_1 = {"V1__init.sql", "V2__releases.sql", "V3__launcher.sql", "V4__addons.sql",
            "V5__message_ids.sql",
            "V6__foundation.sql"};

    private static final AtomicInteger DATABASES = new AtomicInteger();
    private static TestPostgres postgres;
    private static List<String> statements;
    private static List<String> statements2;

    private final long now = System.currentTimeMillis();
    private final List<TestPlayer> players = new ArrayList<>();
    private String url;
    private Main.Running server;

    @BeforeAll
    static void startDatabase() throws IOException {
        Log.quiet = true;
        postgres = new TestPostgres();
        statements = lines("/phase1-statements.sql");
        statements2 = lines("/phase2-statements.sql");
    }

    private static List<String> lines(String name) throws IOException {
        return resource(name).lines().filter(l -> !l.isBlank() && !l.startsWith("--")).toList();
    }

    @AfterAll
    static void stopDatabase() throws IOException {
        if (postgres != null) {
            postgres.close();
        }
    }

    @BeforeEach
    void phase1() throws Exception {
        url = postgres.create("lumora_migration_" + DATABASES.incrementAndGet());
        try (Connection c = connect(); Statement st = c.createStatement()) {
            st.execute("CREATE TABLE schema_version (version INTEGER PRIMARY KEY, applied BIGINT NOT NULL)");
            for (int i = 0; i < PHASE_1.length; i++) {
                for (String part : PgStore.statements(resource("/db/" + PHASE_1[i]))) {
                    st.execute(part);
                }
                old(c, "INSERT INTO schema_version", i + 1, SEEN);
            }
            fill(c);
        }
    }

    @AfterEach
    void stop() {
        players.forEach(TestPlayer::close);
        players.clear();
        if (server != null) {
            server.close();
            server = null;
        }
    }

    private static String resource(String name) throws IOException {
        try (InputStream in = MigrationTest.class.getResourceAsStream(name)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private Connection connect() throws SQLException {
        return DriverManager.getConnection(url, TestPostgres.USER, null);
    }

    /** Runs the first statement of the old server that starts like this. */
    private static int old(Connection c, String start, Object... args) throws SQLException {
        return run(statements, c, start, args);
    }

    /** The same with the server of phase 2. */
    private static int old2(Connection c, String start, Object... args) throws SQLException {
        return run(statements2, c, start, args);
    }

    private static int run(List<String> all, Connection c, String start, Object... args) throws SQLException {
        String sql = all.stream().filter(s -> s.startsWith(start)).findFirst().orElseThrow(() -> new AssertionError(start));
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < args.length; i++) {
                ps.setObject(i + 1, args[i]);
            }
            return ps.execute() ? 0 : ps.getUpdateCount();
        }
    }

    private static void user(Connection c, Profile p, long lastSeen) throws SQLException {
        old(c, "INSERT INTO users", p.uuid, p.name, SEEN - DAY, lastSeen);
        old(c, "INSERT INTO minecraft_accounts", p.uuid, p.name, SEEN - DAY);
    }

    /** What a server of phase 1 has stored after some time. */
    private void fill(Connection c) throws SQLException {
        int n = 0;
        for (Profile p : List.of(MAX, TOBY, SARAH, BANNED, LEAVING)) {
            user(c, p, SEEN + n++);
        }
        old(c, "INSERT INTO minecraft_accounts", TOBY.uuid, "TobyBefore", SEEN - 9 * DAY);
        old(c, "UPDATE users SET role", "founder", MAX.uuid);
        old(c, "UPDATE users SET status", "banned", BANNED.uuid);
        old(c, "INSERT INTO deletion_jobs", LEAVING.uuid, now, now + 10 * DAY);
        old(c, "INSERT INTO friendships", MAX.uuid, TOBY.uuid, SEEN - 5);
        old(c, "INSERT INTO friendships", TOBY.uuid, SARAH.uuid, SEEN - 6);
        old(c, "INSERT INTO friendships", MAX.uuid, LEAVING.uuid, SEEN - 7);
        old(c, "INSERT INTO friend_requests", SARAH.uuid, MAX.uuid, now - 3_600_000);
        old(c, "INSERT INTO friend_requests", LEAVING.uuid, TOBY.uuid, now - 30 * DAY);
        old(c, "INSERT INTO blocked_users", MAX.uuid, BANNED.uuid, SEEN);
        old(c, "INSERT INTO user_groups", "gruppe000001", "Bauteam", "Wir bauen", "flag", 0x8B5CF6, MAX.uuid, SEEN);
        old(c, "INSERT INTO group_roles", "gruppe000001", "owner", "Besitzer", "crown", 0x8B5CF6, true, 0);
        old(c, "INSERT INTO group_roles", "gruppe000001", "member", "Mitglied", "circle", 0, false, 1);
        old(c, "INSERT INTO group_roles", "gruppe000001", "planer01", "Planer", "star", 0x4F7CFF, true, 2);
        old(c, "INSERT INTO group_members", "gruppe000001", MAX.uuid, "owner", SEEN, 0);
        old(c, "INSERT INTO group_members", "gruppe000001", TOBY.uuid, "planer01", SEEN + 1, 1);
        old(c, "INSERT INTO conversations", DM, "dm", SEEN);
        old(c, "INSERT INTO conversations", "g:gruppe000001", "group", SEEN);
        old(c, "INSERT INTO messages", 1, DM, MAX.uuid, "Hallo Toby", SEEN + 1, null, false, "n1");
        old(c, "INSERT INTO messages", 2, DM, TOBY.uuid, "Hallo Max \ud83d\ude00", SEEN + 2, SEEN + 3, false, null);
        old(c, "INSERT INTO messages", 3, DM, TOBY.uuid, "", SEEN + 4, null, true, "n3");
        old(c, "INSERT INTO messages", 4, "g:gruppe000001", MAX.uuid, "Hallo Gruppe", SEEN + 5, null, false, "n4");
        old(c, "UPDATE counters SET value", 41);
        old(c, "INSERT INTO conversation_members", DM, MAX.uuid, 2, false);
        old(c, "INSERT INTO conversation_members", DM, TOBY.uuid, 1, true);
        old(c, "INSERT INTO user_settings", TOBY.uuid, "friends_of_friends", "busy", SEEN, false);
        old(c, "INSERT INTO user_settings", SARAH.uuid, "nobody", "invisible", SEEN, true);
        old(c, "INSERT INTO settings_global", "friends.max", 123, MAX.uuid, SEEN);
        old(c, "INSERT INTO account_sanctions (uuid, kind, reason, issued_by", SARAH.uuid, "mute", "Spam", MAX.uuid, now, now + DAY);
        old(c, "INSERT INTO audit_logs", SEEN, MAX.uuid, "login", null, "game");
    }

    private void start() throws IOException {
        server = Main.start(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), new PgStore(url, TestPostgres.USER, null), null,
                true, true);
    }

    private TestPlayer login(Profile p) throws IOException {
        TestPlayer t = TestPlayer.login(server.port(), p);
        players.add(t);
        return t;
    }

    /** All rows of all tables, by table, with the columns there were before. */
    private static Map<String, List<String>> dump(Connection c, Map<String, String> columns) throws SQLException {
        Map<String, List<String>> all = new TreeMap<>();
        for (Map.Entry<String, String> t : columns.entrySet()) {
            List<String> rows = new ArrayList<>();
            try (Statement st = c.createStatement();
                 ResultSet rs = st.executeQuery("SELECT CAST(ROW(" + t.getValue() + ") AS TEXT) FROM " + t.getKey() + " ORDER BY 1")) {
                while (rs.next()) {
                    rows.add(rs.getString(1));
                }
            }
            all.put(t.getKey(), rows);
        }
        return all;
    }

    private static Map<String, String> columns(Connection c) throws SQLException {
        Map<String, String> all = new TreeMap<>();
        try (Statement st = c.createStatement(); ResultSet rs = st.executeQuery("SELECT table_name, column_name "
                + "FROM information_schema.columns "
                + "WHERE table_schema = 'public' ORDER BY table_name, ordinal_position")) {
            while (rs.next()) {
                all.merge(rs.getString(1), rs.getString(2), (a, b) -> a + ", " + b);
            }
        }
        return all;
    }

    private static List<String> names(JsonObject o, String list) {
        return Js.list(o, list, f -> Js.str(Js.obj(f, "profile"), "name", "")).stream().sorted().toList();
    }

    @Test
    void nothingIsLost() throws Exception {
        Map<String, String> columns;
        Map<String, List<String>> before;
        try (Connection c = connect()) {
            columns = columns(c);
            before = dump(c, columns);
        }
        assertTrue(before.get("messages").size() == 4 && before.get("role_permissions").size() > 3, before.toString());

        for (int i = 0; i < 2; i++) { // the second time there is nothing left to do
            new PgStore(url, TestPostgres.USER, null).close();
            try (Connection c = connect(); Statement st = c.createStatement()) {
                assertTrue(SocialServerPgTest.count(st, "SELECT MAX(version) FROM schema_version") >= 7);
                assertEquals(SocialServerPgTest.count(st, "SELECT MAX(version) FROM schema_version"),
                        SocialServerPgTest.count(st, "SELECT COUNT(*) FROM schema_version"));
                Map<String, List<String>> after = dump(c, columns);
                before.forEach((table, rows) -> {
                    List<String> lost = new ArrayList<>(rows);
                    after.get(table).forEach(lost::remove);
                    assertEquals(List.of(), lost, table);
                    if (!List.of("schema_version", "counters", "role_permissions").contains(table)) {
                        assertEquals(rows.size(), after.get(table).size(), table);
                    }
                });
            }
        }
    }

    @Test
    void thePlayersFindEverythingAsItWas() throws Exception {
        start();
        TestPlayer max = login(MAX);
        JsonObject w = max.welcome;
        assertEquals("founder", Js.str(Js.obj(w, "self"), "rank", ""));
        assertEquals(List.of(LEAVING.name, TOBY.name), names(w, "friends"));
        assertEquals(SEEN - 5, Js.num(TestPlayer.friend(w, TOBY), "since", 0));
        assertEquals(List.of(SARAH.name), names(w, "requests"));
        assertEquals(List.of(BANNED.uuid), Js.list(w, "blocked", b -> Js.str(b, "uuid", "")));
        JsonObject group = Js.list(w, "groups", g -> g).get(0);
        assertEquals(List.of("Besitzer", "Mitglied", "Planer"), Js.list(group, "roles", r -> Js.str(r, "name", "")));
        assertEquals(List.of("owner", "planer01"), Js.list(group, "members", m -> Js.str(m, "role", "")));
        max.ok("{'op':'msg.history','conv':'" + DM + "','before':0,'limit':50}");
        assertEquals(List.of("Hallo Toby", "Hallo Max \ud83d\ude00", ""), Js.list(max.await("history", o -> true), "messages",
                m -> Js.str(m, "text", "")));
        max.ok("{'op':'msg.send','conv':'" + DM + "','text':'weiter','nonce':'after'}");
        assertEquals(41, Js.num(Js.obj(max.await("msg", o -> true), "message"), "id", 0), "no id is given twice");

        TestPlayer toby = login(TOBY);
        JsonObject dm = Js.list(toby.welcome, "conversations", c -> c).stream()
                .filter(c -> DM.equals(Js.str(c, "conv", ""))).findFirst().orElseThrow();
        assertEquals(1, Js.num(dm, "lastRead", 0));
        assertTrue(Js.bool(dm, "muted", false));
        JsonObject settings = Js.obj(toby.welcome, "settings");
        assertEquals("busy", Js.str(settings, "presenceMode", ""));
        assertEquals("friends_of_friends", Js.str(settings, "requestPolicy", ""));
        assertEquals(false, Js.bool(settings, "showBadge", true));

        assertEquals("account.muted_until", login(SARAH).code("{'op':'msg.send','conv':'" + Conv.dm(TOBY.uuid, SARAH.uuid)
                + "','text':'x','nonce':'s'}"));
        assertEquals(now + 10 * DAY, Js.num(Js.obj(login(LEAVING).await("account", o -> true), "deletion"), "due", 0));
        try (WireClient c = WireClient.open(server.port(), o -> { })) {
            c.send(Js.op("hello").put("v", 1).put("profile", BANNED.json()).put("client", "game").put("version", "test").toString());
            c.expect("challenge");
            c.send("{\"op\":\"login\"}");
            assertEquals("account.banned", Js.str(c.expect("rejected"), "code", ""));
        }
        assertEquals(123, Js.list(server.hub().settings(), "settings", s -> s).stream()
                .filter(s -> "friends.max".equals(Js.str(s, "key", "")))
                .mapToLong(s -> Js.num(s, "value", 0)).findFirst().orElse(0));
    }

    @Test
    void theNewThingsStartWithWhatIsKnown() throws Exception {
        start();
        TestPlayer max = login(MAX);
        // when a friend was last seen, unless the friend was invisible: nobody was to know then either
        assertEquals(SEEN + 1, Js.num(TestPlayer.friend(max.welcome, TOBY), "lastSeen", 0));
        TestPlayer toby = login(TOBY);
        assertEquals(0, Js.num(TestPlayer.friend(toby.welcome, SARAH), "lastSeen", 0));
        // old requests are open for the usual time from now on
        for (JsonObject r : List.of(Js.list(max.welcome, "requests", x -> x).get(0), Js.list(toby.welcome, "requests", x -> x).get(0))) {
            long expires = Js.num(r, "expires", 0);
            assertTrue(expires > now + 6 * DAY && expires <= System.currentTimeMillis() + 7 * DAY + 60_000, r.toString());
        }
        // what everybody was allowed until now stays allowed
        Map<Profile, String> requests = Map.of(MAX, "everyone", TOBY, "friends_of_friends", SARAH, "nobody");
        for (Map.Entry<Profile, String> e : requests.entrySet()) {
            JsonObject levels = Js.obj(login(e.getKey()).await("privacy", o -> true), "levels");
            assertEquals(e.getValue(), Js.str(levels, "requests", ""), e.getKey().name);
            assertEquals("everyone", Js.str(levels, "party", ""), e.getKey().name);
            assertEquals("friends", Js.str(levels, "online", ""), e.getKey().name);
        }
        JsonObject metas = max.await("friend.meta", o -> true);
        assertEquals(0, Js.obj(metas, "friends").size() + metas.getAsJsonArray("folders").size());
    }

    // ------------------------------------------------------------------ the old server on the new database

    @Test
    void everyStatementOfPhase1StillFitsTheDatabase() throws Exception {
        allFit(statements);
    }

    @Test
    void everyStatementOfPhase2StillFitsTheDatabase() throws Exception {
        allFit(statements2);
    }

    private void allFit(List<String> statements) throws Exception {
        new PgStore(url, TestPostgres.USER, null).close();
        assertTrue(statements.size() > 100);
        List<String> broken = new ArrayList<>();
        try (Connection c = connect()) {
            for (String sql : statements) {
                try (PreparedStatement ps = c.prepareStatement(sql)) {
                    ps.getParameterMetaData().getParameterCount(); // the database checks names and types for this
                    ps.getMetaData();
                    if (sql.startsWith("SELECT") && !sql.contains("?")) {
                        ps.executeQuery().close();
                    }
                } catch (SQLException e) {
                    broken.add(sql + "\n  " + e.getMessage());
                }
            }
        }
        assertEquals(List.of(), broken);
    }

    @Test
    void phase1TakesOverAgainAndBothKeepTheirData() throws Exception {
        start();
        TestPlayer max = login(MAX);
        TestPlayer toby = login(TOBY);
        TestPlayer leaving = login(LEAVING);
        JsonObject folder = max.ok("{'op':'friend.folder.save','position':1,'color':0,'icon':'star'}");
        for (Profile p : List.of(TOBY, LEAVING)) {
            max.ok("{'op':'friend.meta','uuid':'" + p.uuid + "','favorite':true,'folders':[" + folder.get("id") + "]}");
            max.ok("{'op':'privacy.exception','uuid':'" + p.uuid + "','key':'server','allow':false}");
        }
        leaving.ok("{'op':'friend.folder.save','position':1,'color':0,'icon':'star'}");
        leaving.ok("{'op':'friend.meta','uuid':'" + MAX.uuid + "','pinned':true,'folders':[1]}");
        leaving.ok("{'op':'privacy.set','key':'online','level':'nobody'}");
        leaving.ok("{'op':'privacy.exception','uuid':'" + MAX.uuid + "','key':'online','allow':true}");
        leaving.ok("{'op':'status.text.set','text':'Bald weg','emoji':'wave','until':0}");
        leaving.ok("{'op':'report','uuid':'" + TOBY.uuid + "','reason':'spam','text':'Zu viele Nachrichten'}");
        toby.ok("{'op':'report','uuid':'" + LEAVING.uuid + "','reason':'name','text':''}");
        toby.ok("{'op':'status.text.set','text':'Bin da','emoji':'','until':0}");
        toby.ok("{'op':'friend.decline','uuid':'" + LEAVING.uuid + "'}");
        stop();

        try (Connection c = connect()) {
            old(c, "INSERT INTO counters"); // its start
            for (String sql : statements) {
                if (sql.startsWith("SELECT") && !sql.contains("?")) {
                    c.createStatement().executeQuery(sql).close();
                }
            }
            user(c, LATER, now);
            old(c, "INSERT INTO users", MAX.uuid, MAX.name, SEEN - DAY, now);
            old(c, "INSERT INTO user_settings", SARAH.uuid, "everyone", "online", now, true);
            old(c, "INSERT INTO user_settings", LATER.uuid, "nobody", "online", now, true);
            assertEquals(1, old(c, "DELETE FROM friendships", MAX.uuid, TOBY.uuid));
            assertEquals(1, old(c, "DELETE FROM friend_requests", SARAH.uuid, MAX.uuid));
            old(c, "INSERT INTO friend_requests", LATER.uuid, MAX.uuid, now);
            old(c, "INSERT INTO blocked_users", TOBY.uuid, BANNED.uuid, now);
            old(c, "INSERT INTO messages", 60, "g:gruppe000001", TOBY.uuid, "Vom alten Server", now, null, false, "o1");
            old(c, "UPDATE counters SET value", 61);
            old(c, "UPDATE messages SET", "Hallo Toby!", now, false, 1);
            old(c, "INSERT INTO conversation_members", DM, TOBY.uuid, 2, false);
            old(c, "INSERT INTO account_sanctions (uuid, kind, reason, issued_by", TOBY.uuid, "warning", "x", MAX.uuid, now, 0);
            old(c, "INSERT INTO settings_global", "friends.max", 124, MAX.uuid, now);
            try (PreparedStatement ps = c.prepareStatement("INSERT INTO conversation_shown_reads (conv, uuid, viewer, shown) "
                    + "VALUES (?, ?, ?, 1)")) { // the old server does not know this table
                ps.setString(1, DM);
                ps.setString(2, MAX.uuid);
                ps.setString(3, LEAVING.uuid);
                ps.executeUpdate();
            }
            try (PreparedStatement ps = c.prepareStatement("INSERT INTO user_reports (id, reporter, target, reason, text, created, status, "
                    + "closed, closed_by) VALUES (1000, ?, ?, 'spam', '', 1, 'closed', 2, ?)")) { // had been a moderator
                ps.setString(1, TOBY.uuid);
                ps.setString(2, MAX.uuid);
                ps.setString(3, LEAVING.uuid);
                ps.executeUpdate();
            }
            delete(c, LEAVING.uuid);
        }

        start();
        max = login(MAX);
        toby = login(TOBY);
        assertEquals(List.of(), names(max.welcome, "friends"));
        assertEquals(List.of(LATER.name), names(max.welcome, "requests"));
        assertEquals(List.of(SARAH.name), names(toby.welcome, "friends"));
        assertEquals("Bin da", Js.str(Js.obj(Js.obj(toby.welcome, "settings"), "statusText"), "text", ""));
        // how a friend was sorted goes with the friendship, also if the old server ended it
        JsonObject metas = max.await("friend.meta", o -> Js.bool(o, "full", false));
        assertNull(Js.obj(Js.obj(metas, "friends"), TOBY.uuid));
        assertEquals(1, metas.getAsJsonArray("folders").size());
        max.ok("{'op':'msg.history','conv':'g:gruppe000001','before':0,'limit':50}");
        assertEquals(List.of("Hallo Gruppe", "Vom alten Server"), Js.list(max.await("history", o -> true), "messages",
                m -> Js.str(m, "text", "")));
        max.ok("{'op':'friend.accept','uuid':'" + LATER.uuid + "'}");
        assertEquals("nobody", Js.str(Js.obj(login(LATER).await("privacy", o -> true), "levels"), "requests", ""));
        assertNotNull(TestPlayer.friend(login(SARAH).welcome, TOBY));
        try (Connection c = connect(); Statement st = c.createStatement()) {
            assertEquals(List.of(), TestPostgres.everywhere(c, LEAVING.uuid), "the old server deletes the new things as well");
            assertEquals(1, SocialServerPgTest.count(st, "SELECT COUNT(*) FROM user_reports WHERE reporter IS NULL AND status = 'open'"));
        }
        stop();
        start(); // and what the new server made of it can be read again
        assertEquals(List.of(LATER.name), names(login(MAX).welcome, "friends"));
    }

    // ------------------------------------------------------------------ from phase 2 on

    private static final List<String> KEYS = List.of("user_identities", "identity_resets", "user_devices", "device_requests",
            "key_packages", "recovery_blobs");
    private static final List<String> CHATS = List.of("mls_groups", "mls_members", "mls_entries", "mls_deliveries",
            "chat_groups", "chat_group_roles", "chat_group_members", "chat_group_invites", "chat_group_links",
            "chat_files", "server_keys");
    private static final List<String> PROFILES = List.of("user_profiles", "profile_links", "profile_servers", "user_playtime",
            "friend_playtime", "notifications");
    private static final List<String> DISCOVER = List.of("user_discover", "follows", "discover_hidden", "activities", "worn_cosmetics",
            "friend_servers");

    /** Makes the database one of version 7, with some of what phase 2 brought. */
    private void phase2(Connection c) throws Exception {
        try (Statement st = c.createStatement()) {
            for (String part : PgStore.statements(resource("/db/V7__friends_status_privacy.sql"))) {
                st.execute(part);
            }
        }
        old2(c, "INSERT INTO schema_version", 7, SEEN);
        old2(c, "INSERT INTO friend_folders", MAX.uuid, 1, 5, 0x8B5CF6, "star");
        old2(c, "INSERT INTO friend_meta", MAX.uuid, TOBY.uuid, true, false, 7, 0);
        old2(c, "INSERT INTO friend_folder_members", MAX.uuid, TOBY.uuid, 1);
        old2(c, "INSERT INTO user_privacy (", TOBY.uuid, "online", "nobody");
        old2(c, "INSERT INTO user_privacy_exceptions", TOBY.uuid, MAX.uuid, "online", true);
        old2(c, "INSERT INTO user_status", MAX.uuid, "Baue gerade", "house", 0L, "", "", 0L);
        old2(c, "INSERT INTO friend_request_cooldowns", LEAVING.uuid, SARAH.uuid, now + DAY);
        old2(c, "INSERT INTO conversation_shown_reads", DM, MAX.uuid, TOBY.uuid, 1L);
        old2(c, "INSERT INTO user_reports", 1L, LEAVING.uuid, TOBY.uuid, "spam", "Zu viel", now);
    }

    @Test
    void nothingOfPhase2IsLost() throws Exception {
        Map<String, String> columns;
        Map<String, List<String>> before;
        try (Connection c = connect()) {
            phase2(c);
            columns = columns(c);
            columns.remove("schema_version");
            columns.remove("counters"); // counts the starts
            before = dump(c, columns);
        }
        new PgStore(url, TestPostgres.USER, null).close();
        try (Connection c = connect(); Statement st = c.createStatement()) {
            assertEquals(before, dump(c, columns), "versions 8 to 13 only add");
            assertEquals(columns.size() + 2 + KEYS.size() + CHATS.size() + PROFILES.size() + DISCOVER.size(), columns(c).size());
            for (String table : KEYS) {
                assertEquals(0, SocialServerPgTest.count(st, "SELECT COUNT(*) FROM " + table), table);
            }
        }
        start();
        TestPlayer max = login(MAX);
        assertTrue(Js.bool(Js.obj(Js.obj(max.await("friend.meta", o -> true), "friends"), TOBY.uuid), "favorite", false));
        assertNull(TestPc.identityOf(max, TOBY.uuid));
        new TestPc(MAX.uuid, "PC").create(max);
        assertNotNull(TestPc.identityOf(max, MAX.uuid));
    }

    /** The new server had to be taken back for a while: nobody loses keys, and who is deleted meanwhile is gone with them. */
    @Test
    void phase2TakesOverAgainAndTheKeysStay() throws Exception {
        try (Connection c = connect()) {
            phase2(c);
        }
        start();
        TestPlayer max = login(MAX);
        TestPc a = new TestPc(MAX.uuid, "PC").create(max);
        a.hello(max, E2ee.GAME);
        assertEquals(3, a.packages(max, E2ee.GAME, 3, true));
        String written = a.backUp(max);
        TestPlayer leaving = login(LEAVING);
        TestPc theirs = new TestPc(LEAVING.uuid, "Weg").create(leaving);
        theirs.hello(leaving, E2ee.GAME);
        theirs.packages(leaving, E2ee.GAME, 2, true);
        theirs.backUp(leaving);
        new TestPc(LEAVING.uuid, "Wartet").register(leaving);
        assertTrue(new TestPc(LEAVING.uuid, "Neu").reset(leaving).has("due"));
        assertEquals(1, TestPc.claim(login(TOBY), MAX.uuid).size());
        stop();

        try (Connection c = connect(); Statement st = c.createStatement()) {
            for (String table : KEYS) {
                assertTrue(SocialServerPgTest.count(st, "SELECT COUNT(*) FROM " + table) > 0, table);
            }
            old2(c, "INSERT INTO counters"); // its start
            for (String sql : statements2) {
                if (sql.startsWith("SELECT") && !sql.contains("?")) {
                    st.executeQuery(sql).close();
                }
            }
            old2(c, "INSERT INTO users", MAX.uuid, MAX.name, SEEN - DAY, now, now, 2);
            old2(c, "INSERT INTO messages", 70L, DM, MAX.uuid, "Von Phase 2", now, null, false, "p2");
            old2(c, "UPDATE counters SET value = ?", 71L);
            String uuid = LEAVING.uuid;
            old2(c, "INSERT INTO account_sanctions (uuid, kind, reason, issued) SELECT", now, uuid);
            old2(c, "DELETE FROM account_sanctions WHERE uuid", uuid, now);
            for (String sql : List.of("UPDATE account_sanctions SET issued_by", "UPDATE account_sanctions SET lifted_by",
                    "UPDATE settings_global SET changed_by", "DELETE FROM user_reports WHERE reporter", "UPDATE audit_logs SET detail",
                    "UPDATE audit_logs SET actor", "UPDATE audit_logs SET target")) {
                old2(c, sql, uuid);
            }
            old2(c, "DELETE FROM conversations WHERE kind", "dm:" + uuid + ":%", "dm:%:" + uuid);
            old2(c, "UPDATE user_groups g SET owner", uuid);
            old2(c, "DELETE FROM user_groups WHERE owner", uuid);
            old2(c, "DELETE FROM users WHERE uuid", uuid);
            for (String left : List.of(uuid, theirs.id, theirs.device(E2ee.GAME), theirs.device(E2ee.LAUNCHER), "Weg", "Wartet", "Neu")) {
                assertEquals(List.of(), TestPostgres.everywhere(c, left), left);
            }
            assertEquals(0, SocialServerPgTest.count(st, "SELECT COUNT(*) FROM key_packages k WHERE NOT EXISTS "
                    + "(SELECT 1 FROM user_devices d WHERE d.id = k.device AND d.uuid = '" + MAX.uuid + "')"));
            assertEquals(1, SocialServerPgTest.count(st, "SELECT COUNT(*) FROM recovery_blobs"));
        }

        start();
        max = login(MAX);
        assertArrayEquals(a.list.bytes(), TestPc.read(Js.obj(TestPc.e2ee(max), "identity"), MAX.uuid).bytes());
        a.hello(max, E2ee.GAME);
        byte[] blob = E2ee.b64(Js.str(max.ok("{'op':'recovery.get'}"), "data", ""));
        assertNotNull(E2ee.open(E2ee.recoveryKey(written), MAX.uuid, 1, a.pinned, blob));
        TestPlayer toby = login(TOBY);
        for (boolean last : new boolean[]{false, false, true}) {
            assertEquals(last, TestPc.claim(toby, MAX.uuid).get(a.device(E2ee.GAME)).lastResort, "one was given out before");
        }
    }

    /** The statements for the deletion of an account, in the order of phase 1. */
    private void delete(Connection c, String uuid) throws SQLException {
        old(c, "INSERT INTO account_sanctions (uuid, kind, reason, issued) SELECT", now, uuid);
        old(c, "DELETE FROM account_sanctions WHERE uuid", uuid, now);
        old(c, "UPDATE account_sanctions SET issued_by", uuid);
        old(c, "UPDATE account_sanctions SET lifted_by", uuid);
        old(c, "UPDATE settings_global SET changed_by", uuid);
        old(c, "UPDATE audit_logs SET detail", uuid);
        old(c, "UPDATE audit_logs SET actor", uuid);
        old(c, "UPDATE audit_logs SET target", uuid);
        old(c, "DELETE FROM conversations WHERE kind", "dm:" + uuid + ":%", "dm:%:" + uuid);
        old(c, "UPDATE user_groups g SET owner", uuid);
        old(c, "DELETE FROM user_groups WHERE owner", uuid);
        old(c, "DELETE FROM users WHERE uuid", uuid);
    }
}
