package dev.lumora.social.server;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** {@link GroupChatTest} with PostgreSQL. */
class GroupChatPgTest extends GroupChatTest {
    private static final AtomicInteger DATABASES = new AtomicInteger();
    static final List<String> TABLES = List.of("chat_groups", "chat_group_roles", "chat_group_members", "chat_group_invites",
            "chat_group_links");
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
        url = postgres.create("lumora_groups_" + DATABASES.incrementAndGet());
    }

    @Override
    Persistence open() throws Exception {
        return new PgStore(url, TestPostgres.USER, null);
    }

    private List<Integer> counts() throws Exception {
        List<Integer> l = new ArrayList<>();
        try (Connection c = DriverManager.getConnection(url, TestPostgres.USER, null); Statement st = c.createStatement()) {
            for (String table : TABLES) {
                l.add((int) SocialServerPgTest.count(st, "SELECT COUNT(*) FROM " + table));
            }
            for (String table : List.of("mls_groups", "mls_members", "mls_entries", "mls_deliveries")) {
                l.add((int) SocialServerPgTest.count(st, "SELECT COUNT(*) FROM " + table));
            }
        }
        return l;
    }

    @Test
    void nothingIsLeftInTheTables() throws Exception {
        group();
        assertEquals("ok", max.group("group.kick", sarah));
        max.tidy();
        assertEquals("ok", max.invite(SARAH));
        restart();
        max.back();
        toby.back();
        restart();
        assertEquals(List.of(1, 4, 2, 1, 0, 1, 2, 0, 0), counts());
        max.back();
        toby.back();
        assertEquals("ok", max.send("wartet"));
        assertEquals("ok", max.group("group.delete"));
        stop();
        assertEquals(List.of(0, 0, 0, 0, 0, 0, 0, 0, 0), counts());
    }

    /** Both before the server writes for the first time. */
    @Test
    void aGroupThatIsGoneAtOnceDoesNoHarm() throws Exception {
        players();
        for (int i = 0; i < 20; i++) {
            max.on.wire.request(max.request("mls.create").put("group", E2ee.b64(E2ee.random(32))).put("members",
                    dev.lumora.social.Js.array(List.of(max.id), dev.lumora.social.Js::prim)).json());
            assertEquals("ok", max.group("group.delete"));
        }
        max.on.wire.sync();
        stop();
        assertEquals(List.of(0, 0, 0, 0, 0, 0, 0, 0, 0), counts());
    }
}
