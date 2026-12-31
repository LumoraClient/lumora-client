package dev.lumora.social.server;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Timeout(120)
class WsServerTest {
    private static final int HANDSHAKE = WsServer.handshakeMs;
    private static final int CLOSE = WsServer.closeMs;
    private static final int PING = WsServer.pingMs;
    private static final int SILENT = WsServer.silentMs;
    /** Long enough that a test which waits for it fails. */
    private static final int NEVER = 600_000;

    private final AtomicInteger ends = new AtomicInteger();
    private final List<Socket> clients = new ArrayList<>();
    private volatile WsServer.Conn conn;
    private WsServer server;

    private void start(boolean behindProxy) throws IOException {
        server = new WsServer(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), null, c -> {
            conn = c;
            return new WsServer.Session() {
                @Override
                public void onText(String text) {
                }

                @Override
                public void onClose() {
                    ends.incrementAndGet();
                }
            };
        }, behindProxy);
    }

    @AfterEach
    void stop() throws IOException {
        WsServer.handshakeMs = HANDSHAKE;
        WsServer.closeMs = CLOSE;
        WsServer.pingMs = PING;
        WsServer.silentMs = SILENT;
        for (Socket s : clients) {
            s.close();
        }
        if (server != null) {
            server.close();
        }
    }

    /** A client that reads nothing by itself and has little room for what it is sent. */
    private Socket connect() throws IOException {
        Socket s = new Socket();
        clients.add(s);
        s.setReceiveBufferSize(4096); // before connecting, or it does not count
        s.setSoTimeout(10_000);
        s.connect(new InetSocketAddress(InetAddress.getLoopbackAddress(), server.port()), 10_000);
        return s;
    }

    private Socket open() throws IOException {
        Socket s = connect();
        s.getOutputStream().write(("GET / HTTP/1.1\r\nHost: localhost\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n"
                + "Sec-WebSocket-Version: 13\r\nSec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\nX-Real-IP: 203.0.113.5\r\n\r\n")
                .getBytes(StandardCharsets.US_ASCII));
        SocialServerTest.await(() -> conn != null, "the connection");
        return s;
    }

    /** Sends until nothing more fits anywhere: not into the buffers of the system, not into the queue. */
    private void fill() {
        byte[] frame = WsServer.frame(0x1, new byte[60_000]); // the queue then holds more than any system takes
        SocialServerTest.await(() -> {
            for (int i = 0; i < 500 && !conn.isClosed(); i++) {
                conn.queue(frame);
            }
            return conn.isClosed();
        }, "too slow");
    }

    private void awaitFree() {
        SocialServerTest.await(() -> server.connections() == 0 && server.counted() == 0, "the connection to be gone");
        assertTrue(conn.hasEnded(), "the writer");
        assertEquals(0, conn.queued(), "frames nobody will get");
        assertEquals(1, ends.get());
    }

    @Test
    void whoNeverReadsLosesTheSocketAfterAWhile() throws Exception {
        WsServer.closeMs = 200;
        for (boolean behindProxy : new boolean[]{false, true}) {
            start(behindProxy);
            Socket s = open();
            assertEquals(1, server.counted());
            fill();
            awaitFree();
            assertFalse(s.isClosed(), "the client did nothing for it");
            server.close();
            conn = null;
            ends.set(0);
        }
    }

    /** Large answers somebody asks for and never fetches. */
    @Test
    void whatWaitsForAClientHasALimitInBytes() throws Exception {
        WsServer.closeMs = NEVER;
        start(false);
        open();
        byte[] frame = WsServer.frame(0x1, new byte[300_000]);
        SocialServerTest.await(() -> {
            for (int i = 0; i < 100 && !conn.isClosed(); i++) {
                conn.queue(frame);
            }
            return conn.isClosed();
        }, "too much");
        assertTrue((long) (conn.queued() - 2) * frame.length <= WsServer.MAX_WAITING, conn.queued() + " frames");
    }

    @Test
    void aConnectionCountsUntilItsSocketIsClosed() throws Exception {
        WsServer.closeMs = NEVER;
        for (boolean behindProxy : new boolean[]{false, true}) {
            start(behindProxy);
            Socket s = open();
            fill();
            SocialServerTest.await(() -> ends.get() == 1, "the end of the session"); // does not wait for the writer
            assertFalse(conn.hasEnded(), "there is still something to write");
            assertEquals(1, server.connections());
            assertEquals(1, server.counted(), "or one address could open any number of them");
            s.close();
            awaitFree();
            server.close();
            conn = null;
            ends.set(0);
        }
    }

    @Test
    void halfAFrameDoesNotKeepAConnection() throws Exception {
        WsServer.pingMs = 50;
        WsServer.silentMs = 1000;
        start(false);
        Socket s = open();
        s.getOutputStream().write(new byte[]{(byte) 0x81, (byte) (0x80 | 100), 1, 2, 3, 4, 'h', 'a'}); // 2 of 100 bytes
        awaitFree();
        assertFalse(s.isClosed(), "the client did nothing for it");
    }

    @Test
    void theHandshakeHasToEndInTime() throws Exception {
        WsServer.handshakeMs = 1000;
        start(false);
        Socket silent = connect();
        silent.getOutputStream().write("GET / HTTP/1.1\r\n".getBytes(StandardCharsets.US_ASCII));
        awaitEnd(silent);
        Socket slow = connect(); // a byte now and then, so it is never silent for long
        slow.getOutputStream().write("GET / HTTP/1.1\r\nX: ".getBytes(StandardCharsets.US_ASCII));
        SocialServerTest.await(() -> {
            try {
                slow.getOutputStream().write('x');
                return false;
            } catch (IOException e) {
                return true;
            }
        }, "the end of the slow handshake");
        SocialServerTest.await(() -> server.counted() == 0, "nobody to count");
        assertNull(conn, "never a connection");
    }

    /** The server ends it, cleanly or not; a timeout of the client is no end. */
    private static void awaitEnd(Socket s) throws IOException {
        InputStream in = s.getInputStream();
        try {
            assertEquals(-1, in.read());
        } catch (java.net.SocketTimeoutException e) {
            throw new AssertionError("still open", e);
        } catch (IOException e) {
            // reset
        }
    }

    /** A provider gives everybody at least 2^64 addresses. */
    @Test
    void anIpv6NetworkCountsAsOneAddress() {
        assertEquals(place("2001:db8:1:2::1"), place("2001:db8:1:2:ffff:ffff:ffff:ffff"));
        assertNotEquals(place("2001:db8:1:2::1"), place("2001:db8:1:3::1"));
        assertNotEquals(place("203.0.113.5"), place("203.0.113.6"));
        assertEquals(place("203.0.113.5"), place("::ffff:203.0.113.5"), "the same address in the other notation");
    }

    private static InetAddress place(String address) {
        return WsServer.place(WsServer.realAddress(address));
    }

    @Test
    void realAddressFromTheProxyIsAnIpLiteralOnly() {
        assertEquals("203.0.113.5", WsServer.realAddress(" 203.0.113.5 ").getHostAddress());
        assertEquals("2001:db8:0:0:0:0:0:1", WsServer.realAddress("2001:db8::1").getHostAddress());
        assertNull(WsServer.realAddress(null), "missing header");
        assertNull(WsServer.realAddress("evil.example.com"), "names are not resolved");
        assertNull(WsServer.realAddress("1.2.3.4, 5.6.7.8"), "no lists");
        assertNull(WsServer.realAddress(""), "empty");
    }
}
