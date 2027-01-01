package dev.lumora.client.render;

import com.mojang.blaze3d.platform.GLX;
import com.mojang.blaze3d.platform.GlStateManager;
import dev.lumora.client.perf.FrameCounter;
import dev.lumora.core.cosmetics.AttachPoint;
import dev.lumora.core.cosmetics.Cosmetics;
import dev.lumora.core.cosmetics.CosmeticsModule;
import dev.lumora.core.cosmetics.EmotePose;
import dev.lumora.core.cosmetics.PetFrame;
import dev.lumora.core.cosmetics.PlayerFrame;
import dev.lumora.core.cosmetics.PlayerInput;
import dev.lumora.core.cosmetics.RenderMode;
import dev.lumora.core.cosmetics.model.CosmeticMesh;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.AbstractClientPlayerEntity;
import net.minecraft.client.render.BufferBuilder;
import net.minecraft.client.render.DiffuseLighting;
import net.minecraft.client.render.Tessellator;
import net.minecraft.client.render.VertexFormats;
import net.minecraft.client.render.entity.model.PlayerEntityModel;
import net.minecraft.client.render.model.ModelPart;
import net.minecraft.entity.Entity;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;
import org.lwjgl.opengl.GL11;

import java.util.HashMap;
import java.util.Map;

/**
 * Lumora "Cosmetics & Emotes" for this legacy Minecraft version: while a player is drawn (PlayerEntityRenderer.render)
 * its frame from the core is current; the model mixin applies the emote pose, the renderer the whole-body transform
 * and the cosmetics feature draws the cosmetic meshes with the tessellator after each model part's GL transform.
 */
public final class CosmeticsRender {
    private CosmeticsRender() {
    }

    private static final float SCALE = 0.0625f;
    private static final PlayerInput INPUT = new PlayerInput();
    private static final Map<String, Identifier> IDS = new HashMap<>();
    /** The ids of the players' skins as text, for the core. */
    private static final Map<Identifier, String> SKINS = new HashMap<>();
    /** Set while the cosmetics menu draws the preview player. */
    public static boolean preview;
    /** Cosmetic vertices drawn and model poses changed by an emote (smoke test). */
    public static int vertices;
    public static int posed;
    private static PlayerFrame current;
    private static AbstractClientPlayerEntity currentPlayer;
    private static int depth;

    /** PlayerEntityRenderer.render starts: the player's frame becomes current ({@code null}: nothing to do). */
    public static void begin(AbstractClientPlayerEntity p, float partial) {
        depth++;
        current = null;
        currentPlayer = p;
        Cosmetics c = Cosmetics.get();
        if (c != null && p != null) {
            current = c.frame(input(p, partial));
        }
    }

    /** What the core wants to know about a player this frame. */
    private static PlayerInput input(AbstractClientPlayerEntity p, float partial) {
        MinecraftClient mc = MinecraftClient.getInstance();
        PlayerInput in = INPUT.reset();
        in.id = p.getUuid();
        in.self = p == mc.player;
        in.preview = preview && in.self;
        in.age = p.ticksAlive + partial;
        double dx = p.x - p.prevX;
        double dz = p.z - p.prevZ;
        in.groundSpeed = (float) Math.sqrt(dx * dx + dz * dz);
        in.verticalSpeed = (float) (p.y - p.prevY);
        in.onGround = p.onGround;
        in.sneaking = p.isSneaking();
        in.sprinting = p.isSprinting();
        in.gliding = false; // no elytra before 1.9
        in.invisible = p.isInvisible();
        in.firstPerson = in.self && mc.options.perspective == 0;
        in.seenFromFront = in.self && mc.options.perspective == 2;
        in.underwater = p.isSubmergedIn(net.minecraft.block.material.Material.WATER);
        float body = p.prevBodyYaw + (p.bodyYaw - p.prevBodyYaw) * partial;
        float head = p.prevHeadYaw + (p.headYaw - p.prevHeadYaw) * partial;
        in.headYaw = wrap(head - body);
        in.headPitch = p.prevPitch + (p.pitch - p.prevPitch) * partial;
        in.bodyYaw = body;
        in.x = p.prevTickX + (p.x - p.prevTickX) * partial;
        in.y = p.prevTickY + (p.y - p.prevTickY) * partial;
        in.z = p.prevTickZ + (p.z - p.prevTickZ) * partial;
        in.riding = p.hasVehicle() || p.isSleeping() || p.deathTime > 0;
        in.drop = in.sneaking && !in.self ? 0.125f : 0;
        // the names of the two are swapped here: getCapeId() is the skin, getSkinId() the cape (null without one)
        in.skin = SKINS.computeIfAbsent(p.getCapeId(), Identifier::toString);
        in.slim = "slim".equals(p.getModel());
        in.blocks = CosmeticsRender::top;
        in.frame = FrameCounter.current();
        return in;
    }

    private static final java.util.List<net.minecraft.util.math.Box> BOXES = new java.util.ArrayList<>();

