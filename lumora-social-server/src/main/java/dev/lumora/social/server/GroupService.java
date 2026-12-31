package dev.lumora.social.server;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.lumora.social.Conv;
import dev.lumora.social.Js;
import dev.lumora.social.Rules;
import dev.lumora.social.model.ConversationInfo;
import dev.lumora.social.model.Group;
import dev.lumora.social.model.Member;
import dev.lumora.social.model.Role;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** The groups everybody who runs the server can read, their members and roles. The encrypted ones are in {@link CircleService}. */
final class GroupService {
    private final Hub hub;
    private final State state;

    GroupService(Hub hub) {
        this.hub = hub;
        this.state = hub.state;
        LimitService.Limit rate = LimitService.Limit.RATE_GROUP_CHANGES;
        hub.onUnlessMuted("group.create", LimitService.Limit.RATE_GROUPS, this::create);
        hub.onUnlessMuted("group.update", rate, this::update);
        hub.on("group.delete", rate, r -> encrypted(r) ? hub.circles.delete(r) : delete(r));
        hub.onUnlessMuted("group.add", rate, this::add);
        hub.on("group.kick", rate, r -> encrypted(r) ? hub.circles.kick(r) : kick(r));
        hub.on("group.leave", rate, r -> {
            if (encrypted(r)) {
                return hub.circles.leave(r);
            }
            removeMember(groupArg(r), r.me());
            return null;
        });
        hub.onUnlessMuted("group.role.save", rate, this::saveRole);
        hub.on("group.role.delete", rate, this::deleteRole);
        hub.on("group.member.role", rate, this::memberRole);
    }

    private static boolean encrypted(Hub.Request r) {
        return CircleService.isId(Js.str(r.body(), "id", ""));
    }

    List<State.GroupRec> of(String uuid) {
        List<State.GroupRec> l = new ArrayList<>();
        for (State.GroupRec g : state.groups.values()) {
            if (g.members.containsKey(uuid)) {
                l.add(g);
            }
        }
        return l;
    }

    /** The group a request is about; it looks the same to outsiders whether it exists or not. */
    private State.GroupRec groupArg(Hub.Request r) {
        State.GroupRec g = state.groups.get(Js.str(r.body(), "id", ""));
        if (g == null || !g.members.containsKey(r.me())) {
            throw new Hub.Refusal("group.not_found");
        }
        return g;
    }

    private static boolean manages(State.GroupRec g, String uuid) {
        State.MemberRec m = g.members.get(uuid);
        if (m == null) {
            return false;
        }
        Role r = g.roles.get(m.role);
        return uuid.equals(g.owner) || (r != null && r.manage);
    }

    private Js.Obj create(Hub.Request r) {
        String me = r.me();
        JsonObject o = r.body();
        hub.conversations.checkPlainGroup();
        if (of(me).size() + hub.circles.of(me).size() >= hub.limits.get(LimitService.Limit.GROUPS)) {
            throw new Hub.Refusal("group.too_many", hub.limits.text(LimitService.Limit.GROUPS));
        }
        String name = Rules.clean(Js.str(o, "name", ""), hub.limits.size(LimitService.Limit.GROUP_NAME), false);
        if (name.isEmpty()) {
            throw new Hub.Refusal("group.name_missing");
        }
        State.GroupRec g = new State.GroupRec(Hub.randomId(12));
        g.name = name;
        g.description = Rules.clean(Js.str(o, "description", ""), hub.limits.size(LimitService.Limit.GROUP_DESCRIPTION), true);
        g.icon = Rules.icon(Js.str(o, "icon", "circle"));
        g.color = Rules.color(Js.num(o, "color", 0));
        g.owner = me;
        g.created = System.currentTimeMillis();
        g.roles.put(Role.OWNER, new Role(Role.OWNER, "Owner", "crown", 0xF5B342, true));
        g.roles.put(Role.MEMBER, new Role(Role.MEMBER, "Mitglied", "circle", 0x98A1AD, false));
        g.members.put(me, new State.MemberRec(Role.OWNER, g.created));
        state.groups.put(g.id, g);
        state.touch(g);
        hub.conversations.joined(me, Conv.group(g.id));
        send(g);
        hub.conversations.send(me, Conv.group(g.id));
        return r.ok().put("id", g.id);
    }

