package dev.lumora.core.social;

import dev.lumora.api.render.HudGraphics;
import dev.lumora.core.hub.OsFiles;
import dev.lumora.core.theme.LumoraTheme;
import dev.lumora.social.Conv;
import dev.lumora.social.LocalNotes;
import dev.lumora.social.Rules;
import dev.lumora.social.SocialClient;
import dev.lumora.social.e2ee.Chats;
import dev.lumora.social.e2ee.DeviceKeys;
import dev.lumora.social.model.ConversationInfo;
import dev.lumora.social.model.Discover;
import dev.lumora.social.model.Folder;
import dev.lumora.social.model.Friend;
import dev.lumora.social.model.FriendMeta;
import dev.lumora.social.model.FriendWorld;
import dev.lumora.social.model.PlayTime;
import dev.lumora.social.model.PlayerCard;
import dev.lumora.social.model.Presence;
import dev.lumora.social.model.Profile;
import dev.lumora.social.model.ProfileCard;
import dev.lumora.social.model.ProfileInfo;
import dev.lumora.social.model.SharedServer;
import dev.lumora.social.model.StatusText;

import java.util.ArrayList;
import java.util.List;

/**
 * Everything about one player in a column: presence and status text, how he is sorted, note and tags (kept on this
 * computer only), what you have in common and what you can do. Players who are no friends have fewer parts.
 */
final class FriendDetails {
    private static final int LINE = 16;
    /** After a failed question to the server; doubled each time. */
    private static final long RETRY_MS = 5_000;
    private static final long RETRY_MAX_MS = 5 * 60_000;

    /** What is drawn, made again only after a change. */
    private static final class Shown {
        Friend friend;
        Profile profile;
        Presence presence;
        int color;
        /** Where he is, null for nothing to say. */
        String line;
        /** When he was online last, or null. */
        String seen;
        StatusText status;
        boolean here;
        FriendMeta meta;
        LocalNotes.Entry note;
        String conv;
        boolean muted;
        String since;
        List<Common> common;
        List<Named> folders;
        boolean blocked;
        PlayerCard.Request request;
        /** What is known about his keys, null for nothing to say. */
        DeviceKeys.Contact contact;
        /** The safety number in groups of five. */
        String number;
        String warning;
        // what the second click of a button is asked about
        String removing;
        String blocking;
        String comparing;
        String accepting;
        String keeping;
        boolean self;
        /** What the player lets me see of the profile, null for nothing. */
        ProfileCard profileCard;
        int bannerColor;
        /** Times and dates of the profile, ready to draw. */
        List<Fact> facts;
        /** The interests in words, "" for none. */
        String interests;
        List<String> badges;
        List<Fact> servers;
        boolean comparable;
        boolean following;
        boolean follower;
        /** Whether there is a button to follow the player or to end that. */
        boolean follow;
    }

    /** @param own the same of the own profile, null while nothing is compared or if there is nothing to compare */
    private record Fact(String label, String value, String own) {
    }

    /** A group both are in. */
    private record Common(String conv, String name, String icon, int color) {
    }

    private record Named(String name, int color) {
    }

    private final SocialUi ui;
    private final SocialView view;
    private final FriendActions actions;
    private final TextInput note = new TextInput(Rules.NOTE_MAX, true);
    private final TextInput tag = new TextInput(Rules.TAG_MAX);
    private String uuid;
    private String name = "";
    /** What the server told about the player, null until it answered. */
    private volatile PlayerCard card;
    // when to ask for it: again after a new login and after a failure
    private int askedLogin;
    private volatile boolean asking;
    private volatile boolean failed;
    private long askedAt;
    private long wait;
    /** The own profile as it was when the server was asked. */
    private ProfileInfo askedProfile;
    private Discover askedDiscover;
    /** The own times stand beside the ones of the player. */
    private boolean beside;
    /** Null until the server answered. */
    private ProfileCard own;
    private double scroll;
    private int x1, y1, x2, y2;
    private Shown shown;
    private int shownMade;
    private PlayerCard shownCard;

    FriendDetails(SocialUi ui, SocialView view, FriendActions actions) {
        this.ui = ui;
        this.view = view;
        this.actions = actions;
        note.enter = () -> ui.focus(null);
        note.leave = this::saveNote;
        tag.enter = this::addTag;
        tag.leave = tag::clear;
    }

    void show(String player, String playerName) {
        if (player.equals(uuid)) {
            return;
        }
        if (ui.focused(note) || ui.focused(tag)) {
            ui.focus(null); // saves what was written about the one before
        }
        uuid = player;
        name = playerName;
        scroll = 0;
        card = null;
        shown = null;
        beside = false;
        own = null;
        askedLogin = 0;
        asking = false;
        failed = false;
        wait = RETRY_MS;
    }

