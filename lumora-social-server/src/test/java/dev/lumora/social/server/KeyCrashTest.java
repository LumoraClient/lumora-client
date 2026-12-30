package dev.lumora.social.server;

import com.google.gson.JsonObject;
import dev.lumora.social.Js;
import dev.lumora.social.model.Profile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The process of the server is ended while many ask for KeyPackages: whoever got one is the only one who ever does. */
class KeyCrashTest {
    private static final int FRIENDS = 5;
    /** Together as many as one device gives away in a day. */
    private static final int ASKED = 5;
    private static final int KILLS = 3;

    @TempDir
    Path data;

    private final TestPc pc = new TestPc(SocialServerTest.MAX.uuid, "PC");
    private final Set<String> given = new HashSet<>();

    private static Profile friend(int n) {
        return new Profile(String.format("%032x", 0xc0000 + n), "Crash" + n);
    }

    @Test
    @Timeout(300)
    void noPackageIsGivenOutTwiceWhenTheServerDies() throws Exception {
        try (TestPostgres postgres = new TestPostgres()) {
            String url = postgres.create("lumora_key_crash");
            for (int round = 0; round <= KILLS; round++) {
                List<CompletableFuture<JsonObject>> asked;
                try (ServerProcess server = new ServerProcess(data.resolve("server" + round), url)) {
                    // the last ones are all answered
                    asked = ask(server, round == 0, round == KILLS ? FRIENDS * ASKED : 1 + round * 10);
                }
                int got = 0;
                for (CompletableFuture<JsonObject> f : asked) {
                    JsonObject answer;
                    try {
                        answer = WireClient.answer(f, "keys.claim");
                    } catch (IOException e) {
                        continue; // the server was gone
                    }
                    List<String> packages = Js.list(answer, "packages", p -> Js.str(p, "data", ""));
                    assertEquals(1, packages.size(), answer.toString());
                    assertTrue(given.add(packages.get(0)), "given out twice, round " + round);
                    got++;
                }
                assertTrue(got > 0);
                try (Connection c = DriverManager.getConnection(url, TestPostgres.USER, null); Statement st = c.createStatement()) {
                    st.execute("UPDATE key_packages SET issued = issued - 172800000"); // the next round is two days later
                }
            }
        }
    }

    /** Everybody asks at once, and the server is killed as soon as there are so many answers. */
    private List<CompletableFuture<JsonObject>> ask(ServerProcess server, boolean first, int enough) throws Exception {
        List<CompletableFuture<JsonObject>> asked = new ArrayList<>();
        AtomicInteger answers = new AtomicInteger();
        List<TestPlayer> friends = new ArrayList<>();
        try (TestPlayer owner = TestPlayer.login(server.port(), SocialServerTest.MAX)) {
            for (int i = 0; i < FRIENDS; i++) {
                TestPlayer f = TestPlayer.login(server.port(), friend(i));
                friends.add(f);
                if (first) {
                    TestPlayer.befriend(f, owner);
                }
            }
            if (first) {
                pc.create(owner);
            }
            pc.hello(owner, E2ee.GAME);
            for (String again : given.stream().limit(3).toList()) {
                assertEquals("keys.invalid", TestPc.code(owner, TestPc.packages(List.of(again), null)), "was given out before");
            }
            assertEquals(50, pc.packages(owner, E2ee.GAME, 50, false));
            for (int i = 0; i < ASKED; i++) {
                for (TestPlayer f : friends) {
                    CompletableFuture<JsonObject> answer = f.wire.request(Js.op("keys.claim").put("uuid", pc.account).json());
                    answer.thenRun(answers::incrementAndGet);
                    asked.add(answer);
                }
            }
            SocialServerTest.await(() -> answers.get() >= enough, "some answers");
            server.kill();
            assertEquals(List.of(), List.copyOf(server.trouble));
        } finally {
            friends.forEach(TestPlayer::close);
        }
        return asked;
    }
}
