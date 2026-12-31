package dev.lumora.core.cosmetics;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.lumora.core.cosmetics.CosmeticsState.Options;
import dev.lumora.core.cosmetics.model.CosmeticMesh;
import dev.lumora.core.cosmetics.model.MeshBuilder;
import dev.lumora.core.io.Json;
import dev.lumora.social.Rules;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The settings of single cosmetics: which there are, how they are stored and sent, and what they do. */
class CosmeticOptionsTest {
    private static final double EPS = 1e-4;
    private static final Options ALL = new Options("gold", 1.5f, -8, 0.5f, 125, -30, 180, 12, 0xFF12AB00, 60, 150, 1, "Some_One");

    private final CosmeticRegistry registry = new CosmeticRegistry(null);

    CosmeticOptionsTest() {
        registry.loadBuiltIn();
    }

    @Test
    void survivesFileAndServer(@TempDir Path dir) {
        CosmeticsState state = new CosmeticsState(dir.resolve("c.json"));
        state.setOptions("halo", ALL);
        state.setOptions("crown", Options.DEFAULT.withGlow(-1));
        CosmeticsState again = new CosmeticsState(dir.resolve("c.json"));
        again.load();
        assertEquals(ALL, again.options("halo"));
        assertEquals(-1, again.options("crown").glow());
        // what the server hands on is the same
        Cosmetics c = new Cosmetics(registry, state);
        c.equip(registry.cosmetic("angel_wings"));
        state.setOptions("angel_wings", ALL);
        JsonArray sent = Rules.cosmetics(new CosmeticsSync(c, () -> null, () -> null).ownLoadout());
        assertEquals(ALL.withSkin(null), CosmeticsSync.parse(sent).get(0).options(), "wings have no skin");
        assertEquals(sent, Rules.cosmetics(sent), "cleaning twice changes nothing");
        // defaults are not sent
        state.setOptions("angel_wings", null);
        assertEquals("[{\"id\":\"angel_wings\"}]", new CosmeticsSync(c, () -> null, () -> null).ownLoadout().toString());
    }

    @Test
    void oldAndBrokenFiles(@TempDir Path dir) throws Exception {
        Path f = dir.resolve("c.json");
        Files.writeString(f, "{\"equipped\":[\"halo\"],\"options\":{\"halo\":{\"variant\":\"pink\",\"offset\":[0,2.0,-1.5]},"
                + "\"crown\":{\"scale\":999,\"rot\":[90,-500,1],\"color\":\"red\",\"opacity\":\"x\",\"speed\":-4,\"glow\":3,\"future\":{}},"
                + "\"belt\":{\"offset\":[\"a\",null,99],\"color\":17,\"rot\":[1]}}}");
        CosmeticsState s = new CosmeticsState(f);
        s.load();
        assertEquals(new Options("pink", 0, 2, -1.5f), s.options("halo"));
        assertEquals(new Options(null, 0, 0, 0, 150, 45, -180, 1, 0, 100, 25, 0), s.options("crown"));
        assertEquals(new Options(null, 0, 0, 8), s.options("belt"));
        assertTrue(s.isEquipped("halo"));
    }

    /** Only what does something is offered: height first for everything at the model, after whose skin it wears. */
    @Test
    void whatCanBeSet() {
        for (CosmeticDefinition d : registry.cosmetics()) {
            List<CosmeticOption> o = d.options().stream().map(CosmeticOption.Spec::option).toList();
            if (d.model() != null) {
                assertEquals(CosmeticOption.HEIGHT, o.get(d.skin() ? 1 : 0), d.id());
                assertEquals(d.skin(), o.contains(CosmeticOption.SKIN), d.id());
                assertTrue(o.contains(CosmeticOption.SIZE), d.id());
                assertEquals(!d.skin(), o.contains(CosmeticOption.COLOR), d.id());
                assertEquals(d.animated(), o.contains(CosmeticOption.SPEED), d.id());
                assertEquals(d.follow() == null, o.contains(CosmeticOption.SIDE), d.id());
            }
            for (CosmeticOption.Spec s : d.options()) {
                if (s.option() == CosmeticOption.COLOR || s.option() == CosmeticOption.SKIN) {
                    continue;
                }
                assertFalse(s.option().changed(d, Options.DEFAULT), d.id() + " " + s);
                for (float v : new float[] {s.min(), s.max()}) {
                    Options changed = s.option().with(d, Options.DEFAULT, v);
                    assertEquals(v, s.option().get(d, changed), d.id() + " " + s);
                    assertEquals(Options.DEFAULT, s.option().reset(d, changed), d.id() + " " + s);
                }
            }
        }
        assertEquals(List.of(), CosmeticOption.specs(CosmeticOption.defaults(
                new NameStyle(null, true, "Legend", NameStyle.Color.WHITE, null), "title", RenderMode.CUTOUT, false, null), null), "a title has only its colour");
    }

