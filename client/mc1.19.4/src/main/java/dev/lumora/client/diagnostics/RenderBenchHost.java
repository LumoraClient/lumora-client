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

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Minecraft side of the {@link RenderBench} (only with {@code -Dlumora.perfBench=render} in the smoke test world):
 * commands on the integrated server, client-only particles and players, frame times and screenshots.
 */
final class RenderBenchHost implements RenderBench.Host {
    /** Ids no server entity has. */
    private static final int FIRST_ID = -90_000;

    private final String shotPrefix;
    private final RenderBench bench = new RenderBench(LumoraRuntime.core(), this);
    private final List<Integer> players = new ArrayList<>();
    private boolean started;
    private int logged;
    private int particleCount;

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

    void tick(Minecraft mc) {
        if (bench.done() || mc.player == null) {
            return;
        }
        if (!started) {
            started = true;
            mc.options.pauseOnLostFocus = false;
            mc.options.particles().set(ParticleStatus.ALL);
        }
        // a screen that pauses the game (demo intro on a new demo world) would stop the commands and hide the scene
        if (mc.screen != null) {
            mc.setScreen(null);
        }
        bench.tick();
        if (bench.results().size() > logged) {
            int i = 0;
            for (Map.Entry<String, String> e : bench.results().entrySet()) {
                if (i++ >= logged) {
                    LumoraClient.LOG.info("LUMORA_PERF {} {}", e.getKey(), e.getValue());
                }
            }
            logged = bench.results().size();
        }
    }

    @Override
    public void command(String command) {
        PerfBench.command(Minecraft.getInstance(), command);
    }

    @Override
    public int[] feet() {
        BlockPos p = Minecraft.getInstance().player.blockPosition();
        return new int[]{p.getX(), p.getY(), p.getZ()};
    }

    @Override
    public void look(float yaw, float pitch) {
        var p = Minecraft.getInstance().player;
        p.setYRot(yaw);
        p.yRotO = yaw;
        p.setXRot(pitch);
        p.xRotO = pitch;
        p.yHeadRot = yaw;
        p.yHeadRotO = yaw;
    }

    /**
     * A cloud particle without movement. It lives three to five seconds: long enough to stand still during a recording,
     * short enough that the ones of the scene before are gone when the next recording starts.
     */
    @Override
    public void particle(double x, double y, double z) {
        Particle p = Minecraft.getInstance().particleEngine.createParticle(ParticleTypes.CLOUD, x, y, z, 0, 0, 0);
        if (p != null) {
            p.setParticleSpeed(0, 0, 0);
            p.setLifetime(60 + particleCount++ % 38);
        }
    }

    /** Client-only players in full diamond armour, 8 beside and 5 behind each other, one block apart. */
    @Override
    public boolean players(double x, double y, double z, int count) {
        var level = Minecraft.getInstance().level;
        for (int i = 0; i < count; i++) {
            RemotePlayer p = new RemotePlayer(level, new GameProfile(UUID.randomUUID(), "Test" + (i + 1)));
            int id = FIRST_ID - i;
            p.setId(id);
            double px = x + i / 8;
            double pz = z - 3.5 + i % 8;
            p.syncPacketPositionCodec(px, y, pz);
            p.absMoveTo(px, y, pz, 90f, 0f);
            p.setOldPosAndRot();
            p.setItemSlot(EquipmentSlot.HEAD, new ItemStack(Items.DIAMOND_HELMET));
            p.setItemSlot(EquipmentSlot.CHEST, new ItemStack(Items.DIAMOND_CHESTPLATE));
            p.setItemSlot(EquipmentSlot.LEGS, new ItemStack(Items.DIAMOND_LEGGINGS));
            p.setItemSlot(EquipmentSlot.FEET, new ItemStack(Items.DIAMOND_BOOTS));
            level.addPlayer(id, p);
            players.add(id);
        }
        return true;
    }

    @Override
    public void removePlayers() {
        var level = Minecraft.getInstance().level;
        if (level != null) {
            for (int id : players) {
                level.removeEntity(id, Entity.RemovalReason.DISCARDED);
            }
        }
        players.clear();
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
        OcclusionCuller c = PerformanceEngine.culler();
        return (s == null ? "no frames" : s.format()) + (c == null || !PerformanceEngine.entityCulling ? ""
                : String.format(java.util.Locale.ROOT, " | culled %d of %d, pass %.2f ms", c.lastHidden(), c.lastChecked(), c.lastPassNanos() / 1e6));
    }

    @Override
    public void shot(String name) {
        Minecraft mc = Minecraft.getInstance();
        Screenshot.grab(mc.gameDirectory, shotPrefix + "-render-" + name + ".png", mc.getMainRenderTarget(),
                msg -> LumoraClient.LOG.info("Render bench screenshot: {}", msg.getString()));
    }
}
