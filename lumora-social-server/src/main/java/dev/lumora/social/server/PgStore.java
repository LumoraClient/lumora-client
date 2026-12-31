package dev.lumora.social.server;

import dev.lumora.social.Conv;
import dev.lumora.social.Js;
import dev.lumora.social.Rules;
import dev.lumora.social.model.Activity;
import dev.lumora.social.model.ChatMessage;
import dev.lumora.social.model.Discover;
import dev.lumora.social.model.Folder;
import dev.lumora.social.model.FriendMeta;
import dev.lumora.social.model.Notice;
import dev.lumora.social.model.PlayTime;
import dev.lumora.social.model.Privacy;
import dev.lumora.social.model.ProfileInfo;
import dev.lumora.social.model.Role;
import dev.lumora.social.model.SharedServer;
import dev.lumora.social.model.StatusText;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Savepoint;
import java.sql.Statement;
import java.sql.Types;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

/**
 * PostgreSQL storage (see {@code db/V*.sql}). The server keeps working on its in-memory {@link State}, which notes what
 * changed. Only those accounts and groups are read, compared with what was written last, and the rows that differ are
 * written in one transaction together with the queued new, edited and deleted messages. If the database is unreachable,
 * nothing is lost: the transaction is rolled back, the queue and the notes stay and the next save (one second later)
 * tries again on a fresh connection.
 *
 * <p>A change nobody noted would only be missing after a restart. So every entry is compared with what was written about
 * every ten minutes, a small part at a time ({@link #checkNext}), and all of them when the server stops. What is found
 * that way is written, and the log says that a note was missing.
 *
 * <p>Only one server may work on a database, see {@link #claim}. Commands of the administrator only change roles, bans and
 * tokens and run next to it.
 *
 * <p>Connection settings come from the environment (never from the code): {@code LUMORA_DB_URL}
 * ({@code jdbc:postgresql://host/db}), {@code LUMORA_DB_USER}, {@code LUMORA_DB_PASSWORD}.
 */
final class PgStore implements Persistence {
    /** Migrations in order; each runs once, inside a transaction. */
    private static final String[] MIGRATIONS = {"V1__init.sql", "V2__releases.sql", "V3__launcher.sql", "V4__addons.sql",
            "V5__message_ids.sql", "V6__foundation.sql", "V7__friends_status_privacy.sql", "V8__keys.sql", "V9__chat.sql",
            "V10__groups.sql", "V11__profiles_notifications.sql", "V12__discover.sql",
            "V13__files_proof.sql"};
    /** Parts of a full comparison; the hub asks for one every ten seconds. */
    private static final int CHECKS = 60;
    /** Exports read a lot, each on a connection of its own. */
    private static final int EXPORTS = 2;
    /** How long a nonce is recognised after a restart. */
    private static final long NONCES_MS = 7L * 24 * 3600 * 1000;
    /** Audit entries kept in memory while the database cannot be reached; the oldest go first. */
    private static final int AUDITS_MAX = 10_000;

    /** The key of the lock a running server holds ("lumora" in ASCII); locks are separate for each database. */
    private static final long SERVER_LOCK = 0x6c756d6f7261L;
    /** How long a new server waits for the old one to save and end (shortened by tests). */
    static long lockWaitMs = 30_000;
    /** How often a write checks that the lock is still held (shortened by tests). */
    static long lockCheckMs = 5_000;

    private final String url;
    private final Properties props;
    private Connection db;
    /** Holds the lock of the server as long as it is open; null while this is no running server. */
    private Connection guard;
    /** The number of this start in the database; 0 if this is no running server. */
    private long start;
    private long guardChecked;

    /** @param key "a|b" for composite keys */
    record Row(String table, String key) {
    }

    /** Rows as written last, for each part of the state: the values in SQL order. */
    private final Map<State.Key, Map<Row, List<Object>>> written = new HashMap<>();
    /** Conversations known to exist in the database. */
    private final Set<String> conversations = new HashSet<>();
    private long writtenNextId;

    private record NewMessage(ChatMessage message, String nonce) {
    }

    private record NewEntry(ChatEntry entry, List<String> devices) {
    }

    private record Drop(String conv, String device, long n) {
    }

    /** What happened since the last write; the one that is being filled is guarded by {@link #lock}. */
    private static final class Queue {
        final List<NewMessage> inserts = new ArrayList<>();
        final Map<Long, ChatMessage> updates = new LinkedHashMap<>();
        final Set<String> convDeletes = new HashSet<>();
        final Set<String> accountDeletes = new HashSet<>();
        final List<Object[]> audits = new ArrayList<>();
        final List<Report> reports = new ArrayList<>();
        // written in this order; what is acknowledged or dropped has a number and never means an entry that came after it
        /** Null for one that is gone. */
        final Map<String, Circle> circles = new LinkedHashMap<>();
        final Map<String, ChatGroup> groups = new LinkedHashMap<>();
        final List<NewEntry> entries = new ArrayList<>();
        final Map<String, Long> acks = new LinkedHashMap<>();
        final List<Drop> drops = new ArrayList<>();
        /** Null for one that is gone. */
        final Map<String, StoredFile> files = new LinkedHashMap<>();

        /** Whether the group of a chat was deleted meanwhile: perhaps the database never had it. */
        boolean gone(String conv) {
            String id = Conv.groupId(conv);
            return id != null && circles.containsKey(id) && circles.get(id) == null;
        }

        boolean isEmpty() {
            return inserts.isEmpty() && updates.isEmpty() && convDeletes.isEmpty() && accountDeletes.isEmpty() && audits.isEmpty()
                    && reports.isEmpty() && circles.isEmpty() && groups.isEmpty() && entries.isEmpty() && acks.isEmpty() && drops.isEmpty()
                    && files.isEmpty();
        }
    }

    /**
     * Parts of the state as they are to be written.
     *
     * @param noted those that were noted as changed; the others are only compared
     * @param whole all there are: what else was written is gone
     */
    private record Changes(Map<State.Key, Map<Row, List<Object>>> now, Set<State.Key> noted, boolean whole) {
    }

    /** What differs from the last write, by table. */
    private static final class Diff {
        final Map<String, Map<String, List<Object>>> upserts = new HashMap<>();
        final Map<String, Set<String>> deletes = new HashMap<>();
        /** Players with a name they did not have before. */
        final Map<String, String> names = new LinkedHashMap<>();
        int rows;
    }

    private final Object lock = new Object();
    private Queue queue = new Queue();
    /** What could not be written, guarded by {@link #lock}. */
    private final Set<State.Key> retry = new HashSet<>();

    // the running comparison, guarded by the hub's lock
    private Iterator<String> round = Collections.emptyIterator();
    private int perCheck;
    private final Set<State.Key> toCheck = new HashSet<>();
    /** Accounts and groups in {@link #written} when the last round ended: finds what is gone from the state. */
    private volatile Set<String> known = Set.of();
    private volatile boolean roundOver;

    private final Semaphore exports = new Semaphore(EXPORTS);
    /** Counts for the tests: parts of the state that were read, rows that were written or deleted. */
    volatile long partsRead;
    volatile long rowsWritten;

    PgStore(String url, String user, String password) throws IOException {
        this.url = Objects.requireNonNull(url, "database URL");
        this.props = new Properties();
        if (user != null) {
            props.setProperty("user", user);
        }
        if (password != null) {
            props.setProperty("password", password);
        }
        props.setProperty("ApplicationName", "lumora-backend");
        props.setProperty("logServerErrorDetail", "false"); // the detail of an error can hold the values of a row
        try {
            connection();
            migrate();
        } catch (SQLException e) {
            throw new IOException("Database: " + e.getMessage(), e);
        }
    }

    /** From the environment; null if {@code LUMORA_DB_URL} is not set. */
    static PgStore fromEnvironment() throws IOException {
        String url = System.getenv("LUMORA_DB_URL");
        if (url == null || url.isBlank()) {
            return null;
        }
        return new PgStore(url.strip(), System.getenv("LUMORA_DB_USER"), System.getenv("LUMORA_DB_PASSWORD"));
    }

    private Connection connection() throws SQLException {
        if (db != null) {
            try {
                if (db.isValid(3)) {
                    return db;
                }
            } catch (SQLException ignored) {
                // reconnect below
            }
            try {
                db.close();
            } catch (SQLException ignored) {
                // already broken
            }
        }
        db = DriverManager.getConnection(url, props);
        db.setAutoCommit(false);
        return db;
    }

    private void migrate() throws SQLException, IOException {
        Connection c = connection();
        try (Statement st = c.createStatement()) {
            st.execute("CREATE TABLE IF NOT EXISTS schema_version (version INTEGER PRIMARY KEY, applied BIGINT NOT NULL)");
            c.commit();
        }
        int current = 0;
        try (Statement st = c.createStatement(); ResultSet rs = st.executeQuery("SELECT COALESCE(MAX(version), 0) FROM schema_version")) {
            if (rs.next()) {
                current = rs.getInt(1);
            }
        }
        for (int i = current; i < MIGRATIONS.length; i++) {
            String sql = resource("/db/" + MIGRATIONS[i]);
            try (Statement st = c.createStatement()) {
                for (String part : statements(sql)) {
                    st.execute(part);
                }
                try (PreparedStatement ps = c.prepareStatement("INSERT INTO schema_version (version, applied) VALUES (?, ?)")) {
                    ps.setInt(1, i + 1);
                    ps.setLong(2, System.currentTimeMillis());
                    ps.executeUpdate();
                }
                c.commit();
                Log.info("Database schema migrated to version " + (i + 1));
            } catch (SQLException e) {
                c.rollback();
                throw e;
            }
        }
    }

    /** Splits a migration at ";" ending a line; "--" comments are dropped. */
    static List<String> statements(String sql) {
        List<String> out = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        for (String line : sql.split("\n")) {
            String l = line.strip();
            if (l.isEmpty() || l.startsWith("--")) {
                continue;
            }
            int comment = l.indexOf("--");
            if (comment >= 0) {
                l = l.substring(0, comment).strip();
            }
            cur.append(l).append('\n');
            if (l.endsWith(";")) {
                String s = cur.toString().strip();
                out.add(s.substring(0, s.length() - 1));
                cur.setLength(0);
            }
        }
        if (!cur.toString().isBlank()) {
            out.add(cur.toString().strip());
        }
        return out;
    }