    /** Speed, strength and colour of an animated name are offered exactly when they change what is drawn. */
    @Test
    void nameSettingsDoSomething() {
        NameFx.LineBuilder b = new NameFx.LineBuilder();
        "Lumora123".chars().forEach(c -> b.add(String.valueOf((char) c), 0xFFFFFF, 6));
        NameFx.Line line = b.build(null);
        for (CosmeticDefinition d : registry.cosmetics()) {
            if (d.nameStyle() == null || d.nameStyle().effect() == null) {
                continue;
            }
            String plain = drawn(line, d, Options.DEFAULT);
            List<CosmeticOption> has = d.options().stream().map(CosmeticOption.Spec::option).toList();
            assertEquals(has.contains(CosmeticOption.NAME_SPEED), !plain.equals(drawn(line, d, Options.DEFAULT.withOffset(5, 0, 0))), d.id() + " speed");
            assertEquals(has.contains(CosmeticOption.NAME_STRENGTH), !plain.equals(drawn(line, d, Options.DEFAULT.withOffset(0, 6, 0)))
                    || !plain.equals(drawn(line, d, Options.DEFAULT.withOffset(0, -6, 0))), d.id() + " strength");
            if (has.contains(CosmeticOption.COLOR)) {
                assertNotEquals(plain, drawn(line, d, Options.DEFAULT.withColor(0xFF00C040)), d.id() + " colour");
            }
        }
        NameFx.Palette p = NameFx.Palette.of(0x3366CC);
        assertEquals(0x3366CC, p.at(0.5), "the picked colour itself is in the middle");
        assertEquals(p, NameFx.Palette.of(0xFF3366CC));
    }

    private static String drawn(NameFx.Line line, CosmeticDefinition d, Options o) {
        StringBuilder s = new StringBuilder();
        for (double t = 0.05; t < 12; t += 0.13) {
            NameFx.draw(line, NameFx.Style.of(d, o), t, (glyph, i, x, y, argb, layer) -> s.append(glyph).append(i).append(' ')
                    .append(x).append(' ').append(y).append(' ').append(argb).append('\n'));
        }
        return s.toString();
    }

