package dev.lumora.core.social;

import dev.lumora.api.render.HudGraphics;
import dev.lumora.core.theme.LumoraTheme;
import dev.lumora.social.SocialClient;
import dev.lumora.social.e2ee.ChatFiles;
import dev.lumora.social.e2ee.Chats;

import java.net.URI;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * What a message has beside its text: pictures, other files and the card of a link. Laid out once for each width; a picture
 * is loaded when it is seen, and nothing is asked of the site behind a link.
 */
final class MessageParts {
    private static final int PICTURE_H = 110;
    private static final int ROW_H = 19;

    /** A file, from the upper left corner of all of them. */
    private record Tile(int index, Chats.Attachment file, String key, String size, int x, int y, int w, int h) {
    }

    /** @param card null without one */
    record Layout(List<Tile> tiles, int width, int filesH, Chats.Card card, String host, List<String> about, int cardH) {
        static final Layout NONE = new Layout(List.of(), 0, 0, null, "", List.of(), 0);
    }

    private final SocialUi ui;
    private final java.util.function.Consumer<String> copy;
    /** The picture that is looked at alone, null for none. */
    private Chats.Line bigLine;
    private Tile big;

    MessageParts(SocialUi ui, java.util.function.Consumer<String> copy) {
        this.ui = ui;
        this.copy = copy;
    }

    static String size(long bytes) {
        return bytes < 1000 ? bytes + " B" : bytes < 1_000_000 ? bytes / 1000 + " KB"
                : String.format(Locale.getDefault(), "%.1f MB", bytes / 1_000_000.0);
    }

    Layout layout(HudGraphics g, Chats.Line m, int max) {
        if (m.files().isEmpty() && m.link() == null) {
            return Layout.NONE;
        }
        List<Tile> tiles = new ArrayList<>(m.files().size());
        long pictures = m.files().stream().filter(Chats.Attachment::picture).count();
        int half = Math.min((max - 2) / 2, 90);
        int n = 0;
        int y = 0;
        int width = 0;
        for (int i = 0; i < m.files().size(); i++) {
            Chats.Attachment f = m.files().get(i);
            if (!f.picture()) {
                continue;
            }
            int w = half;
            int h = half * 2 / 3;
            int x = 0;
            if (pictures == 1) {
                double by = Math.min(1, Math.min((double) max / f.width(), (double) PICTURE_H / f.height()));
                w = Math.min(max, Math.max(40, (int) (f.width() * by)));
                h = Math.max(20, (int) (f.height() * by));
            } else {
                x = n % 2 * (half + 2);
            }
            tiles.add(new Tile(i, f, m.id() + ":" + i, size(f.size()), x, y, w, h));
            width = Math.max(width, x + w);
            if (++n % 2 == 0 || n == pictures) {
                y += h + 2;
            }
        }
        for (int i = 0; i < m.files().size(); i++) {
            Chats.Attachment f = m.files().get(i);
            if (!f.picture()) {
                int w = Math.min(max, Math.max(90, g.textWidth(f.name()) + 24));
                tiles.add(new Tile(i, f, null, size(f.size()), 0, y, w, ROW_H - 2));
                width = Math.max(width, w);
                y += ROW_H;
            }
        }
        Chats.Card card = m.link();
        if (card == null) {
            return new Layout(tiles, width, y, null, "", List.of(), 0);
        }
        List<String> about = card.description().isEmpty() ? List.of() : ui.wrap(g, card.description(), (int) ((max - 8) / 0.75));
        about = about.subList(0, Math.min(2, about.size()));
        int wide = Math.min(max, Math.max(110, g.textWidth(card.title()) + 10));
        for (String l : about) {
            wide = Math.max(wide, SocialUi.smallWidth(g, l) + 8);
        }
        return new Layout(tiles, Math.max(width, Math.min(max, wide)), y, card, host(card.url()), about, 20 + about.size() * 8);
    }

    /** Where a link really leads, whatever its title says. */
    private static String host(String url) {
        try {
            String h = URI.create(url).getHost();
            return h == null ? url : h;
        } catch (IllegalArgumentException e) {
            return url;
        }
    }

    /** @param active whether something happens on a click */
    void files(HudGraphics g, Chats.Line m, Layout l, int x, int y, boolean active) {
        for (Tile t : l.tiles) {
            int tx = x + t.x;
            int ty = y + t.y;
            if (t.file.picture()) {
                picture(g, m, t, tx, ty, active);
                continue;
            }
            boolean over = active && ui.over(tx, ty, t.w, t.h);
            g.roundedRect(tx, ty, t.w, t.h, 3, over ? SocialUi.SELECTED : SocialUi.SURFACE);
            ui.text(g, t.file.name(), tx + 4, ty + 2, t.w - 18, SocialUi.TEXT);
            SocialUi.small(g, t.size, tx + 4, ty + 10, SocialUi.MUTED);
            g.text("⬇", tx + t.w - 11, ty + 4, over ? LumoraTheme.accentHover() : SocialUi.MUTED, false);
            if (active) {
                ui.hit(tx, ty, tx + t.w, ty + t.h, () -> save(m, t.index));
            }
        }
    }

