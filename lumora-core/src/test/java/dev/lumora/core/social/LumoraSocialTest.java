package dev.lumora.core.social;

import com.google.gson.JsonElement;
import dev.lumora.core.FakeGraphics;
import dev.lumora.core.FakePlatform;
import dev.lumora.core.LanguageFiles;
import dev.lumora.core.LumoraCore;
import dev.lumora.social.Conv;
import dev.lumora.social.Js;
import dev.lumora.social.SocialClient;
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

import java.lang.reflect.Method;
import java.net.URI;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Notifications and the social screen with a client that gets the messages of a server without a connection. */
class LumoraSocialTest {
    private static final Profile ME = new Profile("99999999999999999999999999999999", "Me");
    private static final Profile ALEX = new Profile("11111111111111111111111111111111", "Alex");
    private static final Profile TOBY = new Profile("22222222222222222222222222222222", "Toby");
    private static final Presence MENU = new Presence(Presence.State.MENU, "", "26.3");

    @TempDir
    Path dir;
    private LumoraCore core;
    private SocialClient client;
    private LumoraSocial social;

    @BeforeEach
    void setUp() {
        FakePlatform platform = new FakePlatform(dir);
        platform.translations = LanguageFiles.translations("en_us");
        core = new LumoraCore(platform);
        client = new SocialClient(URI.create("ws://127.0.0.1:1/"), new SocialClient.Identity() {
            @Override
            public Profile profile() {
                return ME;
            }

            @Override
            public void join(String serverId) {
                throw new AssertionError("no login in this test");
            }
        }, "game", "26.3", MENU); // never started
        social = new LumoraSocial(core, platform, client, null, null, true);
    }

    @AfterEach
    void tearDown() {
        social.stop();
        core.stopping();
    }

    /** A message of the server. */
    private void receive(Js.Obj message) {
        try {
            Method handle = SocialClient.class.getDeclaredMethod("handle", String.class);
            handle.setAccessible(true);
            handle.invoke(client, message.toString());
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
        social.tick();
    }

    private static Js.Obj settings(String op, String presenceMode) {
        return Js.op(op).put("settings", Js.obj().put("requestPolicy", "everyone").put("presenceMode", presenceMode).json());
    }

    private static JsonElement requests(Profile... from) {
        return Js.array(List.of(from), p -> new FriendRequest(p, true, 1).json());
    }

    private int shown() {
        return core.notificationCenter().visibleCount() + core.notificationCenter().queuedCount();
    }

    @Test
    void busyKeepsCountingButShowsNothing() {
        String dm = Conv.dm(ME.uuid, ALEX.uuid);
        receive(settings("welcome", "busy").put("self", ME.json())
                .put("friends", Js.array(List.of(new Friend(ALEX, Presence.OFFLINE, 1)), Friend::json)));
        receive(Js.op("presence").put("uuid", ALEX.uuid).put("presence", MENU.json()));
        receive(Js.op("requests").put("requests", requests(TOBY)));
        receive(Js.op("party.invites").put("invites", Js.array(List.of(new PartyInvite("p1", ALEX, 2, 1)), PartyInvite::json)));
        ChatMessage hello = new ChatMessage(1, dm, ALEX.uuid, "Hello", 1, 0, false);
        receive(Js.op("msg").put("message", hello.json()));
        receive(Js.op("conv").put("info", new ConversationInfo(dm, 1, 0, 0, hello, false).json()));
        assertEquals(0, shown(), "nothing pops up");
        assertEquals(2, social.badge(), "one message and one request");

        receive(settings("settings", "online"));
        assertEquals(0, shown(), "what came in meanwhile does not pop up later");
        receive(Js.op("requests").put("requests", requests(TOBY, new Profile("33333333333333333333333333333333", "Sarah"))));
        assertEquals(1, shown(), "only the new request");
        receive(Js.op("msg").put("message", new ChatMessage(2, dm, ALEX.uuid, "Hello", 2, 0, false).json()));
        assertEquals(2, shown());
        receive(Js.op("presence").put("uuid", ALEX.uuid).put("presence", Presence.OFFLINE.json()));
        receive(Js.op("presence").put("uuid", ALEX.uuid).put("presence", MENU.json()));
        assertEquals(3, shown());
    }

    @Test
    void whatIsScrolledOutOfTheListCannotBeClicked() {
        List<Group> groups = new ArrayList<>(); // no friends: their faces would be loaded from the internet
        for (int i = 0; i < 40; i++) {
            groups.add(new Group("g" + i, "Group " + i, "", "flag", 0x8B5CF6, ME.uuid, List.of(), List.of(new Member(ME, "owner", 1)), i));
        }
        receive(settings("welcome", "online").put("self", ME.json()).put("groups", Js.array(groups, Group::json)));
        SocialView view = new SocialView(social, new SocialView.Host() {
            @Override public void close() { }
            @Override public String clipboard() { return ""; }
        });
        // the "+" of the friends header: x 111 to 124, y 36 to 47 in a window of 400x300
        assertFalse(draw(view).contains("Minecraft name, Enter"));
        view.mouseClicked(117, 41, 0);
        assertTrue(draw(view).contains("Minecraft name, Enter"), "the button opens the field");
        view.mouseClicked(117, 41, 0);
        assertFalse(draw(view).contains("Minecraft name, Enter"));

        view.mouseScrolled(60, 150, -1); // 22 px: the button is behind the title bar now
        draw(view);
        view.mouseClicked(117, 19, 0);
        assertFalse(draw(view).contains("Minecraft name, Enter"), "a click on the title bar");
        view.mouseScrolled(60, 150, 1);
        draw(view);
        view.mouseClicked(117, 41, 0);
        assertTrue(draw(view).contains("Minecraft name, Enter"), "scrolled back");
    }

    private static List<String> draw(SocialView view) {
        FakeGraphics g = new FakeGraphics();
        view.render(g, 400, 300, 0, 0);
        return g.texts;
    }
}
