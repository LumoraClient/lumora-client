package dev.lumora.core.cosmetics.ui;

import dev.lumora.api.input.Keys;
import dev.lumora.api.render.HudGraphics;
import dev.lumora.api.screen.AddonView;
import dev.lumora.core.cosmetics.CosmeticCategory;
import dev.lumora.core.cosmetics.CosmeticDefinition;
import dev.lumora.core.cosmetics.CosmeticNames;
import dev.lumora.core.cosmetics.CosmeticSlot;
import dev.lumora.core.cosmetics.Cosmetics;
import dev.lumora.core.cosmetics.CosmeticsState;
import dev.lumora.core.cosmetics.NameFx;
import dev.lumora.core.cosmetics.Rarity;
import dev.lumora.core.cosmetics.Season;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * The cosmetics menu: categories, the seasons of the year, the places on the player (with a dot where something is worn; right
 * click takes it off), search, rarity filter, favourites, the list of cosmetics as cards and on the right the player with what
 * is worn. A card shows the picture and the name; the switch on it puts the cosmetic on or takes it off at once. A click on the
 * card opens it in a window of its own: large on the player, alone or with everything else that is worn, with its settings
 * ({@link OptionsPanel}).
 */
public final class CosmeticsView implements AddonView {
    private static final String K = "lumora.cosmetics.";
    /** A card is at least this wide and a little less high. */
    private static final int CARD_W = 84;
    /** Height of the line with the name and the switch. */
    private static final int NAME_H = 16;
    private static final int GAP = 6;
    /** Height of a heading between the cards. */
    private static final int HEAD_H = 16;
    /** Below this height the settings stand beside the large preview instead of under it. */
    private static final int LOW = 270;

    private final Cosmetics cosmetics;
    private final UiHost host;
    private final Ui.Regions regions = new Ui.Regions();
    private final PreviewPanel preview = new PreviewPanel();
    private final Ui.TextBox search = new Ui.TextBox(32);
    final OptionsPanel options;
    /** The cosmetic that is open in its own window, {@code null} for none. */
    private CosmeticDefinition open;
    /** It is shown together with everything that is worn. */
    private boolean together = true;
    private int mouseX;
    private int mouseY;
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
    private int scroll;
    private int maxScroll;
    private int cardH;
    /** The whole name of the card below the mouse if it does not fit on it. */
    private String wholeName;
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
        wholeName = null;
        options.begin(open);
        mouseX = mx;
        mouseY = my;
        boolean detail = open != null;
        if (detail) {
            mx = -1000; // nothing below the window lights up
        }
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
        sidebar(g, x0 + 6, top, sb, bodyH, mx, my);
        // center: search + rarity + grid
        int rw = Math.min(90, cw / 3);
        search.draw(g, cx, top, cw - rw - 4, 16, tr("search"), !detail);
        String rLabel = rarity == null ? tr("rarity.all") : host.tr(K + "rarity." + rarity.id());
        Ui.button(g, regions, cx + cw - rw, top, rw, 16, rLabel, false, true, mx, my, this::cycleRarity);
        grid(g, cx, top + 22, cw, bodyH - 22, mx, my);

