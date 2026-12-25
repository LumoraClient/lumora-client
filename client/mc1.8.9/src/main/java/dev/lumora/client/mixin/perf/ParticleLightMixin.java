package dev.lumora.client.mixin.perf;

import dev.lumora.core.perf.Particles;
import dev.lumora.core.perf.PerformanceEngine;
import net.minecraft.client.particle.Particle;
import net.minecraft.entity.Entity;
import net.minecraft.world.World;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

/**
 * Particle light: the world is asked once per particle and tick instead of once per frame. A particle only moves in its
 * tick, so the position is the same in between. In this version the lookup is the one of {@link Entity}; particles did not
 * override it, those that brighten the result still do so on top of the remembered value.
 */
@Mixin(Particle.class)
public abstract class ParticleLightMixin extends Entity {
    /** {@link Particles#clock} of the remembered value (0: none yet, the clock starts at 1). */
    @Unique
    private int lumora$lightClock;
    @Unique
    private int lumora$light;

    protected ParticleLightMixin(World world) {
        super(world);
    }

    @Override
    public int getLightmapCoordinates(float tickDelta) {
        if (!PerformanceEngine.particles) {
            return super.getLightmapCoordinates(tickDelta);
        }
        int clock = Particles.clock;
        if (lumora$lightClock != clock) {
            lumora$light = super.getLightmapCoordinates(tickDelta);
            lumora$lightClock = clock;
        }
        return lumora$light;
    }
}
