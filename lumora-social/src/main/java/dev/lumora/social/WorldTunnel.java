package dev.lumora.social;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.IntConsumer;

/**
 * The connection of one guest to the world of a friend, through the Lumora server: a WebSocket on one side and a connection of
 * Minecraft on this computer on the other. The guest's Minecraft connects to {@link #port}, the host's tunnel to the port its
 * world is open on. What goes through is encrypted by Minecraft.
 */
public final class WorldTunnel implements AutoCloseable {
    /** The connection broke, or none came about ({@code ended}); others are the close codes of the server, see {@link Rules}. */
    public static final int BROKEN = 1006;
    /** How long the game has to connect to {@link #port}. */
    private static final int ACCEPT_MS = 60_000;
    /** The server pings every 30 seconds. */
    private static final long SILENT_MS = 90_000;
    private static final int CHUNK = 16 * 1024;
    /** Messages on their way to the game; the server is asked for more only once one is written. */
    private static final int AHEAD = 8;
    private static final ByteBuffer END = ByteBuffer.allocate(0);

    private final IntConsumer whenEnded;
    /** Of the guest, until the game has connected. */
    private final ServerSocket server;
    /** Of the host: where the world is open. */
    private final int target;
    private final CompletableFuture<WebSocket> opened = new CompletableFuture<>();
    private final CompletableFuture<Socket> game = new CompletableFuture<>();
    private final BlockingQueue<ByteBuffer> toGame = new LinkedBlockingQueue<>();
    private final AtomicBoolean ended = new AtomicBoolean();
    private volatile long last = System.currentTimeMillis();

    private WorldTunnel(ServerSocket server, int target, IntConsumer whenEnded) {
        this.server = server;
        this.target = target;
        this.whenEnded = whenEnded;
    }

    /** The address of the tunnels that belongs to the address of the social server. */
    public static URI address(URI social) {
        return address(social, System.getProperty("lumora.social.worlds"));
    }

    /** @param byHand only for tests on this computer */
    static URI address(URI social, String byHand) {
        if (byHand != null && social.getScheme().equals("ws") && byHand.startsWith("ws://127.0.0.1:")) {
            return URI.create(byHand);
        }
        return URI.create(social.getScheme() + "://" + social.getRawAuthority() + "/api/v1/relay");
    }

    /** For a guest: the game can connect to {@link #port} once, at once. */
    public static WorldTunnel guest(HttpClient http, URI relay, String ticket, IntConsumer ended) throws IOException {
        ServerSocket server = new ServerSocket();
        server.bind(new InetSocketAddress(InetAddress.getByAddress(new byte[]{127, 0, 0, 1}), 0), 1);
        server.setSoTimeout(ACCEPT_MS);
        WorldTunnel t = new WorldTunnel(server, 0, ended);
        thread("accept", t::accept);
        t.connect(http, relay, ticket);
        return t;
    }

    /** For the host: leads to the world on this port of this computer. */
    public static WorldTunnel host(HttpClient http, URI relay, String ticket, int port, IntConsumer ended) {
        WorldTunnel t = new WorldTunnel(null, port, ended);
        t.connect(http, relay, ticket);
        return t;
    }

    /** Where the guest's game connects to, on 127.0.0.1. */
    public int port() {
        return server.getLocalPort();
    }

    private void connect(HttpClient http, URI relay, String ticket) {
        http.newWebSocketBuilder().connectTimeout(Duration.ofSeconds(10)).header("Authorization", "Bearer " + ticket)
                .buildAsync(relay, new Listener()).whenComplete((ws, e) -> {
                    if (ws == null) {
                        opened.completeExceptionally(e);
                        end(BROKEN);
                    } else {
                        opened.complete(ws);
                        if (ended.get()) {
                            ws.abort();
                        }
                    }
                });
        thread("down", this::writeToGame);
    }

    private static void thread(String name, Runnable r) {
        Thread t = new Thread(r, "lumora-world-" + name);
        t.setDaemon(true);
        t.start();
    }

    private void accept() {
        try (server) { // only one connection, whoever makes it
            use(server.accept());
        } catch (IOException e) {
            end(BROKEN);
        }
    }

