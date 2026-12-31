package dev.lumora.social.server;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.lumora.social.Js;
import dev.lumora.social.Rules;
import dev.lumora.social.model.Activity;
import dev.lumora.social.model.Discover;
import dev.lumora.social.model.Notice;
import dev.lumora.social.model.PlayTime;
import dev.lumora.social.model.PlayerCard;
import dev.lumora.social.model.Privacy.Key;
import dev.lumora.social.model.Profile;
import dev.lumora.social.model.ProfileCard;
import dev.lumora.social.model.ProfileInfo;
import dev.lumora.social.model.Rank;
import dev.lumora.social.model.Suggestion;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Finding and following players, activities and what friends share; {@link DiscoverPgTest} runs the same with PostgreSQL. */
class DiscoverTest extends ServerFixture {
    private static final String ALL_KINDS = "{'op':'discover.set','feed':['rank','cosmetic','server','milestone']}";
    private static final String NOBODY = "9".repeat(32);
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

    private Hub hub() {
        return ((SocialAdmin) api).hub;
    }

    private static void level(TestPlayer p, Key key, String level) throws IOException {
        p.ok("{'op':'privacy.set','key':'" + key.id + "','level':'" + level + "'}");
    }

    private static void mode(TestPlayer p, String mode) throws IOException {
        p.ok("{'op':'settings.set','presenceMode':'" + mode + "'}");
    }

    private static void play(TestPlayer p, String server) throws IOException {
        p.ok("{'op':'presence','presence':{'state':'" + (server.isEmpty() ? "MENU" : "MULTIPLAYER") + "','detail':'" + server
                + "','version':'26.1.2'}}");
    }

    private static void wear(TestPlayer p, String scope, String... ids) throws IOException {
        p.ok("{'op':'cosmetics.set','loadout':[" + String.join(",", List.of(ids).stream().map(i -> "{'id':'" + i + "'}").toList())
                + "],'scope':'" + scope + "'}");
    }

    private static String to(String op, Profile p) {
        return "{'op':'" + op + "','uuid':'" + p.uuid + "'}";
    }

    private void minutes(int n) {
        synchronized (hub()) {
            for (int i = 0; i < n; i++) {
                hub().profiles.minute();
            }
            hub().profiles.store();
        }
    }

    private static String found(TestPlayer by, String asked) throws IOException {
        JsonObject p = Js.obj(by.ok("{'op':'player.find','q':'" + asked + "'}"), "player");
        return p == null ? null : Js.str(p, "name", "");
    }

    private static List<Suggestion> suggestions(TestPlayer p) throws IOException {
        return Js.list(p.ok("{'op':'discover.list'}"), "players", Suggestion::read);
    }

    private static List<String> suggested(TestPlayer p) throws IOException {
        return suggestions(p).stream().map(s -> s.player().name).toList();
    }

    private static Discover own(TestPlayer p) throws IOException {
        p.wire.sync();
        List<JsonObject> l = p.all("discover");
        return Discover.read(l.get(l.size() - 1));
    }

    private static List<String> names(List<Profile> l) {
        return l.stream().map(p -> p.name).toList();
    }

    private static List<String> feed(TestPlayer p) throws IOException {
        return Js.list(p.ok("{'op':'feed.list'}"), "list", Activity::read).stream()
                .map(a -> a.player().name + " " + a.kind().id + " " + a.detail()).toList();
    }

    private static PlayerCard.Follow follow(TestPlayer by, Profile of) throws IOException {
        return PlayerCard.read(by.card(of)).follow;
    }

    private static ProfileCard profile(TestPlayer by, Profile of) throws IOException {
        return ProfileCard.read(Js.obj(by.card(of), "profile"));
    }

    private static List<String> notices(TestPlayer p) throws IOException {
        p.wire.sync();
        List<JsonObject> l = p.all("notices");
        return l.isEmpty() ? List.of() : Notice.list(l.get(l.size() - 1)).stream().map(n -> n.kind().id + " " + n.player().name).toList();
    }

    // ------------------------------------------------------------------ nothing by itself

