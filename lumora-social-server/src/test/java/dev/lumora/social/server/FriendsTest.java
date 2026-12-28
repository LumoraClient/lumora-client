package dev.lumora.social.server;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.lumora.social.Conv;
import dev.lumora.social.Js;
import dev.lumora.social.model.FriendMetas;
import dev.lumora.social.model.Profile;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Requests, sorting, status and reports of players; {@link FriendsPgTest} runs the same with PostgreSQL. */
class FriendsTest extends ServerFixture {
    private static final long REQUEST = FriendService.requestMs;
    private static final long COOLDOWN = FriendService.cooldownMs;
    private final List<RawClient> modern = new ArrayList<>();

    @AfterEach
    void standard() {
        modern.forEach(RawClient::close);
        FriendService.requestMs = REQUEST;
        FriendService.cooldownMs = COOLDOWN;
    }

    /** A client that knows everything of this version; the ones of {@link #login} know nothing beyond 0.4.6. */
    private RawClient modern(Profile p) throws Exception {
        RawClient c = RawClient.login(server.port(), p, List.of("account", "privacy", "friend.meta", "status", "report"));
        modern.add(c);
        c.await("friend.meta");
        return c;
    }

    private static String json(String s) {
        return s.replace('\'', '"');
    }

    private static String request(Profile p) {
        return json("{'op':'friend.request','name':'" + p.name + "'}");
    }

    private static String about(String op, Profile p) {
        return json("{'op':'" + op + "','uuid':'" + p.uuid + "'}");
    }

    private static int requests(JsonObject push) {
        return push.getAsJsonArray("requests").size();
    }

    // ------------------------------------------------------------------ requests

    @Test
    void whoeverWasDeclinedWaitsADay() throws Exception {
        start();
        RawClient max = login(MAX);
        RawClient toby = login(TOBY);
        toby.ok(request(MAX));
        toby.ok(about("friend.decline", MAX));
        toby.ok(request(MAX)); // took it back: nobody was annoyed
        max.ok(about("friend.decline", TOBY));
        restart();
        max = login(MAX);
        toby = login(TOBY);
        JsonObject refusal = toby.call(request(MAX));
        assertEquals("friend.cooldown", Js.str(refusal, "code", ""));
        long wait = refusal.getAsJsonArray("args").get(0).getAsLong();
        assertTrue(wait > COOLDOWN - 60_000 && wait <= COOLDOWN && Js.num(refusal, "retryAfter", 0) == wait, refusal.toString());
        // the one who declined may ask, and the answer is a yes in spite of the wait
        max.ok(request(TOBY));
        toby.ok(request(MAX));
        awaitLast(max, "friends", o -> o.getAsJsonArray("friends").size() == 1);
        max.ok(about("friend.remove", TOBY));
        toby.ok(request(MAX)); // the friendship ended the wait
    }

    @Test
    void requestsEndWithoutAWord() throws Exception {
        FriendService.requestMs = 200;
        start();
        RawClient max = login(MAX);
        RawClient toby = login(TOBY);
        toby.ok(request(MAX));
        assertEquals(1, requests(max.await("requests")));
        Thread.sleep(250);
        assertEquals("friend.no_request", max.refused(about("friend.accept", TOBY)));
        awaitLast(max, "requests", o -> requests(o) == 0);
        awaitLast(toby, "requests", o -> requests(o) == 0);
        assertEquals(List.of(), all(max, "notice"));
        toby.ok(request(MAX)); // and no wait
    }

    @Test
    void openRequestsAreLimitedInBothDirections() throws Exception {
        start();
        TestLimits.set(api, "friends.requests.max", 1);
        TestLimits.set(api, "friends.requests.incoming.max", 1);
        login(MAX);
        login(MOD);
        RawClient toby = login(TOBY);
        RawClient sarah = login(SARAH);
        toby.ok(request(MAX));
        assertEquals("friend.too_many_requests", toby.refused(request(MOD)));
        assertEquals("friend.not_accepting", sarah.refused(request(MAX)), "looks like a setting");
        toby.ok(request(MAX)); // no second one
    }

