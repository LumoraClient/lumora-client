package dev.lumora.client.perf;

import dev.lumora.client.LumoraClient;
import dev.lumora.client.mixin.perf.CameraAccessor;
import dev.lumora.core.perf.BlockEntityKind;
import dev.lumora.core.perf.OcclusionCuller;
import dev.lumora.core.perf.PerformanceEngine;
import net.minecraft.block.BlockState;
import net.minecraft.block.entity.BannerBlockEntity;
import net.minecraft.block.entity.BlockEntity;
import net.minecraft.block.entity.ChestBlockEntity;
import net.minecraft.block.entity.EnderChestBlockEntity;
import net.minecraft.block.entity.ShulkerBoxBlockEntity;
import net.minecraft.block.entity.SignBlockEntity;
import net.minecraft.block.entity.SkullBlockEntity;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.entity.Entity;
import net.minecraft.entity.mob.MobEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.entity.projectile.FishingBobberEntity;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.ChunkSection;

/**
 * Minecraft 1.12.2 side of the occlusion culler: the opaque full blocks of the client world (read on the culling
 * thread) and the rules for entities that are never culled because something of them can be seen through walls (name
 * tags, glowing outlines, leashes, fishing lines). Tested from where the camera really is, in third person as well.
 */
public final class Culling {
    private static OcclusionCuller culler;
    private static ClientWorld lastWorld;
    /** The player of whom only the name tag is drawn: marked right before the dispatcher draws it, valid for this one call. */
    private static Entity nameOnly;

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

    /** Start of a frame's entity pass (render thread): the camera entity and the frame's tick delta. */
    public static void frame(Entity camera, float tickDelta) {
        nameOnly = null;
        OcclusionCuller c = culler;
        if (c == null || !PerformanceEngine.entityCulling || camera == null) {
            return;
        }
        ClientWorld world = MinecraftClient.getInstance().world;
        if (world != lastWorld) {
            lastWorld = world;
            c.reset();
        }
        // from the matrices of this frame: eye height, bobbing, third person (front, back, freelook) and sleeping included
        Vec3d eye = CameraAccessor.lumora$position();
        double x = camera.prevTickX + (camera.x - camera.prevTickX) * tickDelta + eye.x;
        double y = camera.prevTickY + (camera.y - camera.prevTickY) * tickDelta + eye.y;
        double z = camera.prevTickZ + (camera.z - camera.prevTickZ) * tickDelta + eye.z;
        c.frame(x, y, z);
    }

    /** A block changed (client thread). */
    public static void invalidate(int blockX, int blockY, int blockZ) {
        OcclusionCuller c = culler;
        if (c != null && PerformanceEngine.entityCulling) {
            c.invalidate(blockX >> 4, blockY >> 4, blockZ >> 4);
        }
    }

    /** Entities that are always drawn: parts of them can be seen through walls or outside their box. */
    public static boolean neverCull(Entity entity) {
        return entity instanceof PlayerEntity player && drawnWhole(player) || entity instanceof FishingBobberEntity || entity.ignoreCameraFrustum
                || entity.isGlowing() || entity instanceof MobEntity m && m.isLeashed();
    }

    /**
     * Players that are always drawn completely: all of them without the player optimization, otherwise the own one, the one
     * looked through, sleeping ones (drawn away from their box), those that ride or are ridden, that fly with an elytra or still
     * have a Lumora elytra trail, and everybody while a spectator shows the outlines of all players.
     */
    private static boolean drawnWhole(PlayerEntity player) {
        MinecraftClient mc = MinecraftClient.getInstance();
        return !PerformanceEngine.players || player == mc.player || player == mc.getCameraEntity() || player.isSleeping() || dev.lumora.core.cosmetics.Cosmetics.emoting(player.getUuid())
                || player.hasMount() || player.hasPassengers() || player.method_13055() /* isFallFlying */
                || ((TrailOwner) player).lumora$trailing() || mc.player.isSpectator() && mc.options.spectatorOutlines.isPressed();
    }

    /** The player is hidden but the name shows: only the name tag is drawn by the draw call that follows. */
    public static void nameOnly(Entity player) {
        nameOnly = player;
    }

    /** Whether only the name tag of this entity is drawn now; the mark is used up. */
    public static boolean takeNameOnly(Entity entity) {
        if (nameOnly == null) {
            return false;
        }
        boolean marked = nameOnly == entity;
        nameOnly = null;
        return marked;
    }

    /** Kind of a block entity whose view distance can be shortened, or null. */
    public static BlockEntityKind kind(BlockEntity blockEntity) {
        if (blockEntity instanceof SignBlockEntity) {
            return BlockEntityKind.SIGN;
        }
        if (blockEntity instanceof ChestBlockEntity || blockEntity instanceof EnderChestBlockEntity
                || blockEntity instanceof ShulkerBoxBlockEntity) {
            return BlockEntityKind.CHEST;
        }
        if (blockEntity instanceof SkullBlockEntity) {
            return BlockEntityKind.HEAD;
        }
        return blockEntity instanceof BannerBlockEntity ? BlockEntityKind.BANNER : null;
    }

    /** Culling thread: the opaque full blocks of a section, or null if it is not loaded. */
    private static long[] section(int sx, int sy, int sz) {
        ClientWorld world = MinecraftClient.getInstance().world;
        if (world == null) {
            return null;
        }
        if (sy < 0 || sy >= 16) {
            return OcclusionCuller.EMPTY;
        }
        Chunk chunk = world.getChunk(sx, sz);
        if (chunk == null || chunk.isEmpty()) {
            return null;
        }
        ChunkSection section = chunk.getBlockStorage()[sy];
        if (section == null || section.isEmpty()) {
            return OcclusionCuller.EMPTY;
        }
        long[] bits = new long[64];
        for (int y = 0; y < 16; y++) {
            for (int z = 0; z < 16; z++) {
                for (int x = 0; x < 16; x++) {
                    BlockState state = section.getBlockState(x, y, z);
                    if (state.isFullBoundsCubeForCulling()) {
                        int i = y << 8 | z << 4 | x;
                        bits[i >>> 6] |= 1L << (i & 63);
                    }
                }
            }
        }
        return bits;
    }
}
