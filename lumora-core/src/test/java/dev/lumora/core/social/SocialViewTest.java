package dev.lumora.core.social;

import dev.lumora.api.render.NameTags;
import dev.lumora.core.FakeGraphics;
import dev.lumora.core.FakePlatform;
import dev.lumora.core.LumoraCore;
import dev.lumora.core.RegistrationTracker;
import dev.lumora.social.model.Friend;
import dev.lumora.social.model.Presence;
import dev.lumora.social.model.Profile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Texts in the friends list: what addons show at a friend, and cutting texts with formatting codes. */
class SocialViewTest {
    private static final UUID ALEX = UUID.fromString("fedcba98-7654-3210-8000-00000000000f");

    private static Friend friend(Presence.State state) {
        return new Friend(new Profile(ALEX.toString().replace("-", ""), "Alex"), new Presence(state, "", ""), 0);
    }

    @Test
    void onlineFriendsShowTheNoteOfAnAddon(@TempDir Path dir) {
        LumoraCore core = new LumoraCore(new FakePlatform(dir));
        SocialView view = new SocialView(LumoraSocial.start(core, new FakePlatform(dir)), new SocialView.Host() {
            @Override public void close() { }
            @Override public String clipboard() { return ""; }
        });
        String menu = view.friendLine(friend(Presence.State.MENU));
        String offline = view.friendLine(friend(Presence.State.OFFLINE));
        List<UUID> asked = new ArrayList<>();
        String[] song = {"§a♪ §7Song"};
        core.nameTags().scoped("music", new RegistrationTracker(), () -> { }).register(new NameTags.Decorator() {
            @Override
            public Optional<NameTags.Icon> icon(UUID player, NameTags.Place place) {
                throw new AssertionError("no icons in the friends list");
            }

            @Override
            public Optional<String> note(UUID player, NameTags.Place place) {
                assertEquals(NameTags.Place.FRIENDS, place);
                asked.add(player);
                return Optional.ofNullable(song[0]);
            }
        });
        assertEquals("§a♪ §7Song", view.friendLine(friend(Presence.State.MENU)));
        assertEquals(List.of(ALEX), asked, "the UUID without dashes is the same player");
        assertEquals(offline, view.friendLine(friend(Presence.State.OFFLINE)));
        assertEquals(1, asked.size(), "not asked for friends who are offline");
        song[0] = null;
        assertEquals(menu, view.friendLine(friend(Presence.State.MENU)), "the presence without a note");
    }

    @Test
    void uuidsWithoutDashes() {
        for (UUID id : List.of(ALEX, new UUID(0, 0), new UUID(-1, -1), UUID.randomUUID())) {
            assertEquals(id, SocialInfoImpl.uuid(SocialInfoImpl.hex(id)));
            assertEquals(id, SocialInfoImpl.uuid(id.toString()));
        }
    }

    @Test
    void cutTextsKeepFormattingCodesAndCharactersWhole() {
        FakeGraphics g = new FakeGraphics(); // 6 px per character
        assertEquals("Song", SocialView.fit(g, "Song", 24, false));
        assertEquals("So…", SocialView.fit(g, "Songs", 18, false));
        assertEquals("S…", SocialView.fit(g, "Songs", 0, false), "one character stays");
        String note = "§a♪ §7Song 😀§r §8| §r[ABC]";
        for (int max = 0; max <= g.textWidth(note); max++) {
            for (boolean small : new boolean[]{false, true}) {
                String cut = SocialView.fit(g, note, max, small);
                if (cut.equals(note)) {
                    continue;
                }
                assertTrue(cut.endsWith("…"), cut);
                String kept = cut.substring(0, cut.length() - 1);
                assertTrue(note.startsWith(kept), cut);
                assertTrue(!kept.endsWith("§"), "half a formatting code: " + cut);
                assertTrue(kept.isEmpty() || !Character.isHighSurrogate(kept.charAt(kept.length() - 1)), "half a character: " + cut);
                assertTrue(kept.length() <= 1 || (small ? cut.length() * 4.5 : cut.length() * 6) <= max, cut);
            }
        }
    }
}
