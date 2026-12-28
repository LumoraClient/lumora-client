package dev.lumora.core.social;

import dev.lumora.api.render.HudGraphics;
import dev.lumora.social.LocalNotes;
import dev.lumora.social.Rules;
import dev.lumora.social.model.Folder;
import dev.lumora.social.model.Friend;
import dev.lumora.social.model.FriendMeta;
import dev.lumora.social.model.FriendMetas;
import dev.lumora.social.model.FriendRequest;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Function;
import java.util.function.IntFunction;
import java.util.function.Predicate;
import java.util.function.ToIntFunction;

/**
 * The friends list as flat rows of equal height: requests, the friends on this server, pinned ones, favorites, the
 * folders in their order and the rest. In every part friends online come first, then the ones the player put into an
 * order, then by name. Built only when something in it changed ({@link FriendsPane}); drawing takes the visible rows.
 */
final class FriendRows {
    static final int REQUESTS = -1;
    static final int HERE = -2;
    static final int PINNED = -3;
    static final int FAVORITES = -4;
    static final int FOUND = -5;
    /** Friends in no other part. */
    static final int OTHERS = 0;

    /** A heading ({@code friend} and {@code request} null), a request or a friend. */
    static final class Row {
        /** The part the row belongs to: the id of a folder or one of the constants. */
        final int part;
        final FriendRequest request;
        final Friend friend;
        final FriendMeta meta;
        final String title;
        /** Second line of a friend, "3/12" of a heading. */
        final String line;
        final int color;
        final int unread;
        final boolean open;
        /** What an addon shows instead of the line, or null. */
        private String note;
        /** What fits into {@link #width} (cut once, not in every frame). */
        String shownTitle, shownLine;
        int titleWidth;
        /** Width of {@link #line} in small. */
        int lineWidth;
        private int width = -1;

        Row(int part, FriendRequest request, Friend friend, FriendMeta meta, String title, String line, int color, int unread,
                boolean open) {
            this.part = part;
            this.request = request;
            this.friend = friend;
            this.meta = meta;
            this.title = title;
            this.line = line;
            this.color = color;
            this.unread = unread;
            this.open = open;
        }

        void note(String text) {
            if (!java.util.Objects.equals(text, note)) {
                note = text;
                width = -1;
            }
        }

        /** Cuts the texts to {@code max} pixels, if that has not been done yet. */
        void cut(HudGraphics g, SocialUi ui, int max, boolean smallTitle) {
            if (width == max) {
                return;
            }
            width = max;
            boolean ranked = friend != null && friend.profile.rank.shown();
            int symbol = ranked ? g.textWidth(Ranks.symbol(friend.profile.rank)) + 3 : 0;
            SocialUi.Cut name = ui.cut(g, title, max - symbol, smallTitle);
            shownTitle = name.text;
            titleWidth = name.width;
            shownLine = ui.cut(g, note == null ? line : note, max, true).text;
            lineWidth = SocialUi.smallWidth(g, line);
        }

        /** The player of a request or a friend. */
        String uuid() {
            return friend != null ? friend.profile.uuid : request.profile.uuid;
        }

        boolean heading() {
            return friend == null && request == null;
        }
    }

    /** Everything the rows are made of. */
    record Source(List<FriendRequest> requests, List<Friend> friends, FriendMetas metas, LocalNotes.View notes, String search,
            Set<Integer> closed,
                  Predicate<String> here, ToIntFunction<String> unread, Function<Friend, String> line, IntFunction<String> title) {
    }

    private FriendRows() {
    }

    /** The order inside a part. */
    static Comparator<Friend> order(FriendMetas metas) {
        return Comparator.<Friend>comparingInt(f -> f.presence.online() ? 0 : 1).thenComparing(positions(metas));
    }

    /** The order of the player: his positions, then the names of those without one. */
    static Comparator<Friend> positions(FriendMetas metas) {
        return Comparator.<Friend>comparingLong(f -> {
            int p = metas.of(f.profile.uuid).position;
            return p == 0 ? Long.MAX_VALUE : p;
        }).thenComparing(f -> f.profile.name, String.CASE_INSENSITIVE_ORDER);
    }

