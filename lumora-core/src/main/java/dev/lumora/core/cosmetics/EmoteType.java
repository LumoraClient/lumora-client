package dev.lumora.core.cosmetics;

import java.util.Locale;

/** What kind of emote it is; every emote is exactly one of these. */
public enum EmoteType {
    /** The player stands still: walking or jumping ends the emote. */
    STATIONARY,
    /** The emote goes on while the player walks, runs and jumps. */
    TRAVEL,
    /** Two players with a part each: the first one waits, the second one joins, then both start together. */
    SYNCED;

    public String id() {
        return name().toLowerCase(Locale.ROOT);
    }
}
