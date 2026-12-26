package dev.lumora.core.cosmetics;

import dev.lumora.core.cosmetics.model.CosmeticMesh;
import dev.lumora.core.cosmetics.model.GeoModel;
import dev.lumora.core.cosmetics.model.MeshBuilder;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FollowerTest {
    private static final double FRAME = 1 / 60.0;
    private double now = 50;

    private static PlayerInput player(Follower.Blocks blocks) {
        PlayerInput in = new PlayerInput();
        in.x = 0.5;
        in.y = 64;
        in.z = 0.5;
        in.blocks = blocks;
        return in;
    }

    private static double flat(int x, int y, int z) {
        return y < 64 ? 1 : 0;
    }

    /** One frame; checks that the pet never jumps from one place to another while it is visible. */
    private void frame(Follower f, PlayerInput in) {
        double x = f.x();
        double y = f.y();
        double z = f.z();
        double size = f.size();
        now += FRAME;
        f.update(in, now);
        if (size > 0 && f.size() > 0) {
            double d = Math.sqrt((f.x() - x) * (f.x() - x) + (f.y() - y) * (f.y() - y) + (f.z() - z) * (f.z() - z));
            assertTrue(d < 0.5, "jumped " + d);
        }
    }

    private static double distance(Follower f, PlayerInput in) {
        return Math.hypot(f.x() - in.x, f.z() - in.z);
    }

    @Test
    void runsAfterThePlayerAndCatchesUp() {
        for (double speed : new double[]{4.3, 5.6, 7.1}) {
            Follower f = new Follower(Follower.Mode.GROUND, 1);
            PlayerInput in = player(FollowerTest::flat);
            frame(f, in);
            Set<String> states = new HashSet<>();
            for (int i = 0; i < 600; i++) {
                in.z += speed * FRAME;
                frame(f, in);
                states.add(f.state());
                if (i > 120) {
                    assertTrue(distance(f, in) < 5, speed + ": left behind " + distance(f, in));
                    assertTrue(f.groundSpeed() > speed * 0.5, speed + ": stops while the player walks " + f.groundSpeed());
                    assertEquals(64, f.y(), 0.01);
                    assertEquals(1, f.size(), 1e-6);
                }
            }
            assertTrue(states.contains("run"), states.toString());
            for (int i = 0; i < 180; i++) {
                frame(f, in);
            }
            assertTrue(distance(f, in) < 3.3, "did not come: " + distance(f, in));
        }
    }

    /** While the player stands it does not stand still like a statue, but stays near. */
    @Test
    void strollsAndSitsWhileThePlayerStands() {
        Follower f = new Follower(Follower.Mode.GROUND, 7);
        PlayerInput in = player(FollowerTest::flat);
        Set<String> states = new HashSet<>();
        for (int i = 0; i < 60 * 120; i++) {
            frame(f, in);
            states.add(f.state());
            assertTrue(distance(f, in) < 4.5, "ran away: " + distance(f, in));
        }
        assertTrue(states.containsAll(Set.of("idle", "walk", "sit")), states.toString());
    }

    /** A step up of one block is jumped, a drop is fallen down; it never ends up inside a block. */
    @Test
    void jumpsUpAndFallsDown() {
        Follower.Blocks stairs = (x, y, z) -> y < 64 + (z >= 4 && z < 10 ? 1 : z >= 10 && z < 14 ? 2 : 0) ? 1 : 0;
        Follower f = new Follower(Follower.Mode.GROUND, 3);
        PlayerInput in = player(stairs);
        Set<String> states = new HashSet<>();
        for (int i = 0; i < 60 * 8; i++) {
            in.z = Math.min(20, in.z + 4.3 * FRAME);
            int bz = (int) Math.floor(in.z);
            in.y = 64 + (bz >= 4 && bz < 10 ? 1 : bz >= 10 && bz < 14 ? 2 : 0);
            frame(f, in);
            states.add(f.state());
            int pz = (int) Math.floor(f.z());
            double ground = 64 + (pz >= 4 && pz < 10 ? 1 : pz >= 10 && pz < 14 ? 2 : 0);
            assertTrue(f.y() > ground - 0.61, "inside a block: " + f.y() + " at z " + f.z());
        }
        assertTrue(states.containsAll(Set.of("jump", "fall")), states.toString());
        assertEquals(64, f.y(), 0.01);
        assertTrue(distance(f, in) < 3.3);
    }

    /** Behind a wall it cannot pass it disappears and comes back beside the player. */
    @Test
    void comesBackFromBehindAWall() {
        Follower.Blocks wall = (x, y, z) -> y < 64 || z == 3 && y < 67 ? 1 : 0;
        Follower f = new Follower(Follower.Mode.GROUND, 3);
        PlayerInput in = player(wall);
        frame(f, in);
        for (int i = 0; i < 60; i++) {
            frame(f, in);
        }
        in.z = 9.5; // the player got to the other side
        for (int i = 0; i < 60 * 6; i++) {
            frame(f, in);
        }
        assertTrue(f.z() > 4, "still behind the wall at " + f.z());
        assertEquals(1, f.size(), 1e-6);
    }

    @Test
    void teleportSwimmingAndFlying() {
        for (Follower.Mode mode : Follower.Mode.values()) {
            Follower f = new Follower(mode, 5);
            PlayerInput in = player(FollowerTest::flat);
            for (int i = 0; i < 60; i++) {
                frame(f, in);
            }
            in.x = 5000;
            for (int i = 0; i < 60; i++) {
                frame(f, in);
            }
            assertTrue(distance(f, in) < 3.5, mode + " after teleport " + distance(f, in));
            assertEquals(1, f.size(), 1e-6);
            in.swimming = true;
            for (int i = 0; i < 60; i++) {
                frame(f, in);
            }
            assertEquals(0, f.size(), 1e-6);
            in.swimming = false;
            for (int i = 0; i < 60; i++) {
                frame(f, in);
            }
            assertEquals(1, f.size(), 1e-6);
        }
        // high above the ground there is nothing to walk on
        Follower f = new Follower(Follower.Mode.GROUND, 5);
        PlayerInput in = player(FollowerTest::flat);
        frame(f, in);
        in.y = 100;
        for (int i = 0; i < 120; i++) {
            frame(f, in);
        }
        assertEquals(0, f.size(), 1e-6);
    }

    /** The flying one swings after the player softly and does not depend on the frame rate. */
    @Test
    void floatsBesideTheHeadAtAnyFrameRate() {
        double[] end = new double[2];
        for (int k = 0; k < 2; k++) {
            double dt = k == 0 ? 1 / 30.0 : 1 / 240.0;
            Follower f = new Follower(Follower.Mode.AIR, 5);
            PlayerInput in = player(null);
            double t = 10;
            f.update(in, t);
            for (double s = 0; s < 4; s += dt) {
                in.z += 5 * dt;
                f.update(in, t += dt);
                assertTrue(distance(f, in) < 3.5);
            }
            assertEquals(65.65, f.y(), 0.6);
            end[k] = f.z() - in.z;
        }
        assertEquals(end[0], end[1], 0.15);
    }

    private static final String MODEL = """
            {"format_version": "1.12.0", "minecraft:geometry": [{"description": {"identifier": "geometry.t", "texture_width": 16, "texture_height": 16},
              "bones": [{"name": "pet", "pivot": [0, 0, 0], "cubes": [{"origin": [1, 0, -9], "size": [2, 4, 3], "uv": [0, 0]}]}]}]}""";

    /**
     * Minecraft's own steps for a player (turn by 180 - body yaw, mirror, scale, lift by 1.501) must bring the moved mesh
     * to the pet's place and direction, whatever the player looks at and while an emote turns the whole player.
     */
    @Test
    void theMeshEndsUpAtThePetsPlaceInTheWorld() {
        MeshBuilder builder = new MeshBuilder(GeoModel.parse(MODEL, AttachPoint.ROOT));
        for (float body : new float[]{0, 90, -137}) {
            for (float yaw : new float[]{0, 90, 200}) {
                CosmeticMesh mesh = builder.build(null);
                float unit = 0.9375f;
                mesh.place(3 / unit, 1 / unit, -2 / unit, (float) Math.toRadians(yaw), (float) Math.toRadians(body), 1);
                mesh.undoRoot(0.4f, -0.3f, 0.2f, 0.7f, -1.1f, 0.5f);
                double sx = 0;
                double sy = 0;
                double sz = 0;
                int n = mesh.vertices(AttachPoint.ROOT);
                float[] d = mesh.data(AttachPoint.ROOT);
                for (int v = 0; v < n; v++) {
                    double[] w = world(d[v * 8], d[v * 8 + 1], d[v * 8 + 2], body);
                    sx += w[0] / n;
                    sy += w[1] / n;
                    sz += w[2] / n;
                }
                // middle of the cube: 7.5 px ahead, 2 px up; and 2 px to a side
                double a = Math.toRadians(yaw);
                double ahead = -(sx - 3) * Math.sin(a) + (sz + 2) * Math.cos(a);
                double side = (sx - 3) * Math.cos(a) + (sz + 2) * Math.sin(a);
                assertEquals(7.5 / 16 * unit, ahead, 1e-3, "body " + body + " yaw " + yaw);
                assertEquals(2 / 16.0 * unit, Math.abs(side), 1e-3);
                assertEquals(1 + 2 / 16.0 * unit, sy, 1e-3);
            }
        }
    }

    private static double[] world(double x, double y, double z, float body) {
        double s = 0.9375;
        double px = -x * s;
        double py = -(y - 1.501) * s;
        double pz = z * s;
        // the emote's move of the whole player: translation, then Z, Y, X
        double rx = 0.7;
        double ry = -1.1;
        double rz = 0.5;
        double y1 = py * Math.cos(rx) - pz * Math.sin(rx);
        double z1 = py * Math.sin(rx) + pz * Math.cos(rx);
        double x2 = px * Math.cos(ry) + z1 * Math.sin(ry);
        double z2 = -px * Math.sin(ry) + z1 * Math.cos(ry);
        double x3 = x2 * Math.cos(rz) - y1 * Math.sin(rz) + 0.4 * s;
        double y3 = x2 * Math.sin(rz) + y1 * Math.cos(rz) - 0.3 * s;
        double z3 = z2 + 0.2 * s;
        double b = Math.toRadians(180 - body);
        return new double[]{x3 * Math.cos(b) + z3 * Math.sin(b), y3, -x3 * Math.sin(b) + z3 * Math.cos(b)};
    }
}
