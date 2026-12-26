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

    @Override
    void checkStorage() throws Exception {
        try (Connection c = java.sql.DriverManager.getConnection(url(), "postgres", null); Statement st = c.createStatement()) {
            assertEquals(3, count(st, "SELECT COUNT(*) FROM users"));
            assertEquals(2, count(st, "SELECT COUNT(*) FROM friendships"), "max-toby and max-sarah, each stored once");
            assertTrue(count(st, "SELECT COUNT(*) FROM messages") >= 61, "dm + 60 group messages");
            assertEquals(5, count(st, "SELECT MAX(version) FROM schema_version"));
        }
    }

    static long count(Statement st, String sql) throws Exception {
        try (ResultSet rs = st.executeQuery(sql)) {
            rs.next();
            return rs.getLong(1);
        }
    }
}