    @Test
    void whoMayNotBeFoundLooksUnknown() throws Exception {
        start();
        RawClient max = login(MAX);
        RawClient toby = login(TOBY);
        max.ok(json("{'op':'privacy.set','key':'search','level':'nobody'}"));
        JsonObject hidden = toby.call(request(new Profile(MAX.uuid, MAX.name.toUpperCase(java.util.Locale.ROOT))));
        assertEquals("friend.unknown_player", Js.str(hidden, "code", ""));
        JsonObject unknown = toby.call(json("{'op':'friend.request','name':'Nobody16'}"));
        for (JsonObject o : List.of(hidden, unknown)) {
            o.remove("rid");
        }
        assertEquals(unknown.toString().replace("Nobody16", MAX.name.toUpperCase(java.util.Locale.ROOT)), hidden.toString());
        // to somebody who has a request of the player nothing is hidden
        max.ok(request(TOBY));
        toby.ok(request(MAX));
    }

    // ------------------------------------------------------------------ sorting

    private static FriendMetas sorted(RawClient c) {
        FriendMetas m = FriendMetas.EMPTY;
        for (JsonObject o : all(c, "friend.meta")) {
            m = m.with(o);
        }
        return m;
    }

    @Test
    void friendsAreSortedForTheirOwnerOnly() throws Exception {
        start();
        RawClient old = login(MAX);
        RawClient max = modern(MAX);
        RawClient second = modern(MAX);
        RawClient toby = modern(TOBY);
        RawClient sarah = login(SARAH);
        befriend(max, MAX, toby, TOBY);
        befriend(max, MAX, sarah, SARAH);
        int folder = (int) Js.num(max.ok(json("{'op':'friend.folder.save','position':5,'color':9133302,'icon':'star'}")), "id", 0);
        assertEquals(1, folder);
        max.ok(json("{'op':'friend.meta','uuid':'" + TOBY.uuid + "','favorite':true,'color':9133302,'folders':[1,2,1]}"));
        max.ok(json("{'op':'friend.meta','uuid':'" + TOBY.uuid + "','pinned':true}")); // the rest stays
        max.ok(json("{'op':'friend.order','uuids':['" + SARAH.uuid + "','" + TOBY.uuid + "','" + MOD.uuid + "','x',5]}"));
        SocialServerTest.await(() -> sorted(second).of(TOBY.uuid).position == 2048, "the other connection");
        String expected = "{\"favorite\":true,\"pinned\":true,\"position\":2048,\"color\":9133302,\"folders\":[1]}";
        assertEquals(expected, sorted(second).of(TOBY.uuid).json().toString());
        assertEquals(1024, sorted(second).of(SARAH.uuid).position);
        assertEquals("friend.not_friend", max.refused(json("{'op':'friend.meta','uuid':'" + MOD.uuid + "','favorite':true}")));
        assertEquals(1, all(toby, "friend.meta").size(), "only the empty one after the login");
        assertEquals(List.of(), all(old, "friend.meta"), "older clients do not know it");

        restart();
        RawClient again = modern(MAX);
        assertEquals(expected, sorted(again).of(TOBY.uuid).json().toString());
        assertEquals("star", sorted(again).folder(1).icon);
        again.ok(json("{'op':'friend.folder.save','id':1,'position':9}"));
        assertEquals("star", sorted(again).folder(1).icon);
        assertEquals(9, sorted(again).folder(1).position);
        again.ok(json("{'op':'friend.folder.delete','id':1}"));
        assertNull(sorted(again).folder(1));
        assertEquals(List.of(), sorted(again).of(TOBY.uuid).folders);
        for (String op : List.of("delete", "save")) {
            assertEquals("friend.folder_not_found", again.refused(json("{'op':'friend.folder." + op + "','id':1}")));
        }
        assertEquals(2, Js.num(again.ok(json("{'op':'friend.folder.save','position':0,'color':0,'icon':''}")), "id", 0),
                "never the same again");
        TestLimits.set(api, "friends.folders.max", 1);
        assertEquals("friend.too_many_folders", again.refused(json("{'op':'friend.folder.save'}")));

        // it ends with the friendship, whoever ends it
        login(TOBY).ok(about("friend.remove", MAX));
        SocialServerTest.await(() -> sorted(again).of(TOBY.uuid).isEmpty(), "gone");
        assertTrue(last(again, "friend.meta").toString().contains("null"));
        restart();
        assertTrue(sorted(modern(MAX)).of(TOBY.uuid).isEmpty());
    }

