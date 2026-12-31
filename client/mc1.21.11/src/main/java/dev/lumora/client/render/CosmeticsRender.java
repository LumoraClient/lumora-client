package dev.lumora.client.render;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.math.Axis;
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
import dev.lumora.core.perf.ShadowPass;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.model.player.PlayerModel;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.Identifier;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Avatar;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.player.PlayerModelType;
import net.minecraft.world.entity.player.PlayerSkin;
import net.minecraft.world.phys.Vec3;

import java.util.HashMap;
import java.util.Map;

/**
 * Lumora "Cosmetics & Emotes" for this Minecraft version: hands the core what a player does this frame (while the
 * render state is extracted), applies the emote pose to the model parts and the whole body, and submits the cosmetic
 * meshes attached to the model parts. Everything else is computed by the version-independent core.
 */
public final class CosmeticsRender {
    private CosmeticsRender() {
    }

    private static final int FULL_BRIGHT = 0xF000F0;
    private static final PlayerInput INPUT = new PlayerInput();
    private static final Map<String, Identifier> IDS = new HashMap<>();
    /** The ids of the players' skins as text, for the core. */
    private static final Map<Identifier, String> SKINS = new HashMap<>();
    /** Set while the cosmetics menu extracts the preview player. */
    public static boolean preview;
    /** Cosmetic vertices handed to the renderer and model poses changed by an emote (smoke test). */
    public static int vertices;
    public static int posed;

    /** The player's frame, built while its render state is extracted ({@code null}: nothing to do). */
    public static PlayerFrame frame(Avatar entity, AvatarRenderState state, float partial) {
        Cosmetics c = Cosmetics.get();
        if (c == null || !(entity instanceof Player p)) {
            return null;
        }
        PlayerInput in = input(p, partial);
        in.headYaw = state.yRot;
        in.headPitch = state.xRot;
        in.bodyYaw = state.bodyRot;
        in.limbSwing = state.walkAnimationPos;
        in.limbAmount = state.walkAnimationSpeed;
        return c.frame(in);
    }

    /** What the core wants to know about a player this frame, as far as its pets need it too. */
    private static PlayerInput input(Player p, float partial) {
        Minecraft mc = Minecraft.getInstance();
        PlayerInput in = INPUT.reset();
        in.id = p.getUUID();
        in.self = p == mc.player;
        in.preview = preview && in.self;
        in.age = p.tickCount + partial;
        double dx = p.getX() - p.xo;
        double dz = p.getZ() - p.zo;
        in.groundSpeed = (float) Math.sqrt(dx * dx + dz * dz);
        in.verticalSpeed = (float) (p.getY() - p.yo);
        in.onGround = p.onGround();
        in.sneaking = p.isCrouching();
        in.sprinting = p.isSprinting();
        in.swimming = p.isVisuallySwimming();
        in.gliding = p.isFallFlying();
        in.invisible = p.isInvisible();
        in.firstPerson = in.self && mc.options.getCameraType().isFirstPerson();
        in.seenFromFront = in.self && mc.options.getCameraType().isMirrored();
        in.underwater = p.isUnderWater();
        in.bodyYaw = Mth.rotLerp(partial, p.yBodyRotO, p.yBodyRot);
        in.headYaw = Mth.wrapDegrees(Mth.rotLerp(partial, p.yHeadRotO, p.yHeadRot) - in.bodyYaw);
        in.headPitch = p.getViewXRot(partial);
        in.x = p.xOld + (p.getX() - p.xOld) * partial;
        in.y = p.yOld + (p.getY() - p.yOld) * partial;
        in.z = p.zOld + (p.getZ() - p.zOld) * partial;
        in.scale = p.getScale();
        in.riding = p.isPassenger() || p.isSleeping() || p.isDeadOrDying();
        in.drop = in.sneaking ? 0.125f : 0;
        if (p instanceof AbstractClientPlayer a) {
            PlayerSkin skin = a.getSkin();
            in.skin = SKINS.computeIfAbsent(skin.body().texturePath(), Identifier::toString);
            in.slim = skin.model() == PlayerModelType.SLIM;
        }
        in.blocks = CosmeticsRender::top;
        in.frame = FrameCounter.current();
        return in;
    }

