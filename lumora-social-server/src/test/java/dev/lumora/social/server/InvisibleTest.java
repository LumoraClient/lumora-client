package dev.lumora.social.server;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.lumora.social.Conv;
import dev.lumora.social.Js;
import dev.lumora.social.model.Privacy;
import dev.lumora.social.model.Profile;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Nobody can tell an invisible player from one who is offline. The same story is played twice: once the player leaves, once
 * the player becomes invisible and goes on playing. Everything others are told, asked for or not, has to be the same in
 * both, word for word and in the same order.
 *
 * <p>A new operation of the server fails this test until it is put into the lists below.
 */
@Timeout(300)
class InvisibleTest {
    private static final Profile TARGET = new Profile("70000000000000000000000000000007", "Target");

    private static final long INVITE = PartyService.inviteMs;

    /** Who looks at the player. */
    private enum Viewer {
        STRANGER, FRIEND, FRIEND_OF_FRIEND, BLOCKED, BLOCKED_THE_PLAYER, GROUP_MEMBER;

        final Profile profile = new Profile(String.format("%032x", 0xa0 + ordinal()), "Viewer" + ordinal());
    }

    /**
     * What the player does without anybody noticing while invisible. The variables: {@code $mode} the chosen status,
     * {@code $everybody} the viewers, {@code $friend} one of them, {@code $dm}, {@code $group} conversations.
     */
    private static final Map<String, List<String>> QUIET = new LinkedHashMap<>();
    /** What the player can only do towards others, who may notice it whether the player hides or not. */
    private static final Map<String, String> OPEN = new LinkedHashMap<>();
    /**
     * What a viewer asks the server about the player, in this order. {@code $target} and {@code $name} are the player,
     * {@code $dm} the conversation with them, {@code $group} the common group, {@code $own} a group of the viewer,
     * {@code $message} a message of the player.
     */
    private static final Map<String, List<String>> ASKED = new LinkedHashMap<>();
    /** What no other player is part of. */
    private static final Map<String, String> NOT_ASKED = new LinkedHashMap<>();

