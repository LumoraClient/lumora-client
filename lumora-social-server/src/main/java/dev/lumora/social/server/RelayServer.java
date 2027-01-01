package dev.lumora.social.server;

import dev.lumora.social.Rules;

import java.io.BufferedInputStream;
import java.io.Closeable;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;

/**
 * Connects a guest with the world of a friend: two WebSockets (RFC 6455, binary messages only) whose bytes go from one to the
 * other. They are the connection of Minecraft, which encrypts itself; nothing of it is looked at, kept or logged, and neither
 * side learns the address of the other. Who may join whom is up to {@link WorldService}, which opens a {@link Tunnel} here.
 *
 * <p>Each side comes with a ticket of 256 random bits in {@code Authorization} (never in the address, which a proxy may log),
 * good for one connection within {@link #ticketMs} and kept only as SHA-256.
 *
 * <p>Unlike {@link WsServer} nothing is queued: whoever reads from one side writes to the other one itself, so a side that
 * reads slowly slows down the one that sends. {@code GET /health} answers "ok".
 */
final class RelayServer implements Closeable {
    /** How long a ticket is good, and how long one side waits for the other. Lowered by tests, as all of these. */
    static int ticketMs = 30_000;
    static int handshakeMs = 10_000;
    static int pingMs = 30_000;
    static int silentMs = 90_000;
    /** What a side gets to read the reason before its socket goes. */
    static int goodbyeMs = 2_000;
    /** Connections of every kind, also those that have shown no ticket yet. */
    private static final int MAX_OPEN = 4096;
    private static final int CHUNK = 16 * 1024;
    /** See {@link WsServer}: there virtual threads can hang on a full socket. */
    private static final boolean WINDOWS = System.getProperty("os.name", "").startsWith("Windows");

    private record Ticket(Tunnel tunnel, boolean host, long until) {
    }

    private final ServerSocket server;
    private final Map<String, Ticket> tickets = new ConcurrentHashMap<>();
    private final Set<Tunnel> tunnels = ConcurrentHashMap.newKeySet();
    private final AtomicInteger open = new AtomicInteger();
    /** Nothing that can block may run here. */
    private final ScheduledThreadPoolExecutor timer = new ScheduledThreadPoolExecutor(1, r -> {
        Thread t = new Thread(r, "relay-timer");
        t.setDaemon(true);
        return t;
    });
    /** Bytes a second of one tunnel, both directions together. */
    private volatile long speed = Long.MAX_VALUE;
    private volatile boolean closed;

    RelayServer(InetSocketAddress bind) throws IOException {
        server = new ServerSocket();
        server.setReuseAddress(true);
        server.bind(bind, 128);
        timer.setRemoveOnCancelPolicy(true);
        Thread accept = new Thread(this::acceptLoop, "relay-accept");
        accept.setDaemon(true);
        accept.start();
        timer.scheduleAtFixedRate(this::look, 1, 1, TimeUnit.SECONDS);
        timer.scheduleAtFixedRate(() -> tunnels.forEach(Tunnel::ping), pingMs, pingMs, TimeUnit.MILLISECONDS);
    }

    int port() {
        return server.getLocalPort();
    }

    void speed(long bytesPerSecond) {
        speed = bytesPerSecond;
    }

    /** Tunnels that are open or wait for a side. */
    int tunnels() {
        return tunnels.size();
    }

    /** Connections of every kind. */
    int connections() {
        return open.get();
    }

    /** What the two sides need to come here. */
    record Opened(Tunnel tunnel, String hostTicket, String guestTicket) {
    }

    /** @param ended told once when the tunnel is over, on a thread of its own */
    Opened open(Consumer<Tunnel> ended) {
        Tunnel t = new Tunnel(ended);
        tunnels.add(t);
        Opened o = new Opened(t, ticket(t, true), ticket(t, false));
        if (closed) {
            t.end(1001);
        }
        return o;
    }

    private String ticket(Tunnel t, boolean host) {
        String secret = ReleaseService.random(32);
        tickets.put(RestApi.sha256(secret), new Ticket(t, host, System.currentTimeMillis() + ticketMs));
        return secret;
    }

    /** Ends what waits for too long or has gone silent. */
    private void look() {
        long now = System.currentTimeMillis();
        tickets.values().removeIf(t -> t.until < now || t.tunnel.ended.get());
        for (Tunnel t : tunnels) {
            if (t.both.getCount() > 0 ? now - t.since > ticketMs : now - Math.min(t.host.last, t.guest.last) > silentMs) {
                t.end(t.both.getCount() > 0 ? Rules.TUNNEL_NOBODY : 1001);
            }
        }
    }

