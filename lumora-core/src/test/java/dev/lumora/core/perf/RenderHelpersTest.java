package dev.lumora.core.perf;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RenderHelpersTest {
    @AfterEach
    void vanilla() {
        ViewFrustum.clear();
        RenderLimits.reset();
        Particles.ticked(0);
    }

    /** 90 degrees field of view, square window, camera at (100, 64, 100) looking along -z. */
    private static void lookNorth() {
        float near = 0.05f;
        float far = 256f;
        ViewFrustum.set(new float[]{1, 0, 0, 0, 0, 1, 0, 0, 0, 0, (far + near) / (near - far), -1, 0, 0, 2 * far * near / (near - far), 0},
                100, 64, 100);
    }

    @Test
    void everythingIsVisibleWithoutAView() {
        assertTrue(ViewFrustum.sphere(0, 0, 0, 0));
        assertTrue(ViewFrustum.box(1, 1, 1, 2, 2, 2));
        ViewFrustum.set(new float[16], 0, 0, 0); // a matrix that says nothing
        assertTrue(ViewFrustum.sphere(0, 0, 0, 0));
    }

    @Test
    void viewExcludesBehindAndBeside() {
        lookNorth();
        assertTrue(ViewFrustum.sphere(100, 64, 90, 0.1));
        assertFalse(ViewFrustum.sphere(100, 64, 110, 0.1));
        assertTrue(ViewFrustum.sphere(109, 64, 90, 0.1));
        assertFalse(ViewFrustum.sphere(112, 64, 90, 0.1));
        assertTrue(ViewFrustum.sphere(112, 64, 90, 3), "large particles reach into the view");
        assertTrue(ViewFrustum.box(110.5, 63, 89, 113, 66, 91.5), "a corner is visible");
        assertFalse(ViewFrustum.box(99, 63, 105, 101, 66, 107));
        assertTrue(ViewFrustum.box(99, 63, 99, 101, 65, 101), "camera inside");
        assertTrue(ViewFrustum.sphere(100, 64, -4000, 0.1), "distance does not matter");
    }

    /** A box is never reported invisible if any point of it is visible. */
    @Test
    void boxNeverHidesAVisiblePoint() {
        lookNorth();
        java.util.Random r = new java.util.Random(7);
        int hidden = 0;
        for (int i = 0; i < 20_000; i++) {
            double x = 80 + r.nextDouble() * 40;
            double y = 44 + r.nextDouble() * 40;
            double z = 80 + r.nextDouble() * 40;
            double s = r.nextDouble() * 4;
            boolean seen = ViewFrustum.box(x, y, z, x + s, y + s, z + s);
            hidden += seen ? 0 : 1;
            for (int j = 0; j < 8 && !seen; j++) {
                assertFalse(ViewFrustum.sphere(x + s * r.nextDouble(), y + s * r.nextDouble(), z + s * r.nextDouble(), 0));
            }
        }
        assertTrue(hidden > 5_000, "something must be hidden: " + hidden);
    }

    @Test
    void particleLimit() {
        assertTrue(Particles.accept());
        RenderLimits.particleLimit = 3;
        assertTrue(Particles.accept());
        assertTrue(Particles.accept());
        assertFalse(Particles.accept());
        assertEquals(3, Particles.live());
        Particles.ticked(1);
        assertTrue(Particles.accept());
        RenderLimits.reset();
        for (int i = 0; i < 100; i++) {
            assertTrue(Particles.accept());
        }
    }

    @Test
    void particleKindsOfAllVersions() {
        assertEquals(ParticleKind.EXPLOSION, ParticleKind.of("minecraft:explosion"));
        assertEquals(ParticleKind.EXPLOSION, ParticleKind.of("hugeexplosion"));
        assertEquals(ParticleKind.BLOCK, ParticleKind.of("blockcrack_"));
        assertEquals(ParticleKind.POTION, ParticleKind.of("mobSpellAmbient"));
        assertEquals(ParticleKind.CRIT, ParticleKind.of("magicCrit"));
        assertNull(ParticleKind.of("heart"));
        assertNull(ParticleKind.of(null));
    }

    @Test
    void limitsStartAtMinecraftsValues() {
        assertFalse(RenderLimits.blockEntityDistances);
        assertFalse(RenderLimits.hidesAny());
        assertFalse(RenderLimits.tooFar(BlockEntityKind.SIGN, 1e9));
        RenderLimits.distance(BlockEntityKind.SIGN, 16);
        assertTrue(RenderLimits.blockEntityDistances);
        assertTrue(RenderLimits.tooFar(BlockEntityKind.SIGN, 17 * 17));
        assertFalse(RenderLimits.tooFar(BlockEntityKind.SIGN, 15 * 15));
        assertFalse(RenderLimits.tooFar(BlockEntityKind.CHEST, 60 * 60));
        assertFalse(RenderLimits.tooFar(null, 1e9));
        RenderLimits.distance(BlockEntityKind.SIGN, RenderLimits.BLOCK_ENTITY_MAX);
        assertFalse(RenderLimits.blockEntityDistances);
        RenderLimits.hide(ParticleKind.TOTEM, true);
        assertTrue(RenderLimits.hides(ParticleKind.TOTEM));
        assertFalse(RenderLimits.hides(ParticleKind.SMOKE));
        assertFalse(RenderLimits.hides(null));
        RenderLimits.hide(ParticleKind.TOTEM, false);
        assertFalse(RenderLimits.hidesAny());
    }

    /** Shaped like the API of Iris. */
    public interface ShaderApi {
        static ShaderApi getInstance() {
            return new ShaderApi() {
            };
        }

        default boolean isRenderingShadowPass() {
            return true;
        }
    }

    @Test
    void shaderShadowsAreAskedThroughTheApi() throws Throwable {
        assertFalse(ShadowPass.active()); // no shader mod here
        ClassLoader loader = getClass().getClassLoader();
        assertNull(ShadowPass.find("no.such.Api", loader));
        java.lang.invoke.MethodHandle found = ShadowPass.find(ShaderApi.class.getName(), loader);
        assertTrue((boolean) found.invokeExact());
    }
}
