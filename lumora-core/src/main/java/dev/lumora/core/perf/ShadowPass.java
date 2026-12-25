package dev.lumora.core.perf;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;

/**
 * Shader mods (Iris, Oculus) draw the world a second time from the sun to get its shadows. What the player cannot see
 * still throws a shadow into the picture, so nothing may be skipped there. Asked through the public API of Iris
 * ({@code IrisApi.isRenderingShadowPass}); without such a mod the answer is a constant.
 */
public final class ShadowPass {
    private static final MethodHandle ACTIVE = find("net.irisshaders.iris.api.v0.IrisApi", ShadowPass.class.getClassLoader());

    private ShadowPass() {
    }

    /** Whether the shadows of a shader pack are being drawn right now (render thread). */
    public static boolean active() {
        if (ACTIVE == null) {
            return false;
        }
        try {
            return (boolean) ACTIVE.invokeExact();
        } catch (Throwable e) {
            return false;
        }
    }

    /** {@code () -> boolean} on the API's only instance, or null if the mod is not there. */
    static MethodHandle find(String api, ClassLoader loader) {
        try {
            Class<?> c = Class.forName(api, true, loader);
            MethodHandles.Lookup lookup = MethodHandles.publicLookup();
            Object instance = lookup.findStatic(c, "getInstance", MethodType.methodType(c)).invoke();
            return lookup.findVirtual(c, "isRenderingShadowPass", MethodType.methodType(boolean.class)).bindTo(instance);
        } catch (Throwable e) {
            return null; // no shader mod, or one without this API
        }
    }
}