    /** Asks the server about the player, once per login and once more after a while if that failed. */
    private void ask(SocialClient c) {
        long now = System.currentTimeMillis();
        if (uuid.equals(c.self().uuid) && c.profile() != askedProfile) {
            askedProfile = c.profile();
            askedLogin = 0;
        }
        if (c.discover() != askedDiscover) { // levels, shared servers and follows are part of the card
            askedDiscover = c.discover();
            askedLogin = 0;
        }
        if (asking || askedLogin == c.logins() && !(failed && now - askedAt >= wait) || c.status() != SocialClient.Status.ONLINE) {
            return;
        }
        if (askedLogin != c.logins()) {
            wait = RETRY_MS;
        } else {
            wait = Math.min(RETRY_MAX_MS, wait * 2);
        }
        askedLogin = c.logins();
        askedAt = now;
        asking = true;
        failed = false;
        String player = uuid;
        if (c.keys() != null && (c.friend(player) != null || c.circles().values().stream().anyMatch(x -> x.member(player) != null))) {
            c.keys().look(player);
        }
        c.playerCard(player).whenComplete((got, e) -> {
            if (!player.equals(uuid)) {
                return;
            }
            if (e == null) {
                card = got;
            } else {
                failed = true; // the friend data is enough until then
            }
            asking = false;
        });
    }

    /** Only what was typed: opening a note to read it changes nothing. */
    private void saveNote() {
        LocalNotes n = ui.social.notes();
        if (n != null && uuid != null && note.edited) {
            n.setNote(uuid, note.value());
            ui.social.saveNotes();
        }
        note.clear();
    }

    private void addTag() {
        LocalNotes n = ui.social.notes();
        String t = tag.value().strip();
        if (n != null && !t.isEmpty()) {
            List<String> tags = new ArrayList<>(n.view().friend(uuid).tags());
            tags.add(t);
            n.setTags(uuid, tags);
            ui.social.saveNotes();
        }
        tag.clear();
    }

    private void removeTag(String t) {
        LocalNotes n = ui.social.notes();
        List<String> tags = new ArrayList<>(n.view().friend(uuid).tags());
        tags.remove(t);
        n.setTags(uuid, tags);
        ui.social.saveNotes();
    }

    private Shown make(SocialClient c, PlayerCard k) {
        Shown s = new Shown();
        long now = System.currentTimeMillis();
        String player = uuid;
        Friend f = c.friend(player);
        s.friend = f;
        s.profile = f != null ? f.profile : k != null && k.name != null && !k.name.isEmpty() ? new Profile(player, k.name, k.rank)
                : new Profile(player, name);
        s.presence = f != null ? f.presence : k != null && k.presence != null ? k.presence : Presence.OFFLINE;
        s.color = SocialUi.presenceColor(s.presence);
        s.line = f != null || s.presence.online() ? ui.presenceText(s.presence) : null;
        long seen = f != null ? f.lastSeen : k != null ? k.lastSeen : 0;
        s.seen = !s.presence.online() && seen > 0 ? ui.t("presence.seen", ui.ago(seen, now)) : null;
        StatusText t = f != null ? f.statusText : k != null ? k.statusText : null;
        s.status = t != null && t.visible(now) ? t : null;
        s.here = ui.social.serverPlayers().contains(player);
        s.blocked = c.isBlocked(player);
        s.request = request(c);
        s.removing = "unfriend:" + player;
        s.blocking = "block:" + player;
        s.contact = c.keys() == null ? null : c.keys().contact(player);
        if (s.contact != null) {
            s.number = groups(s.contact.number());
            // another number is another question
            s.comparing = "compare:" + player + s.number;
            s.accepting = "accept:" + player + s.number;
            s.keeping = "keep:" + player + s.number;
            s.warning = warning(s.contact, s.profile.name);
        }
        profile(s, k, now);
        Discover d = c.discover();
        if (d != null && !s.self) {
            s.following = d.follows(player);
            s.follower = d.followers().stream().anyMatch(x -> x.uuid.equals(player));
            s.follow = f == null && !s.blocked && (s.following || k != null && k.follow.offered());
        }
        if (f == null) {
            return s;
        }
        s.meta = c.metas().of(player);
        s.note = ui.notes.friend(player);
        s.conv = Conv.dm(c.self().uuid, player);
        ConversationInfo ci = c.conversation(s.conv);
        s.muted = ci != null && ci.muted;
        s.since = ui.date(f.since);
        s.common = new ArrayList<>();
        c.circles().values().stream().filter(x -> x.member(player) != null).forEach(x -> {
            Chats.Chat chat = c.chats() == null ? null : c.chats().chat(x.id());
            s.common.add(new Common(x.conv(), ui.groupName(chat), chat == null ? "flag" : chat.icon(), chat == null ? Rules.COLORS.get(2) : chat.color()));
        });
        s.common.sort((a, b) -> a.name.compareToIgnoreCase(b.name));
        c.groups().stream().filter(gr -> gr.member(player) != null).forEach(gr -> s.common.add(new Common(gr.conv(), gr.name, gr.icon, gr.color)));
        s.folders = new ArrayList<>();
        for (int id : s.meta.folders) {
            Folder folder = c.metas().folder(id);
            if (folder != null) {
                s.folders.add(new Named(actions.folderName(id), folder.color == 0 ? SocialUi.MUTED : 0xFF000000 | folder.color));
            }
        }
        return s;
    }

