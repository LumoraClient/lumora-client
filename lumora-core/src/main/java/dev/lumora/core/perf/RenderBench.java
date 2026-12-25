package dev.lumora.core.perf;

import dev.lumora.core.LumoraCore;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Measures the optimizations for particles, weather, block entities and players in the smoke test world
 * ({@code -Dlumora.perfBench=render}): every scene is recorded with the module off and with only its optimization on, twice
 * in turn, so the difference between equal runs shows the noise. Each scene is also photographed off and on for a
 * comparison by eye. About three minutes. The version adapter provides the {@link Host}.
 * <p>
 * With {@code -Dlumora.perfStress=true} as well it is a stress test instead: particles, rain, chests and hidden players all
 * at once in three sizes, with the whole module off and on, then with every limit at its lowest, then four times
 * half a minute in which the camera turns while switches, walls, weather and players change all the time (the memory in
 * use after each round, in the same scene, must level off), and the first comparison once more
 * (nothing may have become slower or stayed in memory).
 */
public final class RenderBench {
    /** What the bench needs from the Minecraft version. All methods are called on the client thread. */
    public interface Host {
        /** Runs a command on the integrated server (without a leading slash, no chat output). */
        void command(String command);

        /** Block position of the player. */
        int[] feet();

        /** Turns the player at once, without a movement in between. */
        void look(float yaw, float pitch);

        /** Adds one motionless, normally lit particle on the client (not a glowing one such as flame). */
        void particle(double x, double y, double z);

        /** Adds other players (client only, with armour) around the position; false if this version cannot. */
        boolean players(double x, double y, double z, int count);

        void removePlayers();

        /** Starts recording frame times. */
        void record(double seconds);

        boolean recorded();

        /** Result of the recording, one line. */
        String result();

        /** Saves a screenshot. */
        void shot(String name);
    }

    private static final int WARMUP_TICKS = 40;
    private static final double SECONDS = 5;
    private static final int PARTICLES = 4000;

    /** Most particles added in one tick: a big cloud grows over a second instead of in one frame. */
    private static final int ADD_PER_TICK = 800;

    /**
     * @param module    switches the module for this step
     * @param setup     builds the scene, null = the same as before
     * @param shot      name of the screenshot at the end, or null
     * @param everyTick called every tick while recording, or null
     */
    private record Step(String name, Runnable module, Runnable setup, String shot, double seconds, Runnable everyTick) {
    }

    private final LumoraCore core;
    private final Host host;
    private final List<Step> steps = new ArrayList<>();
    private final Map<String, String> results = new LinkedHashMap<>();
    private final List<String> problems = new ArrayList<>();
    private int x;
    private int y;
    private int z;
    private int index = -1;
    private int ticks;
    private boolean recording;
    private boolean done;
    /** Where particles are kept up: 0 = nowhere, -1 = behind the camera, 1 = in front of it, 2 = all around. */
    private int particles;
    private int particleCount = PARTICLES;
    private final boolean stress = Boolean.getBoolean("lumora.perfStress");
    private boolean wall = true;
    private int turn;
    private long seed = 42;

    public RenderBench(LumoraCore core, Host host) {
        this.core = core;
        this.host = host;
    }

    public boolean done() {
        return done;
    }

    public Map<String, String> results() {
        return results;
    }

    public List<String> problems() {
        return problems;
    }

    /** Module off (null) or on with only this optimization (and culling, if it needs it). */
    private void only(Optimization o) {
        core.addonManager().setWanted(PerformanceModule.ID, o != null);
        if (o == null) {
            return;
        }
        var settings = core.addonManager().record(PerformanceModule.ID).orElseThrow().configuration().settings();
        for (Optimization x : Optimization.values()) {
            boolean want = x == o || o == Optimization.PLAYERS && x == Optimization.ENTITY_CULLING;
            settings.get(x.key()).ifPresent(s -> s.decode(Boolean.toString(want)));
        }
        if (!PerformanceEngine.isActive(o)) {
            problems.add(o + " did not switch on");
        }
    }

    /** The whole module with everything it can do; {@code limits}: also every limit at its strongest. */
    private void everything(boolean limits) {
        core.addonManager().setWanted(PerformanceModule.ID, true);
        for (Optimization o : Optimization.values()) {
            set(o.key(), "true");
        }
        limits(limits);
        for (Optimization o : Optimization.values()) {
            if (PerformanceEngine.isSupported(o) && !PerformanceEngine.isActive(o)) {
                problems.add(o + " did not switch on");
            }
        }
    }