    private static String resource(String path) throws IOException {
        try (InputStream in = PgStore.class.getResourceAsStream(path)) {
            if (in == null) {
                throw new IOException("missing " + path);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    // ---------------------------------------------------------------- one server at a time

    /**
     * Makes this the only server on the database: two would give the same message ids and confirm messages the other's
     * stand in the way of. A lock on a connection of its own shows that a server is running. Connections can break, so every
     * write also checks in its transaction that no other server has started since ({@link #checkOwner}).
     */
    synchronized void claim() throws IOException {
        if (start != 0) {
            return;
        }
        try {
            long end = System.currentTimeMillis() + lockWaitMs;
            boolean told = false;
            while (!lock()) {
                if (System.currentTimeMillis() >= end) {
                    throw new IOException("Another Lumora server is running on this database. Stop it first.");
                }
                if (!told) {
                    Log.info("Another server is still using the database, waiting for its end");
                    told = true;
                }
                Thread.sleep(200);
            }
            start = transaction(c -> query(c, "INSERT INTO counters (name, value) VALUES ('server_start', 1) ON CONFLICT (name) "
                    + "DO UPDATE SET value = counters.value + 1 RETURNING value", rs -> rs.getLong(1))).get(0);
        } catch (SQLException e) {
            closeGuard();
            throw new IOException("Database: " + e.getMessage(), e);
        } catch (InterruptedException e) {
            closeGuard();
            Thread.currentThread().interrupt();
            throw new IOException("interrupted", e);
        } catch (IOException e) {
            closeGuard();
            throw e;
        }
    }

    /** Takes the lock on a connection that stays open; false if another server has it. */
    private boolean lock() throws SQLException {
        if (guard == null) {
            guard = DriverManager.getConnection(url, props);
        }
        return query(guard, "SELECT pg_try_advisory_lock(?)", rs -> rs.getBoolean(1), SERVER_LOCK).get(0);
    }

    /**
     * Refuses to write if another server has started on the database, or if the lock is lost and cannot be taken again. The
     * number of the start is locked until the commit, so a new server cannot start in the middle of a write either.
     */
    private void checkOwner(Connection c) throws SQLException {
        if (start == 0) {
            return; // a command or an import
        }
        if (System.currentTimeMillis() - guardChecked >= lockCheckMs) {
            if (guard == null || !guard.isValid(3)) {
                closeGuard();
                if (!lock()) {
                    closeGuard(); // the next write tries again
                    throw new SQLException("Another Lumora server runs on this database, nothing is written any more");
                }
                Log.info("The database connection that marks the running server was lost and is back");
            }
            guardChecked = System.currentTimeMillis();
        }
        if (query(c, "SELECT value FROM counters WHERE name = 'server_start' AND value = ? FOR SHARE", rs -> 1, start).isEmpty()) {
            throw new SQLException("Another Lumora server has started on this database, nothing is written any more");
        }
    }

    private void closeGuard() {
        if (guard != null) {
            try {
                guard.close();
            } catch (SQLException ignored) {
                // already broken
            }
            guard = null;
        }
    }

    // ---------------------------------------------------------------- load

    @Override
    public synchronized State load() throws IOException {
        claim();
        try {
            Connection c = connection();
            State s = new State();
            try (Statement st = c.createStatement()) {
                try (ResultSet rs = st.executeQuery("SELECT uuid, name, first_seen, last_seen, last_visible, next_folder FROM users")) {
                    while (rs.next()) {
                        State.User u = new State.User(rs.getString(1).strip(), rs.getString(2));
                        u.firstSeen = rs.getLong(3);
                        u.lastSeen = rs.getLong(4);
                        u.lastVisible = rs.getLong(5);
                        u.nextFolder = Math.max(1, rs.getInt(6));
                        s.users.put(u.uuid, u);
                    }
                }
                try (ResultSet rs = st.executeQuery("SELECT user_a, user_b, since FROM friendships")) {
                    while (rs.next()) {
                        String a = rs.getString(1).strip();
                        String b = rs.getString(2).strip();
                        s.friends.computeIfAbsent(a, k -> new HashMap<>()).put(b, rs.getLong(3));
                        s.friends.computeIfAbsent(b, k -> new HashMap<>()).put(a, rs.getLong(3));
                    }
                }
                pairs(st, "SELECT from_uuid, to_uuid, created FROM friend_requests", s.requests);
                // one without an end was made by a server that knew none
                pairs(st, "SELECT from_uuid, to_uuid, COALESCE(expires, created + " + FriendService.requestMs + ") FROM friend_requests",
                        s.requestEnds);
                pairs(st, "SELECT from_uuid, to_uuid, until FROM friend_request_cooldowns", s.cooldowns);
                loadSorting(st, s);
                loadPrivacy(st, s);
                loadReports(st, s);
                loadProfiles(st, s);
                loadDiscover(st, s);
                pairs(st, "SELECT blocker, blocked, created FROM blocked_users", s.blocks);
                try (ResultSet rs = st.executeQuery("SELECT id, name, description, icon, color, owner, created FROM user_groups")) {
                    while (rs.next()) {
                        State.GroupRec g = new State.GroupRec(rs.getString(1));
                        g.name = rs.getString(2);
                        g.description = rs.getString(3);
                        g.icon = rs.getString(4);
                        g.color = rs.getInt(5);
                        g.owner = rs.getString(6).strip();
                        g.created = rs.getLong(7);
                        s.groups.put(g.id, g);
                    }
                }
                try (ResultSet rs = st.executeQuery(
                        "SELECT group_id, role_id, name, icon, color, manage FROM group_roles ORDER BY group_id, position")) {
                    while (rs.next()) {
                        State.GroupRec g = s.groups.get(rs.getString(1));
                        if (g != null) {
                            Role r = new Role(rs.getString(2), rs.getString(3), rs.getString(4), rs.getInt(5), rs.getBoolean(6));
                            g.roles.put(r.id, r);
                        }
                    }
                }
                try (ResultSet rs = st.executeQuery("SELECT group_id, uuid, role, joined FROM group_members ORDER BY group_id, position")) {
                    while (rs.next()) {
                        State.GroupRec g = s.groups.get(rs.getString(1));
                        if (g != null) {
                            g.members.put(rs.getString(2).strip(), new State.MemberRec(rs.getString(3), rs.getLong(4)));
                        }
                    }
                }
                try (ResultSet rs = st.executeQuery("SELECT id FROM conversations")) {
                    while (rs.next()) {
                        conversations.add(rs.getString(1));
                    }
                }
                try (ResultSet rs = st.executeQuery("SELECT conv, uuid, last_read, muted, shown_read, archived FROM conversation_members")) {
                    while (rs.next()) {
                        String conv = rs.getString(1);
                        String uuid = rs.getString(2).strip();
                        if (rs.getLong(3) > 0) {
                            s.reads.computeIfAbsent(uuid, k -> new HashMap<>()).put(conv, rs.getLong(3));
                        }
                        if (rs.getBoolean(4)) {
                            s.muted.computeIfAbsent(uuid, k -> new HashSet<>()).add(conv);
                        }
                        if (rs.getLong(5) >= 0) {
                            s.shownToAll.computeIfAbsent(uuid, k -> new HashMap<>()).put(conv, rs.getLong(5));
                        }
                        if (rs.getBoolean(6)) {
                            s.archived.computeIfAbsent(uuid, k -> new HashSet<>()).add(conv);
                        }
                    }
                }
                try (ResultSet rs = st.executeQuery("SELECT conv, uuid, viewer, shown FROM conversation_shown_reads")) {
                    while (rs.next()) {
                        s.shownReads.computeIfAbsent(rs.getString(2).strip(), k -> new HashMap<>())
                                .computeIfAbsent(rs.getString(1), k -> new HashMap<>()).put(rs.getString(3).strip(), rs.getLong(4));
                    }
                }
                try (ResultSet rs = st.executeQuery("SELECT uuid, request_policy, presence_mode, updated, show_badge FROM user_settings")) {
                    while (rs.next()) {
                        State.Settings x = new State.Settings();
                        x.requestPolicy = State.requestPolicy(rs.getString(2));
                        x.presenceMode = State.presenceMode(rs.getString(3));
                        x.updated = rs.getLong(4);
                        x.showBadge = rs.getBoolean(5);
                        s.settings.put(rs.getString(1).strip(), x);
                    }
                }
                try (ResultSet rs = st.executeQuery("SELECT GREATEST((SELECT COALESCE(MAX(id), 0) + 1 FROM messages), "
                        + "(SELECT value FROM counters WHERE name = 'next_message_id'))")) {
                    if (rs.next()) {
                        s.nextMessageId = Math.max(1, rs.getLong(1));
                    }
                }
                try (ResultSet rs = st.executeQuery("SELECT sender, conv, nonce, id FROM messages WHERE nonce IS NOT NULL AND sent_at > "
                        + (System.currentTimeMillis() - NONCES_MS) + " ORDER BY id")) {
                    while (rs.next()) {
                        s.nonce(rs.getString(1).strip(), rs.getString(2), rs.getString(3), rs.getLong(4));
                    }
                }
            }
            // the newest messages of every conversation (older ones stay in the database)
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT id, conv, sender, body, sent_at, edited_at, deleted FROM (SELECT m.*, row_number() OVER "
                            + "(PARTITION BY conv ORDER BY id DESC) AS rn FROM messages m) t WHERE rn <= ? ORDER BY conv, id")) {
                ps.setInt(1, Rules.HISTORY_KEPT);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        ChatMessage m = message(rs);
                        s.messages.computeIfAbsent(m.conv, k -> new ArrayDeque<>()).addLast(m);
                    }
                }
            }
            c.commit();
            written.clear();
            written.putAll(snapshot(s));
            known = ids(written.keySet());
            s.settle();
            return s;
        } catch (SQLException e) {
            rollbackQuietly();
            throw new IOException("Database: " + e.getMessage(), e);
        }
    }

    private static void pairs(Statement st, String sql, Map<String, Map<String, Long>> into) throws SQLException {
        try (ResultSet rs = st.executeQuery(sql)) {
            while (rs.next()) {
                into.computeIfAbsent(rs.getString(1).strip(), k -> new HashMap<>()).put(rs.getString(2).strip(), rs.getLong(3));
            }
        }
    }

    private static void loadSorting(Statement st, State s) throws SQLException {
        // left by a server that ended a friendship without knowing of it
        st.executeUpdate("DELETE FROM friend_meta m WHERE NOT EXISTS (SELECT 1 FROM friendships f "
                + "WHERE f.user_a = LEAST(m.owner, m.friend) AND f.user_b = GREATEST(m.owner, m.friend))");
        try (ResultSet rs = st.executeQuery("SELECT owner, id, position, color, icon FROM friend_folders")) {
            while (rs.next()) {
                Folder f = new Folder(rs.getInt(2), rs.getInt(3), rs.getInt(4), rs.getString(5));
                s.folders.computeIfAbsent(rs.getString(1).strip(), k -> new TreeMap<>()).put(f.id, f);
            }
        }
        Map<String, List<Integer>> in = new HashMap<>();
        try (ResultSet rs = st.executeQuery("SELECT owner, friend, folder FROM friend_folder_members ORDER BY folder")) {
            while (rs.next()) {
                in.computeIfAbsent(rs.getString(1) + rs.getString(2), k -> new ArrayList<>()).add(rs.getInt(3));
            }
        }
        try (ResultSet rs = st.executeQuery("SELECT owner, friend, favorite, pinned, position, color FROM friend_meta")) {
            while (rs.next()) {
                s.metas.computeIfAbsent(rs.getString(1).strip(), k -> new HashMap<>()).put(rs.getString(2).strip(),
                        new FriendMeta(rs.getBoolean(3), rs.getBoolean(4), rs.getInt(5), rs.getInt(6),
                                in.getOrDefault(rs.getString(1) + rs.getString(2), List.of())));
            }
        }
    }

    /** Keys only a newer server knows are left alone: nobody asks for them. */
    private static void loadPrivacy(Statement st, State s) throws SQLException {
        try (ResultSet rs = st.executeQuery("SELECT uuid, key, level FROM user_privacy")) {
            while (rs.next()) {
                Privacy.Key key = Privacy.Key.of(rs.getString(2));
                if (key != null) {
                    s.levels.computeIfAbsent(rs.getString(1).strip(), k -> new EnumMap<>(Privacy.Key.class))
                            .put(key, State.stored(key, rs.getString(3)));
                }
            }
        }
        try (ResultSet rs = st.executeQuery("SELECT uuid, player, key, allowed FROM user_privacy_exceptions")) {
            while (rs.next()) {
                Privacy.Key key = Privacy.Key.of(rs.getString(3));
                if (key != null) {
                    s.exceptions.computeIfAbsent(rs.getString(1).strip(), k -> new HashMap<>())
                            .computeIfAbsent(rs.getString(2).strip(), k -> new EnumMap<>(Privacy.Key.class)).put(key, rs.getBoolean(4));
                }
            }
        }
        try (ResultSet rs = st.executeQuery("SELECT uuid, text, emoji, until, shown_text, shown_emoji, shown_until FROM user_status")) {
            while (rs.next()) {
                s.statuses.put(rs.getString(1).strip(), new State.Status(text(rs, 2), text(rs, 5)));
            }
        }
    }

    private static void loadProfiles(Statement st, State s) throws SQLException {
        Map<String, List<ProfileInfo.Link>> links = new HashMap<>();
        // the account and whether it is what others still see: "<uuid>f" or "<uuid>t"
        try (ResultSet rs = st.executeQuery("SELECT CONCAT(uuid, old), service, name FROM profile_links ORDER BY uuid, position")) {
            while (rs.next()) {
                ProfileInfo.Service service = ProfileInfo.Service.of(rs.getString(2));
                if (service != null) {
                    links.computeIfAbsent(rs.getString(1), k -> new ArrayList<>()).add(new ProfileInfo.Link(service, rs.getString(3)));
                }
            }
        }
        Map<String, List<String>> servers = new HashMap<>();
        try (ResultSet rs = st.executeQuery("SELECT CONCAT(uuid, old), address FROM profile_servers ORDER BY uuid, position")) {
            while (rs.next()) {
                servers.computeIfAbsent(rs.getString(1), k -> new ArrayList<>()).add(rs.getString(2));
            }
        }
        try (ResultSet rs = st.executeQuery("SELECT CONCAT(uuid, old), about, color, banner, count_time, uuid, old, interests FROM user_profiles")) {
            while (rs.next()) {
                String uuid = rs.getString(1);
                (rs.getBoolean(7) ? s.oldProfiles : s.profiles).put(rs.getString(6).strip(), new ProfileInfo(rs.getString(2), rs.getInt(3), Rules.banner(rs.getString(4)),
                        links.getOrDefault(uuid, List.of()), servers.getOrDefault(uuid, List.of()),
                        Rules.interests(List.of(rs.getString(8).split(","))), rs.getBoolean(5)));
            }
        }
        try (ResultSet rs = st.executeQuery("SELECT uuid, total, multiplayer, sessions, longest, shown_total, shown_multiplayer, "
                + "shown_sessions, shown_longest FROM user_playtime")) {
            while (rs.next()) {
                s.played.put(rs.getString(1).strip(), new State.Played(
                        new PlayTime(rs.getLong(2), rs.getLong(3), rs.getInt(4), rs.getLong(5)),
                        new PlayTime(rs.getLong(6), rs.getLong(7), rs.getInt(8), rs.getLong(9))));
            }
        }
        // left by a server that ended a friendship without knowing of it
        st.executeUpdate("DELETE FROM friend_playtime p WHERE NOT EXISTS (SELECT 1 FROM friendships f "
                + "WHERE f.user_a = p.user_a AND f.user_b = p.user_b)");
        pairs(st, "SELECT user_a, user_b, minutes FROM friend_playtime", s.together);
        Map<String, List<State.Note>> notes = new HashMap<>();
        try (ResultSet rs = st.executeQuery("SELECT uuid, id, kind, player, seen FROM notifications ORDER BY uuid, id")) {
            while (rs.next()) {
                Notice.Kind kind = Notice.Kind.of(rs.getString(3));
                if (kind != null) {
                    notes.computeIfAbsent(rs.getString(1).strip(), k -> new ArrayList<>())
                            .add(new State.Note(rs.getLong(2), kind, rs.getString(4).strip(), rs.getBoolean(5)));
                }
            }
        }
        notes.forEach((uuid, l) -> s.notes.put(uuid, List.copyOf(l)));
    }

    private static void loadDiscover(Statement st, State s) throws SQLException {
        try (ResultSet rs = st.executeQuery("SELECT uuid, feed, levels, history FROM user_discover")) {
            while (rs.next()) {
                s.sharing.put(rs.getString(1).strip(), new State.Sharing(Discover.kinds(List.of(rs.getString(2).split(","))), rs.getBoolean(3),
                        rs.getBoolean(4)));
            }
        }
        pairs(st, "SELECT uuid, player, since FROM follows", s.follows);
        pairs(st, "SELECT player, uuid, since FROM follows", s.followers);
        pairs(st, "SELECT uuid, player, created FROM discover_hidden", s.hidden);
        Map<String, List<State.Deed>> deeds = new HashMap<>();
        try (ResultSet rs = st.executeQuery("SELECT uuid, id, kind, detail, friends_only FROM activities ORDER BY uuid, id")) {
            while (rs.next()) {
                Activity.Kind kind = Activity.Kind.of(rs.getString(3));
                if (kind != null) {
                    deeds.computeIfAbsent(rs.getString(1).strip(), k -> new ArrayList<>())
                            .add(new State.Deed(rs.getLong(2), kind, rs.getString(4), rs.getBoolean(5)));
                }
            }
        }
        deeds.forEach((uuid, l) -> s.deeds.put(uuid, List.copyOf(l)));
        Map<String, Set<String>> worn = new HashMap<>();
        try (ResultSet rs = st.executeQuery("SELECT uuid, cosmetic FROM worn_cosmetics")) {
            while (rs.next()) {
                worn.computeIfAbsent(rs.getString(1).strip(), k -> new HashSet<>()).add(rs.getString(2));
            }
        }
        worn.forEach((uuid, l) -> s.worn.put(uuid, Set.copyOf(l)));
        // left by a server that ended a friendship without knowing of it
        st.executeUpdate("DELETE FROM friend_servers p WHERE NOT EXISTS (SELECT 1 FROM friendships f "
                + "WHERE f.user_a = p.user_a AND f.user_b = p.user_b)");
        Map<String, Map<String, List<SharedServer>>> met = new HashMap<>();
        try (ResultSet rs = st.executeQuery("SELECT user_a, user_b, address, minutes, first_met FROM friend_servers ORDER BY minutes DESC, address")) {
            while (rs.next()) {
                met.computeIfAbsent(rs.getString(1).strip(), k -> new HashMap<>()).computeIfAbsent(rs.getString(2).strip(), k -> new ArrayList<>())
                        .add(new SharedServer(rs.getString(3), rs.getLong(4), rs.getLong(5)));
            }
        }
        s.sharedServers.putAll(met);
    }

