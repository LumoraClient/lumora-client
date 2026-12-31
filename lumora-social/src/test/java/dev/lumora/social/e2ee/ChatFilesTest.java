package dev.lumora.social.e2ee;

import com.google.gson.JsonObject;
import com.sun.net.httpserver.HttpServer;
import dev.lumora.social.Js;
import dev.lumora.social.SocialClient;
import dev.lumora.social.SocialText;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The way of a file to the server and back; "encrypted" is every byte with one bit turned here. */
class ChatFilesTest {
    private static final String ME = "0".repeat(32);
    private static final String ALEX = "1".repeat(32);
    private static final String MESSAGE = "e".repeat(32);

    private static final class Turned implements ChatFiles.Cipher {
        private static byte[] turn(byte[] b) {
            byte[] out = b.clone();
            for (int i = 0; i < out.length; i++) {
                out[i] ^= 1;
            }
            return out;
        }

        @Override
        public byte[] seal(byte[] name, byte[] data) {
            byte[] about = Js.obj().put("id", "").put("name", new String(name, StandardCharsets.UTF_8)).put("size", data.length).put("hash", "h")
                    .put("key", "k").json().toString().getBytes(StandardCharsets.UTF_8);
            return ByteBuffer.allocate(4 + about.length + data.length).putInt(about.length).put(about).put(turn(data)).array();
        }

        @Override
        public byte[] open(byte[] file, byte[] data, boolean picture) throws E2eeException {
            if (data.length != Js.num(Js.object(new String(file, StandardCharsets.UTF_8)), "size", 0)) {
                throw new E2eeException("invalid");
            }
            return turn(data);
        }
    }

    @TempDir
    Path dir;
    private final Map<String, byte[]> stored = new ConcurrentHashMap<>();
    private final List<JsonObject> asked = new CopyOnWriteArrayList<>();
    private final List<JsonObject> written = new CopyOnWriteArrayList<>();
    private final List<String> tickets = new CopyOnWriteArrayList<>();
    private volatile boolean refuses;
    private volatile JsonObject file;
    private HttpServer web;
    private DeviceKeys keys;
    private ChatFiles files;

    /** Nothing but what the keys need to begin. */
    private final class Alone implements DeviceKeys.Link, Chats.Link {
        @Override
        public CompletableFuture<JsonObject> call(Js.Obj body) {
            return CompletableFuture.completedFuture(new JsonObject());
        }

        @Override
        public CompletableFuture<JsonObject> call(JsonObject body) {
            return CompletableFuture.completedFuture(new JsonObject());
        }

        @Override
        public void changed() {
        }

        @Override
        public void warn(String uuid, DeviceKeys.Trust what) {
        }

        @Override
        public void resetRequested(long due) {
        }

        @Override
        public void send(JsonObject body) {
        }

        @Override
        public void changed(String uuid) {
        }

        @Override
        public void message(Chats.Line m, boolean mentioned) {
        }

        @Override
        public void failed(String uuid, SocialText why) {
        }

        @Override
        public List<String> groups() {
            return List.of();
        }

        @Override
        public boolean tellsRead(String uuid) {
            return false;
        }
    }

    @BeforeEach
    void open() throws Exception {
        FakeStore store = new FakeStore(ME);
        store.chat = c -> switch (Js.str(c, "do", "")) {
            case "write" -> {
                written.add(c);
                yield Js.obj().put("out", new JsonObject()).json();
            }
            case "file" -> Js.obj().put("result", file).json();
            default -> Js.obj().put("result", new com.google.gson.JsonArray()).put("out", new JsonObject()).json();
        };
        keys = new DeviceKeys(() -> store);
        Alone link = new Alone();
        keys.attach(link);
        keys.chats().attach(link);
        keys.start();
        assertTrue(keys.ready(ME, 10_000));
        web = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        web.createContext("/api/v1/social/files/", x -> {
            String id = x.getRequestURI().getPath().substring("/api/v1/social/files/".length());
            tickets.add(x.getRequestHeaders().getFirst("Authorization"));
            if (x.getRequestMethod().equals("PUT")) {
                byte[] body = x.getRequestBody().readAllBytes();
                if (!refuses) {
                    stored.put(id, body);
                }
                x.sendResponseHeaders(refuses ? 409 : 204, -1);
            } else {
                byte[] b = stored.get(id);
                x.sendResponseHeaders(b == null ? 404 : 200, b == null ? -1 : b.length);
                if (b != null) {
                    x.getResponseBody().write(b);
                }
            }
            x.close();
        });
        web.start();
        files = new ChatFiles(keys.chats(), this::server, HttpClient.newHttpClient(), URI.create("http://127.0.0.1:" + web.getAddress().getPort()),
                new Turned());
    }

    private CompletableFuture<JsonObject> server(JsonObject body) {
        asked.add(body);
        int n = asked.size();
        String id = Js.str(body, "op", "").equals("file.new") ? String.format("%032x", n) : Js.str(body, "id", "");
        return CompletableFuture.completedFuture(Js.obj().put("id", id).put("ticket", "t" + n).json());
    }

    @AfterEach
    void close() {
        files.close();
        keys.close();
        web.stop(0);
    }

    private static Chats.Line message(String name) {
        return Chats.Line.read(Js.obj().put("n", 1).put("id", MESSAGE).put("uuid", ALEX).put("kind", "text").put("state", "sent")
                .put("files", Js.array(List.of(name), x -> Js.obj().put("id", "f".repeat(32)).put("name", x).put("size", 3).put("kind", "file").json()))
                .json());
    }