    private Js.Obj update(Hub.Request r) {
        JsonObject o = r.body();
        State.GroupRec g = groupArg(r);
        if (!manages(g, r.me())) {
            throw new Hub.Refusal("group.manage_edit");
        }
        // only what was sent: a lowered limit must not cut the texts of a group that changes its colour
        String name = Rules.clean(Js.str(o, "name", ""), hub.limits.size(LimitService.Limit.GROUP_NAME), false);
        if (!name.isEmpty()) {
            g.name = name;
        }
        String description = Js.str(o, "description", null);
        if (description != null) {
            g.description = Rules.clean(description, hub.limits.size(LimitService.Limit.GROUP_DESCRIPTION), true);
        }
        g.icon = Rules.icon(Js.str(o, "icon", g.icon));
        g.color = Rules.color(Js.num(o, "color", g.color));
        changed(g);
        return null;
    }

    private Js.Obj delete(Hub.Request r) {
        State.GroupRec g = groupArg(r);
        if (!g.owner.equals(r.me())) {
            throw new Hub.Refusal("group.owner_delete");
        }
        delete(g);
        return null;
    }

    private Js.Obj add(Hub.Request r) {
        State.GroupRec g = groupArg(r);
        String target = Hub.uuidArg(r.body());
        if (!manages(g, r.me())) {
            throw new Hub.Refusal("group.manage_add");
        }
        String refusal = hub.privacy.groupRefusal(r.me(), target);
        if (refusal != null) {
            throw refusal.equals("group.friends_only") ? new Hub.Refusal(refusal)
                    : new Hub.Refusal(refusal, hub.accounts.profile(target).name);
        }
        if (g.members.containsKey(target)) {
            throw new Hub.Refusal("group.already_member", hub.accounts.profile(target).name);
        }
        if (g.members.size() >= hub.limits.get(LimitService.Limit.GROUP_MEMBERS)) {
            throw new Hub.Refusal("group.full", hub.limits.text(LimitService.Limit.GROUP_MEMBERS));
        }
        if (of(target).size() >= hub.limits.get(LimitService.Limit.GROUPS)) {
            throw new Hub.Refusal("group.player_in_too_many", hub.accounts.profile(target).name);
        }
        g.members.put(target, new State.MemberRec(Role.MEMBER, System.currentTimeMillis()));
        hub.conversations.joined(target, Conv.group(g.id));
        changed(g);
        hub.conversations.send(target, Conv.group(g.id));
        hub.notice(target, "group.notice.added", r.client().profile.name, g.name);
        return null;
    }

    private Js.Obj kick(Hub.Request r) {
        State.GroupRec g = groupArg(r);
        String me = r.me();
        String target = Hub.uuidArg(r.body());
        if (!manages(g, me)) {
            throw new Hub.Refusal("group.manage_kick");
        }
        if (!g.members.containsKey(target) || target.equals(me)) {
            throw new Hub.Refusal("group.not_possible");
        }
        if (target.equals(g.owner) || (manages(g, target) && !me.equals(g.owner))) {
            throw new Hub.Refusal("group.owner_kicks_managers");
        }
        removeMember(g, target);
        hub.notice(target, "group.notice.kicked", g.name);
        return null;
    }

    private Js.Obj saveRole(Hub.Request r) {
        State.GroupRec g = groupArg(r);
        if (!g.owner.equals(r.me())) {
            throw new Hub.Refusal("group.role_edit");
        }
        JsonObject o = Js.obj(r.body(), "role");
        String name = Rules.clean(Js.str(o, "name", ""), Rules.ROLE_NAME_MAX, false);
        if (name.isEmpty()) {
            throw new Hub.Refusal("group.role_name_missing");
        }
        String id = Js.str(o, "id", null);
        if (id == null) {
            if (g.roles.size() >= hub.limits.get(LimitService.Limit.GROUP_ROLES)) {
                throw new Hub.Refusal("group.too_many_roles", hub.limits.text(LimitService.Limit.GROUP_ROLES));
            }
            id = Hub.randomId(8);
        } else if (!g.roles.containsKey(id)) {
            throw new Hub.Refusal("group.role_not_found");
        }
        boolean manage = id.equals(Role.OWNER) || Js.bool(o, "manage", false);
        g.roles.put(id, new Role(id, name, Rules.icon(Js.str(o, "icon", "circle")), Rules.color(Js.num(o, "color", 0)), manage));
        changed(g);
        return r.ok().put("id", id);
    }