    /** After PlayerModel.setupAnim: the emote moves the parts it animates. */
    public static void pose(PlayerModel model, PlayerFrame frame) {
        if (frame == null || !frame.pose().active()) {
            return;
        }
        EmotePose p = frame.pose();
        part(model.head, p, AttachPoint.HEAD);
        part(model.body, p, AttachPoint.BODY);
        part(model.rightArm, p, AttachPoint.RIGHT_ARM);
        part(model.leftArm, p, AttachPoint.LEFT_ARM);
        part(model.rightLeg, p, AttachPoint.RIGHT_LEG);
        part(model.leftLeg, p, AttachPoint.LEFT_LEG);
        posed++;
    }

    private static void part(ModelPart m, EmotePose p, AttachPoint point) {
        int i = point.ordinal();
        if (!p.moves(i)) {
            return;
        }
        m.xRot = p.rotation(i, 0, m.xRot);
        m.yRot = p.rotation(i, 1, m.yRot);
        m.zRot = p.rotation(i, 2, m.zRot);
        m.x = p.position(i, 0, m.x);
        m.y = p.position(i, 1, m.y);
        m.z = p.position(i, 2, m.z);
    }

    /** After the body turn (setupRotations): sitting, lying, spinning, growing and vanishing move the whole player. */
    public static void root(PoseStack pose, PlayerFrame frame) {
        if (frame == null || !frame.pose().hasRoot()) {
            return;
        }
        EmotePose p = frame.pose();
        pose.translate(p.rootX(), p.rootY(), p.rootZ());
        if (p.rootRotZ() != 0) {
            pose.mulPose(Axis.ZP.rotation(p.rootRotZ()));
        }
        if (p.rootRotY() != 0) {
            pose.mulPose(Axis.YP.rotation(p.rootRotY()));
        }
        if (p.rootRotX() != 0) {
            pose.mulPose(Axis.XP.rotation(p.rootRotX()));
        }
        if (p.hasScale()) {
            pose.scale(p.scaleX(), p.scaleY(), p.scaleZ());
        }
    }

    /** How white the player drawn now is, 0 to 1: an emote can make it flash like a creeper. */
    public static float flash(PlayerFrame frame) {
        return frame == null ? 0 : frame.pose().flash();
    }

    private static final net.minecraft.core.BlockPos.MutableBlockPos POS = new net.minecraft.core.BlockPos.MutableBlockPos();

    /** How high one stands on this block, for pets: 0 without a collision shape, NaN while the chunk is not loaded. */
    private static double top(int x, int y, int z) {
        var level = Minecraft.getInstance().level;
        var chunk = level == null ? null : level.getChunkSource().getChunkNow(x >> 4, z >> 4);
        if (chunk == null) {
            return Double.NaN;
        }
        var state = chunk.getBlockState(POS.set(x, y, z));
        if (state.isAir()) {
            return 0;
        }
        var shape = state.getCollisionShape(level, POS);
        return shape.isEmpty() ? 0 : shape.max(net.minecraft.core.Direction.Axis.Y);
    }

