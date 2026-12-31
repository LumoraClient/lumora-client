package dev.lumora.core.social;

import dev.lumora.api.render.HudGraphics;
import dev.lumora.core.theme.LumoraTheme;
import dev.lumora.core.ui.PopupMenu;
import dev.lumora.social.Conv;
import dev.lumora.social.SocialClient;
import dev.lumora.social.e2ee.Chats;
import dev.lumora.social.model.Circle;
import dev.lumora.social.model.ConversationInfo;
import dev.lumora.social.model.Friend;
import dev.lumora.social.model.Presence;
import dev.lumora.social.model.Profile;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The column beside an encrypted group: overview, members and settings. What it is called and which roles there are comes from
 * the devices of the members ({@link Chats.Roster}), who is in it from the server ({@link Circle}). Name, look and roles are
 * changed in the launcher.
 */
final class CircleInfo {
    private static final int LINE = 20;
    private static final long DAY_MS = 86_400_000L;
    private static final int[] DAYS = {1, 7, 30};
    private static final int[] USES = {1, 5, 10, 25, 0};

    /** @param player null for somebody the devices do not know yet */
    private record Member(Chats.Player player, Profile profile, String name, String role, int color, Presence presence) {
    }

    private record RoleRow(Chats.Role role, String name, String glyph, String count) {
    }

    /** @param code null on a device that does not know it */
    private record LinkRow(String id, String code, String used, String until, String closing) {
    }

    private final SocialUi ui;
    private final SocialView view;
    private final FriendActions actions;
    private final FriendDetails details;
    private String shown;
    private int tab;
    private boolean picking;
    /** Whose details are shown instead of the group, or null. */
    private Profile member;
    private double scroll;
    private int x1, y1, x2, y2;
    // what is shown, made again only after a change
    private int made;
    private String title = "";
    private String count = "";
    private Chats.Roster roster;
    private Circle circle;
    private Chats.Chat chat;
    private boolean owner;
    private boolean muted;
    private List<Member> members = List.of();
    private List<Friend> others = List.of();
    private List<RoleRow> roles = List.of();
    private List<LinkRow> links = List.of();

    CircleInfo(SocialUi ui, SocialView view, FriendActions actions) {
        this.ui = ui;
        this.view = view;
        this.actions = actions;
        this.details = new FriendDetails(ui, view, actions);
    }

    /** Escape: true if a list or a member was open. */
    boolean back() {
        boolean was = picking || member != null;
        picking = false;
        member = null;
        return was;
    }

    boolean scrolled(double x, double y, double delta) {
        if (member != null) {
            return details.scrolled(x, y, delta);
        }
        if (x < x1 || x >= x2 || y < y1 || y >= y2) {
            return false;
        }
        scroll -= delta * 18;
        return true;
    }

    private void make(SocialClient c, String id) {
        String me = c.self().uuid;
        Chats chats = c.chats();
        chat = chats == null ? null : chats.chat(id);
        roster = chats == null ? null : chats.roster(id);
        circle = c.circle(id);
        owner = circle != null && circle.owner().equals(me);
        title = ui.groupName(chat);
        ConversationInfo ci = c.conversation(Conv.group(id));
        muted = ci != null && ci.muted;
        roles = new ArrayList<>();
        Map<Integer, Integer> order = new HashMap<>();
        if (roster != null) {
            List<Chats.Role> all = new ArrayList<>(roster.roles());
            // those who may do most come first, simple members last
            all.sort(Comparator.comparingInt((Chats.Role r) -> r.id() == Chats.OWNER ? -1 : r.id() == Chats.MEMBER ? 1 : 0)
                    .thenComparingInt(r -> -Integer.bitCount(r.rights())).thenComparingInt(Chats.Role::id));
            for (Chats.Role r : all) {
                order.put(r.id(), order.size());
                int n = (int) roster.players().stream().filter(p -> p.joined() && p.role() == r.id()).count();
                roles.add(new RoleRow(r, ui.role(r), SocialUi.glyph(r.icon()), ui.members(n)));
            }
        }
        members = new ArrayList<>();
        if (circle != null) {
            for (Circle.Seat s : circle.members()) {
                members.add(member(c, me, s.profile()));
            }
        } else if (roster != null) {
            for (Chats.Player p : roster.players()) {
                if (p.joined()) {
                    members.add(member(c, me, new Profile(p.uuid(), c.nameOf(p.uuid()))));
                }
            }
        }
        members.sort(Comparator.comparingInt((Member m) -> m.player == null ? order.size() : order.getOrDefault(m.player.role(), order.size()))
                .thenComparing(m -> m.profile.name, String.CASE_INSENSITIVE_ORDER));
        count = ui.members(members.size());
        others = !picking || circle == null ? List.of() : c.friends().stream().filter(f -> circle.member(f.profile.uuid) == null
                && circle.invites().stream().noneMatch(i -> i.profile().uuid.equals(f.profile.uuid))).toList();
        links = new ArrayList<>();
        if (circle != null) {
            for (Circle.Entrance l : circle.links()) {
                String code = null;
                if (roster != null) {
                    for (Chats.Code k : roster.links()) {
                        code = k.id().equals(l.id()) ? k.code() : code;
                    }
                }
                String used = Long.toString(l.used());
                links.add(new LinkRow(l.id(), code, l.uses() == 0 ? ui.t("chat.link.used.any", used)
                        : ui.texts.text("chat.link.used", used, Long.toString(l.uses())), ui.t("chat.link.until", ui.date(l.until())),
                        "link:" + l.id()));
            }
        }
    }

