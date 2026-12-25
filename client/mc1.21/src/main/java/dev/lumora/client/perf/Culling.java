package dev.lumora.client.perf;

import dev.lumora.client.LumoraClient;
import dev.lumora.core.perf.BlockEntityKind;
import dev.lumora.core.perf.OcclusionCuller;
import dev.lumora.core.perf.PerformanceEngine;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Leashable;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.FishingHook;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.entity.BannerBlockEntity;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.block.entity.EnderChestBlockEntity;
import net.minecraft.world.level.block.entity.ShulkerBoxBlockEntity;
import net.minecraft.world.level.block.entity.SignBlockEntity;
import net.minecraft.world.level.block.entity.SkullBlockEntity;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.status.ChunkStatus;

/**
 * Minecraft 1.21 side of the occlusion culler: the opaque full blocks of the client world (read on the culling thread)
 * and the rules for entities that are never culled because something of them can be seen through walls (name tags,
 * glowing outlines, leashes, fishing lines, players with their elytra trails).
 */
public final class Culling {
    private static OcclusionCuller culler;
    private static ClientLevel lastLevel;
    /**
     * The entity whose name tag is all that is drawn of it (a hidden player whose name shows), or null. Set by the
     * visibility check right before the entity is drawn, cleared by the next check and at the end of the world part of the
     * frame. Render thread only.
     */
    public static Entity nameOnly;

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

    /** Entities that are always drawn: parts of them can be seen through walls or outside their box. */
    public static boolean neverCull(Entity entity, Minecraft mc) {
        return entity instanceof Player || entity instanceof FishingHook
                || entity instanceof Leashable l && l.getLeashHolder() != null
                || mc.shouldEntityAppearGlowing(entity);
    }

    /**
     * Players that are always drawn as a whole, also with "Players" on: the own one, those with something that reaches
     * out of the checked box or shows through walls (glowing, elytra and its trail, riding, sleeping) and those whose body
     * lies or spins outside their bounding box (dying, riptide, getting up after swimming).
     */
    public static boolean neverCullPlayer(Player p, Minecraft mc) {
        return p == mc.player || p == mc.getCameraEntity()
                || p.isFallFlying() || hasTrail((TrailOwner) p)
                || p.isPassenger() || p.isVehicle() || p.isSleeping() || dev.lumora.core.cosmetics.Cosmetics.emoting(p.getUUID())
                || p.deathTime > 0 || p.isAutoSpinAttack() || p.getSwimAmount(1f) > 0 && !p.isVisuallySwimming()
                || mc.shouldEntityAppearGlowing(p);
    }

    /** Whether an elytra trail of the player can still be in the air (almost always answered without asking for the time). */
    private static boolean hasTrail(TrailOwner p) {
        long until = p.lumora$trailUntil();
        if (until == 0) {
            return false;
        }
        if (System.currentTimeMillis() < until) {
            return true;
        }
        p.lumora$trailUntil(0);
        return false;
    }

    /** Kind of a block entity whose view distance can be shortened, or null. */
    public static BlockEntityKind kind(BlockEntity b) {
        if (b instanceof ChestBlockEntity || b instanceof EnderChestBlockEntity || b instanceof ShulkerBoxBlockEntity) {
            return BlockEntityKind.CHEST;
        }
        if (b instanceof SignBlockEntity) {
            return BlockEntityKind.SIGN;
        }
        if (b instanceof SkullBlockEntity) {
            return BlockEntityKind.HEAD;
        }
        return b instanceof BannerBlockEntity ? BlockEntityKind.BANNER : null;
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
        if (section == null || section.hasOnlyAir() || !section.maybeHas(s -> s.isSolidRender(EmptyBlockGetter.INSTANCE, BlockPos.ZERO))) {
            return OcclusionCuller.EMPTY;
        }
        long[] bits = new long[64];
        for (int y = 0; y < 16; y++) {
            for (int z = 0; z < 16; z++) {
                for (int x = 0; x < 16; x++) {
                    if (section.getBlockState(x, y, z).isSolidRender(EmptyBlockGetter.INSTANCE, BlockPos.ZERO)) {
                        int i = y << 8 | z << 4 | x;
                        bits[i >>> 6] |= 1L << (i & 63);
                    }
                }
            }
        }
        return bits;
    }
}
