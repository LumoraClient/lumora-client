package dev.lumora.client.mixin.perf;

import net.minecraft.client.render.BaseFrustum;
import net.minecraft.client.render.CullingCameraView;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** The matrices and the position of Minecraft's own view frustum of the frame (read from OpenGL once by Minecraft). */
@Mixin(CullingCameraView.class)
public interface CullingCameraViewAccessor {
    @Accessor("clipper")
    BaseFrustum lumora$frustum();

    @Accessor("x")
    double lumora$x();

    @Accessor("y")
    double lumora$y();

    @Accessor("z")
    double lumora$z();
}
