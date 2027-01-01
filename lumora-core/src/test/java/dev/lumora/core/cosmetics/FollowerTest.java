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

    /** The steps follow the way it goes: none while it stands, and longer ones the faster it is. */
    @Test
    void stepsFollowTheWay() {
        Follower f = new Follower(Follower.Mode.GROUND, 1);
        PlayerInput in = player(FollowerTest::flat);
        frame(f, in);
        double before = 0;
        for (double speed : new double[]{3, 5.6}) {
            double way = 0;
            double turned = 0;
            for (int i = 0; i < 600; i++) {
                in.z += speed * FRAME;
                double x = f.x();
                double z = f.z();
                double steps = f.steps();
                frame(f, in);
                if (i > 200) {
                    way += Math.hypot(f.x() - x, f.z() - z);
                    turned += (f.steps() - steps + 720) % 720;
                }
            }
            double length = way / (turned / 360);
            assertTrue(length > before + 0.2 && length < 1.7, speed + ": " + length);
            before = length;
        }
        for (int i = 0; i < 600; i++) {
            double x = f.x();
            double z = f.z();
            double steps = f.steps();
            frame(f, in);
            if (f.x() == x && f.z() == z) {
                assertEquals(steps, f.steps(), 1e-9);
            }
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

    /** The player's own state: crouching counts in the air too, swimming and gliding come before it. */
    @Test
    void crouchingInTheAirIsSneaking() {
        PlayerInput in = new PlayerInput();
        in.onGround = false;
        in.verticalSpeed = 0.3f;
        assertEquals("jump", in.state());
        in.sneaking = true;
        assertEquals("sneak", in.state());
        in.verticalSpeed = -0.3f;
        assertEquals("sneak", in.state());
        in.gliding = true;
        assertEquals("fly", in.state());
        in.swimming = true;
        assertEquals("swim", in.state());
    }

    /** First person: only the pets, where third person has them, and the figure in the inventory changes nothing. */
    @Test
    void ownPetsWithoutTheirPlayer() throws InterruptedException {
        CosmeticRegistry r = new CosmeticRegistry(null);
        r.loadBuiltIn();
        Cosmetics c = new Cosmetics(r, new CosmeticsState(null));
        PlayerInput in = player(FollowerTest::flat);
        in.self = true;
        in.id = java.util.UUID.randomUUID();
        in.firstPerson = true;
        c.setEquipped(java.util.List.of("crown"));
        assertEquals(0, c.pets(in).count());
        c.setEquipped(java.util.List.of("crown", "puppy", "bee"));
        for (int i = 0; i < 30; i++) {
            in.frame++;
            c.pets(in);
            Thread.sleep(5);
        }
        in.frame++;
        PetFrame pets = c.pets(in);
        assertEquals(2, pets.count());
        double x = pets.pet(0).x();
        double z = pets.pet(0).z();
        float[] data = pets.pet(0).data().clone();
        assertTrue(Math.hypot(x - in.x, z - in.z) > 0.9);
        dev.lumora.core.extras.NameTagsModule.menu(true);
        try {
            assertEquals(3, c.frame(in).count());
        } finally {
            dev.lumora.core.extras.NameTagsModule.menu(false);
        }
        org.junit.jupiter.api.Assertions.assertArrayEquals(data, pets.pet(0).data());
        // outside again in the same picture: the same place
        in.firstPerson = false;
        PlayerFrame frame = c.frame(in);
        assertEquals(3, frame.count());
        assertEquals(2, java.util.stream.IntStream.range(0, 3).filter(i -> frame.item(i).follows()).count());
        in.firstPerson = true;
        assertEquals(x, c.pets(in).pet(0).x(), 1e-9);
        c.options(false, true, true, true);
        assertEquals(0, c.pets(in).count());
    }

    /** The top of the right shoulder of a player who looks to {@code bodyYaw}. */
    private static double fromShoulder(Follower f, PlayerInput in) {
        double a = Math.toRadians(in.bodyYaw);
        double side = 6.3 / 16 * 0.9375;
        double up = (in.sneaking ? 24 - 3.2 : 24) / 16 * 0.9375 - in.drop;
        return Math.sqrt(Math.pow(f.x() - (in.x - Math.cos(a) * side), 2) + Math.pow(f.y() - in.y - up, 2) + Math.pow(f.z() - (in.z - Math.sin(a) * side), 2));
    }

    private Follower landed(PlayerInput in) {
        Follower f = new Follower(Follower.Mode.PERCH, 5);
        in.onGround = true;
        for (int i = 0; i < 60 * 3; i++) {
            frame(f, in);
        }
        assertEquals("sit", f.state());
        return f;
    }

    /** It lands on the shoulder of a player who stands still and stays there, whatever way the player turns. */
    @Test
    void landsOnTheShoulder() {
        PlayerInput in = player(FollowerTest::flat);
        Follower f = landed(in);
        assertEquals(0, fromShoulder(f, in), 0.01);
        for (int i = 0; i < 60; i++) {
            in.bodyYaw += 3;
            in.sneaking = i > 30;
            in.drop = in.sneaking ? 0.125f : 0;
            now += FRAME;
            f.update(in, now);
            assertEquals("sit", f.state());
            assertEquals(0, fromShoulder(f, in), 0.01);
        }
    }

    /** Walking, jumping, an emote or looking out of the own eyes: it takes off softly and comes back afterwards. */
    @Test
    void takesOffAndComesBack() {
        for (String why : new String[]{"walk", "jump", "emote", "eyes"}) {
            PlayerInput in = player(FollowerTest::flat);
            Follower f = landed(in);
            for (int i = 0; i < 60; i++) {
                in.onGround = !why.equals("jump");
                in.firstPerson = why.equals("eyes");
                in.z += why.equals("walk") ? 4.3 * FRAME : 0;
                double y = f.y();
                now += FRAME;
                f.update(in, now, !why.equals("emote"));
                assertTrue(Math.abs(f.y() - y) < 0.1, why);
                assertTrue(i < 30 || !f.state().equals("sit"), why);
            }
            assertTrue(fromShoulder(f, in) > 0.3, why + ": " + fromShoulder(f, in));
            in.onGround = true;
            in.firstPerson = false;
            for (int i = 0; i < 60 * 3; i++) {
                frame(f, in);
            }
            assertEquals("sit", f.state(), why);
        }
    }

    /** Few pictures per second or many: it lands at the same place. */
    @Test
    void landsAtEveryFrameRate() {
        for (int fps : new int[]{12, 30, 240}) {
            Follower f = new Follower(Follower.Mode.PERCH, 5);
            PlayerInput in = player(FollowerTest::flat);
            in.onGround = true;
            for (int i = 0; i < fps * 4; i++) {
                now += 1.0 / fps;
                f.update(in, now);
            }
            assertEquals("sit", f.state(), fps + " fps");
            assertEquals(0, fromShoulder(f, in), 0.01, fps + " fps");
        }
    }

    private static final double[][] LOOKS = {{0, 0}, {35, 0}, {-160, 40}, {90, -45}};

    /** Angle between where the player looks and the pet, to the sides (degrees). */
    private static double angle(Follower f, PlayerInput in) {
        double to = Math.toDegrees(Math.atan2(-(f.x() - in.x), f.z() - in.z));
        double d = (to - in.bodyYaw - in.headYaw) % 360;
        return Math.abs(d > 180 ? d - 360 : d < -180 ? d + 360 : d);
    }

    /** In first person the flying one stays at the edge of the picture, also while the player runs. */
    @Test
    void staysAtTheEdgeOfThePictureInFirstPerson() {
        for (double speed : new double[]{0, 4.3, 7.1}) {
            for (double[] look : LOOKS) {
                Follower f = new Follower(Follower.Mode.AIR, 5);
                PlayerInput in = player(FollowerTest::flat);
                in.firstPerson = true;
                in.bodyYaw = (float) look[0];
                in.headYaw = (float) look[1];
                double a = Math.toRadians(look[0]);
                for (int i = 0; i < 60 * 20; i++) {
                    in.x -= Math.sin(a) * speed * FRAME;
                    in.z += Math.cos(a) * speed * FRAME;
                    frame(f, in);
                    if (i > 90) {
                        assertTrue(angle(f, in) > 35 && angle(f, in) < 60, speed + ": at " + angle(f, in));
                        assertTrue(distance(f, in) > 1.5 && distance(f, in) < 2.3, speed + ": " + distance(f, in));
                    }
                }
            }
        }
    }

    /** Turning around, changing the camera again and again: no jump, and never into the eyes. */
    @Test
    void movesOverSoftlyBetweenTheCameras() {
        Follower f = new Follower(Follower.Mode.AIR, 5);
        PlayerInput in = player(FollowerTest::flat);
        java.util.Random random = new java.util.Random(4);
        for (int i = 0; i < 60 * 120; i++) {
            if (i % 100 == 0) {
                in.firstPerson = !in.firstPerson;
            }
            if (i % 70 == 0) {
                in.bodyYaw = random.nextInt(360);
                in.headYaw = random.nextInt(100) - 50;
            }
            double was = Math.hypot(f.x() - in.x, f.z() - in.z);
            frame(f, in);
            if (in.firstPerson && i % 100 > 80) {
                assertTrue(distance(f, in) > 0.94, "in the eyes: " + distance(f, in) + " after " + was);
            }
        }
        // beside the head again when seen from outside
        in.firstPerson = false;
        for (int i = 0; i < 180; i++) {
            frame(f, in);
        }
        assertEquals(1, distance(f, in), 0.35);
    }

    /** Beside a wall it comes nearer instead of flying inside. */
    @Test
    void comesNearerBesideAWall() {
        Follower.Blocks walls = (x, y, z) -> y < 64 || Math.abs(x) >= 2 ? 1 : 0;
        Follower f = new Follower(Follower.Mode.AIR, 5);
        PlayerInput in = player(walls);
        in.x = 0.9;
        in.firstPerson = true;
        for (int i = 0; i < 60 * 20; i++) {
            frame(f, in);
            if (i > 90) {
                assertTrue(f.x() < 2, "in the wall: " + f.x());
                assertTrue(distance(f, in) > 0.94);
            }
        }
    }

    /** Drawn twice in one picture (shadows of a shader pack) it moves once. */
    @Test
    void movesOncePerPicture() {
        for (Follower.Mode mode : Follower.Mode.values()) {
            Follower once = new Follower(mode, 9);
            Follower twice = new Follower(mode, 9);
            PlayerInput in = player(FollowerTest::flat);
            for (int i = 0; i < 300; i++) {
                now += FRAME;
                in.frame++;
                in.z += 5 * FRAME;
                once.update(in, now);
                twice.update(in, now);
                twice.update(in, now + FRAME / 3);
            }
            assertEquals(once.x(), twice.x(), 1e-9);
            assertEquals(once.y(), twice.y(), 1e-9);
            assertEquals(once.z(), twice.z(), 1e-9);
        }
    }

    private static final String MODEL = """
            {"format_version": "1.12.0", "minecraft:geometry": [{"description": {"identifier": "geometry.t", "texture_width": 16, "texture_height": 16},
              "bones": [{"name": "pet", "pivot": [0, 0, 0], "cubes": [{"origin": [1, 0, -9], "size": [2, 4, 3], "uv": [0, 0]}]}]}]}""";

    /**
     * Minecraft's own steps for a player (turn by 180 - body yaw, mirror, scale, lift by 1.501) must bring the moved mesh
     * to the pet's place and direction, whatever the player looks at and while an emote turns the whole player or makes it vanish.
     */
    @Test
    void theMeshEndsUpAtThePetsPlaceInTheWorld() {
        MeshBuilder builder = new MeshBuilder(GeoModel.parse(MODEL, AttachPoint.ROOT));
        for (float body : new float[]{0, 90, -137}) {
            for (float yaw : new float[]{0, 90, 200}) {
                CosmeticMesh mesh = builder.build(null);
                float unit = 0.9375f;
                mesh.place(3 / unit, 1 / unit, -2 / unit, (float) Math.toRadians(yaw), (float) Math.toRadians(body), 1);
                mesh.undoRoot(0.4f, -0.3f, 0.2f, 0.7f, -1.1f, 0.5f, 1.3f, 0.5f, 0.004f);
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

    /** First person draws the pet without the player around it: every vertex must be where it is with the player. */
    @Test
    void standsAtTheSamePlaceInBothCameras() {
        MeshBuilder builder = new MeshBuilder(GeoModel.parse(MODEL, AttachPoint.ROOT));
        for (Follower.Mode mode : Follower.Mode.values()) {
            for (float scale : new float[]{1, 0.6f, 2}) {
                for (float body : new float[]{0, 90, -137}) {
                    Follower f = new Follower(mode, 5);
                    PlayerInput in = player(FollowerTest::flat);
                    in.bodyYaw = body;
                    in.scale = scale;
                    in.drop = 0.125f;
                    for (int i = 0; i < 100; i++) {
                        in.x += 0.05;
                        in.z -= 0.03;
                        frame(f, in);
                        if (i != 8 && i != 99) {
                            continue; // growing, and at its full size
                        }
                        float[] w = f.standing(builder.build(null), new float[0]);
                        CosmeticMesh mesh = builder.build(null);
                        f.apply(mesh, in, new EmotePose());
                        float[] d = mesh.data(AttachPoint.ROOT);
                        int n = mesh.vertices(AttachPoint.ROOT);
                        assertEquals(24, n);
                        for (int o = 0; o < n * 8; o += 8) {
                            double[] p = drawn(d[o], d[o + 1] - 1.501, d[o + 2], body, 0.9375 * scale);
                            assertEquals(in.x + p[0], f.x() + w[o], 2e-4);
                            assertEquals(in.y - in.drop * scale + p[1], f.y() + w[o + 1], 2e-4);
                            assertEquals(in.z + p[2], f.z() + w[o + 2], 2e-4);
                            assertEquals(d[o + 3], w[o + 3]);
                            assertEquals(d[o + 4], w[o + 4]);
                            double[] normal = drawn(d[o + 5], d[o + 6], d[o + 7], body, 1);
                            for (int k = 0; k < 3; k++) {
                                assertEquals(normal[k], w[o + 5 + k], 1e-4);
                            }
                        }
                    }
                }
            }
        }
    }

    /** Minecraft's transform of a player without an emote: turn by 180 - body yaw, scale, mirror. */
    private static double[] drawn(double x, double y, double z, float body, double s) {
        double b = Math.toRadians(180 - body);
        return new double[]{(-x * Math.cos(b) + z * Math.sin(b)) * s, -y * s, (x * Math.sin(b) + z * Math.cos(b)) * s};
    }

    private static double[] world(double x, double y, double z, float body) {
        double s = 0.9375;
        // the emote's move of the whole player: translation, then Z, Y, X, then size (almost gone in one direction)
        double px = -x * s * 1.3;
        double py = -(y - 1.501) * s * 0.5;
        double pz = z * s * 0.004;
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