    private void profile(Shown s, PlayerCard k, long now) {
        s.self = uuid.equals(ui.social.client().self().uuid);
        ProfileCard p = k == null ? null : k.profile;
        s.profileCard = p;
        s.bannerColor = p == null || p.info().color() == 0 ? Rules.nameColor(uuid) & 0xFFFFFF : p.info().color();
        s.facts = new ArrayList<>();
        s.servers = new ArrayList<>();
        s.badges = new ArrayList<>();
        s.interests = "";
        if (p == null) {
            return;
        }
        s.interests = String.join(" · ", p.info().interests().stream().map(ui::interest).toList());
        ProfileCard me = beside ? own : null;
        if (p.playing() > 0) {
            s.facts.add(new Fact(ui.t("profile.playing"), ui.span(Math.max(0, now - p.playing()) / 60_000), null));
        }
        if (p.total() >= 0) {
            s.facts.add(new Fact(ui.t("profile.total"), ui.span(p.total()), me == null || me.total() < 0 ? null : ui.span(me.total())));
        }
        if (p.together() > 0) {
            s.facts.add(new Fact(ui.t("profile.together"), ui.span(p.together()), null));
        }
        if (p.stats() != null) {
            PlayTime mine = me == null ? null : me.stats();
            s.facts.add(new Fact(ui.t("profile.multiplayer"), ui.span(p.stats().multiplayer()), mine == null ? null : ui.span(mine.multiplayer())));
            s.facts.add(new Fact(ui.t("profile.sessions"), Integer.toString(p.stats().sessions()),
                    mine == null ? null : Integer.toString(mine.sessions())));
            s.facts.add(new Fact(ui.t("profile.longest"), ui.span(p.stats().longest()), mine == null ? null : ui.span(mine.longest())));
        }
        if (p.joined() > 0) {
            s.facts.add(new Fact(ui.t("profile.joined"), ui.date(p.joined()), me == null || me.joined() <= 0 ? null : ui.date(me.joined())));
        }
        s.comparable = !s.self && (p.total() >= 0 || p.stats() != null || p.joined() > 0);
        if (p.friendship() != null) {
            for (String b : p.friendship().badges()) {
                String n = b.substring(b.indexOf('_') + 1);
                s.badges.add(b.startsWith("days_") ? ui.t("friendship.days", n) : ui.t("friendship.hours", n));
            }
        }
        for (SharedServer one : p.shared()) {
            s.servers.add(new Fact(one.address(), ui.span(one.minutes()), null));
        }
    }

    /** Puts the own times beside the ones of the player, or takes them away. */
    private void compare(SocialClient c) {
        beside = !beside;
        shown = null;
        if (!beside) {
            return;
        }
        String player = uuid;
        c.playerCard(c.self().uuid).whenComplete((got, e) -> ui.social.onClient(() -> {
            if (!player.equals(uuid)) {
                return;
            }
            if (e != null) {
                beside = false;
                ui.toastFailure(e);
            } else {
                own = got.profile;
            }
            shown = null;
        }));
    }

