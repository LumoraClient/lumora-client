package dev.lumora.core.cosmetics.ui;

import dev.lumora.api.render.HudGraphics;
import dev.lumora.core.cosmetics.CosmeticDefinition;
import dev.lumora.core.cosmetics.CosmeticOption;
import dev.lumora.core.cosmetics.Cosmetics;
import dev.lumora.core.cosmetics.CosmeticsState.Options;
import dev.lumora.core.cosmetics.NameFx;
import dev.lumora.core.hub.HubGlyphs;
import dev.lumora.api.input.Keys;
import dev.lumora.social.PlayerSkins;

import java.util.ArrayList;
import java.util.List;

/**
 * The settings of one cosmetic: its variant and whatever its definition lists ({@link CosmeticOption}), side by side in as
 * many columns as fit, scrollable. Sliders are dragged or moved with the mouse wheel, a right click takes a setting back. Changes count at
 * once, also for what is worn; the file is written when it stays quiet.
 */
final class OptionsPanel {
    private static final String K = "lumora.cosmetics.";
    private static final int SLIDER_H = 25;
    private static final int LINE_H = 19;
    /** A field with its label above. */
    private static final int FIELD_H = 30;
    /** Height of the title line. */
    private static final int HEAD_H = 21;
    private static final int COLUMN_W = 128;
    private static final int COLUMN_GAP = 12;
    private static final int TEXT_H = 41;
    /** What was typed counts after this pause, or at once with Enter or a click elsewhere. */
    private static final long TYPED_MS = 1200;
    private static final long SAVE_MS = 700;

    private final Cosmetics cosmetics;
    private final UiHost host;
    private final ColorPicker picker;
    private CosmeticDefinition shown;
    private int scroll;
    private int maxScroll;
    /** The scrolled area: x, y, w, h; {@code null} while the panel is not drawn. */
    private int[] area;
    private int[] box;
    /** Where the colour picker opens in the middle of: x, y, w, h. */
    private int[] around;
    private final List<Slider> sliders = new ArrayList<>();
    private CosmeticOption.Spec drag;
    private long scrolledAt;
    /** When something was changed that is not in the file yet, 0 for nothing. */
    private long unsaved;

    private final Ui.TextBox skin = new Ui.TextBox(16);
    private boolean typing;
    private long typedAt;
    /** The field for a player name: x, y, w, h; {@code null} while it is not shown. */
    private int[] skinField;

    private boolean variantOpen;
    /** Variant field: x, y, w, h, index of the current variant; {@code null} while no field is shown. */
    private int[] variantField;

    private record Slider(CosmeticOption.Spec spec, int x, int y, int w) {
    }

    OptionsPanel(Cosmetics cosmetics, UiHost host) {
        this.cosmetics = cosmetics;
        this.host = host;
        this.picker = new ColorPicker(host);
    }

    private String tr(String key) {
        return host.tr(K + key);
    }

    /** At the start of every frame. */
    void begin(CosmeticDefinition d) {
        if (d != shown) {
            typed();
            save();
            typing = false;
            shown = d;
            scroll = 0;
            drag = null;
            variantOpen = false;
            picker.close();
        }
        area = null;
        box = null;
        variantField = null;
        skinField = null;
        sliders.clear();
        if (typedAt != 0 && System.currentTimeMillis() - typedAt > TYPED_MS) {
            typed();
        }
        if (unsaved != 0 && drag == null && System.currentTimeMillis() - unsaved > SAVE_MS) {
            save();
        }
    }

    /** Takes over the name in the field. */
    private void typed() {
        if (typedAt != 0) {
            typedAt = 0;
            change(options().withSkin(skin.get()));
        }
    }

    /** Writes what was changed. */
    void save() {
        typed();
        if (unsaved != 0) {
            unsaved = 0;
            cosmetics.state().flush();
        }
    }

    private Options options() {
        return cosmetics.state().options(shown.id());
    }

    private void change(Options o) {
        if (o.equals(options())) {
            return;
        }
        cosmetics.state().setOptionsQuiet(shown.id(), o);
        unsaved = System.currentTimeMillis();
        if (!cosmetics.previewSet().contains(shown.id())) {
            cosmetics.togglePreview(shown); // one wants to see what one changes
        }
    }

