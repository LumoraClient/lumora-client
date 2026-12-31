package dev.lumora.core.cosmetics.ui;

import dev.lumora.api.input.Keys;
import dev.lumora.api.render.HudGraphics;
import dev.lumora.api.screen.AddonView;
import dev.lumora.core.cosmetics.BeatClock;
import dev.lumora.core.cosmetics.Cosmetics;
import dev.lumora.core.cosmetics.CosmeticsState;
import dev.lumora.core.cosmetics.EmoteDefinition;
import dev.lumora.core.cosmetics.EmoteDuration;
import dev.lumora.core.cosmetics.EmoteType;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * The emote menu: favourites and the three types on the left with the key to join others, search and duration above, all
 * emotes as cards sorted by type and duration, a looping preview of the selected emote on
 * the own player (local only), play and stop, and the slots of the emote wheel (choose an emote, then click a slot:
 * the two emotes swap places).
 */
public final class EmotesView implements AddonView {
    private static final String K = "lumora.cosmetics.";
    private static final int CARD_H = 36;
    private static final int GAP = 6;
    /** Title of a type and duration above its cards. */
    private static final int HEADER_H = 12;
    /** Pause before the preview emote starts again (seconds). */
    private static final long REPEAT_PAUSE_MS = 700;

    private final Cosmetics cosmetics;
    private final UiHost host;
    private final Ui.Regions regions = new Ui.Regions();
    private final PreviewPanel preview = new PreviewPanel();
    private final Ui.TextBox search = new Ui.TextBox(32);
    private EmoteType type;
    private EmoteDuration duration;
    private boolean favoritesOnly;
    /** The next key pressed becomes the key to join others. */
    private boolean choosingKey;
    /** That key also arrives as a letter, which does not belong into the search. */
    private boolean typed;
    private String keyNote = "";
    private long noteUntil;
    private EmoteDefinition selected;
    private long previewEnded = -1;
    private int stripPage;
    private int scroll;
    private int maxScroll;
    private int gridX;
    private int gridY;
    private int gridW;
    private int gridH;

    public EmotesView(Cosmetics cosmetics, UiHost host) {
        this.cosmetics = cosmetics;
        this.host = host;
        cosmetics.setPreview(cosmetics.state().equipped());
        cosmetics.previewEmote(null);
        preview.reset(25);
    }

    private String tr(String key, Object... args) {
        return host.tr(K + key, args);
    }

    static String name(UiHost host, EmoteDefinition e) {
        return e.translated() ? host.tr(e.name()) : e.name();
    }

    static String description(UiHost host, EmoteDefinition e) {
        return e.translated() ? host.tr(e.description()) : e.description();
    }

    /** What kind of emote it is and how long it lasts: "Synced · One-Take". */
    static String type(UiHost host, EmoteDefinition e) {
        return host.tr(K + "emote_type." + e.type().id()) + " · " + host.tr(K + "emote_duration." + e.duration().id());
    }

    /** By type, then duration, then name. */
    static Comparator<EmoteDefinition> order(UiHost host) {
        return Comparator.comparing(EmoteDefinition::type).thenComparing(EmoteDefinition::duration)
                .thenComparing(e -> name(host, e).toLowerCase(Locale.ROOT));
    }

    List<EmoteDefinition> visible() {
        String q = search.get().trim().toLowerCase(Locale.ROOT);
        List<EmoteDefinition> out = new ArrayList<>();
        for (EmoteDefinition e : cosmetics.registry().emotes()) {
            if (type != null && e.type() != type || duration != null && e.duration() != duration) {
                continue;
            }
            if (favoritesOnly && !cosmetics.state().isEmoteFavorite(e.id())) {
                continue;
            }
            if (!q.isEmpty() && !name(host, e).toLowerCase(Locale.ROOT).contains(q) && !e.id().contains(q)) {
                continue;
            }
            out.add(e);
        }
        out.sort(order(host));
        return out;
    }

