package dev.lumora.core.cosmetics.ui;

import dev.lumora.api.input.Keys;
import dev.lumora.api.render.HudGraphics;
import dev.lumora.api.screen.AddonView;
import dev.lumora.core.cosmetics.CosmeticCategory;
import dev.lumora.core.cosmetics.CosmeticDefinition;
import dev.lumora.core.cosmetics.CosmeticNames;
import dev.lumora.core.cosmetics.CosmeticSlot;
import dev.lumora.core.cosmetics.Cosmetics;
import dev.lumora.core.cosmetics.NameFx;
import dev.lumora.core.cosmetics.Rarity;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * The cosmetics menu: categories, the places on the player (with a dot where something is worn; right click takes it off), search, rarity filter, favourites, the list of cosmetics as cards and the live
 * preview on the right. Clicking a card adds it to (or removes it from) the preview, so combinations can be tried
 * without wearing anything; "Equip" wears the selected one, "Apply" wears the whole tried combination.
 */
public final class CosmeticsView implements AddonView {
    private static final String K = "lumora.cosmetics.";
    private static final int CARD_H = 48;
    private static final int GAP = 6;

    private final Cosmetics cosmetics;
    private final UiHost host;
    private final Ui.Regions regions = new Ui.Regions();
    private final PreviewPanel preview = new PreviewPanel();
    private final Ui.TextBox search = new Ui.TextBox(32);
    private CosmeticCategory category;
    private CosmeticSlot slot;
    private int sideScroll;
    private int maxSideScroll;
    private int sideX;
    private int sideY;
    private int sideW;
    private int sideH;
    private boolean favoritesOnly;
    private boolean equippedOnly;
    private Rarity rarity;
    private CosmeticDefinition selected;
    private int scroll;
    private int maxScroll;
    private int gridX;
    private int gridY;
    private int gridW;
    private int gridH;

    public CosmeticsView(Cosmetics cosmetics, UiHost host) {
        this.cosmetics = cosmetics;
        this.host = host;
        cosmetics.setPreview(cosmetics.state().equipped());
        cosmetics.previewEmote(null);
        preview.reset(20);
    }

    private String tr(String key, Object... args) {
        return host.tr(K + key, args);
    }

    static String name(UiHost host, CosmeticDefinition d) {
        return d.translated() ? host.tr(d.name()) : d.name();
    }

    static String description(UiHost host, CosmeticDefinition d) {
        return d.translated() ? host.tr(d.description()) : d.description();
    }

    /** The name of the place a cosmetic takes, its category for a place of its own. */
    private String place(CosmeticDefinition d) {
        CosmeticSlot s = CosmeticSlot.of(d.slot());
        return s == null ? tr("category." + d.category().id()) : tr("slot." + s.id());
    }

    List<CosmeticDefinition> visible() {
        String q = search.get().trim().toLowerCase(Locale.ROOT);
        Set<String> equipped = cosmetics.state().equipped();
        List<CosmeticDefinition> out = new ArrayList<>();
        for (CosmeticDefinition d : cosmetics.registry().cosmetics()) {
            if (category != null && d.category() != category) {
                continue;
            }
            if (slot != null && !d.slot().equals(slot.id())) {
                continue;
            }
            if (rarity != null && d.rarity() != rarity) {
                continue;
            }
            if (favoritesOnly && !cosmetics.state().isFavorite(d.id())) {
                continue;
            }
            if (equippedOnly && !equipped.contains(d.id())) {
                continue;
            }
            if (!q.isEmpty() && !name(host, d).toLowerCase(Locale.ROOT).contains(q) && !d.id().toLowerCase(Locale.ROOT).contains(q)
                    && !place(d).toLowerCase(Locale.ROOT).contains(q)
                    && !host.tr(K + "category." + d.category().id()).toLowerCase(Locale.ROOT).contains(q)) {
                continue;
            }
            out.add(d);
        }
        return out;
    }

