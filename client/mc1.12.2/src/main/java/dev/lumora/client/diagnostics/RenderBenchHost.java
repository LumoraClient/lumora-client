package dev.lumora.client.diagnostics;

import com.mojang.authlib.GameProfile;
import dev.lumora.client.LumoraClient;
import dev.lumora.client.api.LumoraRuntime;
import dev.lumora.client.perf.FrameStats;
import dev.lumora.core.perf.OcclusionCuller;
import dev.lumora.core.perf.PerformanceEngine;
import dev.lumora.core.perf.RenderBench;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.particle.ParticleType;
import net.minecraft.client.util.ScreenshotUtils;
import net.minecraft.entity.EquipmentSlot;
import net.minecraft.entity.player.OtherClientPlayerEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.util.math.BlockPos;

import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Minecraft side of the {@link RenderBench} (only with {@code -Dlumora.perfBench=render}): particles, rain, chests and
 * players in the smoke test world, the optimizations for them off and on in turn.
 */
final class RenderBenchHost implements RenderBench.Host {
    /** Entity ids of the test players, far away from those of the server. */
    private static final int FIRST_ID = 0x6F200000;

    private final MinecraftClient mc = MinecraftClient.getInstance();
    private final String shotPrefix;
    private final RenderBench bench = new RenderBench(LumoraRuntime.core(), this);
    private final Set<String> logged = new HashSet<>();
    private boolean started;
    private int players;

    RenderBenchHost(String shotPrefix) {
        this.shotPrefix = shotPrefix;
    }

    boolean done() {
        return bench.done();
    }

    Map<String, String> results() {
        return bench.results();
    }

    List<String> problems() {
        return bench.problems();
    }

    void tick(MinecraftClient client) {
        if (client.player == null || client.world == null) {
            return;
        }
        if (!started) {
            started = true;
            client.options.pauseOnLostFocus = false;
            client.options.particle = 0; // all
        }
        if (client.currentScreen != null) {
            client.setScreen(null); // a pausing screen (demo intro) would stop the scene
        }
        bench.tick();
        for (Map.Entry<String, String> result : bench.results().entrySet()) {
            if (logged.add(result.getKey())) {
                LumoraClient.LOG.info("LUMORA_PERF {} {}", result.getKey(), result.getValue());
            }
        }
    }

    /**
     * Chests side by side join to double chests in this version and only one half of them is drawn: chests and trapped
     * chests in turn instead, all single, looking at the player.
     */
    @Override
    public void command(String command) {
        String[] a = command.split(" ");
        if (a[0].equals("fill") && a[a.length - 1].equals("chest")) {
            int z0 = Integer.parseInt(a[3]);
            int z1 = Integer.parseInt(a[6]);
            for (int z = z0; z <= z1; z++) {
                PerfBench.command(mc, String.format(Locale.ROOT, "fill %s %s %d %s %s %d %s 4", a[1], a[2], z, a[4], a[5], z,
                        (z & 1) == 0 ? "chest" : "trapped_chest"));
            }
            return;
        }
        PerfBench.command(mc, command);
    }

    @Override
    public int[] feet() {
        BlockPos p = new BlockPos(mc.player);
        return new int[]{p.getX(), p.getY(), p.getZ()};
    }

    @Override
    public void look(float yaw, float pitch) {
        mc.player.yaw = yaw;
        mc.player.prevYaw = yaw;
        mc.player.pitch = pitch;
        mc.player.prevPitch = pitch;
    }

    /** The grey specks of mycelium: 1 to 5 seconds, almost motionless, lit by the world. */
    @Override
    public void particle(double x, double y, double z) {
        mc.particleManager.addParticle(ParticleType.TOWN_AURA.getId(), x, y, z, 0, 0, 0);
    }

    @Override
    public boolean players(double x, double y, double z, int count) {
        for (int i = 0; i < count; i++) {
            OtherClientPlayerEntity p = new OtherClientPlayerEntity(mc.world, new GameProfile(UUID.randomUUID(), "Test" + (i + 1)));
            p.refreshPositionAndAngles(x + i / 8 + 0.5, y, z + i % 8 - 3.5, 90, 0);
            p.equipStack(EquipmentSlot.HEAD, new ItemStack(Items.DIAMOND_HELMET));
            p.equipStack(EquipmentSlot.CHEST, new ItemStack(Items.DIAMOND_CHESTPLATE));
            p.equipStack(EquipmentSlot.LEGS, new ItemStack(Items.DIAMOND_LEGGINGS));
            p.equipStack(EquipmentSlot.FEET, new ItemStack(Items.DIAMOND_BOOTS));
            mc.world.addEntity(FIRST_ID + i, p);
        }
        players = count;
        return true;
    }

    @Override
    public void removePlayers() {
        for (int i = 0; i < players; i++) {
            mc.world.removeEntity(FIRST_ID + i);
        }
        players = 0;
    }

    @Override
    public void record(double seconds) {
        FrameStats.INSTANCE.start(seconds);
    }

    @Override
    public boolean recorded() {
        return FrameStats.INSTANCE.isFinished();
    }

    @Override
    public String result() {
        FrameStats.Summary s = FrameStats.INSTANCE.finish();
        String line = s == null ? "no frames" : s.format();
        OcclusionCuller c = PerformanceEngine.culler();
        return c != null && PerformanceEngine.entityCulling
                ? line + String.format(Locale.ROOT, " | culled %d of %d, pass %.2f ms", c.lastHidden(), c.lastChecked(), c.lastPassNanos() / 1e6)
                : line;
    }

    @Override
    public void shot(String name) {
        String file = shotPrefix + "-render-" + name + ".png";
        ScreenshotUtils.method_12154(mc.runDirectory, file, mc.width, mc.height, mc.getFramebuffer());
        LumoraClient.LOG.info("Render bench screenshot: {}", file);
    }
}
