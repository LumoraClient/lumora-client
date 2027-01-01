package dev.lumora.social.server;

import dev.lumora.social.Rules;
import dev.lumora.social.WorldTunnel;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Random;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Two games that only see a connection on their own computer, and everything between them as in real life. */
@Timeout(60)
class RelayTest {
    private static final InetAddress HERE = InetAddress.getLoopbackAddress();
    private final HttpClient http = HttpClient.newHttpClient();
    private RelayServer relay;
    /** The world of the host. */
    private ServerSocket world;
    private final AtomicInteger over = new AtomicInteger();
    private final CompletableFuture<Integer> hostEnd = new CompletableFuture<>();
    private final CompletableFuture<Integer> guestEnd = new CompletableFuture<>();

    @BeforeEach
    void start() throws IOException {
        relay = new RelayServer(new InetSocketAddress(HERE, 0));
        world = new ServerSocket(0, 5, HERE);
        world.setSoTimeout(10_000);
    }

    @AfterEach
    void stop() throws IOException {
        RelayServer.ticketMs = 30_000;
        relay.close();
        world.close();
    }

    private URI address() {
        return URI.create("ws://127.0.0.1:" + relay.port() + "/api/v1/relay");
    }

    private RelayServer.Opened open() {
        return relay.open(t -> over.incrementAndGet());
    }

    private WorldTunnel guest(RelayServer.Opened o) throws IOException {
        return WorldTunnel.guest(http, address(), o.guestTicket(), guestEnd::complete);
    }

    private WorldTunnel host(RelayServer.Opened o) {
        return WorldTunnel.host(http, address(), o.hostTicket(), world.getLocalPort(), hostEnd::complete);
    }

    private static int code(CompletableFuture<Integer> end) throws Exception {
        return end.get(10, TimeUnit.SECONDS);
    }

    private static byte[] noise(int n, long seed) {
        byte[] b = new byte[n];
        new Random(seed).nextBytes(b);
        return b;
    }

