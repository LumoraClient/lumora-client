package dev.lumora.social.server;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.lumora.social.Js;
import dev.lumora.social.Rules;
import dev.lumora.social.model.Profile;

import java.io.BufferedInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.LockSupport;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * A client on a bare socket with one virtual thread, light enough to open a thousand of them. It sends exactly the text a
 * test gives it, answers pings and hands every message to its listener (on the reading thread, in order). It keeps below
 * the 20 messages a second the server allows a connection, and names an address of its own like the reverse proxy does,
 * because a server counts the connections of each address.
 */
final class WireClient implements AutoCloseable {
    /** Clients 0.4.6 give up on an answer after 15 seconds. */
    static final int ANSWER_SECONDS = 15;
    private static final int LARGEST_MESSAGE = 4_000_000;
    private static final int BURST = 45;
    private static final double PER_SECOND = 18;
    private static final Set<String> LOGIN = Set.of("challenge", "welcome", "rejected");
    private static final AtomicInteger ADDRESSES = new AtomicInteger();

    private final Socket socket = new Socket();
    private final InputStream in;
    private final OutputStream out;
    private final Consumer<JsonObject> listener;
    private final Map<Long, CompletableFuture<JsonObject>> calls = new ConcurrentHashMap<>();
    /** The messages of the login; "closed" once the connection has ended. */
    private final BlockingQueue<JsonObject> login = new LinkedBlockingQueue<>();
    private final CompletableFuture<String> closed = new CompletableFuture<>();
    private final AtomicLong rids = new AtomicLong();
    private final ReentrantLock writing = new ReentrantLock();
    private double tokens = BURST;
    private long refilled = System.nanoTime();

