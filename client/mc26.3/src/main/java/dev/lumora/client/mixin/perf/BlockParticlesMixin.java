package dev.lumora.client.mixin.perf;

import dev.lumora.core.perf.ParticleKind;
import dev.lumora.core.perf.RenderLimits;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Hidden block particles: breaking and hitting a block creates them directly, not by type (sounds are not affected). */
@Mixin(ClientLevel.class)
public abstract class BlockParticlesMixin {
    @Inject(method = "addDestroyBlockEffect", at = @At("HEAD"), cancellable = true)
    private void lumora$destroy(BlockPos pos, BlockState state, CallbackInfo ci) {
        if (RenderLimits.hides(ParticleKind.BLOCK)) {
            ci.cancel();
        }
    }

    @Inject(method = "addBreakingParticles", at = @At("HEAD"), cancellable = true)
    private void lumora$hit(BlockPos pos, Direction direction, BlockState state, CallbackInfo ci) {
        if (RenderLimits.hides(ParticleKind.BLOCK)) {
            ci.cancel();
        }
    }
}