    @Test
    void everythingIsOffUntilThePlayerSwitchesItOn() throws Exception {
        start();
        TestPlayer max = join(MAX);
        TestPlayer toby = join(TOBY);
        TestPlayer sarah = join(SARAH);
        TestPlayer.befriend(max, toby);
        assertEquals(new Discover(Set.of(), false, false, List.of(), List.of(), 0), own(max));
        wear(max, "all", "crown");
        play(max, "mc.example.net");
        play(toby, "mc.example.net");
        minutes(700);
        assertEquals(List.of(), feed(max));
        assertEquals(List.of(), feed(toby));
        assertEquals(List.of(), suggested(sarah));
        assertEquals("follow.not_accepting", sarah.code(to("follow.add", MAX)));
        assertFalse(follow(sarah, MAX).offered());
        assertNull(profile(toby, MAX).friendship());
        assertEquals(List.of(), profile(toby, MAX).shared());
        synchronized (hub()) {
            assertTrue(hub().state.deeds.isEmpty() && hub().state.worn.isEmpty() && hub().state.sharedServers.isEmpty(), "nothing is kept");
        }
    }

    // ------------------------------------------------------------------ finding players

    @Test
    void aPlayerIsFoundByNameUuidAndLinkButOnlyIfAllowed() throws Exception {
        start();
        TestPlayer max = join(MAX);
        TestPlayer toby = join(TOBY);
        TestPlayer sarah = join(SARAH);
        String dashed = MAX.uuid.replaceFirst("(.{8})(.{4})(.{4})(.{4})(.{12})", "$1-$2-$3-$4-$5");
        List<String> ways = List.of(MAX.name, MAX.name.toUpperCase(java.util.Locale.ROOT), "  " + MAX.name + " ", MAX.uuid, dashed,
                "lumora:player/" + MAX.uuid);
        for (String way : ways) {
            assertEquals(MAX.name, found(toby, way), way);
        }
        for (String way : List.of("", MAX.name.substring(0, MAX.name.length() - 1), "%", NOBODY, "lumora:player/" + NOBODY)) {
            assertNull(found(toby, way), way);
        }
        TestPlayer.befriend(max, sarah);
        for (Key key : List.of(Key.SEARCH, Key.PROFILE)) {
            level(max, key, "nobody");
            for (String way : ways) {
                assertNull(found(toby, way), key + " " + way);
                assertEquals(MAX.name, found(sarah, way), "a friend: " + way);
            }
            level(max, key, "everyone");
        }
        max.ok(to("block", TOBY));
        assertEquals(MAX.name, found(toby, MAX.name), "the same as for any stranger, or the block would show");
    }

    @Test
    void onlyWhoWantsToIsSuggestedAndOnlyWithWhatIsToBeSeen() throws Exception {
        start();
        TestPlayer max = join(MAX);
        TestPlayer toby = join(TOBY);
        TestPlayer sarah = join(SARAH);
        TestPlayer mod = join(MOD);
        String profile = "{'op':'profile.set','color':9133302,'interests':['redstone','pvp'],'servers':['mc.example.net','play.example.org']}";
        max.ok(profile);
        toby.ok("{'op':'profile.set','interests':['pvp','building'],'servers':['play.example.org']}");
        assertEquals(List.of(), suggested(toby));
        level(max, Key.DISCOVER, "everyone");
        Suggestion s = suggestions(toby).get(0);
        assertEquals(MAX, s.player());
        assertEquals(9133302, s.color());
        assertEquals(List.of(), s.interests(), "the text of the profile is for friends");
        assertEquals(List.of(), s.servers());
        level(max, Key.ABOUT, "everyone");
        level(max, Key.FAVORITE_SERVERS, "everyone");
        s = suggestions(toby).get(0);
        assertEquals(List.of("pvp"), s.interests());
        assertEquals(List.of("play.example.org"), s.servers());
        // who has more in common comes first
        level(sarah, Key.DISCOVER, "everyone");
        assertEquals(List.of(MAX.name, SARAH.name), suggested(toby));
        assertEquals(suggested(mod), suggested(mod));
        // mutual friends count if the list of friends may be seen, and "friends of friends" means that
        level(max, Key.DISCOVER, "friends_of_friends");
        assertEquals(List.of(SARAH.name), suggested(toby));
        TestPlayer.befriend(max, mod);
        TestPlayer.befriend(toby, mod);
        assertEquals(0, suggestions(toby).get(0).mutual());
        level(max, Key.FRIEND_LIST, "everyone");
        assertEquals(0, suggestions(toby).get(0).mutual(), "both have to allow it");
        level(toby, Key.FRIEND_LIST, "everyone");
        assertEquals(1, suggestions(toby).get(0).mutual());
        assertEquals(List.of(SARAH.name), suggested(mod), "a friend is no suggestion");
        // one player may more than the rest
        level(max, Key.DISCOVER, "nobody");
        assertEquals(List.of(SARAH.name), suggested(toby));
        max.ok("{'op':'privacy.exception','uuid':'" + TOBY.uuid + "','key':'discover','allow':true}");
        assertEquals(List.of(MAX.name, SARAH.name), suggested(toby));
        assertEquals(List.of(), suggested(max).stream().filter(MAX.name::equals).toList());
        level(max, Key.PROFILE, "nobody");
        assertEquals(List.of(SARAH.name), suggested(toby));
        level(max, Key.PROFILE, "everyone");
        max.ok(to("block", TOBY));
        assertEquals(List.of(SARAH.name), suggested(toby));
        max.ok(to("unblock", TOBY));
        toby.ok("{'op':'friend.request','name':'" + MAX.name + "'}");
        assertEquals(List.of(SARAH.name), suggested(toby), "asked already");
    }

