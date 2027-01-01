package dev.lumora.core.browser;

import dev.lumora.api.input.Keys;
import dev.lumora.api.render.HudGraphics;
import dev.lumora.api.render.TextureRef;
import dev.lumora.core.Platform;
import dev.lumora.core.theme.LumoraTheme;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * Lumora's "create world" menu: three picture cards for the game mode, below them name, difficulty and cheats, and
 * the rarer settings behind a button. Data packs, game rules and experiments stay in Minecraft's own menu, which opens
 * with the values chosen here ("Mehr Optionen").
 */
public final class CreateWorldView extends BrowserView {
    private static final int PICTURE_W = 640;
    private static final int PICTURE_H = 360;
    private static final int ROW = 20;
    private static final int GAP = 6;
    private static final WorldPlan.Mode[] MODES = WorldPlan.Mode.values();
    /** The game modes that have a picture: without this Minecraft would show its pink squares for a missing one. */
    private static final List<WorldPlan.Mode> PICTURES = Arrays.stream(MODES)
            .filter(m -> CreateWorldView.class.getResource("/assets/lumora/" + path(m)) != null).toList();

    private final Field name;
    private final Field seed;
    private WorldPlan.Mode mode = WorldPlan.Mode.SURVIVAL;
    private WorldPlan.Difficulty difficulty = WorldPlan.Difficulty.NORMAL;
    /** Chosen by the player; null follows the game mode like in Minecraft (on in creative). */
    private Boolean cheats;
    private WorldPlan.Type type = WorldPlan.Type.NORMAL;
    private boolean structures = true;
    private boolean bonusChest;
    private boolean expanded;

    public CreateWorldView(Platform platform, BrowserPlatform game) {
        super(platform, game);
        name = new Field(32, t("Neue Welt", "New World"));
        seed = new Field(32, t("Seed (leer = zufällig)", "Seed (empty = random)"));
        focus = null; // the arrow keys choose the game mode first
    }

    /** The world as chosen so far. */
    WorldPlan plan() {
        String n = name.value().strip();
        return new WorldPlan(n.isEmpty() ? name.placeholder : n, mode, difficulty,
                cheats == null ? mode == WorldPlan.Mode.CREATIVE : cheats, seed.value(), type, structures, bonusChest);
    }

    @Override
    String title() {
        return t("Neue Welt erstellen", "Create a new world");
    }

    @Override
    Field defaultFocus() {
        return null;
    }

    // --- drawing ---

    @Override
    void content(HudGraphics g, int left, int right, int top, int bottom, int mx, int my) {
        int rows = expanded ? 4 : 2;
        int room = bottom - top - rows * (ROW + GAP);
        int w = Math.min(right - left, 720);
        int x = left + (right - left - w) / 2;
        int cardW = (w - 2 * GAP) / 3;
        int cardH = Math.max(36, Math.min(room, cardW * PICTURE_H / PICTURE_W));
        int y = top + Math.max(0, (room - cardH) / 2);
        for (int i = 0; i < MODES.length; i++) {
            card(g, MODES[i], x + i * (cardW + GAP), y, cardW, cardH, mx, my);
        }
        y += cardH + GAP;
        WorldPlan p = plan();

        int r = x + w;
        if (p.hardcore()) {
            r -= note(g, r, y, t("Immer schwer, ohne Cheats", "Always hard, no cheats")) + GAP;
        } else {
            r -= toggle(g, r, y, ROW, "Cheats", p.cheats(), mx, my, () -> cheats = !p.cheats()) + GAP;
            r -= choice(g, r, y, t("Schwierigkeit: ", "Difficulty: ") + difficultyName(difficulty), mx, my,
                    () -> difficulty = next(WorldPlan.Difficulty.values(), difficulty)) + GAP;
        }
        field(g, name, x, y, Math.max(60, r - x), ROW, focus == name, mx, my, () -> focus = name);
        y += ROW + GAP;

        String more = t("Weitere Einstellungen ", "More settings ") + (expanded ? "▴" : "▾");
        button(g, x, y, g.textWidth(more) + 18, ROW, more, Style.GHOST, mx, my, this::toggleMore);
        y += ROW + GAP;
        if (!expanded) {
            return;
        }
        r = x + w;
        r -= choice(g, r, y, t("Welttyp: ", "World type: ") + typeName(type), mx, my,
                () -> type = next(WorldPlan.Type.values(), type)) + GAP;
        field(g, seed, x, y, Math.max(60, r - x), ROW, focus == seed, mx, my, () -> focus = seed);
        y += ROW + GAP;
        r = x + w;
        r -= toggle(g, r, y, ROW, t("Strukturen", "Structures"), structures, mx, my, () -> structures = !structures) + GAP;
        if (!p.hardcore()) {
            toggle(g, r, y, ROW, t("Bonustruhe", "Bonus chest"), bonusChest, mx, my, () -> bonusChest = !bonusChest);
        }
    }

