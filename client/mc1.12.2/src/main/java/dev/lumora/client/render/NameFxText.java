package dev.lumora.client.render;

import com.mojang.blaze3d.platform.GlStateManager;
import dev.lumora.api.game.WorldAccess;
import dev.lumora.client.api.McHudGraphics;
import dev.lumora.core.cosmetics.Cosmetics;
import dev.lumora.core.cosmetics.CosmeticsModule;
import dev.lumora.core.cosmetics.NameFinder;
import dev.lumora.core.cosmetics.NameFx;
import dev.lumora.core.cosmetics.NameRow;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.font.TextRenderer;
import net.minecraft.entity.player.PlayerEntity;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;

/**
 * Animated player names ({@link NameFx}) for Minecraft 1.12.2: takes a text with its formatting codes apart into its
 * characters and draws them one by one, each with its place and its exact colour. In the tab list and the chat only the
 * name in the row is replaced ({@link NameRow}), everything around it is drawn as Minecraft would.
 */
public final class NameFxText {
    private static final int[] COLORS = {0x000000, 0x0000AA, 0x00AA00, 0x00AAAA, 0xAA0000, 0xAA00AA, 0xFFAA00, 0xAAAAAA,
            0x555555, 0x5555FF, 0x55FF55, 0x55FFFF, 0xFF5555, 0xFF55FF, 0xFFFF55, 0xFFFFFF};

    private NameFxText() {
    }

    /** The characters of a text, and before each its colour, its colour code and its style codes (bold, italic ...). */
    private static final class Chars {
        final List<String> glyphs = new ArrayList<>();
        final List<Integer> colors = new ArrayList<>();
        final List<String> codes = new ArrayList<>();
        final List<String> styles = new ArrayList<>();
        /** Where the character is in the text with its codes. */
        final List<Integer> places = new ArrayList<>();

        Chars(String text) {
            int color = 0xFFFFFF;
            String code = "";
            String style = "";
            for (int i = 0; i < text.length(); ) {
                int place = i;
                int cp = text.codePointAt(i);
                i += Character.charCount(cp);
                if (cp == '\u00a7' && i < text.length()) {
                    char c = Character.toLowerCase(text.charAt(i++));
                    int known = "0123456789abcdef".indexOf(c);
                    if ("klmno".indexOf(c) >= 0) {
                        style += "\u00a7" + c;
                        continue;
                    }
                    // like the font: a code it does not know is white
                    color = known >= 0 ? COLORS[known] : 0xFFFFFF;
                    code = known >= 0 ? "\u00a7" + c : c == 'r' ? "\u00a7r" : "\u00a7f";
                    style = "";
                    continue;
                }
                glyphs.add(new String(Character.toChars(cp)));
                colors.add(color);
                codes.add(code);
                styles.add(style);
                places.add(place);
            }
        }

        float width(TextRenderer font, int i) {
            return font.getStringWidth(styles.get(i) + glyphs.get(i));
        }

        NameFx.LineBuilder line(TextRenderer font) {
            NameFx.LineBuilder b = new NameFx.LineBuilder();
            for (int i = 0; i < glyphs.size(); i++) {
                b.add(glyphs.get(i), colors.get(i), width(font, i));
            }
            return b;
        }
    }

    /** Draws {@code text}, which starts at {@code x}, in the opacity of {@code color}. */
    public static void draw(TextRenderer font, String text, NameFx.Style fx, String player, int x, int y, int color, boolean shadow) {
        Chars chars = new Chars(text);
        NameFx.Line line = chars.line(font).build(player);
        float opacity = (color >>> 24) / 255f;
        NameFx.draw(line, fx, Cosmetics.nameTime(), (glyph, i, gx, gy, argb, layer) -> {
            int a = Math.round((argb >>> 24) * opacity);
            if (a >= 26) { // Minecraft leaves out anything fainter
                // towards the camera (backwards for a name tag of this version), so glow, name and sparks do not flicker
                // through each other
                float z = -0.1f * (layer + 1);
                GlStateManager.translate(0f, 0f, z);
                font.draw(i < 0 ? glyph : chars.styles.get(i) + glyph, x + gx, y + gy, a << 24 | argb & 0xFFFFFF, shadow && layer == NameFx.MAIN);
                GlStateManager.translate(0f, 0f, -z);
            }
        });
    }

    // --- names in a row of text: tab list and chat

    /** A piece of a row with its codes: a name to animate, or ({@code line} is {@code null}) the text around it. */
    private record Part(String text, float x, NameFx.Line line, UUID player) {
    }

    /** A row with names taken apart, and the style codes of all its characters. */
    private record Row(List<Part> parts, List<String> styles) {
    }

    /** The texts of the chat are built anew every frame, so equal ones count as the same line. */
    private static final NameFinder<Row> CHAT = new NameFinder<>(false);
    private static int fontState;

    // the row of the tab list whose name was asked for last: Minecraft draws it right after that
    private static String tabText;
    private static UUID tabPlayer;
    private static int tabFrom;
    private static int tabTo;

    /** Fonts changed: rows are measured again. */
    static void clear() {
        CHAT.clear();
    }

    /** Draws a line of the chat in which animated names stand; {@code false}: there are none, draw it as usual. */
    public static boolean chat(TextRenderer font, String line, float x, float y, int color, boolean shadow) {
        if (font.isRightToLeft() || !CHAT.update(NameFxText::players)) { // right to left: the font turns whole lines round
            return false;
        }
        int state = McHudGraphics.fontState();
        if (state != fontState) {
            fontState = state;
            CHAT.clear();
        }
        Row row = CHAT.line(line, () -> row(font, line, CHAT::find));
        if (row == null) {
            return false;
        }
        draw(font, row, x, y, color, shadow);
        return true;
    }

