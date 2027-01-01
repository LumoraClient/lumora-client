package dev.lumora.social.server;

import dev.lumora.social.Rules;
import dev.lumora.social.SocialClient;
import dev.lumora.social.WorldListener;
import dev.lumora.social.WorldTunnel;
import dev.lumora.social.model.FriendWorld;
import dev.lumora.social.model.Presence;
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
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

import static dev.lumora.social.server.SocialServerTest.await;
import static dev.lumora.social.server.SocialServerTest.get;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** Shared worlds as the game sees them, through its client. Max is the host, Toby a friend. */
@Timeout(60)
class WorldClientTest {
    private static final Profile MAX = SocialServerTest.MAX;
    private static final Profile TOBY = SocialServerTest.TOBY;

    @TempDir
    Path data;
    /** Its server and clients; not inherited, or all its tests would run here again. */
    private final SocialServerTest with = new SocialServerTest();
    private int relay;
    private SocialClient max;
    private SocialClient toby;

    @BeforeAll
    static void quiet() {
        SocialServerTest.quiet();
    }

    @BeforeEach
    void start() throws IOException {
        with.data = data;
        with.startServer();
    }

    @AfterEach
    void stop() {
        with.stop();
    }

    private void friends() throws Exception {
        relay = with.server.worlds(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0));
        TestLimits.raise(with.server.hub());
        max = with.connect(MAX, "game");
        toby = with.connect(TOBY, "game");
        get(max.addFriend("Toby"));
        await(() -> toby.incomingRequests() == 1, "request");
        get(toby.acceptFriend(MAX.uuid));
        await(() -> max.friends().size() == 1 && toby.friends().size() == 1, "friendship");
    }

    private static WorldListener listener(List<String> said, CompletableFuture<String> ticket) {
        return new WorldListener() {
            @Override
            public void guest(Profile guest, String t) {
                said.add("guest " + guest.name);
                ticket.complete(t);
            }

            @Override
            public void invited(String uuid, FriendWorld world) {
                said.add("invited " + uuid);
            }
        };
    }

    @Test
    void shareInviteJoinAndClose() throws Exception {
        friends();
        List<String> said = new CopyOnWriteArrayList<>();
        CompletableFuture<String> hostTicket = new CompletableFuture<>();
        max.setWorldListener(listener(said, hostTicket));
        toby.setWorldListener(listener(said, new CompletableFuture<>()));

        get(max.openWorld("1.21.4", "Insel", false, 3));
        await(() -> max.sharedWorld() != null, "shared");
        assertEquals(3, max.sharedWorld().max());
        assertNull(toby.world(MAX.uuid), "only invited friends");
        get(max.inviteToWorld(TOBY.uuid));
        await(() -> toby.world(MAX.uuid) != null && said.contains("invited " + MAX.uuid), "invitation");
        assertEquals(new FriendWorld("1.21.4", 1, 3, "Insel", true), toby.world(MAX.uuid));
        assertEquals("world.version", code(assertThrows(SocialClient.SocialException.class, () -> get(toby.joinWorld(MAX.uuid, "1.8.9")))));

        System.setProperty("lumora.social.worlds", "ws://127.0.0.1:" + relay + "/");
        CompletableFuture<Integer> ended = new CompletableFuture<>();
        try (ServerSocket world = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
                WorldTunnel guest = toby.guestTunnel(get(toby.joinWorld(MAX.uuid, "1.21.4")), ended::complete);
                WorldTunnel host = max.hostTunnel(get(hostTicket), world.getLocalPort(), c -> { });
                Socket game = new Socket(InetAddress.getLoopbackAddress(), guest.port())) {
            assertFalse(host.ended());
            game.getOutputStream().write(new byte[]{1, 2, 3});
            try (Socket in = world.accept()) {
                assertArrayEquals(new byte[]{1, 2, 3}, in.getInputStream().readNBytes(3));
                in.getOutputStream().write(new byte[]{4, 5});
                assertArrayEquals(new byte[]{4, 5}, game.getInputStream().readNBytes(2));
                await(() -> max.sharedWorld().guests().size() == 1, "guest in the list");
                max.closeWorld();
                assertNull(max.sharedWorld());
                assertEquals(Rules.TUNNEL_CLOSED, ended.get(10, TimeUnit.SECONDS));
                await(() -> toby.world(MAX.uuid) == null, "the world is gone for friends");
            }
        } finally {
            System.clearProperty("lumora.social.worlds");
        }
    }

    @Test
    void theWorldIsSharedAgainAfterARestartOfTheServer() throws Exception {
        friends();
        get(max.openWorld("1.21.4", "", true, 2));
        await(() -> toby.world(MAX.uuid) != null, "the world");
        String id = max.sharedWorld().id();
        int port = with.server.port();
        with.server.close();
        await(() -> max.status() != SocialClient.Status.ONLINE && toby.status() != SocialClient.Status.ONLINE, "offline");
        for (int i = 0; ; i++) {
            try {
                with.server = Main.start(new InetSocketAddress(InetAddress.getLoopbackAddress(), port), data, null, true);
                break;
            } catch (IOException e) { // the port is not free yet
                if (i == 50) {
                    throw e;
                }
                Thread.sleep(100);
            }
        }
        with.server.worlds(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0));
        long until = System.currentTimeMillis() + 40_000;
        while (toby.world(MAX.uuid) == null && System.currentTimeMillis() < until) {
            Thread.sleep(50);
        }
        assertEquals(2, toby.world(MAX.uuid).max());
        await(() -> !max.sharedWorld().id().equals(id), "the host knows the new ID"); // told on another connection
    }

    @Test
    void aServerWithoutWorldsRefuses() throws Exception {
        max = with.connect(MAX, "game");
        assertEquals("world.off", code(assertThrows(SocialClient.SocialException.class, () -> get(max.openWorld("1.21.4", "", true, 2)))));
        max.setPresence(new Presence(Presence.State.SINGLEPLAYER, "", "1.21.4"));
        assertNull(max.sharedWorld());
    }

    private static String code(SocialClient.SocialException e) {
        return e.text.code;
    }
}
