package dev.lumora.core.cosmetics;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CosmeticPictureTest {
    private static final int W = 60;
    private static final int H = 50;

    private final CosmeticRegistry registry = new CosmeticRegistry(null);
    private final CosmeticPicture picture;

    CosmeticPictureTest() {
        registry.loadBuiltIn();
        picture = new CosmeticPicture(registry);
    }

    private int[] draw(String id, CosmeticsState.Options o) {
        return picture.draw(registry.cosmetic(id), o, W, H);
    }

    /** Every cosmetic with a model fills its picture in one direction and is not cut off at the edge. */
    @Test
    void everyCosmeticHasOne() {
        List<int[]> all = new ArrayList<>();
        for (CosmeticDefinition d : registry.cosmetics()) {
            int[] p = picture.draw(d, CosmeticsState.Options.DEFAULT, W, H);
            if (d.model() == null) {
                assertNull(p, d.id());
                continue;
            }
            int left = W;
            int right = 0;
            int top = H;
            int bottom = 0;
            for (int i = 0; i < p.length; i++) {
                if (p[i] >>> 24 > 64) {
                    left = Math.min(left, i % W);
                    right = Math.max(right, i % W + 1);
                    top = Math.min(top, i / W);
                    bottom = Math.max(bottom, i / W + 1);
                }
            }
            assertTrue(right - left >= W * 0.85 || bottom - top >= H * 0.85, d.id() + " is small: " + left + ".." + right + ", " + top + ".." + bottom);
            assertTrue(left > 0 && right < W && top > 0 && bottom < H, d.id() + " is cut off: " + left + ".." + right + ", " + top + ".." + bottom);
            for (int[] other : all) {
                assertFalse(Arrays.equals(other, p), d.id() + " looks like another one");
            }
            all.add(p);
        }
    }

    /** The same picture whatever was drawn before; another variant, colour or size gives another one. */
    @Test
    void showsHowItIsSetUp() {
        CosmeticsState.Options normal = CosmeticsState.Options.DEFAULT;
        int[] first = draw("phoenix_wings", normal);
        draw("panda", normal);
        assertArrayEquals(first, draw("phoenix_wings", normal));
        assertFalse(Arrays.equals(first, draw("phoenix_wings", normal.withColor(0xFF00FF00))));
        assertFalse(Arrays.equals(first, draw("phoenix_wings", normal.withScale(150))));
        CosmeticDefinition d = registry.cosmetic("glasses_2027");
        String other = d.variants().get(1).id();
        assertFalse(Arrays.equals(draw(d.id(), normal), draw(d.id(), normal.withVariant(other))));
    }

    /** A picked colour is on the picture. */
    @Test
    void takesTheColour() {
        int[] p = draw("beanie", CosmeticsState.Options.DEFAULT.withColor(0xFF0000FF));
        long blue = Arrays.stream(p).filter(c -> c >>> 24 > 200 && (c & 255) > (c >> 16 & 255) + 60).count();
        assertTrue(blue > 100, "blue pixels: " + blue);
        assertEquals(W * H, p.length);
    }
}