    private static ModelPart partOf(PlayerModel model, AttachPoint point) {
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

    /** From the cosmetics layer: every cosmetic part after its model part's transform. */
    public static void submit(PlayerModel model, PoseStack pose, SubmitNodeCollector collector, int light,
                              AvatarRenderState state, PlayerFrame frame) {
        if (frame == null || frame.count() == 0 || state.isInvisible || state.isSpectator) {
            return;
        }
        for (int i = 0; i < frame.count(); i++) {
            PlayerFrame.Item item = frame.item(i);
            CosmeticMesh mesh = item.mesh();
            if (mesh.isEmpty()) {
                continue;
            }
            RenderType type = type(item.texture(), item.render());
            int l = item.render() == RenderMode.EMISSIVE ? FULL_BRIGHT : light;
            int color = item.color();
            // it flashes with the player, a pet does not
            int white = OverlayTexture.pack(OverlayTexture.u(item.follows() ? 0 : frame.pose().flash()), OverlayTexture.v(false));
            for (AttachPoint point : AttachPoint.values()) {
                int n = mesh.vertices(point);
                if (n == 0) {
                    continue;
                }
                float[] data = mesh.data(point);
                pose.pushPose();
                model.root().translateAndRotate(pose);
                ModelPart part = partOf(model, point);
                if (part != null) {
                    part.translateAndRotate(pose);
                }
                collector.submitCustomGeometry(pose, type, (p, vc) -> emit(p, vc, data, n, l, color, white));
                pose.popPose();
            }
        }
    }

    private static RenderType type(String id, RenderMode render) {
        Identifier texture = IDS.computeIfAbsent(id, Identifier::parse);
        return switch (render) {
            case TRANSLUCENT -> RenderTypes.entityTranslucent(texture);
            case EMISSIVE -> RenderTypes.entityTranslucentEmissive(texture);
            default -> RenderTypes.entityCutoutNoCull(texture);
        };
    }

    /** The own pets of the picture being made, {@code null}: none to draw. */
    private static PetFrame pets;

    /**
     * In first person Minecraft leaves out the own player, and with it its pets: they are drawn by themselves then. Called
     * after the entities of the level were extracted, {@link #submitPets} after they were submitted.
     */
    public static void extractPets(Camera camera, float partial) {
        pets = null;
        Minecraft mc = Minecraft.getInstance();
        LocalPlayer p = mc.player;
        Cosmetics c = Cosmetics.get();
        if (c == null || p == null || mc.level == null || camera.isDetached() || camera.entity() != p || p.isSleeping() || p.isSpectator()
                || p.isInvisible() || !CosmeticsModule.petsInFirstPerson() || ShadowPass.active()) {
            return;
        }
        PetFrame f = c.pets(input(p, partial));
        for (int i = 0; i < f.count(); i++) {
            f.pet(i).light = light(f.pet(i), p, partial);
        }
        pets = f;
    }

    public static void submitPets(PoseStack pose, SubmitNodeCollector collector, Vec3 camera) {
        PetFrame f = pets;
        if (f == null || ShadowPass.active()) {
            return;
        }
        for (int i = 0; i < f.count(); i++) {
            PetFrame.Pet pet = f.pet(i);
            float[] data = pet.data();
            int n = pet.vertices();
            int l = pet.render() == RenderMode.EMISSIVE ? FULL_BRIGHT : pet.light;
            int color = pet.color();
            pose.pushPose();
            pose.translate(pet.x() - camera.x, pet.y() - camera.y, pet.z() - camera.z);
            collector.submitCustomGeometry(pose, type(pet.texture(), pet.render()), (at, vc) -> emit(at, vc, data, n, l, color, OverlayTexture.NO_OVERLAY));
            pose.popPose();
        }
    }

    /** The light at the pet's own place; inside a block, where it is dark, the player's. */
    private static int light(PetFrame.Pet pet, LocalPlayer p, float partial) {
        Minecraft mc = Minecraft.getInstance();
        int light = LevelRenderer.getLightColor(mc.level, BlockPos.containing(pet.x(), pet.y() + 0.3, pet.z()));
        return light != 0 ? light : mc.getEntityRenderDispatcher().getPackedLightCoords(p, partial);
    }

    private static void emit(PoseStack.Pose p, VertexConsumer vc, float[] d, int n, int light, int color, int overlay) {
        vertices += n;
        for (int v = 0; v < n; v++) {
            int o = v * CosmeticMesh.STRIDE;
            vc.addVertex(p, d[o], d[o + 1], d[o + 2]).setColor(color).setUv(d[o + 3], d[o + 4])
                    .setOverlay(overlay).setLight(light).setNormal(p, d[o + 5], d[o + 6], d[o + 7]);
        }
    }
}