    // --- drawing

    /** What is picked stands before what is dragged. */
    private static List<CosmeticOption.Spec> order(CosmeticDefinition d) {
        List<CosmeticOption.Spec> out = new ArrayList<>(d.options());
        out.sort(java.util.Comparator.comparingInt(s -> switch (s.option().kind) {
            case COLOR -> 0;
            case TEXT -> 1;
            case SLIDER -> 2;
            case SWITCH -> 3;
        }));
        return out;
    }

    private static int columns(int w) {
        return Math.max(1, (w - 14 + COLUMN_GAP) / (COLUMN_W + COLUMN_GAP));
    }

    /** Height of the panel that shows everything without scrolling. */
    static int height(CosmeticDefinition d, int w) {
        int total = 0;
        for (int h : lines(d, columns(w))) {
            total += h;
        }
        return HEAD_H + total + 5;
    }

    /** How high each line of settings is; the variant is the first setting. */
    private static int[] lines(CosmeticDefinition d, int columns) {
        List<Integer> heights = new ArrayList<>();
        if (d.variants().size() > 1) {
            heights.add(FIELD_H);
        }
        order(d).forEach(s -> heights.add(rowHeight(s.option().kind)));
        int[] out = new int[(heights.size() + columns - 1) / columns];
        for (int i = 0; i < heights.size(); i++) {
            out[i / columns] = Math.max(out[i / columns], heights.get(i));
        }
        return out;
    }

    /** The whole panel; {@code window}: where the colour picker opens in the middle of. */
    void draw(HudGraphics g, Ui.Regions regions, int x, int y, int w, int h, int[] window, int mx, int my) {
        CosmeticDefinition d = shown;
        Options o = options();
        box = new int[] {x, y, w, h};
        around = window;
        g.card(x, y, w, h, 6, Ui.CARD, Ui.BORDER);
        int bw = Math.min(w / 2, g.textWidth(tr("reset")) + 14);
        g.text(Ui.fit(g, tr("option.customize"), w - 20 - bw), x + 7, y + 7, Ui.TEXT, false);
        Ui.button(g, regions, x + w - bw - 5, y + 4, bw, 14, tr("reset"), false, !o.equals(Options.DEFAULT), mx, my, () -> {
            typedAt = 0;
            typing = false;
            change(Options.DEFAULT);
            save();
        });
        int top = y + HEAD_H;
        int bottom = y + h - 4;
        area = new int[] {x + 1, top, w - 2, bottom - top};
        int columns = columns(w);
        int[] lines = lines(d, columns);
        int total = 0;
        for (int line : lines) {
            total += line;
        }
        maxScroll = Math.max(0, total - area[3]);
        scroll = Math.max(0, Math.min(scroll, maxScroll));
        int cw = (w - 14 - (maxScroll > 0 ? 4 : 0) - (columns - 1) * COLUMN_GAP) / columns;
        int ry = top - scroll;
        List<CosmeticOption.Spec> list = order(d);
        int first = d.variants().size() > 1 ? 1 : 0;
        g.enableScissor(x + 1, top, x + w - 1, bottom);
        for (int i = 0; i < list.size() + first; i++) {
            int rx = x + 7 + i % columns * (cw + COLUMN_GAP);
            if (visible(ry, lines[i / columns])) {
                if (i < first) {
                    g.text(tr("option.variant"), rx, ry + 2, Ui.MUTED, false);
                    variantField(g, regions, rx, ry + 12, cw, mx, my);
                } else {
                    CosmeticOption.Spec s = list.get(i - first);
                    switch (s.option().kind) {
                        case SLIDER -> slider(g, regions, s, o, rx, ry, cw, mx, my);
                        case SWITCH -> toggle(g, regions, s.option(), o, rx, ry, cw, mx, my);
                        case COLOR -> color(g, regions, o, rx, ry, cw, mx, my);
                        case TEXT -> skin(g, regions, o, rx, ry, cw, mx, my);
                    }
                }
            }
            if ((i + 1) % columns == 0) {
                ry += lines[i / columns];
            }
        }
        g.disableScissor();
        if (maxScroll > 0) {
            int barH = Math.max(12, area[3] * area[3] / total);
            int barY = top + (area[3] - barH) * scroll / maxScroll;
            g.fill(x + w - 5, barY, x + w - 3, barY + barH, Ui.BORDER);
        }
    }