    /** Everybody whose name may stand in the chat: the tab list and the players in the world (servers can hide them there). */
    private static List<WorldAccess.TabEntry> players() {
        List<WorldAccess.TabEntry> out = new ArrayList<>();
        MinecraftClient mc = MinecraftClient.getInstance();
        var handler = mc.getNetworkHandler();
        if (handler != null) {
            for (var info : handler.getPlayerList()) {
                out.add(new WorldAccess.TabEntry(info.getProfile().getId(), info.getProfile().getName()));
            }
        }
        if (mc.world != null) {
            for (PlayerEntity player : mc.world.playerEntities) {
                out.add(new WorldAccess.TabEntry(player.getUuid(), player.getGameProfile().getName()));
            }
        }
        return out;
    }

    /** Whether the name of {@code player} is animated in the tab list. */
    static boolean inTab(UUID player) {
        return CosmeticsModule.namesInTab() && Cosmetics.nameEffect(player) != null;
    }

    /** Minecraft starts drawing its tab list, or the next row has no animated name. */
    public static void tabStart() {
        tabText = null;
    }

    /** {@code row} is about to be drawn in the tab list; {@code name} is the part from the server, {@code before} stands in front of it. */
    static void tabRow(String row, UUID player, String before, String name) {
        tabText = row;
        tabPlayer = player;
        tabFrom = before == null ? 0 : new Chars(before).glyphs.size() + 1;
        tabTo = tabFrom + new Chars(name).glyphs.size();
    }

    /** Draws a row of Minecraft's tab list with an animated name; {@code false}: draw it as usual. */
    public static boolean tab(TextRenderer font, String text, float x, float y, int color) {
        // spectators: the same text in italics
        return tabText != null && (text.equals(tabText) || text.equals("\u00a7o" + tabText))
                && tab(font, text, tabPlayer, tabFrom, tabTo, x, y, color, true);
    }

    /** The same for the tab list of an addon, which draws nothing but the name. */
    public static boolean tab(TextRenderer font, String name, UUID player, float x, float y, int color, boolean shadow) {
        return inTab(player) && tab(font, name, player, 0, Integer.MAX_VALUE, x, y, color, shadow);
    }

    private static boolean tab(TextRenderer font, String text, UUID player, int from, int to, float x, float y, int color, boolean shadow) {
        if (font.isRightToLeft()) {
            return false;
        }
        var handler = MinecraftClient.getInstance().getNetworkHandler();
        var entry = handler == null ? null : handler.getPlayerListEntry(player);
        String name = entry == null ? null : entry.getProfile().getName();
        Row row = row(font, text, chars -> List.of(NameFinder.in(chars, from, to, name, player)));
        if (row == null) {
            return false;
        }
        draw(font, row, x, y, color, shadow);
        return true;
    }

    /** Takes {@code text} apart at the names in it; {@code null} if there are none. */
    private static Row row(TextRenderer font, String text, Function<int[], List<NameFinder.Match>> names) {
        Chars chars = new Chars(text);
        int n = chars.glyphs.size();
        List<NameFinder.Match> matches = new ArrayList<>(names.apply(chars.glyphs.stream().mapToInt(g -> g.codePointAt(0)).toArray()));
        // obfuscated names stay as they are
        matches.removeIf(m -> m.from() >= m.to() || chars.styles.subList(m.from(), m.to()).stream().anyMatch(s -> s.contains("k")));
        if (matches.isEmpty()) {
            return null;
        }
        NameFx.LineBuilder line = chars.line(font);
        float[] x = new float[n + 1];
        for (int i = 0; i < n; i++) {
            x[i + 1] = x[i] + chars.width(font, i);
        }
        List<Part> parts = new ArrayList<>();
        int at = 0;
        for (NameFinder.Match m : matches) {
            if (m.from() > at) {
                parts.add(new Part(piece(text, chars, at, m.from()), x[at], null, null));
            }
            parts.add(new Part(piece(text, chars, m.from(), m.to()), x[m.from()], line.build(m.from(), m.to()), m.player()));
            at = m.to();
        }
        if (at < n) {
            parts.add(new Part(piece(text, chars, at, n), x[at], null, null));
        }
        return new Row(parts, chars.styles);
    }

    /** The characters {@code from} to before {@code to} with the codes that count for them. */
    private static String piece(String text, Chars chars, int from, int to) {
        int end = to < chars.places.size() ? chars.places.get(to) : text.length();
        return chars.codes.get(from) + chars.styles.get(from) + text.substring(chars.places.get(from), end);
    }

    private static void draw(TextRenderer font, Row row, float x, float y, int color, boolean shadow) {
        float opacity = (color >>> 24) / 255f;
        double time = Cosmetics.nameTime();
        for (Part part : row.parts) {
            NameFx.Style fx = part.line == null ? null : Cosmetics.nameEffect(part.player);
            if (fx == null) {
                font.draw(part.text, x + part.x, y, color, shadow);
                continue;
            }
            for (NameRow.Run run : NameRow.runs(part.line, fx, time)) {
                int c = run.color(opacity);
                float gx = x + run.x();
                for (int i = 0; i < run.size() && c != 0; i++) {
                    // this font has no free colours inside a text: letter by letter
                    String glyph = new String(Character.toChars(run.codePoint(i)));
                    String styled = run.index(i) < 0 ? glyph : row.styles.get(run.index(i)) + glyph;
                    font.draw(styled, gx, y + run.y(), c & 0xFF000000 | run.rgb(i), shadow && run.layer() == NameFx.MAIN);
                    gx += font.getStringWidth(styled);
                }
            }
        }
    }
}