    private void acceptLoop() {
        while (!closed) {
            try {
                Socket s = server.accept();
                if (open.incrementAndGet() > MAX_OPEN) {
                    open.decrementAndGet();
                    WsServer.closeQuietly(s);
                    continue;
                }
                (WINDOWS ? Thread.ofPlatform().daemon() : Thread.ofVirtual()).name("relay-conn").start(() -> {
                    try {
                        serve(s);
                    } catch (IOException e) {
                        // the connection ended
                    } finally {
                        WsServer.closeQuietly(s);
                        open.decrementAndGet();
                    }
                });
            } catch (IOException e) {
                // closed, or this one connection failed
            }
        }
    }

    private void serve(Socket s) throws IOException {
        var deadline = WsServer.abortLater(timer, s, handshakeMs);
        s.setSoTimeout(Math.max(silentMs, handshakeMs) + 30_000);
        s.setTcpNoDelay(true);
        InputStream in = new BufferedInputStream(s.getInputStream(), CHUNK);
        OutputStream out = s.getOutputStream();
        Ticket ticket;
        try {
            Map<String, String> headers = new HashMap<>();
            String request = WsServer.readHead(in, headers);
            if (request == null) {
                return;
            }
            if (request.startsWith("GET /health ")) {
                WsServer.respond(out, "200 OK", "ok");
                return;
            }
            String accept = request.startsWith("GET ") ? WsServer.accept(headers) : null;
            if (accept == null) {
                WsServer.respond(out, "426 Upgrade Required", "");
                return;
            }
            String auth = headers.getOrDefault("authorization", "");
            ticket = auth.startsWith("Bearer ") ? tickets.remove(RestApi.sha256(auth.substring(7).strip())) : null;
            if (ticket == null || ticket.until < System.currentTimeMillis() || ticket.tunnel.ended.get()) {
                WsServer.respond(out, "403 Forbidden", "");
                return;
            }
            out.write(accept.getBytes(StandardCharsets.US_ASCII));
            out.flush();
        } finally {
            deadline.cancel(false);
        }
        Tunnel t = ticket.tunnel;
        Side me = ticket.host ? t.host : t.guest;
        int code = 1001;
        try {
            if (t.join(me, s, out)) {
                code = t.pump(in, me, ticket.host ? t.guest : t.host);
            }
        } finally {
            t.end(code);
            t.drain(me, in);
        }
    }

    @Override
    public void close() {
        closed = true;
        try {
            server.close();
        } catch (IOException ignored) {
            // closing
        }
        tunnels.forEach(t -> t.end(1001));
        timer.shutdown(); // the deadlines still count
    }

    /** One of the two connections. */
    private static final class Side {
        private final ReentrantLock writing = new ReentrantLock();
        private volatile Socket socket;
        private volatile OutputStream out;
        private volatile long last;
        /** The reason of the end is said, or cannot be said any more. */
        private boolean over;
    }

    /** One guest in one world. */
    final class Tunnel {
        private final Consumer<Tunnel> whenEnded;
        private final Side host = new Side();
        private final Side guest = new Side();
        private final CountDownLatch both = new CountDownLatch(2);
        private final AtomicBoolean ended = new AtomicBoolean();
        private final long since = System.currentTimeMillis();
        private final AtomicLong bytes = new AtomicLong();
        private volatile int code = 1000;
        // token bucket
        private double room = speed;
        private long refilled = System.nanoTime();

        private Tunnel(Consumer<Tunnel> whenEnded) {
            this.whenEnded = whenEnded;
        }

        /** The bytes since the last time. */
        long takeBytes() {
            return bytes.getAndSet(0);
        }