    private Member member(SocialClient c, String me, Profile p) {
        Chats.Player known = roster == null ? null : roster.player(p.uuid);
        Chats.Role r = known == null ? null : roster.role(known.role());
        boolean self = p.uuid.equals(me);
        return new Member(known, p, self ? p.name + " " + ui.t("you") : p.name, r == null ? "" : SocialUi.glyph(r.icon()) + " " + ui.role(r),
                r == null ? SocialUi.MUTED : 0xFF000000 | r.color(), self ? new Presence(Presence.State.MENU, "", "")
                : c.friend(p.uuid) != null ? c.presenceOf(p.uuid) : null);
    }

    private boolean may(int right) {
        return circle != null && chat != null && chat.may(right);
    }

    void render(HudGraphics g, SocialClient c, String id, int x, int y, int w, int h) {
        if (!id.equals(shown)) {
            shown = id;
            scroll = 0;
            tab = 0;
            picking = false;
            member = null;
            made = 0;
        }
        if (made != ui.state()) {
            made = ui.state();
            make(c, id);
        }
        if (member != null) {
            ui.button(g, x + 6, y + 3, w - 12, 13, ui.t("chat.back"), SocialUi.SURFACE_2, SocialUi.TEXT, () -> member = null);
            details.show(member.uuid, member.name);
            details.render(g, c, x, y + 19, w, h - 19, true);
            return;
        }
        x1 = x;
        y1 = y;
        x2 = x + w;
        y2 = y + h;
        ui.clip(g, x, y, x + w, y + h);
        int yy = y - (int) scroll;
        int start = yy;
        int color = chat == null ? SocialUi.MUTED & 0xFFFFFF : chat.color();
        g.fill(x, yy, x + w, yy + 18, (0xAA << 24) | color);
        g.roundedRect(x + 6, yy + 8, 20, 20, 4, SocialUi.SURFACE);
        g.roundedRect(x + 7, yy + 9, 18, 18, 4, 0xFF000000 | color);
        String gl = SocialUi.glyph(chat == null ? "" : chat.icon());
        g.text(gl, x + 7 + (18 - g.textWidth(gl)) / 2 + 1, yy + 14, 0xFFFFFFFF, false);
        ui.text(g, title, x + 30, yy + 21, w - 36, SocialUi.TEXT);
        yy += 31;
        SocialUi.small(g, count, x + 6, yy, SocialUi.MUTED);
        yy += 10;
        yy = tabs(g, x, yy, w);
        yy = switch (tab) {
            case 1 -> picking && may(Chats.INVITE) ? pick(g, c, x, yy, w, h) : members(g, c, x, yy, w, h);
            case 2 -> settings(g, c, x, yy, w);
            default -> overview(g, x, yy, w);
        };
        int content = yy - start + 4;
        ui.unclip(g);
        scroll = Math.max(0, Math.min(Math.max(0, content - h), scroll));
    }

