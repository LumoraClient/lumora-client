package dev.lumora.client.render;

import dev.lumora.api.game.WorldAccess;
import dev.lumora.client.api.McHudGraphics;
import dev.lumora.core.cosmetics.Cosmetics;
import dev.lumora.core.cosmetics.CosmeticsModule;
import dev.lumora.core.cosmetics.NameFinder;
import dev.lumora.core.cosmetics.NameFx;
import dev.lumora.core.cosmetics.NameRow;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.ActiveTextCollector;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.renderer.state.gui.GuiTextRenderState;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import net.minecraft.network.chat.TextColor;
import net.minecraft.util.FormattedCharSequence;
import org.joml.Matrix3x2f;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Animated player names ({@link NameFx}) for this Minecraft version: takes a name apart into its characters and hands
 * them out one by one, each with its place and colour; the name tag mixin draws them. In the tab list and the chat only
 * the name in the row is replaced ({@link NameRow}), everything around it is drawn as Minecraft would.
 */
public final class NameFxText {
    /** Colour of a name that only draws its box: so transparent that Minecraft leaves out every pixel of the text. */
    public static final int HIDDEN = 0x04FFFFFF;

    /** Draws one character. */
    public interface Out {
        /** @param z towards the camera, so glow, name and sparks do not flicker through each other */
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
                out.glyph(glyph, i < 0 ? Style.EMPTY : styles[i], x + gx, y + gy, 0.1f * (layer + 1), a << 24 | argb & 0xFFFFFF, layer == NameFx.MAIN);
            }
        });
    }

    /** One character as a component. */
    public static Component component(String glyph, Style style) {
        return Component.literal(glyph).withStyle(style);
    }

    // --- names in a row of text: tab list and chat

    /** A piece of a row: a name to animate, or ({@code line} is {@code null}) the text around it. */
    private record Part(FormattedCharSequence text, float x, NameFx.Line line, UUID player) {
    }

    /** A row with names taken apart, and the styles of all its characters. */
    private record Row(Part[] parts, Style[] styles) {
    }

    /** Whose name a row of the tab list shows, and which of its characters come from the server (not icons or notes). */
    private record TabName(UUID player, int from, int to) {
    }

    /** Draws one text of a row; higher layers lie on top. */
    private interface Painter {
        void text(FormattedCharSequence text, float x, float y, int color, boolean shadow, int layer);
    }

    private static final NameFinder<Row> CHAT = new NameFinder<>(true);
    /** Names of the tab list drawn right now, by the very component Minecraft draws. */
    private static final Map<Component, TabName> TAB = new IdentityHashMap<>();
    private static int fontState;

    /** Fonts changed: rows are measured again. */
    static void clear() {
        CHAT.clear();
    }

    /** Draws a line of the chat in which animated names stand; {@code false}: there are none, draw it as usual. */
    public static boolean chat(GuiGraphicsExtractor g, Font font, FormattedCharSequence line, float x, float y, int color, boolean shadow) {
        Row row = chatRow(font, line);
        if (row == null) {
            return false;
        }
        draw(g, font, row, x, y, color, shadow);
        return true;
    }

    /** Whether the chat is being drawn: its lines go through the text collector of the GUI like many other texts. */
    private static boolean drawingChat;

    public static void drawingChat(boolean drawing) {
        drawingChat = drawing;
    }

    /**
     * The same for a line in the text collector: what to draw instead goes to {@code out}. The collector goes on looking
     * for hover texts and clicks in the original line.
     */
    public static boolean chat(Font font, FormattedCharSequence line, int x, int y, ActiveTextCollector.Parameters p, boolean shadow, Consumer<GuiTextRenderState> out) {
        Row row = drawingChat ? chatRow(font, line) : null;
        if (row == null) {
            return false;
        }
        draw(row, x, y, net.minecraft.util.ARGB.white(p.opacity()), shadow, (text, gx, gy, c, s, layer) ->
                out.accept(new GuiTextRenderState(font, text, new Matrix3x2f(p.pose()).translate(gx, gy), 0, 0, c, 0, s, false, p.scissor())));
        return true;
    }

    private static Row chatRow(Font font, FormattedCharSequence line) {
        if (!CHAT.update(NameFxText::players)) {
            return null;
        }
        int state = McHudGraphics.fontState();
        if (state != fontState) {
            fontState = state;
            CHAT.clear();
        }
        return CHAT.line(line, () -> row(font, line, CHAT::find));
    }

    /** Everybody whose name may stand in the chat: the tab list and the players in the world (servers can hide them there). */
    private static List<WorldAccess.TabEntry> players() {
        List<WorldAccess.TabEntry> out = new ArrayList<>();
        Minecraft mc = Minecraft.getInstance();
        var connection = mc.getConnection();
        if (connection != null) {
            for (var info : connection.getOnlinePlayers()) {
                out.add(new WorldAccess.TabEntry(info.getProfile().id(), info.getProfile().name()));
            }
        }
        if (mc.level != null) {
            for (var player : mc.level.players()) {
                out.add(new WorldAccess.TabEntry(player.getUUID(), player.getScoreboardName()));
            }
        }
        return out;
    }

    /** Whether the name of {@code player} is animated in the tab list. */
    static boolean inTab(UUID player) {
        return CosmeticsModule.namesInTab() && Cosmetics.nameEffect(player) != null;
    }

    /** Minecraft starts drawing its tab list: the rows of the last frame are gone. */
    public static void tabStart() {
        TAB.clear();
    }

    /** {@code row} is about to be drawn in the tab list; {@code name} is the part from the server, {@code before} stands in front of it. */
    static void tabRow(Component row, UUID player, Component before, Component name) {
        int from = before == null ? 0 : length(before) + 1;
        TAB.put(row, new TabName(player, from, from + length(name)));
    }

    /** Draws a row of Minecraft's tab list with an animated name; {@code false}: draw it as usual. */
    public static boolean tab(GuiGraphicsExtractor g, Font font, Component row, float x, float y, int color) {
        TabName t = TAB.get(row);
        return t != null && tab(g, font, row.getVisualOrderText(), t, x, y, color, true);
    }

    /** The same for the tab list of an addon, which draws nothing but the name. */
    public static boolean tab(GuiGraphicsExtractor g, Font font, FormattedCharSequence name, UUID player, float x, float y, int color, boolean shadow) {
        return inTab(player) && tab(g, font, name, new TabName(player, 0, Integer.MAX_VALUE), x, y, color, shadow);
    }

    private static boolean tab(GuiGraphicsExtractor g, Font font, FormattedCharSequence text, TabName t, float x, float y, int color, boolean shadow) {
        var connection = Minecraft.getInstance().getConnection();
        var info = connection == null ? null : connection.getPlayerInfo(t.player);
        String name = info == null ? null : info.getProfile().name();
        Row row = row(font, text, chars -> List.of(NameFinder.in(chars, t.from, t.to, name, t.player)));
        if (row == null) {
            return false;
        }
        draw(g, font, row, x, y, color, shadow);
        return true;
    }

    private static int length(Component text) {
        int[] n = {0};
        text.getVisualOrderText().accept((i, style, cp) -> {
            n[0]++;
            return true;
        });
        return n[0];
    }

    /** Takes {@code text} apart at the names in it; {@code null} if there are none. */
    private static Row row(Font font, FormattedCharSequence text, Function<int[], List<NameFinder.Match>> names) {
        List<Integer> found = new ArrayList<>();
        List<Style> of = new ArrayList<>();
        text.accept((i, style, cp) -> {
            found.add(cp);
            of.add(style);
            return true;
        });
        int[] chars = found.stream().mapToInt(Integer::intValue).toArray();
        Style[] styles = of.toArray(new Style[0]);
        List<NameFinder.Match> matches = new ArrayList<>(names.apply(chars));
        matches.removeIf(m -> m.from() >= m.to() || of.subList(m.from(), m.to()).stream().anyMatch(Style::isObfuscated));
        if (matches.isEmpty()) {
            return null;
        }
        NameFx.LineBuilder line = new NameFx.LineBuilder();
        float[] x = new float[chars.length + 1];
        for (int i = 0; i < chars.length; i++) {
            float width = font.getSplitter().stringWidth(FormattedCharSequence.codepoint(chars[i], styles[i]));
            TextColor c = styles[i].getColor();
            line.add(new String(Character.toChars(chars[i])), c == null ? 0xFFFFFF : c.getValue(), width);
            x[i + 1] = x[i] + width;
        }
        List<Part> parts = new ArrayList<>();
        int at = 0;
        for (NameFinder.Match m : matches) {
            if (m.from() > at) {
                parts.add(new Part(piece(chars, styles, at, m.from()), x[at], null, null));
            }
            parts.add(new Part(piece(chars, styles, m.from(), m.to()), x[m.from()], line.build(m.from(), m.to()), m.player()));
            at = m.to();
        }
        if (at < chars.length) {
            parts.add(new Part(piece(chars, styles, at, chars.length), x[at], null, null));
        }
        return new Row(parts.toArray(new Part[0]), styles);
    }

    private static FormattedCharSequence piece(int[] chars, Style[] styles, int from, int to) {
        return sink -> {
            for (int i = from; i < to; i++) {
                if (!sink.accept(i - from, styles[i], chars[i])) {
                    return false;
                }
            }
            return true;
        };
    }

    private static void draw(Row row, float x, float y, int color, boolean shadow, Painter out) {
        float opacity = (color >>> 24) / 255f;
        double time = Cosmetics.nameTime();
        for (Part part : row.parts) {
            NameFx.Style fx = part.line == null ? null : Cosmetics.nameEffect(part.player);
            if (fx == null) {
                out.text(part.text, x + part.x, y, color, shadow, NameFx.BELOW);
                continue;
            }
            for (NameRow.Run run : NameRow.runs(part.line, fx, time)) {
                int c = run.color(opacity);
                if (c != 0) {
                    out.text(glyphs(run, row.styles), x + run.x(), y + run.y(), c, shadow && run.layer() == NameFx.MAIN, run.layer());
                }
            }
        }
    }

    /** The characters of a run, each in its colour and otherwise in the style it has in the row (bold, font). */
    private static FormattedCharSequence glyphs(NameRow.Run run, Style[] styles) {
        Style[] own = new Style[run.size()];
        for (int i = 0; i < own.length; i++) {
            own[i] = (run.index(i) < 0 ? Style.EMPTY : styles[run.index(i)]).withColor(TextColor.fromRgb(run.rgb(i)));
        }
        return sink -> {
            for (int i = 0; i < own.length; i++) {
                if (!sink.accept(i, own[i], run.codePoint(i))) {
                    return false;
                }
            }
            return true;
        };
    }

    /** Draws a row with names. */
    private static void draw(GuiGraphicsExtractor g, Font font, Row row, float x, float y, int color, boolean shadow) {
        draw(row, x, y, color, shadow, (text, gx, gy, c, s, layer) -> {
            g.pose().pushMatrix();
            g.pose().translate(gx, gy);
            g.text(font, text, 0, 0, c, s);
            g.pose().popMatrix();
        });
    }
}
