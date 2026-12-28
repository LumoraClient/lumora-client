package dev.lumora.social.server;

import com.google.gson.JsonObject;
import dev.lumora.social.Conv;
import dev.lumora.social.Js;
import dev.lumora.social.model.Friend;
import dev.lumora.social.model.Presence;
import dev.lumora.social.model.Privacy;
import dev.lumora.social.model.Profile;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What the privacy settings do to what others are told and may do, over the protocol: every key with every level and
 * exception, for a friend, a friend of a friend and a stranger. {@link PrivacyMatrixTest} has the rules alone.
 */
@Timeout(240)
class PrivacyEffectTest {
    private static final Profile TARGET = new Profile("70000000000000000000000000000007", "Target");
    private static final Profile BRIDGE = new Profile("80000000000000000000000000000008", "Bridge");
    private static final String SERVER = "mc.example.net";

    private enum Viewer {
        FRIEND, FRIEND_OF_FRIEND, STRANGER;

        final Profile profile = new Profile(String.format("%032x", 0xc0 + ordinal()), "Viewer" + ordinal());

        /** What the agreement says, independent of the server. */
        boolean within(Privacy.Level level) {
            return switch (level) {
                case EVERYONE -> true;
                case FRIENDS_OF_FRIENDS -> this != STRANGER;
                case FRIENDS -> this == FRIEND;
                case NOBODY -> false;
            };
        }
    }

    @TempDir
    Path data;
    private Main.Running server;
    private final List<TestPlayer> open = new ArrayList<>();
    private final Map<Viewer, TestPlayer> viewers = new LinkedHashMap<>();
    private TestPlayer target;
    /** What {@link #each} has set. */
    private Privacy.Level level;
    private Boolean exception;

    @BeforeAll
    static void quiet() {
        Log.quiet = true;
    }

    private TestPlayer login(Profile p) throws IOException {
        TestPlayer t = TestPlayer.login(server.port(), p);
        open.add(t);
        return t;
    }