    private static String reason(ExecutionException e) {
        return SocialClient.SocialException.textOf(e).code;
    }

    @Test
    void filesAreThereBeforeTheMessage() throws Exception {
        Path a = Files.write(dir.resolve("a.txt"), new byte[]{1, 2, 3});
        Path b = Files.write(dir.resolve("b.txt"), new byte[]{4});
        files.send(ALEX, List.of(a, b), 25, "Hier", null, List.of(), null).get(20, TimeUnit.SECONDS);
        assertEquals(2, stored.size());
        assertEquals(List.of("Bearer t1", "Bearer t2"), tickets);
        assertEquals(1, written.size());
        List<JsonObject> sent = Js.list(written.get(0), "files", x -> x);
        assertEquals(List.of("a.txt", "b.txt"), sent.stream().map(f -> Js.str(f, "name", "")).toList());
        assertArrayEquals(new byte[]{0, 3, 2}, stored.get(Js.str(sent.get(0), "id", "")), "only what is encrypted leaves the computer");
        assertTrue(asked.stream().noneMatch(o -> o.toString().contains("a.txt") || o.has("key")), "the server learns no names and no keys");
    }

    @Test
    void whatIsNotSentDoesNotStay() throws Exception {
        Path a = Files.write(dir.resolve("a.txt"), new byte[]{1, 2, 3});
        refuses = true;
        ExecutionException e = assertThrows(ExecutionException.class,
                () -> files.send(ALEX, List.of(a), 25, "", null, List.of(), null).get(20, TimeUnit.SECONDS));
        assertEquals("client.file_failed", reason(e));
        assertEquals(List.of(), written);
        assertEquals("file.drop", Js.str(asked.get(asked.size() - 1), "op", ""));

        asked.clear();
        Path large = Files.write(dir.resolve("large.bin"), new byte[(1 << 20) + 1]);
        e = assertThrows(ExecutionException.class, () -> files.send(ALEX, List.of(large), 1, "", null, List.of(), null).get(20, TimeUnit.SECONDS));
        assertEquals("client.file_too_large", reason(e));
        assertEquals(List.of(), asked, "nothing is asked for a file that is too large");
    }

    @Test
    void theReasonOfTheServerIsKept() throws Exception {
        Path a = Files.write(dir.resolve("a.txt"), new byte[]{1});
        SocialText full = new SocialText("file.day_full", List.of("250"), "");
        ChatFiles f = new ChatFiles(keys.chats(), o -> CompletableFuture.failedFuture(new SocialClient.SocialException(full)),
                HttpClient.newHttpClient(), URI.create("http://127.0.0.1:1"), new Turned());
        try {
            ExecutionException e = assertThrows(ExecutionException.class,
                    () -> f.send(ALEX, List.of(a), 25, "", null, List.of(), null).get(20, TimeUnit.SECONDS));
            assertEquals("file.day_full", reason(e));
        } finally {
            f.close();
        }
    }

    @Test
    void savingReplacesNothing() throws Exception {
        String id = "f".repeat(32);
        file = Js.obj().put("id", id).put("size", 3).json();
        stored.put(id, new byte[]{0, 3, 2});
        Path to = dir.resolve("downloads");
        Chats.Line m = message("a.txt");
        assertEquals("a.txt", files.save(m, 0, to).get(20, TimeUnit.SECONDS).getFileName().toString());
        assertEquals("a (2).txt", files.save(m, 0, to).get(20, TimeUnit.SECONDS).getFileName().toString());
        assertArrayEquals(new byte[]{1, 2, 3}, Files.readAllBytes(to.resolve("a.txt")));

        stored.put(id, new byte[5000]);
        assertThrows(ExecutionException.class, () -> files.load(m, 0).get(20, TimeUnit.SECONDS), "more than the message says");
        stored.clear();
        assertEquals("file.gone", reason(assertThrows(ExecutionException.class, () -> files.load(m, 0).get(20, TimeUnit.SECONDS))));
    }

    @Test
    void namesStayInTheFolder() throws IOException {
        assertEquals(dir.resolve("a.txt"), ChatFiles.inside(dir, "a.txt"));
        for (String name : List.of("../a.txt", "..", ".", "", "x/../../a", "b/a.txt", "a\0b")) {
            assertThrows(IOException.class, () -> ChatFiles.inside(dir, name), name);
        }
        assertEquals("a (3).tar", ChatFiles.numbered("a.tar", 3));
        assertEquals("a (2)", ChatFiles.numbered("a", 2));
        assertEquals(".a (2)", ChatFiles.numbered(".a", 2));
    }

    @Test
    void filesAreAtTheServerOfTheConnection() {
        assertEquals("https://lumora.example:443", ChatFiles.base(URI.create("wss://lumora.example:443/"), "http://127.0.0.1:1").toString());
        assertEquals("http://127.0.0.1:25600", ChatFiles.base(URI.create("ws://127.0.0.1:25600/"), null).toString());
        assertEquals("http://127.0.0.1:1", ChatFiles.base(URI.create("ws://127.0.0.1:25600/"), "http://127.0.0.1:1").toString());
        assertFalse(ChatFiles.base(URI.create("ws://127.0.0.1:25600/"), "http://example.com:1").toString().contains("example"));
    }
}