    private int tabs(HudGraphics g, int x, int yy, int w) {
        int tw = (w - 8) / 3;
        for (int i = 0; i < 3; i++) {
            int tx = x + 4 + i * tw;
            int idx = i;
            boolean sel = tab == i;
            SocialUi.Cut label = ui.cut(g, i == 0 ? ui.t("info.overview") : i == 1 ? ui.t("info.members") : ui.t("info.settings"),
                    tw - 4, true);
            SocialUi.small(g, label.text, tx + (tw - label.smallWidth()) / 2, yy + 3, sel || ui.over(tx, yy, tw, 13) ? SocialUi.TEXT
                    : SocialUi.MUTED);
            if (sel) {
                g.fill(tx + 4, yy + 11, tx + tw - 4, yy + 12, LumoraTheme.accent());
            }
            ui.hit(tx, yy, tx + tw, yy + 13, () -> {
                tab = idx;
                scroll = 0;
                picking = false;
            });
        }
        g.fill(x + 2, yy + 13, x + w - 2, yy + 14, SocialUi.BORDER);
        return yy + 16;
    }

    private int overview(HudGraphics g, int x, int yy, int w) {
        yy = SocialUi.section(g, ui.t("info.description"), x, yy);
        boolean none = roster == null || roster.description().isEmpty();
        yy = ui.paragraph(g, none ? ui.t("info.description.none") : roster.description(), x + 6, yy, w - 12, none ? SocialUi.MUTED : SocialUi.TEXT) + 4;
        if (!roles.isEmpty()) {
            yy = SocialUi.section(g, ui.t("info.roles"), x, yy);
        }
        for (RoleRow row : roles) {
            int color = row.role.color();
            g.roundedRect(x + 6, yy + 1, 14, 14, 3, (0x44 << 24) | color);
            g.text(row.glyph, x + 6 + (14 - g.textWidth(row.glyph)) / 2 + 1, yy + 4, 0xFF000000 | color, false);
            ui.text(g, row.name, x + 24, yy + 1, w - 30, SocialUi.TEXT);
            SocialUi.small(g, row.count, x + 24, yy + 10, SocialUi.MUTED);
            yy += 18;
        }
        return ui.paragraph(g, ui.t("chat.group.encrypted"), x + 6, yy + 3, w - 12, SocialUi.DIM) + 2;
    }

    /** Whether a line of a list is out of sight; a group can have a hundred members, a player hundreds of friends. */
    private boolean hidden(int y) {
        return y + LINE < y1 || y > y2;
    }

    private int pick(HudGraphics g, SocialClient c, int x, int yy, int w, int h) {
        String id = shown;
        yy = SocialUi.section(g, ui.t("info.member.pick"), x, yy);
        for (Friend f : others) {
            if (!hidden(yy)) {
                if (ui.over(x + 2, yy, w - 4, 18)) {
                    g.roundedRect(x + 2, yy, w - 4, 18, 3, SocialUi.SELECTED);
                }
                Faces.draw(g, f.profile.uuid, f.profile.name, x + 5, yy + 2, 14);
                ui.name(g, f.profile, x + 23, yy + 5, w - 30, SocialUi.TEXT);
                ui.hit(x + 2, yy, x + w - 2, yy + 18, () -> {
                    picking = false;
                    ui.run(c.chats().invite(id, f.profile.uuid), ui.t("info.member.invited", f.profile.name));
                });
            }
            yy += LINE;
        }
        if (others.isEmpty()) {
            yy = ui.paragraph(g, ui.t("info.member.none"), x + 6, yy, w - 12, SocialUi.MUTED);
        }
        ui.button(g, x + 6, yy + 4, w - 12, 13, ui.t("cancel"), SocialUi.SURFACE_2, SocialUi.TEXT, () -> picking = false);
        return yy + 20;
    }

