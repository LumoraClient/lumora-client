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
import dev.lumora.core.cosmetics.Season;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * The cosmetics menu: categories, the seasons of the year, the places on the player (with a dot where something is worn; right click takes it off), search, rarity filter, favourites, the list of cosmetics as cards and the live
 * preview on the right. Clicking a card adds it to (or removes it from) the preview, so combinations can be tried
 * without wearing anything; "Equip" wears the selected one, "Apply" wears the whole tried combination. The settings of
 * the selected one ({@link OptionsPanel}) stand beside the cards in a wide window, otherwise "Customize" opens them in
 * place of the cards; the preview stays visible.
 */
public final class CosmeticsView implements AddonView {
    private static final String K = "lumora.cosmetics.";
    private static final int CARD_H = 48;
    private static final int GAP = 6;
    /** Height of a heading between the cards. */
    private static final int HEAD_H = 16;
    /** From this width between sidebar and preview on, cards and settings both fit. */
    private static final int WIDE = 380;

    private final Cosmetics cosmetics;
    private final UiHost host;
    private final Ui.Regions regions = new Ui.Regions();
    private final PreviewPanel preview = new PreviewPanel();
    private final Ui.TextBox search = new Ui.TextBox(32);
    final OptionsPanel options;
    /** The settings are open in place of the cards. */
    boolean customize;
    private CosmeticCategory category;
    private Season season;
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
        this.options = new OptionsPanel(cosmetics, host);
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

    /** 0: everything without a heading, 1 and 2: the animated names that are an effect or a style. */
    private static int group(CosmeticDefinition d) {
        NameFx.Effect e = d.nameStyle() == null ? null : d.nameStyle().effect();
        return e == null ? 0 : e.colorsOnly() ? 1 : 2;
    }

    /** The heading a cosmetic stands under, {@code null} for none: the two kinds of animated names, in a season the category. */
    private String heading(CosmeticDefinition d) {
        int group = group(d);
        return group > 0 ? tr(group == 1 ? "names.effect" : "names.style") : season != null ? tr("category." + d.category().id()) : null;
    }

    /** The seasons that have something. */
    private List<Season> seasons() {
        List<Season> out = new ArrayList<>();
        for (Season s : Season.values()) {
            if (cosmetics.registry().cosmetics().stream().anyMatch(d -> d.season() == s)) {
                out.add(s);
            }
        }
        return out;
    }

    List<CosmeticDefinition> visible() {
        String q = search.get().trim().toLowerCase(Locale.ROOT);
        Set<String> equipped = cosmetics.state().equipped();
        List<CosmeticDefinition> out = new ArrayList<>();
        for (CosmeticDefinition d : cosmetics.registry().cosmetics()) {
            if (category != null && d.category() != category) {
                continue;
            }
            if (season != null && d.season() != season) {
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
                    && !host.tr(K + "category." + d.category().id()).toLowerCase(Locale.ROOT).contains(q)
                    && (d.season() == null || !tr("season." + d.season().id()).toLowerCase(Locale.ROOT).contains(q))) {
                continue;
            }
            out.add(d);
        }
        // keeps the order within a group
        out.sort(java.util.Comparator.comparingInt((CosmeticDefinition d) -> season == null ? 0 : d.category().ordinal()).thenComparingInt(CosmeticsView::group));
        return out;
    }

