package dev.lumora.social.server;

import com.google.gson.JsonObject;
import dev.lumora.social.Conv;
import dev.lumora.social.Js;
import dev.lumora.social.model.Profile;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Warnings, mutes and bans; {@link SanctionPgTest} runs the same with PostgreSQL. */
class SanctionTest extends ServerFixture {
    private static long in(long ms) {
        return System.currentTimeMillis() + ms;
    }

    private long punish(String kind, long expires) throws Exception {
        return Js.num(api.sanction(MOD.uuid, TOBY.uuid, kind, "Spam im Chat", expires), "id", 0);
    }

    private void startWithModerator() throws Exception {
        start();
        login(MOD);
        rank(MOD, "team");
    }

    @Test
    void aMuteForbidsWhatReachesOthersAndEndsByItself() throws Exception {
        startWithModerator();
        RawClient max = login(MAX);
        RawClient toby = login(TOBY);
        befriend(max, MAX, toby, TOBY);
        String dm = Conv.dm(MAX.uuid, TOBY.uuid);
        String group = group(toby, "Tobys Gruppe");
        send(toby, dm, "vorher");
        long id = Js.num(Js.obj(toby.await("msg"), "message"), "id", 0);
        toby.ok("{\"op\":\"status.set\",\"key\":\"song\",\"text\":\"Lied\",\"scope\":\"all\"}");

        long end = in(8_000);
        punish("mute", end);
        assertEquals(end, Js.num(awaitLast(toby, "account", o -> Js.num(o, "mutedUntil", 0) != 0), "mutedUntil", 0));
        for (String forbidden : List.of(message(dm, "nein"),
                "{\"op\":\"msg.edit\",\"conv\":\"" + dm + "\",\"id\":" + id + ",\"text\":\"anders\"}",
                "{\"op\":\"status.set\",\"key\":\"song\",\"text\":\"Text\",\"scope\":\"all\"}",
                "{\"op\":\"group.create\",\"name\":\"Neu\"}",
                "{\"op\":\"group.update\",\"id\":\"" + group + "\",\"name\":\"Neu\"}",
                "{\"op\":\"group.add\",\"id\":\"" + group + "\",\"uuid\":\"" + MAX.uuid + "\"}",
                "{\"op\":\"group.role.save\",\"id\":\"" + group + "\",\"role\":{\"name\":\"Neu\"}}",
                "{\"op\":\"party.invite\",\"uuid\":\"" + MAX.uuid + "\"}",
                "{\"op\":\"friend.request\",\"name\":\"" + MOD.name + "\"}")) {
            assertEquals("account.muted_until", toby.refused(forbidden), forbidden);
        }
        assertEquals(String.valueOf(end), last(toby, "error").getAsJsonArray("args").get(0).getAsString());
        max.ok("{\"op\":\"status.get\",\"key\":\"song\",\"uuids\":[\"" + TOBY.uuid + "\"]}");
        assertTrue(Js.obj(last(max, "ok"), "statuses").keySet().isEmpty(), "the shared line is gone as well");
        // reading, taking back and leaving stay possible, and nobody is told an error for what addons send
        toby.ok("{\"op\":\"msg.history\",\"conv\":\"" + dm + "\"}");
        toby.ok("{\"op\":\"msg.delete\",\"conv\":\"" + dm + "\",\"id\":" + id + "}");
        toby.ok("{\"op\":\"status.set\",\"key\":\"song\",\"text\":\"\",\"scope\":\"all\"}");
        int errors = all(toby, "error").size();
        toby.send("{\"op\":\"status.set\",\"key\":\"song\",\"text\":\"Text\",\"scope\":\"all\"}");
        toby.ok("{\"op\":\"group.leave\",\"id\":\"" + group + "\"}");
        assertEquals(errors, all(toby, "error").size());

        awaitLast(toby, "account", o -> Js.num(o, "mutedUntil", -5) == 0);
        send(toby, dm, "nachher");
    }

    @Test
    void aMuteForGoodSurvivesARestartUntilItIsLifted() throws Exception {
        startWithModerator();
        login(TOBY);
        long id = punish("mute", 0);
        restart();
        RawClient toby = login(TOBY);
        assertEquals(-1, Js.num(toby.await("account"), "mutedUntil", 0));
        assertEquals("account.muted", toby.refused("{\"op\":\"group.create\",\"name\":\"Neu\"}"));
        assertTrue(api.lift(MOD.uuid, id));
        assertFalse(api.lift(MOD.uuid, id), "only once");
        awaitLast(toby, "account", o -> Js.num(o, "mutedUntil", -5) == 0);
        group(toby, "Neu");
        restart();
        assertEquals(0, Js.num(login(TOBY).await("account"), "mutedUntil", -5));
    }

    @Test
    void aBanEndsAllConnectionsAtOnceAndSurvivesARestart() throws Exception {
        startWithModerator();
        RawClient game = login(TOBY);
        RawClient launcher = login(TOBY);
        long id = punish("ban", 0);
        for (RawClient c : List.of(game, launcher)) {
            assertEquals("account.banned", Js.str(c.await("rejected"), "code", ""));
        }
        assertEquals("account.banned", rejected(TOBY));
        restart();
        assertEquals("account.banned", rejected(TOBY));
        JsonObject me = api.me(TOBY.uuid);
        assertEquals("ban", Js.list(me, "sanctions", s -> Js.str(s, "kind", "")).get(0), "still an account with rights");
        assertTrue(api.lift(MOD.uuid, id));
        login(TOBY);
    }

