package dev.lumora.client.perf;

import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.world.entity.Entity;

/** Added to Minecraft's entity renderers: draws the name tag of an entity and nothing else of it. */
public interface NameTagOnly {
    void lumora$nameTag(Entity entity, PoseStack pose, MultiBufferSource buffers, int light, float partialTick);
}
