package dev.lumora.client.mixin.perf;

import dev.lumora.client.perf.ParticleView;
import dev.lumora.core.perf.Particles;
import dev.lumora.core.perf.PerformanceEngine;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.particle.Particle;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.core.BlockPos;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;

/**
 * Particle light: Minecraft looks up chunk, sky light and block light of every particle in every frame, although a
 * particle only moves in its tick. The result is remembered in the particle until the next particle tick. Only the base
 * lookup is replaced, so particles that brighten it (flames, portals, glow) or do not use it stay exactly right.
 */
@Mixin(Particle.class)
public abstract class ParticleMixin implements ParticleView {
    @Shadow
    @Final
    protected ClientLevel level;
    @Shadow
    protected double x;
    @Shadow
    protected double y;
    @Shadow
    protected double z;
    @Unique
    private int lumora$light;
    /** {@link Particles#clock} when the light was looked up; 0 = never (the clock starts at 1). */
    @Unique
    private int lumora$lightClock;

    /**
     * @author Lumora
     * @reason remembers the result until the next particle tick; an injection would allocate a callback object for
     * every particle in every frame
     */
    @Overwrite
    protected int getLightColor(float partialTick) {
        boolean keep = PerformanceEngine.particles;
        if (keep && lumora$lightClock == Particles.clock) {
            return lumora$light;
        }
        BlockPos pos = BlockPos.containing(this.x, this.y, this.z);
        int light = this.level.hasChunkAt(pos) ? LevelRenderer.getLightColor(this.level, pos) : 0;
        if (keep) {
            lumora$light = light;
            lumora$lightClock = Particles.clock;
        }
        return light;
    }
}