        // right: the player with what is worn, and what can be done here
        int px = x0 + pw - pv - 6;
        List<String> hint = Ui.wrap(g, tr("select_hint"), pv - 12, bodyH < 240 ? 3 : 6);
        int infoH = hint.size() * (g.lineHeight() + 1) + 11;
        int previewH = bodyH - infoH - 4;
        if (detail) {
            g.card(px, top, pv, previewH, 6, 0xFF0E1219, Ui.BORDER); // the player is drawn once per frame: in the window
        } else {
            player(g, px, top, pv, previewH, true, mx, my);
        }
        g.card(px, top + bodyH - infoH, pv, infoH, 6, Ui.CARD, Ui.BORDER);
        int ty = top + bodyH - infoH + 6;
        for (String line : hint) {
            g.text(line, px + 6, ty, Ui.MUTED, false);
            ty += g.lineHeight() + 1;
        }
        if (detail) {
            regions.clear(); // only the window takes clicks
            detail(g, x0, y0, pw, ph, mouseX, mouseY);
            options.popups(g, regions, height, mouseX, mouseY);
            return;
        }
        if (wholeName != null) {
            int hw = Math.min(width, g.textWidth(wholeName) + 10);
            int hx = Math.max(0, Math.min(mx + 8, width - hw));
            int hy = Math.max(0, my - 18);
            g.card(hx, hy, hw, 16, 4, Ui.FIELD, Ui.BORDER);
            g.text(wholeName, hx + 5, hy + 4, Ui.TEXT, false);
        }
    }

    /** The player with the cosmetics of the preview and its name above. */
    private void player(HudGraphics g, int x, int y, int w, int h, boolean hint, int mx, int my) {
        // the name stands above the player, not on its head (and not behind the model, as 1.8.9 would draw it)
        CosmeticNames.Look look = host.previewName();
        NameFx.Style effect = host.previewEffect();
        // an animated name gets room for what flies around it
        int above = effect == null ? 0 : 6;
        int headroom = look == null && effect == null ? 0 : 4 + 2 * above + (look == null || look.title() == null ? 1 : 2) * (g.lineHeight() + 1);
        preview.draw(g, host, x, y, w, h, headroom, tallHat() ? 0.56f : 0.85f, hint, mx, my);
        previewName(g, look, effect, x, y, w, above);
    }

    /** The window of one cosmetic within the menu: a way back, its name, the large preview and the settings. */
    private void detail(HudGraphics g, int x0, int y0, int pw, int ph, int mx, int my) {
        CosmeticDefinition d = open;
        g.roundedRect(x0, y0, pw, ph, 8, 0xB0080B10);
        regions.add(0, 0, 1 << 14, 1 << 14, this::back);
        boolean low = ph < LOW;
        boolean settings = d.customizable();
        int w = low ? pw - 8 : Math.min(pw - 8, Math.max(470, pw / 2));
        int h = low ? ph - 8 : Math.min(ph - 8, Math.max(420, ph * 3 / 4));
        int x = x0 + (pw - w) / 2;
        int y = y0 + (ph - h) / 2;
        g.card(x, y, w, h, 8, Ui.PANEL | 0xFF000000, Ui.BORDER);
        regions.add(x, y, w, h, () -> {
        });
        // while a list or the picker is open nothing below it lights up
        int hx = options.popup() ? -1000 : mx;

        Ui.button(g, regions, x + 6, y + 6, 18, 16, "←", false, true, hx, my, this::back);
        g.push();
        g.translate(x + 31, y + 8);
        g.scale(1.5f, 1.5f);
        String title = Ui.fit(g, name(host, d), (w - 62) * 2 / 3);
        g.text(title, 0, 0, Ui.TEXT, false);
        g.pop();
        // what it is stands beside the name if there is room
        int dx = x + 31 + g.textWidth(title) * 3 / 2 + 12;
        int dw = x + w - 28 - dx;
        List<String> about = dw < 90 ? List.of() : Ui.wrap(g, description(host, d), dw, 2);
        for (int i = 0; i < about.size(); i++) {
            g.text(about.get(i), dx, y + (about.size() == 1 ? 10 : 5) + i * (g.lineHeight() + 1), Ui.MUTED, false);
        }
        Ui.star(g, x + w - 17, y + 10, cosmetics.state().isFavorite(d.id()));
        regions.add(x + w - 22, y + 5, 17, 17, () -> cosmetics.state().toggleFavorite(d.id()));

        int top = y + 27;
        int bodyH = h - 33;
        int bodyW = w - 12;
        int ow = low ? Math.max(150, bodyW * 11 / 20) : bodyW;
        int oh = low ? bodyH : Math.min(OptionsPanel.height(d, ow), Math.max(126, bodyH / 2));
        int vw = low && settings ? bodyW - ow - 5 : bodyW;
        int vh = low || !settings ? bodyH : bodyH - oh - 5;
        large(g, d, x + 6, top, vw, vh, hx, my);
        if (settings) {
            options.draw(g, regions, x + 6 + bodyW - ow, top + bodyH - oh, ow, oh, new int[] {x, y, w, h}, mx, my);
        }
    }

    /** The large preview with what the cosmetic is at the top and the buttons at the bottom. */
    private void large(HudGraphics g, CosmeticDefinition d, int x, int y, int w, int h, int mx, int my) {
        player(g, x, y, w, h, false, mx, my);
        regions.add(x, y, w, h, () -> preview.press(mouseX, mouseY, 0));
        badge(g, x + 5, y + 5, w / 2 - 8, host.tr(K + "rarity." + d.rarity().id()), d.rarity().color);
        badge(g, x + 5, y + 20, w / 2 - 8, place(d), Ui.MUTED);
        if (d.season() != null) {
            String season = Ui.fit(g, tr("season." + d.season().id()), w / 2 - 16);
            badge(g, x + w - 13 - g.textWidth(season), y + 5, w / 2 - 8, season, Ui.STAR);
        }
        boolean worn = cosmetics.state().isEquipped(d.id());
        String wear = tr(!d.unlocked() ? "locked" : worn ? "unequip" : "equip");
        // beside each other, in a narrow preview one above the other
        int mineW = g.textWidth(tr("mine")) + 12 + Ui.SWITCH_W + 6;
        int wearW = Math.max(60, g.textWidth(wear) + 16);
        boolean stacked = mineW + wearW + 14 > w;
        int by = y + h - 21;
        int wx = stacked ? x + 5 : x + w - wearW - 5;
        Ui.button(g, regions, wx, by, stacked ? w - 10 : wearW, 16, wear, !worn, d.unlocked(), mx, my, () -> wear(d, !worn));
        int ty = stacked ? by - 19 : by;
        int tw = stacked ? w - 10 : mineW;
        boolean hot = Ui.hover(mx, my, x + 5, ty, tw, 16);
        g.card(x + 5, ty, tw, 16, 4, hot ? Ui.ROW_HOVER : Ui.ROW, Ui.BORDER);
        g.text(Ui.fit(g, tr("mine"), tw - Ui.SWITCH_W - 14), x + 11, ty + 4, Ui.TEXT, false);
        Ui.toggle(g, x + 5 + tw - Ui.SWITCH_W - 4, ty + 3, together, true, hot);
        regions.add(x + 5, ty, tw, 16, () -> {
            together = !together;
            dress();
        });
    }

    private static void badge(HudGraphics g, int x, int y, int max, String text, int color) {
        String s = Ui.fit(g, text, max - 8);
        g.card(x, y, g.textWidth(s) + 8, 13, 3, Ui.FIELD, color);
        g.text(s, x + 4, y + 3, color, false);
    }

    void open(CosmeticDefinition d) {
        open = d;
        dress();
        preview.reset(d.previewYaw());
    }

    private void back() {
        options.closePopup();
        options.save();
        open = null;
        dress();
        preview.reset(20);
    }

    /** Puts on the player in the preview what belongs there: what is worn and what is open. */
    private void dress() {
        cosmetics.setPreview(open == null || together ? cosmetics.state().equipped() : Set.of());
        if (open != null && !cosmetics.previewSet().contains(open.id())) {
            cosmetics.togglePreview(open); // instead of what is worn in its place
        }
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
            CosmeticDefinition off = worn;
            regions.add(x, y, w, h, show, () -> wear(off, false));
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
        int cols = Math.max(1, (w + GAP) / (CARD_W + GAP));
        int cardW = (w - (cols - 1) * GAP) / cols;
        cardH = Math.min(cardW * 9 / 10, 110);
        if (host.pictures() != null) {
            host.pictures().begin();
        }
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
                end += cardH + GAP;
            }
            cardX[i] = x + col * (cardW + GAP);
            cardY[i] = end - cardH - GAP;
            col = (col + 1) % cols;
        }
        maxScroll = Math.max(0, end - GAP - h);
        scroll = Math.max(0, Math.min(scroll, maxScroll));
        if (list.isEmpty()) {
            g.centeredText(tr("empty"), x + w / 2, y + 30, Ui.MUTED, false);
            return;
        }
        g.enableScissor(x, y, x + w, y + h);
        for (int i = 0; i < list.size(); i++) {
            int cx = cardX[i];
            int cy = y + cardY[i] - scroll;
            if (cy + cardH < y || cy > y + h) {
                continue;
            }
            card(g, list.get(i), cx, cy, cardW, mx, my, my >= y && my < y + h);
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

    private void card(HudGraphics g, CosmeticDefinition d, int x, int y, int w, int mx, int my, boolean inside) {
        boolean hot = inside && Ui.hover(mx, my, x, y, w, cardH);
        g.card(x, y, w, cardH, 5, hot ? Ui.ROW_HOVER : Ui.CARD, hot ? d.rarity().color : cosmetics.state().isEquipped(d.id()) ? Ui.ACCENT_DIM : Ui.BORDER);
        CosmeticsState.Options look = cosmetics.state().options(d.id());
        NameFx.Style effect = NameFx.Style.of(d, look);
        int middle = y + (cardH - NAME_H - g.lineHeight()) / 2 + 2;
        if (effect != null) {
            String name = Ui.fit(g, tr("preview.name"), w - 12);
            NameFx.draw(g, name, effect, x + (w - g.textWidth(name)) / 2, middle);
        } else if (host.pictures() == null || !host.pictures().draw(g, d, look, x + 3, y + 4, w - 6, cardH - NAME_H - 5)) {
            g.centeredText(Ui.fit(g, place(d), w - 10), x + w / 2, middle, Ui.DIM, false);
        }
        String whole = name(host, d);
        String shown = Ui.fit(g, whole, w - Ui.SWITCH_W - 13);
        if (hot && !shown.equals(whole)) {
            wholeName = whole;
        }
        g.text(shown, x + 5, y + cardH - 12, hot ? Ui.TEXT : Ui.MUTED, false);
        int sx = x + w - Ui.SWITCH_W - 4;
        int sy = y + cardH - Ui.SWITCH_H - 4;
        boolean worn = cosmetics.state().isEquipped(d.id());
        Ui.toggle(g, sx, sy, worn, d.unlocked(), hot && Ui.hover(mx, my, sx - 2, sy - 3, Ui.SWITCH_W + 6, Ui.SWITCH_H + 7));
        Runnable favorite = () -> cosmetics.state().toggleFavorite(d.id());
        boolean starred = cosmetics.state().isFavorite(d.id());
        if (starred || hot) {
            Ui.star(g, x + w - 12, y + 5, starred);
        }
        region(x, y, w, cardH, () -> open(d), favorite);
        region(x + w - 16, y + 1, 15, 14, favorite, favorite);
        region(sx - 2, sy - 3, Ui.SWITCH_W + 6, Ui.SWITCH_H + 7, () -> wear(d, !worn), favorite);
    }

    /** Only the part within the list takes clicks, not what is scrolled out below the search field. */
    private void region(int x, int y, int w, int h, Runnable left, Runnable right) {
        int top = Math.max(y, gridY);
        int bottom = Math.min(y + h, gridY + gridH);
        if (bottom > top) {
            regions.add(x, top, w, bottom - top, left, right);
        }
    }

    /** Puts it on or takes it off. */
    private void wear(CosmeticDefinition d, boolean on) {
        if (on) {
            cosmetics.equip(d);
        } else {
            cosmetics.unequip(d.id());
        }
        dress();
        if (on && open == null && cosmetics.state().isEquipped(d.id())) {
            preview.face(d.previewYaw());
        }
    }

    @Override
    public boolean mouseClicked(double x, double y, int button) {
        if (options.press(x, y, button)) {
            return true;
        }
        mouseX = (int) x;
        mouseY = (int) y;
        if (open == null && preview.press(x, y, button)) {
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
        if (preview.scroll(x, y, delta) || open != null) {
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
        if (open != null) {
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
        if (options.type(ch) || open != null) {
            return true;
        }
        int before = search.text.length();
        search.append(String.valueOf(ch));
        if (search.text.length() != before) {
            scroll = 0;
        }
        return true;
    }

    /** Escape closes what is open on top first: the variant list or the colour picker, then the window of the cosmetic. */
    @Override
    public boolean closeRequested() {
        if (options.closePopup()) {
            return false;
        }
        if (open != null) {
            back();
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