        /** Waits for the other side; false if it does not come. */
        private boolean join(Side me, Socket s, OutputStream out) {
            me.last = System.currentTimeMillis();
            me.out = out;
            me.socket = s;
            both.countDown();
            if (ended.get()) {
                goodbye(me); // end() may not have seen the socket
                return false;
            }
            try {
                both.await(); // end() lets go of it, and look() ends what waits too long
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
            return !ended.get();
        }

        /** Passes on what {@code from} says until it stops; gives the code for the other side. */
        private int pump(InputStream in, Side from, Side to) throws IOException {
            byte[] buffer = new byte[4 + CHUNK];
            byte[] mask = new byte[4];
            while (true) {
                int b0 = in.read();
                if (b0 < 0) {
                    return 1001;
                }
                int b1 = WsServer.readByte(in);
                if ((b0 & 0x70) != 0 || (b1 & 0x80) == 0) {
                    return 1002;
                }
                long len = b1 & 0x7F;
                if (len > 125) {
                    int more = len == 126 ? 2 : 8;
                    len = 0;
                    for (int i = 0; i < more; i++) {
                        len = (len << 8) | WsServer.readByte(in);
                    }
                }
                if (len < 0 || in.readNBytes(mask, 0, 4) != 4) {
                    return 1002;
                }
                from.last = System.currentTimeMillis();
                int opcode = b0 & 0x0F;
                if (opcode >= 0x8) {
                    if (len > 125 || in.readNBytes(buffer, 0, (int) len) != len) {
                        return 1002;
                    }
                    if (opcode == 0x8) {
                        return 1000;
                    }
                    if (opcode == 0x9 && from.writing.tryLock()) {
                        try {
                            byte[] pong = new byte[(int) len];
                            for (int i = 0; i < len; i++) {
                                pong[i] = (byte) (buffer[i] ^ mask[i & 3]);
                            }
                            from.out.write(WsServer.frame(0xA, pong));
                        } finally {
                            from.writing.unlock();
                        }
                    }
                    continue;
                }
                if (opcode == 0x1) {
                    return 1003;
                }
                // the bytes are a stream: where a message ends means nothing, so large ones go on in parts
                for (long done = 0; done < len; ) {
                    int n = (int) Math.min(CHUNK, len - done);
                    if (in.readNBytes(buffer, 4, n) != n) {
                        throw new EOFException();
                    }
                    for (int i = 0; i < n; i++) {
                        buffer[4 + i] ^= mask[(int) (done + i) & 3];
                    }
                    done += n;
                    throttle(n);
                    send(to, buffer, n);
                    bytes.addAndGet(n);
                    from.last = System.currentTimeMillis();
                    if (ended.get()) {
                        return code;
                    }
                }
            }
        }

        private void send(Side to, byte[] buffer, int n) throws IOException {
            int at = n <= 125 ? 2 : 0;
            buffer[at] = (byte) 0x82;
            if (n <= 125) {
                buffer[3] = (byte) n;
            } else {
                buffer[1] = 126;
                buffer[2] = (byte) (n >>> 8);
                buffer[3] = (byte) n;
            }
            to.writing.lock();
            try {
                if (!to.over) {
                    to.out.write(buffer, at, 4 - at + n);
                }
            } finally {
                to.writing.unlock();
            }
        }

        private void throttle(int n) throws IOException {
            long wait;
            synchronized (this) {
                long now = System.nanoTime();
                double perNano = speed / 1e9;
                room = Math.min(speed, room + (now - refilled) * perNano) - n;
                refilled = now;
                wait = room >= 0 ? 0 : (long) (-room / perNano);
            }
            if (wait > 0) {
                try {
                    Thread.sleep(wait / 1_000_000, (int) (wait % 1_000_000));
                } catch (InterruptedException e) {
                    throw new IOException(e);
                }
            }
        }

        private void ping() {
            for (Side s : new Side[]{host, guest}) {
                if (both.getCount() > 0 || ended.get()) {
                    return;
                }
                Thread.ofVirtual().name("relay-ping").start(() -> {
                    // if somebody is writing there is no need for one
                    if (s.writing.tryLock()) {
                        try {
                            if (!s.over) {
                                s.out.write(WsServer.frame(0x9, new byte[0]));
                            }
                        } catch (IOException e) {
                            // the reader notices it, too
                        } finally {
                            s.writing.unlock();
                        }
                    }
                });
            }
        }

        /** Ends the tunnel for both sides, which are told the code. Never blocks. */
        void end(int why) {
            if (!ended.compareAndSet(false, true)) {
                return;
            }
            code = why;
            tunnels.remove(this);
            both.countDown();
            both.countDown();
            goodbye(host);
            goodbye(guest);
            Thread.ofVirtual().name("relay-ended").start(() -> whenEnded.accept(this));
        }

        private void goodbye(Side s) {
            Socket socket = s.socket;
            if (socket == null) {
                return;
            }
            WsServer.abortLater(timer, socket, goodbyeMs);
            Thread.ofVirtual().name("relay-goodbye").start(() -> {
                s.writing.lock(); // what is being written comes first; the deadline ends that, too
                try {
                    if (!s.over) {
                        s.over = true;
                        s.out.write(WsServer.frame(0x8, new byte[]{(byte) (code >>> 8), (byte) code}));
                        socket.shutdownOutput();
                    }
                } catch (IOException e) {
                    // gone already
                } finally {
                    s.writing.unlock();
                }
            });
        }

        /** Reads until the side is gone: a socket closed with something unread would lose the reason of the end. */
        private void drain(Side me, InputStream in) throws IOException {
            byte[] b = new byte[CHUNK];
            while (me.socket != null && in.read(b) >= 0) {
                // nobody is there for it
            }
        }
    }
}
