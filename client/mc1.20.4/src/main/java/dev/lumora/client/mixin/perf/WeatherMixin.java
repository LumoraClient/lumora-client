package dev.lumora.client.mixin.perf;

import dev.lumora.core.perf.RenderLimits;
import net.minecraft.client.renderer.LevelRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.Constant;
import org.spongepowered.asm.mixin.injection.ModifyConstant;

/** Rain and snow only fall up to the radius of the settings; the fading towards the edge moves along. */
@Mixin(LevelRenderer.class)
public abstract class WeatherMixin {
    @ModifyConstant(method = "renderSnowAndRain", constant = {@Constant(intValue = 5), @Constant(intValue = 10)}, require = 2)
    private int lumora$weatherRadius(int radius) {
        return Math.min(radius, RenderLimits.weatherRadius);
    }
}
