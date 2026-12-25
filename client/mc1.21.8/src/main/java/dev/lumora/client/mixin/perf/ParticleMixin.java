package dev.lumora.client.mixin.perf;

import dev.lumora.client.perf.ParticleView;
import dev.lumora.core.perf.Particles;
import dev.lumora.core.perf.PerformanceEngine;
import dev.lumora.core.perf.ViewFrustum;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.particle.Particle;
import net.minecraft.client.particle.SingleQuadParticle;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.level.BlockAndTintGetter;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * Particle optimization. Light: a particle only moves in its tick, so the light looked up at its position stays the same
 * until {@link Particles#clock} moves on (at the latest one tick after a light change it is looked up again). Only the
 * lookup itself is remembered: particles that brighten it (flames, glow) still do that every frame. View: see
 * {@link ParticleView}, asked by {@link ParticleEngineMixin}.
 */
@Mixin(Particle.class)
public abstract class ParticleMixin implements ParticleView {
    /** {@link Particles#clock} of the remembered light; 0 = none yet (the clock starts at 1). */
    @Unique
    private int lumora$lightClock;
    @Unique
    private int lumora$light;
    /** 0 = not known yet, 1 = one quad, may be skipped, 2 = always drawn. */
    @Unique
    private byte lumora$quad;

    @Shadow
    protected double xo;
    @Shadow
    protected double yo;
    @Shadow
    protected double zo;
    @Shadow
    protected double x;
    @Shadow
    protected double y;
    @Shadow
    protected double z;

    /** {@link BlockPos#ZERO} itself (never returned by {@code containing}) tells the two calls below: remembered. */
    @Redirect(method = "getLightColor", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/core/BlockPos;containing(DDD)Lnet/minecraft/core/BlockPos;"))
    private BlockPos lumora$lightPos(double px, double py, double pz) {
        return PerformanceEngine.particles && lumora$lightClock == Particles.clock ? BlockPos.ZERO : BlockPos.containing(px, py, pz);
    }

    @Redirect(method = "getLightColor", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/multiplayer/ClientLevel;hasChunkAt(Lnet/minecraft/core/BlockPos;)Z"))
    private boolean lumora$lightLoaded(ClientLevel level, BlockPos pos) {
        return pos == BlockPos.ZERO || level.hasChunkAt(pos);
    }

    @Redirect(method = "getLightColor", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/LevelRenderer;getLightColor(Lnet/minecraft/world/level/BlockAndTintGetter;Lnet/minecraft/core/BlockPos;)I"))
    private int lumora$lightLookup(BlockAndTintGetter level, BlockPos pos) {
        if (pos == BlockPos.ZERO) {
            return lumora$light;
        }
        int light = LevelRenderer.getLightColor(level, pos);
        lumora$light = light;
        lumora$lightClock = Particles.clock;
        return light;
    }

    @Override
    public boolean lumora$inView(float partialTick) {
        byte quad = lumora$quad;
        if (quad == 0) {
            // particles of other mods may draw anything around their position
            quad = (Object) this instanceof SingleQuadParticle && getClass().getName().startsWith("net.minecraft.") ? (byte) 1 : 2;
            lumora$quad = quad;
        }
        if (quad != 1) {
            return true;
        }
        // half the diagonal of the quad: covers it in every rotation (the size is negative in the first frame of a flash)
        double radius = Math.abs(((SingleQuadParticle) (Object) this).getQuadSize(partialTick)) * 1.4143 + 0.05;
        return ViewFrustum.sphere(Mth.lerp((double) partialTick, xo, x), Mth.lerp((double) partialTick, yo, y),
                Mth.lerp((double) partialTick, zo, z), radius);
    }
}
