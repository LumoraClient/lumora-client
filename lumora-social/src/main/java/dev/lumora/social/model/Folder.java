package dev.lumora.social.model;

import com.google.gson.JsonObject;
import dev.lumora.social.Js;
import dev.lumora.social.Rules;

/**
 * A folder for friends, seen only by its owner. The server knows no name: that stays on the computer of the player
 * ({@code LocalNotes}). {@code id} is a small number that counts up per account, {@code color} 0 if there is none.
 */
public final class Folder {
    public final int id;
    public final int position;
    public final int color;
    public final String icon;

    public Folder(int id, int position, int color, String icon) {
        this.id = id;
        this.position = Rules.position(position);
        this.color = Rules.markColor(color);
        this.icon = Rules.icon(icon);
    }

    /** Null without a valid id. */
    public static Folder read(JsonObject o) {
        int id = id(Js.num(o, "id", 0));
        return id == 0 ? null : new Folder(id, Rules.position(Js.num(o, "position", 0)), Rules.markColor(Js.num(o, "color", 0)),
                Js.str(o, "icon", ""));
    }

    /** A valid folder id, else 0. */
    public static int id(long id) {
        return id > 0 && id <= Integer.MAX_VALUE ? (int) id : 0;
    }

    public JsonObject json() {
        return Js.obj().put("id", id).put("position", position).put("color", color).put("icon", icon).json();
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof Folder f && f.id == id && f.position == position && f.color == color && f.icon.equals(icon);
    }

    @Override
    public int hashCode() {
        return id;
    }
}