    private static StatusText text(ResultSet rs, int column) throws SQLException {
        StatusText t = new StatusText(rs.getString(column), rs.getString(column + 1), rs.getLong(column + 2));
        return t.isEmpty() ? null : t;
    }

    private static void loadReports(Statement st, State s) throws SQLException {
        try (ResultSet rs = st.executeQuery(REPORTS + "WHERE status = 'open' OR created > "
                + (System.currentTimeMillis() - ReportService.DAY))) {
            while (rs.next()) {
                Report r = report(rs);
                s.reports.put(r.id(), r);
            }
        }
        try (ResultSet rs = st.executeQuery("SELECT GREATEST((SELECT COALESCE(MAX(id), 0) + 1 FROM user_reports), "
                + "(SELECT value FROM counters WHERE name = 'next_report_id'))")) {
            if (rs.next()) {
                s.nextReportId = Math.max(1, rs.getLong(1));
            }
        }
    }

    /** The highest message id in the database (for tests and the import). */
    synchronized long messageCount() throws IOException {
        try (Statement st = connection().createStatement(); ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM messages")) {
            rs.next();
            long n = rs.getLong(1);
            db.commit();
            return n;
        } catch (SQLException e) {
            rollbackQuietly();
            throw new IOException(e.getMessage(), e);
        }
    }

    @Override
    public synchronized Accounts accounts() throws IOException {
        try (Statement st = connection().createStatement();
             ResultSet rs = st.executeQuery("SELECT uuid, role, status FROM users WHERE role <> 'user' OR status = 'banned'")) {
            Map<String, String> ranks = new HashMap<>();
            Set<String> banned = new HashSet<>();
            while (rs.next()) {
                String uuid = rs.getString(1).strip();
                if (!rs.getString(2).equals("user")) {
                    ranks.put(uuid, rs.getString(2));
                }
                if (rs.getString(3).equals("banned")) {
                    banned.add(uuid);
                }
            }
            Map<String, Deletion> deletions = new HashMap<>();
            try (ResultSet r = st.executeQuery("SELECT uuid, requested, due FROM deletion_jobs")) {
                while (r.next()) {
                    deletions.put(r.getString(1).strip(), new Deletion(r.getLong(2), r.getLong(3)));
                }
            }
            Map<String, Long> settings = new HashMap<>();
            try (ResultSet r = st.executeQuery("SELECT key, value FROM settings_global")) {
                while (r.next()) {
                    settings.put(r.getString(1), r.getLong(2));
                }
            }
            List<Sanction> sanctions = query(db, SANCTIONS + "WHERE lifted IS NULL AND (expires IS NULL OR expires > ?)",
                    PgStore::sanction, System.currentTimeMillis());
            Map<String, Set<String>> permissions = new HashMap<>();
            try (ResultSet r = st.executeQuery("SELECT role, permission FROM role_permissions WHERE permission LIKE 'lumora.social.%'")) {
                while (r.next()) {
                    permissions.computeIfAbsent(r.getString(1), k -> new HashSet<>()).add(r.getString(2));
                }
            }
            db.commit();
            return new Accounts(ranks, banned, sanctions, deletions, settings, permissions);
        } catch (SQLException e) {
            rollbackQuietly();
            throw new IOException(e.getMessage(), e);
        }
    }

    /** Whether the database holds no players yet (a fresh installation, target of an import). */
    synchronized boolean empty() throws IOException {
        try (Statement st = connection().createStatement(); ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM users")) {
            rs.next();
            boolean e = rs.getLong(1) == 0;
            db.commit();
            return e;
        } catch (SQLException e) {
            rollbackQuietly();
            throw new IOException(e.getMessage(), e);
        }
    }

    // ---------------------------------------------------------------- administration, written at once

    private static final String SANCTION = "id, uuid, kind, reason, issued_by, issued, expires, lifted, lifted_by";
    private static final String SANCTIONS = "SELECT " + SANCTION + " FROM account_sanctions ";

    private static Sanction sanction(ResultSet rs) throws SQLException {
        return new Sanction(rs.getLong(1), rs.getString(2).strip(), rs.getString(3), rs.getString(4), strip(rs.getString(5)),
                rs.getLong(6), rs.getLong(7), rs.getLong(8), strip(rs.getString(9)));
    }

    private static String strip(String uuid) {
        return uuid == null ? null : uuid.strip();
    }

    private interface Work<T> {
        T run(Connection c) throws SQLException;
    }

    private synchronized <T> T transaction(Work<T> work) throws IOException {
        try {
            Connection c = connection();
            checkOwner(c);
            T result = work.run(c);
            c.commit();
            return result;
        } catch (SQLException e) {
            rollbackQuietly();
            throw new IOException("Database: " + e.getMessage(), e);
        } catch (RuntimeException e) {
            rollbackQuietly();
            throw e;
        }
    }

    private interface Read<T> {
        T row(ResultSet rs) throws SQLException;
    }