    /** What the administrator does with --ban while the server runs. */
    void lockOut(Profile p) throws Exception {
        Files.writeString(data.resolve("banned.json"), "{\"" + p.uuid + "\": \"\"}");
    }

    /** For friends a ban looks like the end of the connection, also with clients that know only the presence. */
    @Test
    void friendsSeeABannedPlayerGoOffline() throws Exception {
        startWithModerator();
        for (Profile banned : List.of(TOBY, SARAH)) {
            RawClient player = login(banned);
            RawClient old = login(MAX);
            befriend(player, banned, old, MAX);
            try (RawClient modern = RawClient.login(server.port(), MAX, List.of("status"))) {
                player.ok("{\"op\":\"privacy.set\",\"key\":\"last_seen\",\"level\":\"nobody\"}");
                player.send("{\"op\":\"presence\",\"presence\":{\"state\":\"MULTIPLAYER\",\"detail\":\"mc.example.org\"}}");
                for (RawClient c : List.of(old, modern)) {
                    awaitLast(c, "presence", o -> "MULTIPLAYER".equals(Js.str(Js.obj(o, "presence"), "state", "")));
                }
                if (banned == TOBY) {
                    punish("ban", 0);
                } else {
                    lockOut(banned);
                    api.sanction(MOD.uuid, MAX.uuid, "warning", "x", 0); // reads the store again
                }
                player.await("rejected");
                for (RawClient c : List.of(old, modern)) {
                    JsonObject o = awaitLast(c, "presence", x -> "OFFLINE".equals(Js.str(Js.obj(x, "presence"), "state", "")));
                    assertEquals(banned.uuid, Js.str(o, "uuid", ""));
                }
            }
        }
    }

    @Test
    void aBanWithAnEndEndsByItselfAlsoAfterARestart() throws Exception {
        startWithModerator();
        login(TOBY);
        punish("ban", in(6_000));
        restart();
        assertEquals("account.banned", rejected(TOBY));
        SocialServerTest.await(() -> Js.list(api.me(TOBY.uuid), "sanctions", s -> s).isEmpty(), "the end of the ban");
        login(TOBY);
    }

    @Test
    void onlyLowerRanksAndNeverOneself() throws Exception {
        start();
        for (var p : List.of(MOD, MAX, SARAH, TOBY)) {
            login(p);
        }
        rank(MOD, "team");
        rank(MAX, "team");
        rank(SARAH, "founder");
        refused("sanction.rank", () -> api.sanction(MOD.uuid, MAX.uuid, "mute", "x", 0));
        refused("sanction.rank", () -> api.sanction(MOD.uuid, SARAH.uuid, "warning", "x", 0));
        refused("sanction.self", () -> api.sanction(MOD.uuid, MOD.uuid, "warning", "x", 0));
        refused("not_allowed", () -> api.sanction(TOBY.uuid, MOD.uuid, "warning", "x", 0));
        long own = Js.num(api.sanction(SARAH.uuid, MOD.uuid, "mute", "x", 0), "id", 0);
        refused("sanction.self", () -> api.lift(MOD.uuid, own));
        refused("sanction.rank", () -> api.lift(MAX.uuid, own));
        assertTrue(api.lift(SARAH.uuid, own));
        assertFalse(api.lift(MOD.uuid, 999_999));

        api.sanction(SARAH.uuid, MAX.uuid, "ban", "x", 0);
        refused("not_allowed", () -> api.sanction(MAX.uuid, TOBY.uuid, "mute", "x", 0));
    }

    @Test
    void onlyCompletePunishmentsOfKnownAccounts() throws Exception {
        startWithModerator();
        login(TOBY);
        refused("sanction.invalid", () -> api.sanction(MOD.uuid, TOBY.uuid, "exile", "x", 0));
        refused("sanction.invalid", () -> api.sanction(MOD.uuid, TOBY.uuid, "mute", " \n", 0));
        refused("sanction.invalid", () -> api.sanction(MOD.uuid, TOBY.uuid, "mute", "x", in(-1)));
        refused("player.unknown", () -> api.sanction(MOD.uuid, SARAH.uuid, "mute", "x", 0));
        store.broken = true;
        assertThrows(IOException.class, () -> punish("mute", 0));
        assertEquals(List.of(), Js.list(api.me(TOBY.uuid), "sanctions", s -> s), "what is not stored does not count");
    }

    @Test
    void aWarningIsToldAndEverythingIsListed() throws Exception {
        startWithModerator();
        RawClient toby = login(TOBY);
        long first = punish("warning", 0);
        JsonObject notice = toby.await("notice");
        assertEquals("account.warned", Js.str(notice, "code", ""));
        assertEquals("Spam im Chat", notice.getAsJsonArray("args").get(0).getAsString());
        long second = punish("mute", 0);
        api.lift(MOD.uuid, second);

        List<JsonObject> all = Js.list(api.sanctions(TOBY.uuid), "sanctions", s -> s);
        assertEquals(List.of(second, first), all.stream().map(s -> Js.num(s, "id", 0)).toList(), "newest first");
        assertEquals(MOD.uuid, Js.str(all.get(0), "liftedBy", ""));
        assertTrue(Js.num(all.get(0), "lifted", 0) > 0);
        assertTrue(all.get(1).get("lifted").isJsonNull());
        assertEquals(MOD.uuid, Js.str(all.get(1), "by", ""));
        JsonObject me = api.me(TOBY.uuid);
        assertEquals(1, Js.list(me, "sanctions", s -> s).size(), "only what is in force");
        assertFalse(me.toString().contains(MOD.uuid), "not who it was");
    }
}
