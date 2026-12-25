package dev.lumora.client.perf;

/** Added to Minecraft's particles, whose position and size are not public. */
public interface ParticleView {
    /** Whether a part of the particle can be on the screen; ask only while the view frustum is set. */
    boolean lumora$visible(float tickDelta);
}
