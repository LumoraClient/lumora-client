package dev.lumora.core.chat.preview;

import javax.imageio.ImageIO;
import javax.imageio.ImageReadParam;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import javax.imageio.stream.MemoryCacheImageInputStream;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Iterator;

/**
 * A decoded picture for a preview.
 *
 * @param argb  its pixels, row by row
 * @param title the page's title, or null
 */
public record PreviewImage(int width, int height, int[] argb, String title) {
    /** Longest side of the texture. */
    static final int MAX_SIDE = 1600;
    /** Pictures with more pixels than this are not decoded (a small file can claim to be huge). */
    static final long MAX_PIXELS = 60_000_000L;

    /** Decodes PNG, JPEG, GIF (first picture) or BMP and scales it down; throws if it is none of them or too large. */
    public static PreviewImage decode(byte[] file, String title) throws IOException {
        return decode(file, title, MAX_SIDE);
    }

    /** @param side longest side of the result */
    public static PreviewImage decode(byte[] file, String title, int side) throws IOException {
        try (ImageInputStream in = new MemoryCacheImageInputStream(new ByteArrayInputStream(file))) {
            Iterator<ImageReader> readers = ImageIO.getImageReaders(in);
            if (!readers.hasNext()) {
                throw new IOException("not a picture");
            }
            ImageReader r = readers.next();
            try {
                r.setInput(in, true, true);
                int w = r.getWidth(0);
                int h = r.getHeight(0);
                if (w <= 1 || h <= 1 || (long) w * h > MAX_PIXELS) {
                    throw new IOException("picture size " + w + "x" + h);
                }
                ImageReadParam p = r.getDefaultReadParam();
                // rounded up: at most twice the size of the texture is ever in memory
                int step = Math.max(1, (Math.max(w, h) + side * 2 - 1) / (side * 2));
                p.setSourceSubsampling(step, step, 0, 0);
                BufferedImage img = r.read(0, p);
                return scaled(img, title, side);
            } finally {
                r.dispose();
            }
        } catch (RuntimeException e) {
            throw new IOException("broken picture", e); // decoders throw all kinds of errors for broken files
        }
    }

    private static PreviewImage scaled(BufferedImage img, String title, int side) {
        double f = Math.min(1.0, (double) side / Math.max(img.getWidth(), img.getHeight()));
        int w = Math.max(1, (int) Math.round(img.getWidth() * f));
        int h = Math.max(1, (int) Math.round(img.getHeight() * f));
        BufferedImage out = img;
        if (f < 1) {
            out = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
            Graphics2D g = out.createGraphics();
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g.drawImage(img, 0, 0, w, h, null);
            g.dispose();
        }
        return new PreviewImage(w, h, out.getRGB(0, 0, w, h, null, 0, w), title);
    }
}
