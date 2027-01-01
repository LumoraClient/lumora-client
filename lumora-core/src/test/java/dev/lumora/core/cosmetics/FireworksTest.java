package dev.lumora.core.cosmetics;

import dev.lumora.core.cosmetics.model.CosmeticMesh;
import dev.lumora.core.cosmetics.model.MeshBuilder;
import dev.lumora.core.cosmetics.model.SparkMesh;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The New Year set: sparks stay where they belong and are not too many, the year can be read from every side. */
class FireworksTest {
    private static final int S = CosmeticMesh.STRIDE;
    private final List<String> warnings = new ArrayList<>();
    private final CosmeticRegistry registry = new CosmeticRegistry(warnings::add);

    FireworksTest() {
        registry.loadBuiltIn();
    }

    private static PlayerInput player() {
        PlayerInput in = new PlayerInput().reset();
        in.self = true;
        in.id = UUID.randomUUID();
        in.onGround = true;
        in.scale = 1;
        in.bodyYaw = 180;
        return in;
    }

    private static Fireworks.Moment moment(PlayerInput in, double time, String variant, MeshBuilder model) {
        Fireworks.Moment m = new Fireworks.Moment();
        m.time = time;
        m.in = in;
        m.variant = variant;
        m.model = model;
        return m;
    }

    /** Corners as in {@link SparkMesh}: x, y up from the feet and z in pixels. */
    private static List<double[]> corners(CosmeticMesh mesh) {
        List<double[]> out = new ArrayList<>();
        for (AttachPoint p : AttachPoint.values()) {
            float[] d = mesh.data(p);
            for (int v = 0; v < mesh.vertices(p); v++) {
                out.add(new double[] {d[v * S] * 16 + p.pivotX, p.pivotY - d[v * S + 1] * 16, d[v * S + 2] * 16 + p.pivotZ, d[v * S + 3], d[v * S + 4]});
            }
        }
        return out;
    }

    @Test
    void theSetIsComplete() {
        assertEquals(List.of(), warnings);
        for (String id : List.of("firework_wings", "firework_halo", "firework_aura", "firework_underglow", "firework_trail", "rocket_aura")) {
            CosmeticDefinition d = registry.cosmetic(id);
            assertNotNull(d, id);
            assertTrue(d.onlySparks(), id);
            assertEquals(15, d.variants().size(), id + ": 14 styles and RGB");
            assertEquals(Fireworks.RGB, d.variants().get(14).id());
        }
        for (String id : List.of("firework_backpack", "rocket_mini_me", "firework_peacock", "glasses_2027", "hat_2027", "wiggly_2027")) {
            CosmeticDefinition d = registry.cosmetic(id);
            assertNotNull(d, id);
            assertFalse(d.onlySparks(), id);
            assertEquals(9, d.variants().size(), id + ": 8 styles and RGB");
            // the sparks have the colours of the model
            for (CosmeticDefinition.Variant v : d.variants()) {
                String path = "/assets/" + Fireworks.texture(v.id()).replace(':', '/');
                assertTrue(d.sparks() == null || FireworksTest.class.getResource(path) != null, path);
            }
        }
    }

    @Test
    void sparksStayNearThePlayerAndAreNotTooMany() {
        for (CosmeticDefinition d : registry.cosmetics()) {
            if (d.sparks() == null) {
                continue;
            }
            MeshBuilder model = new MeshBuilder(d.model());
            model.build(null);
            for (String variant : List.of("gold", "pink", Fireworks.RGB)) {
                Fireworks f = new Fireworks(d.sparks());
                PlayerInput in = player();
                int most = 0;
                for (int i = 0; i < 300; i++) {
                    CosmeticMesh mesh = f.build(moment(in, 50 + i * 0.05, variant, model));
                    most = Math.max(most, mesh.totalVertices() / 4);
                    for (double[] c : corners(mesh)) {
                        assertTrue(Math.hypot(c[0], c[2]) < 48 && c[1] > (d.follow() == null ? -1 : -8) && c[1] < 72, d.id() + ": " + c[0] + " " + c[1] + " " + c[2]);
                        assertTrue(c[3] >= 0 && c[3] <= 1 && c[4] >= 0 && c[4] <= 1, d.id() + " leaves its texture");
                    }
                }
                assertTrue(most < 1000, d.id() + " draws " + most + " quads");
                assertTrue(most > 0 || d.sparks() == Fireworks.Kind.TRAIL, d.id());
            }
        }
    }

    /** As the other wings: not above the head and not in the ground. */
    @Test
    void wingsStayBelowTheTopOfTheHead() {
        Fireworks f = new Fireworks(Fireworks.Kind.WINGS);
        for (String state : List.of("stand", "sneak", "air", "glide", "run")) {
            PlayerInput in = player();
            in.sneaking = state.equals("sneak");
            in.onGround = !state.equals("air") && !state.equals("glide");
            in.gliding = state.equals("glide");
            in.groundSpeed = state.equals("run") ? 0.3f : 0;
            for (int i = 0; i < 200; i++) {
                for (double[] c : corners(f.build(moment(in, i * 0.043, "gold", null)))) {
                    assertTrue(c[1] < 33.5 && c[1] > -0.5, state + ": " + c[1]);
                }
            }
        }
    }