    @Override
    public void render(HudGraphics g, int width, int height, int mx, int my) {
        regions.clear();
        typed = false;
        loopPreview();
        g.fill(0, 0, width, height, Ui.BACKDROP);
        int m = width < 520 ? 6 : 12;
        int x0 = m;
        int y0 = m;
        int pw = width - 2 * m;
        int ph = height - 2 * m;
        g.card(x0, y0, pw, ph, 8, Ui.PANEL, Ui.BORDER);

        g.text(tr("title_emotes"), x0 + 10, y0 + 9, Ui.TEXT, false);
        Ui.button(g, regions, x0 + pw - 24, y0 + 5, 18, 16, "✕", false, true, mx, my, () -> host.close(this));
        Ui.button(g, regions, x0 + pw - 46, y0 + 5, 18, 16, "⚙", false, true, mx, my, host::openSettings);

        int top = y0 + 28;
        int wheelH = 40;
        int bodyH = ph - 34 - wheelH - 4;
        int sb = Math.max(78, Math.min(112, pw / 6));
        int pv = Math.max(118, Math.min(210, pw * 3 / 10));
        sidebar(g, x0 + 6, top, sb, bodyH, mx, my);

        int cx = x0 + 6 + sb + 6;
        int cw = pw - sb - pv - 24;
        search.draw(g, cx, top, cw, 16, tr("search_emotes"), true);
        int kw = (cw - 4) / 2;
        for (EmoteDuration d : EmoteDuration.values()) {
            Ui.chip(g, regions, cx + d.ordinal() * (kw + 4), top + 19, kw, 14, tr("emote_duration." + d.id()), duration == d, mx, my, () -> {
                duration = duration == d ? null : d;
                scroll = 0;
            });
        }
        grid(g, cx, top + 37, cw, bodyH - 37, mx, my);

        int px = x0 + pw - pv - 6;
        boolean dances = selected != null && selected.beats() > 0;
        // one more button for emotes that follow a beat
        int infoH = dances ? Math.min(136, bodyH * 3 / 5) : Math.min(selected == null ? 96 : 116, bodyH / 2);
        preview.draw(g, host, px, top, pv, bodyH - infoH - 4, mx, my);
        info(g, px, top + bodyH - infoH, pv, infoH, mx, my);

        wheelSlots(g, x0 + 6, top + bodyH + 4, pw - 12, wheelH, mx, my);
    }

    /** Plays the selected emote again in the preview after it ended (looping preview). */
    private void loopPreview() {
        if (selected == null) {
            return;
        }
        if (cosmetics.previewEmote() == null || !previewRunning()) {
            long now = System.currentTimeMillis();
            if (previewEnded < 0) {
                previewEnded = now;
            } else if (now - previewEnded > REPEAT_PAUSE_MS) {
                cosmetics.previewEmote(selected);
                previewEnded = -1;
            }
        }
    }

    private boolean previewRunning() {
        return cosmetics.previewEmoteRunning();
    }

    private void sidebar(HudGraphics g, int x, int y, int w, int h, int mx, int my) {
        int row = 15;
        Ui.chip(g, regions, x, y, w, row, "★ " + tr("filter.favorites"), favoritesOnly, mx, my, () -> show(null, true));
        int yy = y + row + 2;
        Ui.chip(g, regions, x, yy, w, row, tr("category.all"), type == null && !favoritesOnly, mx, my, () -> show(null, false));
        yy += row + 6;
        for (EmoteType t : EmoteType.values()) {
            Ui.chip(g, regions, x, yy, w, row, tr("emote_type." + t.id()), type == t, mx, my, () -> show(t, false));
            yy += row + 2;
        }
        // the key that joins the emote of another player
        int by = y + h - 17;
        g.text(Ui.fit(g, tr("join.key"), w - 4), x + 2, by - g.lineHeight() - 3, Ui.MUTED, false);
        String label = choosingKey ? tr("join.press") : System.currentTimeMillis() < noteUntil ? keyNote : host.joinKey();
        Ui.button(g, regions, x, by, w, 16, label, choosingKey, true, mx, my, () -> {
            choosingKey = !choosingKey;
            noteUntil = 0;
        });
    }

    private void show(EmoteType t, boolean favorites) {
        type = t;
        favoritesOnly = favorites;
        scroll = 0;
    }

    /** The key pressed after the button: Esc leaves it as it was, Backspace and Delete take it away. */
    private void chooseKey(int key) {
        choosingKey = false;
        typed = true;
        if (key == Keys.ESCAPE) {
            return;
        }
        String taken = host.bindJoinKey(key == Keys.BACKSPACE || key == Keys.DELETE ? Keys.UNBOUND : key);
        if (taken != null) {
            keyNote = tr("join.taken", taken);
            noteUntil = System.currentTimeMillis() + 2500;
        }
    }