    @Override
    public void render(HudGraphics g, int width, int height, int mx, int my) {
        regions.clear();
        variantField = null;
        g.fill(0, 0, width, height, Ui.BACKDROP);
        int m = width < 520 ? 6 : 12;
        int x0 = m;
        int y0 = m;
        int pw = width - 2 * m;
        int ph = height - 2 * m;
        g.card(x0, y0, pw, ph, 8, Ui.PANEL, Ui.BORDER);

        // header: title, tabs, settings, close
        g.text(tr("title"), x0 + 10, y0 + 9, Ui.TEXT, false);
        int tx = x0 + 16 + g.textWidth(tr("title"));
        int tabW = Math.max(60, g.textWidth(tr("tab.emotes")) + 16);
        Ui.chip(g, regions, tx, y0 + 5, tabW, 16, tr("tab.cosmetics"), true, mx, my, () -> { });
        Ui.chip(g, regions, tx + tabW + 4, y0 + 5, tabW, 16, tr("tab.emotes"), false, mx, my, () -> {
            host.close(this);
            host.show(new EmotesView(cosmetics, host));
        });
        Ui.button(g, regions, x0 + pw - 24, y0 + 5, 18, 16, "✕", false, true, mx, my, () -> host.close(this));
        Ui.button(g, regions, x0 + pw - 46, y0 + 5, 18, 16, "⚙", false, true, mx, my, host::openSettings);

        int top = y0 + 28;
        int bodyH = ph - 34;
        int sb = Math.max(78, Math.min(112, pw / 6));
        int pv = Math.max(118, Math.min(210, pw * 3 / 10));
        sidebar(g, x0 + 6, top, sb, bodyH, mx, my);

        // center: search + rarity + grid
        int cx = x0 + 6 + sb + 6;
        int cw = pw - sb - pv - 24;
        int rw = Math.min(90, cw / 3);
        search.draw(g, cx, top, cw - rw - 4, 16, tr("search"), true);
        String rLabel = rarity == null ? tr("rarity.all") : host.tr(K + "rarity." + rarity.id());
        Ui.button(g, regions, cx + cw - rw, top, rw, 16, rLabel, false, true, mx, my, this::cycleRarity);
        grid(g, cx, top + 22, cw, bodyH - 22, mx, my);

        // right: preview + info
        int px = x0 + pw - pv - 6;
        int infoH = Math.min(118, bodyH / 2);
        int optH = selected == null ? 0 : selected.nameStyle() != null && selected.nameStyle().effect() == null ? (selected.variants().isEmpty() ? 0 : 22)
                : selected.variants().isEmpty() ? 22 : 40;
        int previewH = bodyH - infoH - 4 - (optH > 0 ? optH + 4 : 0);
        // the name stands above the player, not on its head (and not behind the model, as 1.8.9 would draw it)
        CosmeticNames.Look look = host.previewName();
        NameFx.Style effect = host.previewEffect();
        // an animated name gets room for what flies around it
        int above = effect == null ? 0 : 6;
        int headroom = look == null && effect == null ? 0 : 4 + 2 * above + (look == null || look.title() == null ? 1 : 2) * (g.lineHeight() + 1);
        preview.draw(g, host, px, top, pv, previewH, headroom, 0.85f, mx, my);
        previewName(g, look, effect, px, top, pv, above);
        for (int[] s : sliders) {
            s[2] = 0; // drawn below only for cosmetics with a model
        }
        if (optH > 0) {
            options(g, px, top + previewH + 4, pv, optH, mx, my);
        }
        info(g, px, top + bodyH - infoH, pv, infoH, mx, my);
        variantList(g, height, mx, my);
    }

    /** Title and symbol of the tried cosmetics at the top of the preview, as the name tag shows them. */
    private void previewName(HudGraphics g, CosmeticNames.Look l, NameFx.Style effect, int x, int y, int w, int above) {
        if (l == null && effect == null) {
            return;
        }
        int ty = y + 5;
        if (l != null && l.title() != null) {
            g.centeredText(Ui.fit(g, l.title(), w - 12), x + w / 2, ty, 0xFF000000 | l.titleColor().rgb, false);
            ty += g.lineHeight() + 1;
        }
        String name = tr("preview.name");
        int nw = g.textWidth(name);
        ty += above;
        if (effect != null) {
            NameFx.draw(g, name, effect, x + (w - nw) / 2, ty);
        } else {
            g.text(name, x + (w - nw) / 2, ty, Ui.TEXT, false);
        }
        if (l != null && l.symbol() != null) {
            g.text(l.symbol(), x + (w + nw) / 2 + 4, ty, 0xFF000000 | l.symbolColor().rgb, false);
        }
    }

