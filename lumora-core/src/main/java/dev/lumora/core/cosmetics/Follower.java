package dev.lumora.core.cosmetics;

import dev.lumora.core.cosmetics.model.CosmeticMesh;

import java.util.Random;

/**
 * A pet with a will of its own: it has its own place in the world and runs after its player instead of hanging on the
 * model. On the ground it speeds up and brakes, turns in curves, falls, jumps up blocks and stops at walls; while the
 * player stands it strolls around, looks at the player and sits down. In the air it is pulled along by a soft spring.
 * Every client works this out for itself, nothing is sent.
 * <p>
 * Units are blocks, seconds and degrees; yaw as in Minecraft (0 = south, +z).
 */
public final class Follower {
    /** How a cosmetic moves: {@code "follow": "ground"} or {@code "air"}. */
    public enum Mode { GROUND, AIR }

    /** What the version tells about the blocks. */
    public interface Blocks {
        /**
         * How high the collision shape of the block reaches, from the block's lower edge (1 for a full block, 1.5 for a
         * fence); 0 if one can walk through it, {@code NaN} if the chunk is not loaded.
         */
        double top(int x, int y, int z);
    }

    private static final double GRAVITY = 22;
    private static final double JUMP = 7.4;
    private static final double STEP = 0.6;
    /** The highest edge it can jump up. */
    private static final double CLIMB = 1.26;
    /** Farther away than this it comes back beside the player. */
    private static final double LOST = 12;
    /** The player model is drawn a little smaller than its pixels say. */
    private static final float MODEL_SCALE = 0.9375f;

    private final Mode mode;
    private final Random random;
    private boolean placed;
    private double last;
    private double x;
    private double y;
    private double z;
    private double vx;
    private double vy;
    private double vz;
    private double yaw;
    private double speed;
    private boolean grounded = true;
    private boolean following;
    private boolean back;
    private boolean sitting;
    private double stuck;
    private double rest;
    private double next = 3;
    private double strollX;
    private double strollZ;
    private boolean strolling;
    private double side = 1;
    /** 0 while it is away (player swims, glides or rides), 1 when it is there. */
    private double size;
    // the player the last time
    private double px;
    private double pz;
    private double playerSpeed;
    private double pvx;
    private double pvz;
    private double look;

    Follower(Mode mode, long seed) {
        this.mode = mode;
        this.random = new Random(seed);
    }

    /** Its own state for its animations: idle, walk, run, jump, fall, sit. */
    String state() {
        if (mode == Mode.AIR) {
            return Math.hypot(vx, vz) > 3.5 ? "run" : Math.hypot(vx, vz) > 0.7 ? "walk" : "idle";
        }
        if (!grounded) {
            return vy > 0 ? "jump" : "fall";
        }
        return sitting ? "sit" : speed > 3.4 ? "run" : speed > 0.25 ? "walk" : "idle";
    }

    void update(PlayerInput in, double now) {
        if (now - last > 1) {
            placed = false; // not drawn for a while (first person, out of sight)
        }
        double dt = placed ? Math.max(0, Math.min(0.25, now - last)) : 0;
        boolean away = in.swimming || in.gliding || in.riding;
        if (!placed) {
            placed = true;
            px = in.x;
            pz = in.z;
            place(in);
            size = 0.02; // grows from here
            last = now;
            return;
        }
        last = now;
        if (dt <= 0) {
            return;
        }
        double soft = 1 - Math.exp(-8 * dt);
        pvx += (Math.max(-30, Math.min(30, (in.x - px) / dt)) - pvx) * soft;
        pvz += (Math.max(-30, Math.min(30, (in.z - pz) / dt)) - pvz) * soft;
        playerSpeed = Math.hypot(pvx, pvz);
        px = in.x;
        pz = in.z;
        double distance = Math.hypot(in.x - x, in.z - z);
        if (away || distance > LOST || Math.abs(in.y - y) > LOST || stuck > 1.6 && distance > 3) {
            back = true;
        }
        if (Math.hypot(in.x - x, in.z - z) > LOST * 3) {
            size = 0; // teleported: do not shrink at a place nobody sees
        }
        if (back) {
            size = Math.max(0, size - dt * 5);
            if (size <= 0) {
                back = away || !place(in); // comes back as soon as there is ground beside the player
                return;
            }
        } else {
            size = Math.min(1, size + dt * 4);
        }
        int steps = (int) Math.ceil(dt / 0.02);
        for (int i = 0; i < steps; i++) {
            if (mode == Mode.AIR) {
                hover(in, dt / steps, now);
            } else {
                walk(in, dt / steps);
            }
        }
    }

