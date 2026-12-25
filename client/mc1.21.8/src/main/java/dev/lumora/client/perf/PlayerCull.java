package dev.lumora.client.perf;

/** Added to every client player by a mixin: what the player culling remembers from one step to the next. */
public interface PlayerCull {
    /** {@link FrameCounter} number of the frame in which only the name tag is drawn. */
    int lumora$nameFrame();

    void lumora$nameFrame(int frame);

    /** Whether the player had a Lumora elytra trail when it was last drawn (trails reach far out of its box). */
    boolean lumora$trailing();

    void lumora$trailing(boolean trailing);
}
