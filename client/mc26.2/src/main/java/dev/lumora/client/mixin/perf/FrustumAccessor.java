package dev.lumora.client.mixin.perf;

import net.minecraft.client.renderer.culling.Frustum;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Access to the matrix (projection * view) of Minecraft's culling frustum; it is only read. */
@Mixin(Frustum.class)
public interface FrustumAccessor {
    @Accessor("matrix")
    Matrix4f lumora$matrix();
}
