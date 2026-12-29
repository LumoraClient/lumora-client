package dev.lumora.social.server;

import dev.lumora.social.model.Profile;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;

import java.io.IOException;
import java.util.concurrent.atomic.AtomicInteger;

/** {@link DeviceServiceTest} with PostgreSQL. */
class DeviceServicePgTest extends DeviceServiceTest {
    private static final AtomicInteger DATABASES = new AtomicInteger();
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
        url = postgres.create("lumora_devices_" + DATABASES.incrementAndGet());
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
                } catch (java.sql.SQLException e) {
                    throw new AssertionError(e);
                }
            }, "account in the database");
        }
    }
}
