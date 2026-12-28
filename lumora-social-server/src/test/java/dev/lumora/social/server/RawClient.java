package dev.lumora.social.server;

import com.google.gson.JsonObject;
import com.sun.management.HotSpotDiagnosticMXBean;
import dev.lumora.social.Js;
import dev.lumora.social.Rules;
import dev.lumora.social.model.Profile;

import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Speaks the protocol directly, for requests the real client would never send. */
final class RawClient implements AutoCloseable {
    final List<String> received = new CopyOnWriteArrayList<>();
    private final Profile profile;
    private WebSocket ws;
    private int rid;
    /** Characters of a message whose last part is still missing. */
    private volatile int unfinished;
    private volatile long lastPart = System.nanoTime();
    private volatile String ended = "open";

    private RawClient(Profile profile) {
        this.profile = profile;
    }

    static RawClient open(int port, Profile p) throws Exception {
        return open(port, p, List.of());
    }

    private static RawClient open(int port, Profile p, List<String> caps) throws Exception {
        RawClient c = new RawClient(p);
        c.ws = HttpClient.newHttpClient().newWebSocketBuilder().buildAsync(URI.create("ws://127.0.0.1:" + port + "/"), new WebSocket.Listener() {
            private final StringBuilder text = new StringBuilder();

            @Override
            public CompletionStage<?> onText(WebSocket w, CharSequence data, boolean last) {
                text.append(data);
                if (last) {
                    c.received.add(text.toString());
                    text.setLength(0);
                }
                c.unfinished = text.length();
                c.lastPart = System.nanoTime();
                w.request(1);
                return null;
            }

            @Override
            public CompletionStage<?> onClose(WebSocket w, int code, String reason) {
                c.ended = "closed by the server: " + code + " " + reason;
                return null;
            }

            @Override
            public void onError(WebSocket w, Throwable e) {
                c.ended = "failed: " + e;
            }
        }).get(10, TimeUnit.SECONDS);
        c.send(Js.op("hello").put("v", Rules.PROTOCOL).put("profile", p.json()).put("client", "game").put("version", "test")
                .put("caps", Js.array(caps, Js::prim)).toString());
        c.await("challenge");
        return c;
    }

    static RawClient login(int port, Profile p) throws Exception {
        return login(port, p, List.of());
    }

    static RawClient login(int port, Profile p, List<String> caps) throws Exception {
        RawClient c = open(port, p, caps);
        c.send("{\"op\":\"login\"}");
        c.await("welcome");
        return c;
    }

    /** The refusal of a login. */
    static String rejected(int port, Profile p) throws Exception {
        try (RawClient c = open(port, p)) {
            c.send("{\"op\":\"login\"}");
            return c.await("rejected").toString();
        }
    }

    void send(String json) throws Exception {
        ws.sendText(json, true).get(10, TimeUnit.SECONDS);
    }

    JsonObject await(String op) {
        JsonObject[] found = new JsonObject[1];
        await(() -> (found[0] = find(op, -1)) != null, op);
        return found[0];
    }

    /** If it does not come, the error says how far it got: to the client, into the connection, or not even out of the server. */
    private void await(BooleanSupplier cond, String what) {
        try {
            SocialServerTest.await(cond, what);
        } catch (AssertionError e) {
            StringBuilder b = new StringBuilder(e.getMessage()).append(" at ").append(profile).append("\n  then:  ").append(state());
            String threads = threads();
            try {
                int before = received.size();
                send("{\"op\":\"test.sync\",\"rid\":0}"); // refused with an answer if signed in, else the server closes
                for (int i = 0; i < 150 && received.size() == before && ended.equals("open"); i++) {
                    Thread.sleep(20);
                }
                b.append("\n  asked: ").append(state()).append(cond.getAsBoolean() ? ", and now it is there" : "");
            } catch (Exception x) {
                b.append("\n  asked: ").append(x).append(", ").append(state());
            }
            throw new AssertionError(b.append("\n").append(threads).toString(), e);
        }
    }

    /** What arrived, without the contents. */
    private String state() {
        return ended + ", got " + received.stream().map(m -> Js.str(Js.object(m), "op", "?") + " (" + m.length() + ")").toList()
                + ", " + unfinished + " characters of an unfinished message, last part "
                + TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - lastPart) + " ms ago";
    }

    /** Where the threads of the server are, the virtual ones too, which no ordinary dump holds. */
    private static String threads() {
        try {
            Path dir = Files.createTempDirectory("lumora-threads");
            Path file = dir.resolve("threads.txt"); // must not exist yet
            try {
                ManagementFactory.getPlatformMXBean(HotSpotDiagnosticMXBean.class).dumpThreads(file.toAbsolutePath().toString(),
                        HotSpotDiagnosticMXBean.ThreadDumpFormat.TEXT_PLAIN);
                return Stream.of(Files.readString(file).replace("\r", "").split("\n\n"))
                        .filter(t -> t.contains("dev.lumora.") || t.contains("-Poller"))
                        .map(t -> t.lines().limit(24).collect(Collectors.joining("\n"))).limit(60).collect(Collectors.joining("\n"));
            } finally {
                Files.deleteIfExists(file);
                Files.delete(dir);
            }
        } catch (IOException | RuntimeException e) {
            return "no threads: " + e;
        }
    }

    private JsonObject find(String op, long id) {
        for (String m : received) {
            JsonObject o = Js.object(m);
            if (op.equals(Js.str(o, "op", "")) && (id < 0 || Js.num(o, "rid", -1) == id)) {
                return o;
            }
        }
        return null;
    }

    JsonObject call(String json) throws Exception {
        JsonObject o = Js.object(json);
        long id = ++rid;
        o.addProperty("rid", id);
        send(o.toString());
        JsonObject[] found = new JsonObject[1];
        await(() -> (found[0] = find("ok", id)) != null || (found[0] = find("error", id)) != null, json);
        return found[0];
    }

    JsonObject ok(String json) throws Exception {
        JsonObject r = call(json);
        assertEquals("ok", Js.str(r, "op", ""), r.toString());
        return r;
    }

    /** The code the server refuses the request with. */
    String refused(String json) throws Exception {
        return Js.str(call(json), "code", "accepted");
    }

    @Override
    public void close() {
        ws.abort();
    }
}