    private void card(HudGraphics g, WorldPlan.Mode m, int x, int y, int w, int h, int mx, int my) {
        boolean on = m == mode;
        boolean hover = mx >= x && mx < x + w && my >= y && my < y + h;
        g.roundedRect(x, y, w, h, 4, on ? LumoraTheme.accent() : hover ? LumoraTheme.accentHover() : BORDER);
        // the picture fills the card; what does not fit its shape is cut off evenly
        int iw = w - 4;
        int ih = h - 4;
        float s = Math.max(iw / (float) PICTURE_W, ih / (float) PICTURE_H);
        int rw = Math.min(PICTURE_W, Math.round(iw / s));
        int rh = Math.min(PICTURE_H, Math.round(ih / s));
        if (PICTURES.contains(m)) {
            g.texture(picture(m), x + 2, y + 2, iw, ih, (PICTURE_W - rw) / 2f, (PICTURE_H - rh) / 2f, rw, rh, PICTURE_W, PICTURE_H);
        } else {
            g.fill(x + 2, y + 2, x + w - 2, y + h - 2, plain(m));
        }
        if (!on && !hover) {
            g.fill(x + 2, y + 2, x + w - 2, y + h - 2, 0x60070B14);
        }
        boolean hint = h >= 50;
        int band = hint ? 26 : 15;
        g.fill(x + 2, y + h - 2 - band, x + w - 2, y + h - 2, 0xB0070B14);
        g.text("§l" + fit(g, modeName(m), w - 16), x + 7, y + h - band + 2, TEXT, true);
        if (hint) {
            g.text(fit(g, modeHint(m), w - 14), x + 7, y + h - 13, MUTED, false);
        }
        hits.add(new Hit(x, y, x + w, y + h, () -> mode = m));
    }

    static TextureRef picture(WorldPlan.Mode m) {
        return new TextureRef("lumora", path(m));
    }

    private static String path(WorldPlan.Mode m) {
        return "textures/gui/world/" + m.name().toLowerCase(Locale.ROOT) + ".png";
    }

    /** The colour of a card whose picture is not there. */
    private static int plain(WorldPlan.Mode m) {
        return switch (m) {
            case SURVIVAL -> 0xFF2F6B45;
            case CREATIVE -> 0xFF2D5F94;
            case HARDCORE -> 0xFF7A2E35;
        };
    }

    /** A button ending at {@code right} that steps through the values; returns its width. */
    private int choice(HudGraphics g, int right, int y, String label, int mx, int my, Runnable action) {
        int w = g.textWidth(label) + 16;
        button(g, right - w, y, w, ROW, label, Style.SECONDARY, mx, my, action);
        return w;
    }

    private int note(HudGraphics g, int right, int y, String text) {
        int w = g.textWidth(text);
        g.text(text, right - w, y + (ROW - 8) / 2, MUTED, false);
        return w;
    }

    private static <T> T next(T[] values, T now) {
        return values[(List.of(values).indexOf(now) + 1) % values.length];
    }

