package dev.lumora.social.server;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.lumora.social.Js;
import dev.lumora.social.model.Notice.Kind;
import dev.lumora.social.model.Party;
import dev.lumora.social.model.PartyInvite;
import dev.lumora.social.model.Profile;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/** Parties and invitations to them, in memory only. */
final class PartyService {
    /** A party; ends when its last member leaves or the leader is left alone without open invitations. */
    private static final class PartyRec {
        final String id;
        String leader;
        final LinkedHashSet<String> members = new LinkedHashSet<>();
        final LinkedHashMap<String, Long> invited = new LinkedHashMap<>();

        PartyRec(String id, String leader) {
            this.id = id;
            this.leader = leader;
            members.add(leader);
        }
    }

    /** How long a party invitation stays open (shortened by tests). */
    static long inviteMs = 300_000;

    private final Hub hub;
    private final Map<String, PartyRec> parties = new HashMap<>();
    private final Map<String, String> partyOf = new HashMap<>();

    PartyService(Hub hub) {
        this.hub = hub;
        LimitService.Limit rate = LimitService.Limit.RATE_PARTY_CHANGES;
        hub.onUnlessMuted("party.invite", LimitService.Limit.RATE_PARTY, this::invite);
        hub.on("party.accept", rate, this::accept);
        hub.on("party.decline", rate, this::decline);
        hub.on("party.leave", rate, r -> {
            if (!leave(r.me())) {
                throw new Hub.Refusal("party.none");
            }
            return null;
        });
        hub.on("party.kick", rate, this::kick);
    }

    private PartyRec partyOf(String uuid) {
        return parties.get(partyOf.getOrDefault(uuid, ""));
    }

    private Js.Obj invite(Hub.Request r) {
        String me = r.me();
        String other = Hub.uuidArg(r.body());
        if (other.equals(me)) {
            throw new Hub.Refusal("party.self");
        }
        State.User u = hub.state.users.get(other);
        // whoever may neither invite the player nor know of the account hears the same as if there were none
        if (u == null || !hub.privacy.knownForParty(me, other)) {
            throw new Hub.Refusal("player.unknown");
        }
        PartyRec p = partyOf(me);
        if (p != null && !p.leader.equals(me)) {
            throw new Hub.Refusal("party.leader_invites");
        }
        if (p != null && p.members.contains(other)) {
            throw new Hub.Refusal("party.already_member", u.name);
        }
        // offline, invisible, blocked, banned and not allowed get the same answer: it must not tell which of them it is
        if (!hub.online(other) || !hub.privacy.mayInviteToParty(me, other)) {
            throw new Hub.Refusal("party.unavailable", u.name);
        }
        if (p == null) {
            p = new PartyRec(Hub.randomId(12), me);
            parties.put(p.id, p);
            partyOf.put(me, p.id);
        }
        if (!p.invited.containsKey(other) && p.members.size() + p.invited.size() >= hub.limits.get(LimitService.Limit.PARTY)) {
            throw new Hub.Refusal("party.full", hub.limits.text(LimitService.Limit.PARTY));
        }
        if (p.invited.put(other, System.currentTimeMillis()) == null) {
            hub.notices.add(other, Kind.PARTY_INVITE, me);
        }
        send(p);
        sendInvites(other);
        return null;
    }

    private Js.Obj accept(Hub.Request r) {
        String me = r.me();
        PartyRec p = parties.get(Js.str(r.body(), "id", ""));
        if (p == null || !p.invited.containsKey(me)) {
            throw new Hub.Refusal("party.invite_gone");
        }
        if (p.members.size() >= hub.limits.get(LimitService.Limit.PARTY)) {
            throw new Hub.Refusal("party.full", hub.limits.text(LimitService.Limit.PARTY));
        }
        leave(me);
        p.invited.remove(me);
        hub.notices.answered(me, Kind.PARTY_INVITE, p.leader);
        p.members.add(me);
        partyOf.put(me, p.id);
        send(p);
        sendInvites(me);
        return null;
    }

    private Js.Obj decline(Hub.Request r) {
        PartyRec p = parties.get(Js.str(r.body(), "id", ""));
        if (p != null) {
            hub.notices.answered(r.me(), Kind.PARTY_INVITE, p.leader);
            withdraw(p, r.me());
        }
        return null;
    }

    /** Ends the invitation of a player; false if there is none. */
    private boolean withdraw(PartyRec p, String invited) {
        if (p.invited.remove(invited) == null) {
            return false;
        }
        sendInvites(invited);
        if (!dissolveIfAlone(p)) {
            send(p);
        }
        return true;
    }

    private Js.Obj kick(Hub.Request r) {
        String other = Hub.uuidArg(r.body());
        PartyRec p = partyOf(r.me());
        if (p == null || !p.leader.equals(r.me())) {
            throw new Hub.Refusal("party.leader_kicks");
        }
        if (other.equals(r.me())) {
            throw new Hub.Refusal("party.leave_instead");
        }
        if (!withdraw(p, other)) {
            if (!p.members.contains(other)) {
                throw new Hub.Refusal("party.not_member");
            }
            leave(other);
        } else {
            hub.notices.takeBack(other, Kind.PARTY_INVITE, r.me());
        }
        return null;
    }

