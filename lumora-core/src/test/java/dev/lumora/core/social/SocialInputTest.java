package dev.lumora.core.social;

import com.google.gson.JsonObject;
import dev.lumora.api.input.Keys;
import dev.lumora.core.FakeGraphics;
import dev.lumora.core.ui.PopupMenu;
import dev.lumora.social.Conv;
import dev.lumora.social.Js;
import dev.lumora.social.model.Friend;
import dev.lumora.social.model.FriendMeta;
import dev.lumora.social.model.Group;
import dev.lumora.social.model.Member;
import dev.lumora.social.model.StatusText;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static dev.lumora.core.social.SocialFixture.ALEX;
import static dev.lumora.core.social.SocialFixture.ME;
import static dev.lumora.core.social.SocialFixture.MENU;
import static dev.lumora.core.social.SocialFixture.TOBY;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Where keys, clicks and typed text go, and that nothing written is lost. */
class SocialInputTest {
    private static final String DM = Conv.dm(ME.uuid, ALEX.uuid);

    @TempDir
    Path dir;
    private final ChatStore store = new ChatStore(ALEX.uuid);
    private SocialFixture f;
    private List<String> sent;
    private SocialView view;

    @BeforeEach
    void setUp() throws Exception {
        f = ChatStore.fixture(dir, store);
        sent = f.connect();
        f.receive(SocialFixture.welcome(List.of(new Friend(ALEX, MENU, 1), new Friend(TOBY, MENU, 1))));
        view = f.view();
        SocialFixture.draw(view);
    }

    @AfterEach
    void tearDown() {
        f.close();
    }

    private void type(String s) {
        for (char c : s.toCharArray()) {
            view.charTyped(c);
        }
    }

    private void key(int key) {
        view.keyPressed(key, false, false);
    }

    // ------------------------------------------------------------------ windows

    /** What is written about a player must never go to that player. */
    @Test
    void theReportNeverTypesIntoTheChat() throws Exception {
        f.platform.clipboard = "pasted";
        view.select(DM);
        SocialFixture.draw(view);
        TextInput chat = view.field();
        type("draft");
        assertEquals("draft", chat.value());

        view.report(ALEX.uuid, ALEX.name);
        type("a");
        SocialFixture.click(view, "Report Alex"); // the background of the window
        type("b");
        SocialFixture.click(view, "Report"); // no reason chosen: only a hint
        type("c");
        view.keyPressed(Keys.V, true, false);
        key(Keys.ENTER);
        key(335);
        key(Keys.TAB);
        view.keyPressed(Keys.F, true, false);
        assertEquals("draft", chat.value());
        assertNotSame(chat, view.field());
        assertEquals("abcpasted", view.field().value());
        assertEquals(SocialView.Section.MESSAGES, view.section());
        ChatStore.settle(f);
        assertEquals(List.of(), store.written, "nothing was sent");

        assertFalse(view.closeRequested());
        assertSame(chat, view.field(), "the chat has the keyboard again");
        SocialFixture.draw(view);
        key(Keys.ENTER);
        ChatStore.settle(f);
        assertEquals("draft", Js.str(store.written.get(0), "text", ""));
    }

    /** Menus, also the ones that ask "Really?". */
    @Test
    void nothingIsTypedBelowAMenu() throws Exception {
        view.select(DM);
        FakeGraphics g = SocialFixture.draw(view);
        TextInput chat = view.field();
        type("draft");
        int[] row = SocialFixture.at(g, "Alex");
        view.mouseClicked(row[0] + 2, row[1] + 2, 1);
        SocialFixture.draw(view);
        for (int i = 0; i < 2; i++) {
            assertNull(view.field());
            assertTrue(view.charTyped('x'), "used up");
            assertTrue(view.keyPressed(Keys.ENTER, false, false));
            assertTrue(view.keyPressed(Keys.V, true, false));
            assertEquals("draft", chat.value());
            ChatStore.settle(f);
            assertEquals(List.of(), store.written);
            if (i == 0) {
                SocialFixture.click(view, "Remove friend");
                assertTrue(SocialFixture.draw(view).texts.contains("Really remove Alex?"));
            }
        }
        assertFalse(view.closeRequested());
        type("!");
        assertEquals("draft!", chat.value());
        assertNull(SocialFixture.last(sent, "friend.remove"));
    }