    @Override
    public void render(HudGraphics g, int width, int height, int mx, int my) {
        regions.clear();
        options.begin(selected);
        g.fill(0, 0, width, height, Ui.BACKDROP);
        int m = width < 520 ? 6 : 12;
        int x0 = m;
        int y0 = m;
        int pw = width - 2 * m;
        int ph = height - 2 * m;
        g.card(x0, y0, pw, ph, 8, Ui.PANEL, Ui.BORDER);

        // header: title, settings, close
        g.text(tr("title"), x0 + 10, y0 + 9, Ui.TEXT, false);
        Ui.button(g, regions, x0 + pw - 24, y0 + 5, 18, 16, "✕", false, true, mx, my, () -> host.close(this));
        Ui.button(g, regions, x0 + pw - 46, y0 + 5, 18, 16, "⚙", false, true, mx, my, host::openSettings);

        int top = y0 + 28;
        int bodyH = ph - 34;
        int sb = Math.max(78, Math.min(112, pw / 6));
        int pv = Math.max(118, Math.min(210, pw * 3 / 10));
        int cx = x0 + 6 + sb + 6;
        int cw = pw - sb - pv - 24;
        // the settings: beside the cards, instead of them, or (small window) instead of them and the sidebar
        boolean has = selected != null && selected.customizable();
        boolean beside = has && cw >= WIDE;
        boolean instead = has && customize && !beside;
        if (instead && cw < 170) {
            sideW = 0;
            options.draw(g, regions, x0 + 6, top, sb + 6 + cw, bodyH, () -> customize = false, mx, my);
        } else {
            sidebar(g, x0 + 6, top, sb, bodyH, mx, my);
            if (instead) {
                options.draw(g, regions, cx, top, cw, bodyH, () -> customize = false, mx, my);
            }
        }
        if (instead) {
            gridW = 0;
        } else {
            // center: search + rarity + grid
            int ow = beside ? Math.min(190, cw * 2 / 5) : 0;
            int gw = beside ? cw - ow - 8 : cw;
            int rw = Math.min(90, gw / 3);
            search.draw(g, cx, top, gw - rw - 4, 16, tr("search"), true);
            String rLabel = rarity == null ? tr("rarity.all") : host.tr(K + "rarity." + rarity.id());
            Ui.button(g, regions, cx + gw - rw, top, rw, 16, rLabel, false, true, mx, my, this::cycleRarity);
            grid(g, cx, top + 22, gw, bodyH - 22, mx, my);
            if (beside) {
                options.draw(g, regions, cx + gw + 8, top, ow, bodyH, null, mx, my);
            }
        }

        // right: preview + info
        int px = x0 + pw - pv - 6;
        // with the settings open, their panel has the name and the preview needs the room
        boolean stacked = stacked(g, pv);
        int infoH = instead ? (stacked ? 66 : 46) : Math.min(118, bodyH / 2);
        boolean variant = has && !beside && !instead && selected.variants().size() > 1 && bodyH >= 220;
        int optH = !has || beside || instead ? 0 : variant ? 40 : 22;
        int previewH = bodyH - infoH - 4 - (optH > 0 ? optH + 4 : 0);
        // the name stands above the player, not on its head (and not behind the model, as 1.8.9 would draw it)
        CosmeticNames.Look look = host.previewName();
        NameFx.Style effect = host.previewEffect();
        // an animated name gets room for what flies around it
        int above = effect == null ? 0 : 6;
        int headroom = look == null && effect == null ? 0 : 4 + 2 * above + (look == null || look.title() == null ? 1 : 2) * (g.lineHeight() + 1);
        preview.draw(g, host, px, top, pv, previewH, headroom, tallHat() ? 0.56f : 0.85f, mx, my);
        previewName(g, look, effect, px, top, pv, above);
        if (optH > 0) {
            int oy = top + previewH + 4;
            g.card(px, oy, pv, optH, 6, Ui.CARD, Ui.BORDER);
            if (variant) {
                options.variantField(g, regions, px + 4, oy + 4, pv - 8, mx, my);
            }
            Ui.button(g, regions, px + 4, oy + optH - 18, pv - 8, 14, tr("option.customize"), false, true, mx, my, () -> customize = true);
        }
        info(g, px, top + bodyH - infoH, pv, infoH, mx, my);
        options.popups(g, regions, height, mx, my);
    }

    /** Whether the preview needs room above the head. */
    private boolean tallHat() {
        for (Cosmetics.WornDefinition w : cosmetics.previewWorn()) {
            CosmeticSlot s = CosmeticSlot.of(w.definition().slot());
            if (s == CosmeticSlot.HEAD || s == CosmeticSlot.ABOVE_HEAD) {
                return true;
            }
        }
        return false;
    }

