package dev.lumora.core.social;

import dev.lumora.social.Js;
import dev.lumora.social.model.Friend;
import dev.lumora.social.model.FriendMeta;
import dev.lumora.social.model.Presence;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static dev.lumora.core.social.SocialFixture.ALEX;
import static dev.lumora.core.social.SocialFixture.MENU;
import static dev.lumora.core.social.SocialFixture.TOBY;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The friends widget builds its rows only when something changed. */
class HudFriendsTest {
    private static final HudFriends.Options ONLINE = new HudFriends.Options(5, true, false, true, true);

    private static List<String> names(HudFriends h) {
        return h.rows().stream().map(HudFriends.Row::name).toList();
    }

    @Test
    void rowsAreBuiltAfterAChange(@TempDir Path dir) {
        try (SocialFixture f = new SocialFixture(dir)) {
            f.receive(SocialFixture.welcome(List.of(new Friend(ALEX, MENU, 1), new Friend(TOBY, MENU, 1), SocialFixture.friend(1, false))));
            f.onServer(TOBY);
            HudFriends h = new HudFriends(() -> f.social);
            assertTrue(h.refresh(ONLINE, 1_000));
            assertEquals(List.of("Toby", "Alex"), names(h), "this server first, nobody who is offline");
            assertEquals("2/3", h.count());
            assertEquals("In the main menu · 26.3", h.rows().get(0).line());
            for (int now = 1_000; now < 20_000; now += 50) {
                assertFalse(h.refresh(ONLINE, now));
            }
            assertEquals(1, h.builds());
            f.receive(Js.op("presence").put("uuid", TOBY.uuid).put("presence", Presence.OFFLINE.json()));
            assertTrue(h.refresh(ONLINE, 20_000));
            assertEquals(List.of("Alex"), names(h));
            f.metas(Map.of(TOBY.uuid, new FriendMeta(true, false, 0, 0, List.of())));
            assertTrue(h.refresh(new HudFriends.Options(1, false, true, false, false), 20_001), "a setting shows at once");
            assertEquals(List.of("Toby"), names(h));
            assertEquals("", h.rows().get(0).line());
        }
    }

    @Test
    void nothingWithoutAnAccount() {
        HudFriends h = new HudFriends(() -> null);
        assertFalse(h.refresh(ONLINE, 1));
        assertTrue(h.rows().isEmpty());
    }
}