    /** Takes {@code uuid} out of its party; the next member leads if the leader left. False if not in a party. */
    boolean leave(String uuid) {
        PartyRec p = partyOf(uuid);
        if (p == null) {
            return false;
        }
        partyOf.remove(uuid);
        p.members.remove(uuid);
        hub.sendTo(uuid, Js.op("party").toString());
        if (p.members.isEmpty()) {
            dissolve(p);
            return true;
        }
        if (p.leader.equals(uuid)) {
            p.leader = p.members.iterator().next();
        }
        if (!dissolveIfAlone(p)) {
            send(p);
        }
        return true;
    }

    /** Ends what {@code me} and {@code other} share in parties: invitations in both directions and a common party. */
    void separate(String me, String other) {
        for (PartyRec p : List.copyOf(parties.values())) {
            String invited = p.leader.equals(me) ? other : p.leader.equals(other) ? me : null;
            if (invited != null) {
                withdraw(p, invited);
            }
        }
        PartyRec shared = partyOf(me);
        if (shared != null && shared.members.contains(other)) {
            leave(shared.leader.equals(me) ? other : me);
        }
    }

    /** A leader alone without open invitations: the party ends. */
    private boolean dissolveIfAlone(PartyRec p) {
        if (p.members.size() > 1 || !p.invited.isEmpty()) {
            return false;
        }
        for (String m : p.members) {
            partyOf.remove(m);
            hub.sendTo(m, Js.op("party").toString());
        }
        dissolve(p);
        return true;
    }

    private void dissolve(PartyRec p) {
        parties.remove(p.id);
        List<String> invited = new ArrayList<>(p.invited.keySet());
        p.invited.clear();
        for (String i : invited) {
            sendInvites(i);
        }
    }

    /** A player went offline or became invisible: leaves the party, and invitations to them end. */
    void gone(String uuid) {
        leave(uuid);
        dropInvites(uuid);
    }

    /** A player set who may invite them: the invitations of others end. */
    void recheck(String uuid) {
        for (PartyRec p : new ArrayList<>(parties.values())) {
            if (p.invited.containsKey(uuid) && !hub.privacy.mayInviteToParty(p.leader, uuid)) {
                withdraw(p, uuid);
            }
        }
    }

    private void dropInvites(String uuid) {
        boolean any = false;
        for (PartyRec p : new ArrayList<>(parties.values())) {
            if (p.invited.remove(uuid) != null) {
                any = true;
                if (!dissolveIfAlone(p)) {
                    send(p);
                }
            }
        }
        if (any) {
            sendInvites(uuid);
        }
    }

    void pruneInvites() {
        long now = System.currentTimeMillis();
        for (PartyRec p : new ArrayList<>(parties.values())) {
            List<String> expired = new ArrayList<>();
            p.invited.forEach((u, at) -> {
                if (now - at > inviteMs) {
                    expired.add(u);
                }
            });
            if (expired.isEmpty()) {
                continue;
            }
            expired.forEach(p.invited::remove);
            expired.forEach(this::sendInvites);
            if (!dissolveIfAlone(p)) {
                send(p);
            }
        }
    }

    // ------------------------------------------------------------------ views

    JsonObject json(String uuid) {
        PartyRec p = partyOf(uuid);
        return p == null ? null : party(p).json();
    }

    private Party party(PartyRec p) {
        List<Profile> members = new ArrayList<>();
        for (String m : p.members) {
            members.add(hub.accounts.profile(m));
        }
        List<Profile> invited = new ArrayList<>();
        for (String m : p.invited.keySet()) {
            invited.add(hub.accounts.profile(m));
        }
        return new Party(p.id, p.leader, members, invited);
    }

    JsonArray invitesJson(String uuid) {
        List<PartyInvite> l = new ArrayList<>();
        for (PartyRec p : parties.values()) {
            Long at = p.invited.get(uuid);
            if (at != null) {
                l.add(new PartyInvite(p.id, hub.accounts.profile(p.leader), p.members.size(), at));
            }
        }
        l.sort(Comparator.comparingLong(i -> -i.at));
        return Js.array(l, PartyInvite::json);
    }

    /** What the two share, on the player card. */
    void card(String me, String other, Js.Obj card) {
        PartyRec mine = partyOf(me);
        PartyRec theirs = partyOf(other);
        card.put("sameParty", mine != null && mine == theirs);
        card.put("invited", mine != null && mine.invited.containsKey(other));
        if (theirs != null && theirs.invited.containsKey(me)) {
            card.put("partyInvite", theirs.id);
        }
    }

    private void send(PartyRec p) {
        String msg = Js.op("party").put("party", party(p).json()).toString();
        for (String m : p.members) {
            hub.sendTo(m, msg);
        }
    }

    private void sendInvites(String uuid) {
        hub.sendTo(uuid, Js.op("party.invites").put("invites", invitesJson(uuid)).toString());
    }
}