    /** One line of the sidebar; {@code y} counts from the top of the unscrolled list. Lines not fully visible are left out. */
    private boolean sideRow(int y, int h) {
        return y - sideScroll >= 0 && y - sideScroll + h <= sideH;
    }

    private void sidebar(HudGraphics g, int x, int y, int w, int h, int mx, int my) {
        int row = 16;
        int line = row + 2;
        sideX = x;
        sideY = y;
        sideW = w;
        sideH = h;
        int filters = (CosmeticCategory.values().length + 3) * line;
        maxSideScroll = Math.max(0, filters + 10 + 14 + (CosmeticSlot.values().length + 1) * line - h);
        sideScroll = Math.max(0, Math.min(sideScroll, maxSideScroll));
        int at = 0;
        if (sideRow(at, row)) {
            Ui.chip(g, regions, x, y + at - sideScroll, w, row, tr("category.all"),
                    category == null && slot == null && !favoritesOnly && !equippedOnly, mx, my, () -> {
                category = null;
                slot = null;
                favoritesOnly = false;
                equippedOnly = false;
                scroll = 0;
            });
        }
        at += line;
        for (CosmeticCategory cat : CosmeticCategory.values()) {
            if (sideRow(at, row)) {
                Ui.chip(g, regions, x, y + at - sideScroll, w, row, tr("category." + cat.id()), category == cat, mx, my, () -> {
                    category = category == cat ? null : cat;
                    slot = null;
                    scroll = 0;
                });
            }
            at += line;
        }
        if (sideRow(at, row)) {
            Ui.chip(g, regions, x, y + at - sideScroll, w, row, "★ " + tr("filter.favorites"), favoritesOnly, mx, my, () -> {
                favoritesOnly = !favoritesOnly;
                scroll = 0;
            });
        }
        at += line;
        if (sideRow(at, row)) {
            Ui.chip(g, regions, x, y + at - sideScroll, w, row, "✔ " + tr("filter.equipped", cosmetics.state().equipped().size()),
                    equippedOnly, mx, my, () -> {
                equippedOnly = !equippedOnly;
                scroll = 0;
            });
        }
        at += line + 4;
        if (sideRow(at, 1)) {
            g.fill(x + 4, y + at - sideScroll, x + w - 4, y + at - sideScroll + 1, Ui.BORDER);
        }
        at += 6;
        if (sideRow(at, 14)) {
            g.text(Ui.fit(g, tr("slots"), w - 10), x + 7, y + at - sideScroll + 3, Ui.DIM, false);
        }
        at += 14;
        for (CosmeticSlot s : CosmeticSlot.values()) {
            if (sideRow(at, row)) {
                slotRow(g, s, x, y + at - sideScroll, w, row, mx, my);
            }
            at += line;
        }
        if (sideRow(at, row)) {
            Ui.chip(g, regions, x, y + at - sideScroll, w, row, tr("slot.emotes") + " ›", false, mx, my, () -> {
                host.close(this);
                host.show(new EmotesView(cosmetics, host));
            });
        }
        if (maxSideScroll > 0) {
            int barH = Math.max(12, h * h / (h + maxSideScroll));
            int barY = y + (h - barH) * sideScroll / maxSideScroll;
            g.fill(x + w + 1, barY, x + w + 3, barY + barH, Ui.BORDER);
        }
    }

    /** A place: click shows what fits there, right click takes off what is worn there. */
    private void slotRow(HudGraphics g, CosmeticSlot s, int x, int y, int w, int h, int mx, int my) {
        CosmeticDefinition worn = null;
        for (CosmeticDefinition d : cosmetics.equippedDefinitions()) {
            if (d.slot().equals(s.id())) {
                worn = d;
            }
        }
        Runnable show = () -> {
            slot = slot == s ? null : s;
            category = null;
            scroll = 0;
        };
        Ui.chip(g, regions, x, y, w - (worn == null ? 0 : 10), h, tr("slot." + s.id()), slot == s, mx, my, show);
        if (worn != null) {
            g.fill(x + w - 8, y + h / 2 - 2, x + w - 4, y + h / 2 + 2, worn.rarity().color);
            String id = worn.id();
            regions.add(x, y, w, h, show, () -> {
                cosmetics.unequip(id);
                Set<String> next = cosmetics.previewSet();
                next.remove(id);
                cosmetics.setPreview(next);
            });
        }
    }