    static {
        QUIET.put("presence", List.of("{'op':'presence','presence':{'state':'MENU','detail':'','version':'1.8.9'}}",
                "{'op':'presence','presence':{'state':'SINGLEPLAYER','detail':'','version':'26.1.2'}}",
                "{'op':'presence','presence':{'state':'MULTIPLAYER','detail':'secret.example.net','version':'26.1.2'}}"));
        QUIET.put("presence.afk", List.of("{'op':'presence.afk','afk':true}", "{'op':'presence.afk','afk':false}",
                "{'op':'presence.afk','afk':true}"));
        QUIET.put("status.set", List.of("{'op':'status.set','key':'spotify','text':'Secret song','scope':'all'}"));
        QUIET.put("status.get", List.of("{'op':'status.get','key':'spotify','uuids':[$everybody]}"));
        QUIET.put("status.text.set", List.of("{'op':'status.text.set','text':'','emoji':'','until':0}",
                "{'op':'status.text.set','text':'Secret text','emoji':'zzz','until':0}"));
        QUIET.put("cosmetics.set", List.of("{'op':'cosmetics.set','loadout':[],'scope':'all'}",
                "{'op':'cosmetics.set','loadout':[{'id':'crown'}],'scope':'all'}"));
        QUIET.put("cosmetics.watch", List.of("{'op':'cosmetics.watch','uuids':[$everybody]}"));
        QUIET.put("lumora.who", List.of("{'op':'lumora.who','uuids':[$everybody]}"));
        QUIET.put("emote.play", List.of("{'op':'emote.play','id':'wave','targets':[$everybody]}"));
        QUIET.put("emote.stop", List.of("{'op':'emote.stop','targets':[$everybody]}"));
        QUIET.put("msg.read", List.of("{'op':'msg.read','conv':'$dm','id':1000000}", "{'op':'msg.read','conv':'$group','id':1000000}"));
        QUIET.put("msg.history", List.of("{'op':'msg.history','conv':'$dm','before':0,'limit':50}"));
        QUIET.put("msg.search", List.of("{'op':'msg.search','q':'hello'}"));
        QUIET.put("conv.mute", List.of("{'op':'conv.mute','conv':'$dm','muted':true}", "{'op':'conv.mute','conv':'$dm','muted':false}"));
        QUIET.put("player.card", List.of("{'op':'player.card','uuid':'$friend'}"));
        // other settings change what others may see of an offline player as well
        QUIET.put("settings.set", List.of("{'op':'settings.set','presenceMode':'$mode'}"));
        QUIET.put("friend.meta", List.of("{'op':'friend.meta','uuid':'$friend','favorite':true}",
                "{'op':'friend.meta','uuid':'$friend','favorite':false}"));
        QUIET.put("friend.order", List.of("{'op':'friend.order','uuids':['$friend']}"));
        QUIET.put("friend.folder.save", List.of("{'op':'friend.folder.save','position':1,'color':9133302,'icon':'star'}"));
        QUIET.put("friend.folder.delete", List.of("{'op':'friend.folder.delete','id':$folder}"));
        QUIET.put("report", List.of("{'op':'report','uuid':'$friend','reason':'spam','text':'Secret report'}"));

        QUIET.put("profile.set", List.of("{'op':'profile.set','about':'Secret text','color':9133302,'banner':'waves',"
                + "'links':[{'service':'github','name':'secret'}],'servers':['secret.example.net']}"));
        QUIET.put("notify.read", List.of("{'op':'notify.read','all':true}"));
        QUIET.put("notify.delete", List.of("{'op':'notify.delete','all':true}"));

        QUIET.put("player.find", List.of("{'op':'player.find','q':'Friend'}"));
        QUIET.put("discover.list", List.of("{'op':'discover.list'}"));
        QUIET.put("discover.hide", List.of("{'op':'discover.hide','uuid':'$friend'}"));
        QUIET.put("discover.unhide", List.of("{'op':'discover.unhide'}"));
        QUIET.put("feed.list", List.of("{'op':'feed.list'}"));

        QUIET.put("world.close", List.of("{'op':'world.close'}"));
        QUIET.put("world.open", List.of("{'op':'world.open','version':'1.21.4','name':'Secret world','friends':true,'max':4}"));

        // the signatures are made in Story.signed
        QUIET.put("device.hello", List.of("{'op':'device.hello'}"));
        QUIET.put("device.all", List.of("{'op':'device.all'}"));
        QUIET.put("device.rename", List.of("{'op':'device.rename','pc':'$pc','name':'Secret PC'}"));
        QUIET.put("device.register", List.of("{'op':'device.register'}"));
        QUIET.put("device.reject", List.of("{'op':'device.reject','pc':'$guest'}"));
        QUIET.put("identity.get", List.of("{'op':'identity.get','uuid':'$friend'}"));
        QUIET.put("identity.reset", List.of("{'op':'identity.reset'}")); // has to wait
        QUIET.put("identity.reset.cancel", List.of("{'op':'identity.reset.cancel'}"));
        QUIET.put("recovery.put", List.of("{'op':'recovery.put'}"));
        QUIET.put("recovery.get", List.of("{'op':'recovery.get'}"));
        QUIET.put("keys.publish", List.of("{'op':'keys.publish'}"));
        QUIET.put("keys.claim", List.of("{'op':'keys.claim','uuid':'$friend'}"));
        QUIET.put("mls.sync", List.of("{'op':'mls.sync'}"));
        QUIET.put("mls.state", List.of("{'op':'mls.state','uuid':'$friend'}"));
        QUIET.put("mls.ack", List.of("{'op':'mls.ack','n':4000000000000000}"));
        QUIET.put("mls.lost", List.of("{'op':'mls.lost','uuid':'$friend','group':'" + "A".repeat(43) + "='}")); // ChatTest has a real one
        QUIET.put("typing", List.of("{'op':'typing','uuid':'$friend'}"));
        QUIET.put("group.link.open", List.of("{'op':'group.link.open','lookup':'" + "A".repeat(43) + "='}")); // GroupChatTest has a real one
        QUIET.put("file.new", List.of("{'op':'file.new','size':528,'hash':'" + "A".repeat(43) + "='}")); // FileTest has real ones
        QUIET.put("file.open", List.of("{'op':'file.open','id':'" + "a".repeat(32) + "'}"));
        QUIET.put("file.drop", List.of("{'op':'file.drop','ids':['" + "a".repeat(32) + "']}"));
        QUIET.put("conv.archive", List.of("{'op':'conv.archive','conv':'$dm','on':true}", "{'op':'conv.archive','conv':'$dm','on':false}"));

        String others = "says or changes something for others, which shows that the player is there";
        for (String op : List.of("friend.request", "friend.accept", "friend.decline", "friend.remove", "block", "unblock", "msg.send",
                "msg.edit", "msg.delete", "group.create", "group.update", "group.delete", "group.add", "group.kick", "group.leave",
                "group.accept", "group.decline", "group.uninvite", "group.link.join", "group.role.save", "group.role.delete", "group.member.role", "party.invite", "party.accept", "party.decline", "party.leave",
                "party.kick", "world.invite", "world.join", "world.kick", "mls.create", "mls.commit", "mls.send", "follow.add", "follow.remove", "follow.drop", "feed.delete")) {
            OPEN.put(op, others);
        }
        for (String op : List.of("privacy.set", "privacy.exception", "privacy.reset", "profile.count", "discover.set")) {
            OPEN.put(op, "decides what others get to see from now on; that nobody is told at that moment is part of LeakTest");
        }
        for (String op : List.of("identity.create", "device.list", "device.revoke")) {
            OPEN.put(op, "whoever asks for the keys gets the ones of now, a lost computer must not stay; that nobody is told at that "
                    + "moment is part of KeyClaimTest");
        }

        ASKED.put("player.find", List.of("{'op':'player.find','q':'$name'}", "{'op':'player.find','q':'$target'}"));
        ASKED.put("discover.list", List.of("{'op':'discover.list'}"));
        ASKED.put("follow.add", List.of("{'op':'follow.add','uuid':'$target'}"));
        ASKED.put("feed.list", List.of("{'op':'feed.list'}"));
        ASKED.put("follow.remove", List.of("{'op':'follow.remove','uuid':'$target'}"));
        ASKED.put("follow.drop", List.of("{'op':'follow.drop','uuid':'$target'}"));
        ASKED.put("discover.hide", List.of("{'op':'discover.hide','uuid':'$target'}"));
        ASKED.put("friend.accept", List.of("{'op':'friend.accept','uuid':'$target'}"));
        ASKED.put("friend.request", List.of("{'op':'friend.request','name':'$name'}", "{'op':'friend.request','name':'tARGET'}"));
        ASKED.put("friend.decline", List.of("{'op':'friend.decline','uuid':'$target'}"));
        ASKED.put("player.card", List.of("{'op':'player.card','uuid':'$target'}"));
        ASKED.put("identity.get", List.of("{'op':'identity.get','uuid':'$target'}"));
        ASKED.put("keys.claim", List.of("{'op':'keys.claim','uuid':'$target'}"));
        ASKED.put("mls.state", List.of("{'op':'mls.state','uuid':'$target'}"));
        ASKED.put("typing", List.of("{'op':'typing','uuid':'$target'}"));
        ASKED.put("cosmetics.watch", List.of("{'op':'cosmetics.watch','uuids':[]}", "{'op':'cosmetics.watch','uuids':['$target']}"));
        ASKED.put("lumora.who", List.of("{'op':'lumora.who','uuids':['$target']}"));
        ASKED.put("status.get", List.of("{'op':'status.get','key':'spotify','uuids':['$target']}"));
        ASKED.put("emote.play", List.of("{'op':'emote.play','id':'wave','targets':['$target']}"));
        ASKED.put("emote.stop", List.of("{'op':'emote.stop','targets':['$target']}"));
        ASKED.put("party.invite", List.of("{'op':'party.invite','uuid':'$target'}"));
        ASKED.put("party.kick", List.of("{'op':'party.kick','uuid':'$target'}"));
        ASKED.put("world.join", List.of("{'op':'world.join','uuid':'$target','version':'1.21.4'}"));
        ASKED.put("msg.history", List.of("{'op':'msg.history','conv':'$dm','before':0,'limit':50}",
                "{'op':'msg.history','conv':'$group','before':0,'limit':50}"));
        ASKED.put("msg.search", List.of("{'op':'msg.search','q':'hello'}", "{'op':'msg.search','q':'hello','conv':'$dm'}"));
        ASKED.put("msg.send", List.of("{'op':'msg.send','conv':'$dm','text':'Are you there?','nonce':'ask1'}",
                "{'op':'msg.send','conv':'$group','text':'Is anybody there?','nonce':'ask2'}"));
        ASKED.put("msg.read", List.of("{'op':'msg.read','conv':'$dm','id':1000000}", "{'op':'msg.read','conv':'$group','id':1000000}"));
        ASKED.put("msg.edit", List.of("{'op':'msg.edit','conv':'$dm','id':$message,'text':'Changed'}"));
        ASKED.put("msg.delete", List.of("{'op':'msg.delete','conv':'$dm','id':$message}"));
        ASKED.put("conv.mute", List.of("{'op':'conv.mute','conv':'$dm','muted':true}"));
        ASKED.put("conv.archive", List.of("{'op':'conv.archive','conv':'$dm','on':true}"));
        ASKED.put("friend.meta", List.of("{'op':'friend.meta','uuid':'$target','favorite':true,'pinned':true,'color':9133302}"));
        ASKED.put("friend.order", List.of("{'op':'friend.order','uuids':['$target']}"));
        ASKED.put("privacy.exception", List.of("{'op':'privacy.exception','uuid':'$target','key':'online','allow':true}",
                "{'op':'privacy.exception','uuid':'$target','key':'online','allow':null}"));
        ASKED.put("report", List.of("{'op':'report','uuid':'$target','reason':'other','text':'Is this player online?'}"));
        ASKED.put("group.add", List.of("{'op':'group.add','id':'$own','uuid':'$target'}",
                "{'op':'group.add','id':'$group','uuid':'$target'}"));
        ASKED.put("group.member.role", List.of("{'op':'group.member.role','id':'$own','uuid':'$target','roleId':'member'}"));
        ASKED.put("group.kick", List.of("{'op':'group.kick','id':'$own','uuid':'$target'}",
                "{'op':'group.kick','id':'$group','uuid':'$target'}"));
        ASKED.put("friend.remove", List.of("{'op':'friend.remove','uuid':'$target'}"));
        ASKED.put("block", List.of("{'op':'block','uuid':'$target'}"));
        ASKED.put("unblock", List.of("{'op':'unblock','uuid':'$target'}"));

        for (String op : List.of("presence", "presence.afk", "status.set", "status.text.set", "cosmetics.set", "settings.set",
                "privacy.set",
                "privacy.reset", "friend.folder.save", "friend.folder.delete", "profile.set", "profile.count", "notify.read",
                "notify.delete", "discover.set", "discover.unhide", "feed.delete")) {
            NOT_ASKED.put(op, "only about the one who sends it");
        }
        for (String op : List.of("device.hello", "device.all", "device.rename", "device.register", "device.reject", "device.list",
                "device.revoke", "identity.create", "identity.reset", "identity.reset.cancel", "recovery.put", "recovery.get",
                "keys.publish", "mls.sync", "mls.ack", "mls.lost")) {
            NOT_ASKED.put(op, "about the computers and keys of the one who sends it");
        }
        for (String op : List.of("mls.create", "mls.commit", "mls.send")) {
            NOT_ASKED.put(op, "the answer depends on the group only, see ChatTest");
        }
        for (String op : List.of("group.create", "group.update", "group.delete", "group.leave", "group.role.save", "group.role.delete")) {
            NOT_ASKED.put(op, "about a group the viewer can see anyway");
        }
        for (String op : List.of("group.accept", "group.decline", "group.uninvite", "group.link.open", "group.link.join")) {
            NOT_ASKED.put(op, "the answer depends on the encrypted group only, see GroupChatTest");
        }
        for (String op : List.of("file.new", "file.open", "file.drop")) {
            NOT_ASKED.put(op, "the answer depends on the file only, see FileTest");
        }
        for (String op : List.of("world.open", "world.close", "world.invite", "world.kick")) {
            NOT_ASKED.put(op, "about the viewer's own world; what an invitation tells is part of WorldTest");
        }
        for (String op : List.of("party.accept", "party.decline", "party.leave")) {
            NOT_ASKED.put(op, "about a party the viewer is in or was invited to");
        }
    }

