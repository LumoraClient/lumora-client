package dev.lumora.core.social;

import dev.lumora.api.render.HudGraphics;
import dev.lumora.core.theme.LumoraTheme;
import dev.lumora.social.SocialClient;
import dev.lumora.social.alerts.AlertKind;
import dev.lumora.social.alerts.AlertLog;

import java.util.List;
import java.util.concurrent.CompletableFuture;

/** What happened, newest first: requests and invitations of the last weeks, messages and friends since the start of the game. */
final class HistoryPane {
    private static final int ROW = 22;

    /** An entry ready to draw. */
    private record Row(AlertLog.Entry entry, String title, String line) {
    }

    private final SocialUi ui;
    private final SocialView view;
    /** Null: everything. */
    private AlertKind.Category filter;
    private List<Row> rows = List.of();
    private List<AlertLog.Entry> madeOf;
    private AlertKind.Category madeFor;
    private int made;
    private double scroll;
    private int x1, y1, x2, y2;

    HistoryPane(SocialUi ui, SocialView view) {
        this.ui = ui;
        this.view = view;
    }

    void render(HudGraphics g, SocialClient c, int x, int y, int w, int h) {
        g.card(x, y, w, h, 4, SocialUi.SURFACE, SocialUi.BORDER);
        int tw = (w - 8) / 4;
        tab(g, ui.t("history.all"), null, x + 4, y + 3, tw);
        tab(g, ui.t("history.messages"), AlertKind.Category.MESSAGES, x + 4 + tw, y + 3, tw);
        tab(g, ui.t("history.friends"), AlertKind.Category.FRIENDS, x + 4 + 2 * tw, y + 3, tw);
        tab(g, ui.t("history.groups"), AlertKind.Category.GROUPS, x + 4 + 3 * tw, y + 3, tw);
        g.fill(x + 1, y + 19, x + w - 1, y + 20, SocialUi.BORDER);
        Alerts alerts = ui.social.alerts();
        List<AlertLog.Entry> all = alerts.all();
        if (made != ui.state() || madeOf != all || madeFor != filter) {
            made = ui.state();
            madeOf = all;
            madeFor = filter;
            rows = all.stream().filter(e -> filter == null || e.kind().category == filter).map(this::row).toList();
        }
        x1 = x + 1;
        y1 = y + 20;
        x2 = x + w - 1;
        y2 = y + h - 21;
        if (rows.isEmpty()) {
            ui.centered(g, ui.t("history.none"), x + 6, y1 + (y2 - y1) / 2 - 4, w - 12, SocialUi.MUTED);
        } else {
            list(g, alerts, w);
        }
        int half = (w - 16) / 2;
        int by = y + h - 18;
        ui.button(g, x + 6, by, half, 14, ui.t("history.read"), SocialUi.SURFACE_2, SocialUi.TEXT, () -> run(alerts.readAll()));
        ui.danger(g, x + 10 + half, by, half, 14, "history.delete", ui.t("history.delete"), ui.t("history.delete.confirm"),
                () -> run(alerts.deleteAll()));
    }