    @Test
    void whoIsHiddenIsNotSuggestedAgain() throws Exception {
        start();
        TestPlayer max = join(MAX);
        TestPlayer toby = join(TOBY);
        level(max, Key.DISCOVER, "everyone");
        toby.ok(to("discover.hide", MAX));
        assertEquals("ok", toby.code("{'op':'discover.hide','uuid':'" + NOBODY + "'}"), "says nothing about the account");
        assertEquals(1, own(toby).hidden());
        assertEquals(List.of(), suggested(toby));
        restart();
        toby = join(TOBY);
        assertEquals(1, own(toby).hidden());
        assertEquals(List.of(), suggested(toby));
        toby.ok("{'op':'discover.unhide'}");
        assertEquals(0, own(toby).hidden());
        assertEquals(List.of(MAX.name), suggested(toby));
        restart();
        assertEquals(List.of(MAX.name), suggested(join(TOBY)));
    }

    @Test
    void interestsAreChosenFromTheList() throws Exception {
        start();
        TestPlayer max = join(MAX);
        TestPlayer toby = join(TOBY);
        for (String bad : List.of("['unknown']", "['pvp','pvp']", "['survival','hardcore','building','creative','redstone','technical']")) {
            assertEquals("profile.interests_invalid", max.code("{'op':'profile.set','interests':" + bad + "}"), bad);
        }
        max.ok("{'op':'profile.set','interests':['redstone','pvp']}");
        restart();
        max = join(MAX);
        toby = join(TOBY);
        max.wire.sync();
        JsonObject told = max.all("profile").get(0);
        assertEquals(List.of("redstone", "pvp"), ProfileInfo.read(Js.obj(told, "profile")).interests());
        assertEquals(List.of(), profile(toby, MAX).info().interests());
        TestPlayer.befriend(max, toby);
        assertEquals(List.of("redstone", "pvp"), profile(toby, MAX).info().interests());
    }

    // ------------------------------------------------------------------ follows

    @Test
    void whoLetsOthersFollowKnowsThemAndCanEndIt() throws Exception {
        start();
        TestPlayer max = join(MAX);
        TestPlayer toby = join(TOBY);
        level(max, Key.FOLLOW, "everyone");
        assertTrue(follow(toby, MAX).offered());
        toby.ok(to("follow.add", MAX));
        toby.ok(to("follow.add", MAX)); // changes nothing
        assertEquals(List.of(MAX.name), names(own(toby).following()));
        assertEquals(List.of(TOBY.name), names(own(max).followers()));
        assertEquals(List.of("follower " + TOBY.name), notices(max));
        assertEquals(new PlayerCard.Follow(true, false, true), follow(toby, MAX));
        assertTrue(follow(max, TOBY).follower());
        restart();
        max = join(MAX);
        toby = join(TOBY);
        assertEquals(List.of(MAX.name), names(own(toby).following()));
        max.ok(to("follow.drop", TOBY));
        assertEquals(List.of(), own(max).followers());
        assertEquals(List.of(), own(toby).following());
        assertEquals(List.of(), notices(max), "taken back");
        toby.ok(to("follow.add", MAX));
        toby.ok(to("follow.remove", MAX));
        assertEquals(List.of(), own(max).followers());
        restart();
        assertEquals(List.of(), own(join(TOBY)).following());
    }

