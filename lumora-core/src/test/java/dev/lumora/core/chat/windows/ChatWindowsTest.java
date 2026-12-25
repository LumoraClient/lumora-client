package dev.lumora.core.chat.windows;

import dev.lumora.api.render.HudGraphics;
import dev.lumora.api.screen.AddonView;
import dev.lumora.core.FakeGraphics;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Lumora's chat windows: rules, suggestions, the saved layout, drawing, tabs, dragging and the menus. */
class ChatWindowsTest {
    static ChatEntry entry(String clean, String sender) {
        return new ChatEntry(1, clean, clean, sender, ChatAnalysis.prefix(clean, sender), ChatAnalysis.rank(clean, sender), null, 0);
    }

    @Test
    void prefixAndRank() {
        assertEquals("[Baublase]", ChatAnalysis.prefix("[Baublase] Learned word: Laterne", null));
        assertEquals("Baublase", ChatAnalysis.prefix("Baublase | Folge uns auf TikTok", null));
        assertNull(ChatAnalysis.prefix("Steve: hi", "Steve"), "the sender is no prefix");
        assertNull(ChatAnalysis.prefix("<Steve> hi", "Steve"));
        assertEquals("Spieler", ChatAnalysis.rank("[x] Baum Spieler Dragocookie18: Hi", "Dragocookie18"));
        assertEquals("Jr.Mod", ChatAnalysis.rank("[x] Baum Jr.Mod Axolotle_GG: Hallo", "Axolotle_GG"));
        assertEquals("[VIP]", ChatAnalysis.rank("[VIP] » Steve: hi", "Steve"), "separators are skipped");
        assertNull(ChatAnalysis.rank("Steve: hi", "Steve"));
        assertEquals("Baublase", ChatAnalysis.bare("[Baublase]"));
    }

    @Test
    void rules() {
        ChatEntry m = entry("[x] Spieler Steve: hey Alex, look", "Steve");
        assertTrue(new ChatRule(ChatRule.Kind.PLAYER, "steve").matches(m, "Alex"));
        assertTrue(new ChatRule(ChatRule.Kind.PREFIX, "[x]").matches(m, "Alex"));
        assertTrue(new ChatRule(ChatRule.Kind.RANK, "spieler").matches(m, "Alex"));
        assertTrue(new ChatRule(ChatRule.Kind.MENTION, "").matches(m, "Alex"));
        assertFalse(new ChatRule(ChatRule.Kind.MENTION, "").matches(m, "Steve"), "own messages never mention oneself");
        assertTrue(new ChatRule(ChatRule.Kind.MENTION, "Lexi, look").matches(m, "Bob"), "extra words");
        assertTrue(new ChatRule(ChatRule.Kind.CONTAINS, "nothing, LOOK").matches(m, "Alex"));
        assertFalse(new ChatRule(ChatRule.Kind.SERVER, "").matches(m, "Alex"));
        assertTrue(new ChatRule(ChatRule.Kind.SERVER, "").matches(entry("Server restarts in 5 minutes", null), "Alex"));
        assertFalse(new ChatRule(ChatRule.Kind.PLAYER, "").complete());
    }

    @Test
    void suggestionsFromTheRecentChat() {
        List<ChatEntry> recent = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            recent.add(entry("[Baublase] Learned word " + i, null));
            recent.add(entry("Spieler Axolotle_GG: hi " + i, "Axolotle_GG"));
        }
        recent.add(entry("Spieler Me: hi", "Me"));
        List<ChatSuggestions.Suggestion> s = ChatSuggestions.recent(recent, "Me", List.of(), 4);
        assertEquals(3, s.size(), s.toString());
        assertTrue(s.stream().anyMatch(x -> x.rule().equals(new ChatRule(ChatRule.Kind.PREFIX, "[Baublase]")) && x.count() == 3));
        assertTrue(s.stream().anyMatch(x -> x.rule().equals(new ChatRule(ChatRule.Kind.PLAYER, "Axolotle_GG"))));
        assertTrue(s.stream().anyMatch(x -> x.rule().equals(new ChatRule(ChatRule.Kind.RANK, "Spieler")) && x.count() == 4));
        assertTrue(s.stream().noneMatch(x -> x.rule().value().equals("Me")), "no tab for the own name");

