package dev.lumora.core.social;

import dev.lumora.api.render.HudGraphics;
import dev.lumora.core.theme.LumoraTheme;
import dev.lumora.social.Rules;
import dev.lumora.social.SocialClient;

import java.util.List;

/** Reports a player to the Lumora team: a reason and what happened. The player never learns of it. */
final class ReportDialog {
    private static final int H = 176;

    private final SocialUi ui;
    private final String uuid;
    private final String name;
    private final TextInput text = new TextInput(Rules.REPORT_TEXT_MAX);
    private String reason;
    /** The server has not answered yet. */
    private volatile boolean sending;
    private volatile boolean sent;

    ReportDialog(SocialUi ui, String uuid, String name) {
        this.ui = ui;
        this.uuid = uuid;
        this.name = name;
        // text.enter does nothing: sending is a decision of its own
    }

    /** Gets everything typed while the report is open. */
    TextInput field() {
        return text;
    }

    void render(HudGraphics g, SocialClient c, int px, int py, int pw, int ph) {
        if (sent) {
            ui.closeWindow();
            return;
        }
        int w = Math.min(260, pw - 12);
        int h = Math.min(H, ph - 8);
        int x = px + (pw - w) / 2;
        int y = py + (ph - h) / 2;
        g.card(x, y, w, h, 5, SocialUi.SURFACE, LumoraTheme.accent());
        ui.hit(x, y, x + w, y + h, () -> { });
        ui.text(g, ui.t("report.title", name), x + 8, y + 7, w - 16, SocialUi.TEXT);
        int yy = ui.paragraph(g, ui.t("report.hint"), x + 8, y + 20, w - 16, SocialUi.MUTED) + 3;
        int bw = (w - 20) / 2;
        List<String> reasons = Rules.REPORT_REASONS;
        for (int i = 0; i < reasons.size(); i++) {
            String r = reasons.get(i);
            ui.button(g, x + 8 + (i % 2) * (bw + 4), yy + i / 2 * 16, bw, 14, label(r), r.equals(reason) ? SocialUi.SELECTED
                    : SocialUi.SURFACE_2,
                    r.equals(reason) ? LumoraTheme.accentHover() : SocialUi.TEXT, () -> reason = r);
        }
        yy += (reasons.size() + 1) / 2 * 16 + 3;
        ui.field(g, text, x + 8, yy, w - 16, 16, ui.t("report.text"));
        yy += 19;
        // the last lines of a long text
        List<String> lines = ui.wrap(g, text.value(), (int) ((w - 16) / 0.75));
        int room = Math.max(0, (y + h - 22 - yy) / 8);
        for (int i = Math.max(0, lines.size() - room); i < lines.size(); i++, yy += 8) {
            SocialUi.small(g, lines.get(i), x + 8, yy, SocialUi.MUTED);
        }
        int by = y + h - 19;
        ui.button(g, x + 8, by, bw, 14, ui.t("cancel"), SocialUi.SURFACE_2, SocialUi.TEXT, ui::closeWindow);
        boolean ready = reason != null && !sending;
        ui.button(g, x + 12 + bw, by, bw, 14, ui.t("report.send"), ready ? LumoraTheme.accent() : SocialUi.SURFACE_2,
                ready ? 0xFF070B14 : SocialUi.DIM, () -> send(c));
    }

    private String label(String r) {
        return switch (r) {
            case "spam" -> ui.t("report.spam");
            case "insult" -> ui.t("report.insult");
            case "cheating" -> ui.t("report.cheating");
            case "name" -> ui.t("report.name");
            case "skin" -> ui.t("report.skin");
            default -> ui.t("report.other");
        };
    }

    /** The window stays open until the server has the report, so that no text is lost. */
    private void send(SocialClient c) {
        if (sending || sent) {
            return;
        }
        if (reason == null) {
            ui.toast(ui.t("report.choose"));
            return;
        }
        sending = true;
        c.report(uuid, reason, text.value()).whenComplete((id, e) -> {
            if (e != null) {
                ui.toastFailure(e);
            } else {
                ui.toast(ui.t("report.sent", Long.toString(id)));
                sent = true;
            }
            sending = false;
        });
    }
}
