package dev.lumora.social.server;

import com.google.gson.JsonObject;
import dev.lumora.social.Js;
import dev.lumora.social.Rules;
import dev.lumora.social.model.Notice;
import dev.lumora.social.model.Privacy.Key;
import dev.lumora.social.model.Profile;
import dev.lumora.social.model.ProfileCard;
import dev.lumora.social.model.ProfileInfo;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Profiles, the time in worlds and the history of notifications; {@link ProfilesPgTest} runs the same with PostgreSQL. */
class ProfilesTest extends ServerFixture {
    private static final String PROFILE = "{'op':'profile.set','about':'Ich baue gern','color':9133302,'banner':'waves',"
            + "'links':[{'service':'discord','name':'max.99'},{'service':'github','name':'max'}],'servers':['mc.example.net','play.example.org:25570']}";
    private final List<TestPlayer> players = new ArrayList<>();

    @AfterEach
    void leave() {
        players.forEach(TestPlayer::close);
        players.clear();
    }

    private TestPlayer join(Profile p) throws IOException {
        TestPlayer t = TestPlayer.login(server.port(), p);
        players.add(t);
        return t;
    }

    @Override
    void start() throws Exception {
        super.start();
        TestLimits.raise(server.hub());
    }

    @Override
    void restart() throws Exception {
        leave();
        super.restart();
    }

    private static void play(TestPlayer p, String server) throws IOException {
        p.ok("{'op':'presence','presence':{'state':'" + (server.isEmpty() ? "SINGLEPLAYER" : "MULTIPLAYER") + "','detail':'" + server
                + "','version':'26.1.2'}}");
    }

    private static void level(TestPlayer p, Key key, String level) throws IOException {
        p.ok("{'op':'privacy.set','key':'" + key.id + "','level':'" + level + "'}");
    }

    private static void mode(TestPlayer p, String mode) throws IOException {
        p.ok("{'op':'settings.set','presenceMode':'" + mode + "'}");
    }

    private Hub hub() {
        return ((SocialAdmin) api).hub;
    }

    private void minutes(int n) {
        synchronized (hub()) {
            for (int i = 0; i < n; i++) {
                hub().profiles.minute();
            }
            hub().profiles.store();
        }
    }

    private static ProfileCard profile(TestPlayer by, Profile of) throws IOException {
        return ProfileCard.read(Js.obj(by.card(of), "profile"));
    }

    private static ProfileInfo own(TestPlayer p) throws IOException {
        p.wire.sync();
        List<JsonObject> l = p.all("profile");
        return ProfileInfo.read(Js.obj(l.get(l.size() - 1), "profile"));
    }

    private static List<Notice> notices(TestPlayer p) throws IOException {
        p.wire.sync();
        List<JsonObject> l = p.all("notices");
        return l.isEmpty() ? List.of() : Notice.list(l.get(l.size() - 1));
    }

    private static List<String> kinds(TestPlayer p) throws IOException {
        return notices(p).stream().map(n -> n.kind().id + " " + n.player().name + (n.read() ? " read" : "")).toList();
    }

    // ------------------------------------------------------------------ what the player writes