    private void cycleRarity() {
        Rarity[] all = Rarity.values();
        rarity = rarity == null ? all[0] : rarity.ordinal() + 1 < all.length ? all[rarity.ordinal() + 1] : null;
        scroll = 0;
    }

    private void grid(HudGraphics g, int x, int y, int w, int h, int mx, int my) {
        gridX = x;
        gridY = y;
        gridW = w;
        gridH = h;
        List<CosmeticDefinition> list = visible();
        int cols = Math.max(1, (w + GAP) / (96 + GAP));
        int cardW = (w - (cols - 1) * GAP) / cols;
        int rows = (list.size() + cols - 1) / cols;
        maxScroll = Math.max(0, rows * (CARD_H + GAP) - GAP - h);
        scroll = Math.max(0, Math.min(scroll, maxScroll));
        if (list.isEmpty()) {
            g.centeredText(tr("empty"), x + w / 2, y + 30, Ui.MUTED, false);
            return;
        }
        Set<String> inPreview = cosmetics.previewSet();
        g.enableScissor(x, y, x + w, y + h);
        for (int i = 0; i < list.size(); i++) {
            int col = i % cols;
            int row = i / cols;
            int cx = x + col * (cardW + GAP);
            int cy = y + row * (CARD_H + GAP) - scroll;
            if (cy + CARD_H < y || cy > y + h) {
                continue;
            }
            card(g, list.get(i), cx, cy, cardW, inPreview.contains(list.get(i).id()), mx, my, my >= y && my < y + h);
        }
        g.disableScissor();
        if (maxScroll > 0) {
            int barH = Math.max(12, h * h / (h + maxScroll));
            int barY = y + (h - barH) * scroll / maxScroll;
            g.fill(x + w + 2, barY, x + w + 4, barY + barH, Ui.BORDER);
        }
    }

    private void card(HudGraphics g, CosmeticDefinition d, int x, int y, int w, boolean inPreview, int mx, int my, boolean inside) {
        boolean hot = inside && Ui.hover(mx, my, x, y, w, CARD_H);
        boolean sel = selected == d;
        g.card(x, y, w, CARD_H, 5, hot ? Ui.ROW_HOVER : Ui.CARD, sel ? Ui.ACCENT : inPreview ? Ui.ACCENT_DIM : Ui.BORDER);
        g.fill(x + 1, y + 4, x + 3, y + CARD_H - 4, d.rarity().color);
        g.text(Ui.fit(g, name(host, d), w - 22), x + 8, y + 6, Ui.TEXT, false);
        NameFx.Style effect = NameFx.Style.of(d, cosmetics.state().options(d.id()));
        if (effect != null) {
            // shows what it does instead of where it sits
            NameFx.draw(g, Ui.fit(g, tr("preview.name"), w - 24), effect, x + 10, y + 19);
        } else {
            String kind = place(d);
            if (d.animated()) {
                kind += " · " + tr("animated");
            }
            g.text(Ui.fit(g, kind, w - 12), x + 8, y + 18, Ui.MUTED, false);
        }
        g.text(Ui.fit(g, host.tr(K + "rarity." + d.rarity().id()), w - 30), x + 8, y + 31, d.rarity().color, false);
        boolean fav = cosmetics.state().isFavorite(d.id());
        Ui.star(g, x + w - 12, y + 6, fav);
        if (cosmetics.state().isEquipped(d.id())) {
            Ui.check(g, x + w - 13, y + CARD_H - 12, Ui.GOOD);
        } else if (inPreview) {
            g.fill(x + w - 11, y + CARD_H - 10, x + w - 7, y + CARD_H - 6, Ui.ACCENT);
        }
        if (inside) {
            regions.add(x, y, w, CARD_H, () -> select(d), () -> cosmetics.state().toggleFavorite(d.id()));
            regions.add(x + w - 16, y + 2, 14, 12, () -> cosmetics.state().toggleFavorite(d.id()));
        }
    }

    private void select(CosmeticDefinition d) {
        selected = d;
        variantOpen = false;
        cosmetics.togglePreview(d);
        preview.face(d.previewYaw());
    }

    // --- variant and offset of the selected cosmetic (applied at once, also to what is worn and synced)

