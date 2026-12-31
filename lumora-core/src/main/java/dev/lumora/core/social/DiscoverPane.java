package dev.lumora.core.social;

import dev.lumora.api.render.HudGraphics;
import dev.lumora.core.theme.LumoraTheme;
import dev.lumora.social.Rules;
import dev.lumora.social.SocialClient;
import dev.lumora.social.model.Activity;
import dev.lumora.social.model.Discover;
import dev.lumora.social.model.Privacy;
import dev.lumora.social.model.Profile;
import dev.lumora.social.model.Suggestion;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

/**
 * Finding players, what friends and followed players let others know, who follows whom, and what the player shares. The
 * server is only asked when a part is opened or the player wants it, never from time to time.
 */
final class DiscoverPane {
    private static final int ROW = 24;
    private static final int LINE = 17;

    private enum Tab { FIND, FEED, FOLLOWS, SHARE }

    /** A suggestion ready to draw. */
    private record Suggested(Profile player, String line) {
    }

    /** An activity ready to draw. */
    private record Deed(Activity activity, boolean own, String title, String line) {
    }

    private final SocialUi ui;
    private final SocialView view;
    private final TextInput search = new TextInput(100);
    private Tab tab = Tab.FIND;
    private double scroll;
    private int x1, y1, x2, y2;
    /** What the search found; null before a search and if it found nobody. */
    private Profile found;
    private boolean nobody;
    private boolean searching;
    private List<Suggestion> suggestions = List.of();
    private List<Activity> activities = List.of();
    private boolean more;
    // the login the lists are from: they are asked for again after a new one
    private int suggestedAt;
    private int feedAt;
    private boolean asking;
    // what is drawn, made again only after a change
    private int made;
    private List<Suggested> shownSuggestions = List.of();
    private List<Deed> shownActivities = List.of();

    DiscoverPane(SocialUi ui, SocialView view) {
        this.ui = ui;
        this.view = view;
        search.enter = this::find;
    }

