package dev.lumora.core.cosmetics;

import java.util.Locale;

/**
 * The time of the year a cosmetic or an emote belongs to ({@code "season"}), in the order of the calendar. Both menus list
 * the seasons that have something below their other categories; what has a season stays in its own category as well.
 */
public enum Season {
    NEW_YEAR,
    VALENTINE,
    EASTER,
    SUMMER,
    HALLOWEEN,
    CHRISTMAS;

    public String id() {
        return name().toLowerCase(Locale.ROOT);
    }

    /** The season with this id, {@code null} for none. */
    public static Season of(String name) {
        for (Season s : values()) {
            if (s.id().equalsIgnoreCase(name == null ? "" : name.trim())) {
                return s;
            }
        }
        return null;
    }
}