    /** What the player wrote, where else to find him, and the times. */
    private int profile(HudGraphics g, Shown d, int x, int yy, int w) {
        ProfileCard p = d.profileCard;
        if (p == null) {
            return yy;
        }
        ProfileInfo info = p.info();
        if (!info.about().isEmpty()) {
            yy = SocialUi.section(g, ui.t("profile.about"), x, yy);
            yy = ui.paragraph(g, info.about(), x + 6, yy, w - 12, SocialUi.TEXT) + 2;
        }
        if (!d.interests.isEmpty()) {
            yy = SocialUi.section(g, ui.t("profile.interests"), x, yy);
            yy = ui.paragraph(g, d.interests, x + 6, yy, w - 12, SocialUi.TEXT) + 2;
        }
        if (!info.links().isEmpty()) {
            yy = SocialUi.section(g, ui.t("profile.links"), x, yy);
            for (ProfileInfo.Link l : info.links()) {
                boolean over = ui.over(x + 2, yy - 1, w - 4, 10);
                ui.small(g, ProfilePane.name(l.service()), x + 6, yy + 1, 48, SocialUi.MUTED);
                ui.small(g, l.name(), x + 56, yy + 1, w - 62, over ? LumoraTheme.accentHover() : SocialUi.TEXT);
                ui.hit(x + 2, yy - 1, x + w - 2, yy + 9, () -> link(l));
                yy += 10;
            }
            yy = ui.paragraph(g, ui.t("profile.links.unchecked"), x + 6, yy + 1, w - 12, SocialUi.DIM) + 2;
        }
        if (!info.servers().isEmpty()) {
            yy = SocialUi.section(g, ui.t("profile.servers"), x, yy);
            for (String s : info.servers()) {
                boolean over = ui.over(x + 2, yy - 1, w - 4, 10);
                ui.small(g, s, x + 6, yy + 1, w - 12, over ? LumoraTheme.accentHover() : SocialUi.TEXT);
                ui.hit(x + 2, yy - 1, x + w - 2, yy + 9, () -> {
                    view.copy(s);
                    ui.toast(ui.t("profile.server.copied"));
                });
                yy += 10;
            }
        }
        if (!d.facts.isEmpty()) {
            yy = SocialUi.section(g, ui.t("profile.facts"), x, yy);
            if (beside) {
                int part = (w - 20) / 3;
                ui.small(g, d.profile.name, x + 10 + part, yy + 1, part, SocialUi.DIM);
                ui.small(g, ui.t("profile.compare.you"), x + 14 + 2 * part, yy + 1, part, SocialUi.DIM);
                yy += 10;
            }
            yy = facts(g, d.facts, beside, x, yy, w);
            if (d.comparable) {
                ui.button(g, x + 6, yy + 2, w - 12, 13, beside ? ui.t("profile.compare.end") : ui.t("profile.compare"), SocialUi.SURFACE_2,
                        SocialUi.TEXT, () -> compare(ui.social.client()));
                yy += 18;
            }
        }
        if (p.friendship() != null) {
            yy = SocialUi.section(g, ui.t("friendship"), x, yy);
            int half = (w - 16) / 2;
            ui.small(g, ui.t("friendship.level", Integer.toString(p.friendship().level())), x + 6, yy + 1, half, SocialUi.TEXT);
            g.roundedRect(x + 10 + half, yy + 2, half, 4, 2, SocialUi.SURFACE_2);
            int full = half * p.friendship().percent() / 100;
            if (full > 0) {
                g.roundedRect(x + 10 + half, yy + 2, Math.max(4, full), 4, 2, LumoraTheme.accent());
            }
            yy += 11;
            for (String b : d.badges) {
                ui.small(g, b, x + 6, yy + 1, w - 12, SocialUi.MUTED);
                yy += 10;
            }
        }
        if (!d.servers.isEmpty()) {
            yy = SocialUi.section(g, ui.t("friendship.servers"), x, yy);
            yy = facts(g, d.servers, false, x, yy, w);
        }
        return yy + 2;
    }

    private int facts(HudGraphics g, List<Fact> facts, boolean three, int x, int yy, int w) {
        int part = three ? (w - 20) / 3 : (w - 16) / 2;
        for (Fact f : facts) {
            ui.small(g, f.label, x + 6, yy + 1, part, SocialUi.MUTED);
            ui.small(g, f.value, x + 10 + part, yy + 1, part, SocialUi.TEXT);
            if (three && f.own != null) {
                ui.small(g, f.own, x + 14 + 2 * part, yy + 1, part, LumoraTheme.accentHover());
            }
            yy += 10;
        }
        return yy;
    }

    /** Asks before the page is opened; a name without a page is copied. */
    private void link(ProfileInfo.Link l) {
        String page = l.page();
        if (page == null) {
            view.copy(l.name());
            ui.toast(ui.t("profile.name.copied"));
        } else {
            actions.ask(ui.t("profile.link.ask", page), () -> OsFiles.openPage(page));
        }
    }

    /** Three lines of four groups, as both players read them to each other. */
    static String groups(String number) {
        StringBuilder s = new StringBuilder();
        for (int i = 0; i < number.length(); i += 5) {
            s.append(i == 0 ? "" : i % 20 == 0 ? "\n" : " ").append(number, i, Math.min(number.length(), i + 5));
        }
        return s.toString();
    }

