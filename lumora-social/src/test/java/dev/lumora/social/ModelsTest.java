package dev.lumora.social;

import com.google.gson.JsonObject;
import dev.lumora.social.model.Activity;
import dev.lumora.social.model.Discover;
import dev.lumora.social.model.Folder;
import dev.lumora.social.model.Friend;
import dev.lumora.social.model.FriendMeta;
import dev.lumora.social.model.FriendMetas;
import dev.lumora.social.model.FriendRequest;
import dev.lumora.social.model.Friendship;
import dev.lumora.social.model.PlayTime;
import dev.lumora.social.model.PlayerCard;
import dev.lumora.social.model.Presence;
import dev.lumora.social.model.Privacy;
import dev.lumora.social.model.Profile;
import dev.lumora.social.model.ProfileCard;
import dev.lumora.social.model.ProfileInfo;
import dev.lumora.social.model.StatusText;
import dev.lumora.social.model.Suggestion;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What friends, status and privacy look like on the wire, and that older and broken input is harmless. */
class ModelsTest {
    private static final Profile ALEX = new Profile("0123456789abcdef0123456789abcdef", "Alex");

    private static JsonObject again(JsonObject o) {
        return Js.object(o.toString());
    }

    @Test
    void afkLooksLikeAwayForOlderClients() {
        Presence p = new Presence(Presence.State.MULTIPLAYER, "mc.example.net", "1.21").withAfk(5000);
        assertEquals("away", Js.str(p.json(), "mode", ""));
        assertEquals(p, Presence.read(again(p.json())));
        assertEquals(5000, Presence.read(p.json()).afk);
        assertEquals("busy", new Presence(Presence.State.MENU, "", "", "busy").withAfk(1).mode, "the chosen status stays");
        assertNotEquals(p, new Presence(Presence.State.MULTIPLAYER, "mc.example.net", "1.21", "away"), "a change that has to be told");
        assertEquals(0, new Presence(Presence.State.OFFLINE, "", "", "online", 5000, true).afk);
    }

    @Test
    void whatIsNotToBeSeenIsNotInThePresence() {
        Presence p = new Presence(Presence.State.MULTIPLAYER, "mc.example.net", "1.21").withAfk(5000);
        assertEquals("", p.withoutServer().detail);
        assertEquals(Presence.State.MULTIPLAYER, p.withoutServer().state);
        Presence hidden = p.withoutActivity();
        assertEquals("{\"state\":\"MENU\",\"detail\":\"\",\"version\":\"\",\"activity\":false}", hidden.json().toString());
        assertEquals(hidden, new Presence(Presence.State.LAUNCHER, "", "").withoutActivity(), "launcher and game look the same");
        assertEquals(hidden, Presence.read(again(hidden.json())));
        assertSame(Presence.OFFLINE, Presence.OFFLINE.withoutActivity());
        assertTrue(Presence.read(Js.object("{\"state\":\"MENU\"}")).activity, "an older server says nothing about it");
    }

    @Test
    void statusTextIsCleanedAndEnds() {
        StatusText s = StatusText.read(Js.object("{\"text\":\" §cHi\\u202e \",\"emoji\":\"thumbs up\",\"until\":100}"));
        assertEquals("Hi", s.text);
        assertEquals("", s.emoji, "only gemoji names");
        assertTrue(s.visible(99));
        assertFalse(s.visible(100));
        assertTrue(new StatusText("", "+1", 0).visible(Long.MAX_VALUE));
        assertEquals(80, new StatusText("x".repeat(200), "", 0).text.length());
        assertNull(StatusText.read(Js.object("{\"text\":\"\"}")));
        assertNull(StatusText.read(null));
        assertEquals(s, StatusText.read(again(s.json())));
    }

    @Test
    void aPushChangesOnlyWhatItNames() {
        Friend f = new Friend(ALEX, Presence.OFFLINE, 7, new StatusText("Hi", "wave", 0), 42);
        Friend same = f.withPush(Js.object("{\"presence\":{\"state\":\"LAUNCHER\"}}"));
        assertEquals("Hi", same.statusText.text);
        assertEquals(42, same.lastSeen);
        assertEquals(Presence.State.LAUNCHER, same.presence.state);
        Friend cleared = f.withPush(again(Friend.push(ALEX.uuid, Presence.OFFLINE, null, 0)));
        assertNull(cleared.statusText);
        assertEquals(0, cleared.lastSeen);
        assertEquals(7, cleared.since);
        Friend read = Friend.read(again(f.json()));
        assertEquals(f.statusText, read.statusText);
        assertEquals(42, read.lastSeen);
        Friend old = Friend.read(Js.object("{\"profile\":" + ALEX.json() + ",\"since\":7}"));
        assertNull(old.statusText);
        assertEquals(0, old.lastSeen);
    }