    @Test
    void aProfileIsKeptAndShownToFriends() throws Exception {
        start();
        TestPlayer max = join(MAX);
        TestPlayer second = join(MAX);
        TestPlayer toby = join(TOBY);
        TestPlayer sarah = join(SARAH);
        TestPlayer.befriend(max, toby);
        max.ok(PROFILE);
        second.wire.sync();
        assertEquals("Ich baue gern", own(second).about(), "the other computer knows it at once");
        restart();
        max = join(MAX);
        toby = join(TOBY);
        sarah = join(SARAH);
        ProfileInfo p = own(max);
        assertEquals(List.of("mc.example.net", "play.example.org:25570"), p.servers());
        assertEquals("[discord max.99, github max]", p.links().stream().map(l -> l.service().id + " " + l.name()).toList().toString());
        ProfileCard seen = profile(toby, MAX);
        assertEquals(new ProfileInfo(p.about(), p.color(), p.banner(), p.links(), p.servers(), List.of(), true), seen.info());
        assertTrue(seen.joined() > 0);
        ProfileCard stranger = profile(sarah, MAX);
        assertEquals(new ProfileInfo("", p.color(), p.banner(), List.of(), List.of(), List.of(), true), stranger.info(), "only colors");
        assertEquals(0, stranger.joined());
        // less, and in another order
        max.ok("{'op':'profile.set','about':'','color':0,'banner':'plain','links':[{'service':'github','name':'other'}],"
                + "'servers':['play.example.org:25570']}");
        restart();
        max = join(MAX);
        assertEquals("other", own(max).links().get(0).name());
        assertEquals(List.of("play.example.org:25570"), own(max).servers());
        max.ok("{'op':'profile.set'}");
        restart();
        assertTrue(own(join(MAX)).isEmpty());
    }

    @Test
    void whatIsWrongIsRefusedAndNotCut() throws Exception {
        start();
        TestPlayer max = join(MAX);
        max.ok(PROFILE);
        assertEquals("ok", max.code("{'op':'profile.set','about':'" + "ü".repeat(Rules.PROFILE_ABOUT_MAX) + "'}"));
        assertEquals("profile.about_too_long", max.code("{'op':'profile.set','about':'" + "ü".repeat(Rules.PROFILE_ABOUT_MAX + 1) + "'}"));
        for (String link : List.of("{'service':'github','name':'a/b'}", "{'service':'homepage','name':'x'}", "{'service':'x'}", "7", "{}")) {
            assertEquals("profile.link_invalid", max.code("{'op':'profile.set','links':[" + link + "]}"), link);
        }
        for (String address : List.of("'https://evil.example'", "'a b.example'", "'localhost'", "7", "{}")) {
            assertEquals("profile.server_invalid", max.code("{'op':'profile.set','servers':[" + address + "]}"), address);
        }
        assertEquals("profile.too_many_servers", max.code("{'op':'profile.set','servers':['a.example','b.example','c.example','d.example']}"));
        assertEquals("settings.invalid", max.code("{'op':'profile.count','on':'no'}"));
        assertEquals(Rules.PROFILE_ABOUT_MAX, own(max).about().length(), "a refusal changes nothing");
    }

    @Test
    void whoeverIsMutedCanOnlyTakeAway() throws Exception {
        start();
        TestPlayer max = join(MAX);
        join(MOD);
        rank(MOD, "team");
        max.ok(PROFILE);
        api.sanction(MOD.uuid, MAX.uuid, "mute", "Beleidigung", 0);
        assertEquals("account.muted", max.code(PROFILE.replace("Ich baue gern", "Etwas anderes")));
        assertEquals("account.muted", max.code(PROFILE.replace("max.99", "somebody")));
        max.ok(PROFILE.replace("Ich baue gern", ""));
        max.ok("{'op':'profile.set','color':0}");
        assertTrue(own(max).isEmpty());
    }

    @Test
    void theModerationLooksAndTakesAway() throws Exception {
        start();
        TestPlayer max = join(MAX);
        TestPlayer toby = join(TOBY);
        join(MOD);
        max.ok(PROFILE);
        toby.ok("{'op':'report','uuid':'" + MAX.uuid + "','reason':'profile','text':'Werbung'}");
        refused("not_allowed", () -> api.profile(MOD.uuid, MAX.uuid));
        rank(MOD, "team");
        SocialServerTest.await(() -> {
            try {
                hub().accounts.load();
            } catch (IOException e) {
                throw new AssertionError(e);
            }
            return hub().accounts.allowed(MOD.uuid, AccountApi.MODERATE);
        }, "the rank");
        assertEquals("Ich baue gern", Js.str(Js.obj(api.profile(MOD.uuid, MAX.uuid), "profile"), "about", ""));
        assertTrue(api.reports(MOD.uuid, true, Long.MAX_VALUE).toString().contains("\"profile\""));
        assertTrue(api.clearProfile(MOD.uuid, MAX.uuid));
        assertFalse(api.clearProfile(MOD.uuid, MAX.uuid), "nothing left");
        assertEquals("profile.cleared", Js.str(max.await("notice", o -> true), "code", ""));
        assertEquals("", own(max).about());
        assertEquals(9133302, own(max).color(), "colors harm nobody");
        assertFalse(api.export(MAX.uuid).toString().contains(MOD.uuid), "who did it is not told");
        refused("sanction.self", () -> api.clearProfile(MOD.uuid, MOD.uuid));
    }

