package dev.lumora.core.social;

import dev.lumora.api.input.Keys;
import dev.lumora.api.render.NameTags;
import dev.lumora.core.FakeGraphics;
import dev.lumora.core.RegistrationTracker;
import dev.lumora.social.model.Friend;
import dev.lumora.social.model.Profile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Texts in the friends list: what addons show at a friend, and cutting texts with formatting codes. */
class SocialViewTest {
    private static final UUID ALEX = UUID.fromString("fedcba98-7654-3210-8000-00000000000f");

    @Test
    void onlineFriendsShowTheNoteOfAnAddon(@TempDir Path dir) {
        try (SocialFixture f = new SocialFixture(dir)) {
            Profile alex = new Profile(ALEX.toString().replace("-", ""), "Alex");
            f.receive(SocialFixture.welcome(List.of(new Friend(alex, SocialFixture.MENU, 1), SocialFixture.friend(1, false))));
            assertTrue(SocialFixture.draw(f.view()).texts.stream().anyMatch(t -> t.startsWith("In the ")));
            List<UUID> asked = new ArrayList<>();
            f.core.nameTags().scoped("music", new RegistrationTracker(), () -> { }).register(new NameTags.Decorator() {
                @Override
                public Optional<NameTags.Icon> icon(UUID player, NameTags.Place place) {
                    throw new AssertionError("no icons in the friends list");
                }

                @Override
                public Optional<String> note(UUID player, NameTags.Place place) {
                    assertEquals(NameTags.Place.FRIENDS, place);
                    asked.add(player);
                    return Optional.of("§a♪ §7Song");
                }
            });
            SocialView view = f.view();
            List<String> texts = SocialFixture.draw(view).texts;
            assertTrue(texts.contains("§a♪ §7Song"), texts.toString());
            for (int i = 0; i < 100; i++) {
                SocialFixture.draw(view);
            }
            assertEquals(java.util.Set.of(ALEX), java.util.Set.copyOf(asked),
                    "the UUID without dashes is the same player; nobody asks for who is offline");
            assertTrue(asked.size() < 20, "not in every frame: " + asked.size());
        }
    }

    /** Emoji are two UTF-16 units: editing never leaves half of one behind. */
    @Test
    void editingKeepsCharactersWhole() {
        TextInput f = new TextInput(5);
        f.insert("a😀b");
        assertEquals(4, f.cursor);
        f.left();
        f.left();
        assertEquals(1, f.cursor, "over the whole emoji");
        f.right();
        assertEquals(3, f.cursor);
        f.backspace(false);
        assertEquals("ab", f.value());
        assertEquals(1, f.cursor);
        f.insert("😀");
        f.left();
        f.delete();
        assertEquals("ab", f.value());
        f.insert("x\ud83dy\ude00§\n\u007f");
        assertEquals("axyb", f.value(), "no lone halves, control characters or formatting codes");
        f.insert("😀😀");
        assertEquals("axy😀b", f.value(), "five characters at most, an emoji counts as one");
        f.cursor = 0;
        f.left();
        f.backspace(false);
        assertEquals(0, f.cursor);
        f.cursor = f.text.length();
        f.right();
        f.delete();
        assertEquals("axy😀b", f.value());
        f.clear();
        f.insert("a 😀");
        f.backspace(true);
        assertEquals("a ", f.value(), "the word before the cursor");
    }

    /** Up to 1.21.8 an emoji arrives as two characters; later versions split it the same way. */
    @Test
    void typedEmojiArriveWhole(@TempDir Path dir) {
        SocialFixture fixture = new SocialFixture(dir);
        fixture.platform.clipboard = "👍";
        fixture.receive(SocialFixture.welcome(List.of()));
        SocialView view = fixture.view();
        assertFalse(view.charTyped('a'), "no field has the keyboard");
        SocialFixture.draw(view);
        view.keyPressed(Keys.F, true, false);
        assertTrue(view.charTyped('a'));
        assertTrue(view.charTyped('\ud83d'));
        assertEquals("a", view.field().value(), "waits for the second half");
        assertTrue(view.charTyped('\ude00'));
        view.charTyped('\ud83d');
        assertTrue(view.charTyped('\ude80'));
        assertEquals("a😀🚀", view.field().value());
        view.charTyped('\ude00');
        view.charTyped('\ud83d');
        view.charTyped('b');
        view.charTyped('\ude00');
        assertEquals("a😀🚀b", view.field().value(), "single halves are dropped");
        assertFalse(view.charTyped((char) 8));
        view.keyPressed(Keys.V, true, false);
        assertEquals("a😀🚀b👍", view.field().value());
        view.keyPressed(Keys.LEFT, false, false);
        view.keyPressed(Keys.BACKSPACE, false, false);
        view.keyPressed(Keys.BACKSPACE, false, false);
        view.keyPressed(Keys.DELETE, false, false);
        assertEquals("a😀", view.field().value());
        fixture.close();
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
        assertEquals("Song", SocialUi.fit(g, "Song", 24, false));
        assertEquals("So…", SocialUi.fit(g, "Songs", 18, false));
        assertEquals("S…", SocialUi.fit(g, "Songs", 0, false), "one character stays");
        String note = "§a♪ §7Song 😀§r §8| §r[ABC]";
        for (int max = 0; max <= g.textWidth(note); max++) {
            for (boolean small : new boolean[]{false, true}) {
                String cut = SocialUi.fit(g, note, max, small);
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
