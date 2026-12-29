package dev.lumora.core.cosmetics;

/** Whether players perform an emote together ({@link EmoteGroups}). */
public enum SyncType {
    NONE(0),
    /** Any number of players: whoever starts the same emote nearby moves in time with the others. */
    GROUP(10),
    /** Two players with a part each: the first one waits, the second one joins, then both parts start together. */
    PARTNER(3);

    /** How close players have to be to join (blocks). */
    public final double range;

    SyncType(double range) {
        this.range = range;
    }
}