    /** Somebody who is offline could not change a profile, so others see the old one until the player is visible again. */
    @Test
    void whatAnInvisiblePlayerWritesIsShownLater() throws Exception {
        start();
        TestPlayer max = join(MAX);
        TestPlayer toby = join(TOBY);
        TestPlayer.befriend(max, toby);
        max.ok(PROFILE);
        mode(max, "invisible");
        max.ok(PROFILE.replace("Ich baue gern", "Heimlich"));
        max.ok("{'op':'profile.set','about':'Noch heimlicher'}");
        assertEquals("Ich baue gern", profile(toby, MAX).info().about());
        assertEquals("Noch heimlicher", profile(max, MAX).info().about());
        restart();
        max = join(MAX);
        toby = join(TOBY);
        assertEquals("Ich baue gern", profile(toby, MAX).info().about());
        assertEquals(2, profile(toby, MAX).info().links().size());
        assertEquals("Noch heimlicher", own(max).about());
        mode(max, "online");
        assertEquals("Noch heimlicher", profile(toby, MAX).info().about());
        assertEquals(List.of(), profile(toby, MAX).info().links());
        restart();
        assertEquals("Noch heimlicher", profile(join(TOBY), MAX).info().about());
    }

    // ------------------------------------------------------------------ who sees what

    @Test
    void aBlockChangesNothingThatIsPublic() throws Exception {
        start();
        TestPlayer max = join(MAX);
        TestPlayer toby = join(TOBY);
        TestPlayer sarah = join(SARAH);
        max.ok(PROFILE);
        for (Key k : Key.OF_PROFILE) {
            level(max, k, "everyone");
        }
        level(max, Key.LINKS, "nobody");
        max.ok("{'op':'privacy.exception','uuid':'" + TOBY.uuid + "','key':'links','allow':true}");
        assertEquals(2, profile(toby, MAX).info().links().size());
        max.ok("{'op':'block','uuid':'" + TOBY.uuid + "'}");
        assertEquals(Js.obj(sarah.card(MAX), "profile"), Js.obj(toby.card(MAX), "profile"), "the same as any stranger");
        assertEquals(List.of(), profile(toby, MAX).info().links(), "what was allowed to him alone is over");
        level(max, Key.PROFILE, "nobody");
        assertNull(profile(sarah, MAX), "no account, no profile");
    }

    @Test
    void theTimeIsForNobodyElseUntilThePlayerSaysSo() throws Exception {
        start();
        TestPlayer max = join(MAX);
        TestPlayer toby = join(TOBY);
        TestPlayer.befriend(max, toby);
        minutes(5);
        assertEquals(-1, profile(max, MAX).total(), "a menu is no world");
        play(max, "");
        minutes(3);
        play(max, "mc.example.net");
        minutes(4);
        max.ok("{'op':'presence.afk','afk':true}");
        minutes(10);
        max.ok("{'op':'presence.afk','afk':false}");
        minutes(1);
        ProfileCard own = profile(max, MAX);
        assertEquals(8, own.total());
        assertEquals(5, own.stats().multiplayer());
        assertEquals(1, own.stats().sessions());
        assertEquals(8, own.stats().longest());
        assertEquals(-1, profile(toby, MAX).total());
        assertNull(profile(toby, MAX).stats());
        level(max, Key.PLAYTIME, "friends");
        assertEquals(8, profile(toby, MAX).total());
        assertNull(profile(toby, MAX).stats(), "has a setting of its own");
        level(max, Key.STATS, "friends");
        assertEquals(1, profile(toby, MAX).stats().sessions());
        for (Key needed : List.of(Key.ONLINE, Key.ACTIVITY)) { // the number grows only while the player is there
            level(max, needed, "nobody");
            assertEquals(-1, profile(toby, MAX).total(), needed.id);
            assertNull(profile(toby, MAX).stats(), needed.id);
            level(max, needed, "friends");
        }
        assertEquals(8, profile(toby, MAX).total());
    }