    private void limits(boolean on) {
        set("particle_limit", on ? "250" : "unlimited");
        for (ParticleKind k : ParticleKind.values()) {
            set("particle_" + k.key(), Boolean.toString(!on));
        }
        set("weather_radius", on ? "2" : String.valueOf(RenderLimits.WEATHER_MAX));
        for (BlockEntityKind k : BlockEntityKind.values()) {
            set("distance_" + k.key(), on ? "8" : String.valueOf(RenderLimits.BLOCK_ENTITY_MAX));
        }
        set("distance_shadows", on ? "2" : String.valueOf(RenderLimits.SHADOW_MAX));
    }

    private void set(String key, String value) {
        core.addonManager().record(PerformanceModule.ID).orElseThrow().configuration().settings().get(key).ifPresent(s -> s.decode(value));
    }

    private void fill(int x0, int y0, int z0, int x1, int y1, int z1, String block) {
        host.command(String.format(Locale.ROOT, "fill %d %d %d %d %d %d %s", x + x0, y + y0, z + z0, x + x1, y + y1, z + z1, block));
    }

    private void build() {
        int[] p = host.feet();
        x = p[0];
        y = p[1];
        z = p[2];
        for (String c : new String[]{"gamerule doDaylightCycle false", "gamerule doWeatherCycle false", "gamerule doMobSpawning false",
                "time set 6000", "weather clear", "gamemode creative @p"}) {
            host.command(c);
        }
        // flat area: stone floor, air above (in slices: fill is limited to 32768 blocks)
        for (int dx = -32; dx < 32; dx += 8) {
            fill(dx, -1, -32, dx + 7, -1, 31, "stone");
            fill(dx, 0, -32, dx + 7, 20, 31, "air");
        }
        host.command(String.format(Locale.ROOT, "tp @p %d %d %d -90 0", x, y, z)); // looking along +x
        plan();
    }

    private void scene(String name, Optimization o, String shot, Runnable setup) {
        if (!PerformanceEngine.isSupported(o)) {
            results.put(name, "not supported here");
            return;
        }
        step(name + "/off", () -> only(null), setup, shot == null ? null : shot + "-off");
        step(name + "/on", () -> only(o), null, shot == null ? null : shot + "-on");
        step(name + "/off-2", () -> only(null), null, null);
        step(name + "/on-2", () -> only(o), null, null);
    }

    private void step(String name, Runnable module, Runnable setup, String shot) {
        steps.add(new Step(name, module, setup, shot, SECONDS, null));
    }

    private void stressPlan() {
        Runnable off = () -> only(null);
        Runnable on = () -> everything(false);
        step("stress-warmup", off, () -> crowd(4000, 1, 40), null);
        step("stress-1/off", off, null, null);
        step("stress-1/on", on, null, null);
        step("stress-2/off", off, () -> crowd(8000, 2, 80), null);
        step("stress-2/on", on, null, null);
        step("stress-3/off", off, () -> crowd(16000, 5, 160), "stress-off");
        step("stress-3/on", on, null, "stress-on");
        step("stress-3/off-2", off, null, null);
        step("stress-3/on-2", on, null, null);
        step("stress-3/limits", () -> everything(true), null, "stress-limits");
        for (int round = 1; round <= 4; round++) {
            steps.add(new Step("endurance-" + round, on, () -> crowd(8000, 2, 80), null, 30, this::shake));
        }
        step("stress-1/off-end", off, () -> {
            wall(true);
            host.command("weather rain 1000000");
            crowd(4000, 1, 40);
        }, null);
        step("stress-1/on-end", on, null, null);
    }

    /** Everything at once: particles all around, rain, rows of chests, and players behind a wall in front of the camera. */
    private void crowd(int particleCount, int chestLayers, int players) {
        particles = 2;
        this.particleCount = particleCount;
        host.command("weather rain 1000000");
        for (int dx = -28; dx <= 28; dx += 4) {
            if (dx != 0) {
                fill(dx, 0, -28, dx, 5, 28, "air");
                fill(dx, 0, -28, dx, chestLayers - 1, 28, "chest");
            }
        }
        wall(true);
        host.removePlayers();
        host.players(x + 17, y, z, players);
    }

