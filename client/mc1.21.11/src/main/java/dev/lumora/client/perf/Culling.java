package dev.lumora.client.perf;

import dev.lumora.client.LumoraClient;
import dev.lumora.client.platform.Hooks;
import dev.lumora.core.perf.OcclusionCuller;
import dev.lumora.core.perf.Particles;
import dev.lumora.core.perf.PerformanceEngine;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Leashable;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.FishingHook;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.status.ChunkStatus;

/**
 * Minecraft 1.21.11 side of the occlusion culler: the opaque full blocks of the client world (read on the culling thread)
 * and the rules for entities that are never culled because something of them can be seen through walls (name tags,
 * glowing outlines, leashes, fishing lines, players with their elytra trails).
 */
public final class Culling {
    private static OcclusionCuller culler;
    private static ClientLevel lastLevel;
    private static boolean world;

    private Culling() {
    }

    /** Creates the culler (client start) and keeps the remembered light of the particles fresh. */
    public static void init() {
        culler = new OcclusionCuller(Culling::section, msg -> LumoraClient.LOG.warn(msg));
        PerformanceEngine.culler(culler);
        Hooks.onEndTick(Culling::endTick);
    }

    private static void endTick(Minecraft mc) {
        if (mc.level != null && !mc.level.tickRateManager().runsNormally()) {
            Particles.clock++; // frozen world: the particles stand still, but the light around them may change
        }
    }

    /** The culler while entity culling is switched on, otherwise null. */
    public static OcclusionCuller active() {
        return PerformanceEngine.entityCulling ? culler : null;
    }

    /** Start of a frame's entity selection (render thread). */
    public static void frame(double camX, double camY, double camZ) {
        OcclusionCuller c = culler;
        if (c == null || !PerformanceEngine.entityCulling) {
            return;
        }
        ClientLevel level = Minecraft.getInstance().level;
        if (level != lastLevel) {
            lastLevel = level;
            c.reset();
        }
        c.frame(camX, camY, camZ);
    }

    /** Whether the world part of a frame is being drawn (render thread). */
    public static boolean world() {
        return world;
    }

    public static void world(boolean drawing) {
        world = drawing;
    }

    /** Blocks of a section changed (client thread). */
    public static void invalidate(int sx, int sy, int sz) {
        OcclusionCuller c = culler;
        if (c != null && PerformanceEngine.entityCulling) {
            c.invalidate(sx, sy, sz);
        }
    }

    /** Entities that are always drawn: parts of them can be seen through walls or outside their box. */
    public static boolean neverCull(Entity entity, Minecraft mc) {
        return entity instanceof Player || entity instanceof FishingHook
                || entity instanceof Leashable l && l.getLeashHolder() != null
                || mc.shouldEntityAppearGlowing(entity);
    }

    /**
     * Players that are always drawn completely, with the optimization for players: the own one and the camera, and those
     * of whom something can be seen through walls (glowing) or that reach far out of their box (elytra and its Lumora
     * trail, riptide, lying or falling down, riding).
     */
    public static boolean neverCullPlayer(AbstractClientPlayer p, Minecraft mc) {
        return p == mc.player || p == mc.getCameraEntity() || p.isFallFlying() || ((PlayerCull) p).lumora$trailing()
                || p.isPassenger() || p.isVehicle() || p.isSleeping() || dev.lumora.core.cosmetics.Cosmetics.emoting(p.getUUID()) || p.deathTime > 0 || p.isAutoSpinAttack()
                || p.getSwimAmount(1) > 0 && !p.isVisuallySwimming() || mc.shouldEntityAppearGlowing(p);
    }

    /** Culling thread: the opaque full blocks of a section, or null if it is not loaded. */
    private static long[] section(int sx, int sy, int sz) {
        ClientLevel level = Minecraft.getInstance().level;
        if (level == null) {
            return null;
        }
        int index = level.getSectionIndexFromSectionY(sy);
        if (index < 0 || index >= level.getSectionsCount()) {
            return OcclusionCuller.EMPTY;
        }
        LevelChunk chunk = level.getChunkSource().getChunk(sx, sz, ChunkStatus.FULL, false);
        if (chunk == null) {
            return null;
        }
        LevelChunkSection section = chunk.getSection(index);
        if (section == null || section.hasOnlyAir() || !section.maybeHas(BlockBehaviour.BlockStateBase::isSolidRender)) {
            return OcclusionCuller.EMPTY;
        }
        long[] bits = new long[64];
        for (int y = 0; y < 16; y++) {
            for (int z = 0; z < 16; z++) {
                for (int x = 0; x < 16; x++) {
                    if (section.getBlockState(x, y, z).isSolidRender()) {
                        int i = y << 8 | z << 4 | x;
                        bits[i >>> 6] |= 1L << (i & 63);
                    }
                }
            }
        }
        return bits;
    }
}
