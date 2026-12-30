package dev.lumora.social.server;

import dev.lumora.social.model.Profile;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** {@link ChatTest} with PostgreSQL. */
class ChatPgTest extends ChatTest {
    private static final AtomicInteger DATABASES = new AtomicInteger();
    private static final List<String> TABLES = List.of("mls_groups", "mls_members", "mls_entries", "mls_deliveries");
    private static TestPostgres postgres;
    private String url;

    @BeforeAll
    static void startDatabase() throws IOException {
        postgres = new TestPostgres();
    }

    @AfterAll
    static void stopDatabase() throws IOException {
        if (postgres != null) {
            postgres.close();
        }
    }

    @BeforeEach
    void freshDatabase() throws Exception {
        url = postgres.create("lumora_chat_" + DATABASES.incrementAndGet());
    }

    @Override
    Persistence open() throws Exception {
        return new PgStore(url, TestPostgres.USER, null);
    }

    @Override
    void rank(Profile p, String rank) throws Exception {
        try (ReleaseStore releases = new ReleaseStore(url, TestPostgres.USER, null)) {
            SocialServerTest.await(() -> {
                try {
                    return releases.setRole(p.uuid, rank);
                } catch (SQLException e) {
                    throw new AssertionError(e);
                }
            }, "account in the database");
        }
    }

    private Connection connect() throws SQLException {
        return DriverManager.getConnection(url, TestPostgres.USER, null);
    }

    /** Every column of every table, as text and as bytes. That is also all a backup holds, which is a dump of the database. */
    @Override
    Set<String> where(String text) throws Exception {
        Set<String> found = new TreeSet<>(super.where(text)); // there must be no files at all
        try (Connection c = connect()) {
            String base64 = E2ee.b64(bytes(text)).replace("=", "");
            for (String s : List.of(text, base64.substring(0, base64.length() - 1))) {
                TestPostgres.everywhere(c, s).forEach(where -> found.add(where + " as text"));
            }
            List<String[]> columns = new ArrayList<>();
            try (Statement st = c.createStatement(); ResultSet rs = st.executeQuery("SELECT table_name, column_name FROM "
                    + "information_schema.columns WHERE table_schema = 'public' AND data_type = 'bytea'")) {
                while (rs.next()) {
                    columns.add(new String[]{rs.getString(1), rs.getString(2)});
                }
            }
            assertTrue(columns.size() > 5);
            for (String[] n : columns) {
                try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM " + n[0] + " WHERE position(? IN " + n[1] + ") > 0 LIMIT 1")) {
                    ps.setBytes(1, bytes(text));
                    try (ResultSet rs = ps.executeQuery()) {
                        if (rs.next()) {
                            found.add(n[0].equals("mls_entries") && n[1].equals("data") ? ENTRIES : n[0] + "." + n[1]);
                        }
                    }
                }
            }
        }
        return found;
    }

    /** What an entry needs is gone once it was confirmed everywhere, and a group with an account, also if an older server deletes it. */
    @Test
    void nothingIsLeftInTheTables() throws Exception {
        talking();
        assertEquals("ok", game.send(group, 1, "x"));
        for (Device d : List.of(game, launcher, toby)) {
            d.synced();
        }
        restart();
        try (Connection c = connect(); Statement st = c.createStatement()) {
            assertEquals(List.of(1, 3, 0, 0), counts(st));
        }
        toby.synced();
        game.synced();
        assertEquals("ok", game.send(group, 1, "x"));
        stop();
        try (Connection c = connect(); Statement st = c.createStatement()) {
            assertEquals(List.of(1, 3, 1, 3), counts(st));
            st.executeUpdate("DELETE FROM users WHERE uuid = '" + TOBY.uuid + "'");
            assertEquals(List.of(0, 0, 0, 0), counts(st));
        }
    }

    private static List<Integer> counts(Statement st) throws Exception {
        List<Integer> l = new ArrayList<>();
        for (String table : TABLES) {
            l.add((int) SocialServerPgTest.count(st, "SELECT COUNT(*) FROM " + table));
        }
        return l;
    }
}
