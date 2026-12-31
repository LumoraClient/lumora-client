package dev.lumora.social.alerts;

import dev.lumora.social.model.Notice;
import dev.lumora.social.model.Profile;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.Predicate;

/**
 * The history: what the server keeps, and what happened since the start. The second part is only in memory, because it says
 * when friends come and go. It never holds the text of a message or the address of a server, so that nothing stays here
 * that a friend may take back. Not safe for several threads.
 */
public final class AlertLog {
    static final int MAX = 100;

    /**
     * @param id     the one of the server, or a negative one for what is only here
     * @param player whom it is about, null for a group
     * @param conv   where the message is, or null
     * @param name   the group, or null
     */
    public record Entry(long id, long at, AlertKind kind, Profile player, String conv, String name, boolean read) {
        Entry asRead() {
            return read ? this : new Entry(id, at, kind, player, conv, name, true);
        }

        public boolean here() {
            return id < 0;
        }
    }

    private final List<Entry> own = new ArrayList<>();
    private long ids;
    private int revision;

    /** Counts up with every change. */
    public int revision() {
        return revision;
    }

    /** Of the same in the same place only the newest stays. */
    public void add(AlertKind kind, Profile player, String conv, String name, long now) {
        own.removeIf(e -> e.kind == kind && java.util.Objects.equals(e.conv, conv) && java.util.Objects.equals(e.name, name)
                && (conv != null || java.util.Objects.equals(e.player, player)));
        own.add(new Entry(--ids, now, kind, player, conv, name, false));
        if (own.size() > MAX) {
            own.remove(0);
        }
        revision++;
    }

    /** Everything, newest first. */
    public List<Entry> all(List<Notice> server) {
        List<Entry> all = new ArrayList<>(own);
        for (Notice n : server) {
            all.add(new Entry(n.id(), n.id(), AlertKind.of(n.kind()), n.player(), null, null, n.read()));
        }
        all.sort(Comparator.comparingLong(Entry::at).reversed());
        return all;
    }

    /** What nobody has looked at and somebody should. */
    public static int waiting(List<Entry> all) {
        return (int) all.stream().filter(e -> !e.read && !e.kind.passing()).count();
    }

    public void read(Predicate<Entry> which) {
        boolean[] changed = new boolean[1];
        own.replaceAll(e -> {
            Entry x = which.test(e) ? e.asRead() : e;
            changed[0] |= x != e;
            return x;
        });
        revision += changed[0] ? 1 : 0;
    }

    public void delete(Predicate<Entry> which) {
        if (own.removeIf(which)) {
            revision++;
        }
    }
}
