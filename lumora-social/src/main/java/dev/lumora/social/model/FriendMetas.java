package dev.lumora.social.model;

import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import dev.lumora.social.Js;
import dev.lumora.social.Rules;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Everything a player sorted: his folders and what he set for friends. The push {@code friend.meta} carries
 * {@code friends} (uuid to {@link FriendMeta}, null = nothing is set any more) and, if they changed, all {@code folders};
 * with {@code full} it replaces what was known.
 */
public final class FriendMetas {
    public static final FriendMetas EMPTY = new FriendMetas(Map.of(), List.of());

    private final Map<String, FriendMeta> friends;
    /** By position, then id. */
    public final List<Folder> folders;

    public FriendMetas(Map<String, FriendMeta> friends, List<Folder> folders) {
        this.friends = Collections.unmodifiableMap(new HashMap<>(friends));
        List<Folder> l = new ArrayList<>(folders);
        l.sort(Comparator.<Folder>comparingInt(f -> f.position).thenComparingInt(f -> f.id));
        this.folders = Collections.unmodifiableList(l);
    }

    /** Never null: {@link FriendMeta#NONE} for a friend without anything. */
    public FriendMeta of(String uuid) {
        FriendMeta m = friends.get(uuid);
        return m == null ? FriendMeta.NONE : m;
    }

    public Folder folder(int id) {
        for (Folder f : folders) {
            if (f.id == id) {
                return f;
            }
        }
        return null;
    }

    /** This after the push {@code o}. */
    public FriendMetas with(JsonObject o) {
        boolean full = Js.bool(o, "full", false);
        Map<String, FriendMeta> now = new HashMap<>(full ? Map.of() : friends);
        JsonObject changed = Js.obj(o, "friends");
        if (changed != null) {
            for (Map.Entry<String, JsonElement> e : changed.entrySet()) {
                String uuid = Rules.uuid(e.getKey());
                if (uuid == null) {
                    continue;
                }
                if (e.getValue().isJsonObject()) {
                    now.put(uuid, now.getOrDefault(uuid, FriendMeta.NONE).with(e.getValue().getAsJsonObject()));
                } else if (e.getValue().isJsonNull()) {
                    now.remove(uuid);
                }
            }
        }
        JsonElement f = o.get("folders");
        return new FriendMetas(now, f != null && f.isJsonArray() ? Js.list(o, "folders", Folder::read) : full ? List.of() : folders);
    }

    /** The push with everything, the first one after {@code welcome}. */
    public JsonObject json() {
        return push(true, friends, folders);
    }

    /** A push; a null value in {@code friends} removes that friend, null {@code folders} are unchanged. */
    public static JsonObject push(boolean full, Map<String, FriendMeta> friends, List<Folder> folders) {
        JsonObject f = new JsonObject();
        friends.forEach((uuid, m) -> f.add(uuid, m == null ? JsonNull.INSTANCE : m.json()));
        Js.Obj o = Js.op("friend.meta").put("friends", f);
        if (full) {
            o.put("full", true);
        }
        return o.put("folders", folders == null ? null : Js.array(folders, Folder::json)).json();
    }
}