    /** How high one stands on this block, for pets: 0 without a collision box, NaN while the chunk is not loaded. */
    private static double top(int x, int y, int z) {
        var world = MinecraftClient.getInstance().world;
        if (world == null || y < 0 || y > 255) {
            return world == null ? Double.NaN : 0;
        }
        var chunk = world.getChunk(x >> 4, z >> 4);
        if (chunk == null || chunk.isEmpty()) {
            return Double.NaN;
        }
        var pos = new net.minecraft.util.math.BlockPos(x, y, z);
        var state = world.getBlockState(pos);
        if (state.getBlock() == net.minecraft.block.Blocks.AIR) {
            return 0;
        }
        BOXES.clear();
        var space = new net.minecraft.util.math.Box(x, y, z, x + 1, y + 2, z + 1);
        state.getBlock().appendCollisionBoxes(world, pos, state, space, BOXES, null);
        double top = 0;
        for (var box : BOXES) {
            top = Math.max(top, box.maxY - y);
        }
        return top;
    }

    private static float wrap(float degrees) {
        float d = degrees % 360f;
        if (d >= 180f) {
            d -= 360f;
        }
        if (d < -180f) {
            d += 360f;
        }
        return d;
    }

    /** PlayerEntityRenderer.render ends. */
    public static void end() {
        depth = Math.max(0, depth - 1);
        if (depth == 0) {
            current = null;
            currentPlayer = null;
        }
    }

    /** After PlayerEntityModel.setAngles: the emote moves the parts it animates (only while the player is drawn). */
    public static void pose(PlayerEntityModel model, Object entity) {
        PlayerFrame frame = current;
        if (frame == null || entity != currentPlayer || !frame.pose().active()) {
            return;
        }
        EmotePose p = frame.pose();
        part(model.head, p, AttachPoint.HEAD);
        part(model.body, p, AttachPoint.BODY);
        part(model.rightArm, p, AttachPoint.RIGHT_ARM);
        part(model.leftArm, p, AttachPoint.LEFT_ARM);
        part(model.rightLeg, p, AttachPoint.RIGHT_LEG);
        part(model.leftLeg, p, AttachPoint.LEFT_LEG);
        // Minecraft copied the parts into the outer layer before; copy again
        copy(model.head, model.hat);
        copy(model.body, model.jacket);
        copy(model.leftArm, model.leftSleeve);
        copy(model.rightArm, model.rightSleeve);
        copy(model.leftLeg, model.leftPants);
        copy(model.rightLeg, model.rightPants);
        posed++;
    }

    /** Angles in posX/posY/posZ, rotation point in pivotX/Y/Z (Legacy Yarn names). */
    private static void part(ModelPart m, EmotePose p, AttachPoint point) {
        int i = point.ordinal();
        if (!p.moves(i)) {
            return;
        }
        m.posX = p.rotation(i, 0, m.posX);
        m.posY = p.rotation(i, 1, m.posY);
        m.posZ = p.rotation(i, 2, m.posZ);
        m.pivotX = p.position(i, 0, m.pivotX);
        m.pivotY = p.position(i, 1, m.pivotY);
        m.pivotZ = p.position(i, 2, m.pivotZ);
    }

    private static void copy(ModelPart from, ModelPart to) {
        to.posX = from.posX;
        to.posY = from.posY;
        to.posZ = from.posZ;
        to.pivotX = from.pivotX;
        to.pivotY = from.pivotY;
        to.pivotZ = from.pivotZ;
    }

    /** After the body turn: sitting, lying, spinning, growing and vanishing move the whole player (GL matrix at the feet, y up). */
    public static void root() {
        PlayerFrame frame = current;
        if (frame == null || !frame.pose().hasRoot()) {
            return;
        }
        EmotePose p = frame.pose();
        GlStateManager.translate(p.rootX(), p.rootY(), p.rootZ());
        if (p.rootRotZ() != 0) {
            GlStateManager.rotate((float) Math.toDegrees(p.rootRotZ()), 0, 0, 1);
        }
        if (p.rootRotY() != 0) {
            GlStateManager.rotate((float) Math.toDegrees(p.rootRotY()), 0, 1, 0);
        }
        if (p.rootRotX() != 0) {
            GlStateManager.rotate((float) Math.toDegrees(p.rootRotX()), 1, 0, 0);
        }
        if (p.hasScale()) {
            GlStateManager.scale(p.scaleX(), p.scaleY(), p.scaleZ());
        }
    }

    /** How white the player drawn now is, 0 to 1: an emote can make it flash like a creeper. */
    public static float flash(net.minecraft.entity.LivingEntity entity) {
        PlayerFrame frame = entity == currentPlayer ? current : null;
        return frame == null ? 0 : frame.pose().flash();
    }

    private static ModelPart partOf(PlayerEntityModel model, AttachPoint point) {
        return switch (point) {
            case HEAD -> model.head;
            case BODY -> model.body;
            case RIGHT_ARM -> model.rightArm;
            case LEFT_ARM -> model.leftArm;
            case RIGHT_LEG -> model.rightLeg;
            case LEFT_LEG -> model.leftLeg;
            case ROOT -> null;
        };
    }