        List<ChatSuggestions.Suggestion> without = ChatSuggestions.recent(recent, "Me",
                List.of(new ChatRule(ChatRule.Kind.PREFIX, "[baublase]")), 4);
        assertEquals(2, without.size(), "a rule a tab already has is not suggested again");

        List<ChatSuggestions.Suggestion> one = ChatSuggestions.of(recent.get(1), recent, "Me");
        assertEquals(2, one.size(), "player and rank of the message");
    }

    @Test
    void layoutIsSavedAndLoaded(@TempDir Path dir) {
        Path file = dir.resolve("lumora/chat-tabs.json");
        ChatLayout l = new ChatLayout(file);
        ChatTab mentions = new ChatTab(l.newTabId(), "Mentions", new ChatRule(ChatRule.Kind.MENTION, ""));
        mentions.keepInMain = false;
        mentions.sound = true;
        l.add(mentions, l.main(), 0, 0, 0, 0);
        ChatTab bau = new ChatTab(l.newTabId(), "Baublase", new ChatRule(ChatRule.Kind.PREFIX, "[Baublase]"));
        bau.highlight = true;
        ChatWindow w = l.add(bau, null, 300, 60, 180, 70);
        l.save();

        ChatLayout back = new ChatLayout(file);
        back.load();
        assertEquals(2, back.windows.size());
        assertEquals(2, back.main().tabs.size());
        assertTrue(back.main().tabs.get(0).main());
        ChatTab m = back.main().tabs.get(1);
        assertEquals("Mentions", m.name);
        assertFalse(m.keepInMain);
        assertTrue(m.sound);
        ChatWindow w2 = back.windows.get(1);
        assertEquals(300, w2.x);
        assertEquals(60, w2.bottom);
        assertEquals(180, w2.w);
        assertEquals(new ChatRule(ChatRule.Kind.PREFIX, "[Baublase]"), w2.tabs.get(0).rule);
        assertTrue(w2.tabs.get(0).highlight);
        assertNotNull(w);
        // new ids do not clash with loaded ones
        assertFalse(back.newTabId().equals(m.id));

        // a mention leaves the main chat, other messages stay
        assertFalse(back.inMain(entry("hi Alex", "Steve"), "Alex"));
        assertTrue(back.inMain(entry("hi Bob", "Steve"), "Alex"));

        back.remove(w2.tabs.get(0));
        assertEquals(1, back.windows.size(), "a window without tabs goes");
        back.remove(back.mainTab());
        assertEquals(2, back.main().tabs.size(), "the main tab stays");
    }

    // --- windows with a fake Minecraft

    /** Messages are strings, 6 px per character; lines are the wrapped pieces. */
    static final class FakeText implements ChatText {
        final List<String> drawn = new ArrayList<>();
        final List<String> heads = new ArrayList<>();
        final List<Object> clicked = new ArrayList<>();
        final List<String> online = new ArrayList<>();
        int wraps;

        @Override
        public List<Object> wrap(Object message, int width) {
            wraps++;
            String s = (String) message;
            int per = Math.max(1, width / 6);
            List<Object> out = new ArrayList<>();
            for (int i = 0; i < s.length(); i += per) {
                out.add(s.substring(i, Math.min(s.length(), i + per)));
            }
            return out;
        }

        @Override
        public void draw(HudGraphics g, Object line, int x, int y, int color, boolean shadow) {
            drawn.add((String) line);
        }

        @Override
        public Object styleAt(Object line, int x) {
            return x >= 0 && x < ((String) line).length() * 6 ? "style:" + line : null;
        }

        @Override
        public void hover(HudGraphics g, Object style, int mouseX, int mouseY) {
        }

        @Override
        public boolean click(Object style, boolean shift) {
            clicked.add(style);
            return true;
        }

        @Override
        public Object head(String name) {
            return online.contains(name) ? "head:" + name : null;
        }

        @Override
        public void drawHead(HudGraphics g, Object head, int x, int y, int size) {
            heads.add((String) head);
        }

        @Override
        public Options options() {
            return new Options(1, 0, 1, 0.5, 120, 90, 45, false);
        }

        @Override
        public Parts parts(Object message) {
            return new Parts((String) message, List.of(), List.of(), List.of());
        }
    }

    static final class FakeHost implements ChatWindows.Host {
        final FakeText text = new FakeText();
        final List<AddonView> views = new ArrayList<>();
        boolean mouseDown;
        int sounds;
        int width = 120;
        int height = 90;
        boolean custom;
        boolean smooth;
        int history = 500;

        @Override public ChatText text() { return text; }
        @Override public String own() { return "Me"; }
        @Override public List<String> online() { return text.online; }
        @Override public boolean customSize() { return custom; }
        @Override public int width() { return width; }
        @Override public int heightOpen() { return height; }
        @Override public int heightClosed() { return 45; }
        @Override public void setMainSize(int w, int h) { custom = true; width = w; height = h; }
        @Override public int widthMax() { return 1000; }
        @Override public int heightMax() { return 800; }
        @Override public boolean fade() { return true; }
        @Override public int fadeSeconds() { return 10; }
        @Override public boolean smooth() { return smooth; }
        @Override public int smoothMs() { return 150; }
        @Override public double backgroundOpacity(double vanilla) { return vanilla; }
        @Override public boolean textShadow() { return true; }
        @Override public int history() { return history; }
        @Override public boolean heads() { return true; }
        @Override public boolean resize() { return true; }
        @Override public boolean menu() { return true; }
        @Override public String tr(String key, Object... args) { return key; }
        @Override public void copy(String text) { }
        @Override public void clickSound() { }
        @Override public void tabSound() { sounds++; }
        @Override public void setChatInput(String text) { }
        @Override public boolean mouseLeftDown() { return mouseDown; }
        @Override public boolean shiftDown() { return false; }
        @Override public void show(AddonView view) { views.add(view); }
        @Override public void closeView(AddonView view) { views.remove(view); }
        @Override public String clipboard() { return ""; }
        @Override public List<ChatWindows.MenuEntry> addonEntries(String t, String s, List<String> l) { return List.of(); }
    }

    static void frame(ChatWindows w, FakeGraphics g, boolean open, int mx, int my) {
        long now = System.currentTimeMillis();
        w.render(g, 400, 300, open, false, now);
        if (open) {
            w.renderScreen(g, mx, my, now);
        }
    }

    @Test
    void drawsTheActiveTabWithHeadsAndFades() {
        FakeHost host = new FakeHost();
        host.text.online.add("Steve");
        ChatLayout layout = new ChatLayout(null);
        ChatWindows w = new ChatWindows(host, layout);
        w.received("Steve: hello", false);
        w.received("Restart soon", false);
        FakeGraphics g = new FakeGraphics();
        frame(w, g, false, 0, 0);
        assertEquals(List.of("Restart soon", "Steve: hello"), host.text.drawn, "newest at the bottom, drawn first");
        assertEquals(List.of("head:Steve"), host.text.heads, "a head only for the player of the tab list");

        // a tab that takes server messages out of the main chat
        ChatTab server = new ChatTab(layout.newTabId(), "Server", new ChatRule(ChatRule.Kind.SERVER, ""));
        server.keepInMain = false;
        server.sound = true;
        layout.add(server, null, 250, 40, 140, 60);
        layout.main().select(layout.mainTab());
        w.received("Welcome back", false);
        assertEquals(1, host.sounds, "the tab's sound");
        host.text.drawn.clear();
        frame(w, g, false, 0, 0);
        assertTrue(host.text.drawn.contains("Steve: hello"));
        assertEquals(2, host.text.drawn.stream().filter(s -> s.contains("Restart") || s.contains("Welcome")).count(),
                "server messages only in the server window: " + host.text.drawn);

        // stacked message replaces the newest
        w.received("Welcome back (x2)", true);
        assertEquals(3, w.store().size());
    }

    @Test
    void tabBarButtonsAndDragging() {
        FakeHost host = new FakeHost();
        ChatLayout layout = new ChatLayout(null);
        ChatWindows w = new ChatWindows(host, layout);
        for (int i = 0; i < 30; i++) {
            w.received("message number " + i, false);
        }
        FakeGraphics g = new FakeGraphics();
        frame(w, g, true, 0, 0);
        ChatWindows.Box b = w.box(layout.main(), host.text.options(), true, 400, 300);
        assertEquals(260, b.bottom(), "where Minecraft's chat is: 40 above the bottom");
        assertEquals(b.top() - ChatWindows.TAB_H, b.barTop());

        // "+" opens the wizard
        int plusX = b.right() - ChatWindows.BUTTON_W - ChatWindows.BUTTON_W - 2 + 4;
        assertTrue(w.click(plusX, b.barTop() + 6, 0));
        assertInstanceOf(TabWizard.class, host.views.get(0));

        // "≡" opens the list
        assertTrue(w.click(b.right() - 6, b.barTop() + 6, 0));
        assertNotNull(w.menu);
        assertTrue(w.click(5, 5, 0), "a click next to the menu closes it");
        assertNull(w.menu);

        // dragging the bar moves the window
        frame(w, g, true, 30, b.barTop() + 6);
        assertTrue(w.click(30, b.barTop() + 6, 0));
        host.mouseDown = true;
        frame(w, g, true, 80, b.barTop() - 14);
        host.mouseDown = false;
        frame(w, g, true, 80, b.barTop() - 14);
        assertEquals(b.x() + 50, layout.main().x);
        assertEquals(60, layout.main().bottom);

        // the right edge resizes the main window (the chat module's size)
        b = w.box(layout.main(), host.text.options(), true, 400, 300);
        frame(w, g, true, b.right(), b.top() + 20);
        assertTrue(w.click(b.right(), b.top() + 20, 0));
        host.mouseDown = true;
        frame(w, g, true, b.right() + 40, b.top() + 20);
        host.mouseDown = false;
        frame(w, g, true, b.right() + 40, b.top() + 20);
        assertTrue(host.custom);
        assertEquals(160, host.width);

        // scrolling up and clicking a message runs its click event
        assertTrue(w.scroll(b.x() + 20, b.bottom() - 4, 1));
        assertEquals(7, layout.main().scroll);
        frame(w, g, true, 0, 0);
        b = w.box(layout.main(), host.text.options(), true, 400, 300);
        int tx = b.x() + ChatWindows.PAD + 3;
        assertTrue(w.click(tx, b.bottom() - 4, 0));
        assertEquals(0, host.text.clicked.size(), "the click event comes when the mouse goes up");
        host.mouseDown = false;
        frame(w, g, true, tx, b.bottom() - 4);
        assertEquals(1, host.text.clicked.size());
        assertTrue(host.text.clicked.get(0).toString().startsWith("style:"));

        // holding the left button and dragging scrolls the messages; the window stays where it is
        int xBefore = layout.main().x;
        int bottomBefore = layout.main().bottom;
        int scrollBefore = layout.main().scroll;
        assertTrue(w.click(tx, b.bottom() - 30, 0));
        host.mouseDown = true;
        frame(w, g, true, tx, b.bottom() - 30 + 27); // three lines down
        assertEquals(scrollBefore + 3, layout.main().scroll, "dragging down shows older messages");
        frame(w, g, true, tx, b.bottom() - 30 - 9); // one line up from the start
        assertEquals(scrollBefore - 1, layout.main().scroll);
        host.mouseDown = false;
        frame(w, g, true, tx, b.bottom() - 30 - 9);
        assertEquals(1, host.text.clicked.size(), "a drag is no click");
        assertEquals(xBefore, layout.main().x);
        assertEquals(bottomBefore, layout.main().bottom);

        // the left edge at the screen edge is easy to grab
        assertEquals(1, ChatWindows.edgesAt(new ChatWindows.Box(0, 100, 200, 200, 88), 2, 150) & 1);

        // right-click: message menu with "Filter"
        assertTrue(w.click(b.x() + 20, b.bottom() - 4, 1));
        assertTrue(w.menu.items.stream().anyMatch(i -> i.label().equals("tabs.filter")));
    }

    @Test
    void smoothChatSlidesTheNewestMessageInFromBelow() {
        FakeHost host = new FakeHost();
        host.smooth = true;
        ChatWindows w = new ChatWindows(host, new ChatLayout(null));
        w.received("hello", false);
        long arrived = w.store().all().get(w.store().size() - 1).time();
        FakeGraphics g = new FakeGraphics();
        w.render(g, 400, 300, false, false, arrived + 30);
        assertEquals(1, g.scissors.size(), "clipped at the bottom of the window while sliding");
        assertTrue(g.translations.stream().anyMatch(t -> t[0] == 0 && t[1] > 0), "moved down, sliding up");
        assertEquals(List.of("hello"), host.text.drawn, "drawn while it slides in");

        FakeGraphics done = new FakeGraphics();
        w.render(done, 400, 300, false, false, arrived + 1000);
        assertTrue(done.scissors.isEmpty(), "settled: drawn as usual");

        host.smooth = false;
        FakeGraphics off = new FakeGraphics();
        w.render(off, 400, 300, false, false, arrived + 30);
        assertTrue(off.scissors.isEmpty(), "off: appears at once");
    }

    @Test
    void peekShowsFadedMessagesWithoutOpeningTheChat() {
        FakeHost host = new FakeHost();
        ChatWindows w = new ChatWindows(host, new ChatLayout(null));
        w.received("an old message", false);
        long later = System.currentTimeMillis() + 60_000; // long after it faded (10 s)
        FakeGraphics g = new FakeGraphics();
        w.render(g, 400, 300, false, false, later);
        assertTrue(host.text.drawn.isEmpty(), "closed chat: faded out");
        w.render(g, 400, 300, false, true, later);
        assertEquals(List.of("an old message"), host.text.drawn, "peek key held: shown again");
        assertFalse(w.click(10, 255, 0), "nothing to click while peeking");
    }

    @Test
    void newWindowsGoBesideOrAboveTheMainChat() {
        FakeHost host = new FakeHost();
        ChatWindows w = new ChatWindows(host, new ChatLayout(null));
        frame(w, new FakeGraphics(), true, 0, 0);
        int[] beside = w.newWindowPlace();
        assertEquals(128 + 6, beside[0], "right of the main chat (120 + 8 wide)");
        assertEquals(40, beside[1]);

        host.custom = true;
        host.width = 300; // no room at the side any more
        frame(w, new FakeGraphics(), true, 0, 0);
        int[] above = w.newWindowPlace();
        assertEquals(0, above[0]);
        assertEquals(300 - (260 - 90 - ChatWindows.TAB_H - 4), above[1], "its bottom just above the main chat's tab bar");
    }

    @Test
    void unreadCountsAndSelecting() {
        FakeHost host = new FakeHost();
        ChatLayout layout = new ChatLayout(null);
        ChatWindows w = new ChatWindows(host, layout);
        ChatTab steve = new ChatTab(layout.newTabId(), "Steve", new ChatRule(ChatRule.Kind.PLAYER, "Steve"));
        layout.add(steve, layout.main(), 0, 0, 0, 0);
        layout.main().select(layout.mainTab());
        host.text.online.add("Steve");
        w.received("Steve: one", false);
        w.received("Steve: two", false);
        assertEquals(2, steve.unread);
        layout.main().select(steve);
        assertEquals(0, steve.unread);
        assertEquals(2, w.view(steve).size());
        assertEquals(2, w.view(layout.mainTab()).size(), "kept in the main chat too");
    }

    // --- long history and sessions

    private static ChatEntry old(long id, String text) {
        return ChatEntry.message(id, text, text, null, null, 0);
    }

    @Test
    void openingAVeryLongChatWrapsOnlyALittlePerFrame() {
        FakeHost host = new FakeHost();
        host.history = 16384;
        ChatWindows w = new ChatWindows(host, new ChatLayout(null));
        List<ChatEntry> saved = new ArrayList<>();
        for (int i = 1; i <= 16384; i++) {
            saved.add(old(i, i % 2 == 0 ? "short" : "a message that needs two lines")); // 18 characters per line
        }
        w.store().restore(saved, w.store().nextId(), 16384);
        frame(w, new FakeGraphics(), false, 0, 0);
        assertEquals(0, host.text.wraps, "closed: all faded out long ago");
        int frames = 0;
        int before;
        do {
            before = host.text.wraps;
            frame(w, new FakeGraphics(), true, 0, 0);
            int now = host.text.wraps - before;
            assertTrue(now <= 300, "wrapped in one frame: " + now);
            frames++;
        } while (host.text.wraps > before && frames < 1000);
        assertEquals(16384, host.text.wraps, "every message once");
        for (int i = 0; i < 4000; i++) {
            w.scroll(20, 200, 1);
        }
        frame(w, new FakeGraphics(), true, 0, 0);
        assertEquals(16384 / 2 * 3 - 10, w.layout().main().scroll, "up to the first message, ten lines on screen");
        assertTrue(host.text.drawn.get(host.text.drawn.size() - 1).startsWith("a message"));

        // a new message does not start all over
        before = host.text.wraps;
        w.received("new", false);
        frame(w, new FakeGraphics(), true, 0, 0);
        assertTrue(host.text.wraps - before <= 1);
    }

    @Test
    void theSessionLineIsOnlyInTheOpenChatAndNoMessage() {
        FakeHost host = new FakeHost();
        ChatWindows w = new ChatWindows(host, new ChatLayout(null));
        long from = w.store().nextId();
        long now = System.currentTimeMillis();
        w.store().restore(List.of(ChatEntry.message(1, "before", "before", null, null, now), ChatEntry.session(2, "s", "04.03.2026 18:05", now)),
                from, 100);
        w.received("after", false);
        FakeGraphics closed = new FakeGraphics();
        frame(w, closed, false, 0, 0);
        assertFalse(closed.texts.contains("04.03.2026 18:05"));
        assertEquals(List.of("after", "before"), host.text.drawn, "no gap for it either");

        FakeGraphics open = new FakeGraphics();
        frame(w, open, true, 0, 0);
        assertTrue(open.texts.contains("04.03.2026 18:05"));
        ChatWindows.Box b = w.box(w.layout().main(), host.text.options(), true, 400, 300);
        int x = b.x() + 40;
        assertFalse(w.click(x, b.bottom() - 9 - 4, 0), "the second line from below: nothing to click");
        assertFalse(w.click(x, b.bottom() - 9 - 4, 1), "and no menu");
        assertNull(w.menu);
        assertTrue(w.click(x, b.bottom() - 2 * 9 - 4, 1), "the message above it has one");
        assertNotNull(w.menu);

        FakeGraphics peek = new FakeGraphics();
        w.render(peek, 400, 300, false, true, now + 60_000);
        assertTrue(peek.texts.contains("04.03.2026 18:05"), "the peek key shows the chat like the open one");
    }

    @Test
    void tabsHaveSessionLinesOnlyBetweenTheirMessages() {
        FakeHost host = new FakeHost();
        ChatLayout layout = new ChatLayout(null);
        ChatWindows w = new ChatWindows(host, layout);
        ChatTab tab = new ChatTab(layout.newTabId(), "Votes", new ChatRule(ChatRule.Kind.CONTAINS, "vote"));
        layout.add(tab, layout.main(), 0, 0, 0, 0);
        w.store().restore(List.of(old(1, "hi"), ChatEntry.session(2, "s", "first", 0), old(3, "vote 1"), ChatEntry.session(4, "s", "second", 0),
                old(5, "hello"), ChatEntry.session(6, "s", "third", 0)), w.store().nextId(), 100);
        w.received("vote 2", false);
        assertEquals(List.of("vote 1", "third", "vote 2"), w.view(tab).stream().map(ChatEntry::clean).toList(),
                "not above the first message, not two in a row");
        assertEquals(7, w.view(layout.mainTab()).size());
        assertEquals(1, layout.mainTab().unread, "restored messages are not new");
    }

    @Test
    void aRepeatedMessageMovesInEveryTabAndIsNotCountedAgain() {
        FakeHost host = new FakeHost();
        ChatLayout layout = new ChatLayout(null);
        ChatWindows w = new ChatWindows(host, layout);
        ChatTab tab = new ChatTab(layout.newTabId(), "Votes", new ChatRule(ChatRule.Kind.CONTAINS, "vote"));
        tab.sound = true;
        layout.add(tab, layout.main(), 0, 0, 0, 0);
        layout.main().select(layout.mainTab());
        ChatEntry first = w.received("vote", "vote", "vote", -1, 1);
        w.received("hi", "hi", "hi", -1, 2);
        w.view(tab);
        w.received("vote (2)", "vote", "vote", first.id(), 3);
        assertEquals(List.of("vote (2)"), w.view(tab).stream().map(e -> e.component().toString()).toList());
        assertEquals(List.of("hi", "vote (2)"), w.view(layout.mainTab()).stream().map(e -> e.component().toString()).toList());
        assertEquals(1, tab.unread);
        assertEquals(1, host.sounds);
    }
}
