package dev.lumora.core.social;

import com.google.gson.JsonObject;
import dev.lumora.core.FakeGraphics;
import dev.lumora.social.Js;
import dev.lumora.social.model.Activity;
import dev.lumora.social.model.Discover;
import dev.lumora.social.model.Friend;
import dev.lumora.social.model.Privacy;
import dev.lumora.social.model.Profile;
import dev.lumora.social.model.Suggestion;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import static dev.lumora.core.social.SocialFixture.ALEX;
import static dev.lumora.core.social.SocialFixture.ME;
import static dev.lumora.core.social.SocialFixture.MENU;
import static dev.lumora.core.social.SocialFixture.TOBY;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Finding players and activities in the game, with the answers of a server. */
class DiscoverViewTest {
    @TempDir
    Path dir;
    private SocialFixture f;
    private List<String> sent;
    private SocialView view;

    @BeforeEach
    void setUp() {
        f = new SocialFixture(dir);
        sent = f.connect();
        f.receive(SocialFixture.settings("welcome", "online").put("self", ME.json())
                .put("caps", Js.array(List.of("account", "privacy", "friend.meta", "status", "report", "profile", "notify", "discover"), Js::prim))
                .put("friends", Js.array(List.of(new Friend(TOBY, MENU, 1)), Friend::json)));
        f.receive(Js.op("privacy").putAll(Privacy.STANDARD.json()));
        view = f.view();
        view.show(SocialView.Section.DISCOVER);
    }

    @AfterEach
    void tearDown() {
        f.close();
    }

    private void told(Discover d) {
        f.receive(Js.op("discover").putAll(d.json()));
    }

    /** Answers the last question with this op. */
    private void answer(String op, Js.Obj with) {
        JsonObject asked = SocialFixture.last(sent, op);
        assertTrue(asked != null, "asked for " + op + ": " + sent);
        f.receive(with.put("rid", Js.num(asked, "rid", 0)));
        f.core.taskService().tick();
    }

    private long count(String op) {
        return sent.stream().filter(s -> op.equals(Js.str(Js.object(s), "op", ""))).count();
    }

    @Test
    void anOlderServerIsNotAsked() {
        List<String> texts = SocialFixture.draw(view).texts;
        assertTrue(texts.stream().anyMatch(t -> t.startsWith("This server does not know")), texts.toString());
        assertEquals(0, count("discover.list"));
    }

    @Test
    void suggestionsAreAskedForOnceAndCanBeHidden() {
        told(new Discover(Set.of(), false, false, List.of(), List.of(), 0));
        SocialFixture.draw(view);
        answer("discover.list", Js.op("ok").put("players", Js.array(List.of(new Suggestion(ALEX, 0, "plain", 2, List.of("pvp"), List.of())),
                Suggestion::json)));
        for (int i = 0; i < 20; i++) {
            SocialFixture.draw(view);
        }
        assertEquals(1, count("discover.list"));
        FakeGraphics g = SocialFixture.draw(view);
        assertTrue(g.texts.contains("Alex"), g.texts.toString());
        assertTrue(g.texts.contains("2 mutual friends · PvP"), g.texts.toString());
        SocialFixture.click(view, "✖");
        assertEquals(ALEX.uuid, Js.str(SocialFixture.last(sent, "discover.hide"), "uuid", ""));
        answer("discover.hide", Js.op("ok"));
        assertFalse(SocialFixture.draw(view).texts.contains("Alex"));
    }

    @Test
    void activitiesSayWhatHappened() {
        told(new Discover(Set.of(Activity.Kind.SERVER), false, false, List.of(ALEX), List.of(), 0));
        SocialFixture.draw(view);
        answer("discover.list", Js.op("ok").put("players", Js.array(List.of(), Suggestion::json))); // one question after the other
        SocialFixture.click(view, "Activities");
        SocialFixture.draw(view);
        long now = System.currentTimeMillis();
        answer("feed.list", Js.op("ok").put("more", false).put("list", Js.array(List.of(
                new Activity(now, Activity.Kind.SERVER, ALEX, "mc.example.net"),
                new Activity(now - 1, Activity.Kind.MILESTONE, ME, "100")), Activity::json)));
        List<String> texts = SocialFixture.draw(view).texts;
        assertTrue(texts.contains("Alex played on mc.example.net"), texts.toString());
        assertTrue(texts.contains("Me has played for 100 hours"), texts.toString());
        assertEquals(1, texts.stream().filter("✖"::equals).count(), "only the own ones can be deleted");
        SocialFixture.click(view, "✖");
        assertEquals(now - 1, Js.num(SocialFixture.last(sent, "feed.delete"), "at", 0));
    }