    @Test
    void requestAndCardKeepTheNewFields() {
        assertEquals(9, FriendRequest.read(again(new FriendRequest(ALEX, true, 1, 9).json())).expires);
        assertEquals(0, FriendRequest.read(Js.object("{\"profile\":" + ALEX.json() + "}")).expires);
        PlayerCard c = PlayerCard.read(again(new PlayerCard(ALEX.uuid, "Alex", true, false, 0, PlayerCard.Request.NONE, null, List.of(),
                false, null, false, dev.lumora.social.model.Rank.USER, new StatusText("Hi", "", 0), 5, List.of(ALEX), null, PlayerCard.Follow.NONE).json()));
        assertEquals("Hi", c.statusText.text);
        assertEquals(5, c.lastSeen);
        assertEquals(List.of(ALEX), c.mutual);
        assertEquals(List.of(), PlayerCard.read(Js.object("{\"uuid\":\"" + ALEX.uuid + "\"}")).mutual);
    }

    @Test
    void profilesLeaveOutWhatMakesNoSense() {
        ProfileInfo p = ProfileInfo.read(Js.object(("{'about':'§cHi\u202e\n\n\n\nthere','color':1,'banner':'none','links':["
                + "{'service':'youtube','name':'@Alex.Plays'},{'service':'youtube','name':'second'},{'service':'myspace','name':'x'},"
                + "{'service':'github','name':'../x'},{'service':'discord','name':'Alex'}],"
                + "'servers':['MC.Example.net:25566','mc.example.net:25566','localhost','a b.c','x.y','1.2.3.4','play.example.org']}")
                .replace('\'', '"')));
        assertEquals("Hi\n\nthere", p.about());
        assertEquals(0, p.color());
        assertEquals("plain", p.banner());
        assertEquals(List.of("https://www.youtube.com/@Alex.Plays", "null"), p.links().stream().map(l -> String.valueOf(l.page())).toList());
        assertEquals("alex", p.links().get(1).name());
        assertEquals(List.of("mc.example.net:25566", "1.2.3.4", "play.example.org"), p.servers());
        assertEquals(p, ProfileInfo.read(again(p.json())));
        assertTrue(ProfileInfo.read(new JsonObject()).isEmpty());
        for (ProfileInfo.Service s : ProfileInfo.Service.values()) {
            for (String bad : List.of("", " ", "a/b", "a?b", "a b", "..", "-", "a#b", "ü", "x".repeat(41), "a\nb", "a%2fb")) {
                assertNull(s.clean(bad), s + " " + bad);
            }
        }
    }

    @Test
    void theTimeNeverContradictsItself() {
        PlayTime t = PlayTime.NONE.plus(3, 1, true, 3).plus(2, 2, false, 5).plus(4, 0, true, 4);
        assertEquals(new PlayTime(9, 3, 2, 5), t);
        assertEquals(t, PlayTime.read(again(t.json())));
        ProfileCard c = ProfileCard.read(Js.object("{\"stats\":{\"multiplayer\":7,\"sessions\":2,\"longest\":5}}"));
        assertEquals(-1, c.total(), "hidden is not none");
        assertEquals(7, c.stats().multiplayer());
        assertNull(ProfileCard.read(new JsonObject()).stats());
    }

    @Test
    void whatPlayersDiscoverLeavesOutWhatIsUnknown() {
        Discover d = Discover.read(Js.object("{\"feed\":[\"server\",\"later\",7],\"levels\":true,\"following\":[" + ALEX.json() + ",{}]}"));
        assertEquals(java.util.Set.of(Activity.Kind.SERVER), d.feed());
        assertTrue(d.levels() && !d.history() && d.follows(ALEX.uuid));
        assertEquals(d, Discover.read(again(d.json())));
        Suggestion s = Suggestion.read(Js.object("{\"player\":" + ALEX.json() + ",\"mutual\":-3,\"interests\":[\"pvp\",\"x\",\"pvp\"],"
                + "\"servers\":[\"mc.example.net\",\"no server\"]}"));
        assertEquals(new Suggestion(ALEX, 0, "plain", 0, List.of("pvp"), List.of("mc.example.net")), s);
        assertEquals(s, Suggestion.read(again(s.json())));
        assertNull(Activity.read(Js.object("{\"kind\":\"later\",\"player\":" + ALEX.json() + "}")));
        Activity a = new Activity(5, Activity.Kind.MILESTONE, ALEX, "10");
        assertEquals(a, Activity.read(again(a.json())));
    }

