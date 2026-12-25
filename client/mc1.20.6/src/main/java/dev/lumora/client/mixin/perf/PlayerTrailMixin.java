package dev.lumora.client.mixin.perf;

import dev.lumora.client.perf.TrailOwner;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

/** How long a player still has an elytra trail (it is drawn with the player, so the player must not be skipped). */
@Mixin(Player.class)
public abstract class PlayerTrailMixin implements TrailOwner {
    @Unique
    private long lumora$trailEnd;

    @Override
    public long lumora$trailUntil() {
        return lumora$trailEnd;
    }

    @Override
    public void lumora$trailUntil(long millis) {
        lumora$trailEnd = millis;
    }
}
