package dev.lumora.client.mixin.perf;

import dev.lumora.core.perf.Particles;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * End of every client tick: the light the particles remembered is looked up again. The
 * particle engine moves its clock itself, but it does not tick while the world is frozen ({@code /tick freeze}), when
 * light can still change.
 */
@Mixin(Minecraft.class)
public abstract class ClientTickMixin {
    @Inject(method = "tick", at = @At("RETURN"))
    private void lumora$forget(CallbackInfo ci) {
        Particles.clock++;
    }
}
