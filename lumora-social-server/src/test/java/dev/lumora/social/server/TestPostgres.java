package dev.lumora.social.server;

import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;

import java.io.IOException;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/** A real PostgreSQL in a temporary folder, gone after the test. */
final class TestPostgres implements AutoCloseable {
    static final String USER = "postgres";
    private final EmbeddedPostgres pg;

    TestPostgres() throws IOException {
        pg = EmbeddedPostgres.builder().setPGStartupWait(Duration.ofSeconds(60)).start();
    }

    /** With its files in this folder. */
    TestPostgres(Path folder) throws IOException {
        pg = EmbeddedPostgres.builder().setPGStartupWait(Duration.ofSeconds(60)).setDataDirectory(folder).start();
    }

    /** Creates an empty database; gives its address. */
    String create(String name) throws SQLException {
        try (Connection c = pg.getPostgresDatabase().getConnection(); Statement st = c.createStatement()) {
            st.execute("CREATE DATABASE " + name);
        }
        return pg.getJdbcUrl(USER, name);
    }

    /** Whether somebody is still connected: after a crash the database may be finishing the last transaction. */
    boolean inUse(String name) {
        try (Connection c = pg.getPostgresDatabase().getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT COUNT(*) FROM pg_stat_activity WHERE datname = ?")) {
            ps.setString(1, name);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getLong(1) > 0;
            }
        } catch (SQLException e) {
            throw new AssertionError(e);
        }
    }

    /** Where in the whole database a text occurs, as "table.column": also in tables nobody thought of. */
    static List<String> everywhere(Connection c, String text) throws SQLException {
        List<String> columns = new ArrayList<>();
        try (Statement st = c.createStatement(); ResultSet rs = st.executeQuery("SELECT table_name, column_name FROM information_schema.columns "
                + "WHERE table_schema = 'public' AND data_type IN ('character', 'character varying', 'text') ORDER BY 1, 2")) {
            while (rs.next()) {
                columns.add(rs.getString(1) + "." + rs.getString(2));
            }
        }
        List<String> found = new ArrayList<>();
        for (String column : columns) {
            String[] n = column.split("\\.");
            try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM " + n[0] + " WHERE strpos(CAST(" + n[1] + " AS TEXT), ?) > 0 LIMIT 1")) {
                ps.setString(1, text);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        found.add(column);
                    }
                }
            }
        }
        return found;
    }

    @Override
    public void close() throws IOException {
        pg.close();
    }
}
