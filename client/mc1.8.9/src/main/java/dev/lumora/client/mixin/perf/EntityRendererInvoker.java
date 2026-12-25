package dev.lumora.client.mixin.perf;

import net.minecraft.client.render.entity.EntityRenderer;
import net.minecraft.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/** The name tag part of an entity renderer: what {@code EntityRenderer.render} does, with all rules of the subclass. */
@Mixin(EntityRenderer.class)
public interface EntityRendererInvoker {
    @Invoker("method_10208")
    void lumora$renderName(Entity entity, double x, double y, double z);
}
