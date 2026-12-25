package dev.lumora.client.mixin.perf;

import dev.lumora.client.perf.ParticleRules;
import dev.lumora.core.perf.ParticleKind;
import dev.lumora.core.perf.Particles;
import dev.lumora.core.perf.PerformanceEngine;
import dev.lumora.core.perf.RenderLimits;
import dev.lumora.core.perf.ViewFrustum;
import net.minecraft.block.BlockState;
import net.minecraft.client.particle.FireworksSparkParticle;
import net.minecraft.client.particle.Particle;
import net.minecraft.client.particle.ParticleManager;
import net.minecraft.client.render.BufferBuilder;
import net.minecraft.entity.Entity;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.world.World;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.List;

/**
 * Particles: those outside the view are not drawn, dead ones are removed in one pass (Minecraft searches the list of dead
 * particles for every living one), and the limits of the module (number, hidden groups). Particles with their own drawing
 * (layer 3: large explosions, footsteps, picked up items, the elder guardian) go through another method and are never skipped.
 */
@Mixin(ParticleManager.class)
public abstract class ParticleManagerMixin {
    @Shadow
    private List<Particle>[][] particles;

    @Shadow
    protected abstract void tickParticle(Particle particle);

    @Redirect(method = "renderParticles", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/particle/Particle;draw(Lnet/minecraft/client/render/BufferBuilder;Lnet/minecraft/entity/Entity;FFFFFF)V"))
    private void lumora$drawVisible(Particle particle, BufferBuilder buffer, Entity camera, float tickDelta, float rotationX, float rotationXZ,
                                    float rotationZ, float rotationYZ, float rotationXY) {
        if (PerformanceEngine.particles && ViewFrustum.isSet()
                && !ParticleRules.visible(particle, ((ParticleAccessor) particle).lumora$scale(), tickDelta)) {
            return;
        }
        particle.draw(buffer, camera, tickDelta, rotationX, rotationXZ, rotationZ, rotationYZ, rotationXY);
    }

    @Inject(method = "tick", at = @At("HEAD"))
    private void lumora$tickStart(CallbackInfo ci) {
        Particles.clock++;
    }

    @Inject(method = "tick", at = @At("RETURN"))
    private void lumora$tickEnd(CallbackInfo ci) {
        int total = 0;
        for (List<Particle>[] layer : particles) {
            for (List<Particle> list : layer) {
                total += list.size();
            }
        }
        Particles.ticked(total);
    }

    @Inject(method = "setWorld", at = @At("RETURN"))
    private void lumora$cleared(World world, CallbackInfo ci) {
        Particles.ticked(0);
    }

    /** Ticks exactly like Minecraft (particles may be added or moved to another list meanwhile), then removes the dead ones. */
    @Inject(method = "updateLayer(Ljava/util/List;)V", at = @At("HEAD"), cancellable = true)
    private void lumora$updateLayer(List<Particle> list, CallbackInfo ci) {
        if (!PerformanceEngine.particles) {
            return;
        }
        ci.cancel();
        boolean dead = false;
        for (int i = 0; i < list.size(); i++) {
            Particle particle = list.get(i);
            tickParticle(particle);
            dead |= particle.removed;
        }
        if (dead) {
            ParticleRules.removeDead(list);
        }
    }

    /** Every new particle. The invisible carrier of a firework stays (it plays the sounds), its sparks are limited. */
    @Inject(method = "addParticle(Lnet/minecraft/client/particle/Particle;)V", at = @At("HEAD"), cancellable = true)
    private void lumora$limit(Particle particle, CallbackInfo ci) {
        if (RenderLimits.hidesAny() && ParticleRules.hides(particle)
                || !Particles.accept() && !(particle instanceof FireworksSparkParticle.FireworkParticle)) {
            ci.cancel();
        }
    }

    /** Hidden groups by type: the callers already cope with null (unknown type, reduced particles). */
    @Inject(method = "addParticle(IDDDDDD[I)Lnet/minecraft/client/particle/Particle;", at = @At("HEAD"), cancellable = true)
    private void lumora$hiddenType(int id, double x, double y, double z, double velocityX, double velocityY, double velocityZ, int[] args,
                                   CallbackInfoReturnable<Particle> cir) {
        if (RenderLimits.hidesAny() && ParticleRules.hides(id)) {
            cir.setReturnValue(null);
        }
    }

    @Inject(method = "addBlockBreakParticles", at = @At("HEAD"), cancellable = true)
    private void lumora$hiddenBreak(BlockPos pos, BlockState state, CallbackInfo ci) {
        if (lumora$blocksHidden()) {
            ci.cancel();
        }
    }

    @Inject(method = "addBlockBreakingParticles", at = @At("HEAD"), cancellable = true)
    private void lumora$hiddenBreaking(BlockPos pos, Direction side, CallbackInfo ci) {
        if (lumora$blocksHidden()) {
            ci.cancel();
        }
    }

    @Unique
    private static boolean lumora$blocksHidden() {
        return RenderLimits.hidesAny() && RenderLimits.hides(ParticleKind.BLOCK);
    }
}
