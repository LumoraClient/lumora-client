package dev.lumora.social.model;

/**
 * Lumora's own rank of an account, given by the Lumora server only (its {@code users.role}). Not to be confused with
 * the roles of a group ({@link Role}). The names shown to the user are in the language files ({@code lumora.rank.*}).
 */
public enum Rank {
    /** No special rank; never shown. */
    USER("user", 0xFFFFFF, "circle"),
    LAC_PLUS("lac_plus", 0x3DD68C, "bolt"),
    GREMIUM("gremium", 0x8B5CF6, "gem"),
    TEAM("team", 0xF2555A, "shield"),
    FOUNDER("founder", 0xF5B342, "crown");

    /** The value on the server and in messages. */
    public final String id;
    /** RGB color of the rank, the same in game and launcher. */
    public final int color;
    /** Symbol of the rank, one of {@link dev.lumora.social.Rules#ICONS}. */
    public final String icon;

    Rank(String id, int color, String icon) {
        this.id = id;
        this.color = color;
        this.icon = icon;
    }

    /** The rank for a server value; missing or unknown ones (a newer server) are {@link #USER}. */
    public static Rank of(String id) {
        for (Rank r : values()) {
            if (r.id.equals(id)) {
                return r;
            }
        }
        return USER;
    }

    /** Whether there is something to show. */
    public boolean shown() {
        return this != USER;
    }
}