    @Test
    void aRefusalNeverSaysWhy() throws Exception {
        start();
        TestPlayer max = join(MAX);
        TestPlayer toby = join(TOBY);
        TestPlayer sarah = join(SARAH);
        assertEquals("follow.self", max.code(to("follow.add", MAX)));
        String unknown = "{'op':'follow.add','uuid':'" + NOBODY + "'}";
        assertEquals("follow.not_accepting", toby.code(unknown));
        assertEquals("follow.not_accepting", toby.code(to("follow.add", MAX)));
        level(max, Key.FOLLOW, "everyone");
        max.ok(to("block", TOBY));
        assertEquals("follow.not_accepting", toby.code(to("follow.add", MAX)));
        assertEquals(follow(sarah, MAX), follow(toby, MAX), "the card does not tell of the block");
        max.ok(to("unblock", TOBY));
        level(max, Key.PROFILE, "nobody");
        assertEquals("follow.not_accepting", toby.code(to("follow.add", MAX)));
        assertFalse(follow(toby, MAX).offered());
        level(max, Key.PROFILE, "everyone");
        TestPlayer.befriend(max, sarah);
        assertEquals("follow.friend", sarah.code(to("follow.add", MAX)));
        join(MOD);
        TestLimits.set(api, "follows.max", 0);
        assertEquals("follow.too_many", toby.code(to("follow.add", MAX)));
        TestLimits.set(api, "follows.max", 5);
        TestLimits.set(api, "follows.followers.max", 0);
        assertEquals("follow.not_accepting", toby.code(to("follow.add", MAX)));
        TestLimits.set(api, "follows.followers.max", 5);
        TestLimits.set(api, "rate.follows.player", 1);
        toby.ok(to("follow.add", MAX));
        toby.ok(to("follow.remove", MAX));
        assertEquals("rate.changes", toby.code(to("follow.add", MAX)), "or the player would be told again and again");
    }

    @Test
    void whoeverIsMutedFollowsNobody() throws Exception {
        start();
        level(join(MAX), Key.FOLLOW, "everyone");
        TestPlayer toby = join(TOBY);
        join(MOD);
        rank(MOD, "team");
        api.sanction(MOD.uuid, TOBY.uuid, "mute", "Beleidigung", 0);
        assertEquals("account.muted", toby.code(to("follow.add", MAX)));
    }

    @Test
    void followingEndsWithFriendshipAndBlockAndRestsWhileItIsNotAllowed() throws Exception {
        start();
        TestPlayer max = join(MAX);
        TestPlayer toby = join(TOBY);
        max.ok(ALL_KINDS);
        level(max, Key.FOLLOW, "everyone");
        for (Key key : List.of(Key.FEED, Key.ONLINE, Key.ACTIVITY, Key.LAST_SEEN, Key.SERVER)) {
            level(max, key, "everyone");
        }
        play(max, "mc.example.net");
        toby.ok(to("follow.add", MAX));
        assertEquals(List.of(MAX.name + " server mc.example.net"), feed(toby));
        level(max, Key.FOLLOW, "nobody");
        assertEquals(List.of(), feed(toby));
        assertFalse(follow(toby, MAX).following());
        toby.close();
        toby = join(TOBY);
        assertEquals(List.of(), own(toby).following());
        level(max, Key.FOLLOW, "everyone");
        assertEquals(1, feed(toby).size(), "allowed again");
        max.ok(to("block", TOBY));
        assertEquals(List.of(), own(toby).following());
        assertEquals(List.of(), own(max).followers());
        max.ok(to("unblock", TOBY));
        assertEquals(List.of(), feed(toby), "does not come back by itself");
        toby.ok(to("follow.add", MAX));
        TestPlayer.befriend(max, toby);
        assertEquals(List.of(), own(toby).following(), "friends need no follow");
        assertFalse(notices(max).contains("follower " + TOBY.name));
        assertEquals(1, feed(toby).size(), "as a friend");
    }

    // ------------------------------------------------------------------ activities