    // ------------------------------------------------------------------ status

    /** The newest status of a friend this client was told. */
    private static JsonObject status(RawClient c, Profile p) {
        List<JsonObject> l = all(c, "presence").stream().filter(o -> p.uuid.equals(Js.str(o, "uuid", ""))).toList();
        return l.isEmpty() ? new JsonObject() : l.get(l.size() - 1);
    }

    @Test
    void afkAndTheStatusTextReachFriends() throws Exception {
        start();
        RawClient max = login(MAX);
        RawClient toby = modern(TOBY);
        RawClient old = login(TOBY);
        befriend(max, MAX, toby, TOBY);
        int before = all(old, "presence").size();
        long now = System.currentTimeMillis();
        max.ok(json("{'op':'status.text.set','text':' Baue  gerade ','emoji':'house','until':" + (now + 60_000) + "}"));
        SocialServerTest.await(() -> "Baue gerade".equals(Js.str(Js.obj(status(toby, MAX), "statusText"), "text", "")), "text");
        assertEquals("house", Js.str(Js.obj(Js.obj(last(max, "settings"), "settings"), "statusText"), "emoji", ""));
        max.ok(json("{'op':'presence.afk','afk':true}"));
        SocialServerTest.await(() -> Js.num(Js.obj(status(toby, MAX), "presence"), "afk", 0) >= now, "afk");
        SocialServerTest.await(() -> "away".equals(Js.str(Js.obj(status(old, MAX), "presence"), "mode", "")), "all older clients can show");
        assertEquals(before + 1, all(old, "presence").size(), "nothing about the text");
        max.ok(json("{'op':'presence.afk','afk':false}"));
        SocialServerTest.await(() -> Js.num(Js.obj(status(toby, MAX), "presence"), "afk", 0) == 0, "back");
        for (String bad : List.of("'text':'" + "x".repeat(81) + "','emoji':'','until':0", "'text':'x','emoji':'A B','until':0",
                "'text':'x','emoji':'','until':1", "'text':'x','emoji':'','until':-1")) {
            assertEquals("status.text_invalid", max.refused(json("{'op':'status.text.set'," + bad + "}")), bad);
        }
        restart();
        JsonObject friend = modern(TOBY).await("welcome").getAsJsonArray("friends").get(0).getAsJsonObject();
        assertEquals("Baue gerade", Js.str(Js.obj(friend, "statusText"), "text", ""), "also while max is offline");
        login(MAX).ok(json("{'op':'status.text.set','text':'','emoji':'','until':0}"));
    }

    @Test
    void lastSeenStandsStillWhileInvisible() throws Exception {
        start();
        RawClient max = login(MAX);
        RawClient toby = modern(TOBY);
        befriend(max, MAX, toby, TOBY);
        max.ok(json("{'op':'settings.set','presenceMode':'invisible'}"));
        SocialServerTest.await(() -> Js.num(status(toby, MAX), "lastSeen", 0) > 0, "last seen");
        JsonObject gone = status(toby, MAX);
        assertEquals("OFFLINE", Js.str(Js.obj(gone, "presence"), "state", ""));
        int told = all(toby, "presence").size();
        Thread.sleep(20);
        max.send(json("{'op':'presence','presence':{'state':'MULTIPLAYER','detail':'geheim.example'}}")); // gets no answer
        max.ok(json("{'op':'status.text.set','text':'Geheim','emoji':'','until':0}"));
        max.close();
        RawClient again = login(MAX);
        again.ok(json("{'op':'presence.afk','afk':true}"));
        JsonObject card = Js.obj(toby.ok(about("player.card", MAX)), "card");
        assertEquals(Js.num(gone, "lastSeen", 0), Js.num(card, "lastSeen", -1));
        assertFalse(card.toString().contains("Geheim"), card.toString());
        assertEquals(told, all(toby, "presence").size(), "nothing told");
        again.ok(json("{'op':'settings.set','presenceMode':'online'}"));
        SocialServerTest.await(() -> "Geheim".equals(Js.str(Js.obj(status(toby, MAX), "statusText"), "text", "")), "text now");
    }

