package dev.lumora.client.mixin.perf;

import dev.lumora.core.perf.RenderLimits;
import net.minecraft.client.renderer.WeatherEffectRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

/** Rain and snow only fall up to the radius of the settings; the fading towards the edge moves along. */
@Mixin(WeatherEffectRenderer.class)
public abstract class WeatherMixin {
    @ModifyArg(method = "render(Lnet/minecraft/world/level/Level;Lnet/minecraft/client/renderer/MultiBufferSource;IFLnet/minecraft/world/phys/Vec3;)V",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/WeatherEffectRenderer;collectColumnInstances(Lnet/minecraft/world/level/Level;IFLnet/minecraft/world/phys/Vec3;ILjava/util/List;Ljava/util/List;)V"),
            index = 4)
    private int lumora$columnRadius(int radius) {
        return Math.min(radius, RenderLimits.weatherRadius);
    }

    @ModifyArg(method = "render(Lnet/minecraft/world/level/Level;Lnet/minecraft/client/renderer/MultiBufferSource;IFLnet/minecraft/world/phys/Vec3;)V",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/WeatherEffectRenderer;render(Lnet/minecraft/client/renderer/MultiBufferSource;Lnet/minecraft/world/phys/Vec3;IFLjava/util/List;Ljava/util/List;)V"),
            index = 2)
    private int lumora$fadeRadius(int radius) {
        return Math.min(radius, RenderLimits.weatherRadius);
    }
}
