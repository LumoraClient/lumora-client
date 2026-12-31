package dev.lumora.social.model;

import com.google.gson.JsonObject;
import dev.lumora.social.Js;
import dev.lumora.social.Rules;

/**
 * A server two friends were on at the same time. Only kept while both want that.
 *
 * @param first when they met there for the first time
 */
public record SharedServer(String address, long minutes, long first) {
    public static SharedServer read(JsonObject o) {
        String address = Rules.server(Js.str(o, "address", ""));
        return address == null ? null : new SharedServer(address, Js.num(o, "minutes", 0), Js.num(o, "first", 0));
    }

    public JsonObject json() {
        return Js.obj().put("address", address).put("minutes", minutes).put("first", first).json();
    }
}
