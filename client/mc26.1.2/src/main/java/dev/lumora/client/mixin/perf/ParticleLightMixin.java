package dev.lumora.client.mixin.perf;

import dev.lumora.core.perf.Particles;
import dev.lumora.core.perf.PerformanceEngine;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.particle.Particle;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.BlockAndLightGetter;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * The light of a particle is looked up once per tick instead of once per frame: Minecraft takes it at the position of
 * the last tick, which only changes with the next one. Only the lookup itself is kept, subclasses that brighten it still
 * do so every frame. A null position stands for "already known" on the way through the method, so nothing is allocated.
 */
@Mixin(Particle.class)
public abstract class ParticleLightMixin {
    @Unique
    private int lumora$light;
    /** {@link Particles#clock} when the light was looked up; 0 (new particle) is never current. */
    @Unique
    private int lumora$lightClock;

    @Redirect(method = "getLightCoords", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/core/BlockPos;containing(DDD)Lnet/minecraft/core/BlockPos;"))
    private BlockPos lumora$known(double x, double y, double z) {
        return PerformanceEngine.particles && lumora$lightClock == Particles.clock ? null : BlockPos.containing(x, y, z);
    }

    @Redirect(method = "getLightCoords", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/multiplayer/ClientLevel;hasChunkAt(Lnet/minecraft/core/BlockPos;)Z"))
    private boolean lumora$loaded(ClientLevel level, BlockPos pos) {
        return pos == null || level.hasChunkAt(pos);
    }

    @Redirect(method = "getLightCoords", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/LevelRenderer;getLightCoords(Lnet/minecraft/world/level/BlockAndLightGetter;Lnet/minecraft/core/BlockPos;)I"))
    private int lumora$lookUp(BlockAndLightGetter level, BlockPos pos) {
        if (pos == null) {
            return lumora$light;
        }
        int light = LevelRenderer.getLightCoords(level, pos);
        lumora$light = light;
        lumora$lightClock = Particles.clock;
        return light;
    }
}