    /** Where the slider of a setting was drawn (x, y of its middle, width), {@code null} if it is scrolled away (tests). */
    int[] sliderAt(CosmeticOption option) {
        for (Slider s : sliders) {
            if (s.spec.option() == option && inside(s.x, s.y + 6)) {
                return new int[] {s.x, s.y + 6, s.w};
            }
        }
        return null;
    }

    /** The scrolled area as drawn last, {@code null} without a panel (tests). */
    int[] area() {
        return area;
    }

    ColorPicker picker() {
        return picker;
    }

    private boolean visible(int y, int h) {
        return y + h > area[1] && y < area[1] + area[3];
    }

    private boolean inside(double x, double y) {
        return area != null && x >= area[0] && x < area[0] + area[2] && y >= area[1] && y < area[1] + area[3];
    }

    /** A clickable part of a row; what is scrolled out of the area cannot be clicked. */
    private void region(Ui.Regions regions, int x, int y, int w, int h, Runnable left, Runnable right) {
        int y0 = area == null ? y : Math.max(y, area[1]);
        int y1 = area == null ? y + h : Math.min(y + h, area[1] + area[3]);
        if (y1 > y0) {
            regions.add(x, y0, w, y1 - y0, left, right);
        }
    }

    /** Label on the left; on the right the value and, if it was changed, a button that takes it back. */
    private void label(HudGraphics g, Ui.Regions regions, CosmeticOption option, Options o, String value, int x, int y, int w, int mx, int my) {
        boolean changed = option.changed(shown, o);
        int vw = value == null ? 0 : g.textWidth(value) + 4;
        g.text(Ui.fit(g, tr("option." + key(option)), w - 14 - vw), x, y, changed ? Ui.TEXT : Ui.MUTED, false);
        if (value != null) {
            g.rightText(value, x + w - 13, y, changed ? Ui.ACCENT : Ui.MUTED, false);
        }
        if (changed) {
            boolean hot = inside(mx, my) && Ui.hover(mx, my, x + w - 11, y - 2, 12, 12);
            HubGlyphs.draw(g, "reset", x + w - 9, y, hot ? Ui.TEXT : Ui.DIM);
            region(regions, x + w - 11, y - 2, 12, 12, () -> reset(option), () -> reset(option));
        }
    }

    private static String key(CosmeticOption option) {
        return switch (option) {
            case NAME_SPEED -> "speed";
            case NAME_STRENGTH -> "strength";
            default -> option.id();
        };
    }

    private static int rowHeight(CosmeticOption.Kind kind) {
        return switch (kind) {
            case SLIDER -> SLIDER_H;
            case TEXT -> TEXT_H;
            case COLOR -> FIELD_H;
            case SWITCH -> LINE_H;
        };
    }

    private void reset(CosmeticOption option) {
        if (option == CosmeticOption.SKIN) {
            typedAt = 0;
            typing = false;
        }
        change(option.reset(shown, options()));
        save();
    }

    private void slider(HudGraphics g, Ui.Regions regions, CosmeticOption.Spec s, Options o, int x, int y, int w, int mx, int my) {
        CosmeticOption option = s.option();
        float v = option.get(shown, o);
        label(g, regions, option, o, value(option, v), x, y + 2, w, mx, my);
        sliders.add(new Slider(s, x, y + 11, w));
        boolean hot = drag == s || drag == null && !popup() && inside(mx, my) && Ui.hover(mx, my, x, y + 11, w, 12);
        int by = y + 14;
        g.roundedRect(x, by, w, 5, 2, Ui.FIELD);
        g.outline(x, by, w, 5, hot ? Ui.ACCENT_DIM : Ui.BORDER);
        int zero = knob(s, option.normal(shown), x, w);
        int at = knob(s, v, x, w);
        g.fill(Math.min(zero, at) + 1, by + 1, Math.max(zero, at) + 1, by + 4, Ui.ACCENT);
        g.fill(zero, by - 1, zero + 1, by + 6, Ui.DIM);
        g.roundedRect(at - 2, by - 3, 5, 11, 2, hot ? 0xFFFFFFFF : option.changed(shown, o) ? Ui.ACCENT : Ui.MUTED);
    }

