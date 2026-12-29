package dev.lumora.social.e2ee;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;

/**
 * The signed device list of a player as the server sends it, still unchecked: only the library can say what it is worth.
 *
 * @param blocked IDs of listed devices the server no longer lets in, 16 bytes each
 */
public record IdentityData(byte[] list, byte[] sig, byte[] blocked) {
    /** The longest list there can be has eight devices (654 bytes). */
    private static final int LIST_MAX = 1024;
    /** As many as the library takes: a few removed ones may still be named. */
    private static final int BLOCKED_MAX = 64;

    /** Null for anything that has not exactly this form. */
    static IdentityData read(JsonElement e) {
        if (e == null || !e.isJsonObject()) {
            return null;
        }
        JsonObject o = e.getAsJsonObject();
        byte[] list = base64(o.get("list"), LIST_MAX);
        byte[] sig = base64(o.get("sig"), 64);
        JsonElement b = o.get("blocked");
        if (list == null || list.length == 0 || sig == null || sig.length != 64 || b == null || !b.isJsonArray()
                || b.getAsJsonArray().size() > BLOCKED_MAX) {
            return null;
        }
        StringBuilder ids = new StringBuilder();
        for (JsonElement id : b.getAsJsonArray()) {
            if (!id.isJsonPrimitive() || !id.getAsString().matches("[0-9a-f]{32}")) {
                return null;
            }
            ids.append(id.getAsString());
        }
        return new IdentityData(list, sig, HexFormat.of().parseHex(ids));
    }

    /** Whether this device (32 hex digits) is in the list and not blocked. Only worth something after the library checked it. */
    boolean admits(String device) {
        byte[] id = HexFormat.of().parseHex(device);
        for (int i = 0; i + id.length <= blocked.length; i += id.length) {
            if (Arrays.equals(blocked, i, i + id.length, id, 0, id.length)) {
                return false;
            }
        }
        // version, account, generation, identity, number, time, count; then for each device its ID, PC, kind, key, since
        int head = 1 + 16 + 4 + 32 + 8 + 8 + 1;
        int entry = 16 + 16 + 1 + 32 + 8;
        if (list.length < head || list.length != head + entry * list[head - 1]) {
            return false;
        }
        for (int i = head; i < list.length; i += entry) {
            if (Arrays.equals(list, i, i + id.length, id, 0, id.length)) {
                return true;
            }
        }
        return false;
    }

    /** At most {@code max} bytes of the standard alphabet with padding, written the one right way; else null. */
    static byte[] base64(JsonElement e, int max) {
        if (e == null || !e.isJsonPrimitive() || !e.getAsJsonPrimitive().isString()) {
            return null;
        }
        String s = e.getAsString();
        if (s.length() > (max + 2) / 3 * 4) {
            return null;
        }
        try {
            byte[] b = Base64.getDecoder().decode(s);
            return b.length <= max && Base64.getEncoder().encodeToString(b).equals(s) ? b : null;
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }
}