    /** What becomes of the player after everything was prepared. */
    private enum Then { OFFLINE, INVISIBLE, STAYS }

    @TempDir
    Path data;
    private Main.Running server;
    private final List<TestPlayer> open = new ArrayList<>();

    @BeforeAll
    static void quiet() {
        Log.quiet = true;
    }

    @AfterEach
    void standard() {
        PartyService.inviteMs = INVITE;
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

    private void start(Path dir) throws IOException {
        server = Main.start(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), new FileStore(dir), null, true, true);
        server.worlds(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0));
        TestLimits.raise(server.hub());
    }

    // ------------------------------------------------------------------ no way is forgotten

    @Test
    void everyOperationOfTheServerIsPartOfThisTest() throws Exception {
        start(data);
        Set<String> ops = new TreeSet<>(server.ops());
        assertTrue(ops.size() > 40, ops.toString());
        assertEquals(ops, union(QUIET, OPEN), "what an invisible player does: put new operations into QUIET or OPEN");
        assertEquals(ops, union(ASKED, NOT_ASKED), "what others can ask about a player: put new operations into ASKED or NOT_ASKED");
        for (Map<String, List<String>> all : List.of(QUIET, ASKED)) {
            all.forEach((op, requests) -> requests.forEach(r -> assertTrue(r.startsWith("{'op':'" + op + "'"), r)));
        }
    }

    private static Set<String> union(Map<String, ?> a, Map<String, ?> b) {
        Set<String> all = new TreeSet<>(a.keySet());
        for (String op : b.keySet()) {
            assertTrue(all.add(op), op + " is in both lists");
        }
        return all;
    }

    // ------------------------------------------------------------------ the comparison

    /** Shared with everybody, so that nothing but the invisibility hides anything. */
    @Test
    void nobodyCanTellInvisibleFromOfflineIfEverythingIsShared() throws Exception {
        compare(true);
    }

    @Test
    void nobodyCanTellInvisibleFromOfflineWithTheStandardSettings() throws Exception {
        compare(false);
    }

    private void compare(boolean shared) throws Exception {
        PartyService.inviteMs = 3_600_000; // must not end by itself in the middle
        Map<String, List<String>> offline = new Story(shared, Then.OFFLINE).play();
        Map<String, List<String>> invisible = new Story(shared, Then.INVISIBLE).play();
        assertEquals(offline.keySet(), invisible.keySet());
        List<String> differences = new ArrayList<>();
        offline.forEach((where, expected) -> {
            List<String> actual = invisible.get(where);
            for (int i = 0; i < Math.max(expected.size(), actual.size()); i++) {
                String e = i < expected.size() ? expected.get(i) : "nothing";
                String a = i < actual.size() ? actual.get(i) : "nothing";
                if (!e.equals(a)) {
                    differences.add(where + ", message " + (i + 1) + "\n  offline:   " + e + "\n  invisible: " + a);
                    return; // what follows is only shifted
                }
            }
        });
        assertTrue(differences.isEmpty(), () -> differences.size() + " differences\n" + String.join("\n", differences));

        // the comparison would see it: a player who stays visible looks different to everybody who may see something
        Map<String, List<String>> visible = new Story(shared, Then.STAYS).play();
        for (Viewer v : shared ? List.of(Viewer.STRANGER, Viewer.FRIEND, Viewer.FRIEND_OF_FRIEND, Viewer.GROUP_MEMBER)
                : List.of(Viewer.FRIEND)) {
            // only friends are told something right after the login
            for (String phase : v == Viewer.FRIEND ? List.of("leaves", "lives", "again", "asked") : List.of("leaves", "lives", "asked")) {
                String where = v + " " + phase;
                assertNotEquals(offline.get(where), visible.get(where), where);
            }
        }
        for (String where : offline.keySet()) {
            if (where.startsWith(Viewer.BLOCKED + " ")) {
                assertEquals(offline.get(where), visible.get(where), where + ": a block hides whether the player is there");
            }
        }
    }

    /** For whoever is connected the visit ends when the server stops. Of an invisible player this says nothing. */
    @Test
    void whoIsThereWhenTheServerStopsWasSeenThen() throws Exception {
        start(data);
        TestPlayer friend = TestPlayer.login(server.port(), Viewer.FRIEND.profile);
        TestPlayer seen = TestPlayer.login(server.port(), Viewer.GROUP_MEMBER.profile);
        TestPlayer hidden = TestPlayer.login(server.port(), TARGET);
        open.addAll(List.of(friend, seen, hidden));
        TestPlayer.befriend(friend, seen);
        TestPlayer.befriend(friend, hidden);
        hidden.ok("{'op':'settings.set','presenceMode':'invisible'}");
        long left = Js.num(friend.await("presence", o -> TARGET.uuid.equals(Js.str(o, "uuid", "")) && Js.num(o, "lastSeen", 0) > 0),
                "lastSeen", 0);
        SocialServerTest.await(() -> System.currentTimeMillis() > left + 5, "a later time");

        long stops = System.currentTimeMillis();
        server.close(); // everybody is still connected
        long stopped = System.currentTimeMillis();
        server = null;
        stop();
        start(data);
        friend = TestPlayer.login(server.port(), Viewer.FRIEND.profile);
        open.add(friend);
        long at = Js.num(TestPlayer.friend(friend.welcome, Viewer.GROUP_MEMBER.profile), "lastSeen", 0);
        assertTrue(at >= stops && at <= stopped, at + " is not between " + stops + " and " + stopped);
        assertEquals(left, Js.num(TestPlayer.friend(friend.welcome, TARGET), "lastSeen", 0), "the invisible player was there longer");
    }

    /** One run on a server of its own. */
    private final class Story {
        private static final String TIME = "\\b[12][0-9]{12}\\b";
        private static final String ID = "\"(?:id|roleId|partyInvite)\":\"([a-z0-9]{8}|[a-z0-9]{12})\"";

        private final boolean shared;
        private final Then then;
        private final Path dir;
        /** What everybody was told, by viewer and phase, without what is different in every run. */
        private final Map<String, List<String>> heard = new LinkedHashMap<>();
        private final Map<Viewer, String> own = new HashMap<>();
        private final Map<Viewer, Long> messages = new HashMap<>();
        /** The connections of the viewers, the newest first: the newest client in the game and the launcher 0.4.6. */
        private final Map<Viewer, List<TestPlayer>> viewers = new LinkedHashMap<>();
        private final Map<TestPlayer, Integer> read = new HashMap<>();
        private final Map<TestPlayer, Map<String, String>> ids = new HashMap<>();
        private final List<TestPlayer> target = new ArrayList<>();
        /** The computer of the player and one that asks to be let in; the same keys in every run. */
        private final TestPc pc = new TestPc(TARGET.uuid, "PC", "1".repeat(32), key(1), key(2));
        private final TestPc guest = new TestPc(TARGET.uuid, "PC 2", "2".repeat(32), key(3), key(4));
        private String group;
        private long left;

        Story(boolean shared, Then then) {
            this.shared = shared;
            this.then = then;
            dir = data.resolve(then.name());
        }

        Map<String, List<String>> play() throws Exception {
            Files.createDirectories(dir);
            Files.writeString(dir.resolve("ranks.json"), "{\"" + TARGET.uuid + "\":\"team\"}");
            start(dir);
            // one connection: with two of them others may see how one after the other ends
            target.add(TestPlayer.login(server.port(), TARGET));
            open.addAll(target);
            viewersLogIn();
            prepare();
            settle();
            read.replaceAll((c, n) -> c.told.size()); // from here on

            if (then == Then.OFFLINE) {
                targetLeaves();
            } else {
                target.get(0).ok("{'op':'settings.set','presenceMode':'" + mode() + "'}");
            }
            settle();
            left = System.currentTimeMillis();
            SocialServerTest.await(() -> System.currentTimeMillis() > left + 5, "a later time");
            heard("leaves");

            live();
            if (then != Then.OFFLINE) {
                targetLeaves();
                targetLogsIn();
            }
            live();
            heard("lives");

            viewersLogIn();
            heard("again");
            for (Viewer v : Viewer.values()) {
                ask(v);
            }
            live();
            heard("asked");

            viewersLogIn();
            heard("again after that");

            stop();
            viewers.clear();
            target.clear();
            start(dir);
            if (then != Then.OFFLINE) {
                targetLogsIn();
                live();
            }
            viewersLogIn();
            for (Viewer v : Viewer.values()) {
                viewer(v).call(TestPlayer.json("{'op':'player.card','uuid':'" + TARGET.uuid + "'}"));
            }
            heard("after a restart");
            if (then != Then.OFFLINE) {
                targetLeaves();
            }
            heard("ends");
            stop();
            return heard;
        }

        private static E2ee.Key key(int n) {
            byte[] seed = new byte[32];
            seed[0] = (byte) n;
            return new E2ee.Key(seed);
        }

        /** What needs signatures or keys, made for this connection. */
        private JsonObject signed(TestPlayer t, JsonObject o) {
            return switch (Js.str(o, "op", "")) {
                case "device.hello" -> pc.greeting(t, E2ee.GAME);
                case "device.register" -> guest.registration(t);
                case "identity.reset" -> guest.creation(t, "identity.reset", E2ee.Key.create(), 2);
                case "recovery.put" -> pc.backup(E2ee.seal(E2ee.random(32), TARGET.uuid, 1, pc.identity, E2ee.random(16),
                        E2ee.random(24)), TestPc.challenge(t));
                case "keys.publish" -> TestPc.packages(List.of(E2ee.b64(MlsPackage.create(TARGET.uuid, pc.game, false))), null);
                default -> o;
            };
        }

        private String mode() {
            return then == Then.INVISIBLE ? "invisible" : "busy";
        }

        private void targetLogsIn() throws IOException {
            target.add(TestPlayer.login(server.port(), TARGET));
            target.add(TestPlayer.login(server.port(), TARGET, "launcher", List.of()));
            open.addAll(target);
        }

        private void targetLeaves() {
            int online = server.onlineUsers();
            target.forEach(TestPlayer::close);
            target.clear();
            SocialServerTest.await(() -> server.onlineUsers() == online - 1, "the end of the connections");
        }

        private void viewersLogIn() throws IOException {
            for (Viewer v : Viewer.values()) {
                List<TestPlayer> now = List.of(TestPlayer.login(server.port(), v.profile),
                        TestPlayer.login(server.port(), v.profile, "launcher", List.of()));
                open.addAll(now);
                now.forEach(c -> read.put(c, 0));
                viewers.computeIfAbsent(v, k -> new ArrayList<>()).addAll(0, now);
            }
        }

        private TestPlayer viewer(Viewer v) {
            return viewers.get(v).get(0);
        }

        /** Everybody has everything with the player that can be had. */
        private void prepare() throws IOException {
            TestPlayer t = target.get(0);
            if (shared) {
                for (Privacy.Key key : Privacy.Key.values()) {
                    t.ok("{'op':'privacy.set','key':'" + key.id + "','level':'" + key.levels.get(0).id + "'}");
                }
                for (Viewer v : Viewer.values()) {
                    viewer(v).ok("{'op':'privacy.set','key':'friend_list','level':'everyone'}");
                    viewer(v).ok("{'op':'privacy.set','key':'party','level':'everyone'}");
                }
            }
            t.ok("{'op':'discover.set','feed':['rank','cosmetic','server','milestone'],'levels':true,'history':true}");
            viewer(Viewer.FRIEND).ok("{'op':'discover.set','levels':true,'history':true}");
            JsonObject created = pc.creation(t, "identity.create", key(5), 1);
            TestPc.ok(t, created);
            pc.settle(key(5), created);
            guest.pinned = pc.pinned;
            guest.nonce = E2ee.random(32);
            pc.hello(t, E2ee.GAME);
            pc.packages(t, E2ee.GAME, 50, true);
            t.ok("{'op':'presence','presence':{'state':'MULTIPLAYER','detail':'mc.example.net','version':'26.1.2'}}");
            t.ok("{'op':'status.text.set','text':'Building','emoji':'house','until':0}");
            t.ok("{'op':'profile.set','about':'I build','color':0,'banner':'stars','links':[{'service':'twitch','name':'target'}],"
                    + "'servers':['mc.example.net']}");
            viewer(Viewer.FRIEND).ok("{'op':'presence','presence':{'state':'MULTIPLAYER','detail':'mc.example.net','version':'26.1.2'}}");
            t.ok("{'op':'status.set','key':'spotify','text':'Song','scope':'all'}");
            t.ok("{'op':'world.open','version':'1.21.4','name':'World','friends':true,'max':4}");
            t.ok("{'op':'cosmetics.set','loadout':[{'id':'halo'}],'scope':'all'}");
            group = id(t.ok("{'op':'group.create','name':'Common'}"));
            for (Viewer v : Viewer.values()) {
                TestPlayer c = viewer(v);
                own.put(v, id(c.ok("{'op':'group.create','name':'Own " + v.ordinal() + "'}")));
                c.ok("{'op':'cosmetics.watch','uuids':['" + TARGET.uuid + "']}");
                TestPlayer.befriend(c, t);
                String text = "hello " + v.ordinal();
                t.ok("{'op':'msg.send','conv':'" + dm(v) + "','text':'" + text + "','nonce':'t" + v.ordinal() + "'}");
                JsonObject sent = t.await("msg", o -> text.equals(Js.str(Js.obj(o, "message"), "text", "")));
                messages.put(v, Js.num(Js.obj(sent, "message"), "id", 0));
                c.ok("{'op':'msg.send','conv':'" + dm(v) + "','text':'hello','nonce':'v" + v.ordinal() + "'}");
                if (v != Viewer.STRANGER && v != Viewer.FRIEND_OF_FRIEND) {
                    t.ok("{'op':'group.add','id':'" + group + "','uuid':'" + v.profile.uuid + "'}");
                }
            }
            t.ok("{'op':'msg.send','conv':'g:" + group + "','text':'hello all','nonce':'tg'}");
            viewer(Viewer.FRIEND).ok("{'op':'msg.send','conv':'g:" + group + "','text':'hello','nonce':'vg'}");
            TestPlayer.befriend(viewer(Viewer.FRIEND), viewer(Viewer.FRIEND_OF_FRIEND));
            for (Viewer v : Viewer.values()) {
                if (v != Viewer.FRIEND) {
                    t.ok("{'op':'friend.remove','uuid':'" + v.profile.uuid + "'}");
                }
            }
            t.ok("{'op':'friend.request','name':'" + Viewer.STRANGER.profile.name + "'}");
            viewer(Viewer.GROUP_MEMBER).ok("{'op':'friend.request','name':'" + TARGET.name + "'}");
            minutes(3);
            // a party with the friend, an open invitation from the player and one to the player
            t.ok("{'op':'party.invite','uuid':'" + Viewer.FRIEND.profile.uuid + "'}");
            JsonObject invited = viewer(Viewer.FRIEND).await("party.invites", o -> !o.getAsJsonArray("invites").isEmpty());
            viewer(Viewer.FRIEND).ok("{'op':'party.accept','id':'" + id(invited.getAsJsonArray("invites").get(0).getAsJsonObject()) + "'}");
            String may = shared ? "ok" : "party.unavailable";
            assertEquals(may, t.code("{'op':'party.invite','uuid':'" + Viewer.FRIEND_OF_FRIEND.profile.uuid + "'}"));
            assertEquals(may, viewer(Viewer.GROUP_MEMBER).code("{'op':'party.invite','uuid':'" + TARGET.uuid + "'}"));
            t.ok("{'op':'block','uuid':'" + Viewer.BLOCKED.profile.uuid + "'}");
            viewer(Viewer.BLOCKED_THE_PLAYER).ok("{'op':'block','uuid':'" + TARGET.uuid + "'}");
        }

        private void minutes(int n) {
            Hub hub = ((SocialAdmin) server.hub()).hub;
            synchronized (hub) {
                for (int i = 0; i < n; i++) {
                    hub.profiles.minute();
                }
                hub.profiles.store();
            }
        }

        /** The player does everything that nobody may notice. */
        private void live() throws IOException {
            if (then == Then.OFFLINE) {
                return;
            }
            minutes(7);
            TestPlayer t = target.get(0);
            String everybody = "'" + String.join("','", List.of(Viewer.values()).stream().map(v -> v.profile.uuid).toList()) + "'";
            String folder = "0";
            for (List<String> requests : QUIET.values()) {
                for (String r : requests) {
                    // a profile is as public as its owner wants: that a visible player changes it is seen even by who is blocked,
                    // because a different one than for strangers would tell them about the block
                    if (then == Then.STAYS && r.contains("profile.set")) {
                        continue;
                    }
                    for (Viewer v : r.contains("$dm") ? List.of(Viewer.FRIEND, Viewer.GROUP_MEMBER, Viewer.BLOCKED)
                            : List.of(Viewer.FRIEND)) {
                        JsonObject o = TestPlayer.json(r.replace("$everybody", everybody).replace("$mode", mode())
                                .replace("$dm", dm(v)).replace("$group", "g:" + group).replace("$friend", v.profile.uuid)
                                .replace("$folder", folder).replace("$pc", pc.id).replace("$guest", guest.id));
                        JsonObject done = t.call(signed(t, o));
                        if (r.matches(".'op':'(device|identity|recovery|keys)\\..*")) { // else nothing is tested here
                            assertEquals("ok", Js.str(done, "op", ""), r + ": " + done);
                        }
                        // later on the group or the friendship is gone, and one report is open: a refusal is fine then
                        if (r.contains("folder.save")) {
                            folder = id(done);
                        }
                    }
                }
            }
        }

        private void ask(Viewer v) throws IOException {
            TestPlayer c = viewer(v);
            for (List<String> requests : ASKED.values()) {
                for (String r : requests) {
                    c.call(TestPlayer.json(r.replace("$target", TARGET.uuid).replace("$name", TARGET.name).replace("$dm", dm(v))
                            .replace("$group", r.contains("'conv'") ? "g:" + group : group).replace("$own", own.get(v))
                            .replace("$message", messages.get(v).toString())));
                }
            }
            c.call(TestPlayer.json("{'op':'player.card','uuid':'" + TARGET.uuid + "'}"));
        }

        private String dm(Viewer v) {
            return Conv.dm(TARGET.uuid, v.profile.uuid);
        }

        /** Everybody has got what was sent so far. */
        private void settle() throws IOException {
            for (TestPlayer t : target) {
                t.wire.sync();
            }
            for (List<TestPlayer> l : viewers.values()) {
                for (TestPlayer c : l) {
                    c.wire.sync();
                }
            }
        }

        private void heard(String phase) throws IOException {
            settle();
            viewers.forEach((v, l) -> {
                List<String> lines = new ArrayList<>();
                for (int n = 0; n < l.size(); n++) {
                    TestPlayer c = l.get(n);
                    int end = c.told.size();
                    for (JsonObject o : List.copyOf(c.told).subList(read.get(c), end)) {
                        lines.add("(" + n + ") " + plain(c, o));
                    }
                    read.put(c, end);
                }
                heard.put(v + " " + phase, lines);
            });
        }

        /** Without random ids, and times only as before or after the player left. */
        private String plain(TestPlayer c, JsonObject o) {
            JsonObject m = o.deepCopy();
            if (m.has("serverId")) {
                m.addProperty("serverId", "random");
                m.addProperty("e2ee", "random");
            }
            JsonObject e2ee = Js.obj(m, "e2ee");
            if (e2ee != null) {
                e2ee.addProperty("challenge", "random");
                e2ee.addProperty("session", "random");
            }
            JsonObject identity = Js.obj(m, "identity");
            if (identity != null) { // holds the time it was made
                E2ee.DeviceList l = TestPc.read(identity, TARGET.uuid);
                identity.addProperty("list", l.generation() + "/" + l.number() + " " + l.devices().stream().map(E2ee.Device::id).toList());
                identity.addProperty("sig", "random");
            }
            for (JsonObject p : Js.list(m, "packages", x -> x)) {
                p.addProperty("data", "random");
            }
            for (String unordered : List.of("groups", "conversations")) { // the order depends on the random ids
                if (m.has(unordered)) {
                    List<JsonElement> l = new ArrayList<>();
                    m.getAsJsonArray(unordered).forEach(l::add);
                    l.sort(Comparator.comparing(e -> e.toString().replaceAll("g:[a-z0-9]{12}", "").replaceAll(ID, "")
                            .replaceAll(TIME, "")));
                    JsonArray sorted = new JsonArray();
                    l.forEach(sorted::add);
                    m.add(unordered, sorted);
                }
            }
            if (Js.str(m, "op", "").equals("ok") && Js.num(m, "id", 0) != 0) {
                m.addProperty("id", "number"); // of a report: they count up over all players
            }
            String s = m.toString();
            Map<String, String> known = ids.computeIfAbsent(c, k -> new LinkedHashMap<>());
            for (String regex : List.of(ID, "\\bg:([a-z0-9]{12})\\b")) {
                Matcher id = Pattern.compile(regex).matcher(s);
                while (id.find()) {
                    known.putIfAbsent(id.group(1), "#" + known.size());
                }
            }
            for (Map.Entry<String, String> e : known.entrySet()) {
                s = s.replace(e.getKey(), e.getValue());
            }
            return Pattern.compile(TIME).matcher(s).replaceAll(t -> left != 0 && Long.parseLong(t.group()) > left ? "later" : "before");
        }
    }

    private static String id(JsonObject answer) {
        JsonElement id = answer.get("id");
        return id == null || !id.isJsonPrimitive() ? "0" : id.getAsString();
    }
}
