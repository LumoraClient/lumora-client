package dev.lumora.client.mixin.perf;

import dev.lumora.client.perf.ParticleRules;
import dev.lumora.client.perf.ParticleView;
import dev.lumora.core.perf.Particles;
import dev.lumora.core.perf.PerformanceEngine;
import net.minecraft.client.particle.Particle;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * Particle light: the world is asked once per particle and tick instead of once per frame. A particle only moves in its
 * tick, so the position is the same in between. Only the base lookup is remembered: particles that brighten the result
 * still do so on top of it. Also answers whether the particle is in the view.
 */
@Mixin(Particle.class)
public abstract class ParticleMixin implements ParticleView {
    /** Last position. */
    @Shadow
    protected double field_13425;
    @Shadow
    protected double field_13426;
    @Shadow
    protected double field_13427;
    /** Position. */
    @Shadow
    protected double field_13428;
    @Shadow
    protected double field_13429;
    @Shadow
    protected double field_13430;
    @Shadow
    protected float scale;

    /** {@link Particles#clock} of the remembered value (0: none yet, the clock starts at 1). */
    @Unique
    private int lumora$lightClock;
    @Unique
    private int lumora$light;

    @Override
    public boolean lumora$visible(float tickDelta) {
        return ParticleRules.visible((Particle) (Object) this, field_13425 + (field_13428 - field_13425) * tickDelta,
                field_13426 + (field_13429 - field_13426) * tickDelta, field_13427 + (field_13430 - field_13427) * tickDelta, scale);
    }

    /** First half of the lookup (is the chunk loaded, otherwise dark): brings the remembered value up to date. */
    @Redirect(method = "method_12243", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/World;blockExists(Lnet/minecraft/util/math/BlockPos;)Z"))
    private boolean lumora$updateLight(World world, BlockPos pos) {
        if (!PerformanceEngine.particles) {
            return world.blockExists(pos);
        }
        int clock = Particles.clock;
        if (lumora$lightClock != clock) {
            lumora$light = world.blockExists(pos) ? world.getLight(pos, 0) : 0;
            lumora$lightClock = clock;
        }
        return true;
    }

    /** Second half: the remembered value. Two redirects instead of an injector, which would allocate for every particle. */
    @Redirect(method = "method_12243", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/World;getLight(Lnet/minecraft/util/math/BlockPos;I)I"))
    private int lumora$rememberedLight(World world, BlockPos pos, int minBlockLight) {
        return PerformanceEngine.particles ? lumora$light : world.getLight(pos, minBlockLight);
    }
}