    private int dragAxis = -1;
    /** Slider rectangles per axis: x, y, w, h. */
    private final int[][] sliders = new int[3][4];

    private void options(HudGraphics g, int x, int y, int w, int h, int mx, int my) {
        g.card(x, y, w, h, 6, Ui.CARD, Ui.BORDER);
        CosmeticDefinition d = selected;
        dev.lumora.core.cosmetics.CosmeticsState.Options o = cosmetics.state().options(d.id());
        int ry = y + 4;
        boolean effect = d.nameStyle() != null && d.nameStyle().effect() != null;
        String second = tr(effect ? "option.motion" : "option.offset");
        int labelW = Math.max(g.textWidth(tr("option.variant")), g.textWidth(second)) + 8;
        if (!d.variants().isEmpty()) {
            CosmeticDefinition.Variant v = d.variant(o.variant());
            int idx = d.variants().indexOf(v);
            g.text(tr("option.variant"), x + 6, ry + 4, Ui.MUTED, false);
            int bx = x + 6 + labelW;
            int bw = w - 12 - labelW;
            // drop-down field: click opens the list (drawn last, over everything), the wheel steps through it
            boolean many = d.variants().size() > 1;
            boolean hot = many && Ui.hover(mx, my, bx, ry, bw, 14);
            g.card(bx, ry, bw, 14, 3, hot ? Ui.ROW_HOVER : Ui.FIELD, variantOpen ? Ui.ACCENT : hot ? Ui.ACCENT_DIM : Ui.BORDER);
            g.text(Ui.fit(g, variantName(d, v), bw - 18), bx + 5, ry + 3, Ui.TEXT, false);
            if (many) {
                g.text(variantOpen ? "▴" : "▾", bx + bw - 10, ry + 3, Ui.MUTED, false);
                regions.add(bx, ry, bw, 14, () -> variantOpen = !variantOpen);
            }
            variantField = new int[] {bx, ry, bw, 14, idx};
            ry += 18;
        }
        if (d.nameStyle() != null && !effect) {
            return; // nothing to move
        }
        g.text(second, x + 6, ry + 4, Ui.MUTED, false);
        int sx = x + 6 + labelW;
        // an animated name has two values instead of a place: how fast and how strong
        int count = effect ? 2 : 3;
        int sw = (w - 12 - labelW - 4 * (count - 1)) / count;
        float[] vals = {o.x(), o.y(), o.z()};
        String[] axes = {"X", "Y", "Z"};
        for (int a = 0; a < count; a++) {
            int bx = sx + a * (sw + 4);
            sliders[a] = new int[] {bx, ry, sw, 14};
            boolean hot = Ui.hover(mx, my, bx, ry, sw, 14) || dragAxis == a;
            g.card(bx, ry, sw, 14, 3, Ui.FIELD, hot ? Ui.ACCENT : Ui.BORDER);
            float max = dev.lumora.core.cosmetics.CosmeticsState.MAX_OFFSET;
            int kx = bx + 2 + Math.round((vals[a] + max) / (2 * max) * (sw - 6));
            g.fill(kx, ry + 2, kx + 2, ry + 12, vals[a] == 0 ? Ui.DIM : Ui.ACCENT);
            String text = effect ? tr(a == 0 ? "option.speed" : "option.strength") + " " + NameFx.percent(a, vals[a]) + " %"
                    : axes[a] + ": " + (vals[a] == Math.round(vals[a]) ? Integer.toString(Math.round(vals[a])) : Float.toString(vals[a]));
            g.centeredText(Ui.fit(g, text, sw - 4), bx + sw / 2, ry + 3, Ui.TEXT, false);
        }
    }

    private boolean variantOpen;
    /** Variant field: x, y, w, h, index of the current variant; {@code null} while no field is shown. */
    private int[] variantField;

    private String variantName(CosmeticDefinition d, CosmeticDefinition.Variant v) {
        return d.translated() ? host.tr(v.name()) : v.name();
    }