    private String warning(DeviceKeys.Contact k, String name) {
        return switch (k.trust()) {
            case CHANGED -> ui.t("friend.keys.changed", name) + (k.wasVerified() ? " " + ui.t("friend.keys.changed.verified") : "");
            case BACK -> ui.t("friend.keys.back", name) + (k.wasVerified() ? " " + ui.t("friend.keys.changed.verified") : "");
            case MISSING -> ui.t("friend.keys.missing", name);
            case ROLLBACK -> ui.t("friend.keys.rollback", name);
            case INVALID -> ui.t("friend.keys.invalid", name);
            default -> null;
        };
    }

    void render(HudGraphics g, SocialClient c, int x, int y, int w, int h, boolean chatButton) {
        ask(c);
        x1 = x;
        y1 = y;
        x2 = x + w;
        y2 = y + h;
        PlayerCard k = card;
        if (shown == null || shownMade != ui.state() || shownCard != k) {
            shownMade = ui.state();
            shownCard = k;
            shown = make(c, k);
        }
        Shown d = shown;
        Friend f = d.friend;
        Profile p = d.profile;
        ui.clip(g, x, y, x + w, y + h);
        int yy = y - (int) scroll;
        int start = yy;
        Banners.draw(g, d.profileCard == null ? "" : d.profileCard.info().banner(), d.bannerColor, x, yy, w, 18);
        g.roundedRect(x + 6, yy + 6, 26, 26, 3, SocialUi.SURFACE);
        Faces.draw(g, uuid, p.name, x + 7, yy + 7, 24);
        ui.name(g, p, x + 36, yy + 21, w - 40, SocialUi.TEXT);
        yy += 35;
        if (d.line != null) {
            g.fill(x + 6, yy + 2, x + 9, yy + 5, d.color);
            ui.small(g, d.line, x + 12, yy + 1, w - 18, d.color);
            yy += 10;
        }
        if (d.seen != null) {
            ui.small(g, d.seen, x + 6, yy + 1, w - 12, SocialUi.MUTED);
            yy += 10;
        }
        StatusText s = d.status;
        if (s != null) {
            int tx = x + 6;
            if (ui.emoji(g, s.emoji, tx, yy, 10)) {
                tx += 13;
            }
            yy = Math.max(s.emoji.isEmpty() ? yy : yy + 10, ui.paragraph(g, s.text, tx, yy + 2, x + w - 6 - tx, SocialUi.TEXT)) + 2;
        }
        if (d.here) {
            ui.small(g, ui.t("friend.here"), x + 6, yy + 1, w - 12, SocialUi.MUTED);
            yy += 10;
        }
        yy += 2;
        if (d.self) {
            yy = ui.paragraph(g, ui.t("profile.self"), x + 6, yy, w - 12, SocialUi.MUTED) + 2;
        } else {
            yy = f != null ? friend(g, c, d, x, yy, w, chatButton) : stranger(g, c, k, d, x, yy, w);
        }
        yy = profile(g, d, x, yy, w);
        if (!d.self && k != null && !k.mutual.isEmpty()) {
            yy = SocialUi.section(g, ui.t("friend.mutual"), x, yy);
            for (Profile m : k.mutual) {
                if (yy <= y2 && yy + LINE >= y1) {
                    Faces.draw(g, m.uuid, m.name, x + 6, yy + 1, 12);
                    ui.name(g, m, x + 22, yy + 3, w - 28, SocialUi.TEXT);
                }
                yy += LINE;
            }
        }
        yy = foot(g, c, d, x, yy + 4, w);
        int content = yy - start + 4;
        ui.unclip(g);
        scroll = Math.max(0, Math.min(Math.max(0, content - h), scroll));
    }