    private static int knob(CosmeticOption.Spec s, float v, int x, int w) {
        float t = Math.max(0, Math.min(1, (v - s.min()) / (s.max() - s.min())));
        return x + 2 + Math.round(t * (w - 5));
    }

    /** "+2.5 px", "120 %", "-15°". */
    static String value(CosmeticOption option, float v) {
        if (option == CosmeticOption.NAME_SPEED || option == CosmeticOption.NAME_STRENGTH) {
            return NameFx.percent(option == CosmeticOption.NAME_SPEED ? 0 : 1, v) + " %";
        }
        String n = v == Math.round(v) ? Integer.toString(Math.round(v)) : Float.toString(v);
        boolean signed = option.min < 0;
        return (signed && v > 0 ? "+" : "") + n + (option.unit.equals("°") || option.unit.isEmpty() ? "" : " ") + option.unit;
    }

    private void toggle(HudGraphics g, Ui.Regions regions, CosmeticOption option, Options o, int x, int y, int w, int mx, int my) {
        boolean on = option.get(shown, o) > 0;
        region(regions, x, y, w, LINE_H - 1, () -> {
            change(option.with(shown, options(), on ? 0 : 1));
            save();
        }, () -> reset(option));
        label(g, regions, option, o, null, x, y + 4, w, mx, my);
        Ui.toggle(g, x + w - 13 - Ui.SWITCH_W, y + 3, on, true, !popup() && inside(mx, my) && Ui.hover(mx, my, x, y, w, LINE_H - 1));
    }

    private void color(HudGraphics g, Ui.Regions regions, Options o, int x, int y, int w, int mx, int my) {
        region(regions, x, y + 12, w, 14, () -> picker.show(options().color(),
                rgb -> change(options().withColor(0xFF000000 | rgb)), () -> {
                    change(options().withColor(0));
                    save();
                }), () -> reset(CosmeticOption.COLOR));
        label(g, regions, CosmeticOption.COLOR, o, null, x, y + 2, w, mx, my);
        boolean hot = picker.open() || !popup() && inside(mx, my) && Ui.hover(mx, my, x, y + 12, w, 14);
        g.card(x, y + 12, w, 14, 3, Ui.FIELD, hot ? Ui.ACCENT : Ui.BORDER);
        boolean chosen = o.color() != 0;
        if (chosen) {
            g.fill(x + 3, y + 15, x + 13, y + 23, o.color());
        } else {
            // no colour of its own: all of them
            for (int i = 0; i < 10; i++) {
                g.fill(x + 3 + i, y + 15, x + 4 + i, y + 23, java.awt.Color.HSBtoRGB(i / 10f, 0.7f, 1));
            }
        }
        g.text(Ui.fit(g, chosen ? ColorPicker.hex(o.color()) : tr("option.original"), w - 19), x + 17, y + 15, chosen ? Ui.TEXT : Ui.MUTED, false);
    }

    /** Field for the name of the player whose skin it wears, below it what became of it. */
    private void skin(HudGraphics g, Ui.Regions regions, Options o, int x, int y, int w, int mx, int my) {
        label(g, regions, CosmeticOption.SKIN, o, null, x, y + 2, w, mx, my);
        if (!typing && typedAt == 0) {
            skin.text.setLength(0);
            skin.append(o.skin());
        }
        skin.draw(g, x, y + 12, w, 15, tr("skin.own"), typing);
        skinField = new int[] {x, y + 12, w, 15};
        if (typedAt != 0 || o.skin() == null) {
            return;
        }
        PlayerSkins.State state = cosmetics.skinState(o.skin());
        g.text(Ui.fit(g, tr("skin." + state.name().toLowerCase(java.util.Locale.ROOT)), w), x, y + 29,
                state == PlayerSkins.State.READY ? Ui.ACCENT : Ui.MUTED, false);
    }