    @Test
    void aNewNameOfAnInvisiblePlayerWaits() throws Exception {
        start();
        RawClient max = login(MAX);
        RawClient toby = login(TOBY);
        befriend(max, MAX, toby, TOBY);
        max.ok(json("{'op':'settings.set','presenceMode':'invisible'}"));
        max.close();
        int told = all(toby, "friends").size();
        Profile renamed = new Profile(MAX.uuid, "NewName");
        RawClient again = login(renamed);
        assertEquals("NewName", Js.str(Js.obj(again.await("welcome"), "self"), "name", ""), "the player knows it");
        assertEquals(MAX.name, Js.str(Js.obj(toby.ok(about("player.card", MAX)), "card"), "name", ""));
        assertEquals("friend.unknown_player", toby.refused(request(renamed)));
        assertEquals(told, all(toby, "friends").size());
        again.ok(json("{'op':'settings.set','presenceMode':'online'}"));
        awaitLast(toby, "friends", o -> o.toString().contains("NewName"));
    }

    @Test
    void readMarksOnlyReachWhoMaySeeThePlayer() throws Exception {
        start();
        RawClient max = login(MAX);
        RawClient toby = login(TOBY);
        befriend(max, MAX, toby, TOBY);
        String dm = Conv.dm(MAX.uuid, TOBY.uuid);
        send(toby, dm, "eins");
        send(toby, dm, "zwei");
        List<Long> ids = all(toby, "msg").stream().map(o -> Js.num(Js.obj(o, "message"), "id", 0)).toList();
        max.send(json("{'op':'msg.read','conv':'" + dm + "','id':" + ids.get(0) + "}"));
        awaitLast(toby, "conv", o -> Js.num(Js.obj(o, "info"), "othersRead", 0) == ids.get(0));
        max.ok(about("block", TOBY));
        max.send(json("{'op':'msg.read','conv':'" + dm + "','id':" + ids.get(1) + "}"));
        awaitLast(max, "conv", o -> Js.num(Js.obj(o, "info"), "lastRead", 0) == ids.get(1));
        toby.ok(json("{'op':'conv.mute','conv':'" + dm + "','muted':true}"));
        assertEquals(ids.get(0), Js.num(Js.obj(last(toby, "conv"), "info"), "othersRead", 0), "would tell that max is there");
        restart();
        toby = login(TOBY);
        JsonElement conv = toby.await("welcome").getAsJsonArray("conversations").get(0);
        assertEquals(ids.get(0), Js.num(conv.getAsJsonObject(), "othersRead", 0));
        max = login(MAX);
        max.ok(about("unblock", TOBY));
        befriend(max, MAX, toby, TOBY);
        awaitLast(toby, "conv", o -> Js.num(Js.obj(o, "info"), "othersRead", 0) == ids.get(1));
    }

    /** Writes into a group and lets max read it; the id of the message. */
    private long readByMax(RawClient writer, RawClient max, String conv, String text) throws Exception {
        send(writer, conv, text);
        long id = Js.num(Js.obj(awaitLast(max, "msg", o -> text.equals(Js.str(Js.obj(o, "message"), "text", ""))), "message"), "id", 0);
        max.send(json("{'op':'msg.read','conv':'" + conv + "','id':" + id + "}"));
        awaitLast(max, "conv", o -> Js.num(Js.obj(o, "info"), "lastRead", 0) == id);
        return id;
    }