    private void grid(HudGraphics g, int x, int y, int w, int h, int mx, int my) {
        gridX = x;
        gridY = y;
        gridW = w;
        gridH = h;
        List<EmoteDefinition> list = visible();
        int cols = Math.max(1, (w + GAP) / (90 + GAP));
        int cardW = (w - (cols - 1) * GAP) / cols;
        scroll = Math.max(0, Math.min(scroll, maxScroll));
        if (list.isEmpty()) {
            maxScroll = 0;
            g.centeredText(tr(favoritesOnly ? "empty_favorites" : "empty"), x + w / 2, y + 30, Ui.MUTED, false);
            return;
        }
        EmoteDefinition playing = cosmetics.currentEmote();
        g.enableScissor(x, y, x + w, y + h);
        int cy = y - scroll;
        int col = 0;
        String section = null;
        for (EmoteDefinition e : list) {
            String title = type(host, e);
            if (!title.equals(section)) {
                cy += section == null ? 0 : CARD_H + GAP + 2;
                section = title;
                col = 0;
                g.text(Ui.fit(g, title, w), x + 1, cy + 1, Ui.MUTED, false);
                int line = x + g.textWidth(title) + 7;
                g.fill(line, cy + 5, Math.max(line, x + w), cy + 6, Ui.BORDER);
                cy += HEADER_H;
            } else if (++col == cols) {
                col = 0;
                cy += CARD_H + GAP;
            }
            if (cy + CARD_H >= y && cy <= y + h) {
                card(g, e, x + col * (cardW + GAP), cy, cardW, playing == e, my >= y && my < y + h, mx, my);
            }
        }
        g.disableScissor();
        maxScroll = Math.max(0, cy + CARD_H + scroll - y - h);
    }

    private void card(HudGraphics g, EmoteDefinition e, int cx, int cy, int cardW, boolean playing, boolean inside, int mx, int my) {
        boolean hot = inside && Ui.hover(mx, my, cx, cy, cardW, CARD_H);
        g.card(cx, cy, cardW, CARD_H, 5, hot ? Ui.ROW_HOVER : Ui.CARD, selected == e ? Ui.ACCENT : playing ? Ui.GOOD : Ui.BORDER);
        g.fill(cx + 1, cy + 4, cx + 3, cy + CARD_H - 4, e.rarity().color);
        g.text(Ui.fit(g, name(host, e), cardW - 22), cx + 8, cy + 6, Ui.TEXT, false);
        g.text(Ui.fit(g, playing ? tr("playing") : tr("emote_type." + e.type().id()), cardW - 12), cx + 8, cy + 19,
                playing ? Ui.GOOD : Ui.MUTED, false);
        Ui.star(g, cx + cardW - 12, cy + 6, cosmetics.state().isEmoteFavorite(e.id()));
        if (inside) {
            regions.add(cx, cy, cardW, CARD_H, () -> select(e), () -> cosmetics.state().toggleEmoteFavorite(e.id()));
            regions.add(cx + cardW - 16, cy + 2, 14, 12, () -> cosmetics.state().toggleEmoteFavorite(e.id()));
        }
    }

    private void select(EmoteDefinition e) {
        selected = e;
        previewEnded = -1;
        cosmetics.previewEmote(e);
    }

    private void info(HudGraphics g, int x, int y, int w, int h, int mx, int my) {
        g.card(x, y, w, h, 6, Ui.CARD, Ui.BORDER);
        int ty = y + 6;
        boolean dances = selected != null && selected.beats() > 0;
        // text only above the buttons (16 px + gaps each)
        int textBottom = y + h - (dances ? 3 : 2) * (16 + 4) - 6;
        int room = Math.max(1, (textBottom - ty) / (g.lineHeight() + 1));
        if (selected == null) {
            // what the chosen type and duration mean, else how to choose an emote
            String about = type == null && duration == null ? tr("select_emote_hint")
                    : type != null ? tr("emote_type." + type.id() + ".description") : tr("emote_duration." + duration.id() + ".description");
            for (String line : Ui.wrap(g, about, w - 12, room)) {
                g.text(line, x + 6, ty, Ui.MUTED, false);
                ty += g.lineHeight() + 1;
            }
        } else {
            g.text(Ui.fit(g, name(host, selected), w - 12), x + 6, ty, selected.rarity().color, false);
            ty += g.lineHeight() + 2;
            List<String> type = Ui.wrap(g, type(host, selected), w - 12, Math.max(0, Math.min(2, room - 1)));
            for (String line : type) {
                g.text(line, x + 6, ty, Ui.TEXT, false);
                ty += g.lineHeight() + 1;
            }
            for (String line : Ui.wrap(g, description(host, selected), w - 12, Math.max(0, Math.min(2, room - 1 - type.size())))) {
                g.text(line, x + 6, ty, Ui.MUTED, false);
                ty += g.lineHeight() + 1;
            }
        }
        int bh = 16;
        int bw = w - 12;
        int by = y + h - bh - 6;
        boolean inWorld = host.inWorld();
        EmoteDefinition playing = cosmetics.currentEmote();
        Ui.button(g, regions, x + 6, by, bw, bh, tr("stop"), false, playing != null, mx, my, cosmetics::stopEmote);
        by -= bh + 4;
        EmoteDefinition sel = selected;
        Ui.button(g, regions, x + 6, by, bw, bh, inWorld ? tr("play") : tr("play_no_world"), true, sel != null && inWorld && sel.unlocked(),
                mx, my, () -> {
                    cosmetics.playEmote(sel);
                    host.close(this);
                });
        if (dances) {
            by -= bh + 4;
            BeatClock beat = cosmetics.beat();
            int taps = beat.counting(Cosmetics.now());
            String label = taps > 0 ? tr("beat.taps", taps, BeatClock.MIN_TAPS)
                    : beat.running() ? tr("beat.running", beat.bpm()) : tr("beat.tap");
            Ui.button(g, regions, x + 6, by, bw, bh, label, false, true, mx, my, null);
            // a click on every beat, a right click switches it off
            regions.add(x + 6, by, bw, bh, () -> beat.tap(Cosmetics.now()), beat::stop);
        }
    }

