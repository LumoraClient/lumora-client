package dev.lumora.client.perf;

/** Added to Minecraft's particles: whether one is certainly outside the view of the current frame. */
public interface ParticleView {
    /** False for every particle whose size is not known (own drawing such as item pickup or the elder guardian). */
    default boolean lumora$outside(float partialTick) {
        return false;
    }
}
