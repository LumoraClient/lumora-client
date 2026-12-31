package dev.lumora.core.social;

import com.google.gson.JsonObject;
import dev.lumora.api.input.Keys;
import dev.lumora.core.FakeGraphics;
import dev.lumora.social.Conv;
import dev.lumora.social.Js;
import dev.lumora.social.e2ee.DeviceKeys;
import dev.lumora.social.model.Friend;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.function.Predicate;

import static dev.lumora.core.social.SocialFixture.ALEX;
import static dev.lumora.core.social.SocialFixture.ME;
import static dev.lumora.core.social.SocialFixture.MENU;
import static dev.lumora.core.social.SocialFixture.TOBY;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The encrypted direct chat in the game. */
class DirectChatTest {
    private static final String DM = Conv.dm(ME.uuid, ALEX.uuid);

    @TempDir
    Path dir;
    private final ChatStore store = new ChatStore(ALEX.uuid);
    private SocialFixture f;
    private List<String> sent;
    private SocialView view;

    private void open() throws Exception {
        f = ChatStore.fixture(dir, store);
        start();
    }

    private void start() throws Exception {
        sent = f.connect();
        f.receive(SocialFixture.welcome(List.of(new Friend(ALEX, MENU, 1))));
        view = f.view();
        view.select(DM);
        if (f.client.chats() != null) {
            ChatStore.settle(f);
        }
    }

    @AfterEach
    void close() {
        if (f != null) { // not every test opens a chat
            f.close();
        }
    }

    private void type(String s) {
        for (char c : s.toCharArray()) {
            view.charTyped(c);
        }
    }

    private static boolean shows(FakeGraphics g, Predicate<String> text) {
        return g.texts.stream().anyMatch(text);
    }

    @Test
    void whatIsWrittenGoesThroughTheLibraryOnly() throws Exception {
        open();
        SocialFixture.draw(view);
        type("Secret");
        view.keyPressed(Keys.ENTER, false, false);
        ChatStore.settle(f);
        assertEquals(1, store.written.size());
        assertEquals("Secret", Js.str(store.written.get(0), "text", ""));
        assertEquals(ALEX.uuid, Js.str(store.written.get(0), "uuid", ""));
        assertTrue(SocialFixture.draw(view).texts.contains("Secret"));
        assertTrue(view.field().isEmpty());
        assertTrue(sent.stream().noneMatch(s -> s.contains("Secret")), "never in a message to the server: " + sent);
    }

    /** Without keys nothing is written, instead of writing without encryption. */
    @Test
    void withoutKeysNothingCanBeWritten() throws Exception {
        f = new SocialFixture(dir);
        start();
        FakeGraphics g = SocialFixture.draw(view);
        assertNull(view.field());
        assertTrue(shows(g, t -> t.startsWith("Not set up yet")), g.texts.toString());
        view.keyPressed(Keys.ENTER, false, false);
        assertNull(SocialFixture.last(sent, "msg.send"));
    }

    @Test
    void saysWhyNothingGoesOut() throws Exception {
        store.line(true, "Hello").problem = "changed";
        f = new SocialFixture(dir, new DeviceKeys(() -> store));
        f.client.keys().start(); // the keys are there, but this connection says nothing about them
        assertTrue(f.client.keys().ready(ME.uuid, 10_000));
        start();
        f.receive(SocialFixture.welcome(List.of(new Friend(ALEX, MENU, 1))).put("caps", Js.array(List.of("e2ee.chat"), Js::prim)));
        FakeGraphics g = SocialFixture.draw(view);
        assertTrue(shows(g, t -> t.startsWith("The identity of Alex")), g.texts.toString());
        assertNotNull(view.field(), "it waits until the player has decided");
    }

    @Test
    void aLongHistoryDrawsOnlyWhatIsVisibleAndLoadsTheRest() throws Exception {
        for (int i = 1; i <= 120; i++) {
            store.line(i % 3 == 0, "Line " + i);
        }
        open();
        FakeGraphics g = SocialFixture.draw(view);
        assertTrue(g.texts.contains("Line 120"), g.texts.toString());
        assertFalse(g.texts.contains("Line 71"));
        assertEquals(50, f.client.chats().history(ALEX.uuid).lines().size());
        SocialFixture.draw(view);
        assertEquals(List.of(), SocialFixture.draw(view).measured.stream().filter(t -> t.length() > 2).toList(), "measured once");

        int[] at = SocialFixture.at(g, "Line 120");
        for (int i = 0; i < 100 && !SocialFixture.draw(view).texts.contains("Line 1"); i++) {
            view.mouseScrolled(at[0], at[1], 10);
            SocialFixture.draw(view);
            ChatStore.settle(f);
        }
        assertTrue(SocialFixture.draw(view).texts.contains("Line 1"), "everything can be reached");
        assertTrue(f.client.chats().history(ALEX.uuid).complete());
    }

