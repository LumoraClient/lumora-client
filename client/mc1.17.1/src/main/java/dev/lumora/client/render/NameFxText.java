package dev.lumora.client.render;

import dev.lumora.core.cosmetics.Cosmetics;
import dev.lumora.core.cosmetics.NameFx;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import net.minecraft.network.chat.TextComponent;
import net.minecraft.network.chat.TextColor;
import net.minecraft.util.FormattedCharSequence;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Animated player names ({@link NameFx}) for this Minecraft version: takes a name apart into its characters and hands
 * them out one by one, each with its place and colour; the name tag mixin draws them.
 */
public final class NameFxText {
    /** Colour of a name that only draws its box: so transparent that Minecraft leaves out every pixel of the text. */
    public static final int HIDDEN = 0x04FFFFFF;

    /** Draws one character. */
    public interface Out {
        /** @param z towards the camera (negative for a name tag of this version), so glow, name and sparks do not flicker through each other */
        void glyph(String glyph, Style style, float x, float y, float z, int color, boolean main);
    }

    // the name drawn last: both parts of a name tag (through walls and normal) use the same text
    private static FormattedCharSequence lastText;
    private static String lastPlayer;
    private static NameFx.Line lastLine;
    private static Style[] lastStyles;

    private NameFxText() {
    }

    /** Draws {@code text}, which starts at {@code x}, in the opacity of {@code color}. */
    public static void draw(Font font, FormattedCharSequence text, NameFx.Style fx, String player, float x, float y, int color, Out out) {
        if (text != lastText || !java.util.Objects.equals(player, lastPlayer)) {
            NameFx.LineBuilder b = new NameFx.LineBuilder();
            List<Style> styles = new ArrayList<>();
            text.accept((i, style, cp) -> {
                String s = new String(Character.toChars(cp));
                TextColor c = style.getColor();
                b.add(s, c == null ? 0xFFFFFF : c.getValue(), font.getSplitter().stringWidth(FormattedCharSequence.codepoint(cp, style)));
                styles.add(style.withColor((TextColor) null));
                return true;
            });
            lastLine = b.build(player);
            lastStyles = styles.toArray(new Style[0]);
            lastText = text;
            lastPlayer = player;
        }
        Style[] styles = lastStyles;
        float opacity = (color >>> 24) / 255f;
        NameFx.draw(lastLine, fx, Cosmetics.nameTime(), (glyph, i, gx, gy, argb, layer) -> {
            int a = Math.round((argb >>> 24) * opacity);
            if (a >= 26) { // Minecraft leaves out anything fainter
                out.glyph(glyph, i < 0 ? Style.EMPTY : styles[i], x + gx, y + gy, -0.1f * (layer + 1), a << 24 | argb & 0xFFFFFF, layer == NameFx.MAIN);
            }
        });
    }

    /** One character as a component. */
    public static Component component(String glyph, Style style) {
        return new TextComponent(glyph).withStyle(style);
    }

    /** The name in the tab list: the same colours, but every character stays in its place. */
    public static Component tab(Component name, UUID id) {
        NameFx.Style fx = Cosmetics.nameEffect(id);
        if (fx == null) {
            return name;
        }
        var connection = Minecraft.getInstance().getConnection();
        var info = connection == null ? null : connection.getPlayerInfo(id);
        NameFx.LineBuilder b = new NameFx.LineBuilder();
        List<Style> styles = new ArrayList<>();
        name.visit((style, s) -> {
            s.codePoints().forEach(cp -> {
                TextColor c = style.getColor();
                b.add(new String(Character.toChars(cp)), c == null ? 0xFFFFFF : c.getValue(), 6);
                styles.add(style);
            });
            return Optional.empty();
        }, Style.EMPTY);
        NameFx.Line line = b.build(info == null ? null : info.getProfile().getName());
        int[] colors = NameFx.colors(line, fx, Cosmetics.nameTime());
        MutableComponent out = new TextComponent("");
        for (int i = 0; i < line.length(); i++) {
            Style style = styles.get(i);
            out.append(component(line.glyph(i), line.animated(i) ? style.withColor(TextColor.fromRgb(colors[i])) : style));
        }
        return out;
    }
}
