package dev.lumora.core.cosmetics;

import dev.lumora.core.cosmetics.anim.Animation;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Players who perform a synced emote together. Nothing about it is sent: a client only hears who started which emote,
 * and whoever starts the same one close enough to somebody who is performing it joins in. Every client works that out
 * for the players it sees, so on every screen they move in time, however long the messages took.
 * <p>
 * Once a tick on the client thread.
 */
final class EmoteGroups {
    /** A player with a synced emote, and when it was started. */
    record Performer(UUID id, EmoteDefinition emote, double start, double x, double y, double z) {
    }

    /** What a performer shows: {@code keyframes} since {@code start}; {@code waiting} for a partner. */
    record Part(Animation keyframes, double start, boolean waiting) {
    }

    /** Whether a part has come to its end (with the beat that is not simply its length). */
    interface End {
        boolean reached(EmoteDefinition emote, Part part, double now);
    }

    private static final class Entry {
        Performer performer;
        Part part;
        UUID partner;
    }

    private final Map<UUID, Entry> entries = new HashMap<>();
    private final End end;

    EmoteGroups(End end) {
        this.end = end;
    }

    /** What somebody shows who performs {@code e} alone. */
    static Part alone(EmoteDefinition e, double start) {
        return e.sync() == SyncType.PARTNER ? new Part(e.waiting() == null ? e.keyframes() : e.waiting(), start, true)
                : new Part(e.keyframes(), start, false);
    }

    void clear() {
        entries.clear();
    }

    /** All players with a synced emote right now. */
    void update(List<Performer> performers, double now) {
        Set<UUID> present = new HashSet<>();
        List<Performer> joining = new ArrayList<>();
        for (Performer p : performers) {
            present.add(p.id);
            Entry known = entries.get(p.id);
            if (known != null && known.performer.emote == p.emote && known.performer.start == p.start) {
                known.performer = p; // may have moved
            } else {
                leave(p.id, now);
                joining.add(p);
            }
        }
        for (UUID id : List.copyOf(entries.keySet())) {
            if (!present.contains(id)) {
                leave(id, now);
            }
        }
        joining.sort(Comparator.comparingDouble(Performer::start));
        for (Performer p : joining) {
            join(p, now);
        }
    }

    private void leave(UUID id, double now) {
        Entry gone = entries.remove(id);
        Entry other = gone == null || gone.partner == null ? null : entries.get(gone.partner);
        if (other != null) {
            other.partner = null;
            if (other.part.keyframes().loop() == Animation.Loop.LOOP) {
                other.part = alone(other.performer.emote, now); // waits again; what plays once is played to its end
            }
        }
    }

    private void join(Performer p, double now) {
        Entry mine = new Entry();
        mine.performer = p;
        mine.part = alone(p.emote, p.start);
        Entry with = null;
        for (Entry e : entries.values()) {
            if (open(e, p.emote, p.x, p.y, p.z, now) && (with == null || e.part.start() < with.part.start())) {
                with = e;
            }
        }
        if (with != null && p.emote.sync() == SyncType.PARTNER) {
            with.part = new Part(p.emote.keyframes(), p.start, false);
            with.partner = p.id;
            mine.part = new Part(p.emote.partner(), p.start, false);
            mine.partner = with.performer.id;
        } else if (with != null) {
            mine.part = with.part;
        }
        entries.put(p.id, mine);
    }

    /** Whether somebody at this place who starts {@code emote} now would join {@code e}. */
    private boolean open(Entry e, EmoteDefinition emote, double x, double y, double z, double now) {
        Performer p = e.performer;
        double dx = p.x - x;
        double dy = p.y - y;
        double dz = p.z - z;
        double range = emote.sync().range;
        return p.emote == emote && dx * dx + dy * dy + dz * dz <= range * range
                && (emote.sync() != SyncType.PARTNER || e.part.waiting()) && !end.reached(emote, e.part, now);
    }

    /** The part of a player in the emote started at {@code start}, {@code null} if not known (yet). */
    Part part(UUID id, double start) {
        Entry e = entries.get(id);
        return e == null || e.performer.start != start ? null : e.part;
    }

    /** The emote of {@code id} that somebody at this place could join, or {@code null}. */
    EmoteDefinition joinable(UUID id, double x, double y, double z, double now) {
        Entry e = entries.get(id);
        return e != null && open(e, e.performer.emote, x, y, z, now) ? e.performer.emote : null;
    }
}