    @Test
    void aFriendshipGrowsWithDaysAndHours() {
        long day = 86_400_000;
        assertEquals(new Friendship(1, 0, List.of()), Friendship.of(1000, 0, 1000));
        assertEquals(new Friendship(1, 50, List.of()), Friendship.of(0, 0, 5 * day));
        assertEquals(new Friendship(3, 44, List.of("days_30", "hours_10")), Friendship.of(0, 600, 30 * day), "30 points and 20 points");
        assertEquals(new Friendship(Friendship.MAX, 100, List.of("days_30", "days_180", "days_365", "days_730")), Friendship.of(0, 0, 4000 * day));
    }

    @Test
    void metaIsMergedFieldByField() {
        FriendMeta m = new FriendMeta(true, false, 1024, 0xF5B342, List.of(1, 2));
        assertEquals(new FriendMeta(true, true, 1024, 0xF5B342, List.of(1, 2)), m.with(Js.object("{\"pinned\":true}")));
        assertEquals(new FriendMeta(true, false, 1024, 0, List.of(3)),
                m.with(Js.object("{\"color\":0,\"folders\":[3,3,0,-1,\"4\",{},1e99],\"favorite\":\"no\"}")));
        assertEquals(0, m.with(Js.object("{\"color\":123}")).color, "only colors of the palette");
        assertEquals(m, FriendMeta.NONE.with(again(m.json())));
        assertEquals(List.of(2), m.withoutFolder(1).folders);
        assertTrue(FriendMeta.NONE.with(new JsonObject()).isEmpty());
    }

    @Test
    void metaPushes() {
        FriendMeta fav = new FriendMeta(true, false, 0, 0, List.of());
        FriendMetas all = new FriendMetas(Map.of(ALEX.uuid, fav), List.of(new Folder(2, 5, 0, "star"), new Folder(1, 9, 0, "gem"), new Folder(3, 5, 0, "x")));
        FriendMetas read = FriendMetas.EMPTY.with(again(all.json()));
        assertEquals(fav, read.of(ALEX.uuid));
        assertEquals(List.of(2, 3, 1), read.folders.stream().map(f -> f.id).toList(), "by position, then id");
        assertEquals("circle", read.folder(3).icon);
        assertSame(FriendMeta.NONE, read.of("f".repeat(32)));
        Map<String, FriendMeta> gone = new HashMap<>();
        gone.put(ALEX.uuid, null);
        FriendMetas later = read.with(again(FriendMetas.push(false, gone, null)));
        assertTrue(later.of(ALEX.uuid).isEmpty());
        assertEquals(3, later.folders.size(), "no word about the folders");
        assertEquals(0, read.with(Js.object("{\"full\":true}")).folders.size());
    }

    @Test
    void privacyHasOnlyLevelsThatWork() {
        assertEquals(Privacy.Level.NOBODY, Privacy.STANDARD.level(Privacy.Key.FRIEND_LIST));
        assertEquals("friends_of_friends", Privacy.Level.FRIENDS_OF_FRIENDS.id);
        assertNull(Privacy.Key.MESSAGES.level("everyone"));
        assertNull(Privacy.Key.of("REQUESTS"));
        Privacy p = Privacy.read(Js.object("{\"levels\":{\"online\":\"everyone\",\"messages\":\"everyone\",\"new\":\"x\"},\"exceptions\":["
                + "{\"profile\":" + ALEX.json() + ",\"key\":\"online\",\"allow\":true},{\"profile\":" + ALEX.json() + ",\"key\":\"new\",\"allow\":true},"
                + "{\"profile\":" + ALEX.json() + ",\"key\":\"server\"}]}"));
        assertEquals(Privacy.Level.EVERYONE, p.level(Privacy.Key.ONLINE));
        assertEquals(Privacy.Level.NOBODY, p.level(Privacy.Key.MESSAGES), "a level without effect is never shown");
        assertEquals(Privacy.Level.EVERYONE, p.level(Privacy.Key.PROFILE), "not named: the standard");
        assertEquals(List.of(new Privacy.Rule(ALEX, Privacy.Key.ONLINE, true), new Privacy.Rule(ALEX, Privacy.Key.SERVER, false)), p.exceptions);
        Privacy again = Privacy.read(again(p.json()));
        for (Privacy.Key k : Privacy.Key.values()) {
            assertEquals(p.level(k), again.level(k));
            assertTrue(k.levels.contains(k.standard), k.id);
        }
        assertEquals(p.exceptions, again.exceptions);
    }
}