    void render(HudGraphics g, SocialClient c, int x, int y, int w, int h) {
        g.card(x, y, w, h, 4, SocialUi.SURFACE, SocialUi.BORDER);
        Discover d = c.discover();
        if (d == null) {
            ui.centered(g, c.status() == SocialClient.Status.ONLINE ? ui.t("discover.old_server") : ui.t("chat.offline"), x + 6, y + h / 2 - 4,
                    w - 12, SocialUi.MUTED);
            return;
        }
        int tw = (w - 8) / 4;
        tab(g, ui.t("discover.find"), Tab.FIND, x + 4, y + 3, tw);
        tab(g, ui.t("discover.feed"), Tab.FEED, x + 4 + tw, y + 3, tw);
        tab(g, ui.t("discover.follows"), Tab.FOLLOWS, x + 4 + 2 * tw, y + 3, tw);
        tab(g, ui.t("discover.share"), Tab.SHARE, x + 4 + 3 * tw, y + 3, tw);
        g.fill(x + 1, y + 19, x + w - 1, y + 20, SocialUi.BORDER);
        if (made != ui.state()) {
            made = ui.state();
            make(c);
        }
        x1 = x + 1;
        y1 = y + 20;
        x2 = x + w - 1;
        y2 = y + h - 1;
        ui.clip(g, x1, y1, x2, y2);
        int start = y1 + 3 - (int) scroll;
        int end = switch (tab) {
            case FIND -> find(g, c, d, x, start, w);
            case FEED -> feed(g, c, d, x, start, w);
            case FOLLOWS -> follows(g, c, d, x, start, w);
            case SHARE -> share(g, c, d, x, start, w);
        };
        ui.unclip(g);
        scroll = Math.max(0, Math.min(Math.max(0, end - start + 6 - (y2 - y1)), scroll));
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

    private void make(SocialClient c) {
        long now = System.currentTimeMillis();
        shownSuggestions = suggestions.stream().filter(s -> c.friend(s.player().uuid) == null && !c.isBlocked(s.player().uuid))
                .map(s -> new Suggested(s.player(), common(s))).toList();
        String me = c.self().uuid;
        shownActivities = activities.stream().filter(a -> !c.isBlocked(a.player().uuid))
                .map(a -> new Deed(a, a.player().uuid.equals(me), title(a), ui.ago(a.at(), now))).toList();
    }

    /** What you have in common with a suggested player. */
    private String common(Suggestion s) {
        List<String> parts = new ArrayList<>();
        if (s.mutual() > 0) {
            parts.add(s.mutual() == 1 ? ui.t("discover.mutual.one") : ui.t("discover.mutual", Integer.toString(s.mutual())));
        }
        s.interests().forEach(i -> parts.add(ui.interest(i)));
        parts.addAll(s.servers());
        return String.join(" · ", parts);
    }

    private String title(Activity a) {
        String who = a.player().name;
        return switch (a.kind()) {
            case RANK -> ui.texts.text("activity.rank", who, ui.social.rankName(dev.lumora.social.model.Rank.of(a.detail())));
            case COSMETIC -> {
                String name = ui.social.cosmeticName(a.detail());
                yield name == null ? ui.t("activity.cosmetic.unknown", who) : ui.texts.text("activity.cosmetic", who, name);
            }
            case SERVER -> ui.texts.text("activity.server", who, a.detail());
            case MILESTONE -> ui.texts.text("activity.milestone", who, a.detail());
        };
    }

    /** Runs a question to the server; the answer changes this pane on the thread of the game. */
    private <T> void ask(CompletableFuture<T> f, Consumer<T> answer) {
        asking = true;
        f.whenComplete((r, e) -> ui.social.onClient(() -> {
            asking = false;
            if (e != null) {
                ui.toastFailure(e);
            } else {
                answer.accept(r);
                made = 0;
            }
        }));
    }

    // ------------------------------------------------------------------ finding players

    private void find() {
        SocialClient c = ui.social.client();
        String asked = search.value().strip();
        if (asked.isEmpty() || searching || c == null) {
            return;
        }
        searching = true;
        nobody = false;
        found = null;
        c.findPlayer(asked).whenComplete((p, e) -> ui.social.onClient(() -> {
            searching = false;
            if (e != null) {
                ui.toastFailure(e);
            } else {
                found = p;
                nobody = p == null;
            }
        }));
    }

    private int find(HudGraphics g, SocialClient c, Discover d, int x, int yy, int w) {
        if (!asking && suggestedAt != c.logins() && c.status() == SocialClient.Status.ONLINE) {
            suggestedAt = c.logins();
            ask(c.suggestions(), l -> suggestions = l);
        }
        int bw = Math.min(70, w / 4);
        ui.field(g, search, x + 6, yy + 1, w - 16 - bw, 15, ui.t("discover.search"));
        ui.button(g, x + w - 6 - bw, yy + 1, bw, 15, ui.t("discover.search.go"), LumoraTheme.accent(), 0xFF070B14, this::find);
        yy += 20;
        if (found != null) {
            row(g, found, "", x, yy, w);
            yy += ROW;
        } else {
            yy = ui.paragraph(g, nobody ? ui.t("discover.search.none") : ui.t("discover.search.hint"), x + 6, yy, w - 12,
                    nobody ? SocialUi.WARN : SocialUi.MUTED) + 2;
        }
        yy = SocialUi.section(g, ui.t("discover.suggestions"), x, yy);
        if (shownSuggestions.isEmpty()) {
            yy = ui.paragraph(g, ui.t("discover.suggestions.none"), x + 6, yy, w - 12, SocialUi.MUTED) + 2;
        }
        for (Suggested s : shownSuggestions) {
            if (yy + ROW > y1 && yy < y2) {
                row(g, s.player, s.line, x, yy, w - 18);
                ui.button(g, x + w - 19, yy + 5, 12, 12, "✖", SocialUi.SURFACE_2, SocialUi.MUTED,
                        () -> ask(c.hideSuggestion(s.player.uuid), done -> suggestions = suggestions.stream()
                                .filter(o -> !o.player().uuid.equals(s.player.uuid)).toList()));
            }
            yy += ROW;
        }
        yy += 3;
        ui.button(g, x + 6, yy, w - 12, 14, ui.t("discover.refresh"), SocialUi.SURFACE_2, SocialUi.TEXT, () -> suggestedAt = 0);
        yy += 17;
        if (d.hidden() > 0) {
            ui.button(g, x + 6, yy, w - 12, 14, ui.t("discover.unhide", Integer.toString(d.hidden())), SocialUi.SURFACE_2, SocialUi.TEXT,
                    () -> ask(c.showSuggestionsAgain(), done -> suggestedAt = 0));
            yy += 17;
        }
        return yy;
    }

    /** A player; a click opens the profile. */
    private void row(HudGraphics g, Profile p, String line, int x, int y, int w) {
        int top = Math.max(y1, y);
        if (ui.over(x + 2, top, w - 4, Math.min(y2, y + ROW) - top)) {
            g.roundedRect(x + 3, y + 1, w - 6, ROW - 2, 3, 0x6616213A);
        }
        Faces.draw(g, p.uuid, p.name, x + 7, y + 4, 16);
        ui.name(g, p, x + 28, line.isEmpty() ? y + 8 : y + 4, w - 36, SocialUi.TEXT);
        if (!line.isEmpty()) {
            ui.small(g, line, x + 28, y + 14, w - 36, SocialUi.MUTED);
        }
        ui.hit(x + 2, y, x + w - 2, y + ROW, () -> view.profile(p.uuid, p.name));
    }

    // ------------------------------------------------------------------ activities

    private int feed(HudGraphics g, SocialClient c, Discover d, int x, int yy, int w) {
        if (!asking && feedAt != c.logins() && c.status() == SocialClient.Status.ONLINE) {
            feedAt = c.logins();
            ask(c.activities(0), f -> {
                activities = f.list();
                more = f.more();
            });
        }
        if (d.feed().isEmpty()) {
            yy = ui.paragraph(g, ui.t("discover.feed.off"), x + 6, yy + 2, w - 12, SocialUi.MUTED) + 3;
        }
        if (shownActivities.isEmpty()) {
            yy = ui.paragraph(g, ui.t("discover.feed.none"), x + 6, yy + 2, w - 12, SocialUi.MUTED) + 3;
        }
        for (Deed one : shownActivities) {
            if (yy + ROW > y1 && yy < y2) {
                Profile p = one.activity.player();
                int top = Math.max(y1, yy);
                if (ui.over(x + 2, top, w - 4, Math.min(y2, yy + ROW) - top)) {
                    g.roundedRect(x + 3, yy + 1, w - 6, ROW - 2, 3, 0x6616213A);
                }
                Faces.draw(g, p.uuid, p.name, x + 7, yy + 4, 16);
                int tw = w - 36 - (one.own ? 16 : 0);
                ui.text(g, one.title, x + 28, yy + 4, tw, SocialUi.TEXT);
                ui.small(g, one.line, x + 28, yy + 14, tw, SocialUi.DIM);
                ui.hit(x + 2, yy, x + w - 2, yy + ROW, () -> view.profile(p.uuid, p.name));
                if (one.own) {
                    long at = one.activity.at();
                    ui.button(g, x + w - 19, yy + 5, 12, 12, "✖", SocialUi.SURFACE_2, SocialUi.MUTED,
                            () -> ask(c.deleteActivity(at), done -> activities = activities.stream()
                                    .filter(a -> a.at() != at || !a.player().uuid.equals(p.uuid)).toList()));
                }
            }
            yy += ROW;
        }
        yy += 3;
        int half = (w - 16) / 2;
        ui.button(g, x + 6, yy, more ? half : w - 12, 14, ui.t("discover.refresh"), SocialUi.SURFACE_2, SocialUi.TEXT, () -> feedAt = 0);
        if (more && !activities.isEmpty()) {
            ui.button(g, x + 10 + half, yy, half, 14, ui.t("discover.feed.more"), SocialUi.SURFACE_2, SocialUi.TEXT, () -> {
                if (asking) {
                    return;
                }
                List<Activity> before = activities;
                ask(c.activities(before.get(before.size() - 1).at()), f -> {
                    List<Activity> all = new ArrayList<>(before);
                    all.addAll(f.list());
                    activities = List.copyOf(all);
                    more = f.more();
                });
            });
        }
        return yy + 17;
    }

    // ------------------------------------------------------------------ follows

    private int follows(HudGraphics g, SocialClient c, Discover d, int x, int yy, int w) {
        yy = SocialUi.section(g, ui.t("discover.following", Integer.toString(d.following().size())), x, yy);
        if (d.following().isEmpty()) {
            yy = ui.paragraph(g, ui.t("discover.following.none"), x + 6, yy, w - 12, SocialUi.MUTED) + 2;
        }
        yy = players(g, d.following(), ui.t("discover.unfollow"), p -> ui.run(c.follow(p.uuid, false), null), x, yy, w);
        yy = SocialUi.section(g, ui.t("discover.followers", Integer.toString(d.followers().size())), x, yy + 3);
        if (d.followers().isEmpty()) {
            yy = ui.paragraph(g, ui.t("discover.followers.none"), x + 6, yy, w - 12, SocialUi.MUTED) + 2;
        }
        return players(g, d.followers(), ui.t("discover.follower.remove"), p -> ui.run(c.dropFollower(p.uuid), null), x, yy, w);
    }

    private int players(HudGraphics g, List<Profile> l, String button, Consumer<Profile> action, int x, int yy, int w) {
        int bw = Math.min(90, w / 3);
        for (Profile p : l) {
            if (yy + ROW > y1 && yy < y2) {
                row(g, p, "", x, yy, w - bw - 6);
                ui.button(g, x + w - 6 - bw, yy + 5, bw, 14, button, SocialUi.SURFACE_2, SocialUi.TEXT, () -> action.accept(p));
            }
            yy += ROW;
        }
        return yy;
    }

    // ------------------------------------------------------------------ what the player shares

    private int share(HudGraphics g, SocialClient c, Discover d, int x, int yy, int w) {
        yy = ui.paragraph(g, ui.t("discover.share.hint"), x + 6, yy + 2, w - 12, SocialUi.MUTED) + 3;
        for (Privacy.Key key : Privacy.Key.OF_DISCOVER) {
            view.privacyLevel(g, c, key, x, yy, w);
            yy += LINE;
        }
        yy = SocialUi.section(g, ui.t("discover.kinds"), x, yy + 3);
        for (Activity.Kind k : Activity.Kind.values()) {
            boolean on = d.feed().contains(k);
            ui.toggle(g, kind(k), on, x, yy, w, () -> {
                Set<Activity.Kind> kinds = EnumSet.noneOf(Activity.Kind.class);
                kinds.addAll(d.feed());
                if (!kinds.remove(k)) {
                    kinds.add(k);
                }
                ui.run(c.shareActivities(kinds), null);
            });
            yy += LINE;
        }
        yy = ui.paragraph(g, ui.t("discover.kinds.hint"), x + 6, yy + 3, w - 12, SocialUi.DIM) + 3;
        yy = SocialUi.section(g, ui.t("discover.friends"), x, yy);
        ui.toggle(g, ui.t("discover.levels"), d.levels(), x, yy, w, () -> ui.run(c.showLevels(!d.levels()), null));
        yy += LINE;
        ui.toggle(g, ui.t("discover.history"), d.history(), x, yy, w, () -> ui.run(c.keepSharedServers(!d.history()), null));
        yy += LINE;
        return ui.paragraph(g, ui.t("discover.history.hint", Integer.toString(Rules.SHARED_SERVERS_MAX)), x + 6, yy + 3, w - 12, SocialUi.DIM) + 4;
    }

    private String kind(Activity.Kind k) {
        return switch (k) {
            case RANK -> ui.t("discover.kind.rank");
            case COSMETIC -> ui.t("discover.kind.cosmetic");
            case SERVER -> ui.t("discover.kind.server");
            case MILESTONE -> ui.t("discover.kind.milestone");
        };
    }

    void scrolled(double x, double y, double delta) {
        if (x >= x1 && x < x2 && y >= y1 && y < y2) {
            scroll -= delta * ROW;
        }
    }
}
