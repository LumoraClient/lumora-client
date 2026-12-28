package dev.lumora.core.social;

import dev.lumora.api.render.HudGraphics;
import dev.lumora.core.theme.LumoraTheme;
import dev.lumora.social.SocialClient;
import dev.lumora.social.model.ConversationInfo;
import dev.lumora.social.model.Friend;
import dev.lumora.social.model.Group;
import dev.lumora.social.model.Member;
import dev.lumora.social.model.Presence;
import dev.lumora.social.model.Role;

import java.util.ArrayList;
import java.util.List;

/** The column beside a group chat: overview, members and settings. */
final class GroupInfo {
    private final SocialUi ui;
    private String shown;
    private int tab;
    private boolean picking;
    private double scroll;
    private int x1, y1, x2, y2;
    // what the open tab shows, made again only after a change
    private int made;
    private Group madeOf;
    private List<MemberRow> members = List.of();
    private List<Friend> others = List.of();
    private List<RoleRow> roles = List.of();

    /** @param kick what the second click on ✖ is asked about, null without that button */
    private record MemberRow(Member member, String name, String role, int color, Presence presence, String kick) {
    }

    private record RoleRow(Role role, String glyph, String count) {
    }

    GroupInfo(SocialUi ui) {
        this.ui = ui;
    }

    /** Escape: true if a list was open. */
    boolean back() {
        boolean was = picking;
        picking = false;
        return was;
    }

    boolean scrolled(double x, double y, double delta) {
        if (x < x1 || x >= x2 || y < y1 || y >= y2) {
            return false;
        }
        scroll -= delta * 18;
        return true;
    }

    private void make(SocialClient c, Group gr) {
        String me = c.self().uuid;
        boolean manage = gr.canManage(me);
        List<Role> order = gr.rolesInOrder();
        roles = new ArrayList<>();
        for (Role r : order) {
            roles.add(new RoleRow(r, SocialUi.glyph(r.icon), ui.members(gr.membersWithRole(r.id))));
        }
        List<Member> list = new ArrayList<>(gr.members);
        list.sort((a, b) -> {
            int ra = order.indexOf(gr.role(a.role));
            int rb = order.indexOf(gr.role(b.role));
            return ra != rb ? Integer.compare(ra, rb) : a.profile.name.compareToIgnoreCase(b.profile.name);
        });
        members = new ArrayList<>();
        for (Member m : list) {
            String uuid = m.profile.uuid;
            boolean self = uuid.equals(me);
            Role r = gr.role(m.role);
            boolean canKick = manage && !self && !uuid.equals(gr.owner) && (me.equals(gr.owner) || !gr.canManage(uuid));
            members.add(new MemberRow(m, self ? m.profile.name + " " + ui.t("you") : m.profile.name, SocialUi.glyph(r.icon) + " " + r.name,
                    0xFF000000 | r.color, self ? new Presence(Presence.State.MENU, "", "") : c.friend(uuid) != null ? c.presenceOf(uuid)
                    : null, canKick ? "kick:" + gr.id + uuid : null));
        }
        others = picking ? c.friends().stream().filter(f -> gr.member(f.profile.uuid) == null).toList() : List.of();
    }

