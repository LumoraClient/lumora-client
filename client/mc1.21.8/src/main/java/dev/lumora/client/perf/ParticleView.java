package dev.lumora.client.perf;

/** Added to every particle by a mixin: whether its quad can be on the screen in this frame. */
public interface ParticleView {
    /** Always true for particles that are not a single quad of Minecraft's size and place (own drawing, other mods). */
    boolean lumora$inView(float partialTick);
}