    /** The open variant list below the field (above it when there is no room), on top of the whole menu. */
    private void variantList(HudGraphics g, int height, int mx, int my) {
        CosmeticDefinition d = selected;
        int[] f = variantField;
        if (!variantOpen || d == null || f == null || d.variants().size() < 2) {
            variantOpen = false;
            return;
        }
        int row = 14;
        int n = d.variants().size();
        int lh = n * row + 4;
        int ly = f[1] + f[3] + 2 + lh <= height - 4 ? f[1] + f[3] + 2 : f[1] - 2 - lh;
        // a click anywhere else only closes the list
        regions.add(0, 0, 1 << 14, 1 << 14, () -> variantOpen = false, () -> variantOpen = false);
        g.card(f[0], ly, f[2], lh, 4, Ui.CARD, Ui.ACCENT);
        for (int i = 0; i < n; i++) {
            CosmeticDefinition.Variant v = d.variants().get(i);
            int ry = ly + 2 + i * row;
            boolean hot = Ui.hover(mx, my, f[0] + 2, ry, f[2] - 4, row);
            if (hot || i == f[4]) {
                g.fill(f[0] + 2, ry, f[0] + f[2] - 2, ry + row, hot ? Ui.ROW_HOVER : Ui.ROW);
            }
            g.text(Ui.fit(g, variantName(d, v), f[2] - 18), f[0] + 6, ry + 3, i == f[4] ? Ui.ACCENT : Ui.TEXT, false);
            if (i == f[4]) {
                Ui.check(g, f[0] + f[2] - 12, ry + 3, Ui.ACCENT);
            }
            regions.add(f[0] + 2, ry, f[2] - 4, row, () -> {
                setVariant(d, v);
                variantOpen = false;
            });
        }
    }

    /** Mouse wheel over the variant field steps to the previous or next variant. */
    private boolean variantScroll(double x, double y, double delta) {
        int[] f = variantField;
        CosmeticDefinition d = selected;
        if (f == null || d == null || d.variants().size() < 2 || x < f[0] || x >= f[0] + f[2] || y < f[1] || y >= f[1] + f[3]) {
            return false;
        }
        int n = d.variants().size();
        setVariant(d, d.variants().get(((f[4] + (delta > 0 ? -1 : 1)) % n + n) % n));
        return true;
    }

    private void setVariant(CosmeticDefinition d, CosmeticDefinition.Variant v) {
        dev.lumora.core.cosmetics.CosmeticsState.Options o = cosmetics.state().options(d.id());
        cosmetics.state().setOptions(d.id(), o.withVariant(v.id().equals(d.variants().get(0).id()) ? null : v.id()));
    }

    /** Left click on a slider sets and drags the value, right click resets it to 0. */
    private boolean sliderPress(double x, double y, int button) {
        if (selected == null) {
            return false;
        }
        for (int a = 0; a < 3; a++) {
            int[] s = sliders[a];
            if (s[2] > 0 && x >= s[0] && x < s[0] + s[2] && y >= s[1] && y < s[1] + s[3]) {
                if (button == 1) {
                    setAxis(a, 0);
                } else if (button == 0) {
                    dragAxis = a;
                    sliderSet(a, x);
                }
                return true;
            }
        }
        return false;
    }

    private void sliderSet(int axis, double x) {
        int[] s = sliders[axis];
        float max = dev.lumora.core.cosmetics.CosmeticsState.MAX_OFFSET;
        double t = Math.max(0, Math.min(1, (x - s[0] - 2) / Math.max(1, s[2] - 6)));
        setAxis(axis, (float) (t * 2 * max - max));
    }

    private void setAxis(int axis, float value) {
        if (selected == null) {
            return;
        }
        dev.lumora.core.cosmetics.CosmeticsState.Options o = cosmetics.state().options(selected.id());
        float[] v = {o.x(), o.y(), o.z()};
        v[axis] = value;
        if (dragAxis >= 0) {
            cosmetics.state().setOptionsQuiet(selected.id(), o.withOffset(v[0], v[1], v[2]));
        } else {
            cosmetics.state().setOptions(selected.id(), o.withOffset(v[0], v[1], v[2]));
        }
    }