    @Test
    void timeSpentInvisibleIsOnlyInTheOwnNumber() throws Exception {
        start();
        TestPlayer max = join(MAX);
        TestPlayer toby = join(TOBY);
        TestPlayer.befriend(max, toby);
        level(max, Key.PLAYTIME, "friends");
        level(max, Key.STATS, "friends");
        play(max, "mc.example.net");
        play(toby, "mc.example.net");
        minutes(2);
        mode(max, "invisible");
        minutes(30);
        assertEquals(2, profile(toby, MAX).total());
        assertEquals(2, profile(toby, MAX).together());
        assertEquals(0, profile(toby, MAX).playing());
        mode(max, "online");
        minutes(1);
        restart();
        max = join(MAX);
        toby = join(TOBY);
        assertEquals(33, profile(max, MAX).total());
        assertEquals(3, profile(toby, MAX).total());
        assertEquals(2, profile(toby, MAX).stats().longest(), "a time without a gap would tell");
        assertEquals(3, profile(toby, MAX).together());
    }

    /** Since when somebody plays must not reach back into the time nobody could see them. */
    @Test
    void thePresentSessionBeginsWhenThePlayerCanBeSeen() throws Exception {
        start();
        TestPlayer max = join(MAX);
        TestPlayer toby = join(TOBY);
        TestPlayer.befriend(max, toby);
        long came = profile(toby, MAX).playing();
        assertTrue(came > 0);
        mode(max, "invisible");
        assertEquals(0, profile(toby, MAX).playing());
        long before = System.currentTimeMillis();
        SocialServerTest.await(() -> System.currentTimeMillis() > before + 5, "a later time");
        mode(max, "online");
        assertTrue(profile(toby, MAX).playing() > before, "not since " + came);
        assertEquals(came, profile(max, MAX).playing(), 1000, "the player knows it all");
        level(max, Key.ACTIVITY, "nobody");
        assertEquals(0, profile(toby, MAX).playing());
    }

    @Test
    void timeTogetherNeedsBothToSeeEachOther() throws Exception {
        start();
        TestPlayer max = join(MAX);
        TestPlayer toby = join(TOBY);
        TestPlayer sarah = join(SARAH);
        TestPlayer.befriend(max, toby);
        play(max, "mc.example.net");
        play(sarah, "mc.example.net");
        play(toby, "play.example.org");
        minutes(1);
        play(toby, "MC.example.net");
        minutes(2);
        level(toby, Key.SERVER, "nobody");
        minutes(4);
        level(toby, Key.SERVER, "friends");
        minutes(1);
        assertEquals(3, profile(max, TOBY).together());
        assertEquals(3, profile(toby, MAX).together());
        assertEquals(0, profile(max, SARAH).together(), "no friends");
        max.ok("{'op':'friend.remove','uuid':'" + TOBY.uuid + "'}");
        TestPlayer.befriend(max, toby);
        assertEquals(0, profile(max, TOBY).together(), "it ended with the friendship");
    }

    @Test
    void whoeverDoesNotWantToBeCountedIsForgotten() throws Exception {
        start();
        TestPlayer max = join(MAX);
        TestPlayer toby = join(TOBY);
        TestPlayer.befriend(max, toby);
        play(max, "mc.example.net");
        play(toby, "mc.example.net");
        minutes(5);
        max.ok("{'op':'profile.count','on':false}");
        assertFalse(own(max).count());
        minutes(5);
        for (int i = 0; i < 2; i++) {
            assertEquals(-1, profile(max, MAX).total());
            assertEquals(0, profile(toby, MAX).together());
            restart();
            max = join(MAX);
            toby = join(TOBY);
        }
        assertEquals(10, profile(toby, TOBY).total());
        assertFalse(own(max).count());
    }