    @Test
    void activitiesReachOnlyWhoMaySeeWhatTheyTell() throws Exception {
        start();
        TestPlayer max = join(MAX);
        TestPlayer toby = join(TOBY);
        TestPlayer sarah = join(SARAH);
        TestPlayer.befriend(max, toby);
        wear(max, "all", "crown");
        max.ok(ALL_KINDS);
        play(max, "mc.example.net");
        play(max, "");
        play(max, "mc.example.net"); // the same again is nothing new
        play(max, "203.0.113.7:25565"); // the computer of somebody
        wear(max, "all", "crown", "halo");
        wear(max, "all", "halo");
        wear(max, "none", "wings");
        String server = MAX.name + " server mc.example.net";
        String halo = MAX.name + " cosmetic halo";
        assertEquals(List.of(halo, server), feed(max));
        assertEquals(List.of(halo, server), feed(toby));
        assertEquals(List.of(), feed(sarah));
        for (Key key : List.of(Key.ONLINE, Key.ACTIVITY, Key.LAST_SEEN, Key.FEED)) {
            level(max, key, "nobody");
            assertEquals(List.of(), feed(toby), key.id);
            level(max, key, "friends");
        }
        level(max, Key.SERVER, "nobody");
        assertEquals(List.of(halo), feed(toby));
        level(max, Key.SERVER, "friends");
        // that somebody is invisible right now must not show in what was there before
        mode(max, "invisible");
        assertEquals(List.of(halo, server), feed(toby));
        wear(max, "all", "halo", "cape");
        play(max, "secret.example.net");
        minutes(1);
        assertEquals(List.of(halo, server), feed(toby));
        assertEquals(List.of(halo, server), feed(max));
        mode(max, "online");
        assertEquals(List.of(halo, server), feed(toby), "nothing is told afterwards");
        restart();
        max = join(MAX);
        toby = join(TOBY);
        assertEquals(List.of(halo, server), feed(toby));
        // switching off deletes
        max.ok("{'op':'discover.set','feed':['server']}");
        assertEquals(List.of(server), feed(toby));
        max.ok(ALL_KINDS);
        assertEquals(List.of(server), feed(toby));
        Activity a = Js.list(max.ok("{'op':'feed.list'}"), "list", Activity::read).get(0);
        toby.ok("{'op':'feed.delete','at':" + a.at() + "}");
        assertEquals(1, feed(toby).size(), "only the own ones");
        max.ok("{'op':'feed.delete','at':" + a.at() + "}");
        assertEquals(List.of(), feed(toby));
        restart();
        assertEquals(List.of(), feed(join(TOBY)));
    }

    @Test
    void whatFriendsAloneSeeIsNotForFollowers() throws Exception {
        start();
        TestPlayer max = join(MAX);
        TestPlayer toby = join(TOBY);
        TestPlayer sarah = join(SARAH);
        TestPlayer.befriend(max, toby);
        for (Key key : List.of(Key.FOLLOW, Key.FEED, Key.ONLINE, Key.ACTIVITY, Key.LAST_SEEN)) {
            level(max, key, "everyone");
        }
        sarah.ok(to("follow.add", MAX));
        max.ok(ALL_KINDS);
        wear(max, "friends", "crown");
        wear(max, "all", "halo");
        assertEquals(List.of(MAX.name + " cosmetic halo", MAX.name + " cosmetic crown"), feed(toby));
        assertEquals(List.of(MAX.name + " cosmetic halo"), feed(sarah));
    }

    @Test
    void ranksAndHoursAreActivitiesToo() throws Exception {
        start();
        TestPlayer max = join(MAX);
        TestPlayer toby = join(TOBY);
        TestPlayer.befriend(max, toby);
        max.ok(ALL_KINDS);
        level(max, Key.PLAYTIME, "friends");
        play(max, "203.0.113.7");
        synchronized (hub()) {
            hub().state.played(MAX.uuid, new State.Played(new PlayTime(599, 599, 1, 599), new PlayTime(598, 598, 1, 598)));
        }
        minutes(1);
        assertEquals(List.of(), feed(max), "what others may see counts");
        minutes(5);
        String hours = MAX.name + " milestone 10";
        assertEquals(List.of(hours), feed(toby));
        level(max, Key.PLAYTIME, "nobody");
        assertEquals(List.of(), feed(toby));
        level(max, Key.PLAYTIME, "friends");
        rank(MAX, "team");
        SocialServerTest.await(() -> {
            try {
                hub().accounts.load();
            } catch (IOException e) {
                throw new AssertionError(e);
            }
            synchronized (hub()) {
                return hub().accounts.rank(MAX.uuid) != null;
            }
        }, "the rank");
        assertEquals(List.of(MAX.name + " rank " + Rank.TEAM.id, hours), feed(toby));
    }

