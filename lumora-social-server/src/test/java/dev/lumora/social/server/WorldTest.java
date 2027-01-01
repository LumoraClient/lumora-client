package dev.lumora.social.server;

import com.google.gson.JsonObject;
import dev.lumora.social.Js;
import dev.lumora.social.Rules;
import dev.lumora.social.WorldTunnel;
import dev.lumora.social.model.Profile;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Who sees a shared world, who gets into it, and when the connection ends. Max is the host, Toby and Sarah are friends. */
@Timeout(60)
class WorldTest {
    private static final Profile MAX = SocialServerTest.MAX;
    private static final Profile TOBY = SocialServerTest.TOBY;
    private static final Profile SARAH = SocialServerTest.SARAH;
    private static final Profile MOD = ServerFixture.MOD;
    private static final Profile STRANGER = new Profile("55555555555555555555555555555555", "Stranger");
    private static final InetAddress HERE = InetAddress.getLoopbackAddress();

    @TempDir
    Path data;
    private final HttpClient http = HttpClient.newHttpClient();
    private final List<TestPlayer> open = new ArrayList<>();
    private Main.Running server;
    private int relay;
    private TestPlayer max;
    private TestPlayer toby;
    private TestPlayer sarah;

    @BeforeAll
    static void quiet() {
        Log.quiet = true;
    }

    @BeforeEach
    void start() throws Exception {
        Files.writeString(data.resolve("ranks.json"), "{\"" + MOD.uuid + "\":\"team\"}");
        server = Main.start(new InetSocketAddress(HERE, 0), new FileStore(data), null, true, true);
        relay = server.worlds(new InetSocketAddress(HERE, 0));
        TestLimits.raise(server.hub());
        max = login(MAX);
        toby = login(TOBY);
        sarah = login(SARAH);
        TestPlayer.befriend(max, toby);
        TestPlayer.befriend(max, sarah);
    }

    @AfterEach
    void stop() {
        WorldService.lostMs = 60_000;
        open.forEach(TestPlayer::close);
        server.close();
    }

    private TestPlayer login(Profile p) throws IOException {
        TestPlayer t = TestPlayer.login(server.port(), p);
        open.add(t);
        return t;
    }

    private static String open(boolean friends, int max) {
        return "{'op':'world.open','version':'1.21.4','name':'Insel','friends':" + friends + ",'max':" + max + "}";
    }

    private static String about(String op, Profile p) {
        return "{'op':'" + op + "','uuid':'" + p.uuid + "','version':'1.21.4'}";
    }

    private static final String JOIN = about("world.join", MAX);

    /** The world as the player was told last, or null. */
    private static JsonObject seen(TestPlayer by) throws IOException {
        by.wire.sync();
        List<JsonObject> all = by.told.stream().filter(o -> List.of("world", "worlds").contains(Js.str(o, "op", ""))).toList();
        JsonObject o = all.get(all.size() - 1);
        if (Js.str(o, "op", "").equals("world")) {
            return Js.obj(o, "world");
        }
        List<JsonObject> l = Js.list(o, "worlds", x -> x);
        return l.isEmpty() ? null : Js.obj(l.get(0), "world");
    }

    private JsonObject mine() throws IOException {
        max.wire.sync();
        List<JsonObject> all = max.all("world.mine");
        return Js.obj(all.get(all.size() - 1), "world");
    }

    private static List<String> names(JsonObject world, String key) {
        return Js.list(world, key, Profile::read).stream().map(p -> p.name).toList();
    }

    private URI address() {
        return URI.create("ws://127.0.0.1:" + relay + "/api/v1/relay");
    }

    /** A guest whose game is connected with the world of Max. */
    private final class Visit implements AutoCloseable {
        final CompletableFuture<Integer> end = new CompletableFuture<>();
        final ServerSocket world = new ServerSocket(0, 1, HERE);
        final Socket game;
        final Socket inWorld;

