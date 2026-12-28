package dev.lumora.social.server;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.lumora.social.Js;
import dev.lumora.social.Rules;
import dev.lumora.social.model.FriendMeta;
import dev.lumora.social.model.FriendMetas;
import dev.lumora.social.model.Presence;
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
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Sorting friends, requests that end, status texts and afk. */
@Timeout(120)
class FriendRulesTest {
    private static final Profile MAX = SocialServerTest.MAX;
    private static final Profile TOBY = SocialServerTest.TOBY;
    private static final Profile SARAH = SocialServerTest.SARAH;
    private static final long REQUEST = FriendService.requestMs;
    private static final long COOLDOWN = FriendService.cooldownMs;
    private static final int VIOLET = Rules.COLORS.get(0);

    @TempDir
    Path data;
    private Main.Running server;
    private final List<TestPlayer> open = new ArrayList<>();

    @BeforeAll
    static void quiet() {
        Log.quiet = true;
    }

    @BeforeEach
    void start() throws IOException {
        server = Main.start(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), new FileStore(data), null, true, true);
        TestLimits.raise(server.hub());
    }

    @AfterEach
    void standard() {
        FriendService.requestMs = REQUEST;
        FriendService.cooldownMs = COOLDOWN;
        stop();
    }

    private void stop() {
        open.forEach(TestPlayer::close);
        open.clear();
        if (server != null) {
            server.close();
            server = null;
        }
    }

    private TestPlayer login(Profile p) throws IOException {
        TestPlayer t = TestPlayer.login(server.port(), p);
        open.add(t);
        return t;
    }

    private static String request(Profile p) {
        return "{'op':'friend.request','name':'" + p.name + "'}";
    }

    private static String decline(Profile p) {
        return "{'op':'friend.decline','uuid':'" + p.uuid + "'}";
    }

    /** What a client knows after everything it was told so far. */
    private static FriendMetas metas(TestPlayer p) throws IOException {
        p.wire.sync();
        FriendMetas m = FriendMetas.EMPTY;
        for (JsonObject o : p.all("friend.meta")) {
            m = m.with(o);
        }
        return m;
    }

    // ------------------------------------------------------------------ sorting

    @Test
    void howFriendsAreSortedIsTheSameOnEveryOwnConnection() throws Exception {
        TestPlayer max = login(MAX);
        TestPlayer second = login(MAX);
        TestPlayer toby = login(TOBY);
        TestPlayer sarah = login(SARAH);
        TestPlayer.befriend(max, toby);
        TestPlayer.befriend(max, sarah);
        assertEquals("friend.not_friend", toby.code("{'op':'friend.meta','uuid':'" + SARAH.uuid + "','favorite':true}"));

        int one = max.ok("{'op':'friend.folder.save','position':2,'color':" + VIOLET + ",'icon':'star'}").get("id").getAsInt();
        int two = max.ok("{'op':'friend.folder.save','position':1,'color':0,'icon':'flag'}").get("id").getAsInt();
        assertNotEquals(one, two);
        max.ok("{'op':'friend.meta','uuid':'" + TOBY.uuid + "','favorite':true,'color':" + VIOLET + ",'folders':[" + one + "," + two
                + ",99]}");
        max.ok("{'op':'friend.meta','uuid':'" + TOBY.uuid + "','pinned':true}"); // the rest stays
        max.ok("{'op':'friend.order','uuids':['" + SARAH.uuid + "','" + TOBY.uuid + "']}");
        FriendMetas m = metas(second);
        FriendMeta t = m.of(TOBY.uuid);
        assertTrue(t.favorite && t.pinned && t.color == VIOLET);
        assertEquals(List.of(Math.min(one, two), Math.max(one, two)), t.folders.stream().sorted().toList(), "99 does not exist");
        assertTrue(m.of(SARAH.uuid).position < t.position);
        assertEquals(List.of(two, one), m.folders.stream().map(f -> f.id).toList());

        max.ok("{'op':'friend.folder.delete','id':" + one + "}");
        assertFalse("ok".equals(max.code("{'op':'friend.folder.delete','id':" + one + "}")));
        assertFalse("ok".equals(max.code("{'op':'friend.folder.save','id':" + one + ",'position':1,'color':0,'icon':'star'}")));
        assertEquals(List.of(two), metas(second).of(TOBY.uuid).folders);
        int three = max.ok("{'op':'friend.folder.save','position':3,'color':0,'icon':'star'}").get("id").getAsInt();
        assertTrue(three != one && three != two, "another computer may still know the name of a deleted folder");
        for (TestPlayer other : List.of(toby, sarah)) {
            other.wire.sync();
            assertEquals(1, other.all("friend.meta").size(), "only the own one after the login: " + other.told);
        }

        String before = metas(second).json().toString();
        stop();
        start();
        max = login(MAX);
        assertEquals(sorted(TestPlayer.json(before)), sorted(metas(max).json()));
        max.ok("{'op':'friend.remove','uuid':'" + TOBY.uuid + "'}");
        assertTrue(metas(max).of(TOBY.uuid).isEmpty());
        toby = login(TOBY);
        TestPlayer.befriend(max, toby);
        assertTrue(metas(login(MAX)).of(TOBY.uuid).isEmpty(), "a new friendship starts anew");
    }

    /** Names in a fixed order. */
    private static String sorted(JsonElement e) {
        java.util.TreeMap<String, String> all = new java.util.TreeMap<>();
        e.getAsJsonObject().entrySet().forEach(x -> all.put(x.getKey(), x.getValue().isJsonObject() ? sorted(x.getValue())
                : x.getValue().toString()));
        return all.toString();
    }

    // ------------------------------------------------------------------ requests

    @Test
    void whoWasDeclinedHasToWait() throws Exception {
        TestPlayer max = login(MAX);
        TestPlayer toby = login(TOBY);
        max.ok(request(TOBY));
        max.ok(decline(TOBY)); // taken back: nobody has to wait
        max.ok(request(TOBY));
        toby.ok(decline(MAX));
        JsonObject r = max.call(TestPlayer.json(request(TOBY)));
        assertEquals("friend.cooldown", Js.str(r, "code", ""));
        long wait = r.getAsJsonArray("args").get(0).getAsLong();
        assertTrue(wait > COOLDOWN - 120_000 && wait <= COOLDOWN, "until in 24 hours: " + r);
        stop();
        start();
        max = login(MAX);
        toby = login(TOBY);
        assertEquals("friend.cooldown", max.code(request(TOBY)), "also after a restart");
        toby.ok(request(MAX)); // whoever declined may change their mind
        max.ok("{'op':'friend.accept','uuid':'" + TOBY.uuid + "'}");
        max.ok("{'op':'friend.remove','uuid':'" + TOBY.uuid + "'}");
        max.ok(request(TOBY));
        FriendService.cooldownMs = 300;
        toby.ok(decline(MAX));
        TestPlayer again = max;
        SocialServerTest.await(() -> {
            try {
                return again.code(request(TOBY)).equals("ok");
            } catch (IOException e) {
                throw new AssertionError(e);
            }
        }, "the end of the wait");
    }

    @Test
    void aRequestEndsWithoutAWord() throws Exception {
        TestPlayer max = login(MAX);
        TestPlayer toby = login(TOBY);
        long now = System.currentTimeMillis();
        max.ok(request(TOBY));
        JsonObject asked = toby.await("requests", o -> !o.getAsJsonArray("requests").isEmpty());
        long expires = Js.num(Js.list(asked, "requests", x -> x).get(0), "expires", 0);
        assertTrue(expires >= now + REQUEST && expires <= System.currentTimeMillis() + REQUEST, "in 7 days: " + asked);
        max.ok(decline(TOBY));

        FriendService.requestMs = 700;
        toby.wire.sync();
        List<Integer> before = List.of(max.all("requests").size(), toby.all("requests").size());
        max.ok(request(TOBY));
        for (TestPlayer p : List.of(max, toby)) {
            int told = before.get(p == max ? 0 : 1) + 2; // that there is one, and that it is gone
            p.await("requests", o -> o.getAsJsonArray("requests").isEmpty() && p.all("requests").size() >= told);
            assertEquals(List.of(), p.all("notice"));
        }
        FriendService.requestMs = REQUEST;
        assertFalse("ok".equals(toby.code("{'op':'friend.accept','uuid':'" + MAX.uuid + "'}")));
        max.ok(request(TOBY)); // nobody said no
    }

    @Test
    void onlySoManyRequestsAtOnce() throws Exception {
        server.hub().changeSetting("0".repeat(32), "friends.requests.incoming.max", 1);
        TestPlayer max = login(MAX);
        TestPlayer toby = login(TOBY);
        TestPlayer sarah = login(SARAH);
        max.ok(request(TOBY));
        assertEquals("friend.not_accepting", sarah.code(request(TOBY)), "as if Toby wanted none");
        max.ok(request(TOBY)); // the same once more is no other
        toby.ok(request(SARAH));
        sarah.ok(request(TOBY)); // an answer always goes
        assertEquals(1, Js.list(sarah.await("friends", o -> true), "friends", f -> f).size());
    }

    // ------------------------------------------------------------------ what was there before

    @Test
    void theCardNamesAHundredCommonFriendsAtMost() throws Exception {
        stop();
        State s = new State();
        List<Profile> common = new ArrayList<>();
        for (int i = 0; i < Rules.MUTUAL_MAX + 5; i++) {
            common.add(new Profile(String.format("%032x", 0xe0000 + i), String.format("Common%03d", i)));
        }
        for (Profile p : List.of(MAX, TOBY)) {
            s.users.put(p.uuid, new State.User(p.uuid, p.name));
        }
        for (Profile p : common) {
            s.users.put(p.uuid, new State.User(p.uuid, p.name));
            s.befriend(MAX.uuid, p.uuid, 1);
            s.befriend(TOBY.uuid, p.uuid, 1);
        }
        try (FileStore files = new FileStore(data)) {
            files.save(s);
        }
        start();
        for (Profile p : List.of(MAX, TOBY)) {
            login(p).ok("{'op':'privacy.set','key':'friend_list','level':'everyone'}");
        }
        assertEquals(common.subList(0, 100).stream().map(p -> p.name).toList(),
                Js.list(login(MAX).card(TOBY), "mutual", p -> Js.str(p, "name", "")));
    }

    /** The files of a server of phase 1 are understood as version 7 of the database understands its rows. */
    @Test
    void filesOfAnOlderServerAreUnderstoodLikeItsDatabase() throws Exception {
        stop();
        String users = List.of(MAX, TOBY, SARAH).stream().map(p -> "{'uuid':'" + p.uuid + "','name':'" + p.name
                + "','firstSeen':1700000000000,'lastSeen':1700000001000}").collect(java.util.stream.Collectors.joining(","));
        Files.writeString(data.resolve("state.json"), ("{'nextMessageId':1,'users':[" + users + "],'friends':{'" + MAX.uuid + "':{'"
                + TOBY.uuid
                + "':5,'" + SARAH.uuid + "':6},'" + TOBY.uuid + "':{'" + MAX.uuid + "':5},'" + SARAH.uuid + "':{'" + MAX.uuid
                + "':6}},'settings':{'" + SARAH.uuid + "':{'requestPolicy':'nobody','presenceMode':'invisible','showBadge':true}}}")
                .replace('\'', '"'));
        start();
        TestPlayer max = login(MAX);
        assertEquals(1_700_000_001_000L, Js.num(TestPlayer.friend(max.welcome, TOBY), "lastSeen", -1));
        assertEquals(0, Js.num(TestPlayer.friend(max.welcome, SARAH), "lastSeen", 0), "was invisible, which nobody may notice now");
        JsonObject levels = Js.obj(login(SARAH).await("privacy", o -> true), "levels");
        assertEquals("nobody", Js.str(levels, "requests", ""));
        assertEquals("everyone", Js.str(levels, "party", ""), "what everybody could do until now");
        assertEquals("friends", Js.str(levels, "online", ""));
    }

    // ------------------------------------------------------------------ status text

    @Test
    void aStatusTextEndsByItself() throws Exception {
        TestPlayer max = login(MAX);
        TestPlayer toby = login(TOBY);
        TestPlayer.befriend(max, toby);
        String text = "\ud83d\ude00".repeat(Rules.STATUS_TEXT_MAX);
        max.ok("{'op':'status.text.set','text':'" + text + "','emoji':'video_game','until':0}");
        JsonObject push = toby.await("presence", o -> Js.obj(o, "statusText") != null);
        assertEquals(text, Js.str(Js.obj(push, "statusText"), "text", ""));
        assertEquals(text, Js.str(Js.obj(Js.obj(max.await("settings", o -> true), "settings"), "statusText"), "text", ""));
        for (String bad : List.of("'text':'" + text + "x','emoji':'','until':0", "'text':'x','emoji':'Not one','until':0",
                "'text':'x','emoji':'','until':5", "'text':'x','emoji':'','until':-1")) {
            assertNotEquals("ok", max.code("{'op':'status.text.set'," + bad + "}"), bad);
        }
        long until = System.currentTimeMillis() + 6_000; // a slow computer has to set it and tell of it before
        max.ok("{'op':'status.text.set','text':'Kurz weg','emoji':'','until':" + until + "}");
        push = toby.await("presence", o -> "Kurz weg".equals(Js.str(Js.obj(o, "statusText"), "text", "")));
        assertEquals(until, Js.num(Js.obj(push, "statusText"), "until", 0));
        int told = toby.all("presence").size();
        SocialServerTest.await(() -> System.currentTimeMillis() > until, "the end");
        assertNull(Js.obj(toby.card(MAX), "statusText"));
        assertNull(Js.obj(TestPlayer.friend(login(TOBY).welcome, MAX), "statusText"));
        assertNull(Js.obj(Js.obj(login(MAX).welcome, "settings"), "statusText"));
        assertEquals(told, toby.all("presence").size(), "the clients know the end themselves");
        max.ok("{'op':'status.text.set','text':'','emoji':'wave','until':0}"); // an emoji alone is enough
        toby.await("presence", o -> "wave".equals(Js.str(Js.obj(o, "statusText"), "emoji", "")));
        max.ok("{'op':'status.text.set','text':'','emoji':'','until':0}");
        toby.await("presence", o -> o.has("statusText") && o.get("statusText").isJsonNull());
    }

    // ------------------------------------------------------------------ afk

    private static Presence last(TestPlayer p) throws IOException {
        p.wire.sync();
        List<JsonObject> all = p.all("presence");
        return Presence.read(Js.obj(all.get(all.size() - 1), "presence"));
    }

    @Test
    void afkCountsOnlyIfNoGameIsPlayed() throws Exception {
        TestPlayer toby = login(TOBY);
        TestPlayer game = login(MAX);
        TestPlayer launcher = TestPlayer.login(server.port(), MAX, "launcher", TestPlayer.CAPS);
        open.add(launcher);
        TestPlayer.befriend(game, toby);
        game.ok("{'op':'presence','presence':{'state':'SINGLEPLAYER','detail':'','version':'26.1.2'}}");
        toby.await("presence", o -> "SINGLEPLAYER".equals(Js.str(Js.obj(o, "presence"), "state", "")));
        launcher.ok("{'op':'presence.afk','afk':true}");
        assertEquals(0, last(toby).afk, "the launcher does not know");
        long now = System.currentTimeMillis();
        game.ok("{'op':'presence.afk','afk':true}");
        Presence p = last(toby);
        assertTrue(p.afk >= now && p.afk <= System.currentTimeMillis() && p.mode.equals("away") && p.state == Presence.State.SINGLEPLAYER,
                p.json().toString());
        TestPlayer other = login(MAX);
        assertEquals(0, last(toby).afk, "the player started another game");
        other.ok("{'op':'presence.afk','afk':true}");
        assertTrue(last(toby).afk > 0);
        game.close();
        other.close();
        toby.await("presence", o -> !Js.obj(o, "presence").has("afk"));
        assertEquals(Presence.State.LAUNCHER, last(toby).state, "it ends with the game");
    }
}