    @Test
    void aLongFeedComesInPagesAndOldActivitiesGo() throws Exception {
        start();
        TestPlayer max = join(MAX);
        TestPlayer toby = join(TOBY);
        TestPlayer sarah = join(SARAH);
        TestPlayer.befriend(max, toby);
        TestPlayer.befriend(max, sarah);
        toby.ok(ALL_KINDS);
        sarah.ok(ALL_KINDS);
        long now = System.currentTimeMillis();
        synchronized (hub()) {
            for (Profile p : List.of(TOBY, SARAH)) {
                List<State.Deed> l = new ArrayList<>();
                for (int i = 0; i < DiscoverService.KEPT; i++) {
                    l.add(new State.Deed(i == 0 ? now - DiscoverService.KEPT_MS - 1000 : now - 60_000 + i, Activity.Kind.COSMETIC, "c" + i, false));
                }
                hub().state.deeds(p.uuid, l);
            }
        }
        JsonObject first = max.ok("{'op':'feed.list'}");
        JsonArray list = first.getAsJsonArray("list");
        assertEquals(Rules.ACTIVITY_PAGE, list.size());
        assertTrue(Js.bool(first, "more", false));
        long last = Js.num(list.get(list.size() - 1).getAsJsonObject(), "at", 0);
        JsonObject second = max.ok("{'op':'feed.list','before':" + last + "}");
        assertEquals(58 - Rules.ACTIVITY_PAGE, second.getAsJsonArray("list").size(), "without the two that are too old");
        assertFalse(Js.bool(second, "more", true));
        synchronized (hub()) {
            hub().discover.prune();
            assertEquals(DiscoverService.KEPT - 1, hub().state.deedsOf(TOBY.uuid).size());
        }
        play(toby, "a.example.net");
        play(toby, "b.example.net");
        synchronized (hub()) {
            assertEquals(DiscoverService.KEPT, hub().state.deedsOf(TOBY.uuid).size(), "no more than that");
        }
        restart();
        synchronized (hub()) {
            assertEquals("b.example.net", hub().state.deedsOf(TOBY.uuid).get(DiscoverService.KEPT - 1).detail());
        }
    }

    @Test
    void whatIsWrongChangesNothing() throws Exception {
        start();
        TestPlayer max = join(MAX);
        max.ok("{'op':'discover.set','feed':['server'],'levels':true}");
        for (String bad : List.of("'feed':['unknown']", "'feed':['server','server']", "'feed':'server'", "'feed':[1]", "'levels':'yes'", "'history':1")) {
            assertEquals("settings.invalid", max.code("{'op':'discover.set'," + bad + "}"), bad);
        }
        Discover d = own(max);
        assertEquals(Set.of(Activity.Kind.SERVER), d.feed());
        assertTrue(d.levels());
        assertFalse(d.history());
    }

    // ------------------------------------------------------------------ friends

    @Test
    void theLevelIsForWhoWantsToSeeIt() throws Exception {
        start();
        TestPlayer max = join(MAX);
        TestPlayer toby = join(TOBY);
        TestPlayer.befriend(max, toby);
        max.ok("{'op':'discover.set','levels':true}");
        assertEquals(1, profile(max, TOBY).friendship().level());
        assertNull(profile(toby, MAX).friendship(), "the other one did not ask for it");
        assertNull(profile(max, MAX).friendship());
        play(max, "mc.example.net");
        play(toby, "mc.example.net");
        minutes(600);
        assertEquals(2, profile(max, TOBY).friendship().level());
        assertEquals(List.of("hours_10"), profile(max, TOBY).friendship().badges());
        max.ok(to("friend.remove", TOBY));
        assertNull(profile(max, TOBY).friendship());
    }

