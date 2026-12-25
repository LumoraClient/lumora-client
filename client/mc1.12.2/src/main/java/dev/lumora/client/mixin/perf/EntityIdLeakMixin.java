package dev.lumora.client.mixin.perf;

import net.minecraft.client.world.ClientWorld;
import net.minecraft.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Memory leak of Minecraft: an entity's hash code is its id, but this method puts the entity into a hash set before it
 * gives it the id of the server. Other players (the only ones that come here without their id) are then never found again
 * when they are removed, and every player ever seen stayed in memory until the world was left. The id comes first now.
 */
@Mixin(ClientWorld.class)
public abstract class EntityIdLeakMixin {
    @Inject(method = "addEntity(ILnet/minecraft/entity/Entity;)V",
            at = @At(value = "INVOKE", target = "Ljava/util/Set;add(Ljava/lang/Object;)Z", ordinal = 0, remap = false))
    private void lumora$idFirst(int id, Entity entity, CallbackInfo ci) {
        entity.setEntityId(id);
    }
}
