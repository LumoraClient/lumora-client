package dev.lumora.client.diagnostics;

import com.mojang.authlib.GameProfile;
import dev.lumora.client.LumoraClient;
import dev.lumora.client.api.LumoraRuntime;
import dev.lumora.client.perf.FrameStats;
import dev.lumora.core.perf.OcclusionCuller;
import dev.lumora.core.perf.PerformanceEngine;
import dev.lumora.core.perf.RenderBench;
import net.minecraft.client.Minecraft;
import net.minecraft.client.ParticleStatus;
import net.minecraft.client.Screenshot;
import net.minecraft.client.particle.Particle;
import net.minecraft.client.player.RemotePlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;

/**
 * Minecraft side of the {@link RenderBench} (only with {@code -Dlumora.perfBench=render}): particles, rain, chests and
 * players in the smoke test world, the optimizations for them off and on in turn.
 */
final class RenderBenchHost implements RenderBench.Host {
    /** Entity ids of the test players, far away from those of the server. */
    private static final int FIRST_ID = 0x6F200000;

    private final Minecraft mc = Minecraft.getInstance();
    private final String shotPrefix;
    private final RenderBench bench = new RenderBench(LumoraRuntime.core(), this);
    private final Set<String> logged = new HashSet<>();
    private final Random random = new Random(42);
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

    void tick() {
        if (mc.player == null || mc.level == null) {
            return;
        }
        if (!started) {
            started = true;
            mc.options.pauseOnLostFocus = false;
            mc.options.particles().set(ParticleStatus.ALL);
        }
        if (mc.screen != null) {
            mc.setScreen(null); // a pausing screen (demo intro) would stop the scene
        }
        bench.tick();
        for (Map.Entry<String, String> result : bench.results().entrySet()) {
            if (logged.add(result.getKey())) {
                LumoraClient.LOG.info("LUMORA_PERF {} {}", result.getKey(), result.getValue());
            }
        }
    }

    @Override
    public void command(String command) {
        PerfBench.command(mc, command);
    }

    @Override
    public int[] feet() {
        BlockPos p = mc.player.blockPosition();
        return new int[]{p.getX(), p.getY(), p.getZ()};
    }

    @Override
    public void look(float yaw, float pitch) {
        mc.player.setYRot(yaw);
        mc.player.yRotO = yaw;
        mc.player.setXRot(pitch);
        mc.player.xRotO = pitch;
    }

    /**
     * The grey specks of mycelium, lit by the world, standing still. They live 2 to 4 seconds: long enough to keep the
     * number up, short enough that none of the last scene is left when the next one is measured.
     */
    @Override
    public void particle(double x, double y, double z) {
        Particle p = mc.particleEngine.createParticle(ParticleTypes.MYCELIUM, x, y, z, 0, 0, 0);
        if (p != null) {
            p.setParticleSpeed(0, 0, 0);
            p.setLifetime(40 + random.nextInt(40));
        }
    }

    @Override
    public boolean players(double x, double y, double z, int count) {
        for (int i = 0; i < count; i++) {
            RemotePlayer p = new RemotePlayer(mc.level, new GameProfile(UUID.randomUUID(), "Test" + (i + 1)));
            p.setId(FIRST_ID + i);
            p.moveTo(x + i / 8 + 0.5, y, z + i % 8 - 3.5, 90, 0);
            p.setYHeadRot(90);
            p.setYBodyRot(90);
            p.setOldPosAndRot();
            p.setItemSlot(EquipmentSlot.HEAD, new ItemStack(Items.DIAMOND_HELMET));
            p.setItemSlot(EquipmentSlot.CHEST, new ItemStack(Items.DIAMOND_CHESTPLATE));
            p.setItemSlot(EquipmentSlot.LEGS, new ItemStack(Items.DIAMOND_LEGGINGS));
            p.setItemSlot(EquipmentSlot.FEET, new ItemStack(Items.DIAMOND_BOOTS));
            mc.level.addPlayer(FIRST_ID + i, p);
        }
        players = count;
        return true;
    }

    @Override
    public void removePlayers() {
        for (int i = 0; i < players; i++) {
            mc.level.removeEntity(FIRST_ID + i, Entity.RemovalReason.DISCARDED);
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
        Screenshot.grab(mc.gameDirectory, file, mc.getMainRenderTarget(),
                msg -> LumoraClient.LOG.info("Render bench screenshot: {}", msg.getString()));
    }
}
