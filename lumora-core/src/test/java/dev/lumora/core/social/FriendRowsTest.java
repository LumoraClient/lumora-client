package dev.lumora.core.social;

import dev.lumora.social.LocalNotes;
import dev.lumora.social.Rules;
import dev.lumora.social.model.Folder;
import dev.lumora.social.model.Friend;
import dev.lumora.social.model.FriendMeta;
import dev.lumora.social.model.FriendMetas;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The friends list as rows: parts, order, search and moving. */
class FriendRowsTest {
    private static List<FriendRows.Row> rows(List<Friend> friends, FriendMetas metas, String search, Set<Integer> closed,
            Set<String> here) {
        return FriendRows.build(new FriendRows.Source(List.of(), friends, metas, LocalNotes.View.EMPTY, search, closed, here::contains,
                u -> 0,
                f -> "line", part -> "part " + part));
    }

    private static List<String> titles(List<FriendRows.Row> rows) {
        return rows.stream().map(r -> r.heading() ? r.title + " " + r.line : r.title).toList();
    }

    private static List<Friend> friends(int n) {
        List<Friend> l = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            l.add(SocialFixture.friend(i, i != 1));
        }
        return l;
    }

    private static String id(int i) {
        return SocialFixture.friend(i, true).profile.uuid;
    }

    @Test
    void partsInTheOrderOfThePlayer() {
        FriendMetas metas = new FriendMetas(Map.of(id(0), new FriendMeta(true, false, 0, 0, List.of()), id(2),
                new FriendMeta(false, true, 0, 0, List.of(7))),
                List.of(new Folder(7, 2, 0, "star"), new Folder(9, 1, 0, "star")));
        assertEquals(List.of("part -2 1", "Friend3", "part -3 1/1", "Friend2", "part -4 1/1", "Friend0", "part 9 0/0", "part 7 1/1",
                "Friend2",
                "part 0 1/2", "Friend3", "Friend1"), titles(rows(friends(4), metas, "", Set.of(), Set.of(id(3)))));
        assertEquals(List.of("part -3 1/1", "part -4 1/1", "Friend0", "part 9 0/0", "part 7 1/1", "Friend2", "part 0 1/2"),
                titles(rows(friends(4), metas, "", Set.of(FriendRows.PINNED, FriendRows.OTHERS), Set.of())));
        assertEquals(List.of("Friend2"), titles(rows(friends(4), metas, " FRIEND2 ", Set.of(), Set.of())), "searching shows no parts");
    }

    @Test
    void movingChangesOneFriendIfThereIsRoom() {
        List<Friend> l = friends(4);
        FriendRows.Move first = FriendRows.move(l, FriendMetas.EMPTY, id(3), id(0));
        assertEquals(List.of(id(3), id(0), id(1), id(2)), first.order(), "nobody has a position yet: all get one");
        Map<String, FriendMeta> m = new HashMap<>();
        for (int i = 0; i < 4; i++) {
            m.put(id(i), new FriendMeta(false, false, (i + 1) * Rules.POSITION_STEP, 0, List.of()));
        }
        FriendMetas metas = new FriendMetas(m, List.of());
        FriendRows.Move between = FriendRows.move(l, metas, id(3), id(1));
        assertTrue(between.order().isEmpty());
        assertEquals(Rules.POSITION_STEP * 3 / 2, between.position());
        assertEquals(5 * Rules.POSITION_STEP, FriendRows.move(l, metas, id(0), null).position(), "to the end");
        assertEquals(Rules.POSITION_STEP / 2, FriendRows.move(l, metas, id(2), id(0)).position(), "to the start");
        m.put(id(1), new FriendMeta(false, false, Rules.POSITION_STEP + 1, 0, List.of()));
        assertEquals(List.of(id(0), id(3), id(1), id(2)), FriendRows.move(l, new FriendMetas(m, List.of()), id(3), id(1)).order(),
                "no gap left");
    }
}