    // ------------------------------------------------------------------ the history

    @Test
    void whatHappenedIsStillThereLater() throws Exception {
        start();
        TestPlayer max = join(MAX);
        join(TOBY).close();
        max.ok("{'op':'friend.request','name':'" + TOBY.name + "'}");
        restart();
        TestPlayer toby = join(TOBY);
        max = join(MAX);
        assertEquals(List.of("friend_request " + MAX.name), kinds(toby));
        toby.ok("{'op':'friend.accept','uuid':'" + MAX.uuid + "'}");
        assertEquals(List.of("friend_request " + MAX.name + " read"), kinds(toby));
        assertEquals(List.of("friend_accepted " + TOBY.name), kinds(max));
        toby.ok("{'op':'party.invite','uuid':'" + MAX.uuid + "'}");
        assertEquals(List.of("party_invite " + TOBY.name, "friend_accepted " + TOBY.name), kinds(max), "newest first");
        restart();
        max = join(MAX);
        List<Notice> l = notices(max);
        assertEquals(2, l.size());
        assertTrue(l.get(0).id() > l.get(1).id());
        max.ok("{'op':'notify.read','ids':[" + l.get(1).id() + "]}");
        assertEquals(List.of("party_invite " + TOBY.name, "friend_accepted " + TOBY.name + " read"), kinds(max));
        max.ok("{'op':'notify.delete','ids':[" + l.get(1).id() + "]}");
        max.ok("{'op':'notify.read','all':true}");
        assertEquals(List.of("party_invite " + TOBY.name + " read"), kinds(max));
        for (String bad : List.of("{'op':'notify.read'}", "{'op':'notify.delete','ids':[]}", "{'op':'notify.delete','all':'yes'}",
                "{'op':'notify.delete','ids':['x']}", "{'op':'notify.read','ids':[1E+999999999,-1E-999999999,-Infinity]}")) {
            assertEquals("notify.invalid", max.code(bad), bad);
        }
        max.ok("{'op':'notify.delete','all':true}");
        restart();
        assertEquals(List.of(), kinds(join(MAX)));
    }

    /** What is taken back was never there, and a block looks like the end of a friendship. */
    @Test
    void theHistoryTellsNothingItMustNot() throws Exception {
        start();
        TestPlayer max = join(MAX);
        TestPlayer toby = join(TOBY);
        TestPlayer sarah = join(SARAH);
        max.ok("{'op':'friend.request','name':'" + TOBY.name + "'}");
        max.ok("{'op':'friend.decline','uuid':'" + TOBY.uuid + "'}");
        assertEquals(List.of(), kinds(toby), "withdrawn");
        max.ok("{'op':'friend.request','name':'" + TOBY.name + "'}");
        max.ok("{'op':'block','uuid':'" + TOBY.uuid + "'}");
        assertEquals(List.of(), kinds(toby), "blocked before an answer");
        max.ok("{'op':'unblock','uuid':'" + TOBY.uuid + "'}");

        TestPlayer.befriend(max, toby);
        TestPlayer.befriend(max, sarah);
        toby.ok("{'op':'notify.delete','all':true}");
        sarah.ok("{'op':'notify.delete','all':true}");
        max.ok("{'op':'friend.remove','uuid':'" + TOBY.uuid + "'}");
        max.ok("{'op':'block','uuid':'" + SARAH.uuid + "'}");
        assertEquals(List.of("friend_removed " + MAX.name), kinds(toby));
        assertEquals(kinds(toby), kinds(sarah), "nobody learns of the block");
        assertEquals(List.of("friend_accepted " + TOBY.name), kinds(max), "nothing of whom I blocked");
        // coming, going and what friends do is not kept anywhere
        mode(max, "busy");
        play(max, "mc.example.net");
        assertFalse(api.export(TOBY.uuid).toString().contains("mc.example.net"));
        assertEquals(1, kinds(toby).size());
    }