    static List<Row> build(Source s) {
        List<Row> rows = new ArrayList<>();
        String search = s.search.strip().toLowerCase(Locale.ROOT);
        List<Friend> sorted = new ArrayList<>(s.friends);
        sorted.sort(order(s.metas));
        if (!search.isEmpty()) {
            for (Friend f : sorted) {
                if (matches(f, s.notes.friend(f.profile.uuid), search)) {
                    rows.add(friend(s, FOUND, f));
                }
            }
            return rows;
        }
        if (!s.requests.isEmpty()) {
            boolean open = !s.closed.contains(REQUESTS);
            rows.add(heading(s, REQUESTS, Integer.toString(s.requests.size()), 0, open));
            if (open) {
                for (FriendRequest r : s.requests) {
                    rows.add(new Row(REQUESTS, r, null, FriendMeta.NONE, r.profile.name, "", 0, 0, true));
                }
            }
        }
        Set<String> placed = new HashSet<>();
        part(rows, s, HERE, 0, sorted, f -> s.here.test(f.profile.uuid), null, false);
        part(rows, s, PINNED, 0, sorted, f -> s.metas.of(f.profile.uuid).pinned, placed, false);
        part(rows, s, FAVORITES, 0, sorted, f -> s.metas.of(f.profile.uuid).favorite, placed, false);
        List<Folder> folders = folders(s.metas);
        for (Folder folder : folders) {
            part(rows, s, folder.id, folder.color, sorted, f -> s.metas.of(f.profile.uuid).folders.contains(folder.id), placed, true);
        }
        part(rows, s, OTHERS, 0, sorted, f -> !placed.contains(f.profile.uuid), null, false);
        return rows;
    }

    /** Folders in the order of the player. */
    static List<Folder> folders(FriendMetas metas) {
        List<Folder> l = new ArrayList<>(metas.folders);
        l.sort(Comparator.<Folder>comparingInt(f -> f.position).thenComparingInt(f -> f.id));
        return l;
    }

    private static void part(List<Row> rows, Source s, int part, int color, List<Friend> sorted, Predicate<Friend> in, Set<String> placed,
            boolean alsoEmpty) {
        List<Friend> found = new ArrayList<>();
        int online = 0;
        for (Friend f : sorted) {
            if (in.test(f)) {
                found.add(f);
                online += f.presence.online() ? 1 : 0;
                if (placed != null) {
                    placed.add(f.profile.uuid);
                }
            }
        }
        if (found.isEmpty() && !alsoEmpty) {
            return;
        }
        boolean open = !s.closed.contains(part);
        // whether somebody on this server is online with Lumora is nothing the list tells
        rows.add(heading(s, part, part == HERE ? Integer.toString(found.size()) : online + "/" + found.size(), color, open));
        if (open) {
            for (Friend f : found) {
                rows.add(friend(s, part, f));
            }
        }
    }

    private static Row heading(Source s, int part, String count, int color, boolean open) {
        return new Row(part, null, null, FriendMeta.NONE, s.title.apply(part), count, color, 0, open);
    }

    private static Row friend(Source s, int part, Friend f) {
        FriendMeta m = s.metas.of(f.profile.uuid);
        return new Row(part, null, f, m, f.profile.name, s.line.apply(f), m.color, s.unread.applyAsInt(f.profile.uuid), true);
    }

    private static boolean matches(Friend f, LocalNotes.Entry note, String search) {
        if (f.profile.name.toLowerCase(Locale.ROOT).contains(search) || note.note().toLowerCase(Locale.ROOT).contains(search)) {
            return true;
        }
        for (String tag : note.tags()) {
            if (tag.toLowerCase(Locale.ROOT).contains(search)) {
                return true;
            }
        }
        return false;
    }

    // ------------------------------------------------------------------ moving

    /** Where a moved friend goes: his new position, or (no gap left) the new order of all friends. */
    record Move(int position, List<String> order) {
    }

    /** Puts {@code uuid} before {@code before} in the player's order; null: to the end. */
    static Move move(List<Friend> friends, FriendMetas metas, String uuid, String before) {
        List<Friend> l = new ArrayList<>(friends);
        l.sort(positions(metas));
        List<String> ids = new ArrayList<>(l.size());
        for (Friend f : l) {
            if (!f.profile.uuid.equals(uuid)) {
                ids.add(f.profile.uuid);
            }
        }
        int at = before == null ? ids.size() : ids.indexOf(before);
        if (at < 0) {
            at = ids.size();
        }
        long prev = at == 0 ? 0 : metas.of(ids.get(at - 1)).position;
        long next = at == ids.size() ? 0 : metas.of(ids.get(at)).position;
        if (at == ids.size() && prev != 0) {
            next = prev + 2L * Rules.POSITION_STEP;
        } else if (at == 0 && next != 0) {
            // the first position is one step: half of it is left before it
            prev = next == Rules.POSITION_STEP ? 0 : next - 2L * Rules.POSITION_STEP;
        }
        long mid = Math.floorDiv(prev + next, 2L);
        boolean both = (at == 0 || prev != 0) && next != 0;
        if (both && mid > prev && mid < next && mid != 0 && Rules.position(mid) == mid) {
            return new Move((int) mid, Collections.emptyList());
        }
        ids.add(at, uuid);
        return new Move(0, ids);
    }
}
