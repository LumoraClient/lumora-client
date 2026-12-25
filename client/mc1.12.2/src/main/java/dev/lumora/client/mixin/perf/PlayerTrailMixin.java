package dev.lumora.client.mixin.perf;

import dev.lumora.client.perf.TrailOwner;
import net.minecraft.entity.player.PlayerEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

/** Remembers whether a player still has an elytra trail: it is drawn with the player, who must not be skipped then. */
@Mixin(PlayerEntity.class)
public abstract class PlayerTrailMixin implements TrailOwner {
    @Unique
    private boolean lumora$trail;

    @Override
    public boolean lumora$trailing() {
        return lumora$trail;
    }

    @Override
    public void lumora$trailing(boolean trailing) {
        lumora$trail = trailing;
    }
}