    @Test
    void theHistoryDoesNotGrowForEver() throws Exception {
        start();
        TestPlayer max = join(MAX);
        join(TOBY);
        synchronized (hub()) {
            List<State.Note> l = new ArrayList<>();
            long old = System.currentTimeMillis() - NotificationService.KEPT_MS;
            l.add(new State.Note(old - 1000, Notice.Kind.PARTY_INVITE, TOBY.uuid, false));
            for (int i = 1; i < Rules.NOTICES_MAX; i++) {
                l.add(new State.Note(old + 600_000 + i, Notice.Kind.GROUP_INVITE, TOBY.uuid, false));
            }
            hub().state.notes(MAX.uuid, l);
            hub().notices.prune();
            assertEquals(Rules.NOTICES_MAX - 1, hub().state.notesOf(MAX.uuid).size(), "older than 90 days");
            hub().state.notes(MAX.uuid, l);
            hub().notices.add(MAX.uuid, Notice.Kind.FRIEND_REMOVED, TOBY.uuid);
        }
        assertEquals(Rules.NOTICES_MAX, notices(max).size());
        assertEquals("friend_removed " + TOBY.name, kinds(max).get(0));
        restart();
        assertEquals(Rules.NOTICES_MAX, notices(join(MAX)).size());
    }

    // ------------------------------------------------------------------ the rest

    @Test
    void theExportHasEverythingAndTheDeletionLeavesNothing() throws Exception {
        start();
        TestPlayer max = join(MAX);
        TestPlayer toby = join(TOBY);
        TestPlayer.befriend(max, toby);
        max.ok(PROFILE);
        play(max, "mc.example.net");
        play(toby, "mc.example.net");
        minutes(3);
        JsonObject o = api.export(MAX.uuid);
        JsonObject p = Js.obj(o, "profile");
        assertNotNull(p, o.toString());
        assertEquals("Ich baue gern", Js.str(p, "about", ""));
        assertEquals(3, Js.num(Js.obj(p, "playtime"), "total", 0));
        assertEquals(TOBY.uuid, Js.list(p, "playedWith", x -> Js.str(x, "uuid", "")).get(0));
        assertEquals(1, o.getAsJsonArray("notifications").size());
        assertEquals(1, notices(toby).size());

        long grace = DeletionService.graceMs;
        DeletionService.graceMs = 0;
        try {
            api.requestDeletion(MAX.uuid);
            SocialServerTest.await(() -> api.me(MAX.uuid) == null, "the deletion");
        } finally {
            DeletionService.graceMs = grace;
        }
        assertEquals(List.of(), kinds(toby), "the entry about the account went with it");
        restart();
        toby = join(TOBY);
        assertEquals(List.of(), kinds(toby));
        assertEquals(3, profile(toby, TOBY).total());
        assertFalse(api.export(TOBY.uuid).toString().contains(MAX.uuid));
        max = join(MAX);
        assertTrue(own(max).isEmpty());
        assertEquals(-1, profile(max, MAX).total());
    }

    /** Clients from before hear nothing of all this and cannot ask for it. */
    @Test
    void olderClientsNoticeNothing() throws Exception {
        start();
        TestPlayer old = TestPlayer.login(server.port(), MAX, "game", List.of());
        players.add(old);
        TestPlayer toby = join(TOBY);
        toby.ok("{'op':'friend.request','name':'" + MAX.name + "'}");
        old.wire.sync();
        assertEquals(List.of(), old.all("notices"));
        assertEquals(List.of(), old.all("profile"));
        assertFalse(old.card(TOBY).has("profile"));
        assertEquals("request.unknown", old.code("{'op':'profile.set'}"));
        assertEquals("request.unknown", old.code("{'op':'notify.read','all':true}"));
    }
}
