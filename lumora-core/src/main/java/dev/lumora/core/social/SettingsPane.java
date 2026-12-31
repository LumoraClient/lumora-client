package dev.lumora.core.social;

import dev.lumora.api.render.HudGraphics;
import dev.lumora.core.chat.emoji.EmojiPanel;
import dev.lumora.core.chat.emoji.EmojiRegistry;
import dev.lumora.core.theme.LumoraTheme;
import dev.lumora.core.ui.PopupMenu;
import dev.lumora.social.Rules;
import dev.lumora.social.SocialClient;
import dev.lumora.social.e2ee.DeviceKeys;
import dev.lumora.social.e2ee.Library;
import dev.lumora.social.model.Privacy;
import dev.lumora.social.model.Profile;
import dev.lumora.social.model.StatusText;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;

/** The own status and text, the profile, what the player is told about, and who may see or do what. Only levels the server offers for something are shown. */
final class SettingsPane {
    private static final int ROW = 17;
    /** How long a status text stays; 0 = until it is changed, -1 = until midnight. */
    private static final long[] DURATIONS = {0, 30 * 60_000L, 60 * 60_000L, 4 * 60 * 60_000L, -1};
    /** Instead of an index into {@link #DURATIONS}: the end the shown text already has. */
    private static final int AS_BEFORE = -1;
    private static final int HALF_HOUR = 1;

    private enum Tab { STATUS, PROFILE, ALERTS, PRIVACY }

    /** What counts for one player only, ready to draw. */
    private record Special(Privacy.Rule rule, String text) {
    }

    private final SocialUi ui;
    private final TextInput text = new TextInput(Rules.STATUS_TEXT_MAX);
    private String emoji = "";
    private int duration;
    /** Something else than the text was chosen and not saved yet. */
    private boolean chosen;
    /** The status text the fields show; read again when another device changed it. */
    private StatusText shown;
    private boolean read;
    /** Until when it stays, in words. */
    private String until = "";
    private String asBefore = "";
    private List<Special> exceptions = List.of();
    private int made;
    /** The state of the keys in {@link #keysText}. */
    private DeviceKeys.Status keys;
    private int keysMade;
    private String keysText = "";
    private String resetText = "";
    private Tab tab = Tab.STATUS;
    private final ProfilePane profile;
    private final AlertsPane alerts;
    private double scroll;
    private EmojiPanel panel;
    private int panelX, panelY;
    private int x1, y1, x2, y2;

    SettingsPane(SocialUi ui, SocialView view) {
        this.ui = ui;
        this.profile = new ProfilePane(ui, view);
        this.alerts = new AlertsPane(ui);
        text.enter = this::save;
    }

    void render(HudGraphics g, SocialClient c, int x, int y, int w, int h) {
        g.card(x, y, w, h, 4, SocialUi.SURFACE, SocialUi.BORDER);
        int tw = (w - 8) / 4;
        tab(g, ui.t("settings.status"), Tab.STATUS, x + 4, y + 3, tw);
        tab(g, ui.t("settings.profile"), Tab.PROFILE, x + 4 + tw, y + 3, tw);
        tab(g, ui.t("settings.alerts"), Tab.ALERTS, x + 4 + 2 * tw, y + 3, tw);
        tab(g, ui.t("settings.privacy"), Tab.PRIVACY, x + 4 + 3 * tw, y + 3, tw);
        g.fill(x + 1, y + 19, x + w - 1, y + 20, SocialUi.BORDER);
        x1 = x + 1;
        y1 = y + 20;
        x2 = x + w - 1;
        y2 = y + h - 1;
        ui.clip(g, x1, y1, x2, y2);
        int start = y1 + 3 - (int) scroll;
        int end = switch (tab) {
            case STATUS -> keys(g, c, x, status(g, c, x, start, w), w);
            case PROFILE -> profile.render(g, c, x, start, w);
            case ALERTS -> alerts.render(g, x, start, w);
            case PRIVACY -> privacy(g, c, x, start, w);
        };
        ui.unclip(g);
        scroll = Math.max(0, Math.min(Math.max(0, end - start + 6 - (y2 - y1)), scroll));
        if (panel != null) {
            ui.front();
            ui.hitAround(ui::closeWindow);
            int pw = Math.min(panel.width(), w - 8);
            int ph = Math.min(panel.height(), h - 24);
            panelX = x + (w - pw) / 2;
            panelY = y + h - ph - 2;
            ui.hit(panelX, panelY, panelX + pw, panelY + ph,
                    () -> panel.mouseClicked((int) ui.clickX - panelX, (int) ui.clickY - panelY, 0));
            g.card(panelX - 1, panelY - 1, pw + 2, ph + 2, 3, SocialUi.BG, LumoraTheme.accent());
            panel.resized(pw, ph);
            g.push();
            g.translate(panelX, panelY);
            panel.render(g, ui.mx - panelX, ui.my - panelY);
            g.pop();
        }
    }