        Visit(TestPlayer guest) throws Exception {
            int before = max.all("world.guest").size();
            String ticket = Js.str(guest.ok(JOIN), "ticket", "");
            SocialServerTest.await(() -> max.all("world.guest").size() > before, "the host is told");
            JsonObject told = max.all("world.guest").get(before);
            assertEquals(guest.profile.uuid, Js.str(Js.obj(told, "guest"), "uuid", ""));
            WorldTunnel.host(http, address(), Js.str(told, "ticket", ""), world.getLocalPort(), c -> { });
            game = new Socket(HERE, WorldTunnel.guest(http, address(), ticket, end::complete).port());
            game.getOutputStream().write(7);
            world.setSoTimeout(10_000);
            inWorld = world.accept();
            assertEquals(7, inWorld.getInputStream().read());
        }

        int end() throws Exception {
            return end.get(10, TimeUnit.SECONDS);
        }

        @Override
        public void close() throws IOException {
            game.close();
            inWorld.close();
            world.close();
        }
    }

    @Test
    void friendsSeeTheWorldAndPlayInIt() throws Exception {
        assertTrue(max.welcome.get("caps").toString().contains("\"worlds\""));
        TestPlayer stranger = login(STRANGER);
        max.ok(open(true, 2));
        assertEquals("{\"version\":\"1.21.4\",\"players\":1,\"max\":2,\"name\":\"Insel\",\"invited\":false}", seen(toby).toString());
        assertNull(seen(stranger));
        assertEquals("world.version", toby.code(JOIN.replace("1.21.4", "1.20.1")));
        assertEquals("world.unavailable", stranger.code(JOIN));
        assertEquals("world.unavailable", max.code(JOIN), "the own one");

        try (Visit v = new Visit(toby)) {
            assertEquals(List.of(TOBY.name), names(mine(), "guests"));
            assertEquals(2, Js.num(seen(sarah), "players", 0));
            try (Visit w = new Visit(sarah)) {
                assertEquals(List.of(TOBY.name, SARAH.name), names(mine(), "guests"));
                assertTrue(stranger.all("world").isEmpty());
                w.game.close();
                assertEquals(1000, w.end());
            }
            SocialServerTest.await(() -> names(mineNow(), "guests").equals(List.of(TOBY.name)), "Sarah left");
            max.ok("{'op':'world.close'}");
            assertEquals(Rules.TUNNEL_CLOSED, v.end());
        }
        assertNull(seen(toby));
        assertNull(mine());
        assertEquals("world.unavailable", toby.code(JOIN));
        assertEquals("world.none", max.code(about("world.invite", TOBY)));
    }