    private void wheelSlots(HudGraphics g, int x, int y, int w, int h, int mx, int my) {
        g.card(x, y, w, h, 6, Ui.CARD, Ui.BORDER);
        int pages = cosmetics.state().wheelPages();
        stripPage = Math.min(stripPage, pages - 1);
        String title = pages > 1 ? tr("wheel.title_page", stripPage + 1, pages) : tr("wheel.title");
        g.text(title, x + 6, y + 5, Ui.TEXT, false);
        int right = x + w - 6;
        int ew = Math.max(60, g.textWidth(tr("wheel.edit")) + 12);
        Ui.button(g, regions, right - ew, y + 2, ew, 13, tr("wheel.edit"), false, true, mx, my, () -> {
            host.close(this);
            host.show(new EmoteWheelView(cosmetics, host, true, stripPage));
        });
        right -= ew + 4;
        if (pages > 1) {
            Ui.button(g, regions, right - 14, y + 2, 14, 13, ">", false, stripPage < pages - 1, mx, my, () -> stripPage++);
            Ui.button(g, regions, right - 32, y + 2, 14, 13, "<", false, stripPage > 0, mx, my, () -> stripPage--);
            right -= 36;
        }
        String hint = selected == null ? tr("wheel.hint_select") : tr("wheel.hint_assign", name(host, selected));
        int hx = x + 12 + g.textWidth(title);
        g.text(Ui.fit(g, hint, Math.max(0, right - hx - 4)), hx, y + 5, Ui.MUTED, false);
        int n = CosmeticsState.WHEEL_SLOTS;
        int sx = x + 6;
        int sy = y + 17;
        int sw = (w - 12 - (n - 1) * 4) / n;
        for (int i = 0; i < n; i++) {
            int slot = CosmeticsState.slotIndex(stripPage, i);
            int bx = sx + i * (sw + 4);
            EmoteDefinition e = cosmetics.registry().emote(cosmetics.state().slot(slot));
            boolean hot = e != null && Ui.hover(mx, my, bx, sy, sw, 18);
            g.card(bx, sy, sw, 18, 4, hot ? Ui.ROW_HOVER : Ui.ROW, Ui.BORDER);
            String label = (i + 1) + " " + (e == null ? "–" : name(host, e));
            g.text(Ui.fit(g, label, sw - 8), bx + 4, sy + 5, e == null ? Ui.DIM : Ui.TEXT, false);
            if (e != null) {
                regions.add(bx, sy, sw, 18, () -> {
                    if (selected != null) {
                        cosmetics.state().swapSlot(slot, selected.id());
                    } else {
                        select(e);
                    }
                });
            }
        }
    }

    @Override
    public boolean mouseClicked(double x, double y, int button) {
        if (choosingKey) {
            choosingKey = false; // a click anywhere leaves the key as it was
            return true;
        }
        if (preview.press(x, y, button)) {
            return true;
        }
        return regions.click(x, y, button);
    }

    @Override
    public boolean mouseDragged(double x, double y, int button) {
        return preview.drag(x, y);
    }

    @Override
    public boolean mouseReleased(double x, double y, int button) {
        return preview.release();
    }

    @Override
    public boolean mouseScrolled(double x, double y, double delta) {
        if (preview.scroll(x, y, delta)) {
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
        if (choosingKey) {
            chooseKey(key);
            return true;
        }
        if (key == Keys.ESCAPE) {
            return false;
        }
        if (key == Keys.ENTER && selected != null && host.inWorld()) {
            cosmetics.playEmote(selected);
            host.close(this);
            return true;
        }
        if (search.key(key, ctrl, host.clipboard())) {
            scroll = 0;
            return true;
        }
        return false;
    }

    @Override
    public boolean charTyped(char ch) {
        if (choosingKey || typed) {
            return true;
        }
        search.append(String.valueOf(ch));
        scroll = 0;
        return true;
    }

    @Override
    public void removed() {
        cosmetics.previewEmote(null);
    }
}