    /** Where the field for the player name was drawn (tests). */
    int[] skinField() {
        return skinField;
    }

    /** Drop-down field: click opens the list (drawn last, over everything), the wheel steps through it. */
    void variantField(HudGraphics g, Ui.Regions regions, int x, int y, int w, int mx, int my) {
        CosmeticDefinition d = shown;
        CosmeticDefinition.Variant v = d.variant(options().variant());
        boolean hot = !popup() && Ui.hover(mx, my, x, y, w, 14);
        g.card(x, y, w, 14, 3, hot ? Ui.ROW_HOVER : Ui.FIELD, variantOpen ? Ui.ACCENT : hot ? Ui.ACCENT_DIM : Ui.BORDER);
        // a picked colour counts more than the variant's
        g.text(Ui.fit(g, variantName(v), w - 18), x + 5, y + 3, options().color() == 0 ? Ui.TEXT : Ui.DIM, false);
        g.text(variantOpen ? "▴" : "▾", x + w - 10, y + 3, Ui.MUTED, false);
        region(regions, x, y, w, 14, () -> variantOpen = !variantOpen, () -> setVariant(shown.variants().get(0)));
        variantField = new int[] {x, y, w, 14, d.variants().indexOf(v)};
    }

    private String variantName(CosmeticDefinition.Variant v) {
        return shown.translated() ? host.tr(v.name()) : v.name();
    }

    /** What lies on top of the whole menu: the open variant list or the colour picker. */
    void popups(HudGraphics g, Ui.Regions regions, int height, int mx, int my) {
        if (picker.open()) {
            if (box == null) {
                picker.close();
                return;
            }
            picker.draw(g, around[0], around[1], around[2], around[3], options().color(), mx, my);
        }
        int[] f = variantField;
        if (!variantOpen || f == null) {
            variantOpen = false;
            return;
        }
        int n = shown.variants().size();
        int row = 14;
        int lh = n * row + 4;
        int ly = f[1] + f[3] + 2 + lh <= height - 4 ? f[1] + f[3] + 2 : Math.max(2, f[1] - 2 - lh);
        // a click anywhere else only closes the list
        regions.add(0, 0, 1 << 14, 1 << 14, () -> variantOpen = false, () -> variantOpen = false);
        g.card(f[0], ly, f[2], lh, 4, Ui.CARD, Ui.ACCENT);
        for (int i = 0; i < n; i++) {
            CosmeticDefinition.Variant v = shown.variants().get(i);
            int ry = ly + 2 + i * row;
            boolean hot = Ui.hover(mx, my, f[0] + 2, ry, f[2] - 4, row);
            if (hot || i == f[4]) {
                g.fill(f[0] + 2, ry, f[0] + f[2] - 2, ry + row, hot ? Ui.ROW_HOVER : Ui.ROW);
            }
            g.text(Ui.fit(g, variantName(v), f[2] - 18), f[0] + 6, ry + 3, i == f[4] ? Ui.ACCENT : Ui.TEXT, false);
            if (i == f[4]) {
                Ui.check(g, f[0] + f[2] - 12, ry + 3, Ui.ACCENT);
            }
            regions.add(f[0] + 2, ry, f[2] - 4, row, () -> {
                setVariant(v);
                variantOpen = false;
            });
        }
    }

    /** Choosing a variant means wanting its colours: a picked one goes. */
    private void setVariant(CosmeticDefinition.Variant v) {
        change(options().withColor(0).withVariant(v.id().equals(shown.variants().get(0).id()) ? null : v.id()));
    }

    // --- mouse and keyboard; true: it was meant for the panel

    /** Whether a list or the picker is open and takes every click. */
    boolean popup() {
        return variantOpen || picker.open();
    }

    boolean closePopup() {
        boolean was = popup() || typing;
        typing = false;
        typedAt = 0; // Escape: as it was
        variantOpen = false;
        picker.close();
        return was;
    }