    /** Whether "Apply" and "Reset" do not fit beside each other. */
    private boolean stacked(HudGraphics g, int w) {
        return Math.max(g.textWidth(tr("apply")), g.textWidth(tr("reset"))) > (w - 12) / 2 - 8;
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
        List<Season> seasons = seasons();
        int filters = (CosmeticCategory.values().length + 3 + seasons.size()) * line + (seasons.isEmpty() ? 0 : 28);
        maxSideScroll = Math.max(0, filters + 10 + 14 + CosmeticSlot.values().length * line - 2 - h);
        sideScroll = Math.max(0, Math.min(sideScroll, maxSideScroll));
        int at = 0;
        if (sideRow(at, row)) {
            Ui.chip(g, regions, x, y + at - sideScroll, w, row, tr("category.all"),
                    category == null && season == null && slot == null && !favoritesOnly && !equippedOnly, mx, my, () -> {
                show(null, null, null);
                favoritesOnly = false;
                equippedOnly = false;
            });
        }
        at += line;
        for (CosmeticCategory cat : CosmeticCategory.values()) {
            if (sideRow(at, row)) {
                Ui.chip(g, regions, x, y + at - sideScroll, w, row, tr("category." + cat.id()), category == cat, mx, my,
                        () -> show(category == cat ? null : cat, null, null));
            }
            at += line;
        }
        at = seasons.isEmpty() ? at : heading(g, "seasons", x, y, w, at);
        for (Season s : seasons) {
            if (sideRow(at, row)) {
                Ui.chip(g, regions, x, y + at - sideScroll, w, row, tr("season." + s.id()), season == s, mx, my,
                        () -> show(null, season == s ? null : s, null));
            }
            at += line;
        }
        if (!seasons.isEmpty()) {
            at += 4;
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
        at = heading(g, "slots", x, y, w, at + line);
        for (CosmeticSlot s : CosmeticSlot.values()) {
            if (sideRow(at, row)) {
                slotRow(g, s, x, y + at - sideScroll, w, row, mx, my);
            }
            at += line;
        }
        if (maxSideScroll > 0) {
            int barH = Math.max(12, h * h / (h + maxSideScroll));
            int barY = y + (h - barH) * sideScroll / maxSideScroll;
            g.fill(x + w + 1, barY, x + w + 3, barY + barH, Ui.BORDER);
        }
    }

    /** A line and the title of what follows below it; returns where that starts. */
    private int heading(HudGraphics g, String key, int x, int y, int w, int at) {
        if (sideRow(at + 4, 1)) {
            g.fill(x + 4, y + at + 4 - sideScroll, x + w - 4, y + at + 5 - sideScroll, Ui.BORDER);
        }
        if (sideRow(at + 10, 14)) {
            g.text(Ui.fit(g, tr(key), w - 10), x + 7, y + at + 13 - sideScroll, Ui.DIM, false);
        }
        return at + 24;
    }

    /** Lists a category, a season or a place, or everything. */
    private void show(CosmeticCategory c, Season s, CosmeticSlot place) {
        category = c;
        season = s;
        slot = place;
        scroll = 0;
    }

    /** A place: click shows what fits there, right click takes off what is worn there. */
    private void slotRow(HudGraphics g, CosmeticSlot s, int x, int y, int w, int h, int mx, int my) {
        CosmeticDefinition worn = null;
        for (CosmeticDefinition d : cosmetics.equippedDefinitions()) {
            if (d.slot().equals(s.id())) {
                worn = d;
            }
        }
        Runnable show = () -> show(null, null, slot == s ? null : s);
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
        // where every card and every heading stands
        int[] cardX = new int[list.size()];
        int[] cardY = new int[list.size()];
        int[] headY = new int[list.size()]; // above this card, -1 for none
        String[] heads = new String[list.size()];
        int col = 0;
        int end = 0;
        for (int i = 0; i < list.size(); i++) {
            heads[i] = heading(list.get(i));
            headY[i] = -1;
            if (heads[i] != null && (i == 0 || !heads[i].equals(heads[i - 1]))) {
                headY[i] = end;
                end += HEAD_H;
                col = 0;
            }
            if (col == 0) {
                end += CARD_H + GAP;
            }
            cardX[i] = x + col * (cardW + GAP);
            cardY[i] = end - CARD_H - GAP;
            col = (col + 1) % cols;
        }
        maxScroll = Math.max(0, end - GAP - h);
        scroll = Math.max(0, Math.min(scroll, maxScroll));
        if (list.isEmpty()) {
            g.centeredText(tr("empty"), x + w / 2, y + 30, Ui.MUTED, false);
            return;
        }
        Set<String> inPreview = cosmetics.previewSet();
        g.enableScissor(x, y, x + w, y + h);
        for (int i = 0; i < list.size(); i++) {
            int cx = cardX[i];
            int cy = y + cardY[i] - scroll;
            if (cy + CARD_H < y || cy > y + h) {
                continue;
            }
            card(g, list.get(i), cx, cy, cardW, inPreview.contains(list.get(i).id()), mx, my, my >= y && my < y + h);
        }
        for (int i = 0; i < list.size(); i++) {
            int hy = y + headY[i] - scroll;
            if (headY[i] >= 0 && hy + HEAD_H > y && hy < y + h) {
                g.text(heads[i], x + 2, hy + 3, Ui.TEXT, false);
                g.fill(x + g.textWidth(heads[i]) + 8, hy + 7, x + w, hy + 8, Ui.BORDER);
            }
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

    void select(CosmeticDefinition d) {
        selected = d;
        cosmetics.togglePreview(d);
        preview.face(d.previewYaw());
    }

    private void info(HudGraphics g, int x, int y, int w, int h, int mx, int my) {
        g.card(x, y, w, h, 6, Ui.CARD, Ui.BORDER);
        int ty = y + 6;
        // text only above the buttons (one row without a selection, two with one)
        boolean stacked = stacked(g, w);
        int textBottom = y + h - ((selected == null ? 1 : 2) + (stacked ? 1 : 0)) * (16 + 4) - 6;
        int room = Math.max(1, (textBottom - ty) / (g.lineHeight() + 1));
        if (textBottom - ty < g.lineHeight()) {
            // only the buttons
        } else if (selected == null) {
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
        int rx = stacked ? x + 6 : x + 6 + bw / 2 + 2;
        Ui.button(g, regions, rx, by, x + 6 + bw - rx, bh, tr("reset"), false, changed, mx, my,
                () -> cosmetics.setPreview(cosmetics.state().equipped()));
        by -= stacked ? bh + 4 : 0;
        Ui.button(g, regions, x + 6, by, stacked ? bw : bw / 2 - 2, bh, tr("apply"), false, changed, mx, my, () -> cosmetics.setEquipped(tried));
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
        if (options.press(x, y, button)) {
            return true;
        }
        if (!options.popup() && preview.press(x, y, button)) {
            return true;
        }
        return regions.click(x, y, button);
    }

    @Override
    public boolean mouseDragged(double x, double y, int button) {
        return options.drag(x, y) || preview.drag(x, y);
    }

    @Override
    public boolean mouseReleased(double x, double y, int button) {
        return options.release() || preview.release();
    }

    @Override
    public boolean mouseScrolled(double x, double y, double delta) {
        if (options.scroll(x, y, delta)) {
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
            return options.closePopup();
        }
        if (options.key(key, ctrl)) {
            return true;
        }
        if (gridW == 0) {
            return false; // no search field to type into
        }
        if (search.key(key, ctrl, host.clipboard())) {
            scroll = 0;
            return true;
        }
        return false;
    }

    @Override
    public boolean charTyped(char ch) {
        if (options.type(ch) || gridW == 0) {
            return true;
        }
        int before = search.text.length();
        search.append(String.valueOf(ch));
        if (search.text.length() != before) {
            scroll = 0;
        }
        return true;
    }

    /** Escape closes what is open on top first: the variant list or the colour picker, then the settings. */
    @Override
    public boolean closeRequested() {
        if (options.closePopup()) {
            return false;
        }
        if (gridW == 0 && customize) {
            customize = false;
            return false;
        }
        return true;
    }

    @Override
    public void removed() {
        options.save();
        cosmetics.previewEmote(null);
    }
}
