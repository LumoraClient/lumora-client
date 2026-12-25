package dev.lumora.client.perf;

/** Added to Minecraft's players: until when a Lumora elytra trail of this player can still be in the air. */
public interface TrailOwner {
    /** Longest trail (6 seconds) plus some reserve, in milliseconds. */
    long TRAIL_MILLIS = 6500;

    /** Time ({@link System#currentTimeMillis}) up to which the player has a trail, 0 = never had one. */
    long lumora$trailUntil();

    void lumora$trailUntil(long millis);
}
