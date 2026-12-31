package dev.lumora.social.alerts;

import dev.lumora.social.model.Friend;
import dev.lumora.social.model.Presence;
import dev.lumora.social.model.StatusText;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Notices what friends do from one list to the next. It sees only what the server tells about them, so it can never say more
 * than the friend allows: who hides the server just plays, who is invisible has left. Not safe for several threads.
 */
public final class FriendWatch {
    /** So long the same is not said again about a friend, who may be starting the game anew. */
    static final long AGAIN_MS = 60_000;

    /** @param detail the address, or null */
    public record Change(AlertKind kind, Friend friend, String detail) {
    }

    private record Seen(Presence presence, StatusText status) {
    }

    private final Map<String, Seen> known = new HashMap<>();
    private final Map<String, Long> said = new HashMap<>();

    /** @param tell false if this is only what there is, e.g. right after the login */
    public List<Change> look(Collection<Friend> friends, boolean tell, long now) {
        Map<String, Seen> next = new HashMap<>();
        List<Change> out = new ArrayList<>();
        for (Friend f : friends) {
            Seen seen = new Seen(f.presence, f.statusText);
            next.put(f.profile.uuid, seen);
            Seen before = known.get(f.profile.uuid);
            if (tell && before != null) {
                compare(f, before, seen, now, out);
            }
        }
        known.clear();
        known.putAll(next);
        said.values().removeIf(at -> now - at >= AGAIN_MS);
        return out;
    }

    private void compare(Friend f, Seen before, Seen seen, long now, List<Change> out) {
        Presence a = before.presence;
        Presence b = seen.presence;
        if (a.online() != b.online()) {
            add(b.online() ? AlertKind.ONLINE : AlertKind.OFFLINE, f, null, now, out);
        }
        if (b.state == Presence.State.MULTIPLAYER && !b.detail.isEmpty() && !(a.state == b.state && a.detail.equals(b.detail))) {
            add(AlertKind.SERVER, f, b.detail, now, out);
        }
        if (a.online() && b.online()) {
            boolean text = seen.status != null && !Objects.equals(before.status, seen.status);
            // that nobody is at the computer is no choice of the friend
            boolean mode = a.afk == 0 && b.afk == 0 && !a.mode.equals(b.mode);
            if (text || mode) {
                add(AlertKind.STATUS, f, null, now, out);
            }
        }
    }

    private void add(AlertKind k, Friend f, String detail, long now, List<Change> out) {
        String key = f.profile.uuid + k.id + (detail == null ? "" : detail);
        Long last = said.get(key);
        if (last == null || now - last >= AGAIN_MS) {
            said.put(key, now);
            out.add(new Change(k, f, detail));
        }
    }
}