    private static <T> List<T> query(Connection c, String sql, Read<T> read, Object... args) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < args.length; i++) {
                set(ps, i + 1, args[i]);
            }
            try (ResultSet rs = ps.executeQuery()) {
                List<T> l = new ArrayList<>();
                while (rs.next()) {
                    l.add(read.row(rs));
                }
                return l;
            }
        }
    }

    private static int update(Connection c, String sql, Object... args) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < args.length; i++) {
                set(ps, i + 1, args[i]);
            }
            return ps.executeUpdate();
        }
    }

    @Override
    public void saveSetting(String key, Long value, String by) throws IOException {
        transaction(c -> value == null ? update(c, "DELETE FROM settings_global WHERE key = ?", key)
                : update(c, "INSERT INTO settings_global (key, value, changed_by, changed) VALUES (?, ?, ?, ?) ON CONFLICT (key) DO UPDATE "
                        + "SET value = EXCLUDED.value, changed_by = EXCLUDED.changed_by, changed = EXCLUDED.changed",
                key, value, by, System.currentTimeMillis()));
    }

    @Override
    public Sanction addSanction(Sanction s) throws IOException {
        return transaction(c -> query(c, "INSERT INTO account_sanctions (uuid, kind, reason, issued_by, issued, expires) "
                        + "VALUES (?, ?, ?, ?, ?, NULLIF(?, 0)) RETURNING " + SANCTION,
                PgStore::sanction, s.uuid(), s.kind(), s.reason(), s.by(), s.issued(), s.expires())).get(0);
    }

    @Override
    public boolean liftSanction(long id, String by, long at) throws IOException {
        return transaction(c -> update(c, "UPDATE account_sanctions SET lifted = ?, lifted_by = ? WHERE id = ? AND lifted IS NULL "
                + "AND (expires IS NULL OR expires > ?)", at, by, id, at)) == 1;
    }

    @Override
    public List<Sanction> sanctions(String uuid) throws IOException {
        return transaction(c -> query(c, SANCTIONS + "WHERE uuid = ? ORDER BY issued DESC, id DESC", PgStore::sanction, uuid));
    }

    @Override
    public void addDeletion(String uuid, Deletion d) throws IOException {
        transaction(c -> update(c, "INSERT INTO deletion_jobs (uuid, requested, due) VALUES (?, ?, ?) ON CONFLICT (uuid) DO NOTHING",
                uuid, d.requested(), d.due()));
    }

    @Override
    public void removeDeletion(String uuid) throws IOException {
        transaction(c -> update(c, "DELETE FROM deletion_jobs WHERE uuid = ?", uuid));
    }

    private static final String REPORT = "id, reporter, target, reason, text, created, closed, closed_by, note, messages";
    private static final String REPORTS = "SELECT " + REPORT + " FROM user_reports ";

    private static Report report(ResultSet rs) throws SQLException {
        return new Report(rs.getLong(1), strip(rs.getString(2)), rs.getString(3).strip(), rs.getString(4), rs.getString(5), rs.getLong(6),
                rs.getLong(7), strip(rs.getString(8)), rs.getString(9),
                rs.getString(10) == null ? List.of() : Said.read(Js.object("{\"messages\":" + rs.getString(10) + "}")));
    }

    @Override
    public void addReport(Report r) {
        synchronized (lock) {
            queue.reports.add(r);
        }
    }

    private static void writeReports(Connection c, List<Report> reports, boolean single) throws SQLException {
        if (reports.isEmpty()) {
            return;
        }
        long next = 0;
        try (Rows r = new Rows(c, "user_reports", "INSERT INTO user_reports (id, reporter, target, reason, text, created, messages) "
                + "VALUES (?, ?, ?, ?, ?, ?, ?) ON CONFLICT (id) DO NOTHING", single)) {
            for (Report x : reports) {
                int i = 1;
                for (Object v : new Object[]{x.id(), x.reporter(), x.target(), x.reason(), x.text(), x.created(),
                        x.messages().isEmpty() ? null : Said.json(x.messages()).toString()}) {
                    set(r.ps, i++, v);
                }
                r.add();
                next = Math.max(next, x.id() + 1);
            }
            r.send();
        }
        update(c, "UPDATE counters SET value = GREATEST(value, ?) WHERE name = 'next_report_id'", next);
    }

    @Override
    public List<Report> reports(boolean open, long before, int max) throws IOException {
        return transaction(c -> query(c, REPORTS + "WHERE status = ? AND id < ? ORDER BY id DESC LIMIT ?", PgStore::report,
                open ? "open" : "closed", before, max));
    }

    @Override
    public Report closeReport(long id, String by, String note, long at) throws IOException {
        List<Report> closed = transaction(c -> query(c, "UPDATE user_reports SET status = 'closed', closed = ?, closed_by = ?, note = ? "
                + "WHERE id = ? AND status = 'open' RETURNING " + REPORT, PgStore::report, at, by, note, id));
        return closed.isEmpty() ? null : closed.get(0);
    }

    @Override
    public void forgetAudits(long logins, long others) throws IOException {
        transaction(c -> update(c, "DELETE FROM audit_logs WHERE at < ? AND (action = 'login' OR at < ?)", logins, others));
    }

    @Override
    public void forgetReports(long time) throws IOException {
        transaction(c -> update(c, "DELETE FROM user_reports WHERE status = 'closed' AND closed < ?", time));
    }

    /** What is left once a punishment is over; {@code ?} is the time. */
    private static final String OVER = "(kind = 'warning' OR lifted IS NOT NULL OR expires <= ?)";

    @Override
    public void forgetSanctions() throws IOException {
        transaction(c -> update(c, "DELETE FROM account_sanctions s WHERE " + OVER
                + " AND NOT EXISTS (SELECT 1 FROM users u WHERE u.uuid = s.uuid)", System.currentTimeMillis()));
    }

    @Override
    public Stored stored(String uuid) throws IOException {
        try {
            if (!exports.tryAcquire(10, TimeUnit.SECONDS)) {
                throw new IOException("Too many exports at once");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("interrupted", e);
        }
        try (Connection c = DriverManager.getConnection(url, props)) {
            c.setReadOnly(true);
            c.setAutoCommit(false);
            Map<String, Long> names = new LinkedHashMap<>();
            query(c, "SELECT name, first_seen FROM minecraft_accounts WHERE uuid = ? ORDER BY first_seen",
                    rs -> names.put(rs.getString(1), rs.getLong(2)), uuid);
            List<ChatMessage> messages = query(c, "SELECT id, conv, sender, body, sent_at, edited_at, deleted FROM messages "
                    + "WHERE sender = ? ORDER BY id", PgStore::message, uuid);
            List<Audit> audits = query(c, "SELECT at, action, target, detail FROM audit_logs WHERE actor = ? ORDER BY id",
                    rs -> new Audit(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4)), uuid);
            List<Report> reports = query(c, REPORTS + "WHERE reporter = ? ORDER BY id", PgStore::report, uuid);
            List<ChatEntry> entries = query(c, "SELECT " + ENTRY + " FROM mls_entries e WHERE sender IN (SELECT id FROM user_devices "
                    + "WHERE uuid = ?) OR n IN (SELECT n FROM mls_deliveries WHERE device IN (SELECT id FROM user_devices WHERE uuid = ?)) "
                    + "ORDER BY n", PgStore::entry, uuid, uuid);
            c.commit();
            return new Stored(names, messages, audits, reports, entries);
        } catch (SQLException e) {
            throw new IOException("Database: " + e.getMessage(), e);
        } finally {
            exports.release();
        }
    }

    private static ChatMessage message(ResultSet rs) throws SQLException {
        return new ChatMessage(rs.getLong(1), rs.getString(2), rs.getString(3).strip(), rs.getString(4), rs.getLong(5),
                rs.getLong(6), rs.getBoolean(7));
    }

    // ---------------------------------------------------------------- save

    @Override
    public void append(ChatMessage m, String nonce) {
        synchronized (lock) {
            queue.inserts.add(new NewMessage(m, nonce));
        }
    }

    @Override
    public void update(ChatMessage m, Collection<ChatMessage> conversation) {
        synchronized (lock) {
            for (int i = 0; i < queue.inserts.size(); i++) {
                if (queue.inserts.get(i).message.id == m.id) {
                    queue.inserts.set(i, new NewMessage(m, queue.inserts.get(i).nonce)); // not written yet: insert the new version
                    return;
                }
            }
            queue.updates.put(m.id, m);
        }
    }

    @Override
    public void deleteConversation(String conv) {
        synchronized (lock) {
            queue.inserts.removeIf(m -> m.message.conv.equals(conv));
            queue.updates.values().removeIf(m -> m.conv.equals(conv));
            queue.convDeletes.add(conv);
        }
    }

    @Override
    public void deleteAccount(String uuid) {
        synchronized (lock) {
            queue.inserts.removeIf(m -> m.message.sender.equals(uuid));
            queue.updates.values().removeIf(m -> m.sender.equals(uuid));
            queue.accountDeletes.add(uuid);
        }
    }

    @Override
    public Write prepare(State s) {
        Set<State.Key> noted = takeNoted(s);
        Map<State.Key, Map<Row, List<Object>>> now = new LinkedHashMap<>();
        noted.forEach(k -> now.put(k, rows(s, k)));
        toCheck.forEach(k -> now.computeIfAbsent(k, x -> rows(s, x)));
        toCheck.clear();
        return write(new Changes(now, noted, false), s.nextMessageId);
    }

    @Override
    public Write prepareAll(State s) {
        // a state nobody worked with yet (an import) has nothing noted and misses nothing
        Map<State.Key, Map<Row, List<Object>>> now = snapshot(s);
        Set<State.Key> noted = takeNoted(s);
        if (s.changes == 0) {
            noted.addAll(now.keySet());
        }
        return write(new Changes(now, noted, true), s.nextMessageId);
    }

    private Write write(Changes changes, long nextId) {
        partsRead += changes.now.size();
        Queue q = takeQueue();
        return () -> write(changes, q, nextId);
    }

    @Override
    public Write prepareMessages(long nextMessageId) {
        return write(new Changes(Map.of(), Set.of(), false), nextMessageId);
    }

    @Override
    public boolean checkNext(State s) {
        if (!round.hasNext()) {
            Set<String> ids = new LinkedHashSet<>(known); // what was written and is gone from the state
            ids.addAll(s.users.keySet());
            ids.addAll(s.groups.keySet());
            perCheck = ids.size() / CHECKS + 1;
            round = ids.iterator();
        }
        for (int i = 0; i < perCheck && round.hasNext(); i++) {
            toCheck.addAll(keys(round.next()));
        }
        roundOver |= !round.hasNext();
        return !toCheck.isEmpty();
    }

    private Set<State.Key> takeNoted(State s) {
        Set<State.Key> noted = s.takeChanged();
        synchronized (lock) {
            noted.addAll(retry);
            retry.clear();
        }
        return noted;
    }

    private Queue takeQueue() {
        synchronized (lock) {
            Queue q = queue;
            queue = new Queue();
            return q;
        }
    }

    /** Puts back what could not be written, before what was queued since. The state is read again, as it is by then. */
    private void putBack(Changes changes, Queue q) {
        synchronized (lock) {
            retry.addAll(changes.noted);
            q.inserts.addAll(queue.inserts);
            q.updates.putAll(queue.updates);
            q.convDeletes.addAll(queue.convDeletes);
            q.accountDeletes.addAll(queue.accountDeletes);
            q.audits.addAll(queue.audits);
            q.reports.addAll(queue.reports);
            q.circles.putAll(queue.circles);
            q.groups.putAll(queue.groups);
            q.entries.addAll(queue.entries);
            queue.acks.forEach((device, n) -> q.acks.merge(device, n, Math::max));
            q.drops.addAll(queue.drops);
            q.files.putAll(queue.files);
            if (q.audits.size() > AUDITS_MAX) {
                q.audits.subList(0, q.audits.size() - AUDITS_MAX).clear();
            }
            queue = q;
        }
    }

    /**
     * Writes in one transaction. If the database refuses a row, everything is written again row by row and only that row
     * is left out: one bad row must not keep the data of all other players from being saved.
     */
    private synchronized Set<Long> write(Changes changes, Queue q, long nextId) throws IOException {
        try {
            Diff d = diff(changes);
            Set<Long> refused = Set.of();
            if (d.rows > 0 || !q.isEmpty() || nextId != writtenNextId) {
                try {
                    refused = write(d, q, nextId, false);
                } catch (SQLException e) {
                    rollbackQuietly();
                    if (!refusedRow(e)) {
                        throw e;
                    }
                    refused = write(d, q, nextId, true);
                }
            }
            remember(changes, q);
            return refused;
        } catch (SQLException e) {
            rollbackQuietly();
            putBack(changes, q);
            throw new IOException("Database: " + e.getMessage(), e);
        } catch (RuntimeException e) {
            rollbackQuietly();
            putBack(changes, q);
            throw e;
        }
    }

    private Diff diff(Changes changes) {
        Diff d = new Diff();
        int missed = 0;
        for (Map.Entry<State.Key, Map<Row, List<Object>>> e : changes.now.entrySet()) {
            missed += diff(d, written.getOrDefault(e.getKey(), Map.of()), e.getValue()) && !changes.noted.contains(e.getKey()) ? 1 : 0;
        }
        if (changes.whole) {
            for (Map.Entry<State.Key, Map<Row, List<Object>>> e : written.entrySet()) {
                if (!changes.now.containsKey(e.getKey())) {
                    missed += diff(d, e.getValue(), Map.of()) && !changes.noted.contains(e.getKey()) ? 1 : 0;
                }
            }
        }
        if (missed > 0) {
            Log.warn("Changes of " + missed + " entries were not noted and are saved only now. This is a bug.");
        }
        rowsWritten += d.rows;
        return d;
    }

    /** Adds what differs; false if nothing does. */
    private static boolean diff(Diff d, Map<Row, List<Object>> before, Map<Row, List<Object>> after) {
        int rows = d.rows;
        for (Map.Entry<Row, List<Object>> e : after.entrySet()) {
            Row r = e.getKey();
            List<Object> old = before.get(r);
            if (e.getValue().equals(old)) {
                continue;
            }
            d.upserts.computeIfAbsent(r.table, k -> new LinkedHashMap<>()).put(r.key, e.getValue());
            d.rows++;
            if (r.table.equals("users") && (old == null || !old.get(0).equals(e.getValue().get(0)))) {
                d.names.put(r.key, (String) e.getValue().get(0));
            }
        }
        for (Row r : before.keySet()) {
            // an account goes only with deleteAccount
            if (!after.containsKey(r) && !r.table.equals("users")) {
                d.deletes.computeIfAbsent(r.table, k -> new LinkedHashSet<>()).add(r.key);
                d.rows++;
            }
        }
        return d.rows > rows;
    }

    /** After the commit. A refused row counts as written: it is tried again when it changes, not every second. */
    private void remember(Changes changes, Queue q) {
        if (changes.whole) {
            written.clear();
        }
        changes.now.forEach((k, rows) -> {
            if (rows.isEmpty()) {
                written.remove(k);
            } else {
                written.put(k, rows);
            }
        });
        for (String uuid : q.accountDeletes) {
            written.keySet().removeAll(keys(uuid));
            conversations.removeIf(conv -> Conv.involves(conv, uuid));
        }
        if (roundOver) {
            roundOver = false;
            known = ids(written.keySet());
        }
    }

    private static Set<String> ids(Set<State.Key> keys) {
        Set<String> ids = new LinkedHashSet<>();
        keys.forEach(k -> ids.add(k.id()));
        return ids;
    }

    /** Whether the statement itself was refused (bad data, constraint) and not the connection or the server. */
    private static boolean refusedRow(SQLException e) {
        String s = e.getSQLState();
        return s != null && (s.startsWith("22") || s.startsWith("23"));
    }

    /** Statements of one kind: sent together, or one by one with a savepoint each ({@code single}). */
    private static final class Rows implements AutoCloseable {
        final PreparedStatement ps;
        private final Connection c;
        private final String what;
        private final boolean single;
        private int batched;

        Rows(Connection c, String what, String sql, boolean single) throws SQLException {
            this.c = c;
            this.what = what;
            this.single = single;
            this.ps = c.prepareStatement(sql);
        }

        /** Adds the row whose values are set; false if the database refused it. */
        boolean add() throws SQLException {
            if (!single) {
                ps.addBatch();
                batched++;
                return true;
            }
            Savepoint sp = c.setSavepoint();
            try {
                ps.executeUpdate();
                c.releaseSavepoint(sp);
                return true;
            } catch (SQLException e) {
                if (!refusedRow(e)) {
                    throw e;
                }
                c.rollback(sp);
                Log.warn("The database refused a row of " + what + " (" + e.getSQLState() + ")"); // never its values
                return false;
            }
        }

        void send() throws SQLException {
            if (batched > 0) {
                ps.executeBatch();
                batched = 0;
            }
        }

        @Override
        public void close() throws SQLException {
            ps.close();
        }
    }

    private Set<Long> write(Diff d, Queue q, long nextId, boolean single) throws SQLException {
        Connection c = connection();
        checkOwner(c);
        Set<Long> refused = new HashSet<>();
        Set<String> newConvs = new HashSet<>();
        for (NewMessage m : q.inserts) {
            newConvs.add(m.message.conv);
        }
        for (String key : d.upserts.getOrDefault("convMembers", Map.of()).keySet()) {
            String conv = key.substring(0, key.lastIndexOf('|'));
            if (!q.convDeletes.contains(conv)) {
                newConvs.add(conv);
            }
        }
        newConvs.removeAll(conversations);
        // parents first: players, groups, conversations
        upsert(c, d, single, "users", "INSERT INTO users (uuid, name, first_seen, last_seen, last_visible, next_folder) VALUES "
                + "(?, ?, ?, ?, ?, ?) ON CONFLICT (uuid) DO UPDATE SET name = EXCLUDED.name, first_seen = EXCLUDED.first_seen, "
                + "last_seen = EXCLUDED.last_seen, last_visible = EXCLUDED.last_visible, next_folder = EXCLUDED.next_folder", 1);
        insertNames(c, d.names, single);
        upsert(c, d, single, "groups", "INSERT INTO user_groups (id, name, description, icon, color, owner, created) VALUES "
                + "(?, ?, ?, ?, ?, ?, ?) ON CONFLICT (id) DO UPDATE SET name = EXCLUDED.name, description = "
                + "EXCLUDED.description, icon = EXCLUDED.icon, color = EXCLUDED.color, owner = EXCLUDED.owner", 1);
        insertConversations(c, newConvs, single);
        // children: delete what is gone, then write what changed
        delete(c, d, single, "friendships", "DELETE FROM friendships WHERE user_a = ? AND user_b = ?", 2);
        delete(c, d, single, "requests", "DELETE FROM friend_requests WHERE from_uuid = ? AND to_uuid = ?", 2);
        delete(c, d, single, "blocks", "DELETE FROM blocked_users WHERE blocker = ? AND blocked = ?", 2);
        delete(c, d, single, "roles", "DELETE FROM group_roles WHERE group_id = ? AND role_id = ?", 2);
        delete(c, d, single, "members", "DELETE FROM group_members WHERE group_id = ? AND uuid = ?", 2);
        delete(c, d, single, "shownReads", "DELETE FROM conversation_shown_reads WHERE conv = ? AND uuid = ? AND viewer = ?", 3);
        delete(c, d, single, "convMembers", "DELETE FROM conversation_members WHERE conv = ? AND uuid = ?", 2);
        delete(c, d, single, "settings", "DELETE FROM user_settings WHERE uuid = ?", 1);
        delete(c, d, single, "cooldowns", "DELETE FROM friend_request_cooldowns WHERE from_uuid = ? AND to_uuid = ?", 2);
        delete(c, d, single, "folderMembers", "DELETE FROM friend_folder_members WHERE owner = ? AND friend = ? "
                + "AND folder = CAST(? AS INTEGER)", 3);
        delete(c, d, single, "metas", "DELETE FROM friend_meta WHERE owner = ? AND friend = ?", 2);
        delete(c, d, single, "folders", "DELETE FROM friend_folders WHERE owner = ? AND id = CAST(? AS INTEGER)", 2);
        delete(c, d, single, "levels", "DELETE FROM user_privacy WHERE uuid = ? AND key = ?", 2);
        delete(c, d, single, "exceptions", "DELETE FROM user_privacy_exceptions WHERE uuid = ? AND player = ? AND key = ?", 3);
        delete(c, d, single, "statuses", "DELETE FROM user_status WHERE uuid = ?", 1);
        delete(c, d, single, "profileLinks", "DELETE FROM profile_links WHERE uuid = ? AND old = CAST(? AS BOOLEAN) AND service = ?", 3);
        delete(c, d, single, "profileServers", "DELETE FROM profile_servers WHERE uuid = ? AND old = CAST(? AS BOOLEAN) "
                + "AND position = CAST(? AS INTEGER)", 3);
        delete(c, d, single, "profiles", "DELETE FROM user_profiles WHERE uuid = ? AND old = CAST(? AS BOOLEAN)", 2);
        delete(c, d, single, "playtime", "DELETE FROM user_playtime WHERE uuid = ?", 1);
        delete(c, d, single, "together", "DELETE FROM friend_playtime WHERE user_a = ? AND user_b = ?", 2);
        delete(c, d, single, "notes", "DELETE FROM notifications WHERE uuid = ? AND id = CAST(? AS BIGINT)", 2);
        delete(c, d, single, "sharing", "DELETE FROM user_discover WHERE uuid = ?", 1);
        delete(c, d, single, "follows", "DELETE FROM follows WHERE uuid = ? AND player = ?", 2);
        delete(c, d, single, "notSuggested", "DELETE FROM discover_hidden WHERE uuid = ? AND player = ?", 2);
        delete(c, d, single, "activities", "DELETE FROM activities WHERE uuid = ? AND id = CAST(? AS BIGINT)", 2);
        delete(c, d, single, "worn", "DELETE FROM worn_cosmetics WHERE uuid = ? AND cosmetic = ?", 2);
        delete(c, d, single, "sharedServers", "DELETE FROM friend_servers WHERE user_a = ? AND user_b = ? AND address = ?", 3);
        upsert(c, d, single, "friendships", "INSERT INTO friendships (user_a, user_b, since) VALUES (?, ?, ?) "
                + "ON CONFLICT (user_a, user_b) DO UPDATE SET since = EXCLUDED.since", 2);
        upsert(c, d, single, "requests", "INSERT INTO friend_requests (from_uuid, to_uuid, created, expires) VALUES "
                + "(?, ?, ?, NULLIF(?, 0)) "
                + "ON CONFLICT (from_uuid, to_uuid) DO UPDATE SET created = EXCLUDED.created, expires = EXCLUDED.expires", 2);
        upsert(c, d, single, "cooldowns", "INSERT INTO friend_request_cooldowns (from_uuid, to_uuid, until) VALUES (?, ?, ?) "
                + "ON CONFLICT (from_uuid, to_uuid) DO UPDATE SET until = EXCLUDED.until", 2);
        upsert(c, d, single, "blocks", "INSERT INTO blocked_users (blocker, blocked, created) VALUES (?, ?, ?) "
                + "ON CONFLICT (blocker, blocked) DO UPDATE SET created = EXCLUDED.created", 2);
        upsert(c, d, single, "roles", "INSERT INTO group_roles (group_id, role_id, name, icon, color, manage, position) VALUES "
                + "(?, ?, ?, ?, ?, ?, ?) ON CONFLICT (group_id, role_id) DO UPDATE SET name = EXCLUDED.name, icon = "
                + "EXCLUDED.icon, color = EXCLUDED.color, manage = EXCLUDED.manage, position = EXCLUDED.position", 2);
        upsert(c, d, single, "members", "INSERT INTO group_members (group_id, uuid, role, joined, position) VALUES (?, ?, ?, ?, ?) "
                + "ON CONFLICT (group_id, uuid) DO UPDATE SET role = EXCLUDED.role, joined = EXCLUDED.joined, "
                + "position = EXCLUDED.position", 2);
        upsert(c, d, single, "convMembers", "INSERT INTO conversation_members (conv, uuid, last_read, muted, shown_read, archived) VALUES "
                + "(?, ?, ?, ?, ?, ?) ON CONFLICT (conv, uuid) DO UPDATE SET last_read = EXCLUDED.last_read, muted = EXCLUDED.muted, "
                + "shown_read = EXCLUDED.shown_read, archived = EXCLUDED.archived", 2);
        upsert(c, d, single, "shownReads", "INSERT INTO conversation_shown_reads (conv, uuid, viewer, shown) VALUES (?, ?, ?, ?) "
                + "ON CONFLICT (conv, uuid, viewer) DO UPDATE SET shown = EXCLUDED.shown", 3);
        upsert(c, d, single, "settings", "INSERT INTO user_settings (uuid, request_policy, presence_mode, updated, show_badge) VALUES "
                + "(?, ?, ?, ?, ?) ON CONFLICT (uuid) DO UPDATE SET request_policy = EXCLUDED.request_policy, "
                + "presence_mode = EXCLUDED.presence_mode, updated = EXCLUDED.updated, show_badge = EXCLUDED.show_badge", 1);
        upsert(c, d, single, "folders", "INSERT INTO friend_folders (owner, id, position, color, icon) VALUES "
                + "(?, CAST(? AS INTEGER), ?, ?, ?) "
                + "ON CONFLICT (owner, id) DO UPDATE SET position = EXCLUDED.position, color = EXCLUDED.color, icon = EXCLUDED.icon", 2);
        upsert(c, d, single, "metas", "INSERT INTO friend_meta (owner, friend, favorite, pinned, position, color) VALUES "
                + "(?, ?, ?, ?, ?, ?) "
                + "ON CONFLICT (owner, friend) DO UPDATE SET favorite = EXCLUDED.favorite, pinned = EXCLUDED.pinned, "
                + "position = EXCLUDED.position, color = EXCLUDED.color", 2);
        upsert(c, d, single, "folderMembers", "INSERT INTO friend_folder_members (owner, friend, folder) VALUES (?, ?, CAST(? AS INTEGER)) "
                + "ON CONFLICT (owner, friend, folder) DO NOTHING", 3);
        upsert(c, d, single, "levels", "INSERT INTO user_privacy (uuid, key, level) VALUES (?, ?, ?) "
                + "ON CONFLICT (uuid, key) DO UPDATE SET level = EXCLUDED.level", 2);
        upsert(c, d, single, "exceptions", "INSERT INTO user_privacy_exceptions (uuid, player, key, allowed) VALUES (?, ?, ?, ?) "
                + "ON CONFLICT (uuid, player, key) DO UPDATE SET allowed = EXCLUDED.allowed", 3);
        upsert(c, d, single, "statuses", "INSERT INTO user_status (uuid, text, emoji, until, shown_text, shown_emoji, shown_until) VALUES "
                + "(?, ?, ?, ?, ?, ?, ?) ON CONFLICT (uuid) DO UPDATE SET text = EXCLUDED.text, emoji = EXCLUDED.emoji, "
                + "until = EXCLUDED.until, "
                + "shown_text = EXCLUDED.shown_text, shown_emoji = EXCLUDED.shown_emoji, shown_until = EXCLUDED.shown_until", 1);
        upsert(c, d, single, "profiles", "INSERT INTO user_profiles (uuid, old, about, color, banner, interests, count_time) VALUES "
                + "(?, CAST(? AS BOOLEAN), ?, ?, ?, ?, ?) ON CONFLICT (uuid, old) DO UPDATE SET about = EXCLUDED.about, color = EXCLUDED.color, banner = EXCLUDED.banner, "
                + "interests = EXCLUDED.interests, count_time = EXCLUDED.count_time", 2);
        upsert(c, d, single, "profileLinks", "INSERT INTO profile_links (uuid, old, service, name, position) VALUES "
                + "(?, CAST(? AS BOOLEAN), ?, ?, ?) "
                + "ON CONFLICT (uuid, old, service) DO UPDATE SET name = EXCLUDED.name, position = EXCLUDED.position", 3);
        upsert(c, d, single, "profileServers", "INSERT INTO profile_servers (uuid, old, position, address) VALUES "
                + "(?, CAST(? AS BOOLEAN), CAST(? AS INTEGER), ?) "
                + "ON CONFLICT (uuid, old, position) DO UPDATE SET address = EXCLUDED.address", 3);
        upsert(c, d, single, "playtime", "INSERT INTO user_playtime (uuid, total, multiplayer, sessions, longest, shown_total, "
                + "shown_multiplayer, shown_sessions, shown_longest) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?) ON CONFLICT (uuid) DO UPDATE SET "
                + "total = EXCLUDED.total, multiplayer = EXCLUDED.multiplayer, sessions = EXCLUDED.sessions, longest = EXCLUDED.longest, "
                + "shown_total = EXCLUDED.shown_total, shown_multiplayer = EXCLUDED.shown_multiplayer, "
                + "shown_sessions = EXCLUDED.shown_sessions, shown_longest = EXCLUDED.shown_longest", 1);
        upsert(c, d, single, "together", "INSERT INTO friend_playtime (user_a, user_b, minutes) VALUES (?, ?, ?) "
                + "ON CONFLICT (user_a, user_b) DO UPDATE SET minutes = EXCLUDED.minutes", 2);
        upsert(c, d, single, "notes", "INSERT INTO notifications (uuid, id, kind, player, seen) VALUES (?, CAST(? AS BIGINT), ?, ?, ?) "
                + "ON CONFLICT (uuid, id) DO UPDATE SET seen = EXCLUDED.seen", 2);
        upsert(c, d, single, "sharing", "INSERT INTO user_discover (uuid, feed, levels, history) VALUES (?, ?, ?, ?) "
                + "ON CONFLICT (uuid) DO UPDATE SET feed = EXCLUDED.feed, levels = EXCLUDED.levels, history = EXCLUDED.history", 1);
        upsert(c, d, single, "follows", "INSERT INTO follows (uuid, player, since) VALUES (?, ?, ?) "
                + "ON CONFLICT (uuid, player) DO UPDATE SET since = EXCLUDED.since", 2);
        upsert(c, d, single, "notSuggested", "INSERT INTO discover_hidden (uuid, player, created) VALUES (?, ?, ?) "
                + "ON CONFLICT (uuid, player) DO UPDATE SET created = EXCLUDED.created", 2);
        upsert(c, d, single, "activities", "INSERT INTO activities (uuid, id, kind, detail, friends_only) VALUES (?, CAST(? AS BIGINT), ?, ?, ?) "
                + "ON CONFLICT (uuid, id) DO NOTHING", 2);
        upsert(c, d, single, "worn", "INSERT INTO worn_cosmetics (uuid, cosmetic) VALUES (?, ?) ON CONFLICT (uuid, cosmetic) DO NOTHING", 2);
        upsert(c, d, single, "sharedServers", "INSERT INTO friend_servers (user_a, user_b, address, minutes, first_met) VALUES (?, ?, ?, ?, ?) "
                + "ON CONFLICT (user_a, user_b, address) DO UPDATE SET minutes = EXCLUDED.minutes, first_met = EXCLUDED.first_met", 3);
        writeReports(c, q.reports, single);
        writeMessages(c, q, refused, single);
        writeChats(c, q, refused, single);
        writeFiles(c, q.files, single);
        if (nextId != writtenNextId) {
            update(c, "UPDATE counters SET value = ? WHERE name = 'next_message_id'", nextId);
        }
        if (!q.convDeletes.isEmpty()) {
            try (Rows r = new Rows(c, "conversations", "DELETE FROM conversations WHERE id = ?", single)) {
                for (String conv : q.convDeletes) {
                    r.ps.setString(1, conv);
                    r.add();
                }
                r.send();
            }
        }
        delete(c, d, single, "groups", "DELETE FROM user_groups WHERE id = ?", 1);
        writeAudits(c, q.audits, single);
        // last: by now no group belongs to them any more, and their entries in the protocol are written
        for (String uuid : q.accountDeletes) {
            deleteAccount(c, uuid, single);
        }
        c.commit();
        writtenNextId = nextId;
        conversations.addAll(newConvs);
        conversations.removeAll(q.convDeletes);
        return refused;
    }

    /** All or nothing. If the database refuses, the job stays and is tried again; the other changes are written. */
    private static void deleteAccount(Connection c, String uuid, boolean single) throws SQLException {
        Savepoint sp = c.setSavepoint();
        try {
            long now = System.currentTimeMillis();
            // the ban of the administrator is part of the account: kept as a punishment
            update(c, "INSERT INTO account_sanctions (uuid, kind, reason, issued) SELECT uuid, 'ban', '', ? FROM users u WHERE uuid = ? "
                    + "AND status = 'banned' AND NOT EXISTS (SELECT 1 FROM account_sanctions s WHERE s.uuid = u.uuid AND s.kind = 'ban' "
                    + "AND s.lifted IS NULL AND s.expires IS NULL)", now, uuid);
            update(c, "DELETE FROM account_sanctions WHERE uuid = ? AND " + OVER, uuid, now);
            // the acts of a moderator stay, without the name
            update(c, "UPDATE account_sanctions SET issued_by = NULL WHERE issued_by = ?", uuid);
            update(c, "UPDATE account_sanctions SET lifted_by = NULL WHERE lifted_by = ?", uuid);
            update(c, "UPDATE settings_global SET changed_by = NULL WHERE changed_by = ?", uuid);
            // an open report is still to be looked at, without the reporter; those about the account go with it
            update(c, "DELETE FROM user_reports WHERE reporter = ? AND status = 'closed'", uuid);
            // the detail of a login and of everything the release service writes can be the name
            update(c, "UPDATE audit_logs SET detail = NULL WHERE actor = ? AND action ~ '^(login$|launcher_|addon_|build_)'", uuid);
            update(c, "UPDATE audit_logs SET actor = NULL WHERE actor = ?", uuid);
            update(c, "UPDATE audit_logs SET target = NULL WHERE target = ?", uuid);
            update(c, "DELETE FROM conversations WHERE kind = 'dm' AND (id LIKE ? OR id LIKE ?)", "dm:" + uuid + ":%", "dm:%:" + uuid);
            // groups have a new owner by now; only if the database refused that, it is done here
            update(c, "UPDATE user_groups g SET owner = (SELECT m.uuid FROM group_members m WHERE m.group_id = g.id AND m.uuid <> g.owner "
                    + "ORDER BY m.position LIMIT 1) WHERE owner = ? AND EXISTS (SELECT 1 FROM group_members m WHERE m.group_id = g.id "
                    + "AND m.uuid <> g.owner)", uuid);
            update(c, "DELETE FROM user_groups WHERE owner = ?", uuid);
            // everything else refers to the account and goes with it, the job too
            update(c, "DELETE FROM users WHERE uuid = ?", uuid);
            c.releaseSavepoint(sp);
        } catch (SQLException e) {
            if (!single || !refusedRow(e)) {
                throw e;
            }
            c.rollback(sp);
            Log.warn("The database refused to delete an account (" + e.getSQLState() + "), trying again later");
        }
    }

    private static void insertConversations(Connection c, Set<String> convs, boolean single) throws SQLException {
        if (convs.isEmpty()) {
            return;
        }
        try (Rows r = new Rows(c, "conversations", "INSERT INTO conversations (id, kind, created) VALUES (?, ?, ?) "
                + "ON CONFLICT (id) DO NOTHING", single)) {
            for (String conv : convs) {
                r.ps.setString(1, conv);
                r.ps.setString(2, conv.startsWith("g:") ? "group" : "dm");
                r.ps.setLong(3, System.currentTimeMillis());
                r.add();
            }
            r.send();
        }
    }

    private static void writeMessages(Connection c, Queue q, Set<Long> refused, boolean single) throws SQLException {
        if (!q.inserts.isEmpty()) {
            try (Rows r = new Rows(c, "messages", "INSERT INTO messages (id, conv, sender, body, sent_at, edited_at, deleted, nonce) "
                    + "VALUES (?, ?, ?, ?, ?, ?, ?, ?) ON CONFLICT (id) DO NOTHING", single)) {
                PreparedStatement ps = r.ps;
                for (NewMessage n : q.inserts) {
                    ChatMessage m = n.message;
                    ps.setLong(1, m.id);
                    ps.setString(2, m.conv);
                    ps.setString(3, m.sender);
                    ps.setString(4, m.text);
                    ps.setLong(5, m.at);
                    if (m.editedAt > 0) {
                        ps.setLong(6, m.editedAt);
                    } else {
                        ps.setNull(6, Types.BIGINT);
                    }
                    ps.setBoolean(7, m.deleted);
                    ps.setString(8, n.nonce);
                    if (!r.add()) {
                        refused.add(m.id);
                    }
                }
                r.send();
            }
        }
        if (!q.updates.isEmpty()) {
            try (Rows r = new Rows(c, "messages", "UPDATE messages SET body = ?, edited_at = ?, deleted = ? WHERE id = ?", single)) {
                PreparedStatement ps = r.ps;
                for (ChatMessage m : q.updates.values()) {
                    ps.setString(1, m.text);
                    ps.setLong(2, m.editedAt);
                    ps.setBoolean(3, m.deleted);
                    ps.setLong(4, m.id);
                    r.add();
                }
                r.send();
            }
        }
    }

    /** Remembers every name a player was seen with (name changes). */
    private static void insertNames(Connection c, Map<String, String> names, boolean single) throws SQLException {
        try (Rows r = new Rows(c, "minecraft_accounts", "INSERT INTO minecraft_accounts (uuid, name, first_seen) VALUES (?, ?, ?) "
                + "ON CONFLICT (uuid, name) DO NOTHING", single)) {
            for (Map.Entry<String, String> e : names.entrySet()) {
                r.ps.setString(1, e.getKey());
                r.ps.setString(2, e.getValue());
                r.ps.setLong(3, System.currentTimeMillis());
                r.add();
            }
            r.send();
        }
    }

    /**
     * Writes rows that are new or changed. The SQL takes the key parts first ({@code keyParts} of them, from the key
     * split at "|"), then the values.
     */
    private static void upsert(Connection c, Diff d, boolean single, String table, String sql, int keyParts) throws SQLException {
        Map<String, List<Object>> rows = d.upserts.get(table);
        if (rows == null) {
            return;
        }
        try (Rows r = new Rows(c, table, sql, single)) {
            for (Map.Entry<String, List<Object>> e : rows.entrySet()) {
                int i = 1;
                for (String part : e.getKey().split("\\|", keyParts)) {
                    r.ps.setString(i++, part);
                }
                for (Object v : e.getValue()) {
                    set(r.ps, i++, v);
                }
                r.add();
            }
            r.send();
        }
    }

    private static void delete(Connection c, Diff d, boolean single, String table, String sql, int keyParts) throws SQLException {
        Set<String> keys = d.deletes.get(table);
        if (keys == null) {
            return;
        }
        try (Rows r = new Rows(c, table, sql, single)) {
            for (String key : keys) {
                int i = 1;
                for (String part : key.split("\\|", keyParts)) {
                    r.ps.setString(i++, part);
                }
                r.add();
            }
            r.send();
        }
    }

    private static void set(PreparedStatement ps, int i, Object v) throws SQLException {
        if (v instanceof String s) {
            ps.setString(i, s);
        } else if (v instanceof Long l) {
            ps.setLong(i, l);
        } else if (v instanceof Integer n) {
            ps.setInt(i, n);
        } else if (v instanceof Boolean b) {
            ps.setBoolean(i, b);
        } else if (v instanceof byte[] b) {
            ps.setBytes(i, b);
        } else if (v == null) {
            ps.setNull(i, Types.VARCHAR);
        } else {
            throw new IllegalArgumentException("unsupported value " + v.getClass());
        }
    }

    // ---------------------------------------------------------------- the state as rows

    /** The parts of an account, or a group. */
    private static List<State.Key> keys(String id) {
        if (id.length() != 32) { // group ids are shorter
            return List.of(new State.Key(State.Part.GROUP, id));
        }
        List<State.Key> l = new ArrayList<>();
        for (State.Part p : State.Part.values()) {
            if (p != State.Part.GROUP) {
                l.add(new State.Key(p, id));
            }
        }
        return l;
    }

    /** The whole state, without parts that have no rows. */
    static Map<State.Key, Map<Row, List<Object>>> snapshot(State s) {
        Map<State.Key, Map<Row, List<Object>>> all = new LinkedHashMap<>();
        Set<String> ids = new LinkedHashSet<>(s.users.keySet());
        ids.addAll(s.groups.keySet());
        for (String id : ids) {
            for (State.Key k : keys(id)) {
                Map<Row, List<Object>> rows = rows(s, k);
                if (!rows.isEmpty()) {
                    all.put(k, rows);
                }
            }
        }
        return all;
    }

    /** What the database holds for one part of the state; only what refers to known accounts. */
    private static Map<Row, List<Object>> rows(State s, State.Key k) {
        Map<Row, List<Object>> rows = new LinkedHashMap<>();
        String id = k.id();
        if (k.part() == State.Part.GROUP) {
            groupRows(s, s.groups.get(id), rows);
            return rows;
        }
        State.User u = s.users.get(id);
        if (u == null) {
            return rows;
        }
        switch (k.part()) {
            case USER -> rows.put(new Row("users", id), List.of(u.name, u.firstSeen, u.lastSeen, u.lastVisible, u.nextFolder));
            case RELATIONS -> {
                s.friends.getOrDefault(id, Map.of()).forEach((b, since) -> {
                    if (id.compareTo(b) < 0 && s.users.containsKey(b)) { // stored once, with the smaller uuid
                        rows.put(new Row("friendships", id + "|" + b), List.of(since));
                    }
                });
                Map<String, Long> ends = s.requestEnds.getOrDefault(id, Map.of());
                s.requests.getOrDefault(id, Map.of()).forEach((b, at) -> {
                    if (!id.equals(b) && s.users.containsKey(b)) {
                        rows.put(new Row("requests", id + "|" + b), List.of(at, ends.getOrDefault(b, 0L)));
                    }
                });
                pairRows(s, id, s.cooldowns, "cooldowns", rows);
                pairRows(s, id, s.blocks, "blocks", rows);
            }
            case READS -> {
                Map<String, Long> reads = s.reads.getOrDefault(id, Map.of());
                Set<String> muted = s.muted.getOrDefault(id, Set.of());
                Set<String> archived = s.archived.getOrDefault(id, Set.of());
                Set<String> convs = new LinkedHashSet<>(reads.keySet());
                convs.addAll(muted);
                convs.addAll(archived);
                for (String conv : convs) {
                    long read = reads.getOrDefault(conv, 0L);
                    if ((read > 0 || muted.contains(conv) || archived.contains(conv)) && (Conv.isDm(conv) || Conv.isGroup(conv))) {
                        rows.put(new Row("convMembers", conv + "|" + id), List.of(read, muted.contains(conv),
                                s.shownToAll.getOrDefault(id, Map.of()).getOrDefault(conv, -1L), archived.contains(conv)));
                        s.shownReads.getOrDefault(id, Map.of()).getOrDefault(conv, Map.of()).forEach((viewer, shown) -> {
                            if (s.users.containsKey(viewer)) {
                                rows.put(new Row("shownReads", conv + "|" + id + "|" + viewer), List.of(shown));
                            }
                        });
                    }
                }
            }
            case SETTINGS -> {
                State.Settings x = s.settings.get(id);
                if (x != null) {
                    rows.put(new Row("settings", id), List.of(x.requestPolicy, x.presenceMode, x.updated, x.showBadge));
                }
            }
            case META -> {
                Map<Integer, Folder> folders = s.foldersOf(id);
                folders.forEach((n, f) -> rows.put(new Row("folders", id + "|" + n), List.of(f.position, f.color, f.icon)));
                s.metas.getOrDefault(id, Map.of()).forEach((b, m) -> {
                    if (s.users.containsKey(b)) {
                        rows.put(new Row("metas", id + "|" + b), List.of(m.favorite, m.pinned, m.position, m.color));
                        m.folders.stream().filter(folders::containsKey)
                                .forEach(n -> rows.put(new Row("folderMembers", id + "|" + b + "|" + n), List.of()));
                    }
                });
            }
            case PRIVACY -> {
                s.levels.getOrDefault(id, Map.of()).forEach((key, l) -> rows.put(new Row("levels", id + "|" + key.id), List.of(l.id)));
                s.exceptions.getOrDefault(id, Map.of()).forEach((b, rules) -> {
                    if (s.users.containsKey(b)) {
                        rules.forEach((key, allow) -> rows.put(new Row("exceptions", id + "|" + b + "|" + key.id), List.of(allow)));
                    }
                });
            }
            case STATUS -> {
                State.Status x = s.statuses.get(id);
                if (x != null) {
                    List<Object> values = new ArrayList<>();
                    for (StatusText t : new StatusText[]{x.own(), x.shown()}) {
                        values.addAll(t == null ? List.of("", "", 0L) : List.of(t.text, t.emoji, t.until));
                    }
                    rows.put(new Row("statuses", id), values);
                }
            }
            case PROFILE -> {
                profileRows(id + "|false", s.profiles.get(id), rows);
                profileRows(id + "|true", s.oldProfiles.get(id), rows);
            }
            case PLAYED -> {
                State.Played p = s.played.get(id);
                if (p != null) {
                    List<Object> values = new ArrayList<>();
                    for (PlayTime t : new PlayTime[]{p.own(), p.shown()}) {
                        values.addAll(List.of(t.total(), t.multiplayer(), t.sessions(), t.longest()));
                    }
                    rows.put(new Row("playtime", id), values);
                }
                s.togetherFrom(id).forEach((b, minutes) -> {
                    if (s.users.containsKey(b)) {
                        rows.put(new Row("together", id + "|" + b), List.of(minutes));
                    }
                });
                s.sharedServers.getOrDefault(id, Map.of()).forEach((b, l) -> {
                    if (s.users.containsKey(b)) {
                        l.forEach(x -> rows.put(new Row("sharedServers", id + "|" + b + "|" + x.address()), List.of(x.minutes(), x.first())));
                    }
                });
            }
            case NOTES -> s.notesOf(id).forEach(n -> {
                if (s.users.containsKey(n.player())) {
                    rows.put(new Row("notes", id + "|" + n.id()), List.of(n.kind().id, n.player(), n.read()));
                }
            });
            case DISCOVER -> {
                State.Sharing x = s.sharing.get(id);
                if (x != null) {
                    rows.put(new Row("sharing", id), List.of(String.join(",", Discover.ids(x.feed())), x.levels(), x.history()));
                }
                pairRows(s, id, s.follows, "follows", rows);
                pairRows(s, id, s.hidden, "notSuggested", rows);
                s.deedsOf(id).forEach(n -> rows.put(new Row("activities", id + "|" + n.at()), List.of(n.kind().id, n.detail(), n.friendsOnly())));
                s.worn.getOrDefault(id, Set.of()).forEach(cosmetic -> rows.put(new Row("worn", id + "|" + cosmetic), List.of()));
            }
            default -> throw new IllegalArgumentException(k.toString());
        }
        return rows;
    }

    private static void profileRows(String key, ProfileInfo p, Map<Row, List<Object>> rows) {
        if (p == null) {
            return;
        }
        rows.put(new Row("profiles", key), List.of(p.about(), p.color(), p.banner(), String.join(",", p.interests()), p.count()));
        int n = 0;
        for (ProfileInfo.Link l : p.links()) {
            rows.put(new Row("profileLinks", key + "|" + l.service().id), List.of(l.name(), n++));
        }
        n = 0;
        for (String address : p.servers()) {
            rows.put(new Row("profileServers", key + "|" + n++), List.of(address));
        }
    }

    private static void groupRows(State s, State.GroupRec g, Map<Row, List<Object>> rows) {
        if (g == null || !s.users.containsKey(g.owner)) {
            return;
        }
        rows.put(new Row("groups", g.id), List.of(g.name, g.description == null ? "" : g.description, g.icon, g.color, g.owner, g.created));
        int pos = 0;
        for (Role r : g.roles.values()) {
            rows.put(new Row("roles", g.id + "|" + r.id), List.of(r.name, r.icon, r.color, r.manage, pos++));
        }
        pos = 0;
        for (Map.Entry<String, State.MemberRec> m : g.members.entrySet()) {
            if (s.users.containsKey(m.getKey())) {
                rows.put(new Row("members", g.id + "|" + m.getKey()), List.of(m.getValue().role, m.getValue().joined, pos));
            }
            pos++;
        }
    }

    private static void pairRows(State s, String a, Map<String, Map<String, Long>> src, String table, Map<Row, List<Object>> rows) {
        src.getOrDefault(a, Map.of()).forEach((b, at) -> {
            if (!a.equals(b) && s.users.containsKey(b)) {
                rows.put(new Row(table, a + "|" + b), List.of(at));
            }
        });
    }

    // ---------------------------------------------------------------- keys and devices, written at once

    @Override
    public Map<String, Keyring> keyrings() throws IOException {
        return transaction(c -> keyrings(c, null));
    }

    @Override
    public Keyring keyring(String uuid) throws IOException {
        return transaction(c -> keyrings(c, uuid)).getOrDefault(uuid, Keyring.NONE);
    }

    /** @param uuid null for all accounts */
    private static Map<String, Keyring> keyrings(Connection c, String uuid) throws SQLException {
        String where = uuid == null ? "" : " WHERE uuid = ?";
        Object[] args = uuid == null ? new Object[0] : new Object[]{uuid};
        Map<String, Map<String, Keyring.Device>> devices = new HashMap<>();
        query(c, "SELECT uuid, id, pc, name, kind, public_key, since, last_active, COALESCE(revoked, 0) FROM user_devices" + where,
                rs -> devices.computeIfAbsent(rs.getString(1).strip(), k -> new HashMap<>()).put(rs.getString(2).strip(),
                        new Keyring.Device(rs.getString(2).strip(), rs.getString(3).strip(), rs.getString(4),
                                rs.getString(5).equals("game"), rs.getBytes(6), rs.getLong(7), rs.getLong(8), rs.getLong(9))), args);
        Map<String, Keyring.Identity> identities = new HashMap<>();
        query(c, "SELECT uuid, list, list_signature, since FROM user_identities" + where, rs -> identities.put(rs.getString(1).strip(),
                new Keyring.Identity(DeviceList.parse(rs.getBytes(2)), rs.getBytes(2), rs.getBytes(3), rs.getLong(4))), args);
        Map<String, Keyring.Waiting> waiting = new HashMap<>();
        query(c, "SELECT uuid, pc, name, launcher_key, game_key, nonce, expires FROM device_requests" + where,
                rs -> waiting.put(rs.getString(1).strip(), new Keyring.Waiting(rs.getString(2).strip(), rs.getString(3), rs.getBytes(4),
                        rs.getBytes(5), rs.getBytes(6), rs.getLong(7))), args);
        Map<String, Keyring.Reset> resets = new HashMap<>();
        query(c, "SELECT uuid, list, list_signature, name, requested, due FROM identity_resets" + where,
                rs -> resets.put(rs.getString(1).strip(), new Keyring.Reset(DeviceList.parse(rs.getBytes(2)), rs.getBytes(2),
                        rs.getBytes(3), rs.getString(4), rs.getLong(5), rs.getLong(6))), args);
        Map<String, byte[]> recovery = new HashMap<>();
        query(c, "SELECT uuid, data FROM recovery_blobs" + where, rs -> recovery.put(rs.getString(1).strip(), rs.getBytes(2)), args);
        Set<String> all = new HashSet<>(devices.keySet());
        all.addAll(identities.keySet());
        Map<String, Keyring> rings = new HashMap<>();
        all.forEach(u -> rings.put(u, new Keyring(identities.get(u), Map.copyOf(devices.getOrDefault(u, Map.of())), waiting.get(u),
                resets.get(u), recovery.get(u))));
        return rings;
    }

    @Override
    public void saveKeyring(String uuid, Keyring before, Keyring after) throws IOException {
        transaction(c -> {
            Keyring.Identity old = before.identity();
            Keyring.Identity now = after.identity();
            // always: an account that was deleted and came back must not get what was meant for the old one
            List<Boolean> same = query(c, "SELECT generation, list_number, public_key FROM user_identities WHERE uuid = ? FOR UPDATE",
                    rs -> old != null && rs.getLong(1) == old.list().generation() && rs.getLong(2) == old.list().number()
                            && Arrays.equals(rs.getBytes(3), old.list().identity()), uuid);
            if (old == null ? !same.isEmpty() : !same.equals(List.of(true))) {
                throw new SQLException("The stored identity is another one");
            }
            if (now != old) {
                DeviceList l = now.list();
                int rows = old == null
                        ? update(c, "INSERT INTO user_identities (public_key, generation, since, list_number, list, list_signature, uuid) "
                                + "VALUES (?, ?, ?, ?, ?, ?, ?) ON CONFLICT (uuid) DO NOTHING", l.identity(), l.generation(), now.since(),
                        l.number(), now.signed(), now.signature(), uuid)
                        : update(c, "UPDATE user_identities SET public_key = ?, generation = ?, since = ?, list_number = ?, list = ?, "
                                + "list_signature = ? WHERE uuid = ?", l.identity(), l.generation(), now.since(), l.number(),
                        now.signed(), now.signature(), uuid);
                if (rows != 1) {
                    throw new SQLException("The stored identity is another one");
                }
            }
            for (Keyring.Device d : after.devices().values()) {
                Keyring.Device was = before.devices().get(d.id());
                if (d == was) {
                    continue;
                }
                int rows = update(c, "INSERT INTO user_devices (id, uuid, pc, kind, name, public_key, state, since, last_active, revoked) "
                                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, NULLIF(?, 0)) ON CONFLICT (id) DO UPDATE SET name = EXCLUDED.name, "
                                + "state = EXCLUDED.state, last_active = EXCLUDED.last_active, revoked = EXCLUDED.revoked "
                                + "WHERE user_devices.uuid = EXCLUDED.uuid", d.id(), uuid,
                        d.pc(), d.kind(), d.name(), d.key(), d.active() ? "active" : "revoked", d.since(), d.lastActive(), d.revoked());
                if (rows != 1) {
                    throw new SQLException("The device belongs to another account");
                }
                if (!d.active() && (was == null || was.active())) {
                    update(c, "DELETE FROM key_packages WHERE device = ?", d.id());
                }
            }
            Keyring.Waiting w = after.waiting();
            if (w != before.waiting()) {
                update(c, "DELETE FROM device_requests WHERE uuid = ?", uuid);
                if (w != null) {
                    update(c, "INSERT INTO device_requests (uuid, pc, name, launcher_key, game_key, nonce, expires) VALUES "
                            + "(?, ?, ?, ?, ?, ?, ?)", uuid, w.pc(), w.name(), w.launcher(), w.game(), w.nonce(), w.expires());
                }
            }
            Keyring.Reset r = after.reset();
            if (r != before.reset()) {
                update(c, "DELETE FROM identity_resets WHERE uuid = ?", uuid);
                if (r != null) {
                    update(c, "INSERT INTO identity_resets (uuid, list, list_signature, name, requested, due) VALUES (?, ?, ?, ?, ?, ?)",
                            uuid, r.signed(), r.signature(), r.name(), r.requested(), r.due());
                }
            }
            if (after.recovery() != before.recovery()) {
                update(c, "DELETE FROM recovery_blobs WHERE uuid = ?", uuid);
                if (after.recovery() != null) {
                    update(c, "INSERT INTO recovery_blobs (uuid, data, changed) VALUES (?, ?, ?)", uuid, after.recovery(),
                            System.currentTimeMillis());
                }
            }
            return null;
        });
    }

    private static final String ADD_PACKAGE = "INSERT INTO key_packages (device, hash, data, last_resort, created) VALUES (?, ?, ?, ?, ?) "
            + "ON CONFLICT (hash) DO NOTHING";
    private static final String FREE = " FROM key_packages WHERE device = ? AND issued IS NULL AND NOT last_resort ";

    @Override
    public int publish(String device, List<byte[]> packages, byte[] lastResort, long replace, long now, long since) throws IOException {
        return transaction(c -> {
            for (byte[] p : packages) {
                if (update(c, ADD_PACKAGE, device, KeyFormat.sha256(p), p, false, now) != 1) {
                    throw new Hub.Refusal("keys.invalid");
                }
            }
            if (lastResort != null) {
                byte[] hash = KeyFormat.sha256(lastResort);
                // clients send the one they have again and again; it does not get younger by that
                if (query(c, "SELECT 1 FROM key_packages WHERE device = ? AND last_resort AND (hash = ? OR created >= ?)", rs -> 1, device,
                        hash, replace).isEmpty()) {
                    update(c, "DELETE FROM key_packages WHERE device = ? AND last_resort", device);
                    if (update(c, ADD_PACKAGE, device, hash, lastResort, true, now) != 1) {
                        throw new Hub.Refusal("keys.invalid");
                    }
                }
            }
            update(c, "DELETE FROM key_packages WHERE id IN (SELECT id" + FREE + "ORDER BY id DESC OFFSET ?)", device, PACKAGES);
            update(c, "DELETE FROM key_packages WHERE id IN (SELECT id FROM key_packages WHERE device = ? AND issued IS NOT NULL "
                    + "ORDER BY id DESC OFFSET ?)", device, ISSUED);
            return count(c, device, since);
        });
    }

    private static int count(Connection c, String device, long since) throws SQLException {
        return query(c, "SELECT COUNT(*)" + FREE + "AND created > ?", rs -> rs.getInt(1), device, since).get(0);
    }

    @Override
    public Set<String> supplied(Collection<String> devices, long since) throws IOException {
        return transaction(c -> {
            Set<String> s = new HashSet<>();
            for (String device : devices) {
                if (!query(c, "SELECT 1 FROM key_packages WHERE device = ? AND issued IS NULL AND created > ? LIMIT 1", rs -> 1, device, since)
                        .isEmpty()) {
                    s.add(device);
                }
            }
            return s;
        });
    }

    @Override
    public List<Issued> claim(Collection<String> devices, int perDay, long now, long since) throws IOException {
        return transaction(c -> {
            List<Issued> out = new ArrayList<>();
            for (String device : devices) {
                byte[][] data = new byte[1][];
                boolean enough = query(c, "SELECT COUNT(*) FROM key_packages WHERE device = ? AND issued > ?", rs -> rs.getInt(1), device,
                        now - DeviceService.DAY).get(0) >= perDay;
                List<Long> id = enough ? List.of() : query(c, "SELECT id, data" + FREE + "AND created > ? ORDER BY id LIMIT 1 FOR UPDATE SKIP LOCKED", rs -> {
                    data[0] = rs.getBytes(2);
                    return rs.getLong(1);
                }, device, since);
                if (!id.isEmpty()) {
                    update(c, "UPDATE key_packages SET issued = ?, data = NULL WHERE id = ?", now, id.get(0));
                } else {
                    query(c, "SELECT data FROM key_packages WHERE device = ? AND last_resort AND created > ?",
                            rs -> data[0] = rs.getBytes(1), device, since);
                }
                out.add(new Issued(device, data[0], id.isEmpty(), count(c, device, since)));
            }
            return out; // only after the commit
        });
    }

    @Override
    public Map<String, Integer> packages(Collection<String> devices, long since) throws IOException {
        return transaction(c -> {
            Map<String, Integer> n = new HashMap<>();
            for (String d : devices) {
                n.put(d, count(c, d, since));
            }
            return n;
        });
    }

    @Override
    public void forgetPackages(long time) throws IOException {
        transaction(c -> update(c, "DELETE FROM key_packages WHERE created <= ?", time));
    }

    // ---------------------------------------------------------------- encrypted chats

    private static final String ENTRY = "e.n, e.conv, e.sender, e.group_id, e.epoch, e.kind, e.id, e.at, e.data, e.proof";

    private static ChatEntry entry(ResultSet rs) throws SQLException {
        return new ChatEntry(rs.getLong(1), rs.getString(2), rs.getString(3).strip(), rs.getBytes(4), rs.getLong(5), rs.getString(6),
                rs.getBytes(7), rs.getLong(8), rs.getBytes(9), rs.getBytes(10));
    }

    @Override
    public Chats chats() throws IOException {
        return transaction(c -> {
            Map<String, Map<String, Boolean>> members = new HashMap<>();
            query(c, "SELECT conv, device, lost FROM mls_members", rs -> members.computeIfAbsent(rs.getString(1), k -> new LinkedHashMap<>())
                    .put(rs.getString(2).strip(), !rs.getBoolean(3)));
            Map<String, ChatGroup> groups = new HashMap<>();
            query(c, "SELECT conv, group_id, epoch FROM mls_groups", rs -> groups.put(rs.getString(1),
                    new ChatGroup(rs.getBytes(2), rs.getLong(3), members.getOrDefault(rs.getString(1), Map.of()))));
            return new Chats(groups, circles(c), query(c, "SELECT GREATEST((SELECT COALESCE(MAX(n), 0) FROM mls_entries), "
                    + "(SELECT value FROM counters WHERE name = 'last_entry'))", rs -> rs.getLong(1)).get(0));
        });
    }

    private static Map<String, Circle> circles(Connection c) throws SQLException {
        Map<String, Circle.Draft> all = new HashMap<>();
        query(c, "SELECT id, owner, created FROM chat_groups", rs -> all.put(rs.getString(1),
                new Circle.Draft(rs.getString(2), rs.getLong(3))));
        query(c, "SELECT group_id, role, rights FROM chat_group_roles", rs -> all.get(rs.getString(1)).roles.put(rs.getInt(2), rs.getInt(3)));
        query(c, "SELECT group_id, uuid, role, joined, link, proof FROM chat_group_members ORDER BY group_id, position",
                rs -> all.get(rs.getString(1)).members.put(rs.getString(2),
                        new Circle.Member(rs.getInt(3), rs.getLong(4), rs.getString(5), rs.getBytes(6))));
        query(c, "SELECT group_id, uuid, invited_by, role, until FROM chat_group_invites ORDER BY group_id, position",
                rs -> all.get(rs.getString(1)).invites.put(rs.getString(2), new Circle.Invite(rs.getString(3), rs.getInt(4), rs.getLong(5))));
        query(c, "SELECT group_id, id, made_by, data, uses, used, until FROM chat_group_links ORDER BY until",
                rs -> all.get(rs.getString(1)).links.put(rs.getString(2),
                        new Circle.Link(rs.getString(3), rs.getBytes(4), rs.getInt(5), rs.getInt(6), rs.getLong(7))));
        Map<String, Circle> out = new HashMap<>();
        all.forEach((id, d) -> out.put(id, d.done()));
        return out;
    }

    @Override
    public void saveCircle(String id, Circle c) {
        synchronized (lock) {
            queue.circles.put(id, c);
        }
    }

    @Override
    public void saveGroup(String conv, ChatGroup g) {
        synchronized (lock) {
            queue.groups.put(conv, g);
        }
    }

    @Override
    public void addEntry(ChatEntry e, Collection<String> devices) {
        synchronized (lock) {
            queue.entries.add(new NewEntry(e, List.copyOf(devices)));
        }
    }

    @Override
    public void ackEntries(String device, long n) {
        synchronized (lock) {
            queue.acks.merge(device, n, Math::max);
        }
    }

    @Override
    public void dropEntries(String conv, String device, long n) {
        synchronized (lock) {
            queue.drops.add(new Drop(conv, device, n));
        }
    }

    private static void writeChats(Connection c, Queue q, Set<Long> refused, boolean single) throws SQLException {
        if (!q.circles.isEmpty()) {
            writeCircles(c, q.circles, single);
        }
        Map<String, ChatGroup> groups = new LinkedHashMap<>(q.groups);
        groups.keySet().removeIf(q::gone);
        if (!groups.isEmpty()) {
            writeGroups(c, groups, single);
        }
        if (!q.entries.isEmpty()) {
            Set<Long> out = new HashSet<>();
            try (Rows r = new Rows(c, "mls_entries", "INSERT INTO mls_entries (n, conv, sender, group_id, epoch, kind, id, at, data, "
                    + "proof) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", single)) {
                for (NewEntry x : q.entries) {
                    ChatEntry e = x.entry;
                    if (q.gone(e.conv())) {
                        out.add(e.n());
                        continue;
                    }
                    r.ps.setLong(1, e.n());
                    r.ps.setString(2, e.conv());
                    r.ps.setString(3, e.sender());
                    r.ps.setBytes(4, e.group());
                    r.ps.setLong(5, e.epoch());
                    r.ps.setString(6, e.kind());
                    r.ps.setBytes(7, e.id());
                    r.ps.setLong(8, e.at());
                    r.ps.setBytes(9, e.data());
                    r.ps.setBytes(10, e.proof());
                    if (!r.add()) {
                        out.add(e.n());
                    }
                }
                r.send();
            }
            // all devices at once; one by one if the database refused something: then only the row it does not like is left out
            try (Rows r = new Rows(c, "mls_deliveries", "INSERT INTO mls_deliveries (device, n) SELECT unnest(?::text[]), ?", single)) {
                for (NewEntry x : q.entries) {
                    for (List<String> devices : out.contains(x.entry.n()) ? List.<List<String>>of() : portions(x.devices, single)) {
                        r.ps.setArray(1, c.createArrayOf("text", devices.toArray()));
                        r.ps.setLong(2, x.entry.n());
                        r.add();
                    }
                }
                r.send();
            }
            refused.addAll(out);
            update(c, "UPDATE counters SET value = GREATEST(value, ?) WHERE name = 'last_entry'", q.entries.get(q.entries.size() - 1).entry.n());
        }
        // an entry goes with the last delivery; both parts of a statement see what was there before it
        if (!q.acks.isEmpty()) {
            try (Rows r = new Rows(c, "mls_deliveries", "WITH gone AS (DELETE FROM mls_deliveries WHERE device = ? AND n <= ? RETURNING n) "
                    + "DELETE FROM mls_entries e USING gone WHERE e.n = gone.n AND NOT EXISTS (SELECT 1 FROM mls_deliveries d "
                    + "WHERE d.n = e.n AND d.device <> ?)", single)) {
                for (Map.Entry<String, Long> e : q.acks.entrySet()) {
                    r.ps.setString(1, e.getKey());
                    r.ps.setLong(2, e.getValue());
                    r.ps.setString(3, e.getKey());
                    r.add();
                }
                r.send();
            }
        }
        if (!q.drops.isEmpty()) {
            try (Rows r = new Rows(c, "mls_deliveries", "WITH gone AS (DELETE FROM mls_deliveries d USING mls_entries x WHERE x.n = d.n "
                    + "AND d.device = ? AND x.conv = ? AND d.n <= ? RETURNING d.n) DELETE FROM mls_entries e USING gone WHERE e.n = gone.n "
                    + "AND NOT EXISTS (SELECT 1 FROM mls_deliveries d WHERE d.n = e.n AND d.device <> ?)", single)) {
                for (Drop x : q.drops) {
                    r.ps.setString(1, x.device);
                    r.ps.setString(2, x.conv);
                    r.ps.setLong(3, x.n);
                    r.ps.setString(4, x.device);
                    r.add();
                }
                r.send();
            }
        }
        if (q.circles.containsValue(null)) {
            try (Rows r = new Rows(c, "chat_groups", "DELETE FROM chat_groups WHERE id = ?", single)) {
                for (Map.Entry<String, Circle> e : q.circles.entrySet()) {
                    if (e.getValue() == null) {
                        r.ps.setString(1, e.getKey());
                        r.add();
                    }
                }
                r.send();
            }
        }
    }

    private static List<List<String>> portions(List<String> all, boolean single) {
        return single ? all.stream().map(List::of).toList() : all.isEmpty() ? List.of() : List.of(all);
    }

    /** Everything of a group anew: it is small and does not change often. */
    private static void writeCircles(Connection c, Map<String, Circle> circles, boolean single) throws SQLException {
        List<Map.Entry<String, Circle>> all = circles.entrySet().stream().filter(e -> e.getValue() != null).toList();
        try (Rows g = new Rows(c, "chat_groups", "INSERT INTO chat_groups (id, owner, created) VALUES (?, ?, ?) "
                + "ON CONFLICT (id) DO UPDATE SET owner = EXCLUDED.owner", single)) {
            for (Map.Entry<String, Circle> e : all) {
                set(g, e.getKey(), e.getValue().owner(), e.getValue().created());
            }
            g.send();
        }
        for (String table : List.of("chat_group_roles", "chat_group_members", "chat_group_invites", "chat_group_links")) {
            try (PreparedStatement ps = c.prepareStatement("DELETE FROM " + table + " WHERE group_id = ANY(?::bpchar[])")) {
                ps.setArray(1, c.createArrayOf("text", all.stream().map(Map.Entry::getKey).toArray()));
                ps.executeUpdate();
            }
        }
        try (Rows roles = new Rows(c, "chat_group_roles", "INSERT INTO chat_group_roles (group_id, role, rights) VALUES (?, ?, ?)", single);
             Rows members = new Rows(c, "chat_group_members", "INSERT INTO chat_group_members (group_id, uuid, role, joined, link, proof, "
                     + "position) VALUES (?, ?, ?, ?, ?, ?, ?)", single);
             Rows invites = new Rows(c, "chat_group_invites", "INSERT INTO chat_group_invites (group_id, uuid, invited_by, role, until, "
                     + "position) VALUES (?, ?, ?, ?, ?, ?)", single);
             Rows links = new Rows(c, "chat_group_links", "INSERT INTO chat_group_links (id, group_id, made_by, data, uses, used, until) "
                     + "VALUES (?, ?, ?, ?, ?, ?, ?)", single)) {
            for (Map.Entry<String, Circle> e : all) {
                String id = e.getKey();
                Circle x = e.getValue();
                for (Map.Entry<Integer, Integer> role : x.roles().entrySet()) {
                    set(roles, id, role.getKey(), role.getValue());
                }
                int position = 0;
                for (Map.Entry<String, Circle.Member> m : x.members().entrySet()) {
                    set(members, id, m.getKey(), m.getValue().role(), m.getValue().joined(), m.getValue().link(), m.getValue().proof(),
                            position++);
                }
                for (Map.Entry<String, Circle.Invite> i : x.invites().entrySet()) {
                    set(invites, id, i.getKey(), i.getValue().by(), i.getValue().role(), i.getValue().until(), position++);
                }
                for (Map.Entry<String, Circle.Link> l : x.links().entrySet()) {
                    Circle.Link v = l.getValue();
                    set(links, l.getKey(), id, v.by(), v.data(), v.uses(), v.used(), v.until());
                }
            }
            for (Rows r : List.of(roles, members, invites, links)) {
                r.send();
            }
        }
    }

    private static void set(Rows r, Object... values) throws SQLException {
        for (int i = 0; i < values.length; i++) {
            if (values[i] instanceof byte[] b) {
                r.ps.setBytes(i + 1, b);
            } else {
                r.ps.setObject(i + 1, values[i]);
            }
        }
        r.add();
    }

    private static void writeGroups(Connection c, Map<String, ChatGroup> groups, boolean single) throws SQLException {
        try (Rows g = new Rows(c, "mls_groups", "INSERT INTO mls_groups (conv, user_a, user_b, group_id, epoch, chat_group) "
                + "VALUES (?, ?, ?, ?, ?, ?) "
                + "ON CONFLICT (conv) DO UPDATE SET group_id = EXCLUDED.group_id, epoch = EXCLUDED.epoch", single);
             Rows old = new Rows(c, "mls_members", "DELETE FROM mls_members WHERE conv = ?", single);
             Rows m = new Rows(c, "mls_members", "INSERT INTO mls_members (conv, device, lost) SELECT ?, unnest(?::text[]), ?", single)) {
            for (Map.Entry<String, ChatGroup> e : groups.entrySet()) {
                String conv = e.getKey();
                g.ps.setString(1, conv);
                boolean two = Conv.isDm(conv);
                g.ps.setString(2, two ? conv.substring(3, 35) : null);
                g.ps.setString(3, two ? conv.substring(36) : null);
                g.ps.setBytes(4, e.getValue().id());
                g.ps.setLong(5, e.getValue().epoch());
                g.ps.setString(6, Conv.groupId(conv));
                g.add();
                old.ps.setString(1, conv);
                old.add();
                for (boolean on : new boolean[]{true, false}) {
                    List<String> devices = e.getValue().members().entrySet().stream().filter(x -> x.getValue() == on).map(Map.Entry::getKey)
                            .toList();
                    for (List<String> some : portions(devices, single)) {
                        m.ps.setString(1, conv);
                        m.ps.setArray(2, c.createArrayOf("text", some.toArray()));
                        m.ps.setBoolean(3, !on);
                        m.add();
                    }
                }
            }
            g.send();
            old.send();
            m.send();
        }
    }

    @Override
    public Page entries(String device, long n, int max, int bytes) throws IOException {
        return transaction(c -> {
            // how much fits first, so that no page reads megabytes it does not give out
            long[] fits = {n, 0, 0};
            boolean[] more = {false};
            query(c, "SELECT e.n, octet_length(e.data) FROM mls_deliveries d JOIN mls_entries e ON e.n = d.n WHERE d.device = ? AND d.n > ? "
                    + "ORDER BY d.n LIMIT ?", rs -> {
                fits[1]++;
                fits[2] += rs.getInt(2);
                more[0] |= fits[1] > max || fits[1] > 1 && fits[2] > bytes;
                return more[0] ? 0 : (fits[0] = rs.getLong(1));
            }, device, n, max + 1);
            return new Page(query(c, "SELECT " + ENTRY + " FROM mls_deliveries d JOIN mls_entries e ON e.n = d.n WHERE d.device = ? "
                    + "AND d.n > ? AND d.n <= ? ORDER BY d.n", PgStore::entry, device, n, fits[0]), more[0]);
        });
    }

    @Override
    public List<Late> late(long time, int max) throws IOException {
        return transaction(c -> query(c, "SELECT e.conv, d.device FROM mls_deliveries d JOIN mls_entries e ON e.n = d.n "
                + "GROUP BY e.conv, d.device HAVING MIN(e.at) < ? OR COUNT(*) > ?", rs -> new Late(rs.getString(1), rs.getString(2).strip()),
                time, max));
    }

    // ---------------------------------------------------------------- files

    @Override
    public List<StoredFile> files() throws IOException {
        return transaction(c -> query(c, "SELECT id, owner, size, hash, created, expires, held FROM chat_files", rs -> new StoredFile(
                rs.getString(1), rs.getString(2), rs.getLong(3), rs.getBytes(4), rs.getLong(5), rs.getLong(6), rs.getBoolean(7))));
    }

    @Override
    public void saveFile(StoredFile f) {
        synchronized (lock) {
            queue.files.put(f.id(), f);
        }
    }

    @Override
    public void forgetFile(String id) {
        synchronized (lock) {
            queue.files.put(id, null);
        }
    }

    private static void writeFiles(Connection c, Map<String, StoredFile> files, boolean single) throws SQLException {
        if (files.isEmpty()) {
            return;
        }
        try (Rows add = new Rows(c, "chat_files", "INSERT INTO chat_files (id, owner, size, hash, created, expires, held) VALUES "
                + "(?, ?, ?, ?, ?, ?, ?) ON CONFLICT (id) DO UPDATE SET owner = EXCLUDED.owner, expires = EXCLUDED.expires, "
                + "held = EXCLUDED.held", single);
             Rows gone = new Rows(c, "chat_files", "DELETE FROM chat_files WHERE id = ?", single)) {
            for (Map.Entry<String, StoredFile> e : files.entrySet()) {
                StoredFile f = e.getValue();
                if (f == null) {
                    set(gone, e.getKey());
                } else {
                    set(add, f.id(), f.owner(), f.size(), f.hash(), f.created(), f.expires(), f.held());
                }
            }
            add.send();
            gone.send();
        }
    }

    @Override
    public byte[] serverKey(String name) throws IOException {
        return transaction(c -> {
            update(c, "INSERT INTO server_keys (name, value) VALUES (?, ?) ON CONFLICT (name) DO NOTHING", name, Hub.random(32));
            return query(c, "SELECT value FROM server_keys WHERE name = ?", rs -> rs.getBytes(1), name).get(0);
        });
    }

    /** Queued and written with the next {@link #prepare} (no database round trip inside the server lock). */
    @Override
    public void audit(String actor, String action, String target, String detail) {
        synchronized (lock) {
            queue.audits.add(new Object[]{System.currentTimeMillis(), actor, action, cut(target, 80), cut(detail, 500)});
        }
    }

    private static String cut(String s, int max) {
        return s == null ? null : s.length() > max ? s.substring(0, max) : s;
    }

    private static void writeAudits(Connection c, List<Object[]> audits, boolean single) throws SQLException {
        if (audits.isEmpty()) {
            return;
        }
        try (Rows r = new Rows(c, "audit_logs", "INSERT INTO audit_logs (at, actor, action, target, detail) VALUES (?, ?, ?, ?, ?)", single)) {
            for (Object[] a : audits) {
                r.ps.setLong(1, (Long) a[0]);
                for (int i = 1; i < 5; i++) {
                    r.ps.setString(i + 1, (String) a[i]);
                }
                r.add();
            }
            r.send();
        }
    }

    private void rollbackQuietly() {
        try {
            if (db != null) {
                db.rollback();
            }
        } catch (SQLException ignored) {
            // the next save reconnects
        }
    }

    @Override
    public synchronized void close() {
        closeGuard();
        if (db != null) {
            try {
                db.close();
            } catch (SQLException ignored) {
                // shutting down
            }
        }
    }
}