    private void info(HudGraphics g, int x, int y, int w, int h, int mx, int my) {
        g.card(x, y, w, h, 6, Ui.CARD, Ui.BORDER);
        int ty = y + 6;
        // text only above the buttons (one row without a selection, two with one)
        int textBottom = y + h - (selected == null ? 1 : 2) * (16 + 4) - 6;
        int room = Math.max(1, (textBottom - ty) / (g.lineHeight() + 1));
        if (selected == null) {
            for (String line : Ui.wrap(g, tr("select_hint"), w - 12, Math.min(3, room))) {
                g.text(line, x + 6, ty, Ui.MUTED, false);
                ty += g.lineHeight() + 1;
            }
        } else {
            g.text(Ui.fit(g, name(host, selected), w - 12), x + 6, ty, selected.rarity().color, false);
            ty += g.lineHeight() + 2;
            for (String line : Ui.wrap(g, description(host, selected), w - 12, Math.max(0, Math.min(3, room - 1)))) {
                g.text(line, x + 6, ty, Ui.MUTED, false);
                ty += g.lineHeight() + 1;
            }
        }
        int bh = 16;
        int by = y + h - bh - 6;
        int bw = w - 12;
        Set<String> equipped = cosmetics.state().equipped();
        Set<String> tried = cosmetics.previewSet();
        boolean changed = !equipped.equals(tried);
        Ui.button(g, regions, x + 6, by, bw / 2 - 2, bh, tr("apply"), false, changed, mx, my, () -> cosmetics.setEquipped(tried));
        Ui.button(g, regions, x + 6 + bw / 2 + 2, by, bw - bw / 2 - 2, bh, tr("reset"), false, changed, mx, my,
                () -> cosmetics.setPreview(cosmetics.state().equipped()));
        by -= bh + 4;
        if (selected != null) {
            CosmeticDefinition d = selected;
            boolean worn = cosmetics.state().isEquipped(d.id());
            if (!d.unlocked()) {
                Ui.button(g, regions, x + 6, by, bw, bh, tr("locked"), false, false, mx, my, null);
            } else if (worn) {
                Ui.button(g, regions, x + 6, by, bw, bh, tr("unequip"), false, true, mx, my, () -> {
                    cosmetics.unequip(d.id());
                    Set<String> next = cosmetics.previewSet();
                    next.remove(d.id());
                    cosmetics.setPreview(next);
                });
            } else {
                Ui.button(g, regions, x + 6, by, bw, bh, tr("equip"), true, true, mx, my, () -> {
                    cosmetics.equip(d);
                    if (!cosmetics.previewSet().contains(d.id())) {
                        cosmetics.togglePreview(d);
                    }
                });
            }
        }
    }

    @Override
    public boolean mouseClicked(double x, double y, int button) {
        if (variantOpen) {
            return regions.click(x, y, button);
        }
        if (preview.press(x, y, button)) {
            return true;
        }
        if (sliderPress(x, y, button)) {
            return true;
        }
        return regions.click(x, y, button);
    }

    @Override
    public boolean mouseDragged(double x, double y, int button) {
        if (dragAxis >= 0) {
            sliderSet(dragAxis, x);
            return true;
        }
        return preview.drag(x, y);
    }

    @Override
    public boolean mouseReleased(double x, double y, int button) {
        if (dragAxis >= 0) {
            dragAxis = -1;
            cosmetics.state().flush();
            return true;
        }
        return preview.release();
    }

    @Override
    public boolean mouseScrolled(double x, double y, double delta) {
        if (variantScroll(x, y, delta)) {
            return true;
        }
        if (preview.scroll(x, y, delta)) {
            return true;
        }
        if (x >= sideX && x < sideX + sideW + 4 && y >= sideY && y < sideY + sideH) {
            sideScroll = Math.max(0, Math.min(maxSideScroll, sideScroll - (int) Math.signum(delta) * 36));
            return true;
        }
        if (x >= gridX && x < gridX + gridW && y >= gridY && y < gridY + gridH) {
            scroll = Math.max(0, Math.min(maxScroll, scroll - (int) (delta * 24)));
            return true;
        }
        return false;
    }

    @Override
    public boolean keyPressed(int key, boolean ctrl, boolean shift) {
        if (key == Keys.ESCAPE) {
            if (variantOpen) {
                variantOpen = false;
                return true;
            }
            return false;
        }
        if (search.key(key, ctrl, host.clipboard())) {
            scroll = 0;
            return true;
        }
        return false;
    }

    @Override
    public boolean charTyped(char ch) {
        int before = search.text.length();
        search.append(String.valueOf(ch));
        if (search.text.length() != before) {
            scroll = 0;
        }
        return true;
    }

    @Override
    public void removed() {
        cosmetics.previewEmote(null);
    }
}
