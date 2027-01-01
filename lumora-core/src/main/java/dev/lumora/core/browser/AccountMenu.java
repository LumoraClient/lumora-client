package dev.lumora.core.browser;

import dev.lumora.api.render.HudGraphics;
import dev.lumora.core.account.Accounts;
import dev.lumora.core.social.Faces;
import dev.lumora.core.theme.LumoraTheme;

import java.util.List;

/**
 * The menu below the account card of the server and world lists: the accounts of the launcher (a click switches), signing
 * in to another one and removing one. Idea: In-Game Account Switcher by VidTu and The_Fireplace.
 */
final class AccountMenu {
    private static final int WIDTH = 190;
    private static final int ROW = 24;
    private static final int LINE = 11;

    private final BrowserView view;
    private final Accounts accounts;
    boolean open;
    private double scroll;

    AccountMenu(BrowserView view, Accounts accounts) {
        this.view = view;
        this.accounts = accounts;
    }

    void show() {
        open = true;
        scroll = 0;
        accounts.reload();
    }

    /** Also ends a sign-in that is waiting for the browser. */
    void close() {
        open = false;
        accounts.cancel();
    }

    void poll() {
        if (accounts.poll()) {
            open = false;
        }
    }

    void scroll(double delta) {
        scroll -= delta * ROW;
    }

    void draw(HudGraphics g, int right, int top, int bottom, int mx, int my) {
        int x = right - WIDTH;
        Accounts.State state = accounts.state();
        List<Accounts.Entry> entries = accounts.entries();
        String note = switch (state) {
            case BROWSER -> view.t("Melde dich im Browser bei Microsoft an. Das Spiel wartet hier.", "Sign in to Microsoft in the browser. The game waits here.");
            case SWITCHING -> view.t("Konto wird gewechselt…", "Switching the account…");
            case IDLE -> accounts.error();
        };
        List<String> lines = note == null ? List.of() : BrowserView.wrap(g, note, WIDTH - 16);
        int footer = (lines.isEmpty() ? 0 : lines.size() * LINE + 4) + 28;
        int all = entries.size() * ROW;
        int listH = Math.max(0, Math.min(all, bottom - top - 22 - footer));
        int h = 22 + listH + footer;
        g.card(x, top, WIDTH, h, 6, 0xFA0D1424, BrowserView.BORDER);
        view.hits.add(new BrowserView.Hit(x, top, right, top + h, () -> { })); // a click beside the buttons keeps it open
        g.text(view.t("Konto wechseln", "Switch account"), x + 8, top + 8, BrowserView.MUTED, false);

        int listY = top + 20;
        scroll = Math.max(0, Math.min(scroll, all - listH));
        g.enableScissor(x + 1, listY, right - 1, listY + listH);
        String current = accounts.current();
        for (int i = 0; i < entries.size(); i++) {
            int y = listY + i * ROW - (int) scroll;
            if (y + ROW > listY && y < listY + listH) {
                row(g, entries.get(i), entries.get(i).uuid().equals(current), x + 4, y, listY, listY + listH, state == Accounts.State.IDLE, mx, my);
            }
        }
        g.disableScissor();

        int y = listY + listH + 4;
        for (String line : lines) {
            g.text(line, x + 8, y, state == Accounts.State.IDLE ? BrowserView.FAIL : BrowserView.TEXT, false);
            y += LINE;
        }
        y = top + h - 24;
        if (state == Accounts.State.IDLE) {
            view.button(g, x + 6, y, WIDTH - 12, 18, view.t("Konto hinzufügen", "Add account"), BrowserView.Style.PRIMARY, mx, my, accounts::add);
        } else if (state == Accounts.State.BROWSER) {
            int half = (WIDTH - 18) / 2;
            view.button(g, x + 6, y, half, 18, view.t("Link kopieren", "Copy link"), BrowserView.Style.SECONDARY, mx, my,
                    () -> view.platform.views().setClipboard(accounts.page()));
            view.button(g, right - 6 - half, y, half, 18, view.t("Abbrechen", "Cancel"), BrowserView.Style.SECONDARY, mx, my, accounts::cancel);
        } else {
            view.button(g, x + 6, y, WIDTH - 12, 18, view.t("Abbrechen", "Cancel"), BrowserView.Style.SECONDARY, mx, my, accounts::cancel);
        }
    }

    /** @param from the visible part of the list, up to {@code to}: nothing outside reacts */
    private void row(HudGraphics g, Accounts.Entry e, boolean current, int x, int y, int from, int to, boolean idle, int mx, int my) {
        int w = WIDTH - 8;
        int y1 = Math.max(y, from);
        int y2 = Math.min(y + ROW - 2, to);
        boolean hover = idle && mx >= x && mx < x + w && my >= y1 && my < y2;
        if (current || hover) {
            g.roundedRect(x, y, w, ROW - 2, 4, current ? BrowserView.ROW_SELECTED : BrowserView.ROW_HOVER);
        }
        Faces.draw(g, e.uuid(), e.name(), x + 4, y + 3, 16);
        g.text(BrowserView.fit(g, e.name(), w - 48), x + 26, y + (current ? 3 : 7), BrowserView.TEXT, false);
        if (current) {
            g.text(view.t("Aktiv", "Active"), x + 26, y + 12, BrowserView.OK, false);
            g.fill(x, y + 4, x + 2, y + ROW - 6, LumoraTheme.accent());
        }
        if (!idle || y1 >= y2) {
            return;
        }
        // the active one too: that renews a session the server no longer accepts
        view.hits.add(new BrowserView.Hit(x, y1, x + w, y2, () -> accounts.use(e.uuid())));
        if (!current) {
            int bx = x + w - 18;
            boolean over = hover && mx >= bx;
            g.text("×", bx + 6, y + 7, over ? BrowserView.FAIL : BrowserView.MUTED, false);
            view.hits.add(new BrowserView.Hit(bx, y1, x + w, y2, () -> askRemove(e)));
        }
    }

    private void askRemove(Accounts.Entry e) {
        view.open(view.new Dialog(view.t("Konto entfernen", "Remove account"),
                view.t(e.name() + " wird auch im Lumora Launcher abgemeldet.", e.name() + " is signed out of the Lumora Launcher, too."),
                view.t("Entfernen", "Remove"), true, d -> {
            accounts.remove(e.uuid());
            view.closeDialog();
        }));
    }
}
