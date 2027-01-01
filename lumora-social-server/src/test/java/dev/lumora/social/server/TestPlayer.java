package dev.lumora.social.server;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.lumora.social.Js;
import dev.lumora.social.model.Profile;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;
import java.util.function.Predicate;

/** A connection of a player that keeps everything it is told. Requests are written as in the protocol. */
final class TestPlayer implements AutoCloseable {
    /** What the newest clients understand. */
    static final List<String> CAPS = List.of("account", "privacy", "friend.meta", "status", "report", "e2ee.keys", "e2ee.chat",
            "e2ee.groups", "profile", "notify", "discover", "files", "worlds");
    /** These never get an answer. */
    static final List<String> SILENT = List.of("presence", "msg.read", "typing", "mls.ack");

    final Profile profile;
    final WireClient wire;
    final JsonObject welcome;
    final List<JsonObject> told = new CopyOnWriteArrayList<>();

    private TestPlayer(int port, Profile p, String kind, List<String> caps, Function<JsonObject, JsonElement> proof) throws IOException {
        profile = p;
        wire = WireClient.open(port, told::add);
        try {
            wire.logIn(p, kind, caps, proof);
            welcome = wire.expect("welcome");
        } catch (IOException | RuntimeException e) {
            wire.close();
            throw e;
        }
    }

    /** In the game, with the newest client. */
    static TestPlayer login(int port, Profile p) throws IOException {
        return new TestPlayer(port, p, "game", CAPS, null);
    }

    static TestPlayer login(int port, Profile p, String kind, List<String> caps) throws IOException {
        return new TestPlayer(port, p, kind, caps, null);
    }

    /** With a proof of the identity, as the launcher with the identity does it. */
    static TestPlayer login(int port, Profile p, String kind, Function<JsonObject, JsonElement> proof) throws IOException {
        return new TestPlayer(port, p, kind, CAPS, proof);
    }

    /** Sends a request and waits until it is done; everything it told anybody directly is on its way then. */
    JsonObject call(JsonObject request) throws IOException {
        if (SILENT.contains(Js.str(request, "op", ""))) {
            wire.send(request.toString());
            wire.sync();
            return Js.op("ok").json();
        }
        return wire.call(request);
    }

    /** @param request may use ' for " */
    JsonObject ok(String request) throws IOException {
        JsonObject r = call(json(request));
        if (!"ok".equals(Js.str(r, "op", ""))) {
            throw new AssertionError(profile + ": " + request + " was refused: " + r);
        }
        return r;
    }

    /** "ok" or the code of the refusal. */
    String code(String request) throws IOException {
        JsonObject r = call(json(request));
        return Js.str(r, "op", "").equals("ok") ? "ok" : Js.str(r, "code", "error without a code");
    }

    static JsonObject json(String request) {
        return Js.object(request.replace('\'', '"'));
    }

    List<JsonObject> all(String op) {
        return told.stream().filter(o -> op.equals(Js.str(o, "op", ""))).toList();
    }

    /** Waits until the newest message of this kind is as expected. */
    JsonObject await(String op, Predicate<JsonObject> is) {
        JsonObject[] found = new JsonObject[1];
        SocialServerTest.await(() -> {
            List<JsonObject> l = all(op);
            found[0] = l.isEmpty() ? null : l.get(l.size() - 1);
            return found[0] != null && is.test(found[0]);
        }, op + " at " + profile);
        return found[0];
    }

    /** What the card of a player tells this one. */
    JsonObject card(Profile of) throws IOException {
        return Js.obj(ok("{'op':'player.card','uuid':'" + of.uuid + "'}"), "card");
    }

    /** The entry of a friend in {@code welcome} or the push {@code friends}, or null. */
    static JsonObject friend(JsonObject list, Profile p) {
        return Js.list(list, "friends", f -> f).stream().filter(f -> p.uuid.equals(Js.str(Js.obj(f, "profile"), "uuid", "")))
                .findFirst().orElse(null);
    }

    static void befriend(TestPlayer a, TestPlayer b) throws IOException {
        a.ok("{'op':'friend.request','name':'" + b.profile.name + "'}");
        b.ok("{'op':'friend.accept','uuid':'" + a.profile.uuid + "'}");
    }

    @Override
    public void close() {
        wire.close();
    }
}