    @Test
    void sizeAndTurnKeepThePlaceOnThePlayer() {
        for (String id : List.of("top_hat", "cat_ears", "halo")) {
            CosmeticDefinition d = registry.cosmetic(id);
            float[] at = CosmeticPivot.of(d)[AttachPoint.HEAD.ordinal()];
            assertTrue(at[1] <= -4 / 16f && at[1] >= -14 / 16f, id + ": " + at[1]);
        }
        CosmeticDefinition hat = registry.cosmetic("top_hat");
        float[] at = CosmeticPivot.of(hat)[AttachPoint.HEAD.ordinal()];
        CosmeticMesh plain = new MeshBuilder(hat.model()).build(null);
        CosmeticMesh big = new MeshBuilder(hat.model()).build(null);
        big.shape(AttachPoint.HEAD, at[0], at[1], at[2], 1.5f, 0, 0, 0);
        float[] a = new float[6];
        float[] b = new float[6];
        assertTrue(plain.bounds(AttachPoint.HEAD, a) && big.bounds(AttachPoint.HEAD, b));
        assertFalse(plain.bounds(AttachPoint.LEFT_LEG, new float[6]));
        for (int i = 0; i < 6; i++) {
            assertEquals(at[i % 3] + (a[i] - at[i % 3]) * 1.5f, b[i], EPS);
        }
        // the normals stay as long as they were; leaning forward moves the top to the front (-z)
        CosmeticMesh leaning = new MeshBuilder(hat.model()).build(null);
        leaning.shape(AttachPoint.HEAD, at[0], at[1], at[2], 1, (float) Math.toRadians(45), 0, 0);
        float[] d0 = plain.data(AttachPoint.HEAD);
        float[] d1 = leaning.data(AttachPoint.HEAD);
        int top = 0;
        for (int v = 0; v < plain.vertices(AttachPoint.HEAD); v++) {
            int o = v * CosmeticMesh.STRIDE;
            assertEquals(1, Math.sqrt(d1[o + 5] * d1[o + 5] + d1[o + 6] * d1[o + 6] + d1[o + 7] * d1[o + 7]), 1e-3);
            top = d0[o + 1] < d0[top + 1] ? o : top;
        }
        assertTrue(d1[top + 2] < d0[top + 2] - 0.1, "to the front");
        CosmeticMesh backwards = new MeshBuilder(hat.model()).build(null);
        backwards.shape(AttachPoint.HEAD, 0, at[1], 0, 1, 0, (float) Math.PI, 0);
        assertEquals(-d0[0], backwards.data(AttachPoint.HEAD)[0], EPS);
        assertEquals(d0[1], backwards.data(AttachPoint.HEAD)[1], EPS);
        assertEquals(-d0[2], backwards.data(AttachPoint.HEAD)[2], EPS);
    }

    /** The coloured part becomes light grey with its shading, eyes and outlines stay. */
    @Test
    void neutralTextures() {
        int[] slime = {0xFF207020, 0xFF40C040, 0xFF38B038, 0xFF40C040, 0xFFFFFFFF, 0xFF101010, 0x00000000, 0x8040C040};
        CosmeticTint t = CosmeticTint.of(4, 2, slime);
        assertEquals(0xFFE6E6E6, t.neutral()[1], "the usual colour becomes almost white");
        assertEquals(0x80E6E6E6, t.neutral()[7], "opacity stays");
        assertTrue((t.neutral()[0] & 255) < 160 && (t.neutral()[0] & 255) > 100, "darker stays darker");
        assertEquals(0xFFFFFFFF, t.details()[4]);
        assertEquals(0xFF101010, t.details()[5]);
        for (int i = 0; i < slime.length; i++) {
            assertTrue(t.neutral()[i] >>> 24 == 0 || t.details()[i] >>> 24 == 0, "never the same pixel twice");
        }
        // something white or black is coloured as a whole
        CosmeticTint white = CosmeticTint.of(2, 1, new int[] {0xFFF0F0F0, 0xFFC0C0C0});
        assertNull(white.details());
        CosmeticTint black = CosmeticTint.of(2, 1, new int[] {0xFF202022, 0xFF181818});
        assertTrue((black.neutral()[0] & 255) > 200, "black can be made any colour");
        // every built-in texture can be read
        for (CosmeticDefinition d : registry.cosmetics()) {
            if (d.model() == null) {
                continue;
            }
            assertNotNull(CosmeticTint.load(d.texture()), d.id());
            for (CosmeticDefinition.Variant v : d.variants()) {
                assertNotNull(CosmeticTint.load(v.texture()), v.texture());
            }
        }
        assertNull(CosmeticTint.load("lumora:textures/cosmetics/none.png"));
    }