    private Js.Obj deleteRole(Hub.Request r) {
        State.GroupRec g = groupArg(r);
        String id = Js.str(r.body(), "roleId", "");
        if (!g.owner.equals(r.me())) {
            throw new Hub.Refusal("group.role_delete");
        }
        if (id.equals(Role.OWNER) || id.equals(Role.MEMBER) || g.roles.remove(id) == null) {
            throw new Hub.Refusal("group.role_fixed");
        }
        for (State.MemberRec m : g.members.values()) {
            if (m.role.equals(id)) {
                m.role = Role.MEMBER;
            }
        }
        changed(g);
        return null;
    }

    private Js.Obj memberRole(Hub.Request r) {
        State.GroupRec g = groupArg(r);
        String me = r.me();
        String target = Hub.uuidArg(r.body());
        String roleId = Js.str(r.body(), "roleId", "");
        State.MemberRec m = g.members.get(target);
        Role role = g.roles.get(roleId);
        if (m == null || role == null) {
            throw new Hub.Refusal("group.role_missing");
        }
        if (roleId.equals(Role.OWNER)) {
            if (!g.owner.equals(me) || target.equals(me)) {
                throw new Hub.Refusal("group.owner_transfer");
            }
            g.members.get(me).role = Role.MEMBER;
            m.role = Role.OWNER;
            g.owner = target;
        } else {
            if (target.equals(g.owner)) {
                throw new Hub.Refusal("group.owner_keeps_role");
            }
            boolean owner = g.owner.equals(me);
            if (!owner && (!manages(g, me) || role.manage || manages(g, target))) {
                throw new Hub.Refusal("group.role_owner_only");
            }
            m.role = roleId;
        }
        changed(g);
        return null;
    }

    /** Takes somebody out of the group; it goes on without them, or ends if nobody is left. */
    void removeMember(State.GroupRec g, String uuid) {
        g.members.remove(uuid);
        state.leave(uuid, Conv.group(g.id));
        hub.sendTo(uuid, removed(g));
        if (g.members.isEmpty()) {
            delete(g);
            return;
        }
        if (uuid.equals(g.owner)) {
            // hand over to the longest-serving managing member, else the longest-serving member
            String next = null;
            for (Map.Entry<String, State.MemberRec> m : g.members.entrySet()) {
                Role role = g.roles.get(m.getValue().role);
                if (role != null && role.manage) {
                    next = m.getKey();
                    break;
                }
            }
            if (next == null) {
                next = g.members.keySet().iterator().next();
            }
            g.owner = next;
            g.members.get(next).role = Role.OWNER;
            hub.notice(next, "group.notice.owner", g.name);
        }
        changed(g);
    }

    private void delete(State.GroupRec g) {
        state.groups.remove(g.id);
        state.touch(g);
        hub.conversations.delete(Conv.group(g.id));
        for (String m : g.members.keySet()) {
            hub.sendTo(m, removed(g));
        }
    }

    private void changed(State.GroupRec g) {
        state.touch(g);
        send(g);
    }

    // ------------------------------------------------------------------ views

    private Group group(State.GroupRec g) {
        List<Member> members = new ArrayList<>();
        for (Map.Entry<String, State.MemberRec> m : g.members.entrySet()) {
            members.add(new Member(hub.accounts.ranked(m.getKey()), m.getValue().role, m.getValue().joined));
        }
        return new Group(g.id, g.name, g.description, g.icon, g.color, g.owner, new ArrayList<>(g.roles.values()), members, g.created);
    }

    void welcome(String uuid, JsonArray groups, List<ConversationInfo> convs) {
        for (State.GroupRec g : of(uuid)) {
            groups.add(group(g).json());
            convs.add(hub.conversations.info(uuid, Conv.group(g.id)));
        }
    }

    /** The names of the groups both are in. */
    JsonArray shared(String me, String other) {
        JsonArray shared = new JsonArray();
        for (State.GroupRec g : of(me)) {
            if (g.members.containsKey(other)) {
                shared.add(g.name);
            }
        }
        return shared;
    }

    void send(State.GroupRec g) {
        String msg = Js.op("group").put("group", group(g).json()).toString();
        for (String m : g.members.keySet()) {
            hub.sendTo(m, msg);
        }
    }

    private static String removed(State.GroupRec g) {
        return Js.op("group.removed").put("id", g.id).toString();
    }
}
