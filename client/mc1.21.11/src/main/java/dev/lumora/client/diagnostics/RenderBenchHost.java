package dev.lumora.client.diagnostics;

import com.mojang.authlib.GameProfile;
import dev.lumora.client.LumoraClient;
import dev.lumora.client.perf.FrameStats;
import dev.lumora.core.perf.OcclusionCuller;
import dev.lumora.core.perf.PerformanceEngine;
import dev.lumora.core.perf.RenderBench;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.particle.Particle;
import net.minecraft.client.player.RemotePlayer;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.level.ParticleStatus;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Minecraft side of the {@link RenderBench} in the smoke test world (only with {@code -Dlumora.perfBench=render}). */
final class RenderBenchHost implements RenderBench.Host {
    private static final int FIRST_PLAYER_ID = 0x6F100000;

    private final Minecraft mc;
    private final String shotPrefix;
    private final List<Integer> players = new ArrayList<>();
    private int spawned;
    private int logged;

    RenderBenchHost(Minecraft mc, String shotPrefix) {
        this.mc = mc;
        this.shotPrefix = shotPrefix;
    }

    /** One client tick of the bench in the running world; writes new results to the log. */
    void tick(RenderBench bench) {
        if (mc.player == null || mc.level == null) {
            return;
        }
        // a screen that pauses the game (demo intro on a new demo world) would stop the scene commands and hide the scene
        if (mc.screen != null) {
            mc.setScreen(null);
        }
        mc.options.pauseOnLostFocus = false;
        if (mc.options.particles().get() != ParticleStatus.ALL) {
            mc.options.particles().set(ParticleStatus.ALL);
        }
        bench.tick();
        int i = 0;
        for (var e : bench.results().entrySet()) {
            if (i++ >= logged) {
                LumoraClient.LOG.info("LUMORA_PERF {} {}", e.getKey(), e.getValue());
                logged = i;
            }
        }
    }

    @Override
    public void command(String command) {
        // the game rules got new names in this version
        PerfBench.command(mc, command.replace("doDaylightCycle", "advance_time").replace("doWeatherCycle", "advance_weather")
                .replace("doMobSpawning", "spawn_mobs"));
    }

    @Override
    public int[] feet() {
        var p = mc.player.blockPosition();
        return new int[]{p.getX(), p.getY(), p.getZ()};
    }

    @Override
    public void look(float yaw, float pitch) {
        var p = mc.player;
        p.setYRot(yaw);
        p.yRotO = yaw;
        p.setXRot(pitch);
        p.xRotO = pitch;
        p.setYHeadRot(yaw);
        p.yHeadRotO = yaw;
    }

    @Override
    public void particle(double x, double y, double z) {
        // white dots with the light of their place, without gravity; they live 4 to 5 seconds, so that those of the last
        // scene are gone when the next one is recorded
        Particle p = mc.particleEngine.createParticle(ParticleTypes.COMPOSTER, x, y, z, 0, 0, 0);
        if (p != null) {
            p.setParticleSpeed(0, 0, 0);
            p.setLifetime(80 + spawned++ % 20);
        }
    }

    @Override
    public boolean players(double x, double y, double z, int count) {
        for (int i = 0; i < count; i++) {
            RemotePlayer p = new RemotePlayer(mc.level, new GameProfile(UUID.randomUUID(), "Test" + (i + 1)));
            p.setId(FIRST_PLAYER_ID + i);
            p.setPos(x + i / 8 - 2 + 0.5, y, z + i % 8 - 4 + 0.5);
            p.setOldPosAndRot();
            p.setItemSlot(EquipmentSlot.HEAD, new ItemStack(Items.DIAMOND_HELMET));
            p.setItemSlot(EquipmentSlot.CHEST, new ItemStack(Items.DIAMOND_CHESTPLATE));
            p.setItemSlot(EquipmentSlot.LEGS, new ItemStack(Items.DIAMOND_LEGGINGS));
            p.setItemSlot(EquipmentSlot.FEET, new ItemStack(Items.DIAMOND_BOOTS));
            mc.level.addEntity(p);
            players.add(p.getId());
        }
        return true;
    }

    @Override
    public void removePlayers() {
        for (int id : players) {
            mc.level.removeEntity(id, Entity.RemovalReason.DISCARDED);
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
        String line = s == null ? "no frames" : s.format();
        OcclusionCuller c = PerformanceEngine.culler();
        if (c != null && PerformanceEngine.entityCulling) {
            line += " | culled " + c.lastHidden() + " of " + c.lastChecked();
        }
        return line;
    }

    @Override
    public void shot(String name) {
        Screenshot.grab(mc.gameDirectory, shotPrefix + "-render-" + name + ".png", mc.getMainRenderTarget(), 1,
                msg -> LumoraClient.LOG.info("Render bench screenshot: {}", msg.getString()));
    }
}