    private void wall(boolean up) {
        wall = up;
        fill(6, 0, -20, 6, 10, 20, up ? "stone" : "air");
    }

    /** Endurance: a full turn of the camera every two seconds, and always something else changes. */
    private void shake() {
        turn++;
        host.look(turn * 9f % 360f, (float) Math.sin(turn * 0.05) * 60f);
        if (turn % 7 == 0) {
            Optimization o = Optimization.values()[(int) (random() * Optimization.values().length)];
            set(o.key(), Boolean.toString(random() < 0.6));
        }
        if (turn % 50 == 0) {
            limits(turn % 100 == 0);
        }
        if (turn % 45 == 0) {
            wall(!wall);
        }
        if (turn % 110 == 0) {
            core.addonManager().setWanted(PerformanceModule.ID, turn % 220 == 0);
        }
        if (turn % 170 == 0) {
            host.command(turn % 340 == 0 ? "weather rain 1000000" : "weather clear 1000000");
        }
        if (turn % 230 == 0) {
            host.removePlayers();
            host.players(x + 17, y, z, 40 + turn % 80);
        }
    }

    /** Used memory in MB after a collection. */
    private static long heap() {
        System.gc();
        Runtime r = Runtime.getRuntime();
        return (r.totalMemory() - r.freeMemory()) >> 20;
    }

    private void plan() {
        if (stress) {
            stressPlan();
            return;
        }
        step("warmup", () -> only(null), () -> particles = 1, null);
        scene("particles-behind", Optimization.PARTICLES, null, () -> particles = -1);
        scene("particles-front", Optimization.PARTICLES, "particles", () -> particles = 1);
        scene("chests", Optimization.BLOCK_ENTITIES, "chests", () -> {
            particles = 0;
            for (int dx = -14; dx <= 14; dx += 2) {
                if (Math.abs(dx) > 2) {
                    fill(dx, 0, -14, dx, 2, 14, "chest");
                }
            }
        });
        scene("players", Optimization.PLAYERS, "players", () -> {
            fill(-14, 0, -14, 14, 2, 14, "air");
            fill(6, 0, -20, 6, 10, 20, "stone");
            if (!host.players(x + 14, y, z, 40)) {
                results.put("players", "no test players in this version");
            }
        });
    }

    private double random() {
        seed = seed * 6364136223846793005L + 1442695040888963407L;
        return (seed >>> 40) / (double) (1 << 24);
    }

    /** Every client tick until {@link #done}. */
    public void tick() {
        if (done) {
            return;
        }
        ticks++;
        if (particles != 0) {
            int missing = particleCount - Particles.live();
            for (int i = stress ? Math.min(missing, ADD_PER_TICK) : missing; i > 0; i--) {
                double d = 4 + random() * 10;
                int side = particles == 2 ? (i & 1) * 2 - 1 : particles;
                host.particle(x + 0.5 + d * side, y + 0.2 + random() * 5, z + 0.5 + (random() - 0.5) * d);
            }
        }
        if (index < 0) {
            if (ticks == 1) {
                build();
            } else if (ticks >= 80) {
                next();
            }
            return;
        }
        Step s = steps.get(index);
        if (!recording && ticks >= WARMUP_TICKS + (s.setup() == null ? 0 : 60)) {
            host.record(s.seconds());
            recording = true;
        } else if (recording && !host.recorded()) {
            if (s.everyTick() != null) {
                s.everyTick().run();
            }
        } else if (recording && host.recorded()) {
            recording = false;
            String line = host.result() + (particles == 0 ? "" : " | " + Particles.live() + " particles");
            if (s.everyTick() != null) {
                everything(false);
                crowd(0, 2, 0);
                line += " | heap " + heap() + " MB";
            }
            results.put(s.name(), line);
            if (s.shot() != null) {
                host.shot(s.shot());
            }
            next();
        }
    }

    private void next() {
        index++;
        ticks = 0;
        if (index >= steps.size()) {
            particles = 0;
            host.removePlayers();
            if (stress) {
                everything(false);
            }
            only(null);
            core.addonManager().setWanted(PerformanceModule.ID, true);
            done = true;
            return;
        }
        Step s = steps.get(index);
        if (s.setup() != null) {
            s.setup().run();
            host.look(-90f, 0f);
        }
        s.module().run();
    }
}
