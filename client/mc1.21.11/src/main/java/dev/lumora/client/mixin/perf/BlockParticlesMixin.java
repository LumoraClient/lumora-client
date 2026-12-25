package dev.lumora.client.mixin.perf;

import dev.lumora.core.perf.ParticleKind;
import dev.lumora.core.perf.RenderLimits;
import net.minecraft.client.multiplayer.ClientLevel;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Hidden block particles: those of breaking and hitting a block are created by the world itself, without their type. */
@Mixin(ClientLevel.class)
public abstract class BlockParticlesMixin {
    @Inject(method = {"addDestroyBlockEffect", "addBreakingBlockEffect"}, at = @At("HEAD"), cancellable = true)
    private void lumora$hiddenBlocks(CallbackInfo ci) {
        if (RenderLimits.hides(ParticleKind.BLOCK)) {
            ci.cancel();
        }
    }
}
