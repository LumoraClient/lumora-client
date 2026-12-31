package dev.lumora.core.cosmetics;

import dev.lumora.core.cosmetics.anim.AnimationController;
import dev.lumora.core.cosmetics.anim.Molang;
import dev.lumora.core.cosmetics.anim.PoseBuffer;
import dev.lumora.core.cosmetics.model.CosmeticMesh;
import dev.lumora.core.cosmetics.model.MeshBuilder;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** No built-in wing rises above the player's head or reaches the ground, in any state (heights in pixels, feet at 0). */
class WingHeightTest {
    private static final double HEAD = 32;
    private static final double SECONDS = 24;
    /** Fits no beat of the animations, so every phase comes up. */
    private static final double STEP = 0.043;

    @Test
    void wingsStayBelowTheTopOfTheHead() throws Exception {
        CosmeticRegistry r = new CosmeticRegistry(null);
        r.loadBuiltIn();
        List<CosmeticDefinition> wings = r.cosmetics().stream().filter(d -> d.slot().equals("wings") && !d.onlySparks()).toList(); // sparks: FireworksTest
        assertTrue(wings.size() >= 9, "wings: " + wings.size());
        for (CosmeticDefinition d : wings) {
            MeshBuilder builder = new MeshBuilder(d.model());
            List<double[]> painted = painted(d, builder.build(null));
            check(d.id() + " without animation", builder.build(null), painted, false);
            PoseBuffer pose = new PoseBuffer(d.model().boneNames());
            Molang.Scope scope = new Molang.Scope();
            for (String state : d.animations().keySet()) {
                AnimationController c = new AnimationController(scope);
                AnimationController overlay = new AnimationController(scope);
                c.play(d.animations().get(state), 0, 0, false);
                overlay.play(d.overlay(), 0, 0, false);
                for (double t = 0; t < SECONDS; t += STEP) {
                    scope.set(Molang.Query.LIFE_TIME, t);
                    pose.clear();
                    c.sample(t, pose, 1);
                    overlay.sampleAdditive(t, pose, 1);
                    check(d.id() + " " + state + " at " + t, builder.build(pose), painted, state.equals("sneak"));
                }
            }
        }
    }

    private static void check(String what, CosmeticMesh m, List<double[]> painted, boolean sneaking) {
        float[] v = m.data(AttachPoint.BODY);
        double top = Double.NEGATIVE_INFINITY;
        double low = Double.POSITIVE_INFINITY;
        for (int q = 0; q < painted.size(); q++) {
            double[] p = painted.get(q);
            int o = q * 4 * CosmeticMesh.STRIDE;
            for (int i = 0; i < p.length; i += 2) {
                double y = at(v, o, 1, p[i], p[i + 1]) * 16;
                if (sneaking) {
                    // Minecraft leans the body forward by 0.5 and hangs the head one pixel lower than the body
                    y = y * Math.cos(0.5) - at(v, o, 2, p[i], p[i + 1]) * 16 * Math.sin(0.5) - 1;
                }
                top = Math.max(top, 24 - y);
                low = Math.min(low, 24 - y);
            }
        }
        assertTrue(top <= HEAD, what + ": " + top + " is above the head");
        assertTrue(low >= 0, what + ": " + low + " is in the ground");
    }

    /** Per quad the ends of its painted rows (places on the quad, 0 to 1): see-through corners do not count. */
    private static List<double[]> painted(CosmeticDefinition d, CosmeticMesh m) throws Exception {
        BufferedImage tex;
        try (InputStream in = WingHeightTest.class.getResourceAsStream("/assets/lumora/textures/cosmetics/" + d.id() + ".png")) {
            assertNotNull(in, d.id());
            tex = ImageIO.read(in);
        }
        for (AttachPoint a : AttachPoint.values()) {
            assertTrue(a == AttachPoint.BODY || m.vertices(a) == 0, d.id() + " hangs on the body only");
        }
        float[] v = m.data(AttachPoint.BODY);
        List<double[]> out = new ArrayList<>();
        int s = CosmeticMesh.STRIDE;
        for (int o = 0; o < m.vertices(AttachPoint.BODY) * s; o += 4 * s) {
            int columns = texels(v, o, o + s, tex);
            int rows = texels(v, o, o + 3 * s, tex);
            List<Double> ends = new ArrayList<>();
            for (int j = 0; j < rows; j++) {
                int first = -1;
                int last = -1;
                for (int i = 0; i < columns; i++) {
                    double x = at(v, o, 3, (i + 0.5) / columns, (j + 0.5) / rows) * tex.getWidth();
                    double y = at(v, o, 4, (i + 0.5) / columns, (j + 0.5) / rows) * tex.getHeight();
                    if (tex.getRGB((int) x, (int) y) >>> 24 != 0) {
                        first = first < 0 ? i : first;
                        last = i;
                    }
                }
                if (first >= 0) {
                    for (int edge = j; edge <= j + 1; edge++) {
                        ends.addAll(List.of((double) first / columns, (double) edge / rows, (last + 1.0) / columns, (double) edge / rows));
                    }
                }
            }
            out.add(ends.stream().mapToDouble(Double::doubleValue).toArray());
        }
        assertTrue(out.stream().anyMatch(p -> p.length > 0), d.id() + " is painted");
        return out;
    }

    private static int texels(float[] v, int a, int b, BufferedImage tex) {
        return Math.max(1, Math.round(Math.abs(v[b + 3] - v[a + 3]) * tex.getWidth() + Math.abs(v[b + 4] - v[a + 4]) * tex.getHeight()));
    }

    /** Value {@code c} of a vertex, at a place on the quad that starts at {@code o}. */
    private static double at(float[] v, int o, int c, double s, double t) {
        int stride = CosmeticMesh.STRIDE;
        return v[o + c] + s * (v[o + stride + c] - v[o + c]) + t * (v[o + 3 * stride + c] - v[o + c]);
    }
}
