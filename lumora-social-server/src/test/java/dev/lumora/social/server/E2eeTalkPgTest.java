package dev.lumora.social.server;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;

/**
 * {@link E2eeTalkTest} with PostgreSQL. Searched are all files of the database, also the log of its changes, in which even
 * deleted rows are still found. A backup is a dump of the same tables.
 */
@EnabledIfSystemProperty(named = "lumora.talk", matches = ".+")
class E2eeTalkPgTest extends E2eeTalkTest {
    private TestPostgres postgres;
    private Path folder;
    private String url;

    @Override
    Persistence open() throws Exception {
        if (postgres == null) {
            folder = data.resolve("postgres");
            postgres = new TestPostgres(folder);
            url = postgres.create("lumora_talk");
        }
        return new PgStore(url, TestPostgres.USER, null);
    }

    @Override
    Path kept() throws Exception {
        try (Connection c = DriverManager.getConnection(url, TestPostgres.USER, null); Statement st = c.createStatement()) {
            st.execute("CHECKPOINT"); // everything from the memory into the files
        }
        return folder;
    }

    @AfterEach
    void stopDatabase() throws Exception {
        stop();
        if (postgres != null) {
            postgres.close();
        }
    }
}