    private void list(HudGraphics g, Alerts alerts, int w) {
        int most = Math.max(0, rows.size() * ROW - (y2 - y1));
        scroll = Math.max(0, Math.min(most, scroll));
        ui.clip(g, x1, y1, x2, y2);
        int first = (int) scroll / ROW;
        int yy = y1 - (int) scroll % ROW;
        for (int i = first; i < rows.size() && yy < y2; i++, yy += ROW) {
            Row r = rows.get(i);
            AlertLog.Entry e = r.entry;
            ui.hit(x1, yy, x2, yy + ROW, () -> open(alerts, e));
            if (ui.over(x1, Math.max(y1, yy), w - 2, Math.min(y2, yy + ROW) - Math.max(y1, yy))) {
                g.roundedRect(x1 + 1, yy + 1, w - 5, ROW - 2, 3, 0x6616213A);
            }
            if (e.player() != null) {
                Faces.draw(g, e.player().uuid, e.player().name, x1 + 8, yy + 3, 16);
            } else {
                ui.centered(g, "⚑", x1 + 8, yy + 7, 16, SocialUi.MUTED);
            }
            if (!e.read()) {
                g.fill(x1 + 2, yy + 9, x1 + 5, yy + 12, LumoraTheme.accent());
            }
            ui.text(g, r.title, x1 + 28, yy + 3, w - 50, e.read() ? SocialUi.MUTED : SocialUi.TEXT);
            ui.small(g, r.line, x1 + 28, yy + 13, w - 50, SocialUi.DIM);
            ui.button(g, x2 - 16, yy + 5, 12, 12, "✖", SocialUi.SURFACE_2, SocialUi.MUTED, () -> run(alerts.delete(e)));
        }
        ui.unclip(g);
        if (most > 0) {
            int bar = Math.max(12, (y2 - y1) * (y2 - y1) / (rows.size() * ROW));
            int by = y1 + (int) ((y2 - y1 - bar) * scroll / most);
            g.fill(x2 - 1, by, x2, by + bar, 0x60FFFFFF);
        }
    }

    private void tab(HudGraphics g, String label, AlertKind.Category c, int x, int y, int w) {
        ui.centered(g, label, x + 2, y + 4, w - 4, filter == c || ui.over(x, y, w, 15) ? SocialUi.TEXT : SocialUi.MUTED);
        if (filter == c) {
            g.fill(x + 4, y + 14, x + w - 4, y + 15, LumoraTheme.accent());
        }
        ui.hit(x, y, x + w, y + 15, () -> {
            filter = c;
            scroll = 0;
        });
    }

    private void run(CompletableFuture<Void> f) {
        if (f != null) {
            ui.run(f, null);
        }
    }

    private Row row(AlertLog.Entry e) {
        String who = e.player() == null ? "" : e.player().name;
        String group = e.name() == null ? "" : e.name();
        String title = switch (e.kind()) {
            case MESSAGE -> group.isEmpty() ? ui.t("history.message", who) : ui.texts.text("history.message.group", who, group);
            case MENTION -> ui.texts.text("history.mention", who, group);
            case FRIEND_REQUEST -> ui.t("history.friend_request", who);
            case FRIEND_ACCEPTED -> ui.t("history.friend_accepted", who);
            case FRIEND_REMOVED -> ui.t("history.friend_removed", who);
            case FOLLOWER -> ui.t("history.follower", who);
            case ONLINE -> ui.t("history.online", who);
            case OFFLINE -> ui.t("history.offline", who);
            case SERVER -> ui.t("history.server", who);
            case STATUS -> ui.t("history.status", who);
            case WORLD_INVITE -> ui.t("history.world_invite", who);
            case PARTY_INVITE -> ui.t("history.party_invite", who);
            case GROUP_INVITE -> ui.t("history.group_invite", who);
            case GROUP -> group; // what the server said, with the name of the group in it
        };
        return new Row(e, title, ui.ago(e.at(), System.currentTimeMillis()));
    }

    /** Goes to what the entry is about. */
    private void open(Alerts alerts, AlertLog.Entry e) {
        alerts.read(e);
        if (e.conv() != null) {
            view.select(e.conv());
        } else if (e.kind() == AlertKind.PARTY_INVITE) {
            view.show(SocialView.Section.PARTY);
        } else if (e.kind() == AlertKind.GROUP_INVITE) {
            view.show(SocialView.Section.MESSAGES);
        } else if (e.player() != null) {
            view.profile(e.player().uuid, e.player().name);
        }
    }

    void scrolled(double x, double y, double delta) {
        if (x >= x1 && x < x2 && y >= y1 && y < y2) {
            scroll -= delta * ROW;
        }
    }
}
