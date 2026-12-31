package dev.lumora.social;

import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import dev.lumora.social.model.Friend;
import dev.lumora.social.model.FriendMeta;
import dev.lumora.social.model.FriendMetas;
import dev.lumora.social.model.Presence;
import dev.lumora.social.model.Privacy;
import dev.lumora.social.model.Profile;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.net.URI;
import java.net.http.WebSocket;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What the client keeps of the messages of old and new servers; without a connection. */
class SocialClientStateTest {
    private static final Profile ME = new Profile("99999999999949999999999999999999", "Me");
    private static final Profile ALEX = new Profile("11111111111141118111111111111111", "Alex");
    private static final Presence MENU = new Presence(Presence.State.MENU, "", "26.3");

    private final SocialClient client = new SocialClient(URI.create("ws://127.0.0.1:1/"), new SocialClient.Identity() {
        @Override
        public Profile profile() {
            return ME;
        }

        @Override
        public void join(String serverId) {
            throw new AssertionError("no login in this test");
        }
    }, "game", "26.3", MENU); // never started

    private void receive(JsonObject o) throws Exception {
        var handle = SocialClient.class.getDeclaredMethod("handle", String.class);
        handle.setAccessible(true);
        handle.invoke(client, o.toString());
    }

    private static Js.Obj welcome() {
        return Js.op("welcome").put("self", ME.json()).put("friends", Js.array(List.of(new Friend(ALEX, MENU, 1)), Friend::json));
    }