    private String modeName(WorldPlan.Mode m) {
        return switch (m) {
            case SURVIVAL -> t("Überleben", "Survival");
            case CREATIVE -> t("Kreativ", "Creative");
            case HARDCORE -> "Hardcore";
        };
    }

    private String modeHint(WorldPlan.Mode m) {
        return switch (m) {
            case SURVIVAL -> t("Sammeln und überleben", "Gather and survive");
            case CREATIVE -> t("Frei bauen und fliegen", "Build and fly freely");
            case HARDCORE -> t("Nur ein Leben", "Only one life");
        };
    }

    private String difficultyName(WorldPlan.Difficulty d) {
        return switch (d) {
            case PEACEFUL -> t("Friedlich", "Peaceful");
            case EASY -> t("Einfach", "Easy");
            case NORMAL -> "Normal";
            case HARD -> t("Schwer", "Hard");
        };
    }

    private String typeName(WorldPlan.Type v) {
        return switch (v) {
            case NORMAL -> "Standard";
            case FLAT -> t("Flachland", "Superflat");
            case LARGE_BIOMES -> t("Große Biome", "Large biomes");
            case AMPLIFIED -> t("Zerklüftet", "Amplified");
        };
    }

    @Override
    void bottomButtons(HudGraphics g, int x, int y, int h, int maxX, int mx, int my) {
        buttonRow(g, List.of(
                new BarButton(t("Welt erstellen", "Create world"), t("Erstellen", "Create"), Style.PRIMARY, this::create),
                new BarButton(t("Mehr Optionen", "More options"), t("Mehr", "More"), Style.SECONDARY,
                        () -> game.createWorld(plan(), true))),
                x, y, h, maxX, mx, my);
    }

    // --- actions ---

    private void create() {
        game.createWorld(plan(), false);
    }

    private void toggleMore() {
        expanded = !expanded;
        if (!expanded && focus == seed) {
            focus = null;
        }
    }

    private void stepMode(int by) {
        mode = MODES[(mode.ordinal() + by + MODES.length) % MODES.length];
    }

    /** Cards (null), name and, while shown, seed: the places Tab and the up and down keys go through. */
    private void moveFocus(int by, boolean wrap) {
        List<Field> stops = expanded ? java.util.Arrays.asList(null, name, seed) : java.util.Arrays.asList(null, name);
        int i = stops.indexOf(focus) + by;
        focus = stops.get(wrap ? Math.floorMod(i, stops.size()) : Math.max(0, Math.min(stops.size() - 1, i)));
        if (focus != null) {
            focus.selectAll();
        }
    }

    @Override
    public boolean keyPressed(int key, boolean ctrl, boolean shift) {
        switch (key) {
            case Keys.ENTER, 335 -> create();
            case Keys.TAB -> moveFocus(shift ? -1 : 1, true);
            case Keys.DOWN -> moveFocus(1, false);
            case Keys.UP -> moveFocus(-1, false);
            case Keys.LEFT, Keys.RIGHT -> {
                if (focus != null) {
                    return super.keyPressed(key, ctrl, shift);
                }
                stepMode(key == Keys.LEFT ? -1 : 1);
            }
            default -> {
                return super.keyPressed(key, ctrl, shift);
            }
        }
        return true;
    }

    @Override
    public boolean charTyped(char ch) {
        if (focus == null) {
            focus = name; // just start typing the name
        }
        return super.charTyped(ch);
    }

    // --- this menu has no list ---

    @Override
    int toolbar(HudGraphics g, int left, int right, int y, int h, int mx, int my) {
        return left;
    }

    @Override
    int rowCount() {
        return 0;
    }

    @Override
    void drawRow(HudGraphics g, int index, int x, int y, int w, int h, boolean hover, int mx, int my) {
    }

    @Override
    void activate(int index) {
    }

    @Override
    String emptyText() {
        return "";
    }
}