    void render(HudGraphics g, SocialClient c, Group gr, int x, int y, int w, int h) {
        if (!gr.id.equals(shown)) {
            shown = gr.id;
            scroll = 0;
            tab = 0;
            picking = false;
        }
        if (made != ui.state() || madeOf != gr) {
            made = ui.state();
            madeOf = gr;
            make(c, gr);
        }
        x1 = x;
        y1 = y;
        x2 = x + w;
        y2 = y + h;
        boolean manage = gr.canManage(c.self().uuid);
        ui.clip(g, x, y, x + w, y + h);
        int yy = y - (int) scroll;
        int start = yy;
        // banner
        int col = 0xFF000000 | gr.color;
        g.fill(x, yy, x + w, yy + 18, (0xAA << 24) | gr.color);
        g.roundedRect(x + 6, yy + 8, 20, 20, 4, SocialUi.SURFACE);
        g.roundedRect(x + 7, yy + 9, 18, 18, 4, col);
        String gl = SocialUi.glyph(gr.icon);
        g.text(gl, x + 7 + (18 - g.textWidth(gl)) / 2 + 1, yy + 14, 0xFFFFFFFF, false);
        ui.text(g, gr.name, x + 30, yy + 21, w - 36, SocialUi.TEXT);
        yy += 31;
        SocialUi.small(g, ui.members(gr.members.size()), x + 6, yy, SocialUi.MUTED);
        yy += 10;
        // tabs
        int tw = (w - 8) / 3;
        for (int i = 0; i < 3; i++) {
            int tx = x + 4 + i * tw;
            int idx = i;
            boolean sel = tab == i;
            boolean hover = ui.over(tx, yy, tw, 13);
            SocialUi.Cut label = ui.cut(g, i == 0 ? ui.t("info.overview") : i == 1 ? ui.t("info.members") : ui.t("info.settings"),
                    tw - 4, true);
            SocialUi.small(g, label.text, tx + (tw - label.smallWidth()) / 2, yy + 3, sel ? SocialUi.TEXT : hover ? SocialUi.TEXT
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
        yy += 13;
        g.fill(x + 2, yy, x + w - 2, yy + 1, SocialUi.BORDER);
        yy += 3;
        switch (tab) {
            case 1 -> {
                if (picking) {
                    yy = SocialUi.section(g, ui.t("info.member.pick"), x, yy);
                    for (Friend f : others) {
                        int ry = yy;
                        yy += 19;
                        if (ry + 18 < y || ry > y + h) {
                            continue; // hundreds of friends: only the visible ones
                        }
                        if (ui.over(x + 2, ry, w - 4, 18)) {
                            g.roundedRect(x + 2, ry, w - 4, 18, 3, SocialUi.SELECTED);
                        }
                        Faces.draw(g, f.profile.uuid, f.profile.name, x + 5, ry + 2, 14);
                        ui.text(g, f.profile.name, x + 23, ry + 5, w - 30, SocialUi.TEXT);
                        String uuid = f.profile.uuid;
                        ui.hit(x + 2, ry, x + w - 2, ry + 18, () -> {
                            picking = false;
                            ui.run(c.addMember(gr.id, uuid), null);
                        });
                    }
                    if (others.isEmpty()) {
                        yy = ui.paragraph(g, ui.t("info.member.none"), x + 6, yy, w - 12, SocialUi.MUTED);
                    }
                    yy += 4;
                    ui.button(g, x + 6, yy, w - 12, 13, ui.t("cancel"), SocialUi.SURFACE_2, SocialUi.TEXT, () -> picking = false);
                    yy += 16;
                } else {
                    if (manage) {
                        ui.button(g, x + 6, yy, w - 12, 13, ui.t("info.member.add"), SocialUi.SURFACE_2, SocialUi.TEXT,
                                () -> {
                                    picking = true;
                                    made = 0;
                                });
                        yy += 17;
                    }
                    for (MemberRow row : members) {
                        if (yy + 20 < y || yy > y + h) {
                            yy += 20;
                            continue;
                        }
                        String uuid = row.member.profile.uuid;
                        String name = row.member.profile.name;
                        Faces.draw(g, uuid, name, x + 5, yy + 2, 14);
                        if (row.presence != null) {
                            SocialUi.dot(g, row.presence, x + 16, yy + 13, SocialUi.SURFACE);
                        }
                        int textW = w - 28 - (row.kick != null ? 14 : 0);
                        ui.name(g, row.name, row.member.profile.rank, x + 23, yy + 2, textW, SocialUi.TEXT);
                        ui.small(g, row.role, x + 23, yy + 11, textW, row.color);
                        if (row.kick != null) {
                            String key = row.kick;
                            ui.button(g, x + w - 16, yy + 3, 12, 12, "✖", ui.confirming(key) ? 0xAAF2555A : 0x33F2555A, SocialUi.FAIL,
                                    () -> {
                                if (ui.confirmed(key)) {
                                    ui.run(c.kickMember(gr.id, uuid), ui.t("removed", name));
                                } else {
                                    ui.toast(ui.t("info.member.remove.confirm", name));
                                }
                            });
                        }
                        yy += 20;
                    }
                }
            }
            case 2 -> {
                yy = SocialUi.section(g, ui.t("info.notifications"), x, yy);
                ConversationInfo ci = c.conversation(gr.conv());
                boolean muted = ci != null && ci.muted;
                ui.button(g, x + 6, yy, w - 12, 13, muted ? ui.t("info.notifications.off") : ui.t("info.notifications.on"),
                        muted ? SocialUi.SURFACE_2 : SocialUi.SELECTED, muted ? SocialUi.WARN : SocialUi.TEXT,
                                () -> ui.run(c.setMuted(gr.conv(), !muted), null));
                yy += 18;
                yy = SocialUi.section(g, ui.t("info.group"), x, yy);
                yy = ui.paragraph(g, ui.t("info.group.launcher"), x + 6, yy, w - 12, SocialUi.MUTED);
                yy += 6;
                String key = "leave:" + gr.id;
                ui.button(g, x + 6, yy, w - 12, 13, ui.confirming(key) ? ui.t("info.group.leave.confirm") : ui.t("info.group.leave"),
                        ui.confirming(key) ? 0xAAF2555A : 0x33F2555A, SocialUi.FAIL, () -> {
                            if (ui.confirmed(key)) {
                                ui.run(c.leaveGroup(gr.id), ui.t("info.group.left"));
                            }
                        });
                yy += 18;
            }
            default -> {
                yy = SocialUi.section(g, ui.t("info.description"), x, yy);
                String d = gr.description.isEmpty() ? ui.t("info.description.none") : gr.description;
                yy = ui.paragraph(g, d, x + 6, yy, w - 12, gr.description.isEmpty() ? SocialUi.MUTED : SocialUi.TEXT);
                yy += 4;
                yy = SocialUi.section(g, ui.t("info.roles"), x, yy);
                for (RoleRow row : roles) {
                    Role r = row.role;
                    g.roundedRect(x + 6, yy + 1, 14, 14, 3, (0x44 << 24) | r.color);
                    g.text(row.glyph, x + 6 + (14 - g.textWidth(row.glyph)) / 2 + 1, yy + 4, 0xFF000000 | r.color, false);
                    ui.text(g, r.name, x + 24, yy + 1, w - 30, SocialUi.TEXT);
                    SocialUi.small(g, row.count, x + 24, yy + 10, SocialUi.MUTED);
                    yy += 18;
                }
            }
        }
        int content = yy - start + 4;
        ui.unclip(g);
        scroll = Math.max(0, Math.min(Math.max(0, content - h), scroll));
    }
}
