package dev.lumora.social.server;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Minimal WebSocket server (RFC 6455, text messages only) on plain or TLS sockets, one virtual thread per connection
 * plus one writer thread each. Limits: 8 KiB request header, 64 KiB per frame, 256 KiB per message
 * (more after {@link Conn#trust}), 1000 queued
 * outgoing frames or 4 MiB of them (a client that does not read is dropped), {@value #MAX_PER_IP} connections per address,
 * with IPv6 per network of 64 bits. Every
 * connection is pinged every 30 s and closed after 90 s without any complete frame. The handshake has 10 s, and what is
 * still to be written when a connection is closed has 5 s; then the socket goes, whatever the client does. A connection
 * counts for its address until its socket is closed. {@code GET /health} answers "ok" for reverse-proxy checks.
 */
final class WsServer implements Closeable {
    static final int MAX_PER_IP = 16;
    private static final int MAX_HEADER = 8192;
    private static final int MAX_FRAME = 64 * 1024;
    private static final int MAX_MESSAGE = 256 * 1024;
    /** Bytes that wait for one client. Whoever asks for much and reads nothing must not fill the memory of the server. */
    static final int MAX_WAITING = 4 << 20;
    /** A commit and a welcome of 256 KiB each, in Base64. */
    private static final int MAX_TRUSTED = 768 * 1024;
    // lowered by tests
    static int handshakeMs = 10_000;
    static int closeMs = 5_000;
    static int pingMs = 30_000;
    static int silentMs = 90_000;
    private static final String GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11";

    /** Callbacks of one connection; called on the connection's reader thread, one at a time. */
    interface Session {
        void onText(String text);

        void onClose();
    }

    interface Handler {
        Session open(Conn conn);
    }

    private final ServerSocket server;
    private final Handler handler;
    /** Behind a local reverse proxy (nginx): connections from loopback carry the client address in X-Real-IP. */
    private final boolean behindProxy;
    private final Set<Conn> conns = ConcurrentHashMap.newKeySet();
    private final Map<InetAddress, Integer> perIp = new ConcurrentHashMap<>();
    /** Pings and all deadlines. Nothing that can block may run here. */
    private final ScheduledThreadPoolExecutor timer = new ScheduledThreadPoolExecutor(1, r -> {
        Thread t = new Thread(r, "ws-timer");
        t.setDaemon(true);
        return t;
    });
    private volatile boolean closed;

    WsServer(InetSocketAddress bind, SSLContext tls, Handler handler) throws IOException {
        this(bind, tls, handler, false);
    }

    WsServer(InetSocketAddress bind, SSLContext tls, Handler handler, boolean behindProxy) throws IOException {
        this.handler = handler;
        this.behindProxy = behindProxy;
        this.server = tls == null ? new ServerSocket() : tls.getServerSocketFactory().createServerSocket();
        server.setReuseAddress(true);
        server.bind(bind, 128);
        timer.setRemoveOnCancelPolicy(true);
        Thread accept = new Thread(this::acceptLoop, "ws-accept");
        accept.setDaemon(true);
        accept.start();
        timer.scheduleAtFixedRate(this::pingAll, pingMs, pingMs, TimeUnit.MILLISECONDS);
    }

    /** Connections whose socket is still open, after the handshake. */
    int connections() {
        return conns.size();
    }

    /** Connections that count for an address. */
    int counted() {
        return perIp.values().stream().mapToInt(n -> n).sum();
    }

    /** Whom an address counts for: with IPv6 every customer of a provider has 2^64 of them or more. */
    static InetAddress place(InetAddress ip) {
        if (!(ip instanceof Inet6Address)) {
            return ip;
        }
        try {
            return InetAddress.getByAddress(Arrays.copyOf(Arrays.copyOf(ip.getAddress(), 8), 16));
        } catch (UnknownHostException e) {
            throw new IllegalStateException(e); // 16 bytes are always one
        }
    }

    /** False if the address has too many connections already. */
    private boolean count(InetAddress address) {
        InetAddress ip = place(address);
        if (perIp.merge(ip, 1, Integer::sum) <= MAX_PER_IP) {
            return true;
        }
        uncount(ip);
        return false;
    }

    private void uncount(InetAddress ip) {
        perIp.computeIfPresent(place(ip), (k, n) -> n > 1 ? n - 1 : null);
    }

    int port() {
        return server.getLocalPort();
    }

    private void acceptLoop() {
        while (!closed) {
            Socket s;
            try {
                s = server.accept();
            } catch (IOException e) {
                if (closed) {
                    return;
                }
                continue;
            }
            InetAddress ip = s.getInetAddress();
            if (behindProxy && ip.isLoopbackAddress()) {
                // through the local reverse proxy: counted per real address after the headers (X-Real-IP)
                Thread.ofVirtual().name("ws-conn").start(() -> serve(s, true));
                continue;
            }
            if (!count(ip)) {
                closeQuietly(s);
                continue;
            }
            Thread.ofVirtual().name("ws-conn").start(() -> {
                try {
                    serve(s, false);
                } finally {
                    uncount(ip);
                }
            });
        }
    }

    private void pingAll() {
        long now = System.currentTimeMillis();
        for (Conn c : conns) {
            if (now - c.lastFrame > silentMs) {
                c.close(1001, "timeout");
            } else {
                c.queue(frame(0x9, new byte[0]));
            }
        }
    }

    private void serve(Socket s, boolean proxied) {
        Conn conn = null;
        Session session = null;
        InetAddress counted = null;
        // for all of it together: the timeout below only counts the time without a single byte
        Future<?> deadline = abortLater(timer, s, handshakeMs);
        try {
            s.setSoTimeout(10_000);
            s.setTcpNoDelay(true);
            InputStream in = new BufferedInputStream(s.getInputStream());
            OutputStream out = s.getOutputStream();
            Map<String, String> headers = new HashMap<>();
            String requestLine = readHead(in, headers);
            if (requestLine == null) {
                return;
            }
            String[] parts = requestLine.split(" ");
            if (parts.length != 3 || !parts[0].equals("GET")) {
                respond(out, "405 Method Not Allowed", "");
                return;
            }
            String path = parts[1];
            if (path.equals("/health")) {
                // monitoring: no address needed, not counted
                respond(out, "200 OK", "ok");
                return;
            }
            InetAddress client = s.getInetAddress();
            if (proxied) {
                client = realAddress(headers.get("x-real-ip"));
                if (client == null) {
                    respond(out, "400 Bad Request", "");
                    return;
                }
                if (!count(client)) {
                    respond(out, "429 Too Many Requests", "");
                    return;
                }
                counted = client;
            }
            String accept = accept(headers);
            if (accept == null) {
                respond(out, "426 Upgrade Required", "Lumora Social: WebSocket expected");
                return;
            }
            out.write(accept.getBytes(StandardCharsets.US_ASCII));
            out.flush();
            s.setSoTimeout(120_000);
            deadline.cancel(false);
            conn = new Conn(s, out, timer);
            conns.add(conn);
            if (closed) { // close() may have been through already
                conn.close(1001, "server stopping");
                return;
            }
            session = handler.open(conn);
            readLoop(in, conn, session);
        } catch (IOException e) {
            // connection ended
        } finally {
            if (conn != null) {
                conn.close(1000, "");
            } else {
                closeQuietly(s);
            }
            deadline.cancel(false);
            try {
                if (session != null) {
                    session.onClose();
                }
            } finally {
                if (conn != null) {
                    conn.awaitEnd(); // or somebody who never reads could open more and more of them
                    conns.remove(conn);
                }
                if (counted != null) {
                    uncount(counted);
                }
            }
        }
    }

    private void readLoop(InputStream in, Conn conn, Session session) throws IOException {
        ByteArrayOutputStream message = new ByteArrayOutputStream();
        boolean inMessage = false;
        while (!conn.closed) {
            int b0;
            try {
                b0 = in.read();
            } catch (SocketTimeoutException e) {
                return;
            }
            if (b0 < 0) {
                return;
            }
            int b1 = readByte(in);
            boolean fin = (b0 & 0x80) != 0;
            int opcode = b0 & 0x0F;
            if ((b0 & 0x70) != 0 || (b1 & 0x80) == 0) {
                conn.close(1002, "protocol error"); // reserved bits / unmasked client frame
                return;
            }
            long len = b1 & 0x7F;
            if (len == 126) {
                len = (readByte(in) << 8) | readByte(in);
            } else if (len == 127) {
                len = 0;
                for (int i = 0; i < 8; i++) {
                    len = (len << 8) | readByte(in);
                }
            }
            if (len < 0 || len > (conn.trusted ? MAX_TRUSTED : MAX_FRAME)) { // 64 bits with the highest one set are negative here
                conn.close(1009, "frame too large");
                return;
            }
            byte[] mask = in.readNBytes(4);
            byte[] payload = in.readNBytes((int) len);
            if (mask.length != 4 || payload.length != len) {
                return;
            }
            for (int i = 0; i < payload.length; i++) {
                payload[i] ^= mask[i & 3];
            }
            conn.lastFrame = System.currentTimeMillis();
            switch (opcode) {
                case 0x1, 0x0 -> {
                    if (opcode == 0x1 && inMessage || opcode == 0x0 && !inMessage) {
                        conn.close(1002, "protocol error");
                        return;
                    }
                    inMessage = true;
                    if (message.size() + payload.length > (conn.trusted ? MAX_TRUSTED : MAX_MESSAGE)) {
                        conn.close(1009, "message too large");
                        return;
                    }
                    message.write(payload);
                    if (fin) {
                        String text;
                        try {
                            text = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                                    .decode(ByteBuffer.wrap(message.toByteArray())).toString();
                        } catch (CharacterCodingException e) {
                            conn.close(1007, "invalid utf-8");
                            return;
                        }
                        message.reset();
                        inMessage = false;
                        if (!conn.allow()) {
                            conn.close(1008, "rate limit");
                            return;
                        }
                        if (conn.closed) {
                            return; // the input of TLS sockets stays open for a moment
                        }
                        session.onText(text);
                    }
                }
                case 0x8 -> {
                    conn.close(1000, "");
                    return;
                }
                case 0x9 -> conn.queue(frame(0xA, payload.length <= 125 ? payload : new byte[0]));
                case 0xA -> {
                    // pong: lastFrame already updated
                }
                default -> {
                    conn.close(1003, "text only");
                    return;
                }
            }
        }
    }

    /** The answer that opens a WebSocket, or null if the request asks for none. */
    static String accept(Map<String, String> headers) {
        String key = headers.get("sec-websocket-key");
        if (!"websocket".equalsIgnoreCase(headers.getOrDefault("upgrade", ""))
                || !headers.getOrDefault("connection", "").toLowerCase(Locale.ROOT).contains("upgrade")
                || !"13".equals(headers.get("sec-websocket-version")) || key == null || key.length() > 64) {
            return null;
        }
        return "HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: "
                + Base64.getEncoder().encodeToString(sha1((key.strip() + GUID).getBytes(StandardCharsets.US_ASCII))) + "\r\n\r\n";
    }

    static int readByte(InputStream in) throws IOException {
        int b = in.read();
        if (b < 0) {
            throw new EOFException();
        }
        return b;
    }

    /** The client address the proxy reports (an IP literal only, no name lookup), or null. */
    static InetAddress realAddress(String header) {
        if (header == null) {
            return null;
        }
        String h = header.strip();
        if (h.isEmpty() || h.length() > 45 || !h.matches("[0-9A-Fa-f:.]+")) {
            return null;
        }
        try {
            return InetAddress.getByName(h); // a literal: parsed, no DNS
        } catch (IOException e) {
            return null;
        }
    }

    static String readHead(InputStream in, Map<String, String> headers) throws IOException {
        ByteArrayOutputStream line = new ByteArrayOutputStream();
        String requestLine = null;
        int total = 0;
        while (true) {
            int b = in.read();
            if (b < 0 || ++total > MAX_HEADER) {
                return null;
            }
            if (b == '\n') {
                String l = line.toString(StandardCharsets.ISO_8859_1).replace("\r", "");
                line.reset();
                if (l.isEmpty()) {
                    return requestLine;
                }
                if (requestLine == null) {
                    requestLine = l;
                } else {
                    int c = l.indexOf(':');
                    if (c > 0) {
                        headers.put(l.substring(0, c).strip().toLowerCase(Locale.ROOT), l.substring(c + 1).strip());
                    }
                }
            } else {
                line.write(b);
            }
        }
    }

    static void respond(OutputStream out, String status, String body) throws IOException {
        byte[] b = body.getBytes(StandardCharsets.UTF_8);
        out.write(("HTTP/1.1 " + status + "\r\nContent-Type: text/plain; charset=utf-8\r\nContent-Length: " + b.length
                + "\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
        out.write(b);
        out.flush();
    }

    /** A message for {@link Conn#queue}, the same array for as many connections as it is for. */
    static byte[] text(String text) {
        return frame(0x1, text.getBytes(StandardCharsets.UTF_8));
    }

    static byte[] frame(int opcode, byte[] payload) {
        int len = payload.length;
        int head = len <= 125 ? 2 : len <= 0xFFFF ? 4 : 10;
        byte[] f = new byte[head + len];
        f[0] = (byte) (0x80 | opcode);
        if (len <= 125) {
            f[1] = (byte) len;
        } else if (len <= 0xFFFF) {
            f[1] = 126;
            f[2] = (byte) (len >>> 8);
            f[3] = (byte) len;
        } else {
            f[1] = 127;
            for (int i = 0; i < 8; i++) {
                f[2 + i] = (byte) ((long) len >>> (56 - 8 * i));
            }
        }
        System.arraycopy(payload, 0, f, head, len);
        return f;
    }

    private static byte[] sha1(byte[] data) {
        try {
            return MessageDigest.getInstance("SHA-1").digest(data);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    static void closeQuietly(Socket s) {
        try {
            s.close();
        } catch (IOException ignored) {
            // already closed
        }
    }

    /** Closes the socket after a while unless this is cancelled. */
    static Future<?> abortLater(ScheduledThreadPoolExecutor timer, Socket s, int ms) {
        Runnable abort = () -> abort(s);
        try {
            return timer.schedule(abort, ms, TimeUnit.MILLISECONDS);
        } catch (RejectedExecutionException e) { // the server has stopped
            abort.run();
            return CompletableFuture.completedFuture(null);
        }
    }

    /** Closes the socket at once and forgets what is not sent yet; whoever reads or writes there gets an exception. */
    private static void abort(Socket s) {
        try {
            s.setSoLinger(true, 0);
        } catch (IOException ignored) {
            // already closed
        }
        if (s instanceof SSLSocket) {
            Thread.ofVirtual().name("ws-abort").start(() -> closeQuietly(s)); // says goodbye first, which can block
        } else {
            closeQuietly(s);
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
        for (Conn c : conns) {
            c.close(1001, "server stopping");
        }
        timer.shutdown(); // no more pings; the deadlines still count
    }

    /** One open WebSocket: thread-safe {@link #send}, own writer thread. */
    static final class Conn {
        private static final boolean WINDOWS = System.getProperty("os.name", "").startsWith("Windows");
        private final Socket socket;
        private final OutputStream out;
        private final ScheduledThreadPoolExecutor timer;
        private final BlockingQueue<byte[]> outbox = new ArrayBlockingQueue<>(1000);
        /** Their bytes. */
        private final AtomicLong waiting = new AtomicLong();
        /** The writer is done and the socket closed. */
        private final CountDownLatch ended = new CountDownLatch(1);
        private volatile Future<?> deadline;
        private volatile boolean closed;
        private volatile boolean trusted;
        volatile long lastFrame = System.currentTimeMillis();
        // token bucket: 20 messages per second, burst 60
        private double tokens = 60;
        private long refill = System.nanoTime();

        Conn(Socket socket, OutputStream out, ScheduledThreadPoolExecutor timer) {
            this.socket = socket;
            this.out = out;
            this.timer = timer;
            writer().name("ws-writer").start(this::writeLoop);
        }

        /**
         * On Windows (development and tests) Java 25 can miss that a full socket takes data again if a virtual thread waits for
         * it: a login with 500 friends then stopped after the first 128 KB, for good. Other systems do not have this.
         */
        private static Thread.Builder writer() {
            return WINDOWS ? Thread.ofPlatform().daemon() : Thread.ofVirtual();
        }

        /** Somebody has signed in: larger messages are taken from now on. */
        void trust() {
            trusted = true;
        }

        void send(String text) {
            queue(WsServer.text(text));
        }

        void queue(byte[] frame) {
            if (closed) {
                return;
            }
            if (waiting.addAndGet(frame.length) > MAX_WAITING || !outbox.offer(frame)) {
                close(1008, "too slow"); // client does not read
            }
        }

        synchronized boolean allow() {
            long now = System.nanoTime();
            tokens = Math.min(60, tokens + (now - refill) / 1e9 * 20);
            refill = now;
            if (tokens < 1) {
                return false;
            }
            tokens--;
            return true;
        }

        private void writeLoop() {
            try {
                while (!closed || !outbox.isEmpty()) {
                    byte[] f = outbox.poll(1, TimeUnit.SECONDS);
                    if (f != null) {
                        out.write(f);
                        out.flush();
                        waiting.addAndGet(-f.length);
                        if ((f[0] & 0x0F) == 0x8) {
                            break;
                        }
                    }
                }
            } catch (IOException | InterruptedException e) {
                // socket gone
            } finally {
                closed = true;
                closeQuietly(socket);
                outbox.clear();
                ended.countDown();
                Future<?> d = deadline;
                if (d != null) {
                    d.cancel(false);
                }
            }
        }

        /** Never blocks. The writer gets a moment to send what is queued. */
        void close(int code, String reason) {
            byte[] r = reason.getBytes(StandardCharsets.UTF_8);
            byte[] p = new byte[2 + Math.min(r.length, 120)];
            p[0] = (byte) (code >>> 8);
            p[1] = (byte) code;
            System.arraycopy(r, 0, p, 2, p.length - 2);
            synchronized (outbox) {
                if (closed) {
                    return;
                }
                outbox.offer(frame(0x8, p));
                closed = true;
            }
            deadline = abortLater(timer, socket, closeMs);
            if (hasEnded()) {
                deadline.cancel(false); // the writer did not know it yet
            }
            if (socket instanceof SSLSocket) {
                return; // cannot half-close without the risk to wait for the writer, which closes the socket
            }
            try {
                socket.shutdownInput();
            } catch (IOException ignored) {
                // already closed
            }
        }

        private void awaitEnd() {
            try {
                ended.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }

        /** Whether the writer is done and the socket closed. */
        boolean hasEnded() {
            return ended.getCount() == 0;
        }

        /** Frames that wait to be written. */
        int queued() {
            return outbox.size();
        }

        boolean isClosed() {
            return closed;
        }
    }
}
