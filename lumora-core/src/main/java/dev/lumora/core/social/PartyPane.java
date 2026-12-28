package dev.lumora.core.social;

import dev.lumora.api.render.HudGraphics;
import dev.lumora.core.theme.LumoraTheme;
import dev.lumora.social.SocialClient;
import dev.lumora.social.model.Friend;
import dev.lumora.social.model.Party;
import dev.lumora.social.model.PartyInvite;
import dev.lumora.social.model.Profile;

import java.util.List;

/** The party: invitations and members on the left, friends who can be invited on the right. */
final class PartyPane {
    private static final int ROW = 22;

    private final SocialUi ui;
    private final FriendActions actions;
    private long revision = -1;
    private List<Friend> online = List.of();
    private double scroll;
    private int listX, listY, listW, listH;

    PartyPane(SocialUi ui, FriendActions actions) {
        this.ui = ui;
        this.actions = actions;
    }

    void render(HudGraphics g, SocialClient c, int x, int y, int w, int h) {
        int left = (w - 6) / 2;
        party(g, c, x, y, left, h);
        friends(g, c, x + left + 6, y, w - left - 6, h);
    }

    private void party(HudGraphics g, SocialClient c, int x, int y, int w, int h) {
        g.card(x, y, w, h, 4, SocialUi.SURFACE, SocialUi.BORDER);
        Party party = c.party();
        List<PartyInvite> invites = c.partyInvites();
        String me = c.self().uuid;
        ui.clip(g, x + 1, y + 1, x + w - 1, y + h - 1);
        int yy = y + 3;
        SocialUi.small(g, ui.t("party"), x + 6, yy + 4, SocialUi.MUTED);
        if (party != null) {
            String leave = ui.t("party.leave");
            int lw = Math.min(w - 40, g.textWidth(leave) + 8);
            ui.button(g, x + w - 4 - lw, yy + 1, lw, 11, leave, SocialUi.SURFACE_2, SocialUi.TEXT, () -> ui.run(c.leaveParty(), null));
        }
        yy += 14;
        for (PartyInvite inv : invites) {
            row(g, inv.from, ui.t("party.invites"), LumoraTheme.accentHover(), SocialUi.TEXT, x, yy, w, 30);
            int bx = x + w - 16;
            ui.button(g, bx, yy + 5, 12, 12, "✖", 0x55F2555A, SocialUi.FAIL, () -> ui.run(c.declineParty(inv.id), null));
            ui.button(g, bx - 14, yy + 5, 12, 12, "✔", 0x553DD68C, SocialUi.OK, () -> ui.run(c.acceptParty(inv.id), null));
            yy += ROW;
        }
        if (party == null) {
            if (invites.isEmpty()) {
                ui.paragraph(g, ui.t("party.none"), x + 6, yy + 2, w - 12, SocialUi.MUTED);
            }
        } else {
            boolean lead = party.leader.equals(me);
            for (Profile p : party.members) {
                boolean self = p.uuid.equals(me);
                boolean leader = p.uuid.equals(party.leader);
                row(g, p, leader ? ui.t("party.leader") : self ? ui.t("you") : ui.t("party.member"), leader ? LumoraTheme.accentHover()
                        : SocialUi.MUTED,
                        SocialUi.TEXT, x, yy, w, lead && !self ? 16 : 4);
                if (lead && !self) {
                    kick(g, c, p, x + w - 16, yy + 5);
                }
                yy += ROW;
            }
            for (Profile p : party.invited) {
                row(g, p, ui.t("party.invited"), SocialUi.DIM, SocialUi.MUTED, x, yy, w, lead ? 16 : 4);
                if (lead) {
                    kick(g, c, p, x + w - 16, yy + 5);
                }
                yy += ROW;
            }
        }
        ui.unclip(g);
    }

    private void kick(HudGraphics g, SocialClient c, Profile p, int x, int y) {
        ui.button(g, x, y, 12, 12, "✖", 0x55F2555A, SocialUi.FAIL, () -> ui.run(c.kickFromParty(p.uuid), null));
    }

    private static void row(HudGraphics g, Profile p, String line, int lineColor, int color, int x, int y, int w, int buttons) {
        Faces.draw(g, p.uuid, p.name, x + 5, y + 3, 16);
        int textW = w - 26 - buttons;
        SocialUi.name(g, p, "", x + 25, y + 3, textW, color);
        SocialUi.small(g, SocialUi.fit(g, line, textW, true), x + 25, y + 13, lineColor);
    }

    private void friends(HudGraphics g, SocialClient c, int x, int y, int w, int h) {
        g.card(x, y, w, h, 4, SocialUi.SURFACE, SocialUi.BORDER);
        if (revision != c.revision()) {
            revision = c.revision();
            Party p = c.party();
            online = c.friends().stream().filter(f -> f.presence.online()
                    && (p == null || !p.member(f.profile.uuid) && !p.isInvited(f.profile.uuid))).toList();
        }
        SocialUi.small(g, ui.t("party.invite"), x + 6, y + 7, SocialUi.MUTED);
        listX = x + 1;
        listY = y + 17;
        listW = w - 2;
        listH = y + h - 1 - listY;
        if (online.isEmpty()) {
            ui.paragraph(g, ui.t("party.invite.none"), x + 6, listY + 2, w - 12, SocialUi.MUTED);
            return;
        }
        scroll = Math.max(0, Math.min(Math.max(0, online.size() * ROW - listH), scroll));
        ui.clip(g, listX, listY, listX + listW, listY + listH);
        int yy = listY - (int) scroll % ROW;
        for (int i = (int) scroll / ROW; i < online.size() && yy < listY + listH; i++, yy += ROW) {
            Friend f = online.get(i);
            row(g, f.profile, ui.presenceText(f.presence), SocialUi.MUTED, SocialUi.TEXT, x, yy, w, 18);
            ui.button(g, x + w - 18, yy + 4, 13, 13, "+", SocialUi.SELECTED, SocialUi.TEXT,
                    () -> actions.invite(f.profile.uuid, f.profile.name));
        }
        ui.unclip(g);
    }

    void scrolled(double x, double y, double delta) {
        if (x >= listX && x < listX + listW && y >= listY && y < listY + listH) {
            scroll -= delta * ROW;
        }
    }
}
