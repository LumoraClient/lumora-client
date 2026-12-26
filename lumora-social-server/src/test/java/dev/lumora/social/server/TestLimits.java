package dev.lumora.social.server;

import com.google.gson.JsonObject;
import dev.lumora.social.Js;

import java.io.IOException;

/** Raises how often something may be done, for tests that ask more than a player ever would. */
final class TestLimits {
    private TestLimits() {
    }

    static void raise(SocialApi api) throws IOException {
        for (JsonObject s : Js.list(api.settings(), "settings", x -> x)) {
            String key = Js.str(s, "key", "");
            if (key.startsWith("rate.") || key.startsWith("reports.")) {
                api.changeSetting("0".repeat(32), key, Js.num(s, "max", 0));
            }
        }
    }
}
