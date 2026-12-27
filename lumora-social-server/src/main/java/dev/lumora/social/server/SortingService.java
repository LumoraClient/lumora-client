package dev.lumora.social.server;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.lumora.social.Js;
import dev.lumora.social.Rules;
import dev.lumora.social.model.Folder;
import dev.lumora.social.model.FriendMeta;
import dev.lumora.social.model.FriendMetas;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * How players sort their friends: favorites, order, colors, folders. Nobody else ever sees it, and names of folders, notes
 * and tags never get here: they stay on the computer of the player.
 */
final class SortingService {
    private static final String CAP = "friend.meta";

    private final Hub hub;
    private final State state;

    SortingService(Hub hub) {
        this.hub = hub;
        this.state = hub.state;
        hub.on("friend.meta", LimitService.Limit.RATE_SORTING, this::meta);
        hub.on("friend.order", LimitService.Limit.RATE_SORTING, this::order);
        hub.on("friend.folder.save", LimitService.Limit.RATE_SORTING, this::saveFolder);
        hub.on("friend.folder.delete", LimitService.Limit.RATE_SORTING, this::deleteFolder);
    }

    /** What the request does not name stays. */
    private Js.Obj meta(Hub.Request r) {
        String friend = Hub.uuidArg(r.body());
        if (!hub.privacy.friends(r.me(), friend)) {
            throw new Hub.Refusal("friend.not_friend");
        }
        FriendMeta m = state.metaOf(r.me(), friend).with(r.body());
        List<Integer> folders = m.folders.stream().filter(state.foldersOf(r.me())::containsKey).sorted().toList();
        if (state.sort(r.me(), friend, new FriendMeta(m.favorite, m.pinned, m.position, m.color, folders))) {
            tell(r.me(), List.of(friend), false);
        }
        return null;
    }

    /** The friends in this order, before all others if those have a later position. */
    private Js.Obj order(Hub.Request r) {
        JsonElement uuids = r.body().get("uuids");
        if (uuids == null || !uuids.isJsonArray()) {
            throw new Hub.Refusal("player.invalid");
        }
        Set<String> order = new LinkedHashSet<>();
        for (JsonElement e : uuids.getAsJsonArray()) {
            String uuid = e.isJsonPrimitive() ? Rules.uuid(e.getAsString()) : null;
            if (uuid != null && hub.privacy.friends(r.me(), uuid)) { // may have ended meanwhile
                order.add(uuid);
            }
        }
        List<String> changed = new ArrayList<>();
        int position = 0;
        for (String friend : order) {
            position += Rules.POSITION_STEP;
            if (state.sort(r.me(), friend, state.metaOf(r.me(), friend).withPosition(position))) {
                changed.add(friend);
            }
        }
        if (!changed.isEmpty()) {
            tell(r.me(), changed, false);
        }
        return null;
    }

    private Js.Obj saveFolder(Hub.Request r) {
        JsonObject o = r.body();
        String me = r.me();
        Map<Integer, Folder> own = state.foldersOf(me);
        Folder old = null;
        int id;
        if (o.has("id")) {
            id = Folder.id(Js.num(o, "id", 0));
            old = own.get(id);
            if (old == null) {
                throw new Hub.Refusal("friend.folder_not_found");
            }
        } else {
            if (own.size() >= hub.limits.get(LimitService.Limit.FOLDERS)) {
                throw new Hub.Refusal("friend.too_many_folders", hub.limits.text(LimitService.Limit.FOLDERS));
            }
            // never one that was used before: a name kept on another computer would come back with it
            id = state.users.get(me).nextFolder++;
            state.touch(State.Part.USER, me);
        }
        Folder f = new Folder(id, Rules.position(Js.num(o, "position", old == null ? 0 : old.position)),
                Rules.markColor(Js.num(o, "color", old == null ? 0 : old.color)), Js.str(o, "icon", old == null ? "" : old.icon));
        if (!f.equals(old)) {
            state.folder(me, f);
            tell(me, List.of(), true);
        }
        return r.ok().put("id", id);
    }

    private Js.Obj deleteFolder(Hub.Request r) {
        String me = r.me();
        int id = Folder.id(Js.num(r.body(), "id", 0));
        if (!state.dropFolder(me, id)) {
            throw new Hub.Refusal("friend.folder_not_found");
        }
        List<String> changed = new ArrayList<>();
        for (Map.Entry<String, FriendMeta> e : List.copyOf(state.metas.getOrDefault(me, Map.of()).entrySet())) {
            if (state.sort(me, e.getKey(), e.getValue().withoutFolder(id))) {
                changed.add(e.getKey());
            }
        }
        tell(me, changed, true);
        return null;
    }

    /** Tells the player's own clients how these friends are sorted now, and with {@code folders} all folders. */
    void tell(String uuid, Collection<String> friends, boolean folders) {
        if (!hub.online(uuid)) {
            return;
        }
        Map<String, FriendMeta> now = new HashMap<>();
        for (String f : friends) {
            FriendMeta m = state.metaOf(uuid, f);
            now.put(f, m.isEmpty() ? null : m);
        }
        hub.sendTo(uuid, CAP, FriendMetas.push(false, now, folders ? all(uuid).folders : null).toString());
    }

    FriendMetas all(String uuid) {
        return new FriendMetas(state.metas.getOrDefault(uuid, Map.of()), new ArrayList<>(state.foldersOf(uuid).values()));
    }

    void welcome(Hub.Client c) {
        if (c.caps.contains(CAP)) {
            c.conn.send(all(c.profile.uuid).json().toString());
        }
    }
}