    private void tab(HudGraphics g, String label, Tab t, int x, int y, int w) {
        boolean chosen = tab == t;
        ui.centered(g, label, x + 2, y + 4, w - 4, chosen || ui.over(x, y, w, 15) ? SocialUi.TEXT : SocialUi.MUTED);
        if (chosen) {
            g.fill(x + 4, y + 14, x + w - 4, y + 15, LumoraTheme.accent());
        }
        ui.hit(x, y, x + w, y + 15, () -> {
            ui.focus(null);
            tab = t;
            scroll = 0;
        });
    }

    // ------------------------------------------------------------------ status

    private int status(HudGraphics g, SocialClient c, int x, int yy, int w) {
        yy = SocialUi.section(g, ui.t("status.mode"), x, yy);
        String now = c.presenceMode();
        int bw = (w - 18) / 2;
        mode(g, c, "online", ui.t("status.online"), SocialUi.OK, now, x + 6, yy, bw);
        mode(g, c, "away", ui.t("status.away"), SocialUi.WARN, now, x + 12 + bw, yy, bw);
        mode(g, c, "busy", ui.t("status.busy"), SocialUi.FAIL, now, x + 6, yy + 18, bw);
        mode(g, c, "invisible", ui.t("status.invisible"), SocialUi.DIM, now, x + 12 + bw, yy + 18, bw);
        yy += 38;
        if (!c.can("status")) {
            return yy;
        }
        yy = SocialUi.section(g, ui.t("status.text"), x, yy);
        StatusText own = c.ownStatusText();
        if (own != null && !own.visible(System.currentTimeMillis())) {
            own = null;
        }
        if (!read || !java.util.Objects.equals(own, shown)) {
            read(own);
        }
        boolean muted = SocialUi.muted(c);
        if (muted) {
            yy = ui.paragraph(g, ui.mutedText(c), x + 6, yy, w - 12, SocialUi.WARN) + 2;
        } else {
            boolean hover = ui.over(x + 6, yy, 18, 16);
            g.card(x + 6, yy, 18, 16, 3, hover ? SocialUi.SELECTED : SocialUi.SURFACE_2, SocialUi.BORDER);
            if (!ui.emoji(g, emoji, x + 9, yy + 2, 12)) {
                g.text("☺", x + 11, yy + 4, SocialUi.MUTED, false);
            }
            ui.hit(x + 6, yy, x + 24, yy + 16, this::emojis);
            ui.field(g, text, x + 27, yy, w - 33, 16, ui.t("status.text.hint"));
            yy += 20;
            yy = SocialUi.section(g, ui.t("status.duration"), x, yy);
            int cx = x + 6;
            for (int i = own != null && own.until > 0 ? AS_BEFORE : 0; i < DURATIONS.length; i++) {
                String label = duration(i);
                int lw = ui.cut(g, label, w - 20, false).width + 8;
                if (cx > x + 6 && cx + lw > x + w - 6) {
                    cx = x + 6;
                    yy += 15;
                }
                int index = i;
                ui.button(g, cx, yy, Math.min(lw, w - 12), 13, label, duration == i ? SocialUi.SELECTED : SocialUi.SURFACE_2,
                        SocialUi.TEXT, () -> {
                            duration = index;
                            chosen = true;
                        });
                cx += lw + 3;
            }
            yy += 18;
            ui.button(g, x + 6, yy, bw, 14, ui.t("save"), LumoraTheme.accent(), 0xFF070B14, this::save);
        }
        if (own != null) {
            ui.button(g, muted ? x + 6 : x + 12 + bw, yy, bw, 14, ui.t("status.clear"), SocialUi.SURFACE_2, SocialUi.TEXT, () -> {
                read = false;
                text.clear();
                chosen = false;
                ui.run(c.setStatusText("", "", 0), null);
            });
        }
        yy += 18;
        if (own != null && own.until > 0) {
            yy = ui.paragraph(g, until, x + 6, yy, w - 12, SocialUi.MUTED) + 2;
        }
        return yy;
    }

