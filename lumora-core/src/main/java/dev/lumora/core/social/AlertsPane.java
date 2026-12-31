package dev.lumora.core.social;

import dev.lumora.api.render.HudGraphics;
import dev.lumora.core.ui.PopupMenu;
import dev.lumora.social.alerts.AlertKind;
import dev.lumora.social.alerts.AlertSettings;

/** What the player is told about, with which sound, and when never. The same file counts for the launcher. */
final class AlertsPane {
    private static final int ROW = 17;
    private static final int STEP = 30;

    private final SocialUi ui;

    AlertsPane(SocialUi ui) {
        this.ui = ui;
    }

    int render(HudGraphics g, int x, int yy, int w) {
        Alerts alerts = ui.social.alerts();
        AlertSettings s = alerts.settings();
        yy = ui.paragraph(g, ui.t("alerts.hint"), x + 6, yy + 2, w - 12, SocialUi.MUTED) + 3;
        toggle(g, ui.t("alerts.mute"), s.mute(), x, yy, w, () -> alerts.settings(s.muted(!s.mute())));
        yy += ROW;
        toggle(g, ui.t("alerts.quiet"), s.quiet(), x, yy, w, () -> alerts.settings(s.quiet(!s.quiet(), s.quietFrom(), s.quietTo())));
        yy += ROW;
        if (s.quiet()) {
            int half = (w - 16) / 2;
            time(g, ui.t("alerts.quiet.from"), s.quietFrom(), x + 6, yy, half, m -> alerts.settings(s.quiet(true, m, s.quietTo())));
            time(g, ui.t("alerts.quiet.to"), s.quietTo(), x + 10 + half, yy, half, m -> alerts.settings(s.quiet(true, s.quietFrom(), m)));
            yy += ROW;
        }
        yy = SocialUi.section(g, ui.t("alerts.kinds"), x, yy + 3);
        int bw = Math.min(64, (w - 16) / 3);
        for (AlertKind k : AlertKind.values()) {
            AlertSettings.Choice c = s.of(k);
            ui.small(g, name(k), x + 6, yy + 5, w - 20 - 2 * bw, SocialUi.TEXT);
            int bx = x + w - 6 - bw;
            ui.button(g, bx - bw - 3, yy + 1, bw, 14, sound(c.sound()), SocialUi.SURFACE_2, c.game() ? SocialUi.TEXT : SocialUi.DIM, () -> {
                PopupMenu m = new PopupMenu((int) ui.clickX, (int) ui.clickY).add(PopupMenu.Item.header(name(k)));
                for (String one : AlertSettings.SOUNDS) {
                    m.add(PopupMenu.Item.choice(sound(one), one.equals(c.sound()), 0, () -> {
                        alerts.settings(alerts.settings().with(k, new AlertSettings.Choice(c.desktop(), c.game(), one)));
                        alerts.sound(one);
                    }));
                }
                ui.open(m);
            });
            onOff(g, c.game(), bx, yy + 1, bw,
                    () -> alerts.settings(s.with(k, new AlertSettings.Choice(c.desktop(), !c.game(), c.sound()))));
            yy += ROW;
        }
        return ui.paragraph(g, ui.t("alerts.desktop"), x + 6, yy + 3, w - 12, SocialUi.DIM) + 4;
    }

    private void toggle(HudGraphics g, String label, boolean on, int x, int y, int w, Runnable action) {
        int bw = Math.min(64, (w - 16) / 3);
        ui.small(g, label, x + 6, y + 5, w - 18 - bw, SocialUi.TEXT);
        onOff(g, on, x + w - 6 - bw, y + 1, bw, action);
    }

    private void onOff(HudGraphics g, boolean on, int x, int y, int w, Runnable action) {
        ui.button(g, x, y, w, 14, on ? ui.t("alerts.on") : ui.t("alerts.off"), on ? SocialUi.SELECTED : SocialUi.SURFACE_2,
                on ? SocialUi.OK : SocialUi.MUTED, action);
    }

    /** Half an hour less or more. */
    private void time(HudGraphics g, String label, int minute, int x, int y, int w, java.util.function.IntConsumer set) {
        ui.button(g, x, y + 1, 14, 14, "-", SocialUi.SURFACE_2, SocialUi.TEXT, () -> set.accept(minute - STEP));
        ui.button(g, x + w - 14, y + 1, 14, 14, "+", SocialUi.SURFACE_2, SocialUi.TEXT, () -> set.accept(minute + STEP));
        ui.centered(g, label + " " + clock(minute), x + 16, y + 4, w - 32, SocialUi.TEXT);
    }

    static String clock(int minute) {
        return (minute < 600 ? "0" : "") + minute / 60 + (minute % 60 < 10 ? ":0" : ":") + minute % 60;
    }

    private String sound(String s) {
        return switch (s) {
            case "soft" -> ui.t("alerts.sound.soft");
            case "bright" -> ui.t("alerts.sound.bright");
            case "short" -> ui.t("alerts.sound.short");
            default -> ui.t("alerts.sound.none");
        };
    }

    private String name(AlertKind k) {
        return switch (k) {
            case MESSAGE -> ui.t("alerts.kind.message");
            case MENTION -> ui.t("alerts.kind.mention");
            case FRIEND_REQUEST -> ui.t("alerts.kind.friend_request");
            case FRIEND_ACCEPTED -> ui.t("alerts.kind.friend_accepted");
            case FRIEND_REMOVED -> ui.t("alerts.kind.friend_removed");
            case ONLINE -> ui.t("alerts.kind.online");
            case OFFLINE -> ui.t("alerts.kind.offline");
            case SERVER -> ui.t("alerts.kind.server");
            case STATUS -> ui.t("alerts.kind.status");
            case PARTY_INVITE -> ui.t("alerts.kind.party_invite");
            case GROUP_INVITE -> ui.t("alerts.kind.group_invite");
            case GROUP -> ui.t("alerts.kind.group");
        };
    }
}