    private void picture(HudGraphics g, Chats.Line m, Tile t, int x, int y, boolean active) {
        if (y + t.h <= ui.clipTop() || y >= ui.clipBottom()) {
            return; // not seen: not loaded
        }
        SocialClient c = ui.social.client();
        ChatPictures all = ui.social.pictures();
        boolean online = c.status() == SocialClient.Status.ONLINE && c.can(ChatFiles.CAP);
        ChatPictures.Picture p = all.known(t.key);
        if (p == null && online && t.file.size() <= ChatFiles.LOAD_ALONE) {
            p = load(m, t, false);
        }
        if (p != null && p.state() == ChatPictures.State.READY) {
            p.draw(g, x, y, t.w, t.h);
            if (t.file.kind().equals("gif")) {
                g.roundedRect(x + 2, y + 2, 15, 9, 2, 0xA0070B14);
                SocialUi.small(g, "GIF", x + 4, y + 4, SocialUi.TEXT);
            }
            if (active) {
                ui.hit(x, y, x + t.w, y + t.h, () -> open(m, t));
            }
            return;
        }
        g.roundedRect(x, y, t.w, t.h, 3, SocialUi.SURFACE);
        boolean failed = p != null && p.state() == ChatPictures.State.FAILED;
        String s = failed ? p.why() == null ? ui.t("client.file_wrong") : ui.texts.text(p.why()) : p != null ? ui.t("chat.file.loading")
                : online ? ui.t("chat.file.load", t.size) : t.file.name();
        List<String> lines = ui.wrap(g, s, (int) ((t.w - 6) / 0.75));
        int n = Math.min(lines.size(), (t.h - 4) / 8);
        int ty = y + (t.h - n * 8) / 2 + 1;
        for (int i = 0; i < n; i++) {
            String line = lines.get(i);
            SocialUi.small(g, line, x + (t.w - SocialUi.smallWidth(g, line)) / 2, ty + i * 8, failed ? SocialUi.WARN : SocialUi.MUTED);
        }
        if (active && online && (p == null || failed)) {
            ui.hit(x, y, x + t.w, y + t.h, () -> {
                all.forget(t.key);
                load(m, t, false);
            });
        }
    }

    private ChatPictures.Picture load(Chats.Line m, Tile t, boolean large) {
        ChatFiles files = ui.social.client().files();
        return ui.social.pictures().get(large ? t.key + "+" : t.key, large ? ChatPictures.LARGE : ChatPictures.SMALL,
                () -> files.picture(m, t.index));
    }

    /** The card of a link; a click copies the address, nothing is opened. */
    void card(HudGraphics g, Layout l, int x, int y, int w, boolean active) {
        int h = l.cardH - 2;
        boolean over = active && ui.over(x, y, w, h);
        g.roundedRect(x, y, w, h, 3, over ? SocialUi.SELECTED : SocialUi.SURFACE);
        g.fill(x, y + 2, x + 2, y + h - 2, LumoraTheme.accent());
        ui.text(g, l.card.title(), x + 5, y + 2, w - 8, SocialUi.TEXT);
        for (int i = 0; i < l.about.size(); i++) {
            SocialUi.small(g, l.about.get(i), x + 5, y + 11 + i * 8, SocialUi.MUTED);
        }
        ui.small(g, l.host, x + 5, y + h - 7, w - 8, LumoraTheme.accentHover());
        if (active) {
            ui.hit(x, y, x + w, y + h, () -> {
                copy.accept(l.card.url());
                ui.toast(ui.t("chat.card.copied", l.host));
            });
        }
    }

    void save(Chats.Line m, int index) {
        Path folder = ui.social.downloads();
        SocialClient c = ui.social.client();
        if (folder == null || c.files() == null) {
            return;
        }
        ui.toast(ui.t("chat.file.loading"));
        boolean picture = m.files().get(index).width() > 0;
        c.files().save(m, index, folder).whenComplete((to, e) -> {
            if (e != null) {
                ui.toastFailure(e);
            } else {
                String where = LumoraSocial.DOWNLOADS + "/" + to.getFileName();
                ui.toast(picture ? ui.t("chat.file.saved", where) : ui.t("chat.file.saved.unchecked", where));
            }
        });
    }

    // ------------------------------------------------------------------ one picture alone

    private void open(Chats.Line m, Tile t) {
        ui.open(new SocialUi.Window(null, () -> {
            ui.social.pictures().forget(t.key + "+"); // it is large
            big = null;
            bigLine = null;
        }));
        big = t;
        bigLine = m;
    }

    /** Draws the picture that was opened over everything else. */
    void over(HudGraphics g, int x, int y, int w, int h) {
        Tile t = big;
        if (t == null) {
            return;
        }
        Chats.Line m = bigLine;
        ui.front();
        ui.hitAround(ui::closeWindow);
        g.card(x, y, w, h, 4, SocialUi.BG, SocialUi.BORDER);
        ChatPictures.Picture p = load(m, t, true);
        ChatPictures.Picture shown = p.state() == ChatPictures.State.READY ? p : ui.social.pictures().known(t.key);
        if (shown != null && shown.state() == ChatPictures.State.READY) {
            shown.draw(g, x + 4, y + 4, w - 8, h - 26);
        }
        int by = y + h - 18;
        ui.small(g, t.file.name() + " · " + t.size, x + 6, by + 5, w - 130, SocialUi.MUTED);
        ui.button(g, x + w - 118, by, 55, 14, ui.t("chat.file.save"), LumoraTheme.accent(), 0xFF070B14, () -> save(m, t.index));
        ui.button(g, x + w - 59, by, 55, 14, ui.t("chat.back"), SocialUi.SURFACE_2, SocialUi.TEXT, ui::closeWindow);
    }
}
