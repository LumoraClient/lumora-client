package dev.lumora.social.model;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import dev.lumora.social.Js;
import dev.lumora.social.Rules;

import java.util.ArrayList;
import java.util.List;

/**
 * How a player sorted one friend; nobody else sees it. The position counts for every view, {@code color} is 0 if there is
 * none, {@code folders} are ids of {@link Folder}s.
 */
public final class FriendMeta {
    public static final FriendMeta NONE = new FriendMeta(false, false, 0, 0, List.of());

    public final boolean favorite;
    public final boolean pinned;
    public final int position;
    public final int color;
    public final List<Integer> folders;

    public FriendMeta(boolean favorite, boolean pinned, int position, int color, List<Integer> folders) {
        this.favorite = favorite;
        this.pinned = pinned;
        this.position = Rules.position(position);
        this.color = Rules.markColor(color);
        this.folders = List.copyOf(folders);
    }

    /** This with the fields of {@code o}; a missing or mistyped one stays as it is. */
    public FriendMeta with(JsonObject o) {
        JsonElement f = o.get("folders");
        return new FriendMeta(Js.bool(o, "favorite", favorite), Js.bool(o, "pinned", pinned), Rules.position(Js.num(o, "position", position)),
                Rules.markColor(Js.num(o, "color", color)), f != null && f.isJsonArray() ? ids(f.getAsJsonArray()) : folders);
    }

    private static List<Integer> ids(JsonArray a) {
        List<Integer> out = new ArrayList<>();
        for (JsonElement e : a) {
            int id = 0;
            if (e.isJsonPrimitive() && e.getAsJsonPrimitive().isNumber()) {
                try {
                    id = Folder.id(e.getAsLong());
                } catch (NumberFormatException notWhole) {
                    continue;
                }
            }
            if (id != 0 && !out.contains(id) && out.size() < Rules.FOLDERS_MAX) {
                out.add(id);
            }
        }
        return out;
    }

    /** Without the folder {@code id} (it was deleted). */
    public FriendMeta withoutFolder(int id) {
        if (!folders.contains(id)) {
            return this;
        }
        List<Integer> left = new ArrayList<>(folders);
        left.remove(Integer.valueOf(id));
        return new FriendMeta(favorite, pinned, position, color, left);
    }

    public FriendMeta withPosition(int p) {
        return new FriendMeta(favorite, pinned, p, color, folders);
    }

    /** The fields in which {@code to} differs from this. */
    public JsonObject changes(FriendMeta to) {
        JsonObject o = new JsonObject();
        JsonObject before = json();
        to.json().entrySet().forEach(e -> {
            if (!e.getValue().equals(before.get(e.getKey()))) {
                o.add(e.getKey(), e.getValue());
            }
        });
        return o;
    }

    /** Whether nothing is set, so that nothing has to be stored. */
    public boolean isEmpty() {
        return equals(NONE);
    }

    /** All fields. */
    public JsonObject json() {
        JsonArray f = new JsonArray();
        folders.forEach(id -> f.add(new JsonPrimitive(id)));
        return Js.obj().put("favorite", favorite).put("pinned", pinned).put("position", position).put("color", color)
                .put("folders", f).json();
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof FriendMeta m && m.favorite == favorite && m.pinned == pinned && m.position == position && m.color == color
                && m.folders.equals(folders);
    }

    @Override
    public int hashCode() {
        return position * 31 + color + (favorite ? 1 : 0) + folders.hashCode();
    }
}