    @Test
    void sharingIsSwitchedKindByKind() {
        told(new Discover(Set.of(Activity.Kind.RANK), false, false, List.of(), List.of(), 0));
        SocialFixture.click(view, "Sharing");
        FakeGraphics g = SocialFixture.draw(view);
        assertTrue(g.texts.contains("Suggest me"), g.texts.toString());
        assertEquals(1, g.texts.stream().filter("On"::equals).count());
        SocialFixture.click(view, "On");
        assertEquals(0, SocialFixture.last(sent, "discover.set").getAsJsonArray("feed").size());
        SocialFixture.click(view, "Off"); // the first one that is off: the cosmetics
        assertEquals(List.of("rank", "cosmetic"), Js.strings(SocialFixture.last(sent, "discover.set"), "feed"));
    }

    @Test
    void whoFollowsWhomCanBeEnded() {
        Profile sarah = new Profile("33333333333343338333333333333333", "Sarah");
        told(new Discover(Set.of(), false, false, List.of(ALEX), List.of(sarah), 0));
        SocialFixture.click(view, "Following");
        SocialFixture.click(view, "Unfollow");
        assertEquals(ALEX.uuid, Js.str(SocialFixture.last(sent, "follow.remove"), "uuid", ""));
        SocialFixture.click(view, "Remove");
        assertEquals(sarah.uuid, Js.str(SocialFixture.last(sent, "follow.drop"), "uuid", ""));
    }

    @Test
    void theOwnTimesStandBesideTheOnesOfAFriend() {
        told(new Discover(Set.of(), true, true, List.of(), List.of(), 0));
        view.profile(TOBY.uuid, TOBY.name);
        SocialFixture.draw(view);
        answer("player.card", Js.op("ok").put("card", Js.obj().put("uuid", TOBY.uuid).put("name", TOBY.name).put("lumora", true).put("friend", true)
                .put("profile", Js.obj().put("total", 120).put("friendship", Js.obj().put("level", 3).put("percent", 50)
                        .put("badges", Js.array(List.of("hours_10"), Js::prim)).json())
                        .put("shared", Js.array(List.of("mc.example.net"), s -> Js.obj().put("address", s).put("minutes", 90).put("first", 1).json()))
                        .json()).json()));
        // the column is longer than the screen
        List<String> texts = scrolledTo("Compare with me");
        assertTrue(texts.contains("Compare with me"), texts.toString());
        SocialFixture.click(view, "Compare with me");
        answer("player.card", Js.op("ok").put("card", Js.obj().put("uuid", ME.uuid).put("name", ME.name).put("lumora", true)
                .put("profile", Js.obj().put("total", 300).json()).json()));
        texts = SocialFixture.draw(view).texts;
        assertTrue(texts.contains("5 h 0 min"), texts.toString());
        texts = scrolledTo("Level 3");
        assertTrue(texts.contains("Level 3"), texts.toString());
        assertTrue(texts.contains("Played together for 10 hours"), texts.toString());
        assertTrue(texts.contains("mc.example.net"), texts.toString());
    }

    private List<String> scrolledTo(String text) {
        for (int i = 0; i < 60; i++) {
            FakeGraphics g = SocialFixture.draw(view);
            int at = g.texts.indexOf(text);
            if (at >= 0 && g.textAt.get(at)[1] < 240) {
                return g.texts;
            }
            view.mouseScrolled(300, 150, -1);
        }
        return SocialFixture.draw(view).texts;
    }
}