    /** Exactly the chosen messages go to the team, and the player sees them before. */
    @Test
    void aReportCarriesOnlyWhatWasChosen() throws Exception {
        store.line(false, "Insult one").line(true, "Stop it").line(false, "Private matter");
        open();
        SocialFixture.click(view, "⋯");
        SocialFixture.click(view, "Report messages");
        SocialFixture.click(view, "Insult one");
        SocialFixture.click(view, "Private matter");
        SocialFixture.click(view, "Private matter"); // not this one after all
        SocialFixture.click(view, "Stop it");
        SocialFixture.click(view, "Next");
        FakeGraphics g = SocialFixture.draw(view);
        assertTrue(g.texts.containsAll(List.of("Report Alex", "Alex: Insult one", "You: Stop it")), g.texts.toString());
        assertFalse(shows(g, t -> t.contains(": Private matter")));
        assertNull(SocialFixture.last(sent, "report"), "nothing before the player decides");
        SocialFixture.click(view, "Insult");
        SocialFixture.click(view, "Report");
        ChatStore.settle(f); // the library looks for the proof first
        JsonObject report = SocialFixture.last(sent, "report");
        assertNotNull(report);
        List<JsonObject> said = Js.list(report, "messages", x -> x);
        assertEquals(List.of("content", "at", "stamp"), List.copyOf(said.get(0).entrySet().stream().map(java.util.Map.Entry::getKey).toList()));
        assertEquals(2, said.size(), "what proves the two of them");
        assertFalse(report.has("chat"));
    }

    @Test
    void whatCannotBeProvenIsNotReported() throws Exception {
        store.add(ALEX.uuid, "text", "Old one", Js.obj().put("provable", false).json());
        open();
        SocialFixture.click(view, "⋯");
        SocialFixture.click(view, "Report messages");
        SocialFixture.click(view, "Old one");
        assertTrue(shows(SocialFixture.draw(view), s -> s.contains("0/")), "it is not chosen");
    }

    @Test
    void filesLinksAndEmotesStandInTheMessage() throws Exception {
        JsonObject more = Js.obj().put("files", Js.array(List.of("notes.txt", "photo.webp"), n -> Js.obj().put("id", ALEX.uuid).put("name", n)
                        .put("size", 2500).put("kind", n.endsWith("webp") ? "webp" : "file").put("width", n.endsWith("webp") ? 40 : 0)
                        .put("height", n.endsWith("webp") ? 30 : 0).json()))
                .put("link", Js.obj().put("url", "https://example.com/a").put("title", "A title").put("description", "Words").json()).json();
        store.add(ALEX.uuid, "text", "", more);
        open();
        FakeGraphics g = SocialFixture.draw(view);
        for (String s : List.of("notes.txt", "photo.webp", "2 KB", "A title", "Words", "example.com")) {
            assertTrue(shows(g, t -> t.equals(s)), s);
        }
    }

    @Test
    void aMessageIsForwardedByTheLibrary() throws Exception {
        store.line(false, "Pass it on");
        open();
        f.client.chats().forward(TOBY.uuid, ALEX.uuid, ChatStore.id(1)).get(10, java.util.concurrent.TimeUnit.SECONDS);
        JsonObject c = store.written.get(0);
        assertEquals("forward", Js.str(c, "kind", ""));
        assertEquals(List.of(TOBY.uuid, ALEX.uuid, ChatStore.id(1)), List.of(Js.str(c, "uuid", ""), Js.str(c, "from", ""), Js.str(c, "id", "")));
        assertFalse(c.has("text"), "the words stay in the library");
    }

    private static final String GROUP = "a5".repeat(16);

    private FakeGraphics openGroup(ChatStore squad) throws Exception {
        f = ChatStore.fixture(dir, squad);
        sent = f.connect();
        JsonObject circle = Js.obj().put("encrypted", true).put("id", GROUP).put("owner", ALEX.uuid).put("members", Js.array(List.of(ALEX, ME, TOBY),
                p -> Js.obj().put("profile", p.json()).put("joined", 1).json())).json();
        f.receive(SocialFixture.welcome(List.of(new Friend(ALEX, MENU, 1))).put("caps", Js.array(List.of("e2ee.chat", "e2ee.groups"), Js::prim))
                .put("encryptedGroups", Js.array(List.of(circle), x -> x)));
        view = f.view();
        view.select(Conv.group(GROUP));
        ChatStore.settle(f);
        return SocialFixture.draw(view);
    }

