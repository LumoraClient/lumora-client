package dev.lumora.core.social;

import dev.lumora.api.render.HudGraphics;
import dev.lumora.core.theme.LumoraTheme;
import dev.lumora.social.Rules;
import dev.lumora.social.SocialClient;
import dev.lumora.social.model.ProfileInfo;

import java.util.ArrayList;
import java.util.List;

/** The own profile: what the player writes and chooses. Nothing is sent before "save". */
final class ProfilePane {
    private final SocialUi ui;
    private final SocialView view;
    private final TextInput about = new TextInput(Rules.PROFILE_ABOUT_MAX, true);
    private final List<TextInput> links = new ArrayList<>();
    private final List<TextInput> servers = new ArrayList<>();
    private int color;
    private String banner = "";
    private List<String> interests = List.of();
    /** Something else than a text was chosen and not saved yet. */
    private boolean chosen;
    /** The profile the fields show; read again when another device changed it. */
    private ProfileInfo shown;

    ProfilePane(SocialUi ui, SocialView view) {
        this.ui = ui;
        this.view = view;
        for (int i = 0; i < ProfileInfo.Service.values().length; i++) {
            links.add(new TextInput(40));
        }
        for (int i = 0; i < Rules.PROFILE_SERVERS_MAX; i++) {
            servers.add(new TextInput(100));
        }
        about.enter = () -> ui.focus(null);
        fields().forEach(f -> f.enter = () -> ui.focus(null));
    }

    private List<TextInput> fields() {
        List<TextInput> l = new ArrayList<>(links);
        l.addAll(servers);
        return l;
    }

    int render(HudGraphics g, SocialClient c, int x, int yy, int w) {
        ProfileInfo p = c.profile();
        if (p == null) {
            return ui.paragraph(g, c.status() == SocialClient.Status.ONLINE ? ui.t("profile.old_server") : ui.t("chat.offline"), x + 6, yy + 4,
                    w - 12, SocialUi.MUTED);
        }
        if (!p.equals(shown)) {
            read(p);
        }
        yy = ui.paragraph(g, ui.t("profile.hint"), x + 6, yy + 2, w - 12, SocialUi.MUTED) + 3;
        int half = (w - 16) / 2;
        String me = c.self().uuid;
        ui.button(g, x + 6, yy, half, 14, ui.t("profile.view"), SocialUi.SURFACE_2, SocialUi.TEXT, () -> view.profile(me, c.self().name));
        ui.button(g, x + 10 + half, yy, half, 14, ui.t("profile.link.copy"), SocialUi.SURFACE_2, SocialUi.TEXT, () -> {
            view.copy(Rules.playerLink(c.self()));
            ui.toast(ui.t("profile.link.copied"));
        });
        yy += 18;
        yy = look(g, me, x, yy, w);
        if (SocialUi.muted(c)) {
            yy = ui.paragraph(g, ui.mutedText(c), x + 6, yy, w - 12, SocialUi.WARN) + 2;
        }
        yy = SocialUi.section(g, ui.t("profile.about"), x, yy);
        ui.field(g, about, x + 6, yy, w - 12, 16, ui.t("profile.about.hint"));
        yy += 18;
        if (!about.isEmpty()) {
            yy = ui.paragraph(g, about.value(), x + 6, yy, w - 12, SocialUi.MUTED) + 2;
        }
        if (c.can("discover")) {
            yy = interests(g, x, yy, w);
        }
        yy = SocialUi.section(g, ui.t("profile.links"), x, yy);
        for (ProfileInfo.Service s : ProfileInfo.Service.values()) {
            ui.small(g, name(s), x + 6, yy + 5, 50, SocialUi.TEXT);
            ui.field(g, links.get(s.ordinal()), x + 58, yy, w - 64, 15, ui.t("profile.links.name"));
            yy += 17;
        }
        yy = SocialUi.section(g, ui.t("profile.servers"), x, yy);
        for (TextInput f : servers) {
            ui.field(g, f, x + 6, yy, w - 12, 15, ui.t("profile.servers.hint"));
            yy += 17;
        }
        yy += 2;
        ui.button(g, x + 6, yy, half, 14, ui.t("save"), LumoraTheme.accent(), 0xFF070B14, () -> save(c));
        if (edited()) {
            ui.button(g, x + 10 + half, yy, half, 14, ui.t("profile.discard"), SocialUi.SURFACE_2, SocialUi.TEXT, () -> {
                ui.focus(null);
                clean();
                shown = null;
            });
        }
        yy += 20;
        yy = SocialUi.section(g, ui.t("profile.time"), x, yy);
        yy = ui.paragraph(g, ui.t("profile.time.hint"), x + 6, yy, w - 12, SocialUi.MUTED) + 3;
        if (p.count()) {
            ui.danger(g, x + 6, yy, w - 12, 14, "profile.count", ui.t("profile.time.off"), ui.t("profile.time.off.confirm"),
                    () -> ui.run(c.countTime(false), ui.t("profile.time.deleted")));
        } else {
            ui.button(g, x + 6, yy, w - 12, 14, ui.t("profile.time.on"), SocialUi.SURFACE_2, SocialUi.TEXT, () -> ui.run(c.countTime(true), null));
        }
        return yy + 18;
    }

