package dev.lumora.core.social;

import dev.lumora.api.render.HudGraphics;
import dev.lumora.core.theme.LumoraTheme;
import dev.lumora.social.SocialClient;
import dev.lumora.social.model.Friend;
import dev.lumora.social.model.Party;
import dev.lumora.social.model.PartyInvite;
import dev.lumora.social.model.Profile;

import java.util.ArrayList;
import java.util.List;

/** The party: invitations and members on the left, friends who can be invited on the right. */
final class PartyPane {
    private static final int ROW = 22;

    private final SocialUi ui;
    private final FriendActions actions;
    // made again only after a change
    private int made;
    private Party party;
    private List<PartyInvite> invites = List.of();
    private List<Row> members = List.of();
    private List<Row> online = List.of();
    private double scroll;
    private double partyScroll;
    private int listX, listY, listW, listH;
    private int partyX, partyY, partyW, partyH;

    /** @param removable you lead the party and can take this player out of it */
    private record Row(Profile profile, String line, int lineColor, int color, boolean removable) {
    }

    PartyPane(SocialUi ui, FriendActions actions) {
        this.ui = ui;
        this.actions = actions;
    }

    void render(HudGraphics g, SocialClient c, int x, int y, int w, int h) {
        if (made != ui.state()) {
            made = ui.state();
            make(c);
        }
        int left = (w - 6) / 2;
        party(g, c, x, y, left, h);
        friends(g, x + left + 6, y, w - left - 6, h);
    }

    private void make(SocialClient c) {
        party = c.party();
        invites = c.partyInvites();
        String me = c.self().uuid;
        members = new ArrayList<>();
        online = new ArrayList<>();
        if (party != null) {
            boolean lead = party.leader.equals(me);
            for (Profile p : party.members) {
                boolean self = p.uuid.equals(me);
                boolean leader = p.uuid.equals(party.leader);
                members.add(new Row(p, leader ? ui.t("party.leader") : self ? ui.t("you") : ui.t("party.member"),
                        leader ? LumoraTheme.accentHover() : SocialUi.MUTED, SocialUi.TEXT, lead && !self));
            }
            for (Profile p : party.invited) {
                members.add(new Row(p, ui.t("party.invited"), SocialUi.DIM, SocialUi.MUTED, lead));
            }
        }
        for (Friend f : c.friends()) {
            String uuid = f.profile.uuid;
            if (f.presence.online() && (party == null || !party.member(uuid) && !party.isInvited(uuid))) {
                online.add(new Row(f.profile, ui.presenceText(f.presence), SocialUi.MUTED, SocialUi.TEXT, false));
            }
        }
    }

    private void party(HudGraphics g, SocialClient c, int x, int y, int w, int h) {
        g.card(x, y, w, h, 4, SocialUi.SURFACE, SocialUi.BORDER);
        SocialUi.small(g, ui.t("party"), x + 6, y + 7, SocialUi.MUTED);
        if (party != null) {
            String leave = ui.t("party.leave");
            int lw = Math.min(w - 40, ui.cut(g, leave, w, false).width + 8);
            ui.button(g, x + w - 4 - lw, y + 4, lw, 11, leave, SocialUi.SURFACE_2, SocialUi.TEXT, () -> ui.run(c.leaveParty(), null));
        }
        partyX = x + 1;
        partyY = y + 17;
        partyW = w - 2;
        partyH = y + h - 1 - partyY;
        partyScroll = Math.max(0, Math.min(Math.max(0, (invites.size() + members.size()) * ROW - partyH), partyScroll));
        ui.clip(g, partyX, partyY, partyX + partyW, partyY + partyH);
        int yy = partyY - (int) partyScroll;
        for (PartyInvite inv : invites) {
            if (hidden(yy)) {
                yy += ROW;
                continue;
            }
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
            for (Row r : members) {
                if (!hidden(yy)) {
                    row(g, r.profile, r.line, r.lineColor, r.color, x, yy, w, r.removable ? 16 : 4);
                    if (r.removable) {
                        kick(g, c, r.profile, x + w - 16, yy + 5);
                    }
                }
                yy += ROW;
            }
        }
        ui.unclip(g);
    }

    private boolean hidden(int rowY) {
        return rowY + ROW <= partyY || rowY >= partyY + partyH;
    }

    private void kick(HudGraphics g, SocialClient c, Profile p, int x, int y) {
        ui.button(g, x, y, 12, 12, "✖", 0x55F2555A, SocialUi.FAIL, () -> ui.run(c.kickFromParty(p.uuid), null));
    }

    private void row(HudGraphics g, Profile p, String line, int lineColor, int color, int x, int y, int w, int buttons) {
        Faces.draw(g, p.uuid, p.name, x + 5, y + 3, 16);
        int textW = w - 26 - buttons;
        ui.name(g, p, x + 25, y + 3, textW, color);
        ui.small(g, line, x + 25, y + 13, textW, lineColor);
    }

    private void friends(HudGraphics g, int x, int y, int w, int h) {
        g.card(x, y, w, h, 4, SocialUi.SURFACE, SocialUi.BORDER);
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
            Row f = online.get(i);
            row(g, f.profile, f.line, f.lineColor, f.color, x, yy, w, 18);
            ui.button(g, x + w - 18, yy + 4, 13, 13, "+", SocialUi.SELECTED, SocialUi.TEXT,
                    () -> actions.invite(f.profile.uuid, f.profile.name));
        }
        ui.unclip(g);
    }

    void scrolled(double x, double y, double delta) {
        if (x >= listX && x < listX + listW && y >= listY && y < listY + listH) {
            scroll -= delta * ROW;
        } else if (x >= partyX && x < partyX + partyW && y >= partyY && y < partyY + partyH) {
            partyScroll -= delta * ROW;
        }
    }
}