    @Test
    void frameUsesTheOptions() {
        Cosmetics c = new Cosmetics(registry, new CosmeticsState(null));
        Map<String, int[]> uploads = new HashMap<>();
        c.uploader((key, w, h, argb) -> {
            assertNull(uploads.put(key, argb), "only once: " + key);
            return "lumora:x/" + key;
        });
        List<Runnable> work = new ArrayList<>();
        c.worker(work::add);
        PlayerInput in = new PlayerInput();
        in.self = true;
        in.preview = true;
        in.id = UUID.randomUUID();
        c.setPreview(List.of("slime"));
        PlayerFrame.Item plain = c.frame(in).item(0);
        assertEquals(-1, plain.color());
        assertEquals(RenderMode.TRANSLUCENT, plain.render());
        c.state().setOptions("slime", Options.DEFAULT.withColor(0xFFFF8000).withOpacity(50).withGlow(1));
        PlayerFrame f = c.frame(in);
        assertEquals(1, f.count(), "until the texture is ready: the colour on the original");
        assertEquals(0x7FFF8000, f.item(0).color());
        assertEquals(RenderMode.EMISSIVE, f.item(0).render());
        assertEquals("lumora:textures/cosmetics/slime.png", f.item(0).texture());
        assertEquals(1, work.size());
        work.get(0).run();
        f = c.frame(in);
        assertEquals("lumora:x/tint/slime", f.item(0).texture());
        assertEquals(0x7FFF8000, f.item(0).color());
        if (f.count() > 1) {
            assertEquals("lumora:x/tint/details_slime", f.item(1).texture());
            assertEquals(0x7FFFFFFF, f.item(1).color());
        }
        // another colour needs no new texture
        c.state().setOptions("slime", Options.DEFAULT.withColor(0xFF00FF00));
        assertEquals(0xFF00FF00, c.frame(in).item(0).color());
        assertEquals(1, work.size());
        assertEquals(f.count(), uploads.size());
        // a glowing one can be switched off, a solid one made see-through
        assertEquals(RenderMode.TRANSLUCENT, Options.DEFAULT.withGlow(-1).render(RenderMode.EMISSIVE));
        assertEquals(RenderMode.TRANSLUCENT, Options.DEFAULT.withOpacity(50).render(RenderMode.CUTOUT));
        assertEquals(RenderMode.CUTOUT, Options.DEFAULT.render(RenderMode.CUTOUT));
    }

    /** The own pets in first person come from another list ({@link PetFrame}) and look the same. */
    @Test
    void petsInFirstPerson() throws InterruptedException {
        Cosmetics c = new Cosmetics(registry, new CosmeticsState(null));
        c.uploader((key, w, h, argb) -> "lumora:x/" + key);
        c.worker(Runnable::run);
        c.setEquipped(List.of("puppy"));
        PlayerInput in = new PlayerInput();
        in.self = true;
        in.firstPerson = true;
        in.onGround = true;
        in.id = UUID.randomUUID();
        c.state().setOptions("puppy", Options.DEFAULT.withSpeed(200));
        for (int i = 0; i < 80; i++) {
            in.frame++;
            c.pets(in); // it is there and has grown to its size
            Thread.sleep(10);
        }
        assertTrue(c.instance("puppy").ahead > 0.3, "speed: " + c.instance("puppy").ahead);
        c.options(true, true, false, true); // without animation only the settings change the shape
        c.state().setOptions("puppy", null);
        in.frame++;
        PetFrame.Pet p = c.pets(in).pet(0);
        assertEquals("lumora:textures/cosmetics/puppy.png", p.texture());
        assertEquals(-1, p.color());
        assertEquals(RenderMode.CUTOUT, p.render());
        float[] before = heights(p);
        c.state().setOptions("puppy", Options.DEFAULT.withScale(150));
        float[] large = heights(c.pets(in).pet(0));
        assertEquals((before[1] - before[0]) * 1.5f, large[1] - large[0], 0.02);
        assertEquals(before[0], large[0], 0.02, "it still stands on the ground");
        c.state().setOptions("puppy", new Options(null, 0, 8, 0).withColor(0xFFFF8000).withOpacity(50).withGlow(1));
        PetFrame f = c.pets(in);
        float[] high = heights(f.pet(0));
        assertEquals(before[0] + 0.5f, high[0], 0.05);
        assertEquals("lumora:x/tint/puppy", f.pet(0).texture());
        assertEquals(0x7FFF8000, f.pet(0).color());
        assertEquals(RenderMode.EMISSIVE, f.pet(0).render());
        assertEquals(2, f.count());
        assertEquals("lumora:x/tint/details_puppy", f.pet(1).texture());
        assertEquals(0x7FFFFFFF, f.pet(1).color());
        assertEquals(f.pet(0).x(), f.pet(1).x());
    }

