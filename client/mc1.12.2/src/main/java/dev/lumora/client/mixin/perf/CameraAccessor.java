package dev.lumora.client.mixin.perf;

import net.minecraft.client.render.Camera;
import net.minecraft.util.math.Vec3d;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Where the camera of this frame really is, relative to the feet of the camera entity (computed once by Minecraft). */
@Mixin(Camera.class)
public interface CameraAccessor {
    @Accessor("position")
    static Vec3d lumora$position() {
        throw new AssertionError();
    }
}