    /** How it stands with the keys of this computer; everything about them is done in the launcher. */
    private int keys(HudGraphics g, SocialClient c, int x, int yy, int w) {
        if (c.keys() == null) {
            return yy;
        }
        DeviceKeys.Status s = c.keys().status();
        if (s != keys || keysMade != ui.state()) {
            keys = s;
            keysMade = ui.state();
            keysText = text(ui, s);
            resetText = s.resetDue() > 0 ? ui.t("keys.reset", ui.texts.time(Long.toString(s.resetDue()))) : "";
        }
        yy = SocialUi.section(g, ui.t("keys"), x, yy);
        yy = ui.paragraph(g, keysText, x + 6, yy, w - 12, switch (s.state()) {
            case READY -> SocialUi.OK;
            case CHANGED, NOT_APPROVED, FAILED -> SocialUi.WARN;
            default -> SocialUi.MUTED;
        }) + 2;
        return resetText.isEmpty() ? yy : ui.paragraph(g, resetText, x + 6, yy, w - 12, SocialUi.WARN) + 2;
    }

    static String text(SocialUi ui, DeviceKeys.Status s) {
        return switch (s.state()) {
            case LOADING -> ui.t("keys.loading");
            case OFF -> text(ui, s.reason());
            case OFFLINE -> ui.t("keys.offline");
            case OLD_SERVER -> ui.t("keys.old_server");
            case NO_IDENTITY -> ui.t("keys.off.launcher");
            case SIGNING_IN -> ui.t("keys.signing_in");
            case NOT_APPROVED -> ui.t("keys.not_approved");
            case CHANGED -> ui.t("keys.changed");
            case FAILED -> ui.t("keys.failed");
            case READY -> ui.t("keys.ready");
        };
    }

    private static String text(SocialUi ui, Library.Reason why) {
        return switch (why) {
            case SYSTEM -> ui.t("keys.off.system");
            case LAUNCHER -> ui.t("keys.off.launcher");
            case PATH, MISSING, HASH -> ui.t("keys.off.file");
            case BLOCKED -> ui.t("keys.off.blocked");
            case VERSION, SELF_TEST -> ui.t("keys.off.version");
            case KEYS -> ui.t("keys.off.keys");
            case LOCKED -> ui.t("keys.off.locked");
            case NEWER -> ui.t("keys.off.newer");
            case DAMAGED -> ui.t("keys.off.damaged");
            case ACCOUNT -> ui.t("keys.off.account");
            case FAILED -> ui.t("keys.off.failed");
        };
    }

    /** Shows what the account has; something being written stays. */
    private void read(StatusText own) {
        read = true;
        shown = own;
        boolean ends = own != null && own.until > 0;
        String time = ends ? ui.texts.time(Long.toString(own.until)) : "";
        until = ends ? ui.t("status.until", time) : "";
        asBefore = ends ? ui.t("status.duration.until", time) : "";
        if (text.edited || chosen) {
            if (duration == AS_BEFORE && !ends) {
                duration = HALF_HOUR; // the end has passed: a short one, never "stays" by itself
            }
            return;
        }
        text.set(own == null ? "" : own.text);
        emoji = own == null ? "" : own.emoji;
        duration = ends ? AS_BEFORE : 0;
    }

    private String duration(int index) {
        return switch (index) {
            case AS_BEFORE -> asBefore;
            case 0 -> ui.t("status.duration.stays");
            case 1 -> ui.t("status.duration.half_hour");
            case 2 -> ui.t("status.duration.hour");
            case 3 -> ui.t("status.duration.four_hours");
            default -> ui.t("status.duration.today");
        };
    }

