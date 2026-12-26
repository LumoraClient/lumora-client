package dev.lumora.core.cosmetics;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.InputStream;

/**
 * Prepares a cosmetic's texture for a colour of the player's choice. Multiplying a coloured texture with a colour only
 * makes it muddy, so the picture is taken apart once: {@code neutral} has the shape and the shading in light grey and
 * is multiplied with the colour while drawing, {@code details} keeps what should stay as it is (eyes, teeth, outlines,
 * metal on a coloured cosmetic) and is drawn as it is. The two never have the same pixel. Any number of colours needs
 * only these two textures.
 *
 * @param details {@code null} if there is nothing to keep
 */
record CosmeticTint(int width, int height, int[] neutral, int[] details) {
    /** How light the coloured part becomes: its upper quarter gets this grey, so the chosen colour is what one sees. */
    private static final double LIGHT = 0.9;
    /** A black texture is not made lighter than this many times; it would only show noise. */
    private static final double MAX_GAIN = 8;

    /** The texture {@code lumora:textures/...} from the class path, {@code null} if it cannot be read. */
    static CosmeticTint load(String texture) {
        int colon = texture.indexOf(':');
        String path = "/assets/" + texture.substring(0, Math.max(0, colon)) + "/" + texture.substring(colon + 1);
        try (InputStream in = CosmeticTint.class.getResourceAsStream(path)) {
            BufferedImage img = in == null ? null : ImageIO.read(in);
            if (img == null) {
                return null;
            }
            int w = img.getWidth();
            int h = img.getHeight();
            return of(w, h, img.getRGB(0, 0, w, h, null, 0, w));
        } catch (IOException | RuntimeException e) {
            return null; // then the colour is multiplied onto the texture itself
        }
    }

    static CosmeticTint of(int width, int height, int[] argb) {
        int seen = 0;
        int colored = 0;
        for (int p : argb) {
            if (p >>> 24 >= 26) {
                seen++;
                colored += grey(p) ? 0 : 1;
            }
        }
        // on something coloured the grey, white and black parts are details; something grey or white is coloured as a whole
        boolean keep = colored * 4 >= seen;
        int[] histogram = new int[256];
        int count = 0;
        for (int p : argb) {
            if (p >>> 24 >= 26 && !(keep && grey(p))) {
                histogram[light(p)]++;
                count++;
            }
        }
        int bright = 255;
        for (int above = 0; bright > 1; bright--) {
            above += histogram[bright];
            if (above * 4 > count) {
                break;
            }
        }
        double gain = Math.min(MAX_GAIN, LIGHT * 255 / bright);
        int[] neutral = new int[argb.length];
        int[] details = null;
        for (int i = 0; i < argb.length; i++) {
            int p = argb[i];
            if (keep && p >>> 24 >= 26 && grey(p)) {
                if (details == null) {
                    details = new int[argb.length];
                }
                details[i] = p;
                continue;
            }
            int l = (int) Math.min(255, Math.round(light(p) * gain));
            neutral[i] = p & 0xFF000000 | l << 16 | l << 8 | l;
        }
        return new CosmeticTint(width, height, neutral, details);
    }

    /** White, black or a grey between: no colour of its own to replace. */
    private static boolean grey(int p) {
        int r = p >> 16 & 255;
        int g = p >> 8 & 255;
        int b = p & 255;
        int max = Math.max(r, Math.max(g, b));
        int min = Math.min(r, Math.min(g, b));
        return max < 40 || (max - min) * 100 < max * 14;
    }

    private static int light(int p) {
        return Math.min(255, ((p >> 16 & 255) * 77 + (p >> 8 & 255) * 150 + (p & 255) * 29) >> 8);
    }
}
