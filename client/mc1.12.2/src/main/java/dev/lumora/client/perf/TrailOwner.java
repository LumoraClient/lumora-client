package dev.lumora.client.perf;

/** On players: whether a Lumora elytra trail was still in the air when the player was drawn last. */
public interface TrailOwner {
    boolean lumora$trailing();

    void lumora$trailing(boolean trailing);
}
