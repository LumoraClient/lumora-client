package dev.lumora.core.cosmetics;

import dev.lumora.core.cosmetics.CosmeticsState.Options;
import dev.lumora.core.cosmetics.anim.Molang;
import dev.lumora.core.cosmetics.model.CosmeticMesh;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Cosmetics drawn with the skin of the player who has them on: the Mini-Me. */
class PlayerSkinTest {
    private static final String OWN = "minecraft:skins/0123abcd";
    private static final String OTHER = "minecraft:textures/entity/player/slim/alex.png";
    private static final String FALLBACK = "lumora:textures/cosmetics/mini_me.png";

    private final List<String> warnings = new ArrayList<>();
    private final CosmeticRegistry registry = new CosmeticRegistry(warnings::add);
    private final Cosmetics cosmetics;
    private final List<String> uploads = new ArrayList<>();

    PlayerSkinTest() {
        registry.loadBuiltIn();
        cosmetics = new Cosmetics(registry, new CosmeticsState(null));
        cosmetics.worker(Runnable::run);
        cosmetics.uploader((key, w, h, argb) -> {
            uploads.add(key);
            return "lumora:x/" + key;
        });
    }

    private static PlayerInput player(String skin, boolean slim) {
        PlayerInput in = new PlayerInput();
        in.id = UUID.randomUUID();
        in.skin = skin;
        in.slim = slim;
        return in;
    }

    private PlayerInput preview(String skin, boolean slim) {
        cosmetics.setPreview(List.of("mini_me"));
        PlayerInput in = player(skin, slim);
        in.self = true;
        in.preview = true;
        return in;
    }

    @Test
    void isBuiltIn() {
        CosmeticDefinition d = registry.cosmetic("mini_me");
        assertNotNull(d);
        assertEquals(List.of(), warnings);
        assertTrue(d.skin());
        assertEquals(Follower.Mode.GROUND, d.follow());
        assertEquals(CosmeticSlot.PET.id(), d.slot());
        assertEquals(RenderMode.CUTOUT, d.render());
        assertEquals(List.of(), d.variants());
        assertTrue(d.animations().keySet().containsAll(List.of("idle", "walk", "run", "jump", "fall", "sit")), d.animations().keySet().toString());
        // a skin cannot be coloured, everything else is as for the other pets
        assertEquals(List.of(CosmeticOption.HEIGHT, CosmeticOption.SIZE, CosmeticOption.GLOW, CosmeticOption.SPEED),
                d.options().stream().map(CosmeticOption.Spec::option).toList());
        // nobody else is drawn with a skin
        assertEquals(List.of(d), registry.cosmetics().stream().filter(CosmeticDefinition::skin).toList());
    }

    @Test
    void theOwnSkinOrTheBundledOne() {
        assertEquals(OWN, cosmetics.frame(preview(OWN, false)).item(0).texture());
        assertEquals(OTHER, cosmetics.frame(preview(OTHER, true)).item(0).texture(), "another skin counts at once");
        assertEquals(FALLBACK, cosmetics.frame(preview(null, false)).item(0).texture());
        assertNotNull(CosmeticTint.load(FALLBACK));
        // other cosmetics keep their texture
        PlayerInput in = preview(OWN, false);
        cosmetics.setPreview(List.of("puppy"));
        assertEquals("lumora:textures/cosmetics/puppy.png", cosmetics.frame(in).item(0).texture());
        in.reset();
        assertNull(in.skin, "nothing is left for the next player");
        assertFalse(in.slim);
    }

    /** Every player's Mini-Me looks like that player; a colour in the data of another client changes nothing. */
    @Test
    void otherPlayersHaveTheirOwn() throws InterruptedException {
        cosmetics.remote(new Cosmetics.RemoteSource() {
            @Override
            public Collection<Cosmetics.Worn> loadout(UUID player) {
                return List.of(new Cosmetics.Worn("mini_me", Options.DEFAULT.withVariant("gold").withColor(0xFFFF0000)));
            }
        });
        PlayerInput a = player(OWN, false);
        PlayerInput b = player(OTHER, true);
        PlayerInput c = player(null, false);
        for (PlayerInput in : List.of(a, b, c)) {
            cosmetics.frame(in);
        }
        Thread.sleep(30); // they appear small and grow
        for (PlayerInput in : List.of(a, b, c, a)) {
            PlayerFrame f = cosmetics.frame(in);
            assertEquals(1, f.count());
            assertEquals(in.skin == null ? FALLBACK : in.skin, f.item(0).texture());
            assertEquals(-1, f.item(0).color());
            assertEquals(RenderMode.CUTOUT, f.item(0).render());
        }
        assertEquals(List.of(), uploads);
    }