    /** Lowest and highest point. */
    private static float[] heights(PetFrame.Pet p) {
        float[] r = {Float.MAX_VALUE, -Float.MAX_VALUE};
        for (int v = 0; v < p.vertices(); v++) {
            r[0] = Math.min(r[0], p.data()[v * CosmeticMesh.STRIDE + 1]);
            r[1] = Math.max(r[1], p.data()[v * CosmeticMesh.STRIDE + 1]);
        }
        return r;
    }

    @Test
    void animationSpeed() {
        CosmeticDefinition d = registry.cosmetic("propeller_cap");
        Cosmetics.CosmeticInstance normal = new Cosmetics.CosmeticInstance(d, new dev.lumora.core.cosmetics.anim.Molang.Scope());
        Cosmetics.CosmeticInstance fast = new Cosmetics.CosmeticInstance(d, new dev.lumora.core.cosmetics.anim.Molang.Scope());
        normal.build(100, "idle", false, true, 100, 5);
        fast.build(100, "idle", false, true, 200, 5);
        double t = 100;
        for (int i = 0; i < 6; i++) {
            t += 0.05;
            fast.build(t, "idle", false, true, 200, t - 95);
        }
        // after 0.3 s at double speed it is where the normal one is after 0.6 s
        float[] a = fast.build(t, "idle", false, true, 200, t - 95).data(AttachPoint.HEAD).clone();
        float[] early = normal.build(100.3, "idle", false, true, 100, 5.3).data(AttachPoint.HEAD).clone();
        float[] b = normal.build(100.6, "idle", false, true, 100, 5.6).data(AttachPoint.HEAD).clone();
        assertTrue(apart(a, early) > 0.05, "it is somewhere else than at normal speed");
        assertEquals(0, apart(a, b), 0.01);
    }

    private static float apart(float[] a, float[] b) {
        float worst = 0;
        for (int i = 0; i < a.length; i++) {
            worst = Math.max(worst, Math.abs(a[i] - b[i]));
        }
        return worst;
    }

    /** {@code "options"} in the JSON of a cosmetic takes settings away, adds some or limits them. */
    @Test
    void ownCosmeticsChooseTheirSettings() {
        JsonObject block = Json.parse("{\"turn\":true,\"color\":false,\"size\":{\"min\":80,\"max\":900},\"name_speed\":true,\"side\":5}").getAsJsonObject();
        List<CosmeticOption.Spec> s = CosmeticOption.specs(CosmeticOption.defaults(null, "waist", RenderMode.CUTOUT, false, null), block);
        assertEquals(List.of(CosmeticOption.HEIGHT, CosmeticOption.SIDE, CosmeticOption.DEPTH, CosmeticOption.SIZE, CosmeticOption.TURN,
                CosmeticOption.GLOW), s.stream().map(CosmeticOption.Spec::option).toList());
        assertEquals(new CosmeticOption.Spec(CosmeticOption.SIZE, 80, 150), s.get(3));
        assertEquals(80, s.get(3).clamp(10));
        assertEquals(105, s.get(3).clamp(103.4f));
    }

    /** While a slider is dragged nothing is sent; who may see it counts at once. */
    @Test
    void changesAreSentWhenItIsQuiet() {
        CosmeticsState state = new CosmeticsState(null);
        CosmeticsSync sync = new CosmeticsSync(new Cosmetics(registry, state), () -> null, () -> null);
        JsonArray a = Json.parse("[{\"id\":\"halo\"}]").getAsJsonArray();
        JsonArray b = Json.parse("[{\"id\":\"halo\",\"scale\":120}]").getAsJsonArray();
        long now = System.currentTimeMillis() + 60_000;
        assertTrue(sync.mayPublish(a, "all", now));
        assertTrue(sync.mayPublish(a, "all", now + 1), "nothing new: the client compares");
        assertFalse(sync.mayPublish(b, "all", now + 1000), "too soon after the last one");
        assertTrue(sync.mayPublish(b, "none", now + 1000));
        state.setOptionsQuiet("halo", Options.DEFAULT.withScale(130));
        assertFalse(sync.mayPublish(a, "none", state.touched() + 1000));
        assertTrue(sync.mayPublish(a, "none", now + 10_000));
    }
}