    /** Behind the player, standing; {@code false} if there is no ground (the player flies or falls). */
    private boolean place(PlayerInput in) {
        boolean ground = true;
        double[] p = beside(in, 1.1, 0.7);
        x = p[0];
        z = p[1];
        y = mode == Mode.AIR ? in.y + 1.5 : in.y;
        if (mode == Mode.GROUND) {
            double f = ahead(in, x, in.y, z);
            if (!(Math.abs(f - in.y) <= 1.3)) { // no room there: at the player's feet
                x = in.x;
                z = in.z;
                f = below(in, x, in.y, z);
                ground = in.blocks == null || Math.abs(f - in.y) <= 1.3;
            }
            if (Math.abs(f - in.y) <= 1.3) {
                y = f;
            }
        }
        vx = vy = vz = speed = 0;
        yaw = in.bodyYaw;
        grounded = true;
        following = strolling = sitting = false;
        stuck = 0;
        return ground;
    }

    /** A place {@code behind} the player and to the side the pet prefers right now. */
    private double[] beside(PlayerInput in, double behind, double aside) {
        double a = Math.toRadians(in.bodyYaw);
        double fx = -Math.sin(a);
        double fz = Math.cos(a);
        return new double[]{in.x - fx * behind + fz * aside * side, in.z - fz * behind - fx * aside * side};
    }

    /** Height of the ground when it goes there; infinite in front of a wall, {@code NaN} above nothing. */
    private static double ahead(PlayerInput in, double x, double y, double z) {
        return ground(in, x, y, z, 1.05, true);
    }

    /** Height of the ground it is standing on or falling to. */
    private static double below(PlayerInput in, double x, double y, double z) {
        return ground(in, x, y, z, 0.5, false);
    }

    private static double ground(PlayerInput in, double x, double y, double z, double from, boolean walls) {
        if (in.blocks == null) {
            return in.y; // no blocks known: as high as the player
        }
        int bx = (int) Math.floor(x);
        int bz = (int) Math.floor(z);
        int low = (int) Math.floor(y) - 8;
        for (int by = (int) Math.floor(y + from); by >= low; by--) {
            double top = in.blocks.top(bx, by, bz);
            if (Double.isNaN(top)) {
                return Double.NaN;
            }
            if (top > 0) {
                double h = by + top;
                if (h <= y + CLIMB) {
                    return h;
                }
                if (walls) {
                    return Double.POSITIVE_INFINITY;
                }
            }
        }
        return Double.NaN;
    }

    private void walk(PlayerInput in, double dt) {
        double toPlayer = Math.hypot(in.x - x, in.z - z);
        boolean stands = playerSpeed < 0.4;
        double tx;
        double tz;
        double want;
        if (!following && toPlayer > (stands ? 3.2 : 2.3)) {
            following = true;
            strolling = false;
            sitting = false;
            side = random.nextBoolean() ? 1 : -1;
        }
        if (following) {
            double[] p = beside(in, 1.2, 0.8);
            // a little ahead of that place while the player moves: at the same speed it is exactly there
            tx = p[0] + pvx * 0.3;
            tz = p[1] + pvz * 0.3;
            double d = Math.hypot(tx - x, tz - z);
            want = Math.max(0, Math.min(11, playerSpeed + (d - 0.3 * playerSpeed) * 1.6 + (stands ? 0.6 : 0)));
            if (stands && (d < 0.45 || toPlayer < 1.7)) {
                following = false;
                want = 0;
                rest = 0;
                next = 2 + random.nextDouble() * 4;
            }
        } else {
            rest += dt;
            tx = strollX;
            tz = strollZ;
            want = 0;
            if (strolling) {
                double d = Math.hypot(tx - x, tz - z);
                want = d < 0.2 ? 0 : Math.min(1.5, 0.5 + d * 1.5);
                if (d < 0.2 || rest > next + 4) {
                    strolling = false;
                    rest = 0;
                    next = 3 + random.nextDouble() * 6;
                    sitting = random.nextDouble() < 0.45;
                }
            } else if (rest > next) {
                rest = 0;
                next = 3 + random.nextDouble() * 6;
                if (sitting && random.nextDouble() < 0.6) {
                    next += 4;
                } else {
                    sitting = false;
                    strolling = true;
                    double a = random.nextDouble() * Math.PI * 2;
                    double r = 1.0 + random.nextDouble() * 1.4;
                    strollX = in.x + Math.cos(a) * r;
                    strollZ = in.z + Math.sin(a) * r;
                    next = 0;
                }
            }
        }
        // turning: towards where it goes; standing, it looks at the player
        boolean moves = want > 0.05;
        double lookX = moves ? tx - x : in.x - x;
        double lookZ = moves ? tz - z : in.z - z;
        double off = 0;
        look = Math.max(-60, Math.min(60, turn(in.x - x, in.z - z)));
        if (Math.hypot(lookX, lookZ) > 0.15 && (moves || !sitting || Math.abs(turn(lookX, lookZ)) > 70)) {
            off = turn(lookX, lookZ);
            double rate = moves ? 5 + speed * 1.2 : 3;
            yaw += off * (1 - Math.exp(-rate * dt));
        }
        double straight = moves ? Math.max(0.15, Math.cos(Math.toRadians(Math.min(90, Math.abs(off))))) : 1;
        double goal = moves ? want * straight : 0;
        speed += (goal - speed) * (1 - Math.exp(-(goal > speed ? 5.5 : 9) * dt));
        double a = Math.toRadians(yaw);
        double nx = x - Math.sin(a) * speed * dt;
        double nz = z + Math.cos(a) * speed * dt;
        double f = ahead(in, nx, y, nz);
        if (f > y + STEP) {
            // a block in the way: jump up if it can, otherwise wait in front of it
            if (grounded && f <= y + CLIMB) {
                vy = JUMP;
                grounded = false;
            }
            stuck += dt;
            speed *= Math.exp(-6 * dt);
            f = below(in, x, y, z);
        } else {
            x = nx;
            z = nz;
            stuck = Math.max(0, stuck - dt * 2);
        }
        if (grounded && !Double.isNaN(f) && f >= y - 0.55) {
            y += (f - y) * (1 - Math.exp(-22 * dt)); // stairs, slabs, paths: no jerks
            vy = 0;
            return;
        }
        vy -= GRAVITY * dt;
        y += vy * dt;
        grounded = false;
        if (!Double.isNaN(f) && y <= f && vy <= 0) {
            y = f;
            vy = 0;
            grounded = true;
        }
        if (y < in.y - 7) {
            back = true;
        }
    }