    private JsonObject mineNow() {
        try {
            return mine();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    void onlyInvitedFriendsSeeAWorldForInvitedOnes() throws Exception {
        TestPlayer stranger = login(STRANGER);
        max.ok(open(false, 1));
        assertNull(seen(toby));
        assertEquals("world.unavailable", toby.code(JOIN));
        assertEquals("world.friends_only", max.code(about("world.invite", STRANGER)));
        max.ok(about("world.invite", TOBY));
        assertTrue(Js.bool(Js.obj(toby.await("world.invited", o -> true), "world"), "invited", false));
        assertTrue(Js.bool(seen(toby), "invited", false));
        assertNull(seen(sarah));
        assertEquals(List.of(TOBY.name), names(mine(), "invited"));
        assertTrue(stranger.all("world.invited").isEmpty());

        try (Visit v = new Visit(toby)) {
            max.ok(about("world.invite", SARAH));
            assertEquals("world.full", sarah.code(JOIN));
            max.ok(about("world.kick", TOBY));
            assertEquals(Rules.TUNNEL_REMOVED, v.end());
        }
        assertNull(seen(toby));
        assertEquals("world.unavailable", toby.code(JOIN));
        max.ok(open(true, 1));
        assertEquals("world.unavailable", toby.code(JOIN), "sent away, also if all others may come");
        assertEquals("ok", sarah.code(JOIN));
        max.ok(about("world.invite", TOBY));
        assertEquals("world.full", toby.code(JOIN), "invited again");
    }

    /** Whatever makes the two strangers ends the visit within a second or two. */
    @Test
    void nobodyStaysWhoMayNotBeThereAnyMore() throws Exception {
        max.ok(open(true, 4));
        try (Visit a = new Visit(toby); Visit b = new Visit(sarah)) {
            max.ok("{'op':'friend.remove','uuid':'" + TOBY.uuid + "'}");
            assertEquals(Rules.TUNNEL_REMOVED, a.end());
            sarah.ok("{'op':'block','uuid':'" + MAX.uuid + "'}");
            assertEquals(Rules.TUNNEL_REMOVED, b.end());
        }
        SocialServerTest.await(() -> names(mineNow(), "guests").isEmpty(), "nobody is left");
        for (TestPlayer t : List.of(toby, sarah)) {
            assertNull(seen(t));
            assertEquals("world.unavailable", t.code(JOIN));
        }
        sarah.ok("{'op':'unblock','uuid':'" + MAX.uuid + "'}");
        TestPlayer.befriend(max, toby);
        SocialServerTest.await(() -> {
            try {
                return seen(toby) != null;
            } catch (IOException e) {
                return false;
            }
        }, "a friend again");
    }

    @Test
    void whoIsNotSeenHasNoWorld() throws Exception {
        max.ok(open(true, 4));
        String hidden = toby.call(TestPlayer.json(JOIN.replace(MAX.uuid, "9".repeat(32)))).toString().replaceAll("\"rid\":\\d+", "");
        String exception = "{'op':'privacy.exception','uuid':'" + TOBY.uuid + "','key':'server','allow':";
        for (String[] way : new String[][]{
                {"{'op':'settings.set','presenceMode':'invisible'}", "{'op':'settings.set','presenceMode':'online'}"},
                {"{'op':'privacy.set','key':'online','level':'nobody'}", "{'op':'privacy.set','key':'online','level':'friends'}"},
                {"{'op':'privacy.set','key':'server','level':'nobody'}", "{'op':'privacy.set','key':'server','level':'friends'}"},
                {exception + "false}", exception + "null}"}}) {
            assertEquals(4, Js.num(seen(toby), "max", 0), way[0]);
            max.ok(way[0]);
            assertNull(seen(toby), way[0]);
            assertEquals(hidden, toby.call(TestPlayer.json(JOIN)).toString().replaceAll("\"rid\":\\d+", ""), way[0]);
            if (!way[0].contains("server")) {
                assertEquals("world.hidden", max.code(about("world.invite", TOBY)), "an invitation would tell it");
                assertTrue(toby.all("world.invited").isEmpty());
                assertTrue(names(mine(), "invited").isEmpty());
            }
            max.ok(way[1]);
        }
        max.ok("{'op':'privacy.set','key':'server','level':'nobody'}");
        max.ok(about("world.invite", TOBY));
        assertTrue(Js.bool(seen(toby), "invited", false), "an invitation counts more than who sees the server");
        assertNull(seen(sarah));
    }

    /** An invitation that fails says the same whether the friend is offline, hides it or wants none. */
    @Test
    void anInvitationDoesNotTellWhyItFails() throws Exception {
        max.ok(open(false, 4));
        String invite = about("world.invite", TOBY);
        for (String[] way : new String[][]{
                {"{'op':'settings.set','presenceMode':'invisible'}", "{'op':'settings.set','presenceMode':'online'}"},
                {"{'op':'privacy.set','key':'online','level':'nobody'}", "{'op':'privacy.set','key':'online','level':'friends'}"},
                {"{'op':'privacy.set','key':'party','level':'nobody'}", "{'op':'privacy.set','key':'party','level':'friends'}"}}) {
            toby.ok(way[0]);
            assertEquals("world.cannot_invite", max.code(invite), way[0]);
            toby.ok(way[1]);
        }
        toby.close();
        SocialServerTest.await(() -> server.onlineUsers() == 2, "Toby leaves");
        assertEquals("world.cannot_invite", max.code(invite), "offline");
        open.add(TestPlayer.login(server.port(), TOBY, "game", List.of("account", "privacy")));
        assertEquals("world.cannot_invite", max.code(invite), "an older Lumora knows no worlds");
    }

    /** A lost connection of the host is no reason to throw everybody out, but nobody sees the world meanwhile. */
    @Test
    void theWorldOutlivesALostConnectionForAWhile() throws Exception {
        max.ok(open(true, 4));
        String id = Js.str(mine(), "id", "");
        try (Visit v = new Visit(toby)) {
            max.close();
            SocialServerTest.await(() -> server.onlineUsers() == 2, "Max is away");
            assertNull(seen(sarah));
            assertEquals("world.unavailable", sarah.code(JOIN));
            v.game.getOutputStream().write(8);
            assertEquals(8, v.inWorld.getInputStream().read(), "the game goes on");

            max = login(MAX);
            max.ok(open(true, 4).replace("'max'", "'id':'" + id + "','max'"));
            assertEquals(List.of(TOBY.name), names(mine(), "guests"));
            assertEquals(2, Js.num(seen(sarah), "players", 0));
            TestPlayer again = login(SARAH);
            assertEquals(2, Js.num(seen(again), "players", 0), "told with the login");

            WorldService.lostMs = 500;
            max.close();
            assertEquals(Rules.TUNNEL_CLOSED, v.end());
        }
    }

    /** Two games of the same player: only the newer world is shared. */
    @Test
    void onePlayerSharesOneWorld() throws Exception {
        max.ok(open(true, 4));
        TestPlayer second = login(MAX);
        second.ok(open(true, 3));
        assertNull(mine(), "the first game is told");
        assertEquals(3, Js.num(seen(toby), "max", 0));
        max.ok("{'op':'world.close'}");
        assertEquals(3, Js.num(seen(toby), "max", 0), "it is not the world of the first game any more");
    }

    @Test
    void theLimitsCountAtOnce() throws Exception {
        TestLimits.set(server.hub(), "worlds.guests.max", 1);
        max.ok(open(true, 50));
        assertEquals(1, Js.num(seen(toby), "max", 0));
        TestLimits.set(server.hub(), "worlds.tunnels.max", 0);
        assertEquals("world.busy", toby.code(JOIN));
        TestLimits.set(server.hub(), "worlds.tunnels.max", 5);
        TestLimits.set(server.hub(), "worlds.data.day.max", 1);
        try (Visit v = new Visit(toby)) {
            CompletableFuture<Void> reads = CompletableFuture.runAsync(() -> {
                try {
                    v.inWorld.getInputStream().transferTo(java.io.OutputStream.nullOutputStream());
                } catch (IOException e) {
                    // the tunnel ended
                }
            });
            v.game.getOutputStream().write(new byte[1 << 20]);
            assertEquals(Rules.TUNNEL_DATA, v.end());
            reads.get(10, TimeUnit.SECONDS);
        }
        assertEquals("world.data", sarah.code(JOIN), "the host has used it up, too");
    }

    @Test
    void punishmentsCount() throws Exception {
        max.ok(open(true, 4));
        SocialApi api = server.hub();
        api.sanction(MOD.uuid, MAX.uuid, "mute", "x", 0);
        SocialServerTest.await(() -> toby.all("world").stream().anyMatch(o -> Js.str(Js.obj(o, "world"), "name", "?").isEmpty()),
                "a muted player shows no name");
        assertEquals("account.muted", max.code(about("world.invite", TOBY)));
        try (Visit v = new Visit(toby)) {
            api.sanction(MOD.uuid, TOBY.uuid, "ban", "x", 0);
            assertEquals(Rules.TUNNEL_REMOVED, v.end());
        }
        try (Visit v = new Visit(sarah)) {
            api.sanction(MOD.uuid, MAX.uuid, "ban", "x", 0);
            assertEquals(Rules.TUNNEL_REMOVED, v.end());
        }
        assertNull(seen(sarah));
    }

    @Test
    void nonsenseIsRefused() throws Exception {
        assertEquals("world.none", max.code(about("world.kick", TOBY)));
        assertEquals("world.invalid", max.code(open(true, 0)));
        assertEquals("world.invalid", max.code(open(true, 1).replace("1.21.4", "")));
    }

    /** As long as the server is not set up for it, clients do not offer it. */
    @Test
    void withoutThePortThereAreNoWorlds() throws Exception {
        stop();
        open.clear();
        server = Main.start(new InetSocketAddress(HERE, 0), new FileStore(data), null, true, true);
        max = login(MAX);
        assertFalse(max.welcome.get("caps").toString().contains("\"worlds\""));
        assertEquals("world.off", max.code(open(true, 1)));
        assertEquals("world.unavailable", max.code(about("world.join", TOBY)));
    }
}