    private WireClient(int port, Consumer<JsonObject> listener) throws IOException {
        this.listener = listener;
        try {
            socket.setTcpNoDelay(true);
            socket.connect(new InetSocketAddress(InetAddress.getByAddress(new byte[]{127, 0, 0, 1}), port), 10_000);
            socket.setSoTimeout(100_000); // the server pings every 30 seconds
            in = new BufferedInputStream(socket.getInputStream(), 2048);
            out = socket.getOutputStream();
            int a = ADDRESSES.incrementAndGet();
            out.write(("GET / HTTP/1.1\r\nHost: 127.0.0.1\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Version: 13\r\n"
                    + "Sec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\nX-Real-IP: 10." + (a >> 16 & 0xFF) + "." + (a >> 8 & 0xFF) + "."
                    + (a & 0xFF) + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
            String status = line();
            if (!status.startsWith("HTTP/1.1 101 ")) {
                throw new IOException("no WebSocket: " + status);
            }
            while (!line().isEmpty()) {
                // headers
            }
        } catch (IOException | RuntimeException e) {
            socket.close();
            throw e;
        }
    }

    /** The connection, not logged in yet. */
    static WireClient open(int port, Consumer<JsonObject> listener) throws IOException {
        WireClient c = new WireClient(port, listener);
        Thread.ofVirtual().name("wire-client").start(c::read);
        return c;
    }

    static WireClient login(int port, Profile p, Consumer<JsonObject> listener) throws IOException {
        WireClient c = open(port, listener);
        try {
            c.login(p, "game");
            return c;
        } catch (IOException | RuntimeException e) {
            c.close();
            throw e;
        }
    }

    /** Logs in at a server with {@code --dev-auth}; gives the welcome. */
    JsonObject login(Profile p, String kind) throws IOException {
        return login(p, kind, List.of());
    }

    /** @param caps what the client understands beyond the first version of the protocol; empty as in 0.4.6 */
    JsonObject login(Profile p, String kind, List<String> caps) throws IOException {
        logIn(p, kind, caps, null);
        return expect("welcome");
    }

    /** @param proof makes what proves the identity from the challenge of the server; null for a login without. Gives the challenge */
    JsonObject logIn(Profile p, String kind, List<String> caps, Function<JsonObject, JsonElement> proof) throws IOException {
        Js.Obj hello = Js.op("hello").put("v", Rules.PROTOCOL).put("profile", p.json()).put("client", kind).put("version", "test");
        send((caps.isEmpty() ? hello : hello.put("caps", Js.array(caps, Js::prim))).toString());
        JsonObject challenge = expect("challenge");
        Js.Obj login = Js.op("login");
        send((proof == null ? login : login.put("e2eeSig", proof.apply(challenge))).toString());
        return challenge;
    }

    /** The next message of the login, which has to be this one. */
    JsonObject expect(String op) throws IOException {
        JsonObject o = nextOfLogin();
        if (!op.equals(Js.str(o, "op", ""))) {
            throw new IOException("expected " + op + ", got " + o);
        }
        return o;
    }

    /** The next challenge, welcome or rejected; {@code {"op":"closed"}} if the connection ended. */
    JsonObject nextOfLogin() throws IOException {
        try {
            JsonObject o = login.poll(2 * ANSWER_SECONDS, TimeUnit.SECONDS);
            if (o == null) {
                throw new IOException("no answer to the login");
            }
            return o;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException(e);
        }
    }

    /** Sends a request with the next request id; fails with an IOException when the connection ends before the answer. */
    CompletableFuture<JsonObject> request(JsonObject body) {
        JsonObject o = body.deepCopy();
        long rid = rids.incrementAndGet();
        o.addProperty("rid", rid);
        return request(rid, o.toString());
    }

    /** The same for a text that already holds the request id, from {@link #nextRid}. */
    CompletableFuture<JsonObject> request(long rid, String text) {
        CompletableFuture<JsonObject> f = new CompletableFuture<>();
        calls.put(rid, f);
        try {
            send(text);
        } catch (IOException e) {
            f.completeExceptionally(e);
        }
        if (closed.isDone()) {
            f.completeExceptionally(new IOException("closed: " + closed.join()));
        }
        return f;
    }

    long nextRid() {
        return rids.incrementAndGet();
    }

    /** The answer ({@code ok} or {@code error}) to a request. */
    JsonObject call(JsonObject body) throws IOException {
        return answer(request(body), body);
    }

    static JsonObject answer(CompletableFuture<JsonObject> f, Object request) throws IOException {
        try {
            return f.get(ANSWER_SECONDS, TimeUnit.SECONDS);
        } catch (TimeoutException e) {
            throw new IOException("no answer to " + cut(request), e);
        } catch (ExecutionException e) {
            throw new IOException(e.getCause().getMessage() + " after " + cut(request), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException(e);
        }
    }

    JsonObject ok(JsonObject body) throws IOException {
        JsonObject r = call(body);
        if (!"ok".equals(Js.str(r, "op", ""))) {
            throw new AssertionError(cut(body) + " was refused: " + r);
        }
        return r;
    }

    JsonObject ok(Js.Obj body) throws IOException {
        return ok(body.json());
    }

    /** A round trip that changes nothing: everything sent before is handled now. No limit counts an unknown request. */
    void sync() throws IOException {
        JsonObject r = call(Js.op("test.sync").json());
        if (!"request.unknown".equals(Js.str(r, "code", ""))) {
            throw new AssertionError("answer to an unknown request: " + r);
        }
    }

    static String cut(Object o) {
        String s = String.valueOf(o);
        return s.length() > 600 ? s.substring(0, 600) + "... (" + s.length() + " characters)" : s;
    }

    void send(String text) throws IOException {
        frame(0x1, text.getBytes(StandardCharsets.UTF_8));
    }

    private void frame(int opcode, byte[] payload) throws IOException {
        int len = payload.length;
        int head = len <= 125 ? 2 : len <= 0xFFFF ? 4 : 10;
        byte[] f = new byte[head + 4 + len];
        f[0] = (byte) (0x80 | opcode);
        if (head == 2) {
            f[1] = (byte) (0x80 | len);
        } else if (head == 4) {
            f[1] = (byte) (0x80 | 126);
            f[2] = (byte) (len >>> 8);
            f[3] = (byte) len;
        } else {
            f[1] = (byte) (0x80 | 127);
            for (int i = 0; i < 8; i++) {
                f[2 + i] = (byte) ((long) len >>> (56 - 8 * i));
            }
        }
        int mask = ThreadLocalRandom.current().nextInt();
        for (int i = 0; i < 4; i++) {
            f[head + i] = (byte) (mask >>> (24 - 8 * i));
        }
        for (int i = 0; i < len; i++) {
            f[head + 4 + i] = (byte) (payload[i] ^ f[head + (i & 3)]);
        }
        raw(f, opcode == 0x1);
    }

    /** Bytes as they are, for what no WebSocket client would send. */
    void raw(byte[] bytes) throws IOException {
        raw(bytes, false);
    }

    private void raw(byte[] bytes, boolean counted) throws IOException {
        writing.lock();
        try {
            if (counted) {
                pace();
            }
            out.write(bytes);
            out.flush();
        } finally {
            writing.unlock();
        }
    }

    private void pace() {
        while (true) {
            long now = System.nanoTime();
            tokens = Math.min(BURST, tokens + (now - refilled) / 1e9 * PER_SECOND);
            refilled = now;
            if (tokens >= 1) {
                tokens--;
                return;
            }
            LockSupport.parkNanos((long) ((1 - tokens) / PER_SECOND * 1e9) + 1);
        }
    }

    boolean isClosed() {
        return closed.isDone();
    }

    /** Waits until the connection has ended; why it did. */
    String awaitClosed() {
        try {
            return closed.get(ANSWER_SECONDS, TimeUnit.SECONDS);
        } catch (InterruptedException | ExecutionException | TimeoutException e) {
            throw new AssertionError("the connection is still open", e);
        }
    }

    private void read() {
        String why = "end of stream";
        try {
            while (true) {
                int first = in.read();
                if (first < 0) {
                    break;
                }
                long len = readByte();
                if (len == 126) {
                    len = readByte() << 8 | readByte();
                } else if (len == 127) {
                    len = 0;
                    for (int i = 0; i < 8; i++) {
                        len = len << 8 | readByte();
                    }
                }
                int opcode = first & 0x0F;
                if ((first & 0xF0) != 0x80 || len < 0 || len > LARGEST_MESSAGE || opcode != 0x1 && opcode < 0x8) {
                    throw new IOException("a frame clients 0.4.6 do not take: " + Integer.toHexString(first) + ", length " + len);
                }
                byte[] payload = in.readNBytes((int) len);
                if (payload.length != len) {
                    throw new EOFException();
                }
                if (opcode == 0x8) {
                    why = payload.length < 2 ? "closed" : ((payload[0] & 0xFF) << 8 | payload[1] & 0xFF) + " "
                            + new String(payload, 2, payload.length - 2, StandardCharsets.UTF_8);
                    break;
                } else if (opcode == 0x9) {
                    frame(0xA, payload);
                } else if (opcode == 0x1) {
                    received(Js.object(new String(payload, StandardCharsets.UTF_8)));
                }
            }
        } catch (IOException e) {
            why = String.valueOf(e.getMessage());
        } catch (RuntimeException | AssertionError e) {
            why = "the test client could not take a message: " + e;
        }
        closed.complete(why);
        close();
        for (CompletableFuture<JsonObject> f : calls.values()) {
            f.completeExceptionally(new IOException("closed: " + why));
        }
        login.add(Js.op("closed").put("reason", why).json());
    }

    private void received(JsonObject o) {
        listener.accept(o);
        String op = Js.str(o, "op", "");
        if (LOGIN.contains(op)) {
            login.add(o);
        } else if (op.equals("ok") || op.equals("error")) {
            CompletableFuture<JsonObject> f = calls.remove(Js.num(o, "rid", -1));
            if (f != null) {
                f.complete(o);
            }
        }
    }

    private int readByte() throws IOException {
        int b = in.read();
        if (b < 0) {
            throw new EOFException();
        }
        return b;
    }

    private String line() throws IOException {
        StringBuilder b = new StringBuilder();
        while (true) {
            int c = readByte();
            if (c == '\n') {
                return b.toString().strip();
            }
            if (b.length() > 4096) {
                throw new IOException("header too long");
            }
            b.append((char) c);
        }
    }

    /** Ends the connection without a goodbye. */
    @Override
    public void close() {
        try {
            socket.close();
        } catch (IOException ignored) {
            // gone already
        }
    }
}