    /** The player shares everything with everybody; a test narrows one key at a time. */
    @BeforeEach
    void start() throws IOException {
        server = Main.start(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), new FileStore(data), null, true, true);
        TestLimits.raise(server.hub());
        target = login(TARGET);
        TestPlayer bridge = login(BRIDGE);
        for (Viewer v : Viewer.values()) {
            viewers.put(v, login(v.profile));
            viewers.get(v).ok("{'op':'privacy.set','key':'friend_list','level':'everyone'}");
        }
        TestPlayer.befriend(target, bridge);
        TestPlayer.befriend(target, viewers.get(Viewer.FRIEND));
        TestPlayer.befriend(bridge, viewers.get(Viewer.FRIEND));
        TestPlayer.befriend(bridge, viewers.get(Viewer.FRIEND_OF_FRIEND));
        for (Privacy.Key k : Privacy.Key.values()) {
            level(k, k.levels.get(0));
        }
        play();
        target.ok("{'op':'status.text.set','text':'Baue gerade','emoji':'house','until':0}");
    }

    @AfterEach
    void stop() {
        open.forEach(TestPlayer::close);
        server.close();
    }

    private void play() throws IOException {
        target.ok("{'op':'presence','presence':{'state':'MULTIPLAYER','detail':'" + SERVER + "','version':'26.1.2'}}");
    }

    private void level(Privacy.Key k, Privacy.Level l) throws IOException {
        target.ok("{'op':'privacy.set','key':'" + k.id + "','level':'" + l.id + "'}");
    }

    private void exception(Viewer v, Privacy.Key k, Boolean allow) throws IOException {
        target.ok("{'op':'privacy.exception','uuid':'" + v.profile.uuid + "','key':'" + k.id + "','allow':" + allow + "}");
    }

    @FunctionalInterface
    private interface Check {
        void run(Viewer v, TestPlayer by, boolean allowed, String what) throws Exception;
    }

    /** Every level and exception of a key; afterwards everything is shared again. */
    private void each(Privacy.Key k, List<Viewer> who, Check check) throws Exception {
        for (Privacy.Level l : k.levels) {
            level(k, l);
            level = l;
            for (Boolean allow : Arrays.asList(null, true, false)) {
                exception = allow;
                for (Viewer v : who) {
                    exception(v, k, allow);
                }
                for (Viewer v : who) {
                    check.run(v, viewers.get(v), allow != null ? allow : v.within(l), k + " for " + l + ", exception " + allow + ", " + v);
                }
            }
            for (Viewer v : who) {
                exception(v, k, null);
            }
        }
        level(k, k.levels.get(0));
    }

    private static final List<Viewer> ALL = List.of(Viewer.values());

    private static Presence presence(JsonObject card) {
        JsonObject p = Js.obj(card, "presence");
        return p == null ? Presence.OFFLINE : Presence.read(p);
    }

    /** What a friend knows from the list and every push since. */
    private static Friend known(TestPlayer by) {
        Friend f = null;
        for (JsonObject o : by.told) {
            String op = Js.str(o, "op", "");
            if (op.equals("friends") || op.equals("welcome")) {
                JsonObject e = TestPlayer.friend(o, TARGET);
                f = e == null ? null : Friend.read(e);
            } else if (op.equals("presence") && f != null && TARGET.uuid.equals(Js.str(o, "uuid", ""))) {
                f = f.withPush(o);
            }
        }
        return f;
    }

    /** The card, which has to say the same as the pushes. */
    private static JsonObject card(Viewer v, TestPlayer by, String what) throws IOException {
        JsonObject card = by.card(TARGET);
        if (v == Viewer.FRIEND) {
            Friend f = known(by);
            assertEquals(f.presence.json(), presence(card).json(), what + ": pushed and asked");
            assertEquals(f.statusText == null ? null : f.statusText.json(), Js.obj(card, "statusText"), what + ": pushed and asked");
        }
        return card;
    }

    // ------------------------------------------------------------------ what is seen

    @Test
    void onlineState() throws Exception {
        each(Privacy.Key.ONLINE, ALL, (v, by, allowed, what) -> {
            JsonObject card = card(v, by, what);
            assertEquals(allowed, presence(card).online(), what + ": " + card);
            // the badge in the game is for everybody as long as the state is not hidden from everybody or from this player
            assertEquals(exception != null ? exception : level != Privacy.Level.NOBODY,
                    by.ok("{'op':'lumora.who','uuids':['" + TARGET.uuid + "']}").toString().contains(TARGET.uuid), what);
            assertEquals(allowed || v == Viewer.FRIEND, card.has("presence"), what + ": only friends are told offline");
        });
    }

    @Test
    void activityAndServer() throws Exception {
        each(Privacy.Key.ACTIVITY, ALL, (v, by, allowed, what) -> {
            Presence p = presence(card(v, by, what));
            assertTrue(p.online(), what);
            assertEquals(allowed, p.activity, what);
            assertEquals(allowed ? "MULTIPLAYER " + SERVER : "MENU ", p.state + " " + p.detail, what);
        });
        each(Privacy.Key.SERVER, ALL, (v, by, allowed, what) -> {
            Presence p = presence(card(v, by, what));
            assertTrue(p.activity, what);
            assertEquals("MULTIPLAYER " + (allowed ? SERVER : ""), p.state + " " + p.detail, what);
        });
    }

    /** Whoever may not see the activity does not learn that nobody is at the computer either: a game has to run for that. */
    @Test
    void afkIsPartOfTheActivity() throws Exception {
        target.ok("{'op':'presence.afk','afk':true}");
        each(Privacy.Key.ACTIVITY, ALL, (v, by, allowed, what) -> {
            Presence p = presence(card(v, by, what));
            assertEquals(allowed, p.afk != 0, what);
            assertEquals(allowed ? "away" : "online", p.mode, what);
        });
    }

    @Test
    void statusText() throws Exception {
        each(Privacy.Key.STATUS_TEXT, ALL, (v, by, allowed, what) -> {
            JsonObject text = Js.obj(card(v, by, what), "statusText");
            assertEquals(allowed ? "Baue gerade" : null, Js.str(text, "text", null), what);
        });
    }

    /** How far the player reads a direct conversation shows that the player is there. */
    @Test
    void readMarks() throws Exception {
        String conv = Conv.dm(TARGET.uuid, Viewer.FRIEND.profile.uuid);
        int[] n = new int[1];
        each(Privacy.Key.ONLINE, List.of(Viewer.FRIEND), (v, by, allowed, what) -> {
            String text = "Message " + ++n[0];
            by.ok("{'op':'msg.send','conv':'" + conv + "','text':'" + text + "','nonce':'r" + n[0] + "'}");
            JsonObject sent = by.await("msg", o -> text.equals(Js.str(Js.obj(o, "message"), "text", "")));
            long message = Js.num(Js.obj(sent, "message"), "id", 0);
            by.wire.sync();
            int told = by.all("conv").size();
            target.ok("{'op':'msg.read','conv':'" + conv + "','id':" + message + "}");
            by.wire.sync();
            assertEquals(allowed ? 1 : 0, by.all("conv").size() - told, what);
            by.ok("{'op':'conv.mute','conv':'" + conv + "','muted':false}"); // answers with what the friend may know
            by.wire.sync();
            List<JsonObject> all = by.all("conv");
            assertEquals(allowed, Js.num(Js.obj(all.get(all.size() - 1), "info"), "othersRead", 0) == message, what);
        });
    }

    @Test
    void whenThePlayerWasLastSeen() throws Exception {
        for (Privacy.Key k : List.of(Privacy.Key.LAST_SEEN, Privacy.Key.ONLINE)) { // both have to allow it
            each(k, ALL, (v, by, allowed, what) -> {
                if (v == Viewer.FRIEND) {
                    int online = server.onlineUsers();
                    target.close();
                    SocialServerTest.await(() -> server.onlineUsers() == online - 1, "the end of the connection");
                }
                boolean told = Js.num(card(v, by, what), "lastSeen", 0) > 0;
                if (k == Privacy.Key.LAST_SEEN) {
                    assertEquals(allowed, told, what);
                    if (v == Viewer.FRIEND) {
                        try (TestPlayer again = TestPlayer.login(server.port(), v.profile)) {
                            assertEquals(allowed, Friend.read(TestPlayer.friend(again.welcome, TARGET)).lastSeen > 0, what);
                        }
                        SocialServerTest.await(() -> known(by).lastSeen > 0 == allowed, what + ": as pushed");
                    }
                } else if (!allowed) {
                    assertFalse(told, what);
                }
                if (v == Viewer.STRANGER) {
                    target = login(TARGET);
                    play();
                }
            });
        }
    }

    @Test
    void theProfile() throws Exception {
        String nobody = "9".repeat(32);
        each(Privacy.Key.PROFILE, List.of(Viewer.FRIEND_OF_FRIEND, Viewer.STRANGER), (v, by, allowed, what) -> {
            JsonObject card = by.card(TARGET);
            assertEquals(allowed, TARGET.name.equals(Js.str(card, "name", "")), what);
            if (!allowed) {
                JsonObject unknown = Js.obj(by.ok("{'op':'player.card','uuid':'" + nobody + "'}"), "card");
                assertEquals(unknown.toString(), card.toString().replace(TARGET.uuid, nobody), what + ": like somebody who was never here");
            }
        });
        level(Privacy.Key.PROFILE, Privacy.Level.NOBODY);
        JsonObject card = viewers.get(Viewer.FRIEND).card(TARGET);
        assertTrue(Js.bool(card, "friend", false) && Js.num(card, "friendSince", 0) > 0, "the friendship is the friend's own as well");
    }

    @Test
    void commonFriends() throws Exception {
        List<Viewer> who = List.of(Viewer.FRIEND, Viewer.FRIEND_OF_FRIEND);
        each(Privacy.Key.FRIEND_LIST, who, (v, by, allowed, what) -> {
            List<String> mutual = Js.list(by.card(TARGET), "mutual", p -> Js.str(p, "uuid", ""));
            assertEquals(allowed ? List.of(BRIDGE.uuid) : List.of(), mutual, what);
        });
        // it takes both
        TestPlayer friend = viewers.get(Viewer.FRIEND);
        friend.ok("{'op':'privacy.set','key':'friend_list','level':'nobody'}");
        assertFalse(friend.card(TARGET).toString().contains(BRIDGE.uuid));
    }

    // ------------------------------------------------------------------ what is allowed

    @Test
    void friendRequests() throws Exception {
        each(Privacy.Key.REQUESTS, List.of(Viewer.FRIEND_OF_FRIEND, Viewer.STRANGER), (v, by, allowed, what) -> {
            String code = by.code("{'op':'friend.request','name':'" + TARGET.name + "'}");
            if (allowed) {
                assertEquals("ok", code, what);
                by.ok("{'op':'friend.decline','uuid':'" + TARGET.uuid + "'}"); // taken back
            } else {
                assertTrue(List.of("friend.not_accepting", "friend.only_friends_of_friends").contains(code), what + ": " + code);
            }
        });
    }

    @Test
    void beingFoundByName() throws Exception {
        each(Privacy.Key.SEARCH, List.of(Viewer.FRIEND_OF_FRIEND, Viewer.STRANGER), (v, by, allowed, what) -> {
            JsonObject r = by.call(TestPlayer.json("{'op':'friend.request','name':'tArGeT'}"));
            if (allowed) {
                assertEquals("ok", Js.str(r, "op", ""), what + ": " + r);
                by.ok("{'op':'friend.decline','uuid':'" + TARGET.uuid + "'}");
            } else {
                JsonObject unknown = by.call(TestPlayer.json("{'op':'friend.request','name':'nObOdY'}"));
                r.remove("rid");
                unknown.remove("rid");
                assertEquals(unknown.toString(), r.toString().replace("tArGeT", "nObOdY"), what + ": like a name nobody has");
            }
        });
    }

    /** Only friends write and add to groups at all; an exception cannot change that. */
    @Test
    void messagesAndGroups() throws Exception {
        Map<Viewer, String> groups = new LinkedHashMap<>();
        for (Viewer v : ALL) {
            groups.put(v, Js.str(viewers.get(v).ok("{'op':'group.create','name':'" + v.profile.name + "'}"), "id", ""));
        }
        int[] n = new int[1];
        each(Privacy.Key.MESSAGES, ALL, (v, by, allowed, what) -> {
            String code = by.code("{'op':'msg.send','conv':'" + Conv.dm(TARGET.uuid, v.profile.uuid) + "','text':'Hallo','nonce':'m"
                    + ++n[0] + "'}");
            assertEquals(allowed && v == Viewer.FRIEND, code.equals("ok"), what + ": " + code);
        });
        each(Privacy.Key.GROUPS, ALL, (v, by, allowed, what) -> {
            String code = by.code("{'op':'group.add','id':'" + groups.get(v) + "','uuid':'" + TARGET.uuid + "'}");
            assertEquals(allowed && v == Viewer.FRIEND, code.equals("ok"), what + ": " + code);
            if (code.equals("ok")) {
                by.ok("{'op':'group.kick','id':'" + groups.get(v) + "','uuid':'" + TARGET.uuid + "'}");
            }
        });
    }

    @Test
    void partyInvitations() throws Exception {
        each(Privacy.Key.PARTY, ALL, (v, by, allowed, what) -> {
            assertEquals(allowed ? "ok" : "party.unavailable", by.code("{'op':'party.invite','uuid':'" + TARGET.uuid + "'}"), what);
            if (allowed) {
                by.ok("{'op':'party.leave'}");
            }
        });
        level(Privacy.Key.PARTY, Privacy.Level.NOBODY);
        JsonObject refused = viewers.get(Viewer.FRIEND).call(TestPlayer.json("{'op':'party.invite','uuid':'" + TARGET.uuid + "'}"));
        level(Privacy.Key.PARTY, Privacy.Level.EVERYONE);
        target.close();
        SocialServerTest.await(() -> !presence(card(viewers.get(Viewer.FRIEND))).online(), "offline");
        JsonObject offline = viewers.get(Viewer.FRIEND).call(TestPlayer.json("{'op':'party.invite','uuid':'" + TARGET.uuid + "'}"));
        refused.remove("rid");
        offline.remove("rid");
        assertEquals(offline, refused, "does not tell why");
    }

    private static JsonObject card(TestPlayer by) {
        try {
            return by.card(TARGET);
        } catch (IOException e) {
            throw new AssertionError(e);
        }
    }

    // ------------------------------------------------------------------ blocked

    /** A block counts before every level and exception, in both directions. */
    @Test
    void aBlockCountsBeforeEverythingElse() throws Exception {
        TestPlayer friend = viewers.get(Viewer.FRIEND);
        for (Privacy.Key k : Privacy.Key.values()) {
            friend.ok("{'op':'privacy.set','key':'" + k.id + "','level':'" + k.levels.get(0).id + "'}");
        }
        friend.ok("{'op':'presence','presence':{'state':'MULTIPLAYER','detail':'" + SERVER + "','version':'26.1.2'}}");
        friend.ok("{'op':'status.text.set','text':'Auch hier','emoji':'','until':0}");
        target.ok("{'op':'block','uuid':'" + friend.profile.uuid + "'}");
        for (TestPlayer[] pair : new TestPlayer[][]{{friend, target}, {target, friend}}) {
            TestPlayer owner = pair[0];
            for (Privacy.Key k : Privacy.Key.values()) { // may be refused or change nothing, but never open anything
                owner.code("{'op':'privacy.exception','uuid':'" + pair[1].profile.uuid + "','key':'" + k.id + "','allow':true}");
            }
        }
        for (TestPlayer[] pair : new TestPlayer[][]{{friend, target}, {target, friend}}) {
            TestPlayer by = pair[0];
            Profile other = pair[1].profile;
            JsonObject card = by.card(other);
            assertFalse(presence(card).online(), card.toString());
            assertFalse(card.has("presence"), "a friend would see: offline");
            assertTrue(Js.obj(card, "statusText") == null && Js.num(card, "lastSeen", 0) == 0, card.toString());
            assertFalse(card.toString().contains(BRIDGE.uuid), card.toString());
            assertEquals("party.unavailable", by.code("{'op':'party.invite','uuid':'" + other.uuid + "'}"));
            assertFalse(by.ok("{'op':'lumora.who','uuids':['" + other.uuid + "']}").toString().contains(other.uuid));
            assertFalse("ok".equals(by.code("{'op':'msg.send','conv':'" + Conv.dm(friend.profile.uuid, TARGET.uuid)
                    + "','text':'x','nonce':'b'}")));
        }
        assertEquals("friend.not_accepting", friend.code("{'op':'friend.request','name':'" + TARGET.name + "'}"));
    }

    // ------------------------------------------------------------------ the settings themselves

    private static JsonObject levels(TestPlayer p) {
        List<JsonObject> all = p.all("privacy");
        return Js.obj(all.get(all.size() - 1), "levels");
    }

    @Test
    void onlySoManyExceptions() throws Exception {
        server.hub().changeSetting("0".repeat(32), "privacy.exceptions.max", 2);
        exception(Viewer.FRIEND, Privacy.Key.ONLINE, true);
        exception(Viewer.FRIEND, Privacy.Key.SERVER, false);
        String third = "{'op':'privacy.exception','uuid':'" + Viewer.STRANGER.profile.uuid + "','key':'online','allow':true}";
        assertEquals("privacy.too_many_exceptions", target.code(third));
        exception(Viewer.FRIEND, Privacy.Key.SERVER, true); // the same one, only different
        exception(Viewer.STRANGER, Privacy.Key.SERVER, null); // there is none, which is fine
        exception(Viewer.FRIEND, Privacy.Key.ONLINE, null);
        target.ok(third);
    }

    @Test
    void theOwnerSeesTheSettingsOnEveryConnectionAndAfterARestart() throws Exception {
        Profile fresh = new Profile("a".repeat(32), "Fresh");
        TestPlayer one = login(fresh);
        TestPlayer two = login(fresh);
        JsonObject standard = two.await("privacy", o -> true);
        assertEquals(Privacy.STANDARD.json(), standard);
        one.ok("{'op':'privacy.set','key':'online','level':'nobody'}");
        one.ok("{'op':'privacy.exception','uuid':'" + TARGET.uuid + "','key':'online','allow':true}");
        one.ok("{'op':'privacy.exception','uuid':'" + TARGET.uuid + "','key':'server','allow':false}");
        one.ok("{'op':'privacy.exception','uuid':'" + BRIDGE.uuid + "','key':'online','allow':true}");
        one.ok("{'op':'privacy.exception','uuid':'" + BRIDGE.uuid + "','key':'online','allow':null}");
        JsonObject set = two.await("privacy", o -> o.getAsJsonArray("exceptions").size() == 2);
        assertEquals("nobody", Js.str(Js.obj(set, "levels"), "online", ""));
        for (String bad : List.of("{'op':'privacy.set','key':'online','level':'some'}",
                "{'op':'privacy.set','key':'color','level':'nobody'}",
                "{'op':'privacy.set','key':'messages','level':'everyone'}", "{'op':'privacy.set','key':'search','level':'friends'}",
                "{'op':'privacy.exception','uuid':'" + fresh.uuid + "','key':'online','allow':true}",
                "{'op':'privacy.exception','uuid':'" + "9".repeat(32) + "','key':'online','allow':true}",
                "{'op':'privacy.exception','uuid':'" + TARGET.uuid + "','key':'color','allow':true}",
                "{'op':'privacy.exception','uuid':'" + TARGET.uuid + "','key':'online','allow':'yes'}")) {
            assertFalse("ok".equals(one.code(bad)), bad);
        }
        one.close();
        two.close();
        stop();
        server = Main.start(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), new FileStore(data), null, true, true);
        one = login(fresh);
        assertEquals(Privacy.read(set).json().get("levels"), one.await("privacy", o -> true).get("levels"));
        assertEquals(2, Privacy.read(one.await("privacy", o -> true)).exceptions.size());
        one.ok("{'op':'privacy.reset'}");
        assertEquals(standard, one.await("privacy", o -> o.getAsJsonArray("exceptions").isEmpty()));
        assertEquals("friends", Js.str(levels(one), "online", ""));
    }
}
