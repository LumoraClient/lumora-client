package dev.lumora.client.render;

import com.mojang.blaze3d.platform.GlStateManager;
import dev.lumora.core.cosmetics.Cosmetics;
import dev.lumora.core.cosmetics.NameFx;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.font.TextRenderer;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Animated player names ({@link NameFx}) for Minecraft 1.12.2: takes a name with its formatting codes apart into its
 * characters and draws them one by one, each with its place and its exact colour.
 */
public final class NameFxText {
    private static final int[] COLORS = {0x000000, 0x0000AA, 0x00AA00, 0x00AAAA, 0xAA0000, 0xAA00AA, 0xFFAA00, 0xAAAAAA,
            0x555555, 0x5555FF, 0x55FF55, 0x55FFFF, 0xFF5555, 0xFF55FF, 0xFFFF55, 0xFFFFFF};

    private NameFxText() {
    }

    /** The characters of a line and the style codes (bold, italic ...) before each. */
    private static NameFx.Line line(TextRenderer font, String text, String player, List<String> styles, List<String> codes) {
        NameFx.LineBuilder b = new NameFx.LineBuilder();
        int color = 0xFFFFFF;
        String colorCode = "";
        String style = "";
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            i += Character.charCount(cp);
            if (cp == '\u00a7' && i < text.length()) {
                char code = Character.toLowerCase(text.charAt(i++));
                int c = "0123456789abcdef".indexOf(code);
                if (c >= 0) {
                    color = COLORS[c];
                    colorCode = "\u00a7" + code;
                    style = "";
                } else if (code == 'r') {
                    color = 0xFFFFFF;
                    colorCode = "\u00a7r";
                    style = "";
                } else if ("klmno".indexOf(code) >= 0) {
                    style += "\u00a7" + code;
                }
                continue;
            }
            String s = new String(Character.toChars(cp));
            b.add(s, color, font == null ? 6 : font.getStringWidth(style + s));
            styles.add(style);
            codes.add(colorCode);
        }
        return b.build(player);
    }

    /** Draws {@code text}, which starts at {@code x}, in the opacity of {@code color}. */
    public static void draw(TextRenderer font, String text, NameFx.Style fx, String player, int x, int y, int color, boolean shadow) {
        List<String> styles = new ArrayList<>();
        NameFx.Line line = line(font, text, player, styles, new ArrayList<>());
        float opacity = (color >>> 24) / 255f;
        NameFx.draw(line, fx, Cosmetics.nameTime(), (glyph, i, gx, gy, argb, layer) -> {
            int a = Math.round((argb >>> 24) * opacity);
            if (a >= 26) { // Minecraft leaves out anything fainter
                // towards the camera (backwards for a name tag of this version), so glow, name and sparks do not flicker
                // through each other
                float z = -0.1f * (layer + 1);
                GlStateManager.translate(0f, 0f, z);
                font.draw(i < 0 ? glyph : styles.get(i) + glyph, x + gx, y + gy, a << 24 | argb & 0xFFFFFF, shadow && layer == NameFx.MAIN);
                GlStateManager.translate(0f, 0f, -z);
            }
        });
    }

    /** The name in the tab list: this version knows only the 16 chat colours there, so the nearest ones. */
    public static String tab(String name, UUID id) {
        NameFx.Style fx = Cosmetics.nameEffect(id);
        if (fx == null || name == null) {
            return name;
        }
        var network = MinecraftClient.getInstance().getNetworkHandler();
        var entry = network == null ? null : network.getPlayerListEntry(id);
        List<String> styles = new ArrayList<>();
        List<String> codes = new ArrayList<>();
        NameFx.Line line = line(null, name, entry == null ? null : entry.getProfile().getName(), styles, codes);
        int[] colors = NameFx.colors(line, fx, Cosmetics.nameTime());
        StringBuilder out = new StringBuilder();
        String last = "";
        for (int i = 0; i < line.length(); i++) {
            String code = (line.animated(i) ? NameTagIcons.code(colors[i]) : codes.get(i)) + styles.get(i);
            if (!code.equals(last)) {
                out.append(code);
                last = code;
            }
            out.append(line.glyph(i));
        }
        return out.append("\u00a7r").toString();
    }
}
