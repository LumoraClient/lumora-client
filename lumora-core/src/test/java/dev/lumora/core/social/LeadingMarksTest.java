package dev.lumora.core.social;

import dev.lumora.api.config.SettingsGroup;
import dev.lumora.api.render.NameTags;
import dev.lumora.core.CoreLogger;
import dev.lumora.core.render.NameTagRegistry;
import dev.lumora.social.Rules;
import dev.lumora.social.model.Friend;
import dev.lumora.social.model.FriendMeta;
import dev.lumora.social.model.Rank;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static dev.lumora.core.social.SocialFixture.ALEX;
import static dev.lumora.core.social.SocialFixture.MENU;
import static dev.lumora.core.social.SocialFixture.TOBY;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Star, rank and heart before a name are one icon of one owner. */
class LeadingMarksTest {
    private static final UUID A = new UUID(1, 1);
    private static final UUID B = new UUID(2, 2);
    private static final CoreLogger QUIET = new CoreLogger() {
        @Override public void info(String message) { }
        @Override public void warn(String message) { }
        @Override public void warn(String message, Throwable error) { }
        @Override public void error(String message, Throwable error) { }
    };

    @Test
    void starRankAndHeartShareTheIcon() {
        NameTagRegistry names = new NameTagRegistry(QUIET);
        LeadingMarks marks = new LeadingMarks(() -> names);
        assertFalse(names.active(), "no cost while there is nothing to draw");
        marks.badges(Map.of(A, Rank.TEAM), true, true);
        assertEquals(Optional.of(Ranks.withStar(Rank.TEAM)), names.leading(A, NameTags.Place.WORLD));
        marks.friends(Map.of(A, Rules.COLORS.get(0), B, LeadingMarks.NO_COLOR), false, true);
        assertEquals("\uE000\uE003", names.leading(A, NameTags.Place.WORLD).orElseThrow().glyph(), "hearts only in the tab list");
        Optional<NameTags.Icon> all = names.leading(A, NameTags.Place.TAB_LIST);
        assertEquals("\uE000\uE003\uE011", all.orElseThrow().glyph());
        assertSame(all, marks.icon(A, NameTags.Place.TAB_LIST), "the same object in every frame");
        assertEquals("\uE010", names.leading(B, NameTags.Place.TAB_LIST).orElseThrow().glyph());
        assertEquals("\uE003\uE011", LeadingMarks.tabListSymbols(A).orElseThrow().glyph(), "an addon's list has the star");
        assertTrue(LeadingMarks.tabListSymbols(new UUID(3, 3)).isEmpty());
        marks.badges(Map.of(), false, false);
        marks.friends(Map.of(), false, false);
        assertFalse(names.active());
        assertTrue(LeadingMarks.tabListSymbols(A).isEmpty());
    }

    @Test
    void everyColorHasItsOwnHeart() {
        Set<String> glyphs = new HashSet<>();
        glyphs.add(LeadingMarks.heart(LeadingMarks.NO_COLOR).glyph());
        for (int c : Rules.COLORS) {
            assertTrue(glyphs.add(LeadingMarks.heart(c).glyph()), Integer.toHexString(c));
        }
        assertEquals(LeadingMarks.heart(0).glyph(), LeadingMarks.heart(0x123456).glyph(), "an unknown color");
    }

    @Test
    void friendsInTheTabListAreMarked(@TempDir Path dir) {
        try (SocialFixture f = new SocialFixture(dir)) {
            f.receive(SocialFixture.welcome(List.of(new Friend(ALEX, MENU, 1), SocialFixture.friend(1, true))));
            f.metas(Map.of(ALEX.uuid, new FriendMeta(false, false, 0, Rules.COLORS.get(2), List.of())));
            f.onServer(ALEX, TOBY);
            NameTagRegistry names = new NameTagRegistry(QUIET);
            FriendMarksModule m = new FriendMarksModule(() -> f.social, new LeadingMarks(() -> names));
            m.settings(new SettingsGroup("test."));
            for (int i = 0; i < 20; i++) {
                m.tick();
            }
            assertEquals("\uE013", names.leading(SocialFixture.id(ALEX), NameTags.Place.WORLD).orElseThrow().glyph());
            assertTrue(names.leading(SocialFixture.id(TOBY), NameTags.Place.WORLD).isEmpty(), "no friend");
            m.colors.set(false);
            for (int i = 0; i < 20; i++) {
                m.tick();
            }
            assertEquals("\uE010", names.leading(SocialFixture.id(ALEX), NameTags.Place.TAB_LIST).orElseThrow().glyph());
            m.onDisable(null);
            assertFalse(names.active());
        }
    }
}