    private static ChatStore squad() {
        return new ChatStore(GROUP, List.of(ALEX.uuid, ME.uuid, TOBY.uuid));
    }

    @Test
    void aGroupShowsWhoWroteAndWhatHappened() throws Exception {
        JsonObject created = Js.obj().put("events", Js.array(List.of(Js.obj().put("what", "created").put("text", "Squad").json()), x -> x)).json();
        FakeGraphics g = openGroup(squad().add(ALEX.uuid, "event", "", created).add(ALEX.uuid, "text", "Hello all", new JsonObject())
                .add(ALEX.uuid, "text", "Anyone?", new JsonObject()).add(TOBY.uuid, "text", "Yes", new JsonObject()));
        assertTrue(g.texts.contains("Alex created the group “Squad”"), g.texts.toString());
        assertTrue(g.texts.containsAll(List.of("Hello all", "Anyone?", "Yes", "★ Owner")), g.texts.toString());
        int first = g.texts.indexOf("Hello all");
        int then = g.texts.indexOf("Anyone?");
        assertEquals("Alex", g.texts.subList(0, first).stream().filter("Alex"::equals).findFirst().orElse(null));
        assertFalse(g.texts.subList(first, then).contains("Alex"), "named once");
    }

    @Test
    void aNameBehindAnAtIsCompletedAndSentAlong() throws Exception {
        ChatStore squad = squad().line(true, "Hi");
        openGroup(squad);
        type("Hey @to");
        assertTrue(SocialFixture.draw(view).texts.contains("Toby"));
        view.keyPressed(Keys.TAB, false, false);
        assertEquals("Hey @Toby ", view.field().value());
        view.keyPressed(Keys.ENTER, false, false);
        ChatStore.settle(f);
        assertEquals("[\"" + TOBY.uuid + "\"]", squad.written.get(0).get("mentions").toString());
        type("mail@to");
        SocialFixture.draw(view);
        view.keyPressed(Keys.ENTER, false, false);
        ChatStore.settle(f);
        assertEquals("[]", squad.written.get(1).get("mentions").toString(), "an address is no mention");
        assertTrue(sent.stream().noneMatch(s -> s.contains("Hey")), "never in a message to the server: " + sent);
    }

    @Test
    void namesAreFoundOnlyAsAWhole() {
        assertEquals("", DirectChat.partial("@"));
        assertEquals("Al", DirectChat.partial("Hi @Al"));
        assertNull(DirectChat.partial("a@Al"));
        assertNull(DirectChat.partial("Hi @Al "));
        assertEquals(3, DirectChat.mention("Hi @alex!", "Alex", 0));
        assertEquals(-1, DirectChat.mention("Hi @alexander", "Alex", 0));
    }

    /** What was written before encryption can be read, but nothing new goes there. */
    @Test
    void anOldGroupIsReadOnly() throws Exception {
        open();
        f.receive(Js.op("group").put("group", Js.obj().put("id", "abc").put("name", "Old squad").put("owner", ME.uuid).put("members",
                Js.array(List.of(ME, ALEX), p -> Js.obj().put("profile", p.json()).put("role", "member").json())).json()));
        view.select(Conv.group("abc"));
        FakeGraphics g = SocialFixture.draw(view);
        assertTrue(g.texts.contains("Not encrypted, read only"), g.texts.toString());
        assertNull(view.field());
    }

    /** Old messages stay readable, but are marked and cannot be answered there. */
    @Test
    void oldMessagesAreMarkedAndReadOnly() throws Exception {
        open();
        f.receive(Js.op("conv").put("info", new dev.lumora.social.model.ConversationInfo(DM, 1, 0, 0,
                new dev.lumora.social.model.ChatMessage(5, DM, ALEX.uuid, "Old one", 1), false).json()));
        FakeGraphics g = SocialFixture.draw(view);
        assertTrue(g.texts.contains("New without encryption: 1"), g.texts.toString());
        assertNull(SocialFixture.last(sent, "msg.read"), "not seen yet");
        SocialFixture.click(view, "New without encryption: 1");
        assertTrue(SocialFixture.draw(view).texts.contains("Not encrypted, read only"));
        assertNull(view.field());
        assertNotNull(SocialFixture.last(sent, "msg.read"));
        assertFalse(view.closeRequested(), "Escape goes back to the chat first");
        SocialFixture.draw(view);
        assertNotNull(view.field());
    }
}