    private static long othersRead(RawClient c, String conv) throws Exception {
        c.ok(json("{'op':'conv.mute','conv':'" + conv + "','muted':false}"));
        return Js.num(Js.obj(last(c, "conv"), "info"), "othersRead", 0);
    }

    /** Everybody goes on seeing what they saw when the player disappeared for them: a mark that goes back would tell as well. */
    @Test
    void readMarksInAGroupNeverGoBack() throws Exception {
        start();
        RawClient max = login(MAX);
        RawClient toby = login(TOBY);
        befriend(max, MAX, toby, TOBY);
        String id = Js.str(max.ok(json("{'op':'group.create','name':'Gruppe'}")), "id", "");
        max.ok(json("{'op':'group.add','id':'" + id + "','uuid':'" + TOBY.uuid + "'}"));
        String conv = Conv.group(id);
        long first = readByMax(toby, max, conv, "eins");
        awaitLast(toby, "conv", o -> Js.num(Js.obj(o, "info"), "othersRead", 0) == first);
        max.ok(about("block", TOBY));
        assertEquals(first, othersRead(toby, conv), "a block changes nothing");
        readByMax(toby, max, conv, "zwei");
        assertEquals(first, othersRead(toby, conv));
        restart();
        max = login(MAX);
        toby = login(TOBY);
        assertEquals(first, othersRead(toby, conv), "after a restart");
        max.ok(json("{'op':'settings.set','presenceMode':'invisible'}"));
        max.ok(about("unblock", TOBY));
        long third = readByMax(toby, max, conv, "drei");
        assertEquals(first, othersRead(toby, conv), "now for another reason");
        max.ok(json("{'op':'settings.set','presenceMode':'online'}"));
        awaitLast(toby, "conv", o -> Js.num(Js.obj(o, "info"), "othersRead", 0) == third);
    }

    /** The old mark a blocked member sees is no reason for the others to see an old one as well. */
    @Test
    void eachMemberKeepsTheirOwnReadMark() throws Exception {
        start();
        RawClient max = login(MAX);
        RawClient toby = login(TOBY);
        RawClient sarah = login(SARAH);
        befriend(max, MAX, toby, TOBY);
        befriend(max, MAX, sarah, SARAH);
        String id = Js.str(max.ok(json("{'op':'group.create','name':'Gruppe'}")), "id", "");
        for (Profile p : List.of(TOBY, SARAH)) {
            max.ok(json("{'op':'group.add','id':'" + id + "','uuid':'" + p.uuid + "'}"));
        }
        String conv = Conv.group(id);
        max.ok(about("block", TOBY));
        long first = readByMax(sarah, max, conv, "eins"); // toby sees that sarah read it, who wrote it
        awaitLast(sarah, "conv", o -> Js.num(Js.obj(o, "info"), "othersRead", 0) == first);
        max.ok(json("{'op':'settings.set','presenceMode':'invisible'}"));
        assertEquals(first, othersRead(sarah, conv), "what she saw before");
        long second = readByMax(sarah, max, conv, "zwei");
        assertEquals(first, othersRead(sarah, conv));
        restart();
        max = login(MAX);
        sarah = login(SARAH);
        toby = login(TOBY);
        assertEquals(first, othersRead(sarah, conv), "after a restart");
        max.ok(json("{'op':'settings.set','presenceMode':'online'}"));
        awaitLast(sarah, "conv", o -> Js.num(Js.obj(o, "info"), "othersRead", 0) == second);
        long third = readByMax(toby, max, conv, "drei");
        assertTrue(othersRead(toby, conv) < third, "still blocked");
        assertEquals(third, othersRead(sarah, conv));
    }

