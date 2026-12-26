package dev.lumora.social;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.List;

/**
 * Something to tell the player, as a code with arguments: the user interface takes the text from its language files.
 * Codes of the server are listed in {@code lumora-social-server/src/main/resources/lang/de_de.json}; the ones made here
 * start with {@code client.}. {@link #fallback} is shown if the user interface does not know the code (a newer server).
 */
public final class SocialText {
    public static final SocialText NONE = new SocialText("", List.of(), "");

    public final String code;
    public final List<String> args;
    public final String fallback;

    public SocialText(String code, List<String> args, String fallback) {
        this.code = code;
        this.args = List.copyOf(args);
        this.fallback = fallback;
    }

    /** A text of the client itself; the user interface has to know the code ({@code client.<code>}). */
    static SocialText client(String code, String... args) {
        return new SocialText("client." + code, List.of(args), "client." + code);
    }

    /** From {@code code}, {@code args} and the plain text in {@code textKey}, all cleaned. */
    static SocialText read(JsonObject o, String textKey) {
        String code = Js.str(o, "code", "");
        List<String> args = new ArrayList<>();
        JsonElement a = o.get("args");
        if (a instanceof JsonArray l) {
            for (JsonElement e : l) {
                if (args.size() < 8 && e.isJsonPrimitive()) {
                    args.add(Rules.clean(e.getAsString(), 64, false));
                }
            }
        }
        return new SocialText(code.matches("[a-z0-9_.]{1,64}") ? code : "", args, Rules.clean(Js.str(o, textKey, ""), 200, false));
    }

    public boolean isEmpty() {
        return code.isEmpty() && fallback.isEmpty();
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof SocialText t && t.code.equals(code) && t.args.equals(args) && t.fallback.equals(fallback);
    }

    @Override
    public int hashCode() {
        return 31 * (31 * code.hashCode() + args.hashCode()) + fallback.hashCode();
    }

    @Override
    public String toString() {
        return fallback;
    }
}