    /** Friends would see "AFK" until the next change if the login told the state from before. */
    @Test
    void comingBackWhileLoggingInIsNotLost() throws Exception {
        List<String> sent = new ArrayList<>();
        WebSocket ws = (WebSocket) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{WebSocket.class}, (proxy, m, args) -> {
            if (m.getName().equals("sendText")) {
                sent.add(args[0].toString());
                return CompletableFuture.completedFuture(proxy);
            }
            return null;
        });
        var chain = SocialClient.class.getDeclaredField("sendChain");
        chain.setAccessible(true);
        chain.set(client, CompletableFuture.completedFuture(ws));
        client.setAfk(true);
        Presence world = new Presence(Presence.State.SINGLEPLAYER, "", "26.3");
        client.addListener(e -> {
            if (e.kind == SocialEvent.Kind.STATUS) { // online, but nothing told yet
                client.setAfk(false);
                client.setPresence(world);
            }
        });
        receive(welcome().put("caps", Js.array(List.of("status"), Js::prim)).json());
        List<String> afk = sent.stream().filter(s -> s.contains("presence.afk")).toList();
        assertFalse(afk.isEmpty());
        assertTrue(afk.get(afk.size() - 1).contains("false"), afk.toString());
        List<String> presences = sent.stream().filter(s -> s.contains("\"presence\":")).toList();
        assertTrue(presences.get(presences.size() - 1).contains(world.json().toString()), presences.toString());
        assertEquals(1, client.logins());
    }

    /** The game has no identity to sign with: what the server offers for that is left alone. */
    @Test
    void theLoginSaysNothingAboutKeys() throws Exception {
        List<String> sent = new ArrayList<>();
        WebSocket ws = (WebSocket) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{WebSocket.class}, (proxy, m, args) -> {
            if (m.getName().equals("sendText")) {
                sent.add(args[0].toString());
                return CompletableFuture.completedFuture(proxy);
            }
            return null;
        });
        var chain = SocialClient.class.getDeclaredField("sendChain");
        chain.setAccessible(true);
        chain.set(client, CompletableFuture.completedFuture(ws));
        receive(Js.op("challenge").put("serverId", "0" + "a".repeat(39)).put("dev", true).put("e2ee", "A".repeat(43) + "=").json());
        assertEquals(List.of("{\"op\":\"login\"}"), sent);
    }

    private static final String GROUP = "a5".repeat(16);

    private static Js.Obj circle() {
        return Js.obj().put("encrypted", true).put("id", GROUP).put("owner", ALEX.uuid).put("members", Js.array(List.of(ME, ALEX),
                p -> Js.obj().put("profile", p.json()).put("joined", 1).json()));
    }

    /** A group from before encryption and an encrypted one are never taken for each other. */
    @Test
    void encryptedGroupsAreKeptApart() throws Exception {
        receive(welcome().put("encryptedGroups", Js.array(List.of(circle().json()), x -> x)).json());
        assertEquals(List.of(), client.groups());
        assertEquals(ALEX, client.circle(GROUP).member(ALEX.uuid));
        receive(Js.op("group").put("group", Js.obj().put("id", "abc").put("name", "Old").put("owner", ME.uuid).json()).json());
        assertEquals(1, client.circles().size());

        receive(Js.op("typing").put("uuid", ALEX.uuid).put("chat", GROUP).json());
        assertEquals(List.of(ALEX.uuid), client.typingIn(GROUP));
        assertFalse(client.isTyping(ALEX.uuid), "not to this player alone");
        receive(Js.op("typing").put("uuid", "3".repeat(32)).put("chat", GROUP).json());
        assertEquals(1, client.typingIn(GROUP).size(), "somebody who is no member");

        receive(Js.op("group.removed").put("id", GROUP).put("why", "kicked").json());
        assertNull(client.circle(GROUP));
        assertEquals(List.of(), client.typingIn(GROUP));
    }

    @Test
    void invitationsToGroupsComeAndGo() throws Exception {
        receive(welcome().json());
        JsonObject invite = Js.obj().put("id", GROUP).put("from", ALEX.json()).put("until", 5_000).put("members", 3).json();
        receive(Js.op("group.invite").put("invite", invite).json());
        receive(Js.op("group.invite").put("invite", invite).json());
        assertEquals(1, client.groupInvites().size());
        assertEquals(3, client.groupInvites().get(0).members());
        receive(Js.op("group.invite.gone").put("id", GROUP).json());
        assertEquals(List.of(), client.groupInvites());
    }

    @Test
    void anOldServerKnowsNothingOfPhaseTwo() throws Exception {
        receive(welcome().json());
        assertFalse(client.can("privacy") || client.can("friend.meta") || client.can("status") || client.can("report"));
        assertNull(client.privacy());
        assertSame(FriendMeta.NONE, client.metas().of(ALEX.uuid));
        assertEquals("online", client.friend(ALEX.uuid).presence.mode);
        assertEquals(0, client.friend(ALEX.uuid).lastSeen);
    }

    @Test
    void pushesChangeOnlyWhatTheyName() throws Exception {
        receive(welcome().put("caps", Js.array(List.of("privacy", "friend.meta", "status", "report"), Js::prim)).json());
        assertTrue(client.can("privacy") && client.can("friend.meta") && client.can("status") && client.can("report"));
        long before = client.revision();
        List<Friend> friends = client.friends();
        assertSame(friends, client.friends(), "the same list until something changes");
        receive(FriendMetas.push(true, Map.of(ALEX.uuid, new FriendMeta(true, false, 1024, 0, List.of())), List.of()));
        assertTrue(client.revision() > before);
        assertTrue(client.metas().of(ALEX.uuid).favorite);
        JsonObject gone = new JsonObject();
        gone.add(ALEX.uuid, JsonNull.INSTANCE);
        receive(Js.op("friend.meta").put("friends", gone).json());
        assertFalse(client.metas().of(ALEX.uuid).favorite);

        receive(Privacy.STANDARD.json());
        assertNotNull(client.privacy());
        receive(Js.op("presence").put("uuid", ALEX.uuid).put("presence", Presence.OFFLINE.json()).put("lastSeen", 5_000L).json());
        assertEquals(5_000, client.friend(ALEX.uuid).lastSeen);
        assertFalse(client.friend(ALEX.uuid).presence.online());
        receive(Js.op("presence").put("uuid", ALEX.uuid).put("presence", MENU.json()).json());
        assertEquals(5_000, client.friend(ALEX.uuid).lastSeen, "not named: stays");

        receive(welcome().json());
        assertFalse(client.can("privacy"), "another server");
        assertNull(client.privacy());
    }
}