    @Test
    void nothingIsTypedBelowTheEmojis() throws Exception {
        for (int i = 0; i < 1000 && f.social.emojis() == null; i++) {
            Thread.sleep(10); // read in the background
        }
        assertNotNull(f.social.emojis());
        view.show(SocialView.Section.SETTINGS);
        SocialFixture.click(view, "What are you up to?");
        TextInput text = view.field();
        type("a");
        SocialFixture.click(view, "☺");
        assertNull(view.field());
        type("b");
        key(Keys.ENTER);
        key(Keys.TAB);
        SocialFixture.draw(view);
        assertEquals("a", text.value());
        assertNull(SocialFixture.last(sent, "status.text.set"));
        assertEquals(SocialView.Section.SETTINGS, view.section());
        assertFalse(view.closeRequested(), "Escape closes only the emojis");
        assertTrue(view.closeRequested());
        SocialFixture.draw(view);
        SocialFixture.click(view, "☺");
        view.show(SocialView.Section.MESSAGES);
        view.select(DM);
        SocialFixture.draw(view);
        assertNotNull(view.field(), "another part of the view opens without the emojis");
    }

    @Test
    void theReportStaysUntilTheServerHasIt() {
        view.report(TOBY.uuid, TOBY.name);
        view.report(ALEX.uuid, ALEX.name);
        assertFalse(SocialFixture.draw(view).texts.contains("Report Toby"));
        type("text");
        SocialFixture.click(view, "Insult");
        SocialFixture.click(view, "Report");
        JsonObject first = SocialFixture.last(sent, "report");
        int before = sent.size();
        SocialFixture.click(view, "Report");
        assertEquals(before, sent.size(), "one at a time");
        f.answer(first, "error");
        assertTrue(SocialFixture.draw(view).texts.contains("Report Alex"));
        assertEquals("text", view.field().value(), "nothing is lost");
        SocialFixture.click(view, "Report");
        JsonObject second = SocialFixture.last(sent, "report");
        assertEquals("insult", Js.str(second, "reason", ""));
        f.answer(second, "ok");
        SocialFixture.draw(view);
        assertFalse(SocialFixture.draw(view).texts.contains("Report Alex"));
    }

    @Test
    void aMenuLongerThanTheScreenScrolls() {
        PopupMenu m = new PopupMenu(10, 150);
        List<Integer> chosen = new ArrayList<>();
        for (int i = 0; i < 50; i++) {
            int n = i;
            m.add(PopupMenu.Item.of("Folder " + i, () -> chosen.add(n)));
        }
        m.render(new FakeGraphics(), 400, 240, 0, 0);
        assertTrue(m.y >= 0 && m.y + m.h <= 240, m.y + " " + m.h);
        assertFalse(m.scrolled(300, 100, -1), "beside the menu");
        assertEquals(0, m.itemAt(m.x + 5, m.y + 4));
        for (int i = 0; i < 60; i++) {
            assertTrue(m.scrolled(m.x + 5, 100, -1));
        }
        assertEquals(49, m.itemAt(m.x + 5, m.y + m.h - 4));
        FakeGraphics g = new FakeGraphics();
        m.render(g, 400, 240, 0, 0);
        assertTrue(g.texts.contains("Folder 49") && !g.texts.contains("Folder 0"), g.texts.toString());
    }

    // ------------------------------------------------------------------ notes

    @Test
    void readingANoteKeepsItsLines() {
        String text = "first line\nsecond line\n\nlast";
        f.social.notes().setNote(ALEX.uuid, text);
        view.profile(ALEX.uuid, ALEX.name);
        SocialFixture.clickSmall(view, "first line");
        assertEquals(text, view.field().value());
        SocialFixture.draw(view);
        view.closeRequested();
        assertEquals(text, f.social.notes().view().friend(ALEX.uuid).note(), "only opened");

        SocialFixture.clickSmall(view, "first line");
        type("!");
        view.keyPressed(Keys.ENTER, false, true);
        type("x");
        f.platform.clipboard = "y\r\nz";
        view.keyPressed(Keys.V, true, false);
        key(Keys.ENTER);
        assertNull(view.field());
        assertEquals(text + "!\nxy\nz", f.social.notes().view().friend(ALEX.uuid).note());

        SocialFixture.clickSmall(view, "first line");
        type("?");
        view.show(SocialView.Section.PARTY);
        assertTrue(f.social.notes().view().friend(ALEX.uuid).note().endsWith("z?"), "saved when something else opens");
    }

    // ------------------------------------------------------------------ friends list