    boolean press(double x, double y, int button) {
        int[] f = skinField;
        boolean field = !popup() && f != null && inside(x, y) && x >= f[0] && x < f[0] + f[2] && y >= f[1] && y < f[1] + f[3];
        if (field) {
            typing = true;
            if (button == 1) {
                skin.text.setLength(0);
                typedAt = System.currentTimeMillis();
            }
            return true;
        }
        if (typing) {
            typing = false;
            save();
        }
        if (picker.open()) {
            picker.press(x, y);
            return true;
        }
        if (variantOpen || !inside(x, y)) {
            return false;
        }
        for (Slider s : sliders) {
            if (x >= s.x - 2 && x < s.x + s.w + 2 && y >= s.y && y < s.y + 12) {
                if (button == 1) {
                    reset(s.spec.option());
                } else if (button == 0) {
                    drag = s.spec;
                    slide(s, x);
                }
                return true;
            }
        }
        return false;
    }

    private void slide(Slider s, double x) {
        double t = Math.max(0, Math.min(1, (x - s.x - 2) / Math.max(1, s.w - 5)));
        float v = s.spec.clamp((float) (s.spec.min() + t * (s.spec.max() - s.spec.min())));
        float normal = s.spec.option().normal(shown);
        if (Math.abs(knob(s.spec, normal, s.x, s.w) - x) < 2.5 && normal >= s.spec.min() && normal <= s.spec.max()) {
            v = normal; // easy to hit again
        }
        change(s.spec.option().with(shown, options(), v));
    }

    boolean drag(double x, double y) {
        if (picker.open()) {
            picker.drag(x, y);
            return true;
        }
        if (drag == null) {
            return false;
        }
        for (Slider s : sliders) {
            if (s.spec == drag) {
                slide(s, x);
            }
        }
        return true;
    }

    boolean release() {
        boolean was = picker.release() || drag != null;
        drag = null;
        if (was) {
            save();
        }
        return was;
    }

    boolean scroll(double x, double y, double delta) {
        if (picker.open()) {
            return true;
        }
        int[] f = variantField;
        if (f != null && x >= f[0] && x < f[0] + f[2] && y >= f[1] && y < f[1] + f[3] && (area == null || inside(x, y) && !scrolling())) {
            int n = shown.variants().size();
            setVariant(shown.variants().get(((f[4] + (delta > 0 ? -1 : 1)) % n + n) % n));
            return true;
        }
        if (area == null || variantOpen || x < box[0] || x >= box[0] + box[2] || y < box[1] || y >= box[1] + box[3]) {
            return false;
        }
        if (inside(x, y) && !scrolling()) {
            for (Slider s : sliders) {
                if (x >= s.x && x < s.x + s.w && y >= s.y && y < s.y + 12) {
                    CosmeticOption option = s.spec.option();
                    change(option.with(shown, options(), s.spec.clamp(option.get(shown, options()) + (float) Math.signum(delta) * option.step)));
                    return true;
                }
            }
        }
        scroll = Math.max(0, Math.min(maxScroll, scroll - (int) Math.signum(delta) * SLIDER_H));
        scrolledAt = System.currentTimeMillis();
        return true;
    }

    /** While the list is being scrolled, a slider that comes under the mouse does not move. */
    private boolean scrolling() {
        return maxScroll > 0 && System.currentTimeMillis() - scrolledAt < 450;
    }

    boolean key(int key, boolean ctrl) {
        if (typing && !picker.open()) {
            if (key == Keys.ENTER) {
                typing = false;
                save();
            } else if (skin.key(key, ctrl, playerName(host.clipboard()))) {
                typedAt = System.currentTimeMillis();
            }
            return true;
        }
        if (!picker.open()) {
            return false;
        }
        picker.key(key, ctrl);
        return true;
    }

    /** Only what can be in a player name. */
    private static String playerName(String s) {
        return s == null ? "" : s.replaceAll("[^A-Za-z0-9_]", "");
    }

    boolean type(char ch) {
        if (typing && !picker.open()) {
            skin.append(playerName(String.valueOf(ch)));
            typedAt = System.currentTimeMillis();
            return true;
        }
        if (!picker.open()) {
            return false;
        }
        picker.type(ch);
        return true;
    }
}