    @Test
    void inFirstPersonToo() throws InterruptedException {
        cosmetics.setEquipped(List.of("mini_me"));
        PlayerInput in = player(OWN, true);
        in.self = true;
        in.firstPerson = true;
        cosmetics.pets(in);
        Thread.sleep(30);
        PetFrame f = cosmetics.pets(in);
        assertEquals(1, f.count());
        assertEquals(OWN, f.pet(0).texture());
        assertEquals(12 * 24, f.pet(0).vertices());
    }

    /** Six parts with their second layer, each with its place in the skin; arms of a slim skin are three pixels wide. */
    @Test
    void armsFitTheSkin() {
        for (boolean slim : new boolean[] {false, true, false}) {
            CosmeticMesh m = cosmetics.frame(preview(OWN, slim)).item(0).mesh();
            assertEquals(12 * 24, m.vertices(AttachPoint.ROOT), "only one kind of arms");
            float w = slim ? 3 : 4;
            assertArea(m, 40, 16, 8 + 2 * w, true);
            assertArea(m, 40, 32, 8 + 2 * w, true);
            assertArea(m, 32, 48, 8 + 2 * w, false);
            assertArea(m, 48, 48, 8 + 2 * w, false);
        }
    }

    /** One cube uses exactly the area at u, v, and stands on this side of the body. */
    private static void assertArea(CosmeticMesh m, float u, float v, float width, boolean right) {
        float[] d = m.data(AttachPoint.ROOT);
        for (int cube = 0; cube < m.vertices(AttachPoint.ROOT); cube += 24) {
            float u0 = 64;
            float u1 = 0;
            float v0 = 64;
            float v1 = 0;
            float x = 0;
            for (int i = cube; i < cube + 24; i++) {
                int o = i * CosmeticMesh.STRIDE;
                u0 = Math.min(u0, d[o + 3] * 64);
                u1 = Math.max(u1, d[o + 3] * 64);
                v0 = Math.min(v0, d[o + 4] * 64);
                v1 = Math.max(v1, d[o + 4] * 64);
                x += d[o] / 24;
            }
            if (Math.abs(u0 - u) < 0.01 && Math.abs(v0 - v) < 0.01) {
                assertEquals(u + width, u1, 0.01);
                assertEquals(v + 16, v1, 0.01);
                // in the menu it stands 0.8 to the right of the player and looks the same way; right is -x
                assertEquals(right, x < -0.8f, "side of " + u + " " + v);
                return;
            }
        }
        throw new AssertionError("no cube with the area at " + u + " " + v);
    }

    /** All movements are different and none goes into the ground. */
    @Test
    void movesOnTheGround() {
        CosmeticDefinition d = registry.cosmetic("mini_me");
        List<float[]> poses = new ArrayList<>();
        for (String state : List.of("idle", "walk", "run", "jump", "fall", "sit")) {
            Molang.Scope scope = new Molang.Scope();
            Cosmetics.CosmeticInstance c = new Cosmetics.CosmeticInstance(d, scope);
            c.builder.without("_slim");
            float[] b = new float[6];
            for (double t = 0; t < 25; t += 0.05) {
                CosmeticMesh m = c.build(100 + t, state, false, true, 100, t);
                if (t < 0.4) {
                    continue; // still changing over from the resting model
                }
                assertTrue(m.bounds(AttachPoint.ROOT, b));
                boolean air = state.equals("jump") || state.equals("fall");
                assertTrue(b[4] <= 1.501f + (air ? 0.03f : 0.005f), state + " " + t + ": in the ground " + b[4]);
                assertTrue(air || b[4] > 1.501f - 0.12f, state + " " + t + ": in the air " + b[4]);
            }
            float[] pose = c.build(200, state, false, true, 100, 30.03).data(AttachPoint.ROOT).clone();
            for (float[] other : poses) {
                float far = 0;
                for (int i = 0; i < 12 * 24 * CosmeticMesh.STRIDE; i++) {
                    far = Math.max(far, Math.abs(pose[i] - other[i]));
                }
                assertNotEquals(0, far, 0.05, state);
            }
            poses.add(pose);
        }
    }
}