    double groundSpeed() {
        return mode == Mode.AIR ? Math.hypot(vx, vz) : speed;
    }

    double verticalSpeed() {
        return vy;
    }

    boolean onGround() {
        return mode == Mode.GROUND && grounded;
    }

    /** How far it would have to turn its head to see the player (degrees, at most 60 to a side). */
    double look() {
        return look;
    }

    private double turn(double dx, double dz) {
        double target = Math.toDegrees(Math.atan2(-dx, dz));
        double d = (target - yaw) % 360;
        return d > 180 ? d - 360 : d < -180 ? d + 360 : d;
    }

    /** A damped spring to a place beside the player's head that wanders a little. */
    private void hover(PlayerInput in, double dt, double now) {
        double wander = Math.sin(now * 0.37 + side) * 0.35;
        double[] p = beside(in, 0.55 + wander * 0.6, 0.85 + 0.2 * Math.sin(now * 0.53));
        double ty = in.y + (in.sneaking ? 1.35 : 1.65) + Math.sin(now * 0.8) * 0.12;
        double pull = 26;
        double drag = 7.2; // a little less than critical: it swings past once
        vx += ((p[0] - x) * pull - vx * drag) * dt;
        vy += ((ty - y) * pull - vy * drag) * dt;
        vz += ((p[1] - z) * pull - vz * drag) * dt;
        x += vx * dt;
        y += vy * dt;
        z += vz * dt;
        double v = Math.hypot(vx, vz);
        double off = v > 1.2 ? turn(vx, vz) : turnTo(in.bodyYaw + in.headYaw);
        yaw += off * (1 - Math.exp(-5 * dt));
    }

    private double turnTo(double target) {
        double d = (target - yaw) % 360;
        return d > 180 ? d - 360 : d < -180 ? d + 360 : d;
    }

    /** Moves the mesh from the player's model (feet in the middle, looking ahead) to its own place. */
    void apply(CosmeticMesh mesh, PlayerInput in, EmotePose pose) {
        double s = size * size * (3 - 2 * size);
        double unit = MODEL_SCALE * in.scale; // a big or small player does not change the pet
        mesh.place((float) ((x - in.x) / unit), (float) (((y - in.y) / in.scale + in.drop) / MODEL_SCALE), (float) ((z - in.z) / unit),
                (float) Math.toRadians(yaw), (float) Math.toRadians(in.bodyYaw), (float) (s / in.scale));
        if (pose.active() && pose.hasRoot()) {
            // sitting, lying or spinning moves the whole player, but not the pet
            mesh.undoRoot(pose.rootX() / MODEL_SCALE, pose.rootY() / MODEL_SCALE, pose.rootZ() / MODEL_SCALE, pose.rootRotX(), pose.rootRotY(), pose.rootRotZ());
        }
    }

    /** In the menu: at a fixed place beside the player. */
    static void applyStill(Mode mode, CosmeticMesh mesh) {
        // seen from the front the pet stands to the left of the player
        float a = (float) Math.PI;
        if (mode == Mode.AIR) {
            mesh.place(0.75f, 1.75f, 0, a, a, 1);
        } else {
            mesh.place(0.8f, 0, -0.15f, a, a, 1);
        }
    }

    /** Whether its place still counts: after a second without being drawn it starts again beside its player. */
    boolean present(double now) {
        return placed && now - last <= 1;
    }

    double x() {
        return x;
    }

    double y() {
        return y;
    }

    double z() {
        return z;
    }

    double size() {
        return size;
    }
}