    private int interests(HudGraphics g, int x, int yy, int w) {
        yy = SocialUi.section(g, ui.t("profile.interests.choose", Integer.toString(Rules.INTERESTS_MAX)), x, yy);
        int bw = (w - 20) / 3;
        for (int i = 0; i < Rules.INTERESTS.size(); i++) {
            String id = Rules.INTERESTS.get(i);
            boolean on = interests.contains(id);
            ui.button(g, x + 6 + i % 3 * (bw + 4), yy + i / 3 * 15, bw, 12, ui.interest(id), on ? SocialUi.SELECTED : SocialUi.SURFACE_2,
                    on ? SocialUi.TEXT : SocialUi.MUTED, () -> {
                        List<String> next = new ArrayList<>(interests);
                        if (!next.remove(id)) {
                            if (next.size() >= Rules.INTERESTS_MAX) {
                                return;
                            }
                            next.add(id);
                        }
                        interests = List.copyOf(next);
                        chosen = true;
                    });
        }
        return yy + (Rules.INTERESTS.size() + 2) / 3 * 15 + 1;
    }

    /** Color and pattern, with how it looks. */
    private int look(HudGraphics g, String me, int x, int yy, int w) {
        yy = SocialUi.section(g, ui.t("profile.look"), x, yy);
        int rgb = color == 0 ? Rules.nameColor(me) & 0xFFFFFF : color;
        Banners.draw(g, banner, rgb, x + 6, yy, w - 12, 24);
        yy += 27;
        int size = Math.min(12, (w - 12) / (Rules.COLORS.size() + 1) - 1);
        int cx = x + 6;
        for (int i = -1; i < Rules.COLORS.size(); i++, cx += size + 1) {
            int one = i < 0 ? 0 : Rules.COLORS.get(i);
            g.roundedRect(cx, yy, size, size, 2, color == one ? SocialUi.TEXT : ui.over(cx, yy, size, size) ? SocialUi.MUTED : SocialUi.BORDER);
            g.roundedRect(cx + 1, yy + 1, size - 2, size - 2, 2, one == 0 ? SocialUi.SURFACE : 0xFF000000 | one);
            ui.hit(cx, yy, cx + size, yy + size, () -> {
                color = one;
                chosen = true;
            });
        }
        yy += size + 3;
        int bw = (w - 20) / 3;
        for (int i = 0; i < Rules.BANNERS.size(); i++) {
            String b = Rules.BANNERS.get(i);
            ui.button(g, x + 6 + i % 3 * (bw + 4), yy + i / 3 * 16, bw, 13, banner(b), b.equals(banner) ? SocialUi.SELECTED : SocialUi.SURFACE_2,
                    SocialUi.TEXT, () -> {
                        banner = b;
                        chosen = true;
                    });
        }
        return yy + (Rules.BANNERS.size() + 2) / 3 * 16 + 1;
    }

    private String banner(String b) {
        return switch (b) {
            case "gradient" -> ui.t("profile.banner.gradient");
            case "waves" -> ui.t("profile.banner.waves");
            case "blocks" -> ui.t("profile.banner.blocks");
            case "stars" -> ui.t("profile.banner.stars");
            case "stripes" -> ui.t("profile.banner.stripes");
            default -> ui.t("profile.banner.plain");
        };
    }

    /** The names of the services are the same in every language. */
    static String name(ProfileInfo.Service s) {
        return switch (s) {
            case DISCORD -> "Discord";
            case YOUTUBE -> "YouTube";
            case TWITCH -> "Twitch";
            case TIKTOK -> "TikTok";
            case INSTAGRAM -> "Instagram";
            case X -> "X";
            case GITHUB -> "GitHub";
        };
    }

    private boolean edited() {
        return chosen || about.edited || fields().stream().anyMatch(f -> f.edited);
    }

    private void clean() {
        chosen = false;
        about.edited = false;
        fields().forEach(f -> f.edited = false);
    }

    /** Shows what the account has; something being written stays. */
    private void read(ProfileInfo p) {
        shown = p;
        if (edited()) {
            return;
        }
        about.set(p.about());
        color = p.color();
        banner = p.banner();
        interests = p.interests();
        links.forEach(f -> f.set(""));
        p.links().forEach(l -> links.get(l.service().ordinal()).set(l.name()));
        for (int i = 0; i < servers.size(); i++) {
            servers.get(i).set(i < p.servers().size() ? p.servers().get(i) : "");
        }
        clean();
    }

    private void save(SocialClient c) {
        ui.focus(null);
        List<ProfileInfo.Link> l = new ArrayList<>();
        for (ProfileInfo.Service s : ProfileInfo.Service.values()) {
            String typed = links.get(s.ordinal()).value().strip();
            String name = s.clean(typed);
            if (name != null) {
                l.add(new ProfileInfo.Link(s, name));
            } else if (!typed.isEmpty()) {
                ui.toast(ui.t("profile.link_wrong", name(s)));
                return;
            }
        }
        List<String> addresses = new ArrayList<>();
        for (TextInput f : servers) {
            String typed = f.value().strip();
            String address = Rules.server(typed);
            if (address != null) {
                if (!addresses.contains(address)) {
                    addresses.add(address);
                }
            } else if (!typed.isEmpty()) {
                ui.toast(ui.t("profile.server_wrong", typed));
                return;
            }
        }
        ui.run(c.saveProfile(new ProfileInfo(Rules.clean(about.value(), Rules.PROFILE_ABOUT_MAX, true), color, banner, l, addresses, interests,
                shown == null || shown.count())).thenRun(() -> ui.social.onClient(() -> {
                    clean();
                    shown = null;
                })), ui.t("profile.saved"));
    }
}