    /** From the cosmetics feature (GL matrix = the model's space): every cosmetic part after its model part. */
    public static void draw(PlayerEntityModel model, AbstractClientPlayerEntity player, float partial) {
        PlayerFrame frame = current;
        if (frame == null || player != currentPlayer || frame.count() == 0 || player.isInvisible()) {
            return;
        }
        GlStateManager.disableCull();
        GlStateManager.color(1f, 1f, 1f, 1f);
        for (int i = 0; i < frame.count(); i++) {
            PlayerFrame.Item item = frame.item(i);
            CosmeticMesh mesh = item.mesh();
            if (mesh.isEmpty()) {
                continue;
            }
            start(item.texture(), item.render(), item.color());
            for (AttachPoint point : AttachPoint.values()) {
                int n = mesh.vertices(point);
                if (n == 0) {
                    continue;
                }
                GlStateManager.pushMatrix();
                ModelPart part = partOf(model, point);
                if (part != null) {
                    part.preRender(SCALE);
                }
                emit(mesh.data(point), n);
                GlStateManager.popMatrix();
            }
            if (item.render() == RenderMode.EMISSIVE) {
                light(player.getLightmapCoordinates(partial));
            }
            stop(item.render());
        }
        GlStateManager.enableCull();
        GlStateManager.color(1f, 1f, 1f, 1f);
    }

    /** Texture, colour and GL state of one cosmetic; {@link #stop} takes the state back. */
    private static void start(String texture, RenderMode render, int c) {
        MinecraftClient.getInstance().getTextureManager().bindTexture(IDS.computeIfAbsent(texture, Identifier::new));
        GlStateManager.color((c >> 16 & 255) / 255f, (c >> 8 & 255) / 255f, (c & 255) / 255f, (c >>> 24) / 255f);
        if (render != RenderMode.CUTOUT) {
            GlStateManager.enableBlend();
            GlStateManager.blendFunc(770, 771);
        }
        if (render == RenderMode.EMISSIVE) {
            GlStateManager.disableLighting();
            GLX.gl13MultiTexCoord2f(GLX.lightmapTextureUnit, 240f, 240f);
        }
    }

    private static void stop(RenderMode render) {
        if (render == RenderMode.EMISSIVE) {
            GlStateManager.enableLighting();
        }
        if (render != RenderMode.CUTOUT) {
            GlStateManager.disableBlend();
        }
    }

    private static void light(int light) {
        GLX.gl13MultiTexCoord2f(GLX.lightmapTextureUnit, light % 65536, light / 65536);
    }

    private static void emit(float[] d, int n) {
        Tessellator t = Tessellator.getInstance();
        BufferBuilder b = t.getBuffer();
        b.begin(GL11.GL_QUADS, VertexFormats.POSITION_TEXTURE_NORMAL);
        for (int v = 0; v < n; v++) {
            int o = v * CosmeticMesh.STRIDE;
            b.vertex(d[o], d[o + 1], d[o + 2]).texture(d[o + 3], d[o + 4]).normal(d[o + 5], d[o + 6], d[o + 7]).next();
        }
        t.draw();
        vertices += n;
    }

    /**
     * In first person Minecraft leaves out the own player, and with it its pets: draw them by themselves then. Called after
     * the entities of the world (lightmap on, the GL matrix at the camera); the block entities, which come next, set the
     * lighting and the light again.
     */
    public static void pets(Entity camera, float partial) {
        MinecraftClient mc = MinecraftClient.getInstance();
        AbstractClientPlayerEntity p = mc.player;
        Cosmetics c = Cosmetics.get();
        if (c == null || p == null || mc.world == null || mc.options.perspective != 0 || camera != p || p.isSleeping() || p.isSpectator()
                || p.isInvisible() || !CosmeticsModule.petsInFirstPerson()) {
            return;
        }
        PetFrame f = c.pets(input(p, partial));
        if (f.count() == 0) {
            return;
        }
        double cx = p.prevTickX + (p.x - p.prevTickX) * partial;
        double cy = p.prevTickY + (p.y - p.prevTickY) * partial;
        double cz = p.prevTickZ + (p.z - p.prevTickZ) * partial;
        DiffuseLighting.enableNormally();
        GlStateManager.disableCull();
        for (int i = 0; i < f.count(); i++) {
            PetFrame.Pet pet = f.pet(i);
            // the light at its own place; inside a block, where it is dark, the player's
            int light = mc.world.getLight(new BlockPos(pet.x(), pet.y() + 0.3, pet.z()), 0);
            light(light != 0 ? light : p.getLightmapCoordinates(partial));
            start(pet.texture(), pet.render(), pet.color());
            GlStateManager.pushMatrix();
            GlStateManager.translate(pet.x() - cx, pet.y() - cy, pet.z() - cz);
            emit(pet.data(), pet.vertices());
            GlStateManager.popMatrix();
            stop(pet.render());
        }
        GlStateManager.enableCull();
        GlStateManager.color(1f, 1f, 1f, 1f);
    }
}
