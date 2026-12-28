package dev.lumora.social.server;

import com.google.gson.JsonObject;
import dev.lumora.social.Conv;
import dev.lumora.social.Js;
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
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Single ways to learn what a player hides, found by reading the server like somebody who wants to know. What
 * {@link InvisibleTest} compares as a whole is not repeated here.
 */
@Timeout(120)
class LeakTest {
    private static final Profile TARGET = new Profile("70000000000000000000000000000007", "Target");
    private static final Profile STRANGER = new Profile("d0000000000000000000000000000001", "Stranger");
    private static final Profile BLOCKED = new Profile("d0000000000000000000000000000002", "Blocked");
    private static final Profile FRIEND = new Profile("d0000000000000000000000000000003", "Friend");
    private static final String NOBODY = "9".repeat(32);

    @TempDir
    Path data;
    private Main.Running server;
    private final List<TestPlayer> open = new ArrayList<>();

    @BeforeAll
    static void quiet() {
        Log.quiet = true;
    }

    private void start(Path dir) throws IOException {
        Files.createDirectories(dir);
        server = Main.start(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), new FileStore(dir), null, true, true);
        TestLimits.raise(server.hub());
    }

    @AfterEach
    void stop() {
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

    /** Ends the only connection of a player; afterwards the clock shows a later time. */
    private void leave(TestPlayer p) {
        int online = server.onlineUsers();
        p.close();
        SocialServerTest.await(() -> server.onlineUsers() == online - 1, "the end of the connection");
        long left = System.currentTimeMillis();
        SocialServerTest.await(() -> System.currentTimeMillis() > left, "a later time");
    }

    /** The answer without what differs for every request and player. */
    private static String answer(TestPlayer by, String request, String player) throws IOException {
        JsonObject o = by.call(TestPlayer.json(request.replace("$player", player)));
        o.remove("rid");
        return o.toString().replace(player, "$player");
    }

    /** What a player was told without having asked. */
    private static List<JsonObject> pushed(TestPlayer p) throws IOException {
        p.wire.sync();
        return p.told.stream().filter(o -> !List.of("ok", "error").contains(Js.str(o, "op", ""))).toList();
    }

    /**
     * How far somebody reads in a group shows that they are there. Members who are blocked or whom a rule keeps from seeing the
     * player online must not get it; not even a message that says nothing new, which comes at the same moment.
     */
    @Test
    void membersWhoMayNotSeeThePlayerGetNoReadMarkInAGroup() throws Exception {
        start(data);
        TestPlayer target = login(TARGET);
        TestPlayer stranger = login(STRANGER);
        TestPlayer blocked = login(BLOCKED);
        TestPlayer friend = login(FRIEND);
        String id = Js.str(target.ok("{'op':'group.create','name':'Common'}"), "id", "");
        for (TestPlayer p : List.of(stranger, blocked, friend)) {
            TestPlayer.befriend(target, p);
            target.ok("{'op':'group.add','id':'" + id + "','uuid':'" + p.profile.uuid + "'}");
        }
        target.ok("{'op':'friend.remove','uuid':'" + STRANGER.uuid + "'}");
        target.ok("{'op':'block','uuid':'" + BLOCKED.uuid + "'}");
        target.ok("{'op':'privacy.exception','uuid':'" + FRIEND.uuid + "','key':'online','allow':false}");
        String conv = Conv.group(id);
        for (TestPlayer by : List.of(blocked, friend, stranger)) { // only the writer sees the mark: the others have not read it
            String text = "Who is there, asks " + by.profile.name;
            by.ok("{'op':'msg.send','conv':'" + conv + "','text':'" + text + "','nonce':'n'}");
            JsonObject sent = target.await("msg", o -> text.equals(Js.str(Js.obj(o, "message"), "text", "")));
            long message = Js.num(Js.obj(sent, "message"), "id", 0);
            int before = pushed(by).size();
            target.ok("{'op':'msg.read','conv':'" + conv + "','id':" + message + "}");
            if (by == stranger) { // as it always was: the online state is for friends, but nothing hides the player here
                by.await("conv", o -> Js.num(Js.obj(o, "info"), "othersRead", 0) >= message);
                continue;
            }
            List<JsonObject> all = pushed(by);
            assertEquals(List.of(), all.subList(before, all.size()), by.profile.name + " is told at this moment");
            by.ok("{'op':'conv.mute','conv':'" + conv + "','muted':true}");
            JsonObject info = Js.obj(by.await("conv", o -> Js.bool(Js.obj(o, "info"), "muted", false)), "info");
            assertTrue(Js.num(info, "othersRead", 0) < message, by.profile.name + " asks: " + info);
        }
    }

    /** An invitation that fails says the same whether the player is offline or hides it, also if the profile is hidden. */
    @Test
    void anInvitationDoesNotTellWhyItFails() throws Exception {
        start(data);
        TestPlayer target = login(TARGET);
        TestPlayer by = login(STRANGER);
        String invite = "{'op':'party.invite','uuid':'$player'}";
        String unknown = answer(by, invite, NOBODY);
        for (String party : List.of("everyone", "friends")) {
            target.ok("{'op':'privacy.set','key':'party','level':'" + party + "'}");
            target.ok("{'op':'privacy.set','key':'profile','level':'nobody'}");
            leave(target);
            String offline = answer(by, invite, TARGET.uuid);
            assertEquals(party.equals("friends"), offline.equals(unknown), offline);
            target = login(TARGET);
            String exception = "{'op':'privacy.exception','uuid':'" + STRANGER.uuid + "','key':'online','allow':";
            for (String[] way : new String[][]{
                    {"{'op':'settings.set','presenceMode':'invisible'}", "{'op':'settings.set','presenceMode':'online'}"},
                    {"{'op':'privacy.set','key':'online','level':'nobody'}", "{'op':'privacy.set','key':'online','level':'friends'}"},
                    {exception + "false}", exception + "null}"},
                    {"{'op':'block','uuid':'" + STRANGER.uuid + "'}", "{'op':'unblock','uuid':'" + STRANGER.uuid + "'}"}}) {
                target.ok(way[0]);
                assertEquals(offline, answer(by, invite, TARGET.uuid), party + ": " + way[0]);
                target.ok(way[1]);
            }
        }
    }

    /** Other settings of an invisible player count at once, but nobody hears of them at the moment they are made. */
    @Test
    void nobodyIsToldThatAnInvisiblePlayerChangesSettings() throws Exception {
        start(data);
        TestPlayer target = login(TARGET);
        TestPlayer friend = login(FRIEND);
        TestPlayer.befriend(target, friend);
        target.ok("{'op':'status.text.set','text':'Building','emoji':'','until':0}");
        friend.ok("{'op':'cosmetics.watch','uuids':['" + TARGET.uuid + "']}");
        target.ok("{'op':'settings.set','presenceMode':'invisible'}");
        friend.await("presence", o -> Js.num(o, "lastSeen", 0) > 0);
        int before = pushed(friend).size();
        for (String change : List.of("{'op':'privacy.set','key':'last_seen','level':'nobody'}",
                "{'op':'privacy.set','key':'last_seen','level':'friends'}", "{'op':'privacy.set','key':'online','level':'nobody'}",
                "{'op':'privacy.exception','uuid':'" + FRIEND.uuid + "','key':'last_seen','allow':true}", "{'op':'privacy.reset'}",
                "{'op':'settings.set','requestPolicy':'nobody','showBadge':false}",
                "{'op':'privacy.exception','uuid':'" + FRIEND.uuid + "','key':'status_text','allow':false}")) {
            target.ok(change);
            List<JsonObject> all = pushed(friend);
            assertEquals(List.of(), all.subList(before, all.size()), change);
        }
        assertFalse(friend.card(TARGET).toString().contains("Building"), "whoever asks gets what counts now");
        target.ok("{'op':'settings.set','presenceMode':'online'}");
        JsonObject now = friend.await("presence", o -> !"OFFLINE".equals(Js.str(Js.obj(o, "presence"), "state", "")));
        assertTrue(now.has("statusText") && now.get("statusText").isJsonNull(), "and now everybody is up to date: " + now);
    }

    /**
     * Two accounts can have the same name for a while, after one of them got a new one. Which of them a request by name reaches
     * must not depend on an invisible login.
     */
    @Test
    void aRequestByNameDoesNotTellWhichAccountIsThere() throws Exception {
        assertEquals(reachedByName("offline", false), reachedByName("invisible", true));
    }

    private String reachedByName(String dir, boolean there) throws IOException {
        start(data.resolve(dir));
        TestPlayer target = login(TARGET);
        target.ok("{'op':'settings.set','presenceMode':'invisible'}");
        leave(target);
        leave(login(new Profile("70000000000000000000000000000008", TARGET.name)));
        if (there) {
            login(TARGET);
        }
        TestPlayer by = login(STRANGER);
        by.ok("{'op':'friend.request','name':'" + TARGET.name + "'}");
        JsonObject requests = by.await("requests", o -> !o.getAsJsonArray("requests").isEmpty());
        String reached = Js.list(requests, "requests", r -> Js.str(Js.obj(r, "profile"), "uuid", "")).get(0);
        stop();
        return reached;
    }

    /**
     * Whoever does not show the profile is unknown to strangers, whatever they ask with the uuid. Only a block and a report
     * always work, as they protect somebody; they tell nothing but the name, and the same about everybody.
     */
    @Test
    void aHiddenProfileIsUnknownToEveryRequest() throws Exception {
        start(data);
        TestPlayer target = login(TARGET);
        target.ok("{'op':'privacy.set','key':'profile','level':'nobody'}");
        target.ok("{'op':'privacy.set','key':'party','level':'friends'}");
        TestPlayer by = login(STRANGER);
        List<String> known = new ArrayList<>();
        for (String request : List.of("{'op':'player.card','uuid':'$player'}", "{'op':'party.invite','uuid':'$player'}",
                "{'op':'privacy.exception','uuid':'$player','key':'online','allow':true}")) {
            String unknown = answer(by, request, NOBODY);
            String hidden = answer(by, request, TARGET.uuid);
            if (!hidden.equals(unknown)) {
                known.add(request + "\n  nobody: " + unknown + "\n  hidden: " + hidden);
            }
        }
        assertEquals("", String.join("\n", known));
        by.wire.sync();
        assertFalse(by.told.toString().contains(TARGET.name), "the name is in no list either");
        List<String> hidden = blockAndReport(by);
        String only = "\"blocked\":[{\"uuid\":\"$player\",\"name\":\"Target\"}]";
        assertTrue(hidden.toString().contains(only), "no more than the name: " + hidden);
        by.ok("{'op':'unblock','uuid':'" + TARGET.uuid + "'}");
        // the same about somebody invisible, somebody who made a block of their own, and somebody who hides nothing
        target.ok("{'op':'settings.set','presenceMode':'invisible'}");
        assertEquals(hidden, blockAndReport(login(FRIEND)), "invisible");
        TestPlayer blocked = login(BLOCKED);
        target.ok("{'op':'block','uuid':'" + BLOCKED.uuid + "'}");
        assertEquals(hidden, blockAndReport(blocked), "blocked");
        target.ok("{'op':'privacy.reset'}");
        target.ok("{'op':'settings.set','presenceMode':'online'}");
        assertEquals(hidden, blockAndReport(login(new Profile("d0000000000000000000000000000004", "Other"))), "nothing hidden");
    }

    /** All a player hears of a report and a block, without the numbers that count on. */
    private static List<String> blockAndReport(TestPlayer by) throws IOException {
        List<String> all = new ArrayList<>();
        int before = pushed(by).size();
        for (String request : List.of("{'op':'report','uuid':'$player','reason':'spam','text':'x'}", "{'op':'block','uuid':'$player'}")) {
            JsonObject o = by.ok(request.replace("$player", TARGET.uuid));
            o.remove("rid");
            o.remove("id");
            all.add(o.toString());
        }
        List<JsonObject> told = pushed(by);
        told.subList(before, told.size()).forEach(o -> all.add(o.toString().replace(TARGET.uuid, "$player")));
        return all;
    }

    /** Whoever is blocked finds the player offline and otherwise like any stranger does, also one with a rank. */
    @Test
    void aBlockedPlayerSeesWhatAStrangerSees() throws Exception {
        Files.writeString(data.resolve("ranks.json"), "{\"" + TARGET.uuid + "\":\"team\"}");
        start(data);
        TestPlayer target = login(TARGET);
        TestPlayer stranger = login(STRANGER);
        TestPlayer blocked = login(BLOCKED);
        target.ok("{'op':'block','uuid':'" + BLOCKED.uuid + "'}");
        leave(target);
        for (String request : List.of("{'op':'lumora.who','uuids':['$player']}", "{'op':'cosmetics.watch','uuids':['$player']}",
                "{'op':'status.get','key':'spotify','uuids':['$player']}", "{'op':'party.invite','uuid':'$player'}",
                "{'op':'msg.send','conv':'$conv','text':'Hello','nonce':'n'}", "{'op':'player.card','uuid':'$player'}")) {
            List<String> answers = new ArrayList<>();
            for (TestPlayer by : List.of(stranger, blocked)) {
                answers.add(answer(by, request.replace("$conv", Conv.dm(TARGET.uuid, by.profile.uuid)), TARGET.uuid));
            }
            assertEquals(answers.get(0), answers.get(1), request);
        }
    }
}
