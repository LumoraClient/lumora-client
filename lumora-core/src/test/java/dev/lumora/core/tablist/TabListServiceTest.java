package dev.lumora.core.tablist;

import dev.lumora.api.Registration;
import dev.lumora.api.render.HudGraphics;
import dev.lumora.api.render.NameTags;
import dev.lumora.api.tablist.StyledText;
import dev.lumora.api.tablist.TabList;
import dev.lumora.api.tablist.TabPlayer;
import dev.lumora.core.CoreLogger;
import dev.lumora.core.RegistrationTracker;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.UUID;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TabListServiceTest {
    private static final UUID MAX = new UUID(1, 1);
    private final List<String> warnings = new ArrayList<>();
    private int built;
    private boolean namesWerePlain;

    private final CoreLogger log = new CoreLogger() {
        @Override public void info(String message) { }
        @Override public void warn(String message) { warnings.add(message); }
        @Override public void warn(String message, Throwable error) { warnings.add(message); }
        @Override public void error(String message, Throwable error) { warnings.add(message); }
    };
    private final TabListPlatform platform = new TabListPlatform() {
        @Override
        public List<TabPlayer> players(Predicate<UUID> lumora) {
            built++;
            namesWerePlain = TabListService.plainNames();
            return List.of(new TabPlayer(MAX, "Max", EMPTY, 20, TabPlayer.GameMode.SURVIVAL, "", Optional.empty(), OptionalInt.empty(),
                    Optional.empty(), Optional.empty(), lumora.test(MAX)));
        }

        @Override public List<StyledText> header(int maxWidth) { built++; return List.of(EMPTY); }
        @Override public List<StyledText> footer(int maxWidth) { return List.of(); }
        @Override public StyledText icon(NameTags.Icon icon) { return EMPTY; }
        @Override public void drawText(HudGraphics g, StyledText t, int x, int y, int color, boolean shadow) { }
        @Override public void drawHead(HudGraphics g, UUID player, int x, int y, int size, int alpha) { }
    };
    private final RegistrationTracker tracker = new RegistrationTracker();
    private final TabListService service = new TabListService(log, () -> platform, MAX::equals);
    private final TabList list = service.scoped("test", tracker, () -> { });

    @Test
    void whatTheServerSentIsReadAFewTimesPerSecondOnly() {
        List<TabPlayer> first = list.players();
        assertTrue(first.get(0).lumora());
        assertTrue(namesWerePlain, "no icons in the names");
        assertFalse(TabListService.plainNames(), "only while reading");
        for (int frame = 0; frame < 100; frame++) {
            assertSame(first, list.players());
        }
        for (int i = 1; i < TabListService.REFRESH_TICKS; i++) {
            service.tick();
        }
        assertSame(first, list.players());
        service.tick();
        assertNotSame(first, list.players());
        assertEquals(2, built);
        list.header(100);
        list.header(100);
        assertEquals(3, built);
        list.header(200);
        assertEquals(4, built, "another width is another wrapping");
        service.clear();
        list.players();
        assertEquals(5, built, "another world: at once");
    }

    @Test
    void theRankGoesBeforeWhatAddonsShow() {
        record Fake(String plain, int width) implements StyledText { }
        List<String> drawn = new ArrayList<>();
        List<Optional<StyledText>> addon = new ArrayList<>(List.of(Optional.empty()));
        TabListPlatform p = new TabListPlatform() {
            @Override
            public List<TabPlayer> players(Predicate<UUID> lumora) {
                return List.of(new TabPlayer(MAX, "Max", EMPTY, 20, TabPlayer.GameMode.SURVIVAL, "", Optional.empty(), OptionalInt.empty(),
                        Optional.empty(), addon.get(0), true));
            }

            @Override public List<StyledText> header(int maxWidth) { return List.of(); }
            @Override public List<StyledText> footer(int maxWidth) { return List.of(); }
            @Override public StyledText icon(NameTags.Icon icon) { return new Fake(icon.fallback(), 9); }
            @Override public void drawText(HudGraphics g, StyledText t, int x, int y, int color, boolean shadow) { drawn.add(t.plain() + "@" + x); }
            @Override public void drawHead(HudGraphics g, UUID player, int x, int y, int size, int alpha) { }
        };
        TabListService ranked = new TabListService(log, () -> p, id -> true, id -> Optional.of(new NameTags.Icon("a:b", "x", 0, "crown", "")));
        TabList l = ranked.scoped("test", tracker, () -> { });
        StyledText alone = l.players().get(0).icon().orElseThrow();
        assertEquals(9, alone.width());
        l.drawText(null, alone, 5, 0, -1, false);
        ranked.clear();
        addon.set(0, Optional.of(new Fake("song", 20)));
        StyledText both = l.players().get(0).icon().orElseThrow();
        assertEquals(32, both.width());
        assertEquals("crown song", both.plain());
        l.drawText(null, both, 5, 0, -1, false);
        assertEquals(List.of("crown@5", "crown@5", "song@17"), drawn);
    }

    @Test
    void nobodyAskingCostsNothing() {
        for (int i = 0; i < 100; i++) {
            service.tick();
        }
        assertFalse(service.active());
        assertFalse(service.render(null, 100, 100));
        assertEquals(0, built);
    }

    @Test
    void theNewestRendererThatDrawsWins() {
        List<String> drawn = new ArrayList<>();
        list.replace((g, w, h) -> drawn.add("first"));
        Registration second = list.replace((g, w, h) -> drawn.add("second"));
        Registration leavesIt = list.replace((g, w, h) -> false);
        assertTrue(service.render(null, 100, 100));
        assertEquals(List.of("second"), drawn);
        leavesIt.unregister();
        second.unregister();
        assertTrue(service.render(null, 100, 100));
        assertEquals(List.of("second", "first"), drawn);
        tracker.closeAll(log, "test");
        assertFalse(service.active(), "gone with the addon");
        assertFalse(service.render(null, 100, 100));
    }

    @Test
    void aBrokenRendererGivesMinecraftsListBack() {
        list.replace((g, w, h) -> {
            throw new IllegalStateException("broken");
        });
        assertFalse(service.render(null, 100, 100));
        assertFalse(service.render(null, 100, 100));
        assertEquals(1, warnings.size(), "logged once");
        assertThrows(IllegalArgumentException.class, () -> list.replace(null));
    }

    @Test
    void failingToReadLeavesTheNamesOfMinecraftAlone() {
        TabListService broken = new TabListService(log, () -> {
            throw new IllegalStateException("adapter");
        }, id -> false);
        assertThrows(IllegalStateException.class, () -> broken.scoped("test", tracker, () -> { }).players());
        assertFalse(TabListService.plainNames());
    }
}