    private int members(HudGraphics g, SocialClient c, int x, int yy, int w, int h) {
        if (may(Chats.INVITE)) {
            ui.button(g, x + 6, yy, w - 12, 13, ui.t("info.member.add"), SocialUi.SURFACE_2, SocialUi.TEXT, () -> {
                picking = true;
                made = 0;
            });
            yy += 17;
        }
        if (chat != null && chat.problem() == Chats.Problem.CHANGED) {
            yy = ui.paragraph(g, ui.t("info.member.changed"), x + 6, yy, w - 12, SocialUi.WARN) + 3;
        }
        for (Member m : members) {
            if (!hidden(yy)) {
                boolean warned = chat != null && chat.who().contains(m.profile.uuid);
                if (ui.over(x + 2, yy, w - 4, LINE - 1)) {
                    g.roundedRect(x + 2, yy, w - 4, LINE - 1, 3, SocialUi.SELECTED);
                }
                Faces.draw(g, m.profile.uuid, m.profile.name, x + 5, yy + 2, 14);
                if (m.presence != null) {
                    SocialUi.dot(g, m.presence, x + 16, yy + 13, SocialUi.SURFACE);
                }
                ui.name(g, m.name, m.profile.rank, x + 23, yy + 2, w - 28, warned ? SocialUi.WARN : SocialUi.TEXT);
                ui.small(g, m.role, x + 23, yy + 11, w - 28, m.color);
                ui.hit(x + 2, yy, x + w - 2, yy + LINE - 1, () -> menu(c, m));
            }
            yy += LINE;
        }
        List<Circle.Invited> invited = circle == null ? List.of() : circle.invites();
        if (!invited.isEmpty()) {
            yy = SocialUi.section(g, ui.t("info.member.waiting"), x, yy);
        }
        String id = shown;
        for (Circle.Invited i : invited) {
            if (!hidden(yy)) {
                Profile p = i.profile();
                boolean may = may(Chats.INVITE);
                Faces.draw(g, p.uuid, p.name, x + 5, yy + 2, 14);
                ui.name(g, p, x + 23, yy + 5, w - 28 - (may ? 14 : 0), SocialUi.MUTED);
                if (may) {
                    ui.button(g, x + w - 16, yy + 3, 12, 12, "✖", 0x33F2555A, SocialUi.FAIL, () -> ui.run(c.uninvite(id, p.uuid), null));
                }
            }
            yy += LINE;
        }
        return yy;
    }

    /** What can be done with a member. */
    private void menu(SocialClient c, Member m) {
        String id = shown;
        String player = m.profile.uuid;
        String name = m.profile.name;
        if (player.equals(c.self().uuid)) {
            return;
        }
        PopupMenu menu = actions.open();
        menu.add(PopupMenu.Item.header(name));
        menu.add(PopupMenu.Item.of(ui.t("info.member.about"), () -> member = m.profile));
        if (c.friend(player) != null) {
            menu.add(PopupMenu.Item.of(ui.t("friend.message"), () -> view.chat(player)));
        }
        if (m.player == null || circle == null) {
            return;
        }
        if (may(Chats.ROLES) && m.player.under()) {
            menu.add(PopupMenu.Item.header(ui.t("info.roles")));
            for (RoleRow r : roles) {
                if (r.role.under()) {
                    boolean now = r.role.id() == m.player.role();
                    menu.add(PopupMenu.Item.choice(r.name, now, r.role.color(), () -> {
                        if (!now) {
                            ui.run(c.chats().assign(id, player, r.role.id()), null);
                        }
                    }));
                }
            }
        }
        boolean kick = may(Chats.KICK) && m.player.under();
        if (owner || kick) {
            menu.add(PopupMenu.Item.separator());
        }
        if (owner) {
            menu.add(PopupMenu.Item.of(ui.t("info.member.transfer"), () -> actions.ask(ui.texts.text("chat.group.transfer.confirm", name, title),
                    () -> ui.run(c.chats().assign(id, player, Chats.OWNER), null))));
        }
        if (kick) {
            menu.add(PopupMenu.Item.of(ui.t("info.member.kick"), () -> actions.ask(ui.t("info.member.kick.confirm", name),
                    () -> ui.run(c.kickMember(id, player), ui.t("removed", name)))));
        }
    }