    private static CompletableFuture<Void> write(Socket s, byte[] data) {
        return CompletableFuture.runAsync(() -> {
            try {
                s.getOutputStream().write(data);
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
        }, r -> new Thread(r).start());
    }

    @Test
    void everythingArrivesInBothDirectionsAtOnce() throws Exception {
        RelayServer.Opened o = open();
        host(o);
        WorldTunnel guest = guest(o);
        byte[] up = noise(8_000_001, 1);
        byte[] down = noise(20_000_003, 2);
        try (Socket game = new Socket(HERE, guest.port())) {
            CompletableFuture<Void> a = write(game, up);
            try (Socket inWorld = world.accept()) {
                CompletableFuture<Void> b = write(inWorld, down);
                CompletableFuture<byte[]> got = CompletableFuture.supplyAsync(() -> {
                    try {
                        return game.getInputStream().readNBytes(down.length);
                    } catch (IOException e) {
                        throw new IllegalStateException(e);
                    }
                }, r -> new Thread(r).start());
                assertArrayEquals(up, inWorld.getInputStream().readNBytes(up.length));
                assertArrayEquals(down, got.get(40, TimeUnit.SECONDS));
                CompletableFuture.allOf(a, b).get();
                SocialServerTest.await(() -> counted(o) == up.length + down.length, "the count");

                // the last words of the host reach the guest although the connection ends right after them
                inWorld.getOutputStream().write("You were kicked".getBytes(StandardCharsets.UTF_8));
            }
            assertEquals("You were kicked", new String(game.getInputStream().readAllBytes(), StandardCharsets.UTF_8));
        }
        assertEquals(1000, code(guestEnd));
        assertEquals(1000, code(hostEnd));
        SocialServerTest.await(() -> over.get() == 1 && relay.tunnels() == 0 && relay.connections() == 0, "the end");
    }

    private final AtomicLong sum = new AtomicLong();

    private long counted(RelayServer.Opened o) {
        return sum.addAndGet(o.tunnel().takeBytes());
    }

    /** Nothing is queued without an end for a guest who does not read, and nothing is lost when they read again. */
    @Test
    void whoReadsSlowlySlowsDownTheSender() throws Exception {
        RelayServer.Opened o = open();
        host(o);
        WorldTunnel guest = guest(o);
        try (Socket game = new Socket()) {
            game.setReceiveBufferSize(64 * 1024);
            game.connect(new InetSocketAddress(HERE, guest.port()));
            game.getOutputStream().write(1);
            try (Socket inWorld = world.accept()) {
                AtomicLong sent = new AtomicLong();
                int total = 64 << 20;
                Thread sender = Thread.ofPlatform().daemon().start(() -> {
                    try {
                        OutputStream out = inWorld.getOutputStream();
                        byte[] b = new byte[1 << 16];
                        for (int i = 0; i < total / b.length; i++) {
                            Arrays.fill(b, (byte) i);
                            out.write(b);
                            sent.addAndGet(b.length);
                        }
                    } catch (IOException e) {
                        // the numbers below show it
                    }
                });
                long before = -1;
                while (sent.get() != before) { // until nothing moves any more
                    before = sent.get();
                    Thread.sleep(700);
                }
                assertTrue(before < 24 << 20, "taken from the sender although nobody reads: " + before);
                InputStream in = game.getInputStream();
                byte[] b = new byte[1 << 16];
                for (int i = 0; i < total / b.length; i++) {
                    assertEquals(b.length, in.readNBytes(b, 0, b.length));
                    assertEquals((byte) i, b[0]);
                    assertEquals((byte) i, b[b.length - 1]);
                }
                sender.join(5000);
                assertEquals(total, sent.get());
            }
        }
    }

    @Test
    void noGuestIsFasterThanAllowed() throws Exception {
        relay.speed(500_000);
        RelayServer.Opened o = open();
        host(o);
        WorldTunnel guest = guest(o);
        try (Socket game = new Socket(HERE, guest.port())) {
            long start = System.nanoTime();
            write(game, new byte[1_500_000]);
            try (Socket inWorld = world.accept()) {
                assertEquals(1_500_000, inWorld.getInputStream().readNBytes(1_500_000).length);
            }
            double seconds = (System.nanoTime() - start) / 1e9;
            assertTrue(seconds > 1.8 && seconds < 5, "one second is free, two are not: " + seconds);
        }
    }

    /** The answer to a request by hand. */
    private String ask(String path, String header) throws IOException {
        try (Socket s = new Socket(HERE, relay.port())) {
            s.setSoTimeout(5000);
            s.getOutputStream().write(("GET " + path + " HTTP/1.1\r\nHost: x\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n"
                    + "Sec-WebSocket-Version: 13\r\nSec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\n" + header + "\r\n").getBytes(StandardCharsets.US_ASCII));
            byte[] b = new byte[200];
            int n = s.getInputStream().read(b);
            return n < 0 ? "" : new String(b, 0, n, StandardCharsets.US_ASCII).split("\r\n")[0];
        }
    }

    @Test
    void aTicketIsGoodForOneConnectionAndOnlyForAWhile() throws Exception {
        assertEquals("HTTP/1.1 200 OK", ask("/health", ""));
        String no = "HTTP/1.1 403 Forbidden";
        RelayServer.Opened o = open();
        assertEquals(no, ask("/", ""));
        assertEquals(no, ask("/", "Authorization: Bearer x\r\n"));
        assertEquals(no, ask("/?ticket=" + o.guestTicket(), ""), "an address ends up in logs");
        assertEquals("HTTP/1.1 101 Switching Protocols", ask("/", "Authorization: Bearer " + o.guestTicket() + "\r\n"));
        assertEquals(no, ask("/", "Authorization: Bearer " + o.guestTicket() + "\r\n"), "used");

        RelayServer.ticketMs = 1500;
        RelayServer.Opened late = open();
        SocialServerTest.await(() -> relay.tunnels() <= 1 && over.get() >= 1, "nobody came");
        assertEquals(no, ask("/", "Authorization: Bearer " + late.hostTicket() + "\r\n"));
    }

    @Test
    void theSidesLearnWhyItEnds() throws Exception {
        RelayServer.ticketMs = 1500;
        guest(open());
        assertEquals(Rules.TUNNEL_NOBODY, code(guestEnd), "the host did not come");

        RelayServer.ticketMs = 30_000;
        for (int why : new int[]{Rules.TUNNEL_REMOVED, Rules.TUNNEL_CLOSED, Rules.TUNNEL_DATA}) {
            RelayServer.Opened o = open();
            CompletableFuture<Integer> end = new CompletableFuture<>();
            WorldTunnel guest = WorldTunnel.guest(http, address(), o.guestTicket(), end::complete);
            host(o);
            try (Socket game = new Socket(HERE, guest.port())) {
                game.getOutputStream().write(1);
                try (Socket inWorld = world.accept()) {
                    assertEquals(1, inWorld.getInputStream().read());
                    o.tunnel().end(why);
                    assertEquals(why, code(end));
                    game.setSoTimeout(5000);
                    assertEquals(-1, game.getInputStream().read(), "the game notices it");
                    inWorld.setSoTimeout(5000);
                    assertEquals(-1, inWorld.getInputStream().read(), "the world notices it");
                }
            }
        }
        RelayServer.Opened o = open();
        CompletableFuture<Integer> end = new CompletableFuture<>();
        WorldTunnel.guest(http, address(), o.guestTicket(), end::complete);
        relay.close();
        int code = code(end);
        assertTrue(code == 1001 || code == WorldTunnel.BROKEN, "the server stops: " + code);
    }

    /** What is no binary message of a client ends the tunnel, and the other side is not harmed. */
    @Test
    void brokenFramesEndTheTunnel() throws Exception {
        byte[][] frames = {{(byte) 0x81, (byte) 0x81, 0, 0, 0, 0, 65}, {(byte) 0x82, 1, 65}, {(byte) 0xC2, (byte) 0x81, 0, 0, 0, 0, 65},
                {(byte) 0x82, (byte) 0xFF, -1, -1, -1, -1, -1, -1, -1, -1, 0, 0, 0, 0}, {(byte) 0x89, (byte) 0xFE, 1, 0, 0, 0, 0, 0}};
        for (byte[] f : frames) {
            RelayServer.Opened o = open();
            CompletableFuture<Integer> end = new CompletableFuture<>();
            WorldTunnel.guest(http, address(), o.guestTicket(), end::complete);
            try (Socket s = new Socket(HERE, relay.port())) {
                s.setSoTimeout(5000);
                s.getOutputStream().write(("GET / HTTP/1.1\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Version: 13\r\n"
                        + "Sec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\nAuthorization: Bearer " + o.hostTicket() + "\r\n\r\n")
                        .getBytes(StandardCharsets.US_ASCII));
                s.getOutputStream().write(f);
                int code = code(end);
                assertTrue(code == 1002 || code == 1003, "code " + code + " for " + Arrays.toString(f));
            }
        }
        SocialServerTest.await(() -> relay.connections() == 0, "the connections");
    }

    @Test
    void severalGuestsDoNotGetInEachOthersWay() throws Exception {
        Thread echo = Thread.ofPlatform().daemon().start(() -> {
            while (!world.isClosed()) {
                try {
                    Socket s = world.accept();
                    Thread.ofPlatform().daemon().start(() -> {
                        try (s) {
                            s.getInputStream().transferTo(s.getOutputStream());
                        } catch (IOException e) {
                            // over
                        }
                    });
                } catch (IOException e) {
                    return;
                }
            }
        });
        CompletableFuture<?>[] all = new CompletableFuture<?>[8];
        for (int i = 0; i < all.length; i++) {
            byte[] data = noise(2_000_000 + i, i);
            RelayServer.Opened o = open();
            host(o);
            WorldTunnel guest = guest(o);
            all[i] = CompletableFuture.runAsync(() -> {
                try (Socket game = new Socket(HERE, guest.port())) {
                    CompletableFuture<Void> sent = CompletableFuture.runAsync(() -> {
                        try {
                            new ByteArrayInputStream(data).transferTo(game.getOutputStream());
                        } catch (IOException e) {
                            throw new IllegalStateException(e);
                        }
                    }, r -> new Thread(r).start());
                    assertArrayEquals(data, game.getInputStream().readNBytes(data.length));
                    sent.join();
                } catch (IOException e) {
                    throw new IllegalStateException(e);
                }
            }, r -> new Thread(r).start());
        }
        CompletableFuture.allOf(all).get(40, TimeUnit.SECONDS);
        assertFalse(echo.isInterrupted());
    }
}
