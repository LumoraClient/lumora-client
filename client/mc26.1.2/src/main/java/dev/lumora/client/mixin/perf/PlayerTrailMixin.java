package dev.lumora.client.mixin.perf;

import dev.lumora.client.perf.TrailOwner;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

/** Remembers on a player whether it still had an elytra trail (see ElytraTrails): the trail is seen far away from the player. */
@Mixin(Player.class)
public abstract class PlayerTrailMixin implements TrailOwner {
    @Unique
    private boolean lumora$trailing;

    @Override
    public boolean lumora$trailing() {
        return lumora$trailing;
    }

    @Override
    public void lumora$trailing(boolean trailing) {
        lumora$trailing = trailing;
    }
}