    /** A friend on this server is listed twice; the arrow keys go through every row. */
    @Test
    void arrowKeysPassFriendsListedTwice() {
        f.onServer(ALEX);
        SocialFixture.draw(view);
        List<String> parts = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            key(Keys.DOWN);
            FriendRows.Row r = view.friends().rows().get(view.friends().selectedRow());
            parts.add(r.title + " " + r.part);
        }
        assertEquals(List.of("Alex " + FriendRows.HERE, "Alex 0", "Toby 0", "Toby 0"), parts);
        key(Keys.UP);
        key(Keys.UP);
        assertEquals(ALEX.uuid, view.friends().selected());
        assertEquals(FriendRows.HERE, view.friends().rows().get(view.friends().selectedRow()).part);
        view.keyPressed(Keys.DOWN, true, false);
        JsonObject order = SocialFixture.last(sent, "friend.order");
        assertNotNull(order, "sorts the row among the others");
        assertEquals("[\"" + TOBY.uuid + "\",\"" + ALEX.uuid + "\"]", order.get("uuids").toString());
        key(335);
        assertEquals(DM, view.selected(), "Enter of the keypad opens the chat");
    }

    @Test
    void draggingEndsWithThePartOfTheView() {
        f.metas(Map.of(ALEX.uuid, new FriendMeta(false, true, 0, 0, List.of())));
        FakeGraphics g = SocialFixture.draw(view);
        int[] alex = SocialFixture.at(g, "Alex");
        int[] toby = SocialFixture.at(g, "Toby");
        view.mouseClicked(alex[0] + 2, alex[1] + 2, 0);
        view.mouseDragged(alex[0] + 2, alex[1] + 12, 0);
        assertTrue(view.friends().dragging());
        key(Keys.TAB);
        assertFalse(view.friends().dragging());

        view.show(SocialView.Section.FRIENDS);
        SocialFixture.draw(view);
        view.mouseClicked(alex[0] + 2, alex[1] + 2, 0);
        view.mouseDragged(alex[0] + 2, alex[1] + 12, 0);
        view.mouseReleased(toby[0] + 2, toby[1] + 2, 0);
        JsonObject meta = SocialFixture.last(sent, "friend.meta");
        assertNotNull(meta, "dropped on the others: out of the pinned ones");
        assertFalse(Js.bool(meta, "pinned", true));
    }

    // ------------------------------------------------------------------ the rest

    @Test
    void changingAStatusTextKeepsItsEnd() {
        long until = System.currentTimeMillis() + 3 * 60 * 60_000L;
        f.receive(Js.op("settings").put("settings", Js.obj().put("requestPolicy", "everyone").put("presenceMode", "online")
                .put("statusText", new StatusText("Building", "", until).json()).json()));
        view.show(SocialView.Section.SETTINGS);
        assertTrue(SocialFixture.draw(view).texts.stream().anyMatch(t -> t.startsWith("until ")), "the end is one of the choices");
        SocialFixture.click(view, "Building");
        type("!");
        key(Keys.ENTER);
        JsonObject set = SocialFixture.last(sent, "status.text.set");
        assertEquals("Building!", Js.str(set, "text", ""));
        assertEquals(until, Js.num(set, "until", 0));
        SocialFixture.click(view, "Do not clear");
        SocialFixture.click(view, "Save");
        assertEquals(0, Js.num(SocialFixture.last(sent, "status.text.set"), "until", -1));
    }

    @Test
    void thePlayerIsAskedForAgainAfterANewLogin() {
        view.profile(ALEX.uuid, ALEX.name);
        SocialFixture.draw(view);
        JsonObject first = SocialFixture.last(sent, "player.card");
        assertEquals(ALEX.uuid, Js.str(first, "uuid", ""));
        f.answer(first, "error");
        SocialFixture.draw(view);
        assertEquals(first, SocialFixture.last(sent, "player.card"), "not at once after a failure");
        f.receive(SocialFixture.welcome(List.of(new Friend(ALEX, MENU, 1))));
        SocialFixture.draw(view);
        assertNotEquals(first, SocialFixture.last(sent, "player.card"), "the card may have changed while offline");
    }

    /** Texts are cut and measured once; a frame without a change only draws (single symbols are not worth keeping). */
    @Test
    void aFrameWithoutAChangeMeasuresNothing() {
        List<Friend> friends = new ArrayList<>();
        friends.add(new Friend(ALEX, MENU, 1));
        for (int i = 0; i < 200; i++) {
            friends.add(SocialFixture.friend(i, i % 2 == 0));
        }
        Group group = new Group("g1", "A group with a rather long name", "Description", "flag", 0x8B5CF6, ME.uuid, List.of(),
                List.of(new Member(ME, "owner", 1), new Member(ALEX, "member", 1)), 1);
        f.receive(SocialFixture.welcome(friends).put("groups", Js.array(List.of(group), Group::json)));
        view.profile(ALEX.uuid, ALEX.name);
        for (SocialView.Section s : SocialView.Section.values()) {
            view.show(s);
            if (s == SocialView.Section.MESSAGES) {
                view.select(group.conv());
            }
            SocialFixture.draw(view);
            SocialFixture.draw(view);
            FakeGraphics g = SocialFixture.draw(view);
            assertTrue(g.texts.size() > 5, s + ": " + g.texts);
            assertEquals(List.of(), g.measured.stream().filter(t -> t.length() > 2).toList(), s.toString());
        }
    }
}