    @Test
    void sharedServersAreKeptOnlyWhileBothWantIt() throws Exception {
        start();
        TestPlayer max = join(MAX);
        TestPlayer toby = join(TOBY);
        TestPlayer.befriend(max, toby);
        play(max, "mc.example.net");
        play(toby, "mc.example.net");
        max.ok("{'op':'discover.set','history':true}");
        minutes(2);
        assertEquals(List.of(), profile(max, TOBY).shared());
        toby.ok("{'op':'discover.set','history':true}");
        minutes(3);
        play(max, "play.example.org");
        play(toby, "play.example.org");
        minutes(5);
        mode(max, "invisible");
        minutes(4);
        mode(max, "online");
        play(max, "203.0.113.7");
        play(toby, "203.0.113.7");
        minutes(2);
        restart();
        max = join(MAX);
        toby = join(TOBY);
        for (ProfileCard c : List.of(profile(max, TOBY), profile(toby, MAX))) {
            assertEquals(List.of("play.example.org 5", "mc.example.net 3"), c.shared().stream().map(s -> s.address() + " " + s.minutes()).toList());
        }
        toby.ok("{'op':'discover.set','history':false}");
        assertEquals(List.of(), profile(max, TOBY).shared());
        toby.ok("{'op':'discover.set','history':true}");
        assertEquals(List.of(), profile(max, TOBY).shared(), "gone for good");
        play(max, "mc.example.net");
        play(toby, "mc.example.net");
        minutes(1);
        assertEquals(1, profile(max, TOBY).shared().size());
        max.ok(to("friend.remove", TOBY));
        TestPlayer.befriend(max, toby);
        assertEquals(List.of(), profile(max, TOBY).shared());
        restart();
        assertEquals(List.of(), profile(join(MAX), TOBY).shared());
    }

    // ------------------------------------------------------------------ the rest

    @Test
    void theExportHasEverythingAndTheDeletionLeavesNothing() throws Exception {
        start();
        TestPlayer max = join(MAX);
        TestPlayer toby = join(TOBY);
        TestPlayer sarah = join(SARAH);
        TestPlayer.befriend(max, toby);
        for (TestPlayer p : List.of(max, toby, sarah)) {
            p.ok("{'op':'discover.set','feed':['server','cosmetic'],'history':true}");
            level(p, Key.FOLLOW, "everyone");
        }
        max.ok(to("follow.add", SARAH));
        sarah.ok(to("follow.add", MAX));
        sarah.ok(to("discover.hide", MAX));
        max.ok(to("discover.hide", SARAH));
        wear(max, "all", "crown");
        play(max, "mc.example.net");
        play(toby, "mc.example.net");
        minutes(3);
        JsonObject d = Js.obj(api.export(MAX.uuid), "discover");
        assertEquals(List.of("cosmetic", "server"), Js.strings(d, "feed"));
        for (String key : List.of("following", "followers", "notSuggested", "knownCosmetics", "serversWithFriends")) {
            assertEquals(1, d.getAsJsonArray(key).size(), key + ": " + d);
        }
        assertEquals(2, d.getAsJsonArray("activities").size());

        long grace = DeletionService.graceMs;
        DeletionService.graceMs = 0;
        try {
            api.requestDeletion(MAX.uuid);
            SocialServerTest.await(() -> api.me(MAX.uuid) == null, "the deletion");
        } finally {
            DeletionService.graceMs = grace;
        }
        assertEquals(List.of(), own(sarah).following());
        assertEquals(List.of(), own(sarah).followers());
        assertEquals(0, own(sarah).hidden());
        restart();
        for (Profile p : List.of(TOBY, SARAH)) {
            join(p);
            assertFalse(api.export(p.uuid).toString().contains(MAX.uuid), p.name);
        }
        assertEquals(new Discover(Set.of(), false, false, List.of(), List.of(), 0), own(join(MAX)));
    }

    /** Clients from before hear nothing of all this and cannot ask for it. */
    @Test
    void olderClientsNoticeNothing() throws Exception {
        start();
        TestPlayer old = TestPlayer.login(server.port(), MAX, "game", List.of("privacy", "profile"));
        players.add(old);
        TestPlayer toby = join(TOBY);
        level(old, Key.FOLLOW, "everyone");
        toby.ok(to("follow.add", MAX));
        old.wire.sync();
        assertEquals(List.of(), old.all("discover"));
        assertFalse(old.card(TOBY).has("follow"));
        for (String op : List.of("player.find", "discover.list", "discover.set", "feed.list", "follow.add")) {
            assertEquals("request.unknown", old.code("{'op':'" + op + "'}"), op);
        }
    }
}