    private void mode(HudGraphics g, SocialClient c, String mode, String label, int color, String now, int x, int y, int w) {
        ui.button(g, x, y, w, 15, label, mode.equals(now) ? SocialUi.SELECTED : SocialUi.SURFACE_2, SocialUi.TEXT,
                () -> ui.run(c.setPresenceMode(mode), null));
        g.fill(x + 5, y + 6, x + 8, y + 9, color);
    }

    private void emojis() {
        EmojiRegistry r = ui.social.emojis();
        if (r == null) {
            return;
        }
        EmojiPanel opened = new EmojiPanel(r, List::of, e -> {
            emoji = e.name().equals(emoji) ? "" : e.name();
            chosen = true;
            ui.closeWindow();
        }, ui.social::emojiText, 9);
        ui.open(new SocialUi.Window(null, () -> panel = null));
        panel = opened;
    }

    private void save() {
        SocialClient c = ui.social.client();
        ui.focus(null);
        long until = duration == AS_BEFORE ? shown == null ? 0 : shown.until : DURATIONS[duration];
        if (duration == AS_BEFORE) {
            // the end stays what it is
        } else if (until > 0) {
            until += System.currentTimeMillis();
        } else if (until < 0) {
            until = LocalDate.now().plusDays(1).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli();
        }
        text.edited = false;
        chosen = false;
        ui.run(c.setStatusText(text.value(), emoji, until), ui.t("status.saved"));
    }

    // ------------------------------------------------------------------ privacy

    /** The name of a privacy setting in the language of the player. */
    String name(Privacy.Key key) {
        return switch (key) {
            case REQUESTS -> ui.t("privacy.requests");
            case MESSAGES -> ui.t("privacy.messages");
            case GROUPS -> ui.t("privacy.groups");
            case ONLINE -> ui.t("privacy.online");
            case LAST_SEEN -> ui.t("privacy.last_seen");
            case ACTIVITY -> ui.t("privacy.activity");
            case SERVER -> ui.t("privacy.server");
            case STATUS_TEXT -> ui.t("privacy.status_text");
            case PARTY -> ui.t("privacy.party");
            case PROFILE -> ui.t("privacy.profile");
            case FRIEND_LIST -> ui.t("privacy.friend_list");
            case SEARCH -> ui.t("privacy.search");
            case ABOUT -> ui.t("privacy.about");
            case LINKS -> ui.t("privacy.links");
            case FAVORITE_SERVERS -> ui.t("privacy.favorite_servers");
            case JOINED -> ui.t("privacy.joined");
            case PLAYTIME -> ui.t("privacy.playtime");
            case STATS -> ui.t("privacy.stats");
            case DISCOVER -> ui.t("privacy.discover");
            case FOLLOW -> ui.t("privacy.follow");
            case FEED -> ui.t("privacy.feed");
        };
    }

    private String name(Privacy.Level level) {
        return switch (level) {
            case EVERYONE -> ui.t("privacy.level.everyone");
            case FRIENDS_OF_FRIENDS -> ui.t("privacy.level.friends_of_friends");
            case FRIENDS -> ui.t("privacy.level.friends");
            case NOBODY -> ui.t("privacy.level.nobody");
        };
    }

