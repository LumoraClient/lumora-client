package dev.lumora.social.server;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import dev.lumora.social.Conv;
import dev.lumora.social.Js;
import dev.lumora.social.Rules;
import dev.lumora.social.model.ChatMessage;
import dev.lumora.social.model.Rank;
import dev.lumora.social.model.Role;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * What the REST service asks of the social server. Changes are stored first and take effect after that, so a failure
 * means that nothing happened; {@link AccountService#admin} keeps them apart from each other and from reading the store.
 */
final class SocialAdmin implements SocialApi {
    private static final Set<String> KINDS = Set.of("warning", "mute", "ban");
    private static final int REASON_MAX = 500;
    private static final int NOTE_MAX = 500;
    private static final int REPORTS_PAGE = 50;

    final Hub hub;
    private final State state;
    private final Object admin;

    SocialAdmin(Hub hub) {
        this.hub = hub;
        this.state = hub.state;
        this.admin = hub.accounts.admin;
    }

    // ------------------------------------------------------------------ the own account

    @Override
    public JsonObject me(String uuid) {
        synchronized (hub) {
            State.User u = state.users.get(uuid);
            if (u == null) {
                return null;
            }
            return Js.obj().put("uuid", uuid).put("name", hub.accounts.self(uuid).name).put("rank", hub.accounts.rank(uuid).id)
                    .put("firstSeen", u.firstSeen).put("deletion", hub.deletions.json(uuid)).put("sanctions", inForce(uuid)).json();
        }
    }

    private JsonArray inForce(String uuid) {
        JsonArray a = Js.array(hub.accounts.inForce(uuid), s -> own(s).json());
        if (hub.accounts.lockedOut(uuid)) {
            a.add(Js.obj().put("kind", "ban").put("reason", "").put("issued", 0).put("expires", 0).json());
        }
        return a;
    }

    /** A punishment as the punished account sees it: without the moderator. */
    private static Js.Obj own(Persistence.Sanction s) {
        return Js.obj().put("kind", s.kind()).put("reason", s.reason()).put("issued", s.issued()).put("expires", s.expires());
    }

    @Override
    public JsonObject export(String uuid) throws IOException {
        if (me(uuid) == null) {
            return null;
        }
        hub.flush(); // what was just written is part of it
        Persistence.Stored stored = hub.store.stored(uuid);
        List<Persistence.Sanction> sanctions = hub.store.sanctions(uuid);
        Map<String, Integer> packages = hub.devices.packages(uuid);
        Js.Obj o = Js.obj().put("format", 1).put("created", System.currentTimeMillis());
        synchronized (hub) {
            if (!state.users.containsKey(uuid)) {
                return null; // deleted meanwhile
            }
            exportAccount(o, uuid, stored);
            exportRelations(o, uuid);
            exportGroups(o, uuid);
            exportConversations(o, uuid, stored);
            o.put("keys", hub.devices.export(uuid, packages));
            o.put("encryptedChats", hub.chat.export(uuid, stored.entries()));
            o.put("encryptedGroups", hub.circles.export(uuid));
            o.put("profile", hub.profiles.export(uuid));
            o.put("notifications", hub.notices.list(uuid));
            o.put("discover", hub.discover.export(uuid));
            o.put("files", hub.files.export(uuid));
        }
        // off the lock: this can be a lot
        return o.put("messages", Js.array(stored.messages(), m -> Js.obj().put("id", m.id).put("conversation", m.conv)
                        .put("text", m.text).put("at", m.at).put("editedAt", m.editedAt).put("deleted", m.deleted).json()))
                .put("sanctions", Js.array(sanctions, s -> own(s).put("lifted", s.lifted()).json()))
                .put("reports", Js.array(stored.reports(), SocialAdmin::ownReport))
                .put("log", Js.array(stored.audits(), SocialAdmin::audit)).json();
    }

    /** A report as the account that made it sees it: without the moderator and what they noted. */
    private static JsonObject ownReport(Persistence.Report r) {
        return Js.obj().put("id", r.id()).put("target", r.target()).put("reason", r.reason()).put("text", r.text())
                .put("messages", Persistence.Said.json(r.messages()))
                .put("created", r.created()).put("status", r.open() ? "open" : "closed").json();
    }

    /** Whom a moderator punished or looked into says something about them and not about the moderator. */
    private static JsonObject audit(Persistence.Audit a) {
        Js.Obj o = Js.obj().put("at", a.at()).put("action", a.action());
        boolean aboutOthers = a.action().startsWith("sanction") || a.action().equals("report_closed")
                || a.action().equals("profile_cleared");
        return (aboutOthers ? o : o.put("target", a.target()).put("detail", a.detail())).json();
    }

    private void exportAccount(Js.Obj o, String uuid, Persistence.Stored stored) {
        State.User u = state.users.get(uuid);
        JsonArray names = new JsonArray();
        stored.names().forEach((name, since) -> names.add(Js.obj().put("name", name).put("since", since).json()));
        o.put("account", Js.obj().put("uuid", uuid).put("name", hub.accounts.self(uuid).name).put("rank", hub.accounts.rank(uuid).id)
                .put("firstSeen", u.firstSeen).put("lastSeen", u.lastSeen).put("lastVisible", u.lastVisible).put("names", names)
                .put("deletion", hub.deletions.json(uuid)).json());
        o.put("settings", hub.accounts.settingsJson(uuid));
        o.put("privacy", withoutOp(hub.privacySettings.json(uuid)));
    }

    private void exportRelations(Js.Obj o, String uuid) {
        o.put("friends", people(state.friends.getOrDefault(uuid, Map.of()), "since"));
        JsonObject sorted = withoutOp(hub.sorting.all(uuid).json());
        sorted.remove("full");
        o.put("sorted", sorted);
        o.put("requests", hub.friends.requestsJson(uuid));
        o.put("requestsNotBefore", people(state.cooldowns.getOrDefault(uuid, Map.of()), "until"));
        o.put("blocked", people(state.blocks.getOrDefault(uuid, Map.of()), "since"));
    }

    /** What clients get as a message, here as a part of something. */
    private static JsonObject withoutOp(JsonObject o) {
        o.remove("op");
        return o;
    }

    private JsonArray people(Map<String, Long> times, String time) {
        JsonArray a = new JsonArray();
        times.forEach((u, at) -> a.add(Js.obj().put("uuid", u).put("name", hub.accounts.profile(u).name).put(time, at).json()));
        return a;
    }

    private void exportGroups(Js.Obj o, String uuid) {
        o.put("groups", Js.array(hub.groups.of(uuid), g -> {
            State.MemberRec m = g.members.get(uuid);
            Role r = g.roles.get(m.role);
            return Js.obj().put("id", g.id).put("name", g.name).put("role", r == null ? m.role : r.name)
                    .put("owner", uuid.equals(g.owner)).put("joined", m.joined).json();
        }));
    }

    /** The conversations of the account and those it wrote in: with whom or in which group, how far it read, if it is muted. */
    private void exportConversations(Js.Obj o, String uuid, Persistence.Stored stored) {
        Map<String, Long> reads = state.reads.getOrDefault(uuid, Map.of());
        Set<String> muted = state.muted.getOrDefault(uuid, Set.of());
        Set<String> archived = state.archived.getOrDefault(uuid, Set.of());
        Set<String> convs = new TreeSet<>(reads.keySet());
        convs.addAll(muted);
        convs.addAll(archived);
        stored.messages().forEach(m -> convs.add(m.conv));
        o.put("conversations", Js.array(new ArrayList<>(convs), conv -> {
            Js.Obj c = Js.obj().put("id", conv).put("read", reads.getOrDefault(conv, 0L)).put("muted", muted.contains(conv))
                    .put("archived", archived.contains(conv));
            String other = Conv.isDm(conv) ? Conv.other(conv, uuid) : null;
            if (other != null) {
                c.put("with", hub.accounts.profile(other).json());
            }
            State.GroupRec g = Conv.isGroup(conv) ? state.groups.get(Conv.groupId(conv)) : null;
            // a group may have a new name since the account left it, which is not its business
            return (g != null && g.members.containsKey(uuid) ? c.put("group", g.name) : c).json();
        }));
    }

    @Override
    public JsonObject devices(String uuid) {
        synchronized (hub) {
            return Js.obj().put("pcs", hub.devices.pcs(uuid)).json();
        }
    }

    @Override
    public void revokeDevice(String uuid, String pc) throws IOException {
        hub.devices.revoke(uuid, pc);
    }

    @Override
    public JsonObject sessions(String uuid) {
        synchronized (hub) {
            return Js.obj().put("sessions", Js.array(hub.sessions(uuid), c -> Js.obj().put("id", c.id).put("kind", c.kind)
                    .put("since", c.since).put("device", orNull(c.device)).json())).json();
        }
    }

    @Override
    public boolean endSession(String uuid, String id) {
        synchronized (hub) {
            for (Hub.Client c : hub.sessions(uuid)) {
                if (c.id.equals(id)) {
                    hub.end(c, false, "account.session_ended");
                    return true;
                }
            }
            return false;
        }
    }

    @Override
    public long requestDeletion(String uuid) throws IOException {
        hub.flush(); // the job refers to the stored account
        synchronized (admin) {
            Persistence.Deletion d;
            synchronized (hub) {
                if (!state.users.containsKey(uuid)) {
                    throw new Hub.Refusal("player.unknown");
                }
                d = hub.deletions.of(uuid);
            }
            if (d != null) {
                return d.due();
            }
            long now = System.currentTimeMillis();
            d = new Persistence.Deletion(now, now + DeletionService.graceMs);
            hub.store.addDeletion(uuid, d);
            synchronized (hub) {
                hub.deletions.add(uuid, d);
                hub.audit(uuid, "deletion_requested", null, null);
            }
            return d.due();
        }
    }

    @Override
    public boolean cancelDeletion(String uuid) throws IOException {
        synchronized (admin) {
            Persistence.Deletion d;
            synchronized (hub) {
                d = hub.deletions.remove(uuid); // first, or it could start while the store is asked
            }
            if (d == null) {
                return false;
            }
            try {
                hub.store.removeDeletion(uuid);
            } catch (IOException | RuntimeException e) {
                synchronized (hub) {
                    hub.deletions.add(uuid, d);
                }
                throw e;
            }
            synchronized (hub) {
                hub.accounts.send(uuid);
                hub.audit(uuid, "deletion_cancelled", null, null);
            }
            return true;
        }
    }

    // ------------------------------------------------------------------ punishments

    @Override
    public JsonObject sanctions(String uuid) throws IOException {
        return Js.obj().put("sanctions", Js.array(hub.store.sanctions(uuid), SocialAdmin::entry)).json();
    }

    private static JsonObject entry(Persistence.Sanction s) {
        return Js.obj().put("id", s.id()).put("kind", s.kind()).put("reason", s.reason()).put("by", orNull(s.by()))
                .put("issued", s.issued()).put("expires", s.expires())
                .put("lifted", s.lifted() == 0 ? JsonNull.INSTANCE : new com.google.gson.JsonPrimitive(s.lifted()))
                .put("liftedBy", orNull(s.liftedBy())).json();
    }

    private static JsonElement orNull(String s) {
        return s == null ? JsonNull.INSTANCE : Js.prim(s);
    }

    @Override
    public JsonObject sanction(String by, String uuid, String kind, String reason, long expires) throws IOException {
        String why = Rules.clean(reason, REASON_MAX, false);
        long now = System.currentTimeMillis();
        if (!KINDS.contains(kind) || why.isEmpty() || expires != 0 && expires <= now) {
            throw new Hub.Refusal("sanction.invalid");
        }
        synchronized (admin) {
            hub.accounts.load(); // a rank may just have been taken away
            synchronized (hub) {
                if (!state.users.containsKey(uuid)) {
                    throw new Hub.Refusal("player.unknown");
                }
                checkRank(by, uuid);
            }
            Persistence.Sanction s = hub.store.addSanction(new Persistence.Sanction(0, uuid, kind, why, by, now, expires, 0, null));
            synchronized (hub) {
                hub.accounts.punish(s);
                // the reason stays with the punishment and goes with it
                hub.audit(by, "sanction", uuid, kind + (expires == 0 ? "" : " until " + expires));
            }
            return entry(s);
        }
    }

    @Override
    public boolean lift(String by, long id) throws IOException {
        synchronized (admin) {
            hub.accounts.load();
            Persistence.Sanction s;
            synchronized (hub) {
                s = hub.accounts.inForce(id);
                if (s == null) {
                    return false;
                }
                checkRank(by, s.uuid());
            }
            if (!hub.store.liftSanction(id, by, System.currentTimeMillis())) {
                return false; // ended just now
            }
            synchronized (hub) {
                hub.accounts.lifted(s);
                hub.audit(by, "sanction_lifted", s.uuid(), s.kind());
            }
            return true;
        }
    }

    /** The right may have been taken away since the caller looked at it. */
    private void checkModerator(String by) {
        if (!hub.accounts.allowed(by, AccountApi.MODERATE)) {
            throw new Hub.Refusal("not_allowed");
        }
    }

    /** Only against accounts of a lower rank, and never for or against oneself. */
    private void checkRank(String by, String target) {
        checkModerator(by);
        if (by.equals(target)) {
            throw new Hub.Refusal("sanction.self");
        }
        if (hub.accounts.rank(by).compareTo(hub.accounts.rank(target)) <= 0) {
            throw new Hub.Refusal("sanction.rank");
        }
    }

    // ------------------------------------------------------------------ reports

    /**
     * Whether a moderator sees a report: never one about the own account, and one about somebody of the same or a higher
     * rank only as the founder. Whoever may not act on it does not learn of it either.
     */
    private boolean sees(String by, Persistence.Report r) {
        Rank rank = hub.accounts.rank(by);
        return !by.equals(r.target()) && (rank == Rank.FOUNDER || rank.compareTo(hub.accounts.rank(r.target())) > 0);
    }

    @Override
    public JsonObject reports(String by, boolean open, long before) throws IOException {
        hub.flush(); // one that was just made is there too
        List<Persistence.Report> page = new ArrayList<>();
        boolean end = false;
        while (page.size() <= REPORTS_PAGE && !end) {
            List<Persistence.Report> next = hub.store.reports(open, before, REPORTS_PAGE + 1);
            end = next.size() <= REPORTS_PAGE;
            synchronized (hub) {
                checkModerator(by);
                next.stream().filter(r -> sees(by, r)).forEach(page::add);
            }
            before = next.isEmpty() ? 0 : next.get(next.size() - 1).id();
        }
        synchronized (hub) {
            return Js.obj().put("reports", Js.array(page.subList(0, Math.min(REPORTS_PAGE, page.size())), this::report))
                    .put("more", page.size() > REPORTS_PAGE).json();
        }
    }

    @Override
    public JsonObject profile(String by, String uuid) {
        synchronized (hub) {
            checkRank(by, uuid);
            if (!state.users.containsKey(uuid)) {
                return null;
            }
            JsonObject p = state.shownProfile(uuid).json(); // that there is another one tells that the player is invisible
            p.remove("count");
            return Js.obj().put("profile", p).json();
        }
    }

    @Override
    public boolean clearProfile(String by, String uuid) throws IOException {
        synchronized (admin) {
            hub.accounts.load(); // a rank may just have been taken away
            synchronized (hub) {
                checkRank(by, uuid);
                if (!state.users.containsKey(uuid) || !hub.profiles.clear(uuid)) {
                    return false;
                }
                hub.audit(by, "profile_cleared", uuid, null);
            }
        }
        hub.flush();
        return true;
    }

    @Override
    public JsonObject reportedFile(String by, long id, String file) throws IOException {
        // the one with this id is the first below the next one
        List<Persistence.Report> found = new ArrayList<>(hub.store.reports(true, id + 1, 1));
        found.addAll(hub.store.reports(false, id + 1, 1));
        synchronized (hub) {
            checkModerator(by);
            boolean part = found.stream().filter(r -> r.id() == id && sees(by, r)).flatMap(r -> r.messages().stream())
                    .flatMap(s -> s.files().asList().stream()).anyMatch(f -> file.equals(Js.str(f.getAsJsonObject(), "id", null)));
            Js.Obj ticket = part ? hub.files.forModerator(by, file) : null;
            return ticket == null ? null : ticket.json();
        }
    }

    private JsonObject report(Persistence.Report r) {
        return Js.obj().put("id", r.id()).put("reporter", person(r.reporter())).put("target", person(r.target())).put("reason", r.reason())
                .put("text", r.text()).put("messages", Persistence.Said.json(r.messages())).put("created", r.created()).put("status", r.open() ? "open" : "closed").put("closed", r.closed())
                .put("closedBy", person(r.closedBy())).put("note", r.note() == null ? "" : r.note()).json();
    }

    private JsonElement person(String uuid) {
        return uuid == null ? JsonNull.INSTANCE : hub.accounts.profile(uuid).json();
    }

    @Override
    public JsonObject closeReport(String by, long id, String note) throws IOException {
        String why = Rules.clean(note, NOTE_MAX, true);
        hub.flush(); // it may have been made just now
        synchronized (admin) {
            hub.accounts.load(); // a rank may just have been taken away
            synchronized (hub) {
                checkModerator(by);
                Persistence.Report r = state.reports.get(id);
                if (r == null || !r.open() || !sees(by, r)) {
                    return null;
                }
            }
            Persistence.Report r = hub.store.closeReport(id, by, why, System.currentTimeMillis());
            if (r == null) {
                return null; // gone with an account just now
            }
            synchronized (hub) {
                state.reports.computeIfPresent(id, (k, old) -> ReportService.kept(r) ? r : null);
                hub.audit(by, "report_closed", r.target(), null);
                return report(r);
            }
        }
    }

    // ------------------------------------------------------------------ limits

    @Override
    public JsonObject settings() {
        synchronized (hub) {
            return hub.limits.json();
        }
    }

    @Override
    public void changeSetting(String by, String key, long value) throws IOException {
        LimitService.Limit l = LimitService.check(key, value);
        synchronized (admin) {
            hub.accounts.load(); // the right may just have been taken away
            synchronized (hub) {
                if (!hub.accounts.allowed(by, AccountApi.SETTINGS)) {
                    throw new Hub.Refusal("not_allowed");
                }
            }
            store(l, value, by);
        }
    }

    /** Stores a limit and applies it, whoever it is. */
    void store(LimitService.Limit l, long value, String by) throws IOException {
        synchronized (admin) {
            hub.store.saveSetting(l.key, value == l.standard() ? null : value, by);
            synchronized (hub) {
                hub.limits.set(l, value);
                hub.audit(by, "limit", null, l.key + "=" + value);
            }
        }
    }
}