    private int friend(HudGraphics g, SocialClient c, Shown d, int x, int yy, int w, boolean chatButton) {
        String player = uuid;
        Friend f = d.friend;
        int half = (w - 16) / 2;
        boolean party = f.presence.online();
        if (chatButton) {
            ui.button(g, x + 6, yy, party ? half : w - 12, 14, ui.t("friend.message"), LumoraTheme.accent(), 0xFF070B14,
                    () -> view.chat(player));
        }
        if (party) {
            int bx = chatButton ? x + 10 + half : x + 6;
            ui.button(g, bx, yy, x + w - 6 - bx, 14, ui.t("friend.party"), SocialUi.SURFACE_2, SocialUi.TEXT,
                    () -> actions.invite(player, f.profile.name));
        }
        if (chatButton || party) {
            yy += 18;
        }
        FriendWorld world = actions.world(player);
        if (world != null) {
            ui.button(g, x + 6, yy, w - 12, 14, ui.t("friend.world.join"), SocialUi.OK, 0xFF070B14, () -> actions.join(player, world));
            yy += 18;
        }
        if (actions.canInviteToWorld(f)) {
            ui.button(g, x + 6, yy, w - 12, 14, ui.t("friend.world.invite"), SocialUi.SURFACE_2, SocialUi.TEXT,
                    () -> actions.inviteToWorld(player, f.profile.name));
            yy += 18;
        }
        if (d.warning != null) { // nobody has to scroll to a warning
            yy = keys(g, c, d, x, yy, w);
        }
        if (c.can("friend.meta")) {
            yy = sorting(g, c, d, x, yy, w);
        }
        if (ui.social.notes() != null) {
            yy = notes(g, d.note, x, yy, w);
        }
        String conv = d.conv;
        boolean muted = d.muted;
        yy = SocialUi.section(g, ui.t("info.notifications"), x, yy);
        ui.button(g, x + 6, yy, w - 12, 13, muted ? ui.t("info.notifications.off") : ui.t("info.notifications.on"),
                muted ? SocialUi.SURFACE_2 : SocialUi.SELECTED, muted ? SocialUi.WARN : SocialUi.TEXT,
                        () -> ui.run(c.setMuted(conv, !muted), null));
        yy += 17;
        yy = SocialUi.section(g, ui.t("info.friend.since"), x, yy);
        SocialUi.small(g, d.since, x + 6, yy, SocialUi.TEXT);
        yy += 11;
        if (!d.common.isEmpty()) {
            yy = SocialUi.section(g, ui.t("info.friend.groups"), x, yy);
            for (Common gr : d.common) {
                SocialUi.groupTile(g, gr.icon, gr.color, x + 6, yy, 14);
                ui.text(g, gr.name, x + 24, yy + 3, w - 30, SocialUi.TEXT);
                ui.hit(x + 2, yy, x + w - 2, yy + 16, () -> view.select(gr.conv));
                yy += 17;
            }
        }
        return d.contact != null && d.warning == null ? keys(g, c, d, x, yy, w) : yy;
    }

    /** The safety number, whether it was compared, and what is wrong with the keys of the friend. */
    private int keys(HudGraphics g, SocialClient c, Shown d, int x, int yy, int w) {
        String player = uuid;
        DeviceKeys.Contact k = d.contact;
        yy = SocialUi.section(g, ui.t("friend.keys"), x, yy);
        if (d.warning != null) {
            yy = ui.paragraph(g, d.warning, x + 6, yy, w - 12, SocialUi.WARN) + 3;
        }
        if (d.number.isEmpty()) {
            return d.warning != null ? yy : ui.paragraph(g, k.trust() == DeviceKeys.Trust.NONE ? ui.t("friend.keys.none")
                    : ui.t("friend.keys.own_missing"), x + 6, yy, w - 12, SocialUi.MUTED) + 2;
        }
        if (k.trust() == DeviceKeys.Trust.BACK) { // its number is the one of the identity in between: nothing to compare
            yy = decide(g, c, d, true, x, yy, w);
            yy = decide(g, c, d, false, x, yy, w);
            return ui.paragraph(g, ui.t("friend.keys.chat"), x + 6, yy, w - 12, SocialUi.DIM) + 2;
        }
        yy = ui.paragraph(g, d.number, x + 6, yy, w - 12, SocialUi.TEXT) + 3;
        if (k.verified()) {
            yy = ui.paragraph(g, ui.t("friend.keys.verified"), x + 6, yy, w - 12, SocialUi.OK) + 3;
            ui.button(g, x + 6, yy, w - 12, 13, ui.t("friend.keys.forget"), SocialUi.SURFACE_2, SocialUi.TEXT,
                    () -> ui.run(c.keys().verify(player, k.number(), false), null));
            yy += 16;
        } else {
            yy = ui.paragraph(g, ui.t("friend.keys.hint"), x + 6, yy, w - 12, SocialUi.MUTED) + 3;
            ui.sure(g, x + 6, yy, w - 12, 13, d.comparing, ui.t("friend.keys.compare"), ui.t("friend.keys.compare.sure"),
                    false, () -> ui.run(c.keys().verify(player, k.number(), true), ui.t("friend.keys.compared")));
            yy += 16;
            if (k.trust() == DeviceKeys.Trust.CHANGED) {
                yy = decide(g, c, d, false, x, yy, w);
                yy = decide(g, c, d, true, x, yy, w);
            }
        }
        return ui.paragraph(g, ui.t("friend.keys.chat"), x + 6, yy, w - 12, SocialUi.DIM) + 2;
    }

    /** The button to stay with the known identity ({@code keep}) or to take the new one without comparing. */
    private int decide(HudGraphics g, SocialClient c, Shown d, boolean keep, int x, int yy, int w) {
        String player = uuid;
        String number = d.contact.number();
        if (keep) {
            ui.sure(g, x + 6, yy, w - 12, 13, d.keeping, ui.t("friend.keys.keep"), ui.t("friend.keys.keep.sure"),
                    d.contact.trust() == DeviceKeys.Trust.BACK, () -> ui.run(c.keys().keep(player, number), null));
        } else {
            ui.sure(g, x + 6, yy, w - 12, 13, d.accepting, ui.t("friend.keys.accept"), ui.t("friend.keys.accept.sure"),
                    false, () -> ui.run(c.keys().accept(player, number), null));
        }
        return yy + 16;
    }

