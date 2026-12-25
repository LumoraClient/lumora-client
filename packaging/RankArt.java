import javax.imageio.ImageIO;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.GradientPaint;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.AffineTransform;
import java.awt.geom.Path2D;
import java.awt.image.BufferedImage;
import java.io.File;

/**
 * Generates the symbols of the Lumora ranks for the badge font, one 18x16 cell each (two empty columns keep a gap to the
 * star before it): bolt (LAC+), gem (Gremium), shield (Team), crown (Founder). Colors as in
 * {@code dev.lumora.social.model.Rank}, dark outline like the star.
 * <pre>java packaging/RankArt.java lumora-core/src/main/resources/assets/lumora/textures/font/ranks.png</pre>
 */
public class RankArt {
    static final int W = 18, H = 16, GAP = 2, SS = 16;
    static final int[] COLORS = {0x3DD68C, 0x8B5CF6, 0xF2555A, 0xF5B342};
    /** Outlines in a 16x16 cell. */
    static final double[][] SHAPES = {
            {9.6, 1.4, 3.2, 9, 7.2, 9, 6.0, 14.6, 12.8, 6.6, 8.6, 6.6},
            {4.6, 2.4, 11.4, 2.4, 14.4, 6.4, 8, 14.2, 1.6, 6.4},
            {8, 1.6, 13.8, 3.6, 13.6, 8.6, 11.6, 12.2, 8, 14.6, 4.4, 12.2, 2.4, 8.6, 2.2, 3.6},
            {1.6, 4.4, 4.9, 7.8, 8, 2.2, 11.1, 7.8, 14.4, 4.4, 13, 13.6, 3, 13.6},
    };

    public static void main(String[] args) throws Exception {
        BufferedImage big = new BufferedImage(W * SHAPES.length * SS, H * SS, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = big.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        for (int i = 0; i < SHAPES.length; i++) {
            Path2D p = new Path2D.Double();
            double[] s = SHAPES[i];
            p.moveTo(s[0], s[1]);
            for (int k = 2; k < s.length; k += 2) {
                p.lineTo(s[k], s[k + 1]);
            }
            p.closePath();
            g.setTransform(AffineTransform.getScaleInstance(SS, SS));
            g.translate(i * W + GAP, 0);
            g.setColor(new Color(0x14123A));
            g.setStroke(new BasicStroke(2.4f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            g.draw(p);
            Color c = new Color(COLORS[i]);
            g.setPaint(new GradientPaint(0, 1, mix(c, Color.WHITE, 0.45), 0, 15, c));
            g.fill(p);
        }
        g.dispose();
        // average over the supersampled block, weighted by alpha
        BufferedImage img = new BufferedImage(W * SHAPES.length, H, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < H; y++) {
            for (int x = 0; x < img.getWidth(); x++) {
                long a = 0, r = 0, gr = 0, b = 0;
                for (int j = 0; j < SS * SS; j++) {
                    int c = big.getRGB(x * SS + j % SS, y * SS + j / SS);
                    int ca = c >>> 24;
                    a += ca;
                    r += (long) ca * (c >> 16 & 255);
                    gr += (long) ca * (c >> 8 & 255);
                    b += (long) ca * (c & 255);
                }
                if (a > 0) {
                    img.setRGB(x, y, (int) (a / (SS * SS)) << 24 | (int) (r / a) << 16 | (int) (gr / a) << 8 | (int) (b / a));
                }
            }
        }
        ImageIO.write(img, "png", new File(args[0]));
    }

    static Color mix(Color a, Color b, double t) {
        return new Color((int) (a.getRed() + (b.getRed() - a.getRed()) * t), (int) (a.getGreen() + (b.getGreen() - a.getGreen()) * t),
                (int) (a.getBlue() + (b.getBlue() - a.getBlue()) * t));
    }
}