    private void use(Socket s) throws IOException {
        s.setTcpNoDelay(true);
        s.setSoTimeout(10_000);
        if (!game.complete(s)) {
            close(s); // ended meanwhile
            return;
        }
        thread("up", () -> readFromGame(s));
    }

    private void readFromGame(Socket s) {
        try {
            WebSocket ws = opened.get(30, TimeUnit.SECONDS);
            InputStream in = s.getInputStream();
            byte[] b = new byte[CHUNK];
            while (true) {
                int n;
                try {
                    n = in.read(b);
                } catch (SocketTimeoutException e) {
                    if (System.currentTimeMillis() - last > SILENT_MS) {
                        end(BROKEN);
                        return;
                    }
                    continue;
                }
                if (n < 0) {
                    break;
                }
                ws.sendBinary(ByteBuffer.wrap(b, 0, n), true).join(); // waits if the other side does not keep up
            }
            end(WebSocket.NORMAL_CLOSURE);
        } catch (IOException e) {
            end(WebSocket.NORMAL_CLOSURE); // the game closed it
        } catch (Exception e) {
            end(BROKEN);
        }
    }

    private void writeToGame() {
        try {
            WebSocket ws = opened.get();
            while (true) {
                ByteBuffer b = toGame.take();
                if (b == END) {
                    break;
                }
                if (target != 0 && !game.isDone()) {
                    // only now, or the world would wait for a guest who never comes
                    Socket s = new Socket();
                    try {
                        s.connect(new InetSocketAddress(InetAddress.getByAddress(new byte[]{127, 0, 0, 1}), target), 5_000);
                    } catch (IOException e) {
                        close(s);
                        throw e;
                    }
                    use(s);
                }
                game.get().getOutputStream().write(b.array(), b.arrayOffset() + b.position(), b.remaining());
                ws.request(1);
            }
        } catch (Exception e) {
            end(WebSocket.NORMAL_CLOSURE);
        }
        if (!game.isCompletedExceptionally() && game.isDone()) {
            Socket s = game.join();
            try {
                s.shutdownOutput(); // a game that has not read everything yet would lose it with the connection
                Thread.sleep(1000);
            } catch (IOException | InterruptedException e) {
                // gone already
            }
            close(s);
        }
    }

    private final class Listener implements WebSocket.Listener {
        @Override
        public void onOpen(WebSocket ws) {
            ws.request(AHEAD);
        }

        @Override
        public CompletionStage<?> onBinary(WebSocket ws, ByteBuffer data, boolean lastPart) {
            last = System.currentTimeMillis();
            ByteBuffer copy = ByteBuffer.allocate(data.remaining());
            copy.put(data).flip();
            if (copy.hasRemaining()) {
                toGame.add(copy);
            } else {
                ws.request(1);
            }
            return null;
        }

        @Override
        public CompletionStage<?> onPing(WebSocket ws, ByteBuffer message) {
            last = System.currentTimeMillis();
            ws.request(1);
            return null; // the library answers
        }

        @Override
        public CompletionStage<?> onClose(WebSocket ws, int code, String reason) {
            end(code);
            return null;
        }

        @Override
        public void onError(WebSocket ws, Throwable error) {
            end(BROKEN);
        }
    }

    /** Ends both connections; what has arrived already still reaches the game, for example why it was disconnected. */
    private void end(int code) {
        if (!ended.compareAndSet(false, true)) {
            return;
        }
        toGame.add(END);
        game.completeExceptionally(new IOException("ended"));
        if (server != null) {
            try {
                server.close();
            } catch (IOException e) {
                // closed anyway
            }
        }
        opened.whenComplete((ws, e) -> {
            if (ws != null && !ws.isOutputClosed()) {
                ws.sendClose(WebSocket.NORMAL_CLOSURE, "").whenComplete((w, x) ->
                        CompletableFuture.delayedExecutor(2, TimeUnit.SECONDS).execute(ws::abort));
            }
        });
        whenEnded.accept(code);
    }

    private static void close(Socket s) {
        if (s != null) {
            try {
                s.close();
            } catch (IOException e) {
                // closed anyway
            }
        }
    }

    public boolean ended() {
        return ended.get();
    }

    @Override
    public void close() {
        end(WebSocket.NORMAL_CLOSURE);
    }
}
