package dev.lumora.core.cosmetics;

import dev.lumora.api.game.WorldAccess;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * Finds the names of players with an animated name in lines of the chat. The names are collected twice a second; what a
 * line contains is remembered until they change, so a line drawn every frame is searched once. Without such players
 * nothing is searched at all. Render thread only.
 *
 * @param <T> what the version adapter prepared for a line with names
 */
public final class NameFinder<T> {
    static final long REFRESH_MS = 500;
    /** More lines than a chat shows at once; then all are forgotten and the visible ones searched again. */
    static final int MAX_LINES = 512;
    private static final Object NOTHING = new Object();

    /** A name in a line, from character {@code from} to before {@code to} (code points). */
    public record Match(int from, int to, UUID player) {
    }

    private Map<String, UUID> names = Map.of();
    /** Names with characters that do not belong to a word (players joining through a proxy: ".Name"). */
    private List<String> odd = List.of();
    private final Map<Object, Object> lines;
    private boolean on;
    private long last;

    /** @param identity lines are the same object every frame; else equal ones (texts built anew every frame) */
    public NameFinder(boolean identity) {
        lines = identity ? new IdentityHashMap<>() : new HashMap<>();
    }

    /** Whether there is a name to look for at all, {@code players} are the ones of the tab list. */
    public boolean update(Supplier<List<WorldAccess.TabEntry>> players) {
        return update(System.nanoTime() / 1_000_000, Cosmetics.get() != null && CosmeticsModule.namesInChat(), players,
                id -> Cosmetics.nameEffect(id) != null);
    }

    boolean update(long now, boolean wanted, Supplier<List<WorldAccess.TabEntry>> players, Predicate<UUID> animated) {
        if (!wanted) {
            if (on) {
                on = false;
                names(Map.of());
            }
            return false;
        }
        if (!on || now - last >= REFRESH_MS || now < last) {
            on = true;
            last = now;
            Map<String, UUID> next = new HashMap<>();
            for (WorldAccess.TabEntry p : players.get()) {
                if (p.id() != null && p.name() != null && !p.name().isEmpty() && animated.test(p.id())) {
                    next.put(p.name(), p.id());
                }
            }
            if (!next.equals(names)) {
                names(next);
            }
        }
        return !names.isEmpty();
    }

    private void names(Map<String, UUID> next) {
        names = next;
        odd = next.keySet().stream().filter(n -> !n.codePoints().allMatch(NameFinder::word)).toList();
        lines.clear();
    }

    /** Forgets the prepared lines (another font). */
    public void clear() {
        lines.clear();
    }

    /** What {@code build} made of this line, {@code null} if it has no such name. */
    @SuppressWarnings("unchecked")
    public T line(Object line, Supplier<T> build) {
        Object known = lines.get(line);
        if (known == null) {
            T made = build.get();
            known = made == null ? NOTHING : made;
            if (lines.size() >= MAX_LINES) {
                lines.clear();
            }
            lines.put(line, known);
        }
        return known == NOTHING ? null : (T) known;
    }

    /** All names standing in {@code text} as whole words, from left to right. */
    public List<Match> find(int[] text) {
        List<Match> out = new ArrayList<>();
        for (String name : odd) {
            int[] n = name.codePoints().toArray();
            for (int at = 0; at + n.length <= text.length; at++) {
                if (stands(text, at, 0, text.length, n)) {
                    out.add(new Match(at, at + n.length, names.get(name)));
                    at += n.length - 1;
                }
            }
        }
        int start = 0;
        for (int i = 0; i <= text.length; i++) {
            if (i < text.length && word(text[i])) {
                continue;
            }
            if (i > start) {
                UUID player = names.get(new String(text, start, i - start));
                int from = start;
                int to = i;
                if (player != null && out.stream().noneMatch(m -> m.from < to && from < m.to)) {
                    out.add(new Match(from, to, player));
                }
            }
            start = i + 1;
        }
        if (!odd.isEmpty()) {
            // names inside each other (".A" and ".A.B"): the longer one stays
            out.sort((a, b) -> a.from != b.from ? a.from - b.from : b.to - a.to);
            int end = 0;
            for (int i = 0; i < out.size(); i++) {
                if (out.get(i).from < end) {
                    out.remove(i--);
                } else {
                    end = out.get(i).to;
                }
            }
        }
        return out;
    }

    /**
     * The place of {@code name} in a row of the tab list, whose name part (without icons and notes around it) is
     * {@code from} to {@code to}: the last one standing there as a word, else the last one at all, else (a nickname)
     * the whole part.
     */
    public static Match in(int[] text, int from, int to, String name, UUID player) {
        int start = Math.max(0, from);
        int end = Math.min(text.length, to);
        int[] n = name == null ? new int[0] : name.codePoints().toArray();
        for (int pass = 0; pass < 2 && n.length > 0; pass++) {
            for (int at = end - n.length; at >= start; at--) {
                if (pass == 0 ? stands(text, at, start, end, n) : same(text, at, n)) {
                    return new Match(at, at + n.length, player);
                }
            }
        }
        return new Match(start, Math.max(start, end), player);
    }

    private static boolean same(int[] text, int at, int[] name) {
        for (int i = 0; i < name.length; i++) {
            if (text[at + i] != name[i]) {
                return false;
            }
        }
        return true;
    }

    private static boolean stands(int[] text, int at, int start, int end, int[] name) {
        return same(text, at, name) && (at == start || !word(text[at - 1]))
                && (at + name.length == end || !word(text[at + name.length]));
    }

    private static boolean word(int c) {
        return c == '_' || Character.isLetterOrDigit(c);
    }
}