    /** Favorite, pinned, color and folders. */
    private int sorting(HudGraphics g, SocialClient c, Shown d, int x, int yy, int w) {
        String player = uuid;
        FriendMeta m = d.meta;
        int half = (w - 16) / 2;
        ui.button(g, x + 6, yy, half, 13, m.favorite ? ui.t("friend.favorite.remove") : ui.t("friend.favorite.add"),
                m.favorite ? SocialUi.SELECTED : SocialUi.SURFACE_2, SocialUi.TEXT, () -> actions.favorite(player));
        ui.button(g, x + 10 + half, yy, half, 13, m.pinned ? ui.t("friend.pin.remove") : ui.t("friend.pin.add"),
                m.pinned ? SocialUi.SELECTED : SocialUi.SURFACE_2, SocialUi.TEXT, () -> actions.pin(player));
        yy += 16;
        int size = Math.min(12, (w - 12) / (Rules.COLORS.size() + 1) - 1);
        int cx = x + 6;
        for (int i = -1; i < Rules.COLORS.size(); i++, cx += size + 1) {
            int rgb = i < 0 ? 0 : Rules.COLORS.get(i);
            g.roundedRect(cx, yy, size, size, 2, m.color == rgb ? SocialUi.TEXT : ui.over(cx, yy, size, size) ? SocialUi.MUTED
                    : SocialUi.BORDER);
            g.roundedRect(cx + 1, yy + 1, size - 2, size - 2, 2, rgb == 0 ? SocialUi.SURFACE : 0xFF000000 | rgb);
            ui.hit(cx, yy, cx + size, yy + size, () -> actions.color(player, rgb));
        }
        yy += size + 3;
        if (c.metas().folders.isEmpty()) {
            return yy;
        }
        yy = SocialUi.section(g, ui.t("info.folders"), x, yy);
        for (Named f : d.folders) {
            g.roundedRect(x + 6, yy + 2, 4, 4, 2, f.color);
            ui.small(g, f.name, x + 13, yy + 1, w - 20, SocialUi.TEXT);
            yy += 9;
        }
        ui.button(g, x + 6, yy + 1, w - 12, 13, ui.t("friend.folders.choose"), SocialUi.SURFACE_2, SocialUi.TEXT,
                () -> actions.folderMenu(player, name));
        return yy + 17;
    }

    private int notes(HudGraphics g, LocalNotes.Entry e, int x, int yy, int w) {
        yy = SocialUi.section(g, ui.t("friend.note"), x, yy);
        if (ui.focused(note)) {
            ui.field(g, note, x + 6, yy, w - 12, 15, "");
            yy += 17;
            yy = ui.paragraph(g, note.value(), x + 6, yy + 1, w - 12, SocialUi.TEXT) + 2;
        } else {
            int top = yy;
            yy = ui.paragraph(g, e.note().isEmpty() ? ui.t("friend.note.none") : e.note(), x + 6, yy, w - 12, e.note().isEmpty()
                    ? SocialUi.DIM : SocialUi.TEXT) + 2;
            ui.hit(x + 2, top - 2, x + w - 2, yy, () -> {
                note.set(e.note());
                ui.focus(note);
            });
        }
        yy = SocialUi.section(g, ui.t("friend.tags"), x, yy);
        int cx = x + 6;
        for (String t : e.tags()) {
            SocialUi.Cut cut = ui.cut(g, t, w - 24, true);
            int tw = cut.smallWidth() + 13;
            if (cx > x + 6 && cx + tw > x + w - 6) {
                cx = x + 6;
                yy += 12;
            }
            boolean over = ui.over(cx, yy, tw, 10);
            g.roundedRect(cx, yy, tw, 10, 3, over ? SocialUi.SELECTED : SocialUi.SURFACE_2);
            SocialUi.small(g, cut.text, cx + 4, yy + 2, SocialUi.TEXT);
            SocialUi.small(g, "✖", cx + tw - 8, yy + 2, over ? SocialUi.FAIL : SocialUi.DIM);
            ui.hit(cx, yy, cx + tw, yy + 10, () -> removeTag(t));
            cx += tw + 3;
        }
        if (!e.tags().isEmpty()) {
            yy += 13;
        }
        if (e.tags().size() < Rules.TAGS_MAX) {
            ui.field(g, tag, x + 6, yy, w - 12, 14, ui.t("friend.tag.add"));
            yy += 17;
        }
        return ui.paragraph(g, ui.t("friend.note.local"), x + 6, yy, w - 12, SocialUi.DIM) + 2;
    }