    /** Friends hear that the text of a muted player goes, but not what else an invisible one changed before. */
    @Test
    void aMuteTellsOnlyOfTheText() throws Exception {
        start();
        login(MOD);
        rank(MOD, "team");
        RawClient max = modern(MAX);
        RawClient toby = modern(TOBY);
        befriend(max, MAX, toby, TOBY);
        max.ok(json("{'op':'status.text.set','text':'Baut','emoji':'','until':0}"));
        max.ok(json("{'op':'settings.set','presenceMode':'invisible'}"));
        max.ok(json("{'op':'privacy.set','key':'last_seen','level':'nobody'}"));
        awaitLast(toby, "presence", o -> Js.obj(o, "statusText") != null && Js.num(o, "lastSeen", 0) > 0);
        api.sanction(MOD.uuid, MAX.uuid, "mute", "x", 0);
        JsonObject told = awaitLast(toby, "presence", o -> o.has("statusText") && o.get("statusText").isJsonNull());
        assertFalse(told.has("lastSeen"), told.toString());
        assertEquals("OFFLINE", Js.str(Js.obj(told, "presence"), "state", ""));
    }

    // ------------------------------------------------------------------ moderation

    private static String report(Profile p, String reason) {
        return json("{'op':'report','uuid':'" + p.uuid + "','reason':'" + reason + "','text':'Zeile 1\\nZeile 2'}");
    }

    private List<Long> reports(Profile by, boolean open) throws Exception {
        return Js.list(api.reports(by.uuid, open, Long.MAX_VALUE), "reports", r -> Js.num(r, "id", 0));
    }

    @Test
    void moderatorsSeeOnlyWhatTheyMayActOn() throws Exception {
        start();
        Profile founder = new Profile("5".repeat(32), "Founder");
        Profile second = new Profile("6".repeat(32), "SecondMod");
        RawClient max = login(MAX);
        login(TOBY);
        login(MOD);
        login(founder);
        login(second);
        rank(MOD, "team");
        rank(second, "team");
        rank(founder, "founder");
        long toby = Js.num(max.ok(report(TOBY, "spam")), "id", 0);
        long mod = Js.num(max.ok(report(MOD, "insult")), "id", 0);
        assertEquals("report.already_open", max.refused(report(TOBY, "name")));
        assertEquals("report.self", max.refused(report(MAX, "name")));
        assertEquals("report.invalid", max.refused(report(SARAH, "boring")));
        assertEquals("player.unknown", max.refused(report(SARAH, "name")));
        restart(); // the ranks are read at the start
        assertEquals(List.of(toby), reports(MOD, true), "nothing about oneself");
        assertEquals(List.of(toby), reports(second, true), "nor about one of the same rank");
        assertEquals(List.of(mod, toby), reports(founder, true));
        assertNull(api.closeReport(MOD.uuid, mod, "nichts gewesen"));
        assertNull(api.closeReport(second.uuid, mod, "nichts gewesen"));
        refused("not_allowed", () -> api.closeReport(MAX.uuid, toby, ""));
        refused("not_allowed", () -> api.reports(MAX.uuid, true, Long.MAX_VALUE));
        JsonObject closed = api.closeReport(MOD.uuid, toby, "Verwarnt");
        assertEquals("closed", Js.str(closed, "status", ""));
        assertEquals("Zeile 1\nZeile 2", Js.str(closed, "text", ""));
        assertEquals(MOD.uuid, Js.str(Js.obj(closed, "closedBy"), "uuid", ""));
        assertNull(api.closeReport(MOD.uuid, toby, "noch einmal"));
        assertEquals(List.of(), reports(MOD, true));
        assertEquals(List.of(toby), reports(MOD, false));
        assertFalse(api.export(MOD.uuid).toString().contains(TOBY.uuid), "whom a moderator looked into is not theirs");

        // the right counts at the moment it is used, not when somebody looked at it
        rank(MOD, "user");
        assertThrows(Hub.Refusal.class, () -> api.sanction(MOD.uuid, TOBY.uuid, "warning", "x", 0));
        refused("not_allowed", () -> api.closeReport(MOD.uuid, mod, ""));
    }
}
