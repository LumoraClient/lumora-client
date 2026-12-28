package dev.lumora.social.server;

import com.google.gson.JsonObject;
import dev.lumora.social.Js;
import dev.lumora.social.Rules;
import dev.lumora.social.model.Profile;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.util.List;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Speaks the protocol directly, for requests the real client would never send. */
final class RawClient implements AutoCloseable {
    final List<String> received = new CopyOnWriteArrayList<>();
    private WebSocket ws;
    private int rid;

    static RawClient open(int port, Profile p) throws Exception {
        return open(port, p, List.of());
    }

    private static RawClient open(int port, Profile p, List<String> caps) throws Exception {
        RawClient c = new RawClient();
        c.ws = HttpClient.newHttpClient().newWebSocketBuilder().buildAsync(URI.create("ws://127.0.0.1:" + port + "/"), new WebSocket.Listener() {
            private final StringBuilder text = new StringBuilder();

            @Override
            public CompletionStage<?> onText(WebSocket w, CharSequence data, boolean last) {
                text.append(data);
                if (last) {
                    c.received.add(text.toString());
                    text.setLength(0);
                }
                w.request(1);
                return null;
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
        SocialServerTest.await(() -> (found[0] = find(op, -1)) != null, op);
        return found[0];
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
        SocialServerTest.await(() -> (found[0] = find("ok", id)) != null || (found[0] = find("error", id)) != null, json);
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
