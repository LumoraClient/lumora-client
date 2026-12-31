package dev.lumora.core.social;

import com.google.gson.JsonElement;
import dev.lumora.core.FakeGraphics;
import dev.lumora.social.Conv;
import dev.lumora.social.Js;
import dev.lumora.social.model.ChatMessage;
import dev.lumora.social.model.ConversationInfo;
import dev.lumora.social.model.Friend;
import dev.lumora.social.model.FriendRequest;
import dev.lumora.social.model.Group;
import dev.lumora.social.model.Member;
import dev.lumora.social.model.PartyInvite;
import dev.lumora.social.model.Presence;
import dev.lumora.social.model.Profile;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static dev.lumora.core.social.SocialFixture.ALEX;
import static dev.lumora.core.social.SocialFixture.ME;
import static dev.lumora.core.social.SocialFixture.MENU;
import static dev.lumora.core.social.SocialFixture.TOBY;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Notifications and the social screen with a client that gets the messages of a server without a connection. */
class LumoraSocialTest {
    @TempDir
    Path dir;
    private SocialFixture f;

    @BeforeEach
    void setUp() {
        f = new SocialFixture(dir);
    }

    @AfterEach
    void tearDown() {
        f.close();
    }

    private static JsonElement requests(Profile... from) {
        return Js.array(List.of(from), p -> new FriendRequest(p, true, 1).json());
    }

    private int shown() {
        return f.core.notificationCenter().visibleCount() + f.core.notificationCenter().queuedCount();
    }

    private void presence(Presence p) {
        presence(ALEX, p);
    }

    private void presence(Profile who, Presence p) {
        f.receive(Js.op("presence").put("uuid", who.uuid).put("presence", p.json()));
    }

    @Test
    void busyKeepsCountingButShowsNothing() {
        String dm = Conv.dm(ME.uuid, ALEX.uuid);
        Profile mia = new Profile("44444444444444444444444444444444", "Mia");
        f.receive(SocialFixture.settings("welcome", "busy").put("self", ME.json())
                .put("friends", Js.array(List.of(new Friend(ALEX, Presence.OFFLINE, 1), new Friend(mia, Presence.OFFLINE, 1)), Friend::json)));
        presence(MENU);
        f.receive(Js.op("requests").put("requests", requests(TOBY)));
        f.receive(Js.op("party.invites").put("invites", Js.array(List.of(new PartyInvite("p1", ALEX, 2, 1)), PartyInvite::json)));
        ChatMessage hello = new ChatMessage(1, dm, ALEX.uuid, "Hello", 1, 0, false);
        f.receive(Js.op("msg").put("message", hello.json()));
        f.receive(Js.op("conv").put("info", new ConversationInfo(dm, 1, 0, 0, hello, false).json()));
        assertEquals(0, shown(), "nothing pops up");
        assertEquals(2, f.social.badge(), "one message and one request");

        f.receive(SocialFixture.settings("settings", "online"));
        assertEquals(0, shown(), "what came in meanwhile does not pop up later");
        f.receive(Js.op("requests").put("requests", requests(TOBY, new Profile("33333333333333333333333333333333", "Sarah"))));
        assertEquals(1, shown(), "only the new request");
        f.receive(Js.op("msg").put("message", new ChatMessage(2, dm, ALEX.uuid, "Hello", 2, 0, false).json()));
        assertEquals(2, shown());
        presence(mia, MENU);
        assertEquals(3, shown());
        presence(mia, Presence.OFFLINE);
        presence(mia, MENU);
        assertEquals(3, shown(), "the same is not said twice within a minute");
    }

    @Test
    void theButtonOpensAndClosesTheFieldForAName() {
        f.receive(SocialFixture.welcome(List.of()));
        SocialView view = f.view();
        assertFalse(SocialFixture.draw(view).texts.contains("Minecraft name, Enter"));
        SocialFixture.click(view, "+");
        assertTrue(SocialFixture.draw(view).texts.contains("Minecraft name, Enter"), "the button opens the field");
        SocialFixture.click(view, "+");
        assertFalse(SocialFixture.draw(view).texts.contains("Minecraft name, Enter"));
    }

