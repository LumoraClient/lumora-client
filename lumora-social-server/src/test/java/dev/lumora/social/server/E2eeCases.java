package dev.lumora.social.server;

import com.google.gson.JsonObject;
import dev.lumora.social.Js;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/** docs/social-e2ee/cases.json: the values the Rust library is tested with too. */
final class E2eeCases {
    static final JsonObject ALL = read();

    private E2eeCases() {
    }

    private static JsonObject read() {
        try {
            // Gradle runs the tests in the folder of the project
            return Js.object(Files.readString(Path.of("..", "docs", "social-e2ee", "cases.json")));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** A missing value is a mistake of the test, not a case. */
    static String text(JsonObject o, String key) {
        return o.get(key).getAsString();
    }

    static byte[] bytes(JsonObject o, String key) {
        return E2ee.b64(text(o, key));
    }

    static int number(JsonObject o, String key) {
        return o.get(key).getAsInt();
    }

    static List<JsonObject> objects(JsonObject o, String key) {
        List<JsonObject> l = Js.list(o, key, x -> x);
        if (l.isEmpty() || l.size() != o.getAsJsonArray(key).size()) {
            throw new AssertionError(key);
        }
        return l;
    }

    static List<String> texts(JsonObject o, String key) {
        return o.getAsJsonArray(key).asList().stream().map(e -> e.getAsString()).toList();
    }

    /** {@code valid}, {@code malformed} or {@code forged}. */
    static List<JsonObject> lists(String kind) {
        return objects(ALL.getAsJsonObject("lists"), kind);
    }

    /** The first computer in the cases, or the second one. */
    static TestPc pc(String account, int which) {
        List<JsonObject> d = objects(ALL, "devices").subList(2 * which, 2 * which + 2);
        return new TestPc(account, "PC " + which, text(d.get(0), "pc"), new E2ee.Key(bytes(d.get(0), "seed")),
                new E2ee.Key(bytes(d.get(1), "seed")));
    }

    static E2ee.Key identity(int which) {
        return new E2ee.Key(bytes(objects(ALL, "identities").get(which), "seed"));
    }
}
