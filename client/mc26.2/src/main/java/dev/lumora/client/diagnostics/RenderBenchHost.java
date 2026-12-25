package dev.lumora.client.diagnostics;

import com.mojang.authlib.GameProfile;
import dev.lumora.client.LumoraClient;
import dev.lumora.client.api.LumoraRuntime;
import dev.lumora.client.perf.FrameStats;
import dev.lumora.core.perf.OcclusionCuller;
import dev.lumora.core.perf.PerformanceEngine;
import dev.lumora.core.perf.RenderBench;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.player.RemotePlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.level.ParticleStatus;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import java.util.Map;
import java.util.UUID;

/** Runs the {@link RenderBench} in the smoke test world (only with {@code -Dlumora.perfBench=render}). */
final class RenderBenchHost implements RenderBench.Host {
    private static final int FIRST_ID = 0x6F100000;
    /** Players per row of the grid. */
    private static final int ROW = 8;

    private final Minecraft mc;
    private final String shotPrefix;
    private final RenderBench bench;
    private boolean started;
    private int logged;
    private int players;

    RenderBenchHost(Minecraft mc, String shotPrefix) {
        this.mc = mc;
        this.shotPrefix = shotPrefix;
        this.bench = new RenderBench(LumoraRuntime.core(), this);
    }

    boolean done() {
        return bench.done();
    }

    RenderBench bench() {
        return bench;
    }

    void tick() {
        if (bench.done() || mc.player == null) {
            return;
        }
        // a screen that pauses the game (demo intro on a new demo world) would stop the commands and hide the scene
        if (mc.gui.screen() != null) {
            mc.gui.setScreen(null);
        }
        if (!started) {
            started = true;
            mc.options.pauseOnLostFocus = false;
            mc.options.particles().set(ParticleStatus.ALL);
        }
        bench.tick();
        if (bench.results().size() > logged) {
            int i = 0;
            for (Map.Entry<String, String> e : bench.results().entrySet()) {
                if (i++ >= logged) {
                    LumoraClient.LOG.info("LUMORA_PERF {} {}", e.getKey(), e.getValue());
                }
            }
            logged = i;
        }
    }

    /** The game rules have new names in this Minecraft version. */
    @Override
    public void command(String command) {
        PerfBench.command(mc, switch (command) {
            case "gamerule doDaylightCycle false" -> "gamerule advance_time false";
            case "gamerule doWeatherCycle false" -> "gamerule advance_weather false";
            case "gamerule doMobSpawning false" -> "gamerule spawn_mobs false";
            default -> command;
        });
    }

    @Override
    public int[] feet() {
        BlockPos p = mc.player.blockPosition();
        return new int[]{p.getX(), p.getY(), p.getZ()};
    }

    @Override
    public void look(float yaw, float pitch) {
        LocalPlayer p = mc.player;
        p.setYRot(yaw);
        p.yRotO = yaw;
        p.setYHeadRot(yaw);
        p.yHeadRotO = yaw;
        p.setXRot(pitch);
        p.xRotO = pitch;
    }

    /** Mycelium spores: small, normally lit, they hardly move and live for one to five seconds. */
    @Override
    public void particle(double x, double y, double z) {
        mc.particleEngine.createParticle(ParticleTypes.MYCELIUM, x, y, z, 0, 0, 0);
    }

    @Override
    public boolean players(double x, double y, double z, int count) {
        removePlayers();
        int rows = (count + ROW - 1) / ROW;
        for (int i = 0; i < count; i++) {
            RemotePlayer p = new RemotePlayer(mc.level, new GameProfile(UUID.randomUUID(), "Test" + (i + 1)));
            p.setId(FIRST_ID + i);
            p.setPos(x + 0.5 + i / ROW - rows / 2, y, z + 0.5 + i % ROW - ROW / 2);
            p.setYRot(90);
            mc.level.addEntity(p);
            p.setItemSlot(EquipmentSlot.HEAD, new ItemStack(Items.DIAMOND_HELMET));
            p.setItemSlot(EquipmentSlot.CHEST, new ItemStack(Items.DIAMOND_CHESTPLATE));
            p.setItemSlot(EquipmentSlot.LEGS, new ItemStack(Items.DIAMOND_LEGGINGS));
            p.setItemSlot(EquipmentSlot.FEET, new ItemStack(Items.DIAMOND_BOOTS));
        }
        players = count;
        return true;
    }

    @Override
    public void removePlayers() {
        for (int i = 0; i < players && mc.level != null; i++) {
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
        return c == null || !PerformanceEngine.entityCulling ? line : line + " | culled " + c.lastHidden() + " of " + c.lastChecked();
    }

    @Override
    public void shot(String name) {
        Screenshot.grab(mc.gameDirectory, shotPrefix + "-render-" + name + ".png", mc.gameRenderer.mainRenderTarget(), 1,
                msg -> LumoraClient.LOG.info("Render bench screenshot: {}", msg.getString()));
    }
}
