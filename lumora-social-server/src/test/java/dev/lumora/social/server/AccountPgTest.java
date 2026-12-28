package dev.lumora.social.server;

import dev.lumora.social.model.Profile;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;

import java.io.IOException;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** {@link AccountTest} with PostgreSQL. */
class AccountPgTest extends AccountTest {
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
        url = postgres.create("lumora_account_" + DATABASES.incrementAndGet());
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

    /** As the release service writes it, with the name of the account. */
    @Override
    void actOnReleases(Profile p) throws Exception {
        try (Connection c = DriverManager.getConnection(url, TestPostgres.USER, null); Statement st = c.createStatement()) {
            assertEquals(1, st.executeUpdate("INSERT INTO audit_logs (at, actor, action, target, detail) VALUES (1, '" + p.uuid
                    + "', 'build_status', 'snapshot/x', '" + p.name + ": active')"));
        }
    }

    @Override
    void checkAuthorIsGone(String report) throws Exception {
        try (Connection c = DriverManager.getConnection(url, TestPostgres.USER, null); Statement st = c.createStatement()) {
            assertEquals(1, SocialServerPgTest.count(st, "SELECT COUNT(*) FROM user_reports WHERE reporter IS NULL AND text = '" + report
                    + "'"));
        }
    }

    @Override
    void checkNothingIsLeft(String uuid) throws Exception {
        try (Connection c = DriverManager.getConnection(url, TestPostgres.USER, null); Statement st = c.createStatement()) {
            for (String where : List.of("users WHERE uuid", "minecraft_accounts WHERE uuid",
                    "friendships WHERE user_a", "friendships WHERE user_b",
                    "friend_requests WHERE from_uuid", "blocked_users WHERE blocker", "blocked_users WHERE blocked",
                    "group_members WHERE uuid", "user_groups WHERE owner", "conversation_members WHERE uuid", "messages WHERE sender",
                    "user_settings WHERE uuid", "deletion_jobs WHERE uuid", "audit_logs WHERE actor", "audit_logs WHERE target")) {
                assertEquals(0, SocialServerPgTest.count(st, "SELECT COUNT(*) FROM " + where + " = '" + uuid + "'"), where);
            }
            assertEquals(0, SocialServerPgTest.count(st, "SELECT COUNT(*) FROM conversations WHERE id LIKE '%" + uuid + "%'"));
            assertEquals(List.of(), TestPostgres.everywhere(c, uuid), "also not in tables that came later");
            assertEquals(0, SocialServerPgTest.count(st, "SELECT COUNT(*) FROM audit_logs WHERE detail LIKE '%"
                    + SocialServerTest.TOBY.name + "%'"));
        }
    }
}
