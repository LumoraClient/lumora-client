package dev.lumora.core.social;

import dev.lumora.api.render.HudGraphics;
import dev.lumora.core.theme.LumoraTheme;
import dev.lumora.social.Conv;
import dev.lumora.social.LocalNotes;
import dev.lumora.social.Rules;
import dev.lumora.social.SocialClient;
import dev.lumora.social.model.ConversationInfo;
import dev.lumora.social.model.Folder;
import dev.lumora.social.model.Friend;
import dev.lumora.social.model.FriendMeta;
import dev.lumora.social.model.Group;
import dev.lumora.social.model.PlayerCard;
import dev.lumora.social.model.Presence;
import dev.lumora.social.model.Profile;
import dev.lumora.social.model.StatusText;

import java.util.ArrayList;
import java.util.List;

/**
 * Everything about one player in a column: presence and status text, how he is sorted, note and tags (kept on this
 * computer only), what you have in common and what you can do. Players who are no friends have fewer parts.
 */
final class FriendDetails {
    private static final int LINE = 16;

    private final SocialUi ui;
    private final SocialView view;
    private final FriendActions actions;
    private final TextInput note = new TextInput(Rules.NOTE_MAX);
    private final TextInput tag = new TextInput(Rules.TAG_MAX);
    private String uuid;
    private String name = "";
    /** What the server told about the player, null until it answered. */
    private volatile PlayerCard card;
    private double scroll;
    private int x1, y1, x2, y2;
    // groups with this player, looked up again only after a change
    private long groupsRevision = -1;
    private List<Group> common = List.of();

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
        groupsRevision = -1;
        SocialClient c = ui.social.client();
        if (c.status() == SocialClient.Status.ONLINE) {
            c.playerCard(player).thenAccept(got -> {
                if (player.equals(uuid)) {
                    card = got;
                }
            }).exceptionally(e -> null); // the friend data is enough
        }
    }

    private void saveNote() {
        LocalNotes n = ui.social.notes();
        if (n != null && uuid != null && !note.value().equals(n.view().friend(uuid).note())) {
            n.setNote(uuid, note.value());
            ui.social.saveNotes();
        }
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

    void render(HudGraphics g, SocialClient c, int x, int y, int w, int h, boolean chatButton) {
        x1 = x;
        y1 = y;
        x2 = x + w;
        y2 = y + h;
        Friend f = c.friend(uuid);
        PlayerCard k = card;
        Profile p = f != null ? f.profile : k != null && k.name != null && !k.name.isEmpty() ? new Profile(uuid, k.name, k.rank)
                : new Profile(uuid, name);
        Presence presence = f != null ? f.presence : k != null && k.presence != null ? k.presence : Presence.OFFLINE;
        ui.clip(g, x, y, x + w, y + h);
        int yy = y - (int) scroll;
        int start = yy;
        g.fill(x, yy, x + w, yy + 18, (0xAA << 24) | Rules.nameColor(uuid));
        g.roundedRect(x + 6, yy + 6, 26, 26, 3, SocialUi.SURFACE);
        Faces.draw(g, uuid, p.name, x + 7, yy + 7, 24);
        SocialUi.name(g, p, "", x + 36, yy + 21, w - 40, SocialUi.TEXT);
        yy += 35;
        int pc = SocialUi.presenceColor(presence);
        long now = System.currentTimeMillis();
        if (f != null || presence.online()) {
            g.fill(x + 6, yy + 2, x + 9, yy + 5, pc);
            SocialUi.small(g, SocialUi.fit(g, ui.presenceText(presence), w - 18, true), x + 12, yy + 1, pc);
            yy += 10;
        }
        long seen = f != null ? f.lastSeen : k != null ? k.lastSeen : 0;
        if (!presence.online() && seen > 0) {
            SocialUi.small(g, SocialUi.fit(g, ui.t("presence.seen", ui.ago(seen, now)), w - 12, true), x + 6, yy + 1, SocialUi.MUTED);
            yy += 10;
        }
        StatusText s = f != null ? f.statusText : k != null ? k.statusText : null;
        if (s != null && s.visible(now)) {
            int tx = x + 6;
            if (ui.emoji(g, s.emoji, tx, yy, 10)) {
                tx += 13;
            }
            yy = Math.max(s.emoji.isEmpty() ? yy : yy + 10, ui.paragraph(g, s.text, tx, yy + 2, x + w - 6 - tx, SocialUi.TEXT)) + 2;
        }
        if (ui.social.serverPlayers().contains(uuid)) {
            SocialUi.small(g, SocialUi.fit(g, ui.t("friend.here"), w - 12, true), x + 6, yy + 1, SocialUi.MUTED);
            yy += 10;
        }
        yy += 2;
        yy = f != null ? friend(g, c, f, x, yy, w, chatButton) : stranger(g, c, k, p, x, yy, w);
        if (k != null && !k.mutual.isEmpty()) {
            yy = SocialUi.section(g, ui.t("friend.mutual"), x, yy);
            for (Profile m : k.mutual) {
                if (yy > y2) {
                    yy += LINE * (k.mutual.size() - k.mutual.indexOf(m));
                    break;
                }
                Faces.draw(g, m.uuid, m.name, x + 6, yy + 1, 12);
                SocialUi.name(g, m, "", x + 22, yy + 3, w - 28, SocialUi.TEXT);
                yy += LINE;
            }
        }
        yy = foot(g, c, f, p, x, yy + 4, w);
        int content = yy - start + 4;
        ui.unclip(g);
        scroll = Math.max(0, Math.min(Math.max(0, content - h), scroll));
    }

    private int friend(HudGraphics g, SocialClient c, Friend f, int x, int yy, int w, boolean chatButton) {
        String player = uuid;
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
        if (c.can("friend.meta")) {
            yy = sorting(g, c, x, yy, w);
        }
        LocalNotes n = ui.social.notes();
        if (n != null) {
            yy = notes(g, n.view().friend(player), x, yy, w);
        }
        String conv = Conv.dm(c.self().uuid, player);
        ConversationInfo ci = c.conversation(conv);
        boolean muted = ci != null && ci.muted;
        yy = SocialUi.section(g, ui.t("info.notifications"), x, yy);
        ui.button(g, x + 6, yy, w - 12, 13, muted ? ui.t("info.notifications.off") : ui.t("info.notifications.on"),
                muted ? SocialUi.SURFACE_2 : SocialUi.SELECTED, muted ? SocialUi.WARN : SocialUi.TEXT,
                        () -> ui.run(c.setMuted(conv, !muted), null));
        yy += 17;
        yy = SocialUi.section(g, ui.t("info.friend.since"), x, yy);
        SocialUi.small(g, ui.date(f.since), x + 6, yy, SocialUi.TEXT);
        yy += 11;
        if (c.revision() != groupsRevision) {
            groupsRevision = c.revision();
            common = c.groups().stream().filter(gr -> gr.member(player) != null).toList();
        }
        if (!common.isEmpty()) {
            yy = SocialUi.section(g, ui.t("info.friend.groups"), x, yy);
            for (Group gr : common) {
                SocialUi.groupTile(g, gr, x + 6, yy, 14);
                g.text(SocialUi.fit(g, gr.name, w - 30, false), x + 24, yy + 3, SocialUi.TEXT, false);
                ui.hit(x + 2, yy, x + w - 2, yy + 16, () -> view.select(gr.conv()));
                yy += 17;
            }
        }
        return yy;
    }

    /** Favorite, pinned, color and folders. */
    private int sorting(HudGraphics g, SocialClient c, int x, int yy, int w) {
        String player = uuid;
        FriendMeta m = c.metas().of(player);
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
        for (int id : m.folders) {
            Folder f = c.metas().folder(id);
            if (f != null) {
                g.roundedRect(x + 6, yy + 2, 4, 4, 2, f.color == 0 ? SocialUi.MUTED : 0xFF000000 | f.color);
                SocialUi.small(g, SocialUi.fit(g, actions.folderName(id), w - 20, true), x + 13, yy + 1, SocialUi.TEXT);
                yy += 9;
            }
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
            String shown = SocialUi.fit(g, t, w - 24, true);
            int tw = SocialUi.smallWidth(g, shown) + 13;
            if (cx > x + 6 && cx + tw > x + w - 6) {
                cx = x + 6;
                yy += 12;
            }
            boolean over = ui.over(cx, yy, tw, 10);
            g.roundedRect(cx, yy, tw, 10, 3, over ? SocialUi.SELECTED : SocialUi.SURFACE_2);
            SocialUi.small(g, shown, cx + 4, yy + 2, SocialUi.TEXT);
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

    private int stranger(HudGraphics g, SocialClient c, PlayerCard k, Profile p, int x, int yy, int w) {
        String player = uuid;
        if (c.isBlocked(player)) {
            yy = ui.paragraph(g, ui.t("friend.is_blocked"), x + 6, yy, w - 12, SocialUi.MUTED) + 3;
            ui.button(g, x + 6, yy, w - 12, 13, ui.t("friend.unblock"), SocialUi.SURFACE_2, SocialUi.TEXT,
                    () -> ui.run(c.unblock(player), null));
            return yy + 17;
        }
        PlayerCard.Request request = request(c);
        yy = ui.paragraph(g, k != null && !k.lumora && request == PlayerCard.Request.NONE ? ui.t("menu.reason.no_lumora")
                : ui.t("info.friend.none"),
                x + 6, yy, w - 12, SocialUi.MUTED) + 3;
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
    private int foot(HudGraphics g, SocialClient c, Friend f, Profile p, int x, int yy, int w) {
        String player = uuid;
        if (c.privacy() != null) {
            ui.button(g, x + 6, yy, w - 12, 13, ui.t("privacy.for_player"), SocialUi.SURFACE_2, SocialUi.TEXT,
                    () -> actions.privacyMenu(player, p.name));
            yy += 16;
        }
        if (c.can("report")) {
            ui.button(g, x + 6, yy, w - 12, 13, ui.t("report"), SocialUi.SURFACE_2, SocialUi.TEXT, () -> view.report(player, p.name));
            yy += 16;
        }
        if (f != null) {
            ui.danger(g, x + 6, yy, w - 12, 13, "unfriend:" + player, ui.t("friend.remove"), ui.t("info.friend.remove.confirm"),
                    () -> ui.run(c.removeFriend(player), ui.t("removed", p.name)));
            yy += 16;
        }
        if (!c.isBlocked(player)) {
            ui.danger(g, x + 6, yy, w - 12, 13, "block:" + player, ui.t("friend.block"), ui.t("friend.block.sure"),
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
