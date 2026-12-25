package dev.lumora.client.perf;

import dev.lumora.client.LumoraClient;
import dev.lumora.core.perf.OcclusionCuller;
import dev.lumora.core.perf.PerformanceEngine;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Leashable;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.FishingHook;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.status.ChunkStatus;

/**
 * Minecraft 26.1.2 side of the occlusion culler: the opaque full blocks of the client world (read on the culling thread)
 * and the rules for entities that are never culled because something of them can be seen through walls (name tags,
 * glowing outlines, leashes, fishing lines, players with their elytra trails).
 */
public final class Culling {
    private static OcclusionCuller culler;
    private static ClientLevel lastLevel;

    private Culling() {
    }

    /** Creates the culler (client start). */
    public static void init() {
        culler = new OcclusionCuller(Culling::section, msg -> LumoraClient.LOG.warn(msg));
        PerformanceEngine.culler(culler);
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

    /** Blocks of a section changed (client thread). */
    public static void invalidate(int sx, int sy, int sz) {
        OcclusionCuller c = culler;
        if (c != null && PerformanceEngine.entityCulling) {
            c.invalidate(sx, sy, sz);
        }
    }

    /**
     * Players that are always drawn completely: the own one and the one looked through, and all whose body or effects
     * reach far out of their box or can be seen through walls (glowing, gliding with an elytra or its trail still in the
     * air, sleeping, emoting, riding or ridden, spin attack, dying, getting up after swimming).
     */
    public static boolean neverCullPlayer(Player p, Minecraft mc) {
        return p == mc.player || p == mc.getCameraEntity() || p.isFallFlying() || ((TrailOwner) p).lumora$trailing()
                || p.isPassenger() || p.isVehicle() || p.isSleeping() || dev.lumora.core.cosmetics.Cosmetics.emoting(p.getUUID())
                || p.isAutoSpinAttack() || p.deathTime > 0 || p.getSwimAmount(1) > 0 && !p.isVisuallySwimming()
                || mc.shouldEntityAppearGlowing(p);
    }

    /** The hidden player whose name tag shows and whose render state Minecraft extracts next, or null (render thread). */
    private static Player nameOnly;

    /** Decided for every player right before its render state is extracted; null: draw as usual. */
    public static void nameOnly(Player p) {
        nameOnly = p;
    }

    /** Whether only the name tag of this entity is wanted, valid once: figures in menus are never affected. */
    public static boolean takeNameOnly(Entity entity) {
        if (nameOnly != entity) {
            return false;
        }
        nameOnly = null;
        return true;
    }

    /** Entities that are always drawn: parts of them can be seen through walls or outside their box. */
    public static boolean neverCull(Entity entity, Minecraft mc) {
        return entity instanceof Player || entity instanceof FishingHook
                || entity instanceof Leashable l && l.getLeashHolder() != null
                || mc.shouldEntityAppearGlowing(entity);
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