    /** What was left behind stays where it is in the world while the player goes on and turns. */
    @Test
    void theTrailStaysInTheWorld() {
        Fireworks f = new Fireworks(Fireworks.Kind.TRAIL);
        PlayerInput in = player();
        assertEquals(0, f.build(moment(in, 10, "gold", null)).totalVertices(), "nothing while standing");
        CosmeticMesh mesh = null;
        double t = 10;
        for (int i = 0; i < 40; i++) {
            t += 0.05;
            in.z -= 0.25;
            mesh = f.build(moment(in, t, "gold", null));
        }
        double behind = corners(mesh).stream().mapToDouble(c -> c[2]).average().orElseThrow();
        assertTrue(behind > 10, "it looks to -z, the sparks are at +z: " + behind);
        in.bodyYaw = 0; // turned round: now they are in front
        double front = corners(f.build(moment(in, t + 0.01, "gold", null))).stream().mapToDouble(c -> c[2]).average().orElseThrow();
        assertEquals(-behind, front, 2);
        in.x += 100; // somewhere else
        assertEquals(0, f.build(moment(in, t + 0.02, "gold", null)).totalVertices());
    }

    /** Running makes more lightning, and it reaches over the ground behind the player. */
    @Test
    void moreLightningWhenRunning() {
        int[] most = new int[2];
        for (int run = 0; run < 2; run++) {
            Fireworks f = new Fireworks(Fireworks.Kind.LIGHTNING);
            PlayerInput in = player();
            in.groundSpeed = run * 0.28f;
            for (int i = 0; i < 200; i++) {
                most[run] += f.build(moment(in, i * 0.05, "cyan", null)).totalVertices();
            }
        }
        assertTrue(most[1] > most[0] * 1.4, most[0] + " " + most[1]);
    }

    @Test
    void theGroundSparksWhileStanding() {
        Fireworks f = new Fireworks(Fireworks.Kind.GROUND);
        PlayerInput in = player();
        in.groundSpeed = 0.2f;
        int moving = 0;
        for (int i = 0; i < 40; i++) {
            moving = f.build(moment(in, i * 0.05, "gold", null)).totalVertices();
        }
        in.groundSpeed = 0;
        int standing = 0;
        for (int i = 40; i < 80; i++) {
            standing = f.build(moment(in, i * 0.05, "gold", null)).totalVertices();
        }
        assertTrue(standing > moving * 3, moving + " " + standing);
    }

    /** Written for somebody in front the year begins at the player's right hand, for somebody behind at the left one. */
    @Test
    void theYearCanBeReadFromBothSides() {
        for (boolean mirror : new boolean[] {false, true}) {
            SparkMesh out = new SparkMesh(AttachPoint.ROOT);
            out.begin(0);
            float[] pen = new float[4];
            Fireworks.paint(out, 3, 0.1, 1, mirror, pen);
            double x = corners(out.mesh()).stream().mapToDouble(c -> c[0]).average().orElseThrow();
            assertTrue(mirror ? x > 8 : x < -8, mirror + ": " + x);
            assertEquals(mirror, pen[0] > 0);
            Fireworks.paint(out, 3, 0.9, 1, mirror, pen);
            assertEquals(mirror, pen[0] < 0);
        }
    }

    /** The arm points at the pen: hanging along +y and turned as Minecraft does it (x, then y, then z). */
    @Test
    void theArmPointsAtThePen() {
        for (float[] to : new float[][] {{-18, -20, -10}, {16, -10, -10}, {-5, 10, -10}, {4, 3, -10}}) {
            EmotePose pose = new EmotePose();
            pose.aim(AttachPoint.RIGHT_ARM, to[0], to[1], to[2], 1);
            int arm = AttachPoint.RIGHT_ARM.ordinal();
            double rx = pose.rotation(arm, 0, 0);
            double rz = pose.rotation(arm, 2, 0);
            double y = Math.cos(rx);
            double[] hand = {-y * Math.sin(rz), y * Math.cos(rz), Math.sin(rx)};
            double dx = to[0] - AttachPoint.RIGHT_ARM.pivotX;
            double dy = to[1] - (24 - AttachPoint.RIGHT_ARM.pivotY);
            double len = Math.sqrt(dx * dx + dy * dy + to[2] * to[2]);
            assertEquals(1, (hand[0] * dx + hand[1] * dy + hand[2] * to[2]) / len, 1e-3, to[0] + " " + to[1]);
        }
    }

    /** The rocket goes on under water, other companions in the air do not; its snorkel is only there then. */
    @Test
    void theRocketDives() throws Exception {
        assertTrue(registry.cosmetic("rocket_mini_me").swims());
        assertFalse(registry.cosmetic("angel_mini_me").swims());
        PlayerInput in = player();
        int[] quads = new int[2];
        for (boolean wet : new boolean[] {false, true}) {
            Cosmetics c = new Cosmetics(registry, new CosmeticsState(null));
            c.setEquipped(List.of("rocket_mini_me"));
            in.underwater = wet;
            in.swimming = wet;
            for (int i = 0; i < 25; i++) { // it needs a moment to appear
                c.frame(in);
                Thread.sleep(20);
            }
            PlayerFrame f = c.frame(in);
            assertNotNull(f, "it is there, wet: " + wet);
            assertEquals(3, f.count());
            CosmeticMesh parts = f.item(0).mesh();
            assertEquals(registry.cosmetic("rocket_mini_me").parts(), f.item(0).texture());
            quads[wet ? 1 : 0] = parts.vertices(AttachPoint.ROOT) / 4;
        }
        assertTrue(quads[1] > quads[0] + 20, "the snorkel: " + quads[0] + " " + quads[1]);
    }
}