    @Test
    void whatIsScrolledOutOfTheListCannotBeClicked() {
        List<Group> groups = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            groups.add(new Group("g" + i, "Group " + i, "", "flag", 0x8B5CF6, ME.uuid, List.of(), List.of(new Member(ME, "owner", 1)), i));
        }
        f.receive(SocialFixture.settings("welcome", "online").put("self", ME.json()).put("groups", Js.array(groups, Group::json)));
        SocialView view = f.view();
        view.show(SocialView.Section.MESSAGES);
        FakeGraphics g = SocialFixture.draw(view);
        String open = view.selected();
        String other = g.texts.stream().filter(t -> t.startsWith("Group ")
                && !Conv.group("g" + t.substring(6)).equals(open)).findFirst().orElseThrow();
        int[] at = SocialFixture.at(g, other);
        view.mouseScrolled(at[0], at[1] + 60, -2);
        SocialFixture.draw(view);
        for (int y = 0; y < 34; y += 2) {
            view.mouseClicked(at[0], y, 0);
            assertEquals(open, view.selected(), "a click above the list, at " + y);
            SocialFixture.draw(view);
        }
        view.mouseScrolled(at[0], at[1] + 60, 2);
        SocialFixture.draw(view);
        view.mouseClicked(at[0], at[1] + 2, 0);
        assertEquals(Conv.group("g" + other.substring(6)), view.selected(), "scrolled back");
    }

    @Test
    void manyFriendsAreDrawnOnlyWhereTheyAreVisible() {
        List<Friend> friends = new ArrayList<>();
        for (int i = 0; i < 500; i++) {
            friends.add(SocialFixture.friend(i, i % 2 == 0));
        }
        f.receive(SocialFixture.welcome(friends));
        long drawn = SocialFixture.draw(f.view()).texts.stream().filter(t -> t.startsWith("Friend")).count();
        assertTrue(drawn > 3 && drawn < 20, drawn + " rows");
        assertEquals(0, shown(), "the friends of the login do not pop up");
    }

    @Test
    void otherPartsOfTheGameOpenAPlayerOrTheReport() {
        f.receive(SocialFixture.welcome(List.of(new Friend(ALEX, MENU, 1))));
        SocialView view = f.view();
        view.profile(ALEX.uuid, ALEX.name);
        assertEquals(SocialView.Section.FRIENDS, view.section());
        assertTrue(SocialFixture.draw(view).texts.contains("Alex"));
        view.report(ALEX.uuid, ALEX.name);
        assertTrue(SocialFixture.draw(view).texts.contains("Report Alex"));
        assertFalse(view.closeRequested(), "Escape closes the report first");
        assertFalse(SocialFixture.draw(view).texts.contains("Report Alex"));
    }

    /** Only levels that work are offered, and only a server that knows them gets them. */
    @Test
    void privacyShowsWhatTheServerKnows() {
        f.receive(SocialFixture.settings("welcome", "online").put("self", ME.json()));
        SocialView old = f.view();
        old.show(SocialView.Section.SETTINGS);
        SocialFixture.click(old, "Privacy");
        List<String> texts = SocialFixture.draw(old).texts;
        assertTrue(texts.contains("Send me friend requests"), texts.toString());
        assertFalse(texts.contains("Send me messages"), texts.toString());

        f.receive(SocialFixture.welcome(List.of()));
        f.receive(Js.op("privacy").putAll(dev.lumora.social.model.Privacy.STANDARD.json()));
        SocialView view = f.view();
        view.show(SocialView.Section.SETTINGS);
        SocialFixture.click(view, "Privacy");
        assertTrue(SocialFixture.draw(view).texts.contains("Send me messages"));
    }
}