    private int privacy(HudGraphics g, SocialClient c, int x, int yy, int w) {
        Privacy p = c.privacy();
        if (p == null) { // a server without levels knows this one setting
            Privacy.Level now = Privacy.Level.of(c.requestPolicy());
            level(g, Privacy.Key.REQUESTS, now, x, yy, w, l -> ui.run(c.setRequestPolicy(l.id), null));
            yy = ui.paragraph(g, ui.t("privacy.old_server"), x + 6, yy + ROW + 2, w - 12, SocialUi.MUTED);
            return blocked(g, c, x, yy + 4, w);
        }
        yy = ui.paragraph(g, ui.t("privacy.hint"), x + 6, yy + 2, w - 12, SocialUi.MUTED) + 3;
        for (Privacy.Key key : Privacy.Key.values()) {
            if (!key.known(c.can("profile"), c.can("discover"))) {
                continue;
            }
            level(g, c, key, x, yy, w);
            yy += ROW;
        }
        if (made != ui.state()) {
            made = ui.state();
            exceptions = p.exceptions.stream().map(r -> new Special(r,
                    (r.allow() ? ui.t("privacy.rule.allow") : ui.t("privacy.rule.deny")) + " · " + name(r.key()))).toList();
        }
        yy = SocialUi.section(g, ui.t("privacy.exceptions"), x, yy + 4);
        if (p.exceptions.isEmpty()) {
            yy = ui.paragraph(g, ui.t("privacy.exceptions.none"), x + 6, yy, w - 12, SocialUi.MUTED);
        }
        for (Special e : exceptions) {
            Privacy.Rule r = e.rule;
            if (yy + ROW > y1 && yy < y2) {
                Faces.draw(g, r.profile().uuid, r.profile().name, x + 6, yy + 1, 14);
                int nameW = (w - 60) / 2;
                ui.text(g, r.profile().name, x + 24, yy + 4, nameW, SocialUi.TEXT);
                ui.small(g, e.text, x + 28 + nameW, yy + 5, w - 48 - nameW, r.allow() ? SocialUi.OK : SocialUi.FAIL);
                ui.button(g, x + w - 19, yy + 2, 12, 12, "✖", SocialUi.SURFACE_2, SocialUi.MUTED,
                        () -> ui.run(c.setPrivacyException(r.profile().uuid, r.key(), null), null));
            }
            yy += ROW;
        }
        yy = blocked(g, c, x, yy + 4, w);
        ui.danger(g, x + 6, yy + 4, w - 12, 14, "privacy.reset", ui.t("privacy.reset"), ui.t("privacy.reset.confirm"),
                () -> ui.run(c.resetPrivacy(), ui.t("privacy.reset.done")));
        return yy + 22;
    }

    /** One setting with its level, also for other parts of the view. */
    void level(HudGraphics g, SocialClient c, Privacy.Key key, int x, int y, int w) {
        Privacy p = c.privacy();
        if (p != null) {
            level(g, key, p.level(key), x, y, w, l -> ui.run(c.setPrivacy(key, l), null));
        }
    }

    private void level(HudGraphics g, Privacy.Key key, Privacy.Level now, int x, int y, int w,
            java.util.function.Consumer<Privacy.Level> pick) {
        int bw = Math.min(110, (w - 16) / 2);
        ui.small(g, name(key), x + 6, y + 5, w - 18 - bw, SocialUi.TEXT);
        ui.button(g, x + w - 6 - bw, y + 1, bw, 14, name(now), SocialUi.SURFACE_2, SocialUi.TEXT, () -> {
            PopupMenu m = new PopupMenu(x + w - 6 - bw, (int) ui.clickY).add(PopupMenu.Item.header(name(key)));
            for (Privacy.Level l : key.levels) {
                m.add(PopupMenu.Item.choice(name(l), l == now, 0, () -> pick.accept(l)));
            }
            ui.open(m);
        });
    }

    private int blocked(HudGraphics g, SocialClient c, int x, int yy, int w) {
        List<Profile> blocked = c.blocked();
        if (blocked.isEmpty()) {
            return yy;
        }
        yy = SocialUi.section(g, ui.t("privacy.blocked"), x, yy);
        for (Profile p : blocked) {
            if (yy + ROW > y1 && yy < y2) {
                Faces.draw(g, p.uuid, p.name, x + 6, yy + 1, 14);
                int bw = Math.min(80, w / 2 - 12);
                ui.text(g, p.name, x + 24, yy + 4, w - 36 - bw, SocialUi.TEXT);
                ui.button(g, x + w - 6 - bw, yy + 1, bw, 13, ui.t("friend.unblock"), SocialUi.SURFACE_2, SocialUi.TEXT,
                        () -> ui.run(c.unblock(p.uuid), null));
            }
            yy += ROW;
        }
        return yy;
    }

    // ------------------------------------------------------------------ input

    void scrolled(double x, double y, double delta) {
        if (panel != null) {
            if (x >= panelX && y >= panelY) {
                panel.mouseScrolled((int) x - panelX, (int) y - panelY, delta);
            }
        } else if (x >= x1 && x < x2 && y >= y1 && y < y2) {
            scroll -= delta * ROW;
        }
    }
}