    private int stranger(HudGraphics g, SocialClient c, PlayerCard k, Shown d, int x, int yy, int w) {
        String player = uuid;
        Profile p = d.profile;
        if (d.blocked) {
            yy = ui.paragraph(g, ui.t("friend.is_blocked"), x + 6, yy, w - 12, SocialUi.MUTED) + 3;
            ui.button(g, x + 6, yy, w - 12, 13, ui.t("friend.unblock"), SocialUi.SURFACE_2, SocialUi.TEXT,
                    () -> ui.run(c.unblock(player), null));
            return yy + 17;
        }
        if (d.warning != null) { // a member of a group; nothing is sent there until this is decided
            yy = keys(g, c, d, x, yy, w);
        }
        PlayerCard.Request request = d.request;
        yy = ui.paragraph(g, k != null && !k.lumora && request == PlayerCard.Request.NONE ? ui.t("menu.reason.no_lumora")
                : ui.t("info.friend.none"),
                x + 6, yy, w - 12, SocialUi.MUTED) + 3;
        if (d.follower) {
            yy = ui.paragraph(g, ui.t("follow.follows_you"), x + 6, yy, w - 12, SocialUi.MUTED) + 3;
        }
        if (d.follow) {
            boolean on = !d.following;
            ui.button(g, x + 6, yy, w - 12, 13, on ? ui.t("follow") : ui.t("discover.unfollow"), SocialUi.SURFACE_2, SocialUi.TEXT,
                    () -> ui.run(c.follow(player, on), null));
            yy += 16;
        }
        switch (request) {
            case INCOMING -> ui.button(g, x + 6, yy, w - 12, 13, ui.t("menu.friend.accept"), SocialUi.SELECTED, SocialUi.TEXT,
                    () -> ui.run(c.acceptFriend(player), null));
            case OUTGOING -> ui.button(g, x + 6, yy, w - 12, 13, ui.t("request.cancel"), SocialUi.SURFACE_2, SocialUi.TEXT,
                    () -> ui.run(c.declineFriend(player), null));
            default -> {
                if (!Rules.validName(p.name)) {
                    return yy;
                }
                ui.button(g, x + 6, yy, w - 12, 13, ui.t("menu.friend.add"), SocialUi.SELECTED, SocialUi.TEXT,
                        () -> ui.run(c.addFriend(p.name), ui.t("request.sent", p.name)));
            }
        }
        return yy + 17;
    }

    private PlayerCard.Request request(SocialClient c) {
        for (var r : c.requests()) {
            if (r.profile.uuid.equals(uuid)) {
                return r.incoming ? PlayerCard.Request.INCOMING : PlayerCard.Request.OUTGOING;
            }
        }
        return PlayerCard.Request.NONE;
    }

    /** What ends or limits the contact. */
    private int foot(HudGraphics g, SocialClient c, Shown d, int x, int yy, int w) {
        String player = uuid;
        Profile p = d.profile;
        if (Rules.validName(p.name)) {
            ui.button(g, x + 6, yy, w - 12, 13, ui.t("profile.link.copy"), SocialUi.SURFACE_2, SocialUi.TEXT, () -> actions.copyLink(p));
            yy += 16;
        }
        if (d.self) {
            return yy;
        }
        if (c.privacy() != null) {
            ui.button(g, x + 6, yy, w - 12, 13, ui.t("privacy.for_player"), SocialUi.SURFACE_2, SocialUi.TEXT,
                    () -> actions.privacyMenu(player, p.name));
            yy += 16;
        }
        if (c.can("report")) {
            ui.button(g, x + 6, yy, w - 12, 13, ui.t("report"), SocialUi.SURFACE_2, SocialUi.TEXT, () -> view.report(player, p.name));
            yy += 16;
        }
        if (d.friend != null) {
            ui.danger(g, x + 6, yy, w - 12, 13, d.removing, ui.t("friend.remove"), ui.t("info.friend.remove.confirm"),
                    () -> ui.run(c.removeFriend(player), ui.t("removed", p.name)));
            yy += 16;
        }
        if (!d.blocked) {
            ui.danger(g, x + 6, yy, w - 12, 13, d.blocking, ui.t("friend.block"), ui.t("friend.block.sure"),
                    () -> actions.block(player, p.name));
            yy += 16;
        }
        return yy;
    }

    boolean scrolled(double x, double y, double delta) {
        if (x < x1 || x >= x2 || y < y1 || y >= y2) {
            return false;
        }
        scroll -= delta * 18;
        return true;
    }
}
