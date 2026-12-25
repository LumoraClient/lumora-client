package dev.lumora.client.mixin.perf;

import dev.lumora.client.perf.PlayerCull;
import net.minecraft.client.player.AbstractClientPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

/** Fields of the player culling on every client player (render thread only). */
@Mixin(AbstractClientPlayer.class)
public abstract class PlayerCullMixin implements PlayerCull {
    @Unique
    private int lumora$nameFrame;
    @Unique
    private boolean lumora$trailing;

    @Override
    public int lumora$nameFrame() {
        return lumora$nameFrame;
    }

    @Override
    public void lumora$nameFrame(int frame) {
        lumora$nameFrame = frame;
    }

    @Override
    public boolean lumora$trailing() {
        return lumora$trailing;
    }

    @Override
    public void lumora$trailing(boolean trailing) {
        lumora$trailing = trailing;
    }
}
