package dev.lumora.social.model;

import com.google.gson.JsonObject;
import dev.lumora.social.Js;
import dev.lumora.social.Rules;

/**
 * What a player wrote about himself. {@code emoji} is a gemoji name or empty, {@code until} the end in epoch
 * milliseconds, 0 if it stays.
 */
public final class StatusText {
    public final String text;
    public final String emoji;
    public final long until;

    public StatusText(String text, String emoji, long until) {
        this.text = Rules.clean(text, Rules.STATUS_TEXT_MAX, false);
        this.emoji = Rules.emoji(emoji);
        this.until = Math.max(0, until);
    }

    public boolean isEmpty() {
        return text.isEmpty() && emoji.isEmpty();
    }

    /** Whether there is something to show at {@code now}. */
    public boolean visible(long now) {
        return !isEmpty() && (until == 0 || until > now);
    }

    /** Null without a text and an emoji. */
    public static StatusText read(JsonObject o) {
        if (o == null) {
            return null;
        }
        StatusText s = new StatusText(Js.str(o, "text", ""), Js.str(o, "emoji", ""), Js.num(o, "until", 0));
        return s.isEmpty() ? null : s;
    }

    public JsonObject json() {
        return Js.obj().put("text", text).put("emoji", emoji).put("until", until).json();
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof StatusText s && s.text.equals(text) && s.emoji.equals(emoji) && s.until == until;
    }

    @Override
    public int hashCode() {
        return text.hashCode() * 31 + emoji.hashCode();
    }
}
