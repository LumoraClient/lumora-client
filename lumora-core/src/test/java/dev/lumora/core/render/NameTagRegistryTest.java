package dev.lumora.core.render;

import dev.lumora.api.Registration;
import dev.lumora.api.render.NameTags;
import dev.lumora.core.CoreLogger;
import dev.lumora.core.RegistrationTracker;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class NameTagRegistryTest {
    private static final CoreLogger QUIET = new CoreLogger() {
        @Override public void info(String message) { }
        @Override public void warn(String message) { }
        @Override public void warn(String message, Throwable error) { }
        @Override public void error(String message, Throwable error) { }
    };

    @Test
    void leadingIconComesBeforeTheNameAndDoesNotReplaceAddonIcons() {
        NameTagRegistry r = new NameTagRegistry(QUIET);
        UUID max = UUID.randomUUID();
        var badge = new NameTags.Icon("lumora:badge", "", 0xFFFFFF, "*", "");
        var speaker = new NameTags.Icon("voice:nametags", "", 0xFFFFFF, "~", "");
        assertFalse(r.active());

        Registration lead = r.registerLeading((id, place) -> id.equals(max) ? Optional.of(badge) : Optional.empty());
        assertTrue(r.active(), "a leading decorator alone makes the mixins draw");
        assertEquals(badge, r.leading(max, NameTags.Place.WORLD).orElseThrow());
        assertTrue(r.icon(max, NameTags.Place.WORLD).isEmpty(), "not an icon after the name");

        r.scoped("voice", new dev.lumora.core.RegistrationTracker(), () -> { })
                .register((id, place) -> Optional.of(speaker));
        assertEquals(speaker, r.icon(max, NameTags.Place.TAB_LIST).orElseThrow(), "addon icon after the name");
        assertEquals(badge, r.leading(max, NameTags.Place.TAB_LIST).orElseThrow(), "badge before the name at the same time");
        assertTrue(r.leading(UUID.randomUUID(), NameTags.Place.WORLD).isEmpty());

        lead.unregister();
        assertTrue(r.leading(max, NameTags.Place.WORLD).isEmpty());
        assertTrue(r.active(), "the addon decorator is still there");
    }

    @Test
    void brokenLeadingDecoratorIsSkipped() {
        NameTagRegistry r = new NameTagRegistry(QUIET);
        int[] calls = {0};
        r.registerLeading((id, place) -> {
            calls[0]++;
            throw new IllegalStateException("boom");
        });
        UUID p = UUID.randomUUID();
        assertTrue(r.leading(p, NameTags.Place.WORLD).isEmpty());
        assertTrue(r.leading(p, NameTags.Place.WORLD).isEmpty());
        assertEquals(1, calls[0], "asked once, then skipped");
    }

    /** An addon with fixed lines and a fixed note; counts how often it is asked for a note. */
    private static class Texts implements NameTags.Decorator {
        final Optional<NameTags.Lines> lines;
        final Optional<String> note;
        final List<NameTags.Place> asked = new ArrayList<>();

        Texts(String above, String below, String note) {
            this.lines = Optional.of(new NameTags.Lines(above, below));
            this.note = Optional.ofNullable(note);
        }

        @Override
        public Optional<NameTags.Icon> icon(UUID player, NameTags.Place place) {
            assertFalse(place == NameTags.Place.FRIENDS, "icons are not asked for the friends list");
            return Optional.empty();
        }

        @Override
        public Optional<NameTags.Lines> lines(UUID player) {
            return lines;
        }

        @Override
        public Optional<String> note(UUID player, NameTags.Place place) {
            asked.add(place);
            return note;
        }
    }

    private static Registration add(NameTagRegistry r, String addon, NameTags.Decorator d) {
        return r.scoped(addon, new RegistrationTracker(), () -> { }).register(d);
    }

    @Test
    void linesOfSeveralAddonsShowTogether() {
        NameTagRegistry r = new NameTagRegistry(QUIET);
        UUID max = UUID.randomUUID();
        assertTrue(r.lines(max).isEmpty());
        add(r, "voice", (id, place) -> Optional.empty()); // from before 1.7: no lines, no note
        Registration money = add(r, "money", new Texts("§a1.234 €", "§c250 €", null));
        add(r, "nothing", new Texts("", "", null));
        add(r, "music", new Texts("", "§a♪ §7Song", null));
        add(r, "clan", new Texts("[ABC]", "", null));

        NameTags.Lines lines = r.lines(max).orElseThrow();
        assertEquals("§a1.234 €§r §8| §r[ABC]", lines.above(), "in the order of registration");
        assertEquals("§c250 €§r §8| §r§a♪ §7Song", lines.below());
        money.unregister();
        assertEquals(new NameTags.Lines("[ABC]", "§a♪ §7Song"), r.lines(max).orElseThrow(), "no separator without a neighbor");
        assertTrue(r.lines(null).isEmpty());
    }

    @Test
    void aSingleAddonsTextsArePassedOnAsTheyAre() {
        NameTagRegistry r = new NameTagRegistry(QUIET);
        UUID max = UUID.randomUUID();
        Texts music = new Texts("", "♪ Song", "♪ Song");
        add(r, "nothing", new Texts("", "", " "));
        add(r, "music", music);
        add(r, "nothing2", new Texts("", "", ""));
        assertSame(music.lines, r.lines(max), "asked every frame: nothing new is created");
        assertSame(music.note, r.note(max, NameTags.Place.TAB_LIST));
    }

    @Test
    void notesOfSeveralAddonsShowTogether() {
        NameTagRegistry r = new NameTagRegistry(QUIET);
        UUID max = UUID.randomUUID();
        Texts music = new Texts("", "", "§a♪ §7Song");
        add(r, "voice", (id, place) -> Optional.empty());
        add(r, "music", music);
        add(r, "blank", new Texts("", "", "  "));
        add(r, "clan", new Texts("", "", "[ABC]"));
        assertEquals("§a♪ §7Song§r §8| §r[ABC]", r.note(max, NameTags.Place.TAB_LIST).orElseThrow());
        assertEquals("§a♪ §7Song§r §8| §r[ABC]", r.note(max, NameTags.Place.FRIENDS).orElseThrow());
        assertEquals(List.of(NameTags.Place.TAB_LIST, NameTags.Place.FRIENDS), music.asked);

        assertTrue(r.note(max, NameTags.Place.WORLD).isEmpty(), "the name tag has lines");
        assertTrue(r.note(null, NameTags.Place.TAB_LIST).isEmpty());
        assertEquals(2, music.asked.size(), "not even asked");
        assertTrue(r.icon(max, NameTags.Place.FRIENDS).isEmpty(), "no icons in the friends list");
    }

    @Test
    void aFailingAddonDoesNotHideTheTextsOfTheOthers() {
        List<String> warnings = new ArrayList<>();
        NameTagRegistry r = new NameTagRegistry(new CoreLogger() {
            @Override public void info(String message) { }
            @Override public void warn(String message) { warnings.add(message); }
            @Override public void warn(String message, Throwable error) { warnings.add(message); }
            @Override public void error(String message, Throwable error) { warnings.add(message); }
        });
        UUID max = UUID.randomUUID();
        int[] calls = {0};
        add(r, "money", new Texts("1 €", "", "1 €"));
        add(r, "brokenLines", new Texts("x", "", "x") {
            @Override
            public Optional<NameTags.Lines> lines(UUID player) {
                calls[0]++;
                throw new IllegalStateException("boom");
            }
        });
        add(r, "brokenNote", new Texts("", "y", "y") {
            @Override
            public Optional<String> note(UUID player, NameTags.Place place) {
                calls[0]++;
                throw new NoSuchMethodError("boom");
            }
        });
        add(r, "music", new Texts("", "♪", "♪"));
        for (int frame = 0; frame < 3; frame++) {
            assertEquals("1 €", r.lines(max).orElseThrow().above());
            assertEquals("1 €§r §8| §r♪", r.note(max, NameTags.Place.TAB_LIST).orElseThrow());
        }
        assertEquals("♪", r.lines(max).orElseThrow().below(), "skipped everywhere after a failure");
        assertEquals(2, calls[0]);
        assertEquals(2, warnings.size(), "each logged once");
    }
}
