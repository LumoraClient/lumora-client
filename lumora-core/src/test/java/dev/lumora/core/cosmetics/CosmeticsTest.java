package dev.lumora.core.cosmetics;

import dev.lumora.core.cosmetics.anim.Animation;
import dev.lumora.core.cosmetics.anim.AnimationController;
import dev.lumora.core.cosmetics.anim.AnimationParser;
import dev.lumora.core.cosmetics.anim.Easing;
import dev.lumora.core.cosmetics.anim.Molang;
import dev.lumora.core.cosmetics.anim.PoseBuffer;
import dev.lumora.core.cosmetics.model.CosmeticMesh;
import dev.lumora.core.cosmetics.model.GeoModel;
import dev.lumora.core.cosmetics.model.MeshBuilder;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CosmeticsTest {
    private static final double EPS = 1e-4;

    @Test
    void molangEvaluatesMathQueriesAndVariables() {
        Molang.Scope s = new Molang.Scope();
        s.set(Molang.Query.ANIM_TIME, 0.5);
        assertEquals(1, Molang.compile("math.sin(query.anim_time * 180)").eval(s), EPS);
        assertEquals(7, Molang.compile("1 + 2 * 3").eval(null), EPS);
        assertEquals(-4, Molang.compile("-(2 + 2)").eval(null), EPS);
        assertEquals(2, Molang.compile("q.anim_time > 0.2 ? 2 : 3").eval(s), EPS);
        assertEquals(6, Molang.compile("v.a = 3; v.a * 2").eval(new Molang.Scope()), EPS);
        assertEquals(5, Molang.compile("v.unset ?? 5").eval(new Molang.Scope()), EPS);
        assertEquals(10, Molang.compile("math.clamp(20, 0, 10)").eval(null), EPS);
        assertEquals(0.7, Molang.compile("(query.anim_time + 1.2) % 1").eval(s), EPS);
        assertTrue(Molang.compile("2 * 3 + 1").constant(), "constants are folded");
        assertThrows(IllegalArgumentException.class, () -> Molang.compile("1 + (2"));
    }

    @Test
    void easingsMatchGeckoLib() {
        assertEquals(0.5, Easing.LINEAR.interpolate(0.5, 0, 1, Double.NaN), EPS);
        assertEquals(1 - Math.cos(0.25 * Math.PI), Easing.EASE_IN_SINE.curve(0.5, Double.NaN), EPS);
        assertEquals(0.5, Easing.EASE_IN_OUT_SINE.curve(0.5, Double.NaN), EPS);
        assertEquals(0.5, Easing.STEP.curve(0.6, Double.NaN), EPS);
        assertEquals(Easing.EASE_OUT_BOUNCE, Easing.of("easeOutBounce"));
        assertEquals(Easing.LINEAR, Easing.of("unknown"));
        assertEquals(10, Easing.catmullRom(1, 0, 5, 10, 15), EPS);
    }

    private static final String ANIM = """
            {"format_version": "1.8.0", "animations": {
              "animation.test.a": {"loop": true, "animation_length": 2, "bones": {
                "right_arm": {"rotation": {"0": [0, 0, 0], "1": {"vector": [-90, 0, 0], "easing": "linear"}, "2": [0, 0, 0]}},
                "rightArm": {"position": [0, "math.sin(query.anim_time * 90) * 2", 0]},
                "head": {"rotation": {"0.5": {"pre": [10, 0, 0], "post": [20, 0, 0]}}}
              }, "sound_effects": {"0.5": {"effect": "clap"}}},
              "animation.test.hold": {"loop": "hold_on_last_frame", "bones": {"root": {"position": {"0": [0, 0, 0], "1": [0, -10, 0]}}}}
            }}""";

    @Test
    void parsesGeckoLibAnimations() {
        Map<String, Animation> all = AnimationParser.parse(ANIM);
        Animation a = all.get("animation.test.a");
        assertEquals(2, a.length(), EPS);
        assertEquals(Animation.Loop.LOOP, a.loop());
        assertEquals(1, a.events().size());
        assertEquals("clap", a.events().get(0).value());
        assertEquals(Animation.Loop.HOLD_ON_LAST_FRAME, all.get("animation.test.hold").loop());
        assertEquals(1, all.get("animation.test.hold").length(), EPS, "length from the last keyframe");
        assertThrows(IllegalArgumentException.class, () -> AnimationParser.parse("{\"x\": 1}"));
    }

    @Test
    void controllerInterpolatesAndFades() {
        Animation a = AnimationParser.parse(ANIM).get("animation.test.a");
        Molang.Scope scope = new Molang.Scope();
        AnimationController c = new AnimationController(scope);
        PoseBuffer buf = new PoseBuffer("right_arm", "head", "body");
        c.play(a, 0, 0, false);
        c.sample(0.5, buf, 1);
        assertEquals(-45, buf.value(0, PoseBuffer.ROT, 0), EPS);
        assertEquals(1, buf.weight(0, PoseBuffer.ROT), EPS);
        assertEquals(0, buf.weight(2, PoseBuffer.ROT), EPS, "bones the animation does not move stay free");
        // fade-in: half way through a 0.2 s transition the weight is 0.5
        buf.clear();
        c.reset();
        c.play(a, 10, 0.2, true);
        c.sample(10.1, buf, 1);
        assertEquals(0.5, buf.weight(0, PoseBuffer.ROT), EPS);
        // stopping fades out
        c.stop(11, 0.4);
        buf.clear();
        c.sample(11.1, buf, 1);
        assertEquals(0.75, buf.weight(0, PoseBuffer.ROT), EPS);
        assertTrue(c.active(11.1));
        assertFalse(c.active(11.5));
    }

    private static final String HAT = """
            {"format_version": "1.12.0", "minecraft:geometry": [{
              "description": {"identifier": "geometry.test", "texture_width": 64, "texture_height": 32},
              "bones": [
                {"name": "head", "pivot": [0, 24, 0], "cubes": [{"origin": [-4, 32, -4], "size": [8, 2, 8], "uv": [0, 0]}]},
                {"name": "pom", "parent": "head", "pivot": [0, 34, 0], "cubes": [{"origin": [-1, 34, -1], "size": [2, 2, 2], "uv": [0, 10]}]},
                {"name": "aura", "pivot": [0, 0, 0], "cubes": [{"origin": [6, 0, -1], "size": [2, 1, 2], "uv": [0, 20]}]}
              ]}]}""";

    @Test
    void meshIsInMinecraftPartSpace() {
        GeoModel m = GeoModel.parse(HAT, AttachPoint.ROOT);
        assertEquals(64, m.textureWidth());
        assertEquals(32, m.textureHeight());
        CosmeticMesh mesh = new MeshBuilder(m).build(null);
        // head cube: 2 bones x 6 faces x 4 vertices on the head, the aura on the root
        assertEquals(48, mesh.vertices(AttachPoint.HEAD));
        assertEquals(24, mesh.vertices(AttachPoint.ROOT));
        float[] b = bounds(mesh, AttachPoint.HEAD);
        // Bedrock y 32..36 above the neck (24) = 8..12 px up = Minecraft y -0.75..-0.5 blocks (y down)
        assertEquals(-4 / 16f, b[0], EPS);
        assertEquals(4 / 16f, b[1], EPS);
        assertEquals(-12 / 16f, b[2], EPS);
        assertEquals(-8 / 16f, b[3], EPS);
        assertEquals(-4 / 16f, b[4], EPS);
        assertEquals(4 / 16f, b[5], EPS);
        // the root model space: feet at y = 24 px, Bedrock x keeps its sign (x 6..8)
        float[] r = bounds(mesh, AttachPoint.ROOT);
        assertEquals(6 / 16f, r[0], EPS);
        assertEquals(8 / 16f, r[1], EPS);
        assertEquals(23 / 16f, r[2], EPS);
        assertEquals(24 / 16f, r[3], EPS);
    }

    /** Some models count from the neck instead of the feet: moved by 24 px they sit and tilt like the others. */
    @Test
    void aModelWithAnotherOriginCanBeMoved() {
        String cube = "{\"format_version\": \"1.12.0\", \"minecraft:geometry\": [{\"description\": {}, \"bones\": [{\"name\": \"Hat\", "
                + "\"pivot\": [1, %d, 0], \"rotation\": [0, 0, 20], \"cubes\": [{\"origin\": [-3, %d, -5], \"size\": [10, 2, 10], \"uv\": [0, 0]}]}]}]}";
        float[] want = bounds(new MeshBuilder(GeoModel.parse(String.format(cube, 34, 32), AttachPoint.HEAD)).build(null), AttachPoint.HEAD);
        GeoModel low = GeoModel.parse(String.format(cube, 10, 8), AttachPoint.HEAD);
        float[] got = bounds(new MeshBuilder(low.moved(0, 24, 0)).build(null), AttachPoint.HEAD);
        org.junit.jupiter.api.Assertions.assertArrayEquals(want, got, 1e-5f);
        float[] side = bounds(new MeshBuilder(low.moved(3, 24, 2)).build(null), AttachPoint.HEAD);
        assertEquals(want[0] + 3 / 16f, side[0], EPS);
        assertEquals(want[4] + 2 / 16f, side[4], EPS);
    }

    @Test
    void animatedBoneMovesItsChildren() {
        GeoModel m = GeoModel.parse(HAT, AttachPoint.ROOT);
        PoseBuffer pose = new PoseBuffer(m.boneNames());
        AnimationController c = new AnimationController(new Molang.Scope());
        Animation lift = AnimationParser.parse("""
                {"animations": {"a": {"loop": true, "bones": {"head": {"position": [0, 3, 0]}}}}}""").get("a");
        c.play(lift, 0, 0, false);
        c.sample(0, pose, 1);
        float[] b = bounds(new MeshBuilder(m).build(pose), AttachPoint.HEAD);
        assertEquals(-15 / 16f, b[2], EPS, "3 px up: the pom (child) follows");
    }

    private static float[] bounds(CosmeticMesh mesh, AttachPoint p) {
        float[] d = mesh.data(p);
        float[] b = {Float.MAX_VALUE, -Float.MAX_VALUE, Float.MAX_VALUE, -Float.MAX_VALUE, Float.MAX_VALUE, -Float.MAX_VALUE};
        for (int v = 0; v < mesh.vertices(p); v++) {
            for (int a = 0; a < 3; a++) {
                float x = d[v * CosmeticMesh.STRIDE + a];
                b[a * 2] = Math.min(b[a * 2], x);
                b[a * 2 + 1] = Math.max(b[a * 2 + 1], x);
            }
        }
        return b;
    }

    @Test
    void emotePoseUsesMinecraftPartAngles() {
        Animation a = AnimationParser.parse("""
                {"animations": {"zombie": {"loop": true, "bones": {
                  "rightArm": {"rotation": [-90, 0, 0]},
                  "root": {"position": [0, -10, 0], "rotation": [0, 90, 0]}
                }}}}""").get("zombie");
        Animation canon = CosmeticRegistry.canonical(a);
        assertTrue(canon.boneIndex("right_arm") >= 0);
        PoseBuffer buf = new PoseBuffer("head", "body", "right_arm", "left_arm", "right_leg", "left_leg", "root");
        AnimationController c = new AnimationController(new Molang.Scope());
        c.play(canon, 0, 0, false);
        c.sample(0, buf, 1);
        EmotePose pose = new EmotePose();
        pose.from(buf);
        int arm = AttachPoint.RIGHT_ARM.ordinal();
        assertEquals(-Math.PI / 2, pose.rotation(arm, 0, 0.3f), EPS, "Bedrock -90 = Minecraft's zombie arm");
        assertEquals(0.3f, pose.rotation(AttachPoint.LEFT_ARM.ordinal(), 0, 0.3f), EPS, "other parts keep Minecraft's motion");
        assertTrue(pose.hasRoot());
        assertEquals(-10 / 16f, pose.rootY(), EPS);
        assertEquals(-Math.PI / 2, pose.rootRotY(), EPS);
    }

    /** Swells and flashes faster than it can be missed, is gone for a while and comes back as it was. */
    @Test
    void theCreeperFlashesAndVanishes() {
        CosmeticRegistry r = new CosmeticRegistry(null);
        r.loadBuiltIn();
        EmoteDefinition e = r.emote("creeper");
        assertTrue(e.stopOnMove());
        assertEquals(EmoteDuration.ONE_TAKE, e.duration());
        PoseBuffer buf = new PoseBuffer("head", "body", "right_arm", "left_arm", "right_leg", "left_leg", "root", EmotePose.FLASH);
        AnimationController c = new AnimationController(new Molang.Scope());
        c.play(e.keyframes(), 0, 0, false);
        EmotePose pose = new EmotePose();
        int flashes = 0;
        boolean white = false;
        for (double t = 0; t <= 4.19; t += 0.01) {
            buf.clear();
            c.sample(t, buf, 1);
            pose.from(buf);
            flashes += pose.flash() > 0 && !white ? 1 : 0;
            white = pose.flash() > 0;
            if (t > 2.16 && t < 3.39) {
                assertTrue(pose.hasScale() && pose.scaleX() < 0.01f && pose.scaleY() < 0.01f && pose.scaleX() > 0, "still there at " + t);
                assertFalse(white);
            } else if (t < 2.1) {
                assertTrue(pose.scaleX() > 0.98f && pose.scaleX() < 1.4f && pose.scaleY() < 1.2f, t + ": " + pose.scaleX());
            }
        }
        assertEquals(6, flashes, "not more than three in a second");
        assertEquals(1, pose.scaleX(), 0.01);
        assertEquals(1, pose.scaleY(), 0.01);
        pose.clear();
        assertFalse(pose.hasScale());
        assertEquals(0, pose.flash());
    }

    @Test
    void bodyCarriesHeadAndArms() {
        Animation a = AnimationParser.parse("""
                {"animations": {"bow": {"loop": true, "bones": {"body": {"rotation": [90, 0, 0]}}}}}""").get("bow");
        PoseBuffer buf = new PoseBuffer("head", "body", "right_arm", "left_arm", "right_leg", "left_leg", "root");
        AnimationController c = new AnimationController(new Molang.Scope());
        c.play(a, 0, 0, false);
        c.sample(0, buf, 1);
        EmotePose pose = new EmotePose();
        pose.from(buf);
        int arm = AttachPoint.RIGHT_ARM.ordinal();
        assertEquals(Math.PI / 2, pose.rotation(arm, 0, 0), EPS);
        // the body bends at the hip (12 px below the neck): the arm pivot (2 px below the neck, 10 above the hip)
        // turns 90 degrees about x to 10 px in front of the hip: offset (0, +10, -10)
        assertEquals(10, pose.position(arm, 1, 0), EPS);
        assertEquals(-10, pose.position(arm, 2, 0), EPS);
        // the body itself keeps its hip in place
        int body = AttachPoint.BODY.ordinal();
        assertEquals(12, pose.position(body, 1, 0), EPS);
        assertEquals(-12, pose.position(body, 2, 0), EPS);
    }

    @Test
    void builtInContentLoadsWithoutWarnings() {
        List<String> warnings = new ArrayList<>();
        CosmeticRegistry r = new CosmeticRegistry(warnings::add);
        r.loadBuiltIn();
        assertEquals(List.of(), warnings);
        assertTrue(r.cosmetics().size() >= 14, "start set");
        assertTrue(r.emotes().size() >= 15, "start set");
        for (CosmeticCategory c : CosmeticCategory.values()) {
            assertTrue(r.cosmetics().stream().anyMatch(d -> d.category() == c) != (c == CosmeticCategory.OTHER), "only own ones are left over: " + c);
        }
        for (EmoteType t : EmoteType.values()) {
            assertTrue(r.emotes().stream().anyMatch(d -> d.type() == t), "an emote of type " + t);
        }
        // every cosmetic builds a mesh in every player state
        PlayerInput in = new PlayerInput();
        Cosmetics cos = new Cosmetics(r, new CosmeticsState(null));
        List<String> all = r.cosmetics().stream().filter(d -> d.nameStyle() == null).map(CosmeticDefinition::id).toList();
        for (String state : List.of("idle", "walk", "air", "sneak")) {
            in.reset();
            in.self = true;
            in.id = UUID.randomUUID();
            in.groundSpeed = state.equals("walk") ? 0.15f : 0;
            in.onGround = !state.equals("air");
            in.sneaking = state.equals("sneak");
            for (String id : all) {
                cos.setEquipped(List.of(id));
                PlayerFrame f = cos.frame(in);
                assertNotNull(f, id);
                CosmeticDefinition d = r.cosmetic(id);
                assertEquals((d.onlySparks() ? 0 : 1) + (d.parts() == null ? 0 : 1) + (d.sparks() == null ? 0 : 1), f.count(), id);
                assertTrue(f.item(0).mesh().totalVertices() > 0 || id.endsWith("_trail"), id + " in " + state);
            }
        }
        assertTrue(r.emote("wave").keyframes().length() > 1);
        assertFalse(r.emote("wave").stopOnMove(), "waving while walking");
        assertTrue(r.emote("sit").stopOnMove());
    }

    @Test
    void equippingReplacesTheSameSlotAndSaves(@TempDir Path dir) throws Exception {
        CosmeticRegistry r = new CosmeticRegistry(null);
        r.loadBuiltIn();
        Path file = dir.resolve("cosmetics.json");
        CosmeticsState state = new CosmeticsState(file);
        Cosmetics c = new Cosmetics(r, state);
        c.equip(r.cosmetic("top_hat"));
        c.equip(r.cosmetic("angel_wings"));
        c.equip(r.cosmetic("crown"));
        assertEquals(List.of("angel_wings", "crown"), List.copyOf(state.equipped()));
        state.arrangeWheel(List.of("clap", "wave"));
        state.swapSlot(0, "wave");
        state.toggleFavorite("crown");
        CosmeticsState again = new CosmeticsState(file);
        again.load();
        assertTrue(again.isEquipped("crown"));
        assertFalse(again.isEquipped("top_hat"));
        assertEquals("wave", again.slot(0));
        assertTrue(again.isFavorite("crown"));
        assertTrue(Files.size(file) > 0);
    }

    /** Six per page and as many pages as the own emotes need: every emote is in the wheel exactly once. */
    @Test
    void theWheelHoldsEveryOwnEmoteOnce(@TempDir Path dir) throws Exception {
        CosmeticRegistry r = new CosmeticRegistry(null);
        r.loadBuiltIn();
        CosmeticsState state = new CosmeticsState(null);
        java.util.Set<String> own = CosmeticsModule.ownEmotes(r);
        state.arrangeWheel(own);
        assertEquals(CosmeticsModule.DEFAULT_WHEEL.get(0), state.slot(0));
        assertEquals((own.size() + 5) / 6, state.wheelPages());
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (int i = 0; i < own.size(); i++) {
            assertTrue(seen.add(state.slot(i)), "twice: " + state.slot(i));
        }
        assertEquals(own, seen);
        assertEquals(null, state.slot(own.size()));
        // a file of an older version: ten places per page of which six were shown, with gaps, repeats and unknown ones
        Path file = dir.resolve("cosmetics.json");
        Files.writeString(file, "{\"wheel\":[\"a\",\"b\",\"\",\"a\",\"gone\",\"c\",\"h\",\"\",\"\",\"\",\"d\",\"e\"]}");
        CosmeticsState old = new CosmeticsState(file);
        old.load();
        old.arrangeWheel(List.of("a", "b", "c", "d", "e", "f", "g", "h"));
        assertEquals(List.of("a", "b", "h", "f", "g", "c", "d", "e"), java.util.stream.IntStream.range(0, 8).mapToObj(old::slot).toList());
        assertEquals(2, old.wheelPages());
        // a swap keeps both; new emotes come last, a removed one makes room
        old.swapSlot(0, "e");
        old.swapSlot(1, "unknown");
        old.swapSlot(8, "a");
        CosmeticsState again = new CosmeticsState(file);
        again.load();
        again.arrangeWheel(List.of("a", "c", "d", "e", "f", "g", "h", "new"));
        assertEquals(List.of("e", "new", "h", "f", "g", "c", "d", "a"), java.util.stream.IntStream.range(0, 8).mapToObj(again::slot).toList());
    }

    @Test
    void ownEmotesAndCosmeticsFromTheConfigFolder(@TempDir Path dir) throws Exception {
        Files.createDirectories(dir.resolve("emotes"));
        Files.writeString(dir.resolve("emotes/mine.animation.json"), ANIM);
        Path hat = Files.createDirectories(dir.resolve("cosmetics/pom_hat"));
        Files.writeString(hat.resolve("pom_hat.geo.json"), HAT);
        java.awt.image.BufferedImage img = new java.awt.image.BufferedImage(64, 32, java.awt.image.BufferedImage.TYPE_INT_ARGB);
        javax.imageio.ImageIO.write(img, "png", hat.resolve("pom_hat.png").toFile());
        Files.writeString(hat.resolve("cosmetic.json"), "{\"name\": \"Bommelmütze\", \"category\": \"hats\", \"attach\": \"head\"}");
        Files.writeString(hat.resolve("pom_hat.animation.json"), "{ }"); // does not move, but is no error either
        List<String> warnings = new ArrayList<>();
        CosmeticRegistry r = new CosmeticRegistry(warnings::add);
        r.loadCustom(dir);
        assertEquals(List.of(), warnings);
        assertEquals(2, r.emotes().size());
        EmoteDefinition e = r.emote("custom:mine/animation.test.a");
        assertNotNull(e);
        assertEquals("A", e.name());
        CosmeticDefinition d = r.cosmetic("custom:pom_hat");
        assertNotNull(d);
        assertEquals("Bommelmütze", d.name());
        assertEquals(CosmeticCategory.HEADWEAR, d.category());
        assertNull(d.texture(), "own textures are uploaded on first use");
        // the texture is uploaded once when it is first drawn
        Cosmetics c = new Cosmetics(r, new CosmeticsState(null));
        int[] uploads = {0};
        c.uploader((key, w, h, argb) -> {
            uploads[0]++;
            return "lumora:cosmetics/custom/" + key;
        });
        c.setEquipped(List.of(d.id()));
        PlayerInput in = new PlayerInput();
        in.self = true;
        in.id = UUID.randomUUID();
        assertEquals("lumora:cosmetics/custom/custom_pom_hat", c.frame(in).item(0).texture());
        c.frame(in);
        assertEquals(1, uploads[0]);
    }

    @Test
    void otherPlayersWithoutDataCostNothingAndPreviewStaysLocal() {
        CosmeticRegistry r = new CosmeticRegistry(null);
        r.loadBuiltIn();
        Cosmetics c = new Cosmetics(r, new CosmeticsState(null));
        c.equip(r.cosmetic("halo"));
        PlayerInput in = new PlayerInput();
        in.id = UUID.randomUUID();
        assertNull(c.frame(in), "another player without Lumora data: nothing to draw");
        assertEquals(0, c.trackedPlayers());
        // preview: own selection, not equipped
        c.setPreview(List.of("crown"));
        c.previewEmote(r.emote("wave"));
        sleep(50);
        in.self = true;
        in.preview = true;
        PlayerFrame f = c.frame(in);
        assertEquals("crown", f.item(0).id());
        assertTrue(f.pose().active());
        assertEquals(List.of("halo"), List.copyOf(c.state().equipped()));
        assertNull(c.currentEmote(), "the preview emote is not the player's emote");
    }

    @Test
    void walkingEndsWholeBodyEmotes() {
        CosmeticRegistry r = new CosmeticRegistry(null);
        r.loadBuiltIn();
        Cosmetics c = new Cosmetics(r, new CosmeticsState(null));
        PlayerInput in = new PlayerInput();
        in.self = true;
        in.id = UUID.randomUUID();
        c.playEmote(r.emote("wave"));
        in.groundSpeed = 0.2f;
        sleep(350);
        c.frame(in);
        assertNotNull(c.currentEmote(), "waving goes on while walking");
        c.playEmote(r.emote("sit"));
        sleep(350);
        c.frame(in);
        assertNull(c.currentEmote(), "sitting ends when walking");
    }

    @Test
    void otherPlayersShowSyncedCosmeticsWithVariantAndOffset() {
        CosmeticRegistry r = new CosmeticRegistry(null);
        r.loadBuiltIn();
        Cosmetics c = new Cosmetics(r, new CosmeticsState(null));
        CosmeticsSync sync = new CosmeticsSync(c, () -> null, () -> null);
        c.remote(sync);
        UUID other = UUID.fromString("0f8fad5b-d9cb-469f-a165-70867728950e");
        PlayerInput in = new PlayerInput();
        in.id = other;
        assertNull(c.frame(in), "no data: drawn as Minecraft draws it");
        // a push from the server: top hat in brown, 2 px higher; an unknown id and a bad one are skipped
        sync.loadout("0f8fad5bd9cb469fa16570867728950e", dev.lumora.social.Js.object(
                "{\"l\":[{\"id\":\"top_hat\",\"variant\":\"brown\",\"offset\":[0,2,0]},{\"id\":\"no_such_thing\"},{\"id\":\"X!\"}]}")
                .getAsJsonArray("l"));
        PlayerFrame f = c.frame(in);
        assertNotNull(f);
        assertEquals(1, f.count());
        assertEquals("lumora:textures/cosmetics/top_hat_brown.png", f.item(0).texture());
        float top = Float.MAX_VALUE;
        CosmeticMesh mesh = f.item(0).mesh();
        for (int v = 0; v < mesh.vertices(AttachPoint.HEAD); v++) {
            top = Math.min(top, mesh.data(AttachPoint.HEAD)[v * CosmeticMesh.STRIDE + 1]);
        }
        // hat top (flare) at Bedrock y 41.6 = 17.6 px above the neck; offset 2 px up
        assertEquals(-19.6f / 16f, top, EPS);
        assertEquals(1, c.trackedPlayers());
        // the option to hide other players' cosmetics
        c.options(true, false, true, true);
        assertNull(c.frame(in));
        c.options(true, true, true, true);
        // an emote arrives and plays; the same emote again restarts it; "" stops it
        sync.emote("0f8fad5bd9cb469fa16570867728950e", "wave");
        sleep(50);
        assertTrue(c.frame(in).pose().active(), "the other player waves");
        sync.emote("0f8fad5bd9cb469fa16570867728950e", "");
        assertNull(sync.emote(other));
        // leaving the world forgets it
        sync.reset();
        assertTrue(sync.loadout(other).isEmpty());
    }

    @Test
    void ownLoadoutForTheServerSkipsOwnFilesAndCarriesOptions(@TempDir Path dir) throws Exception {
        CosmeticRegistry r = new CosmeticRegistry(null);
        r.loadBuiltIn();
        CosmeticsState state = new CosmeticsState(dir.resolve("c.json"));
        Cosmetics c = new Cosmetics(r, state);
        c.equip(r.cosmetic("angel_wings"));
        state.setOptions("angel_wings", CosmeticsState.Options.DEFAULT.withVariant("gold").withOffset(0, 0, 1.24f));
        CosmeticsSync sync = new CosmeticsSync(c, () -> null, () -> null);
        com.google.gson.JsonArray own = sync.ownLoadout();
        assertEquals(1, own.size());
        assertEquals("gold", own.get(0).getAsJsonObject().get("variant").getAsString());
        assertEquals(1.0, own.get(0).getAsJsonObject().getAsJsonArray("offset").get(2).getAsDouble(), EPS, "half pixels");
        // options and wheel pages are saved
        state.arrangeWheel(CosmeticsModule.ownEmotes(r));
        state.swapSlot(CosmeticsState.slotIndex(2, 3), "clap");
        CosmeticsState again = new CosmeticsState(dir.resolve("c.json"));
        again.load();
        assertEquals("gold", again.options("angel_wings").variant());
        assertEquals(1.0f, again.options("angel_wings").z(), EPS);
        assertEquals("clap", again.slot(CosmeticsState.slotIndex(2, 3)));
        assertEquals(CosmeticsState.Options.DEFAULT, again.options("crown"));
        // the own frame uses the variant texture
        PlayerInput in = new PlayerInput();
        in.self = true;
        in.id = UUID.randomUUID();
        assertEquals("lumora:textures/cosmetics/angel_wings_gold.png", c.frame(in).item(0).texture());
        // variants of the start set exist as textures
        for (CosmeticDefinition d : r.cosmetics()) {
            for (CosmeticDefinition.Variant v : d.variants()) {
                if (d.nameStyle() != null && d.nameStyle().effect() != null) {
                    continue; // colours of its own (nameAnimationsAreBuiltIn)
                }
                if (d.nameStyle() != null) {
                    assertNotNull(NameStyle.Color.of(v.id(), null), d.id() + ": " + v.id() + " is no chat colour");
                    continue;
                }
                String path = "/assets/" + v.texture().replace("lumora:", "lumora/");
                assertNotNull(CosmeticsTest.class.getResourceAsStream(path), path);
            }
        }
    }

    /** Every place has something built in, and one of each can be worn at the same time, by oneself and by others. */
    @Test
    void everySlotCanBeFilledAtOnce() {
        CosmeticRegistry r = new CosmeticRegistry(null);
        r.loadBuiltIn();
        Cosmetics c = new Cosmetics(r, new CosmeticsState(null));
        for (CosmeticSlot s : CosmeticSlot.values()) {
            CosmeticDefinition d = r.cosmetics().stream().filter(x -> x.slot().equals(s.id())).findFirst().orElse(null);
            assertNotNull(d, "nothing for " + s);
            c.equip(d);
        }
        int slots = CosmeticSlot.values().length;
        assertEquals(slots, c.state().equipped().size(), "no place pushes out another");
        for (CosmeticDefinition d : r.cosmetics()) {
            assertNotNull(CosmeticSlot.of(d.slot()), d.id() + " has an unknown place " + d.slot());
        }
        PlayerInput in = new PlayerInput();
        in.self = true;
        in.id = UUID.randomUUID();
        // what a cosmetic with a skin wears itself is drawn apart
        int drawn = slots - 2 + (int) c.equippedDefinitions().stream().filter(d -> d.parts() != null).count();
        assertEquals(drawn, c.frame(in).count(), "all but effect and style of the name are drawn at the model");
        // the whole outfit survives the server's rules and shows on another client
        CosmeticsSync sync = new CosmeticsSync(c, () -> null, () -> null);
        com.google.gson.JsonArray sent = dev.lumora.social.Rules.cosmetics(sync.ownLoadout());
        assertEquals(slots, sent.size());
        Cosmetics viewer = new Cosmetics(r, new CosmeticsState(null));
        CosmeticsSync viewerSync = new CosmeticsSync(viewer, () -> null, () -> null);
        viewer.remote(viewerSync);
        UUID other = UUID.fromString("0f8fad5b-d9cb-469f-a165-70867728950e");
        viewerSync.loadout("0f8fad5bd9cb469fa16570867728950e", sent);
        in.reset();
        in.id = other;
        assertEquals(drawn, viewer.frame(in).count());
        assertEquals(2, viewer.names(other).size());
        assertTrue(viewerSync.anyNames());
        viewer.options(true, false, true, true);
        assertTrue(viewer.names(other).isEmpty(), "cosmetics of others are hidden, names too");
    }

    /** All name animations are there, with their colours, and one of them is synced like any cosmetic. */
    @Test
    void nameAnimationsAreBuiltIn() {
        CosmeticRegistry r = new CosmeticRegistry(null);
        r.loadBuiltIn();
        for (NameFx.Effect e : NameFx.Effect.values()) {
            CosmeticDefinition d = r.cosmetic("fx_" + e.id());
            assertNotNull(d, "no cosmetic for " + e);
            assertEquals(e, d.nameStyle().effect());
            assertEquals((e.colorsOnly() ? CosmeticSlot.NAME_EFFECT : CosmeticSlot.NAME_STYLE).id(), d.slot());
            if (!d.variants().isEmpty()) {
                assertEquals(e.recolors(), !d.variants().get(0).id().equals("server"), e + ": the colour of the server comes first");
            }
            NameFx.Style normal = NameFx.Style.of(d, CosmeticsState.Options.DEFAULT);
            assertEquals(e.recolors(), !normal.palette().keepsLetters(), e + " as it comes");
            for (CosmeticDefinition.Variant v : d.variants()) {
                assertEquals(v.id(), NameFx.Palette.of(v.id()).name().toLowerCase(java.util.Locale.ROOT), e + " has an unknown palette");
            }
        }
        Cosmetics c = new Cosmetics(r, new CosmeticsState(null));
        c.equip(r.cosmetic("fx_wave"));
        c.state().setOptions("fx_wave", CosmeticsState.Options.DEFAULT.withVariant("sunrise").withOffset(4, 8, 0));
        com.google.gson.JsonArray sent = dev.lumora.social.Rules.cosmetics(new CosmeticsSync(c, () -> null, () -> null).ownLoadout());
        Cosmetics viewer = new Cosmetics(r, new CosmeticsState(null));
        CosmeticsSync sync = new CosmeticsSync(viewer, () -> null, () -> null);
        viewer.remote(sync);
        UUID other = UUID.fromString("0f8fad5b-d9cb-469f-a165-70867728950e");
        sync.loadout("0f8fad5bd9cb469fa16570867728950e", sent);
        assertEquals(new NameFx.Style(NameFx.Effect.WAVE, NameFx.Palette.SUNRISE, 2, 1), viewer.effect(viewer.names(other)));
        assertNull(viewer.effect(viewer.names(UUID.randomUUID())));
    }

    /** One effect and one style of the name are worn together, by the own player and for everybody who sees them. */
    @Test
    void oneEffectAndOneStyleOfTheName() {
        CosmeticRegistry r = new CosmeticRegistry(null);
        r.loadBuiltIn();
        Cosmetics c = new Cosmetics(r, new CosmeticsState(null));
        c.equip(r.cosmetic("fx_wave"));
        c.equip(r.cosmetic("fx_neon"));
        c.equip(r.cosmetic("fx_rainbow")); // instead of neon
        assertEquals(java.util.Set.of("fx_wave", "fx_rainbow"), c.state().equipped());
        c.state().prune(r);
        assertEquals(2, c.state().equipped().size());
        com.google.gson.JsonArray sent = dev.lumora.social.Rules.cosmetics(new CosmeticsSync(c, () -> null, () -> null).ownLoadout());
        Cosmetics viewer = new Cosmetics(r, new CosmeticsState(null));
        CosmeticsSync sync = new CosmeticsSync(viewer, () -> null, () -> null);
        viewer.remote(sync);
        sync.loadout("0f8fad5bd9cb469fa16570867728950e", sent);
        NameFx.Style s = viewer.effect(viewer.names(UUID.fromString("0f8fad5b-d9cb-469f-a165-70867728950e")));
        assertEquals(NameFx.Effect.WAVE, s.effect());
        assertEquals(NameFx.Effect.RAINBOW, s.under().effect());
        c.equip(r.cosmetic("fx_bounce")); // instead of the wave, the rainbow stays
        assertEquals(java.util.Set.of("fx_bounce", "fx_rainbow"), c.state().equipped());
        // the same in the menu before "apply"
        c.setPreview(java.util.Set.of());
        for (String id : List.of("fx_glowing", "fx_fire", "fx_outline", "fx_ice")) {
            c.togglePreview(r.cosmetic(id));
        }
        assertEquals(java.util.Set.of("fx_outline", "fx_ice"), c.previewSet());
        assertEquals(NameFx.Effect.OUTLINE, c.effect(c.previewWorn()).under().effect());
        c.unequip("fx_bounce");
        assertEquals(NameFx.Effect.RAINBOW, c.effect(c.equippedDefinitions().stream()
                .map(d -> new Cosmetics.WornDefinition(d, CosmeticsState.Options.DEFAULT)).toList()).effect());
    }

    /** Own files that only know the one place of before end up where their animation belongs. */
    @Test
    void ownNameAnimationsFindTheirPlace(@TempDir Path dir) throws Exception {
        custom(dir, "colors", "{\"effect\": \"rainbow\", \"slot\": \"name_style\"}");
        custom(dir, "moves", "{\"effect\": \"wave\"}");
        CosmeticRegistry r = new CosmeticRegistry(null);
        r.loadCustom(dir);
        assertEquals(List.of("name_effect", "name_style"), r.cosmetics().stream().map(CosmeticDefinition::slot).sorted().toList());
    }

    /** Pets move on their own in the world, but stand still beside the player in the menu. */
    @Test
    void petsFollowOnTheirOwn() {
        CosmeticRegistry r = new CosmeticRegistry(null);
        r.loadBuiltIn();
        for (CosmeticDefinition d : r.cosmetics()) {
            boolean follower = d.slot().equals(CosmeticSlot.PET.id()) || d.slot().equals(CosmeticSlot.COMPANION.id());
            assertEquals(follower, d.follow() != null, d.id());
        }
        assertEquals(Follower.Mode.GROUND, r.cosmetic("puppy").follow());
        assertEquals(Follower.Mode.AIR, r.cosmetic("spirit_orb").follow());
        assertEquals(Follower.Mode.PERCH, r.cosmetic("parrot").follow());
    }

    /** The orb falls apart into blocks and gathers again: never both at once, and never nothing. */
    @Test
    void theOrbBuildsThingsAndGathersAgain() {
        CosmeticRegistry r = new CosmeticRegistry(null);
        r.loadBuiltIn();
        CosmeticDefinition orb = r.cosmetic("spirit_orb");
        List<String> names = List.of(orb.model().boneNames());
        PoseBuffer pose = new PoseBuffer(orb.model().boneNames());
        AnimationController c = new AnimationController(new Molang.Scope());
        c.play(orb.overlay(), 0, 0, false);
        int built = 0;
        boolean before = false;
        for (double t = 0; t < 50; t += 0.05) {
            pose.clear();
            c.sampleAdditive(t, pose, 1);
            float core = pose.value(names.indexOf("orb"), PoseBuffer.SCALE, 0);
            int blocks = 0;
            for (int i = 0; i < 27; i++) {
                blocks += pose.value(names.indexOf("block" + i), PoseBuffer.SCALE, 0) > 0.5 ? 1 : 0;
            }
            assertTrue(core > 0.2 || blocks > 0 || pose.value(names.indexOf("block9"), PoseBuffer.SCALE, 0) > 0.01, "nothing to see at " + t);
            assertFalse(core > 0.9 && blocks > 3, "orb and building at " + t);
            boolean now = blocks >= 18;
            built += now && !before ? 1 : 0;
            before = now;
        }
        assertTrue(built >= 2, "built " + built);
    }

    /** The elephant squirts now and then; before and after that the drops wait inside its trunk. */
    @Test
    void theElephantSquirtsWater() {
        CosmeticRegistry r = new CosmeticRegistry(null);
        r.loadBuiltIn();
        CosmeticDefinition d = r.cosmetic("baby_elephant");
        List<String> names = List.of(d.model().boneNames());
        for (String state : List.of("idle", "sit")) {
            Molang.Scope scope = new Molang.Scope();
            AnimationController c = new AnimationController(scope);
            c.play(d.animations().get(state), 0, 0, false);
            PoseBuffer pose = new PoseBuffer(d.model().boneNames());
            int most = 0;
            double wet = 0;
            for (double t = 0; t < 18; t += 0.05) {
                scope.set(Molang.Query.LIFE_TIME, t);
                pose.clear();
                c.sample(t, pose, 1);
                int flying = 0;
                for (int i = 0; names.contains("drop" + i); i++) {
                    int b = names.indexOf("drop" + i);
                    flying += Math.abs(pose.value(b, PoseBuffer.POS, 1)) + Math.abs(pose.value(b, PoseBuffer.POS, 2)) > 0.01 ? 1 : 0;
                }
                most = Math.max(most, flying);
                wet += flying > 0 ? 0.05 : 0;
            }
            assertTrue(most >= 10, state + ": " + most + " drops at once");
            assertTrue(wet > 1.5 && wet < 5, state + ": " + wet + " s of 18");
        }
    }

    /** Whatever they do, the animals stay on the ground instead of sinking into it. */
    @Test
    void walkingPetsDoNotSinkIntoTheGround() {
        CosmeticRegistry r = new CosmeticRegistry(null);
        r.loadBuiltIn();
        for (String id : List.of("baby_elephant", "panda", "husky", "firework_peacock", "axolotl", "scamp", "mini_turret", "boom_bot")) {
            CosmeticDefinition d = r.cosmetic(id);
            for (String state : List.of("idle", "walk", "run", "jump", "fall", "sit")) {
                assertNotNull(d.animations().get(state), id + " " + state);
                Molang.Scope scope = new Molang.Scope();
                AnimationController c = new AnimationController(scope);
                c.play(d.animations().get(state), 0, 0, false);
                PoseBuffer pose = new PoseBuffer(d.model().boneNames());
                MeshBuilder builder = new MeshBuilder(d.model());
                for (double t = 0; t < 40; t += 0.1) {
                    scope.set(Molang.Query.LIFE_TIME, t);
                    pose.clear();
                    c.sample(t, pose, 1);
                    CosmeticMesh m = builder.build(pose);
                    float[] v = m.data(AttachPoint.ROOT);
                    for (int i = 0; i < m.vertices(AttachPoint.ROOT); i++) {
                        double y = 24 - v[i * CosmeticMesh.STRIDE + 1] * 16;
                        assertTrue(y > -0.6, id + " " + state + " at " + t + ": " + y);
                    }
                }
            }
        }
    }

    /** The in-game check wears something at every place. */
    @Test
    void inGameCheckCoversEverySlot() {
        CosmeticRegistry r = new CosmeticRegistry(null);
        r.loadBuiltIn();
        assertEquals(java.util.Arrays.stream(CosmeticSlot.values()).map(CosmeticSlot::id).sorted().toList(),
                CosmeticsCheck.WEAR.stream().map(id -> r.cosmetic(id).slot()).sorted().toList());
    }

    @Test
    void slotNamesAndAliases() {
        assertEquals(CosmeticSlot.HEAD, CosmeticSlot.of("head_top"));
        assertEquals(CosmeticSlot.SHOULDER_PET, CosmeticSlot.of("shoulder"));
        assertEquals(CosmeticSlot.PARTICLES, CosmeticSlot.of("trail"));
        assertEquals(CosmeticSlot.FEET, CosmeticSlot.of("shoes"));
        assertEquals(CosmeticSlot.WAIST, CosmeticSlot.of("hip"));
        assertEquals(CosmeticSlot.AROUND, CosmeticSlot.of("aura"));
        assertNull(CosmeticSlot.of("my_own"));
        assertEquals("my_own", CosmeticSlot.normalize("my_own"));
    }

    /** What was saved while the places were still apart: of two that now share one, the first stays; removed ones go. */
    @Test
    void savedOutfitFitsTheJoinedPlaces(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("cosmetics.json");
        Files.writeString(file, "{\"equipped\":[\"belt\",\"tag_star\",\"title_legend\",\"sneakers\",\"hip_pouch\",\"winged_anklets\",\"flame_aura\",\"rune_circle\"]}");
        CosmeticRegistry r = new CosmeticRegistry(null);
        r.loadBuiltIn();
        CosmeticsState s = new CosmeticsState(file);
        s.load();
        s.prune(r);
        assertEquals(java.util.Set.of("belt", "sneakers", "flame_aura", "rune_circle"), s.equipped());
    }

    /** The menu's two groups of animated names, in the order in which they are listed. */
    @Test
    void nameTagsAreEffectsOrStyles() {
        CosmeticRegistry r = new CosmeticRegistry(null);
        r.loadBuiltIn();
        List<NameFx.Effect> listed = r.cosmetics().stream().filter(d -> d.nameStyle() != null).map(d -> d.nameStyle().effect()).toList();
        assertEquals(NameFx.Effect.values().length, listed.size(), "only animated names are built in");
        assertEquals("[GRADIENT, SCROLLING, RAINBOW, GLOWING, SHIMMER, FADE, BLINKING, NEON, CHROMATIC, METALLIC, OUTLINE, SHADOW, AURORA, HEARTBEAT, STRIPES,"
                + " LAVA, OPAL, DISCO, MIDNIGHT, FIREWORK_GLOW]",
                listed.stream().filter(NameFx.Effect::colorsOnly).toList().toString());
        assertEquals("[WAVE, BOUNCE, SHAKING, GLITCH, TYPEWRITER, RADAR, BINARY, ITERATING, FLIPPING, HOLOGRAM, GOLDEN_SHINE, FIRE, ICE,"
                + " MATRIX, ELECTRIC, MAGIC, DRAGON, GALAXY, SAKURA, SNOWFALL, HEARTS, NOTES, BUBBLES, RAIN, CONFETTI, ORBIT, PENDULUM, BREATHING, ASSEMBLE, DECODE,"
                + " FIREWORKS, SPARKLER, COUNTDOWN, CHAMPAGNE, NEW_YEAR]",
                listed.stream().filter(e -> !e.colorsOnly()).toList().toString());
    }

    @Test
    void symbolAndTitleAtTheName(@TempDir Path dir) throws Exception {
        custom(dir, "star", "{\"symbol\": \"\u2605\"}");
        custom(dir, "legend", "{\"title\": \"Legende\", \"color\": \"cyan\"}");
        Path mine = Files.createDirectories(dir.resolve("cosmetics/my_title"));
        Files.writeString(mine.resolve("cosmetic.json"), "{\"title\": \"\u00a74Chef\u00a7l\", \"color\": \"red\"}");
        List<String> warnings = new ArrayList<>();
        CosmeticRegistry r = new CosmeticRegistry(warnings::add);
        r.loadBuiltIn();
        r.loadCustom(dir);
        assertEquals(List.of(), warnings);
        Cosmetics c = new Cosmetics(r, new CosmeticsState(null));
        CosmeticNames names = new CosmeticNames(c, key -> key);
        dev.lumora.core.render.NameTagRegistry tags = new dev.lumora.core.render.NameTagRegistry(null);
        assertFalse(tags.active());
        dev.lumora.api.Registration reg = tags.registerFallback(names);
        assertTrue(tags.active());
        UUID me = UUID.randomUUID();
        c.self(me);
        assertTrue(tags.icon(me, dev.lumora.api.render.NameTags.Place.WORLD).isEmpty());
        c.equip(r.cosmetic("custom:star"));
        c.equip(r.cosmetic("custom:legend"));
        assertEquals("\u2605", tags.icon(me, dev.lumora.api.render.NameTags.Place.WORLD).orElseThrow().glyph());
        assertEquals("\u2605 Legende", tags.icon(me, dev.lumora.api.render.NameTags.Place.TAB_LIST).orElseThrow().glyph());
        assertEquals("\u00a7bLegende", tags.lines(me).orElseThrow().above());
        assertTrue(tags.lines(UUID.randomUUID()).isEmpty(), "only the own name");
        // another title replaces it: formatting codes are taken out, and own files are not sent
        c.equip(r.cosmetic("custom:my_title"));
        assertEquals("\u00a7c4Chefl", tags.lines(me).orElseThrow().above());
        assertEquals(0, new CosmeticsSync(c, () -> null, () -> null).ownLoadout().size());
        // only a title and a symbol: nothing to draw at the model
        PlayerInput in = new PlayerInput();
        in.self = true;
        in.id = me;
        assertNull(c.frame(in));
        reg.unregister();
        assertFalse(tags.active());
    }

    private static void custom(Path dir, String name, String json) throws Exception {
        Files.writeString(Files.createDirectories(dir.resolve("cosmetics/" + name)).resolve("cosmetic.json"), json);
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
