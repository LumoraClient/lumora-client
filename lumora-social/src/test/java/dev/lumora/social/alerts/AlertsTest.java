package dev.lumora.social.alerts;

import dev.lumora.social.Js;
import dev.lumora.social.Rules;
import dev.lumora.social.alerts.AlertSettings.Choice;
import dev.lumora.social.model.Friend;
import dev.lumora.social.model.Notice;
import dev.lumora.social.model.Profile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What the player is told, when it stays silent and what the history knows. */
class AlertsTest {
    private static final Profile ALEX = new Profile("0123456789abcdef0123456789abcdef", "Alex");

    private static Friend friend(String presence, String more) {
        return Friend.read(Js.object(("{'profile':" + ALEX.json() + ",'presence':" + presence + ",'since':1" + more + "}").replace('\'', '"')));
    }

    private static List<String> kinds(List<FriendWatch.Change> l) {
        return l.stream().map(c -> c.kind().id + (c.detail() == null ? "" : " " + c.detail())).toList();
    }

    @Test
    void quietHoursGoOverMidnight() {
        AlertSettings s = AlertSettings.STANDARD;
        assertFalse(s.silent(3 * 60), "not switched on");
        AlertSettings night = s.quiet(true, 22 * 60, 7 * 60);
        assertTrue(night.silent(22 * 60) && night.silent(0) && night.silent(7 * 60 - 1));
        assertFalse(night.silent(7 * 60) || night.silent(22 * 60 - 1));
        AlertSettings noon = s.quiet(true, 12 * 60, 13 * 60);
        assertTrue(noon.silent(12 * 60) && !noon.silent(13 * 60) && !noon.silent(0));
        assertFalse(s.quiet(true, 60, 60).silent(60));
        assertTrue(s.muted(true).silent(600));
    }

    @Test
    void launcherAndGameShareTheFile(@TempDir Path dir) throws Exception {
        AlertFile game = new AlertFile(dir);
        AlertFile other = new AlertFile(dir);
        assertTrue(game.sync());
        assertFalse(Files.exists(dir.resolve(AlertFile.NAME)), "reading writes nothing");
        Files.writeString(dir.resolve(AlertFile.NAME), "{\"new\":1,\"quiet\":{\"from\":9999,\"x\":2},\"kinds\":{\"online\":{\"sound\":\"loud\"},\"later\":{}}}");
        assertTrue(game.sync());
        assertEquals(AlertSettings.STANDARD, game.get(), "what makes no sense is as in the beginning");
        game.set(game.get().with(AlertKind.ONLINE, new Choice(false, true, "bright")).muted(true));
        assertTrue(game.unsaved());
        assertTrue(game.sync() && !game.unsaved());
        assertTrue(other.sync());
        assertEquals(game.get(), other.get());
        String raw = Files.readString(dir.resolve(AlertFile.NAME));
        assertTrue(raw.contains("\"new\":1") && raw.contains("\"x\":2") && raw.contains("\"later\""), raw);
        Files.writeString(dir.resolve(AlertFile.NAME), "{\"schema\":2}");
        game.set(AlertSettings.STANDARD);
        assertTrue(game.sync());
        assertEquals("{\"schema\":2}", Files.readString(dir.resolve(AlertFile.NAME)), "a newer version wrote it");
        try (var l = Files.list(dir)) {
            assertEquals(1, l.count(), "nothing is left behind");
        }
    }

    @Test
    void onlyWhatFriendsLetOthersSeeIsTold() {
        FriendWatch w = new FriendWatch();
        Friend off = friend("{'state':'OFFLINE'}", "");
        Friend menu = friend("{'state':'MENU'}", "");
        Friend hidden = friend("{'state':'MULTIPLAYER','detail':''}", "");
        Friend server = friend("{'state':'MULTIPLAYER','detail':'mc.example.net'}", "");
        assertEquals(List.of(), w.look(List.of(menu), true, 0), "nobody was known before");
        assertEquals(List.of("offline"), kinds(w.look(List.of(off), true, 1000)));
        assertEquals(List.of("online"), kinds(w.look(List.of(menu), true, 2000)));
        assertEquals(List.of(), kinds(w.look(List.of(off), true, 3000)), "just said");
        assertEquals(List.of(), kinds(w.look(List.of(menu), true, 4000)));
        assertEquals(List.of(), kinds(w.look(List.of(hidden), true, 5000)), "the address is not to be seen");
        assertEquals(List.of("server mc.example.net"), kinds(w.look(List.of(server), true, 6000)));
        assertEquals(List.of(), kinds(w.look(List.of(server), true, 7000)));
        assertEquals(List.of("offline"), kinds(w.look(List.of(off), true, 70_000)));
        assertEquals(List.of(), kinds(w.look(List.of(server), false, 140_000)), "after a login");
        assertEquals(List.of(), kinds(w.look(List.of(), true, 150_000)), "no friend any more");
        assertEquals(List.of(), kinds(w.look(List.of(server), true, 160_000)));
        Friend text = friend("{'state':'MULTIPLAYER','detail':'mc.example.net'}", ",'statusText':{'text':'Hi','emoji':'','until':0}");
        assertEquals(List.of("status"), kinds(w.look(List.of(text), true, 170_000)));
        assertEquals(List.of(), kinds(w.look(List.of(friend("{'state':'MULTIPLAYER','detail':'mc.example.net','afk':5}",
                ",'statusText':{'text':'Hi','emoji':'','until':0}")), true, 240_000)), "only away from the keyboard");
    }

    @Test
    void theHistoryJoinsBothParts() {
        AlertLog log = new AlertLog();
        log.add(AlertKind.MESSAGE, ALEX, "dm:a", null, 10);
        log.add(AlertKind.MESSAGE, ALEX, "dm:a", null, 30);
        log.add(AlertKind.MENTION, ALEX, "g:b", "Group", 20);
        List<Notice> server = List.of(new Notice(25, Notice.Kind.FRIEND_REQUEST, ALEX, false), new Notice(5, Notice.Kind.PARTY_INVITE, ALEX, true));
        List<AlertLog.Entry> all = log.all(server);
        assertEquals(List.of("message", "friend_request", "mention", "party_invite"), all.stream().map(e -> e.kind().id).toList());
        assertEquals(2, AlertLog.waiting(all), "a message has its own number");
        int before = log.revision();
        log.read(e -> "g:b".equals(e.conv()));
        assertTrue(log.revision() > before);
        assertEquals(1, AlertLog.waiting(log.all(server)));
        log.delete(e -> e.id() == all.get(0).id());
        assertEquals(3, log.all(server).size());
        for (int i = 0; i < 2 * AlertLog.MAX; i++) {
            log.add(AlertKind.MESSAGE, ALEX, "dm:" + i, null, 100 + i);
        }
        assertEquals(AlertLog.MAX, log.all(List.of()).size());
        assertEquals(100 + 2 * AlertLog.MAX - 1, log.all(List.of()).get(0).at());
    }

    @Test
    void aLinkToAProfileNamesOnlyTheAccount() {
        assertEquals(ALEX.uuid, Rules.linkedPlayer("Look: " + Rules.playerLink(ALEX) + "!"));
        assertNull(Rules.linkedPlayer("lumora:player/0123"));
        assertNull(Rules.linkedPlayer("lumora:player/" + ALEX.uuid + "0"));
        assertNull(Rules.linkedPlayer(null));
    }
}
