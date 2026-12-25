package dev.lumora.client.perf;

/** Added to Minecraft's players: until when a Lumora elytra trail of this player can still be in the air. */
public interface TrailOwner {
    /** Longest trail (6 seconds) plus some reserve, in ticks. */
    int TRAIL_TICKS = 130;

    /** Value of the player's {@code tickCount} up to which it has a trail (0 = never had one). */
    int lumora$trailUntil();

    void lumora$trailUntil(int tick);
}
