import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Font;
import java.awt.GradientPaint;
import java.awt.Graphics2D;
import java.awt.RadialGradientPaint;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;

/**
 * Pictures of the launcher setup (NSIS, src-tauri/nsis) from the Lumora icon, in twice the size the setup shows:
 *   java packaging/InstallerArt.java packaging/icons/icon-256.png launcher-app/src/main/resources/lumora/fonts/silkscreen-regular.ttf launcher-tauri/src-tauri/nsis
 */
public final class InstallerArt {
    public static void main(String[] a) throws Exception {
        BufferedImage icon = ImageIO.read(new File(a[0]));
        Font font = Font.createFont(Font.TRUETYPE_FONT, new File(a[1]));
        File out = new File(a[2]);

        // welcome and finish page: navy with one soft light at the top right, as the launcher window
        BufferedImage side = new BufferedImage(328, 628, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = graphics(side);
        g.setPaint(new GradientPaint(0, 0, new Color(0x0B, 0x12, 0x20), 0, 628, new Color(0x05, 0x08, 0x10)));
        g.fillRect(0, 0, 328, 628);
        g.setPaint(new RadialGradientPaint(300, 40, 420, new float[]{0, 1}, new Color[]{new Color(59, 130, 246, 90), new Color(59, 130, 246, 0)}));
        g.fillRect(0, 0, 328, 628);
        g.drawImage(icon, 74, 170, 180, 180, null);
        g.setFont(font.deriveFont(48f));
        g.setColor(Color.WHITE);
        center(g, "Lumora", 410);
        g.setFont(font.deriveFont(24f));
        g.setColor(new Color(0x93, 0xC5, 0xFD));
        center(g, "Launcher", 446);
        g.dispose();
        write(side, new File(out, "sidebar.bmp"));

        // header of the other pages: the icon on the white of the setup, which draws it at the left edge
        BufferedImage head = new BufferedImage(300, 114, BufferedImage.TYPE_INT_RGB);
        g = graphics(head);
        g.setColor(Color.WHITE);
        g.fillRect(0, 0, 300, 114);
        g.drawImage(icon, 18, 12, 90, 90, null);
        g.dispose();
        write(head, new File(out, "header.bmp"));
    }

    private static Graphics2D graphics(BufferedImage i) {
        Graphics2D g = i.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        return g;
    }

    private static void center(Graphics2D g, String s, int y) {
        g.drawString(s, (328 - g.getFontMetrics().stringWidth(s)) / 2, y);
    }

    private static void write(BufferedImage i, File f) throws IOException {
        // 24 bit without transparency: the only kind NSIS shows
        BufferedImage rgb = new BufferedImage(i.getWidth(), i.getHeight(), BufferedImage.TYPE_3BYTE_BGR);
        rgb.getGraphics().drawImage(i, 0, 0, null);
        if (!ImageIO.write(rgb, "bmp", f)) {
            throw new IOException("no BMP writer");
        }
    }
}