    private int settings(HudGraphics g, SocialClient c, int x, int yy, int w) {
        String id = shown;
        if (circle == null) {
            return ui.paragraph(g, ui.t("chat.group.gone"), x + 6, yy + 3, w - 12, SocialUi.MUTED) + 2;
        }
        yy = SocialUi.section(g, ui.t("info.notifications"), x, yy);
        boolean quiet = muted;
        ui.button(g, x + 6, yy, w - 12, 13, quiet ? ui.t("info.notifications.off") : ui.t("info.notifications.on"),
                quiet ? SocialUi.SURFACE_2 : SocialUi.SELECTED, quiet ? SocialUi.WARN : SocialUi.TEXT,
                () -> ui.run(c.setMuted(Conv.group(id), !quiet), null));
        yy += 18;
        if (may(Chats.LINKS)) {
            yy = links(g, c, x, yy, w);
        }
        yy = SocialUi.section(g, ui.t("info.group"), x, yy);
        yy = ui.paragraph(g, ui.t("info.group.launcher"), x + 6, yy, w - 12, SocialUi.MUTED) + 6;
        if (owner && members.size() > 1) {
            yy = ui.paragraph(g, ui.t("chat.group.leave.owner"), x + 6, yy, w - 12, SocialUi.MUTED) + 3;
        }
        ui.danger(g, x + 6, yy, w - 12, 13, "leave:" + id, ui.t("info.group.leave"), ui.t("info.group.leave.confirm"),
                () -> ui.run(c.leaveGroup(id), ui.t("info.group.left")));
        yy += 16;
        if (owner) {
            ui.button(g, x + 6, yy, w - 12, 13, ui.t("info.group.delete"), 0x33F2555A, SocialUi.FAIL,
                    () -> actions.ask(ui.t("info.group.delete.confirm", title), () -> ui.run(c.deleteGroup(id), null)));
            yy += 16;
        }
        return ui.paragraph(g, ui.t("chat.group.leave.keeps"), x + 6, yy, w - 12, SocialUi.DIM) + 2;
    }

    private int links(HudGraphics g, SocialClient c, int x, int yy, int w) {
        String id = shown;
        yy = SocialUi.section(g, ui.t("chat.links"), x, yy);
        for (LinkRow l : links) {
            int bw = l.code == null ? 0 : 44;
            ui.small(g, l.used, x + 6, yy + 1, w - 30 - bw, SocialUi.TEXT);
            ui.small(g, l.until, x + 6, yy + 9, w - 30 - bw, SocialUi.MUTED);
            if (l.code != null) {
                ui.button(g, x + w - 20 - bw, yy + 2, bw, 12, ui.t("chat.link.copy"), SocialUi.SURFACE_2, SocialUi.TEXT, () -> {
                    view.copy(l.code);
                    ui.toast(ui.t("chat.link.copied"));
                });
            }
            ui.button(g, x + w - 18, yy + 2, 12, 12, "✖", ui.confirming(l.closing) ? 0xAAF2555A : 0x33F2555A, SocialUi.FAIL, () -> {
                if (ui.confirmed(l.closing)) {
                    ui.run(c.chats().unlink(id, l.id), null);
                } else {
                    ui.toast(ui.t("chat.link.close.confirm"));
                }
            });
            yy += 19;
        }
        if (links.size() < Chats.LINKS_MAX) {
            ui.button(g, x + 6, yy, w - 12, 13, ui.t("chat.link.new"), SocialUi.SURFACE_2, SocialUi.TEXT, () -> newLink(c, id));
            yy += 16;
        }
        return ui.paragraph(g, ui.t("chat.link.hint"), x + 6, yy, w - 12, SocialUi.DIM) + 4;
    }

    /** How long, then how many: two menus, one after the other. */
    private void newLink(SocialClient c, String id) {
        PopupMenu menu = actions.open().add(PopupMenu.Item.header(ui.t("chat.link.lasts")));
        for (int days : DAYS) {
            String n = Integer.toString(days);
            menu.add(PopupMenu.Item.of(days == 1 ? ui.t("chat.link.day", n) : ui.t("chat.link.days", n), () -> {
                PopupMenu next = actions.open().add(PopupMenu.Item.header(ui.t("chat.link.uses")));
                for (int uses : USES) {
                    next.add(PopupMenu.Item.of(uses == 0 ? ui.t("chat.link.uses.any") : Integer.toString(uses),
                            () -> ui.run(c.chats().link(id, uses, System.currentTimeMillis() + days * DAY_MS), null)));
                }
            }));
        }
    }
}
