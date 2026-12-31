package dev.lumora.social.server;

import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Every server test of {@link SocialServerTest} again, on a real PostgreSQL (started from the official binaries in a
 * temporary folder). Each test gets its own database; a restart inside a test keeps it.
 */
class SocialServerPgTest extends SocialServerTest {
    private static EmbeddedPostgres pg;
    private static final AtomicInteger DB = new AtomicInteger();
    private String database;

    @BeforeAll
    static void startDatabase() throws IOException {
        pg = EmbeddedPostgres.builder().start();
    }

    @AfterAll
    static void stopDatabase() throws IOException {
        if (pg != null) {
            pg.close();
        }
    }

    @BeforeEach
    void freshDatabase() throws Exception {
        database = "lumora_test_" + DB.incrementAndGet();
        try (Connection c = pg.getPostgresDatabase().getConnection(); Statement st = c.createStatement()) {
            st.execute("CREATE DATABASE " + database);
        }
    }

    String url() {
        return pg.getJdbcUrl("postgres", database);
    }

    @Override
    void startServer() throws IOException {
        server = Main.start(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), new PgStore(url(), "postgres", null), null, true);
    }

    @Override
    void setRank(dev.lumora.social.model.Profile p, String rank) throws Exception {
        try (ReleaseStore store = new ReleaseStore(url(), "postgres", null)) {
            // a new account is in the database with the next save, at most a second later
            await(() -> {
                try {
                    return store.setRole(p.uuid, rank);
                } catch (java.sql.SQLException e) {
                    throw new AssertionError(e);
                }
            }, "account in the database");
        }
    }

    @Override
    void ban(dev.lumora.social.model.Profile p) throws Exception {
        try (ReleaseStore store = new ReleaseStore(url(), "postgres", null)) {
            await(() -> {
                try {
                    return store.setBanned(p.uuid, true);
                } catch (java.sql.SQLException e) {
                    throw new AssertionError(e);
                }
            }, "account in the database");
        }
    }

    @Override
    boolean remembersNoncesAfterRestart() {
        return true;
    }

    @Test
    void oneRowTheDatabaseRefusesDoesNotKeepTheOthersFromBeingSaved() throws Exception {
        try (PgStore store = new PgStore(url(), "postgres", null)) {
            State s = store.load();
            for (var p : java.util.List.of(MAX, TOBY)) {
                s.users.put(p.uuid, new State.User(p.uuid, p.name));
            }
            State.GroupRec bad = new State.GroupRec("badgroup");
            bad.name = "x".repeat(200);
            bad.icon = "flag";
            bad.owner = MAX.uuid;
            s.groups.put(bad.id, bad);
            s.friends.computeIfAbsent(MAX.uuid, k -> new java.util.HashMap<>()).put(TOBY.uuid, 5L);
            store.save(s);
            s.editSettings(MAX.uuid).requestPolicy = "nobody";
            store.save(s);
        }
        try (PgStore store = new PgStore(url(), "postgres", null)) {
            State s = store.load();
            assertEquals(2, s.users.size());
            assertEquals(5L, s.friends.get(TOBY.uuid).get(MAX.uuid));
            assertEquals("nobody", s.settingsOf(MAX.uuid).requestPolicy);
            assertTrue(s.groups.isEmpty());
        }
    }

    @Test
    void messageIdsAreNotGivenAgainAfterAGroupWasDeleted() throws Exception {
        try (PgStore store = new PgStore(url(), "postgres", null)) {
            State s = store.load();
            s.users.put(MAX.uuid, new State.User(MAX.uuid, MAX.name));
            store.save(s);
            store.append(new dev.lumora.social.model.ChatMessage(41, "g:abc", MAX.uuid, "x", 1), null);
            assertTrue(store.prepareMessages(42).run().isEmpty());
            store.deleteConversation("g:abc");
            assertTrue(store.prepareMessages(42).run().isEmpty());
            assertEquals(0, store.messageCount());
        }
        try (PgStore store = new PgStore(url(), "postgres", null)) {
            assertEquals(42, store.load().nextMessageId);
        }
    }

    // ------------------------------------------------------------------ saving only what changed

    private static final int PLAYERS = 200;

    private static String player(int n) {
        return String.format("%032x", 0x5a0000 + n);
    }

    /** Players who all have a friend, settings, a read mark and every tenth a group. */
    private static void fill(State s) {
        for (int i = 0; i < PLAYERS; i++) {
            s.users.put(player(i), new State.User(player(i), "P" + i));
            s.touch(State.Part.USER, player(i));
        }
        for (int i = 0; i < PLAYERS; i++) {
            s.befriend(player(i), player((i + 1) % PLAYERS), i + 1);
            s.editSettings(player(i)).updated = i;
            s.read(player(i), dev.lumora.social.Conv.dm(player(i), player((i + 1) % PLAYERS)), i + 1);
            if (i % 10 == 0) {
                State.GroupRec g = new State.GroupRec("group" + i);
                g.name = "G" + i;
                g.description = "";
                g.icon = "flag";
                g.owner = player(i);
                g.roles.put("owner", new dev.lumora.social.model.Role("owner", "Owner", "crown", 1, true));
                g.members.put(player(i), new State.MemberRec("owner", 1));
                s.groups.put(g.id, g);
                s.touch(g);
            }
        }
    }

    /** What the database holds is what the memory holds. */
    private void checkStored(State expected) throws Exception {
        try (PgStore store = new PgStore(url(), "postgres", null)) {
            assertEquals(PgStore.snapshot(expected), PgStore.snapshot(store.load()));
        }
    }

    @Test
    void onlyChangedEntriesAreReadAndWritten() throws Exception {
        State s;
        try (PgStore store = new PgStore(url(), "postgres", null)) {
            s = store.load();
            fill(s);
            store.prepare(s).run();
            long parts = store.partsRead;
            long rows = store.rowsWritten;

            store.prepare(s).run();
            assertEquals(parts, store.partsRead, "nothing changed");
            s.editSettings(player(7)).requestPolicy = "nobody";
            store.prepare(s).run();
            assertEquals(parts + 1, store.partsRead);
            assertEquals(rows + 1, store.rowsWritten);
            s.befriend(player(1), player(100), 5); // one row, noted for both
            store.prepare(s).run();
            assertEquals(parts + 3, store.partsRead);
            assertEquals(rows + 2, store.rowsWritten);
            s.touch(State.Part.SETTINGS, player(8)); // noted without a difference
            store.prepare(s).run();
            assertEquals(rows + 2, store.rowsWritten);
        }
        checkStored(s);
    }

    @Test
    void afterRandomChangesTheDatabaseHoldsWhatTheMemoryHolds() throws Exception {
        java.util.Random r = new java.util.Random(6);
        State s;
        try (PgStore store = new PgStore(url(), "postgres", null)) {
            s = store.load();
            fill(s);
            for (int round = 0; round < 60; round++) {
                for (int i = 0; i < 20; i++) {
                    change(s, r);
                }
                store.prepare(s).run();
            }
        }
        checkStored(s);
    }

    private static void change(State s, java.util.Random r) {
        String a = player(r.nextInt(PLAYERS));
        String b = player(r.nextInt(PLAYERS));
        String conv = dev.lumora.social.Conv.dm(a, b);
        if (a.equals(b)) {
            return;
        }
        switch (r.nextInt(14)) {
            case 0 -> s.befriend(a, b, r.nextInt(1000) + 1);
            case 1 -> s.unfriend(a, b);
            case 2 -> s.request(a, b, r.nextInt(1000), System.currentTimeMillis() + 1_000_000 + r.nextInt(1000));
            case 3 -> s.dropRequest(a, b);
            case 4 -> s.block(a, b, r.nextInt(1000));
            case 5 -> s.unblock(a, b);
            case 6 -> s.read(a, conv, r.nextInt(1000) + 1);
            case 7 -> s.mute(a, conv, r.nextBoolean());
            case 8 -> s.leave(a, conv);
            case 9 -> s.editSettings(a).presenceMode = r.nextBoolean() ? "busy" : "invisible";
            case 10 -> {
                s.users.get(a).lastSeen = r.nextInt(1000);
                s.touch(State.Part.USER, a);
            }
            case 11 -> { // others go on seeing an old read mark
                if (s.reads.getOrDefault(a, java.util.Map.of()).containsKey(conv)) {
                    if (r.nextInt(3) == 0) {
                        s.freezeRead(a, conv);
                    } else {
                        s.freezeRead(a, conv, r.nextBoolean() ? b : player(r.nextInt(PLAYERS)), r.nextInt(1000));
                    }
                }
            }
            case 12 -> s.thawRead(a, conv, r.nextBoolean() ? java.util.List.of(b) : java.util.List.of());
            default -> {
                State.GroupRec g = s.groups.get("group" + r.nextInt(PLAYERS / 10) * 10);
                if (g != null && r.nextInt(20) == 0) {
                    s.groups.remove(g.id);
                    s.touch(g);
                } else if (g != null) {
                    if (!a.equals(g.owner) && g.members.remove(a) == null) {
                        g.members.put(a, new State.MemberRec("owner", r.nextInt(1000)));
                    }
                    s.touch(g);
                }
            }
        }
    }

    @Test
    void aForgottenNoteIsFoundInTime() throws Exception {
        State s;
        try (PgStore store = new PgStore(url(), "postgres", null)) {
            s = store.load();
            fill(s);
            store.prepare(s).run();
            s.users.get(player(3)).name = "Renamed"; // nobody notes this
            s.groups.remove("group10");
            long rows = store.rowsWritten;
            store.prepare(s).run();
            assertEquals(rows, store.rowsWritten);
            for (int i = 0; i < 130; i++) { // two rounds: what is gone is known after the first
                if (store.checkNext(s)) {
                    store.prepare(s).run();
                }
            }
            assertTrue(store.rowsWritten > rows);
        }
        checkStored(s);
    }

    @Test
    void whatCouldNotBeWrittenIsWrittenLater() throws Exception {
        State s;
        try (PgStore store = new PgStore(url(), "postgres", null);
             Connection c = java.sql.DriverManager.getConnection(url(), "postgres", null); Statement st = c.createStatement()) {
            s = store.load();
            fill(s);
            store.prepare(s).run();
            st.execute("ALTER TABLE user_settings RENAME TO away");
            s.editSettings(player(1)).requestPolicy = "nobody";
            s.unfriend(player(1), player(2));
            String conv = dev.lumora.social.Conv.dm(player(1), player(2));
            store.append(new dev.lumora.social.model.ChatMessage(5, conv, player(1), "x", 1), "n");
            Persistence.Write failing = store.prepare(s);
            org.junit.jupiter.api.Assertions.assertThrows(IOException.class, failing::run);
            s.editSettings(player(2)).requestPolicy = "nobody"; // changed meanwhile
            org.junit.jupiter.api.Assertions.assertThrows(IOException.class, store.prepare(s)::run);
            st.execute("ALTER TABLE away RENAME TO user_settings");
            store.prepare(s).run();
            assertEquals(1, store.messageCount());
        }
        checkStored(s);
    }

    // ------------------------------------------------------------------ one server at a time

    @Test
    @SuppressWarnings("try") // closed in the middle, that is the test
    void onlyOneServerWorksOnADatabase() throws Exception {
        long wait = PgStore.lockWaitMs;
        PgStore.lockWaitMs = 500;
        try (PgStore first = new PgStore(url(), "postgres", null)) {
            State s = first.load();
            s.users.put(MAX.uuid, new State.User(MAX.uuid, MAX.name));
            first.save(s);
            try (PgStore second = new PgStore(url(), "postgres", null)) {
                org.junit.jupiter.api.Assertions.assertThrows(IOException.class, second::load);
            }
            try (ReleaseStore command = new ReleaseStore(url(), "postgres", null)) {
                assertTrue(command.setRole(MAX.uuid, "team"), "commands run next to the server");
            }
            assertEquals("team", first.accounts().ranks().get(MAX.uuid));
            first.close();
            try (PgStore second = new PgStore(url(), "postgres", null)) {
                assertEquals(1, second.load().users.size());
            }
        } finally {
            PgStore.lockWaitMs = wait;
        }
    }

    @Test
    void withoutTheLockNothingIsWritten() throws Exception {
        long check = PgStore.lockCheckMs;
        PgStore.lockCheckMs = 0;
        try (PgStore store = new PgStore(url(), "postgres", null);
             Connection c = java.sql.DriverManager.getConnection(url(), "postgres", null); Statement st = c.createStatement()) {
            State s = store.load();
            s.users.put(MAX.uuid, new State.User(MAX.uuid, MAX.name));
            long key = count(st, "SELECT (classid::bigint << 32) | objid::bigint FROM pg_locks WHERE locktype = 'advisory' AND database = "
                    + "(SELECT oid FROM pg_database WHERE datname = current_database())");
            String end = "SELECT COUNT(pg_terminate_backend(pid)) FROM pg_locks WHERE locktype = 'advisory' AND database = "
                    + "(SELECT oid FROM pg_database WHERE datname = current_database())";
            assertEquals(1, count(st, end));
            await(() -> {
                try {
                    return count(st, "SELECT COUNT(*) FROM pg_locks WHERE locktype = 'advisory'") == 0;
                } catch (Exception e) {
                    throw new AssertionError(e);
                }
            }, "the end of the connection");
            store.save(s); // the lock is taken again
            assertEquals(1, count(st, end), "and held");
            st.execute("SELECT pg_advisory_lock(" + key + ")"); // waits for the end of the other connection
            s.users.put(TOBY.uuid, new State.User(TOBY.uuid, TOBY.name));
            org.junit.jupiter.api.Assertions.assertThrows(IOException.class, () -> store.save(s));
            assertEquals(1, count(st, "SELECT COUNT(*) FROM users"));
            st.execute("SELECT pg_advisory_unlock(" + key + ")");
            store.save(s);
            assertEquals(2, count(st, "SELECT COUNT(*) FROM users"), "nothing is lost");

            st.execute("UPDATE counters SET value = value + 1 WHERE name = 'server_start'"); // another server came and went
            s.users.put(SARAH.uuid, new State.User(SARAH.uuid, SARAH.name));
            org.junit.jupiter.api.Assertions.assertThrows(IOException.class, () -> store.save(s));
            assertEquals(2, count(st, "SELECT COUNT(*) FROM users"));
        } finally {
            PgStore.lockCheckMs = check;
        }
    }

    @Override
    void checkStorage() throws Exception {
        try (Connection c = java.sql.DriverManager.getConnection(url(), "postgres", null); Statement st = c.createStatement()) {
            assertEquals(3, count(st, "SELECT COUNT(*) FROM users"));
            assertEquals(2, count(st, "SELECT COUNT(*) FROM friendships"), "max-toby and max-sarah, each stored once");
            assertTrue(count(st, "SELECT COUNT(*) FROM messages") >= 61, "dm + 60 group messages");
            assertEquals(10, count(st, "SELECT MAX(version) FROM schema_version"));
        }
    }

    static long count(Statement st, String sql) throws Exception {
        try (ResultSet rs = st.executeQuery(sql)) {
            rs.next();
            return rs.getLong(1);
        }
    }
}
