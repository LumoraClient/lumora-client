package dev.lumora.social.server;

import com.google.gson.JsonObject;
import dev.lumora.social.Conv;
import dev.lumora.social.Js;
import dev.lumora.social.Rules;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Limits that are changed while the server runs. */
class LimitsTest extends ServerFixture {
    @Override
    void start() throws Exception {
        rank(MOD, "founder");
        super.start();
    }

    private JsonObject setting(String key) {
        return Js.list(api.settings(), "settings", s -> s).stream().filter(s -> key.equals(Js.str(s, "key", ""))).findFirst().orElseThrow();
    }

    private long value(String key) {
        return Js.num(setting(key), "value", -1);
    }

    @Test
    void everyLimitHasAUsefulRange() {
        Set<String> keys = new HashSet<>();
        for (LimitService.Limit l : LimitService.Limit.values()) {
            assertTrue(keys.add(l.key), l.key + " twice");
            assertTrue(l.min <= l.standard() && l.standard() <= l.max, l.key);
            assertTrue(l.key.length() <= 64);
            assertTrue(l.windowMs == 0 || Texts.has(l.code), l.key);
        }
        List<String> shown = Js.list(new LimitService().json(), "settings", s -> Js.str(s, "key", ""));
        assertEquals(shown.stream().sorted().toList(), shown);
        assertEquals(keys, Set.copyOf(shown));
    }

    @Test
    void aChangeWorksAtOnceAndAfterARestart() throws Exception {
        start();
        RawClient max = login(MAX);
        assertEquals(30, value("groups.max"));
        api.changeSetting(MOD.uuid, "groups.max", 1);
        group(max, "Eins");
        assertEquals("group.too_many", max.refused("{\"op\":\"group.create\",\"name\":\"Zwei\"}"));
        restart();
        assertEquals(1, value("groups.max"));
        max = login(MAX);
        assertEquals("group.too_many", max.refused("{\"op\":\"group.create\",\"name\":\"Zwei\"}"));
        api.changeSetting(MOD.uuid, "groups.max", 30); // the standard again: nothing is kept
        assertEquals(Map.of(), store.accounts().settings());
        group(max, "Zwei");
    }

    @Test
    void onlyKnownKeysAndValuesInTheirRange() throws Exception {
        start();
        refused("limits.unknown_key", () -> api.changeSetting(MOD.uuid, "groups.colour", 1));
        for (long v : new long[]{Long.MIN_VALUE, -1, 0, 201, Long.MAX_VALUE}) {
            refused("limits.out_of_range", () -> api.changeSetting(MOD.uuid, "groups.max", v));
        }
        assertEquals(30, value("groups.max"));
    }

    /** The right counts at the moment it is used, not when somebody looked at it. */
    @Test
    void onlyWhoMayDoItRightNow() throws Exception {
        start();
        for (String rank : List.of("team", "user")) {
            rank(MOD, rank);
            refused("not_allowed", () -> api.changeSetting(MOD.uuid, "groups.max", 5));
        }
        refused("not_allowed", () -> api.changeSetting(TOBY.uuid, "groups.max", 5));
        assertEquals(30, value("groups.max"));
    }

    /** It changes every friend at once, so it is allowed less often than sorting a single one. */
    @Test
    void theWholeOrderHasALimitOfItsOwn() throws Exception {
        start();
        api.changeSetting(MOD.uuid, "rate.friends.order", 1);
        RawClient max = login(MAX);
        String order = "{\"op\":\"friend.order\",\"uuids\":[]}";
        max.ok(order);
        assertEquals("rate.changes", max.refused(order));
        max.ok("{\"op\":\"friend.folder.save\",\"position\":0,\"color\":0,\"icon\":\"\"}");
    }

    /** A longer one than the server takes would end the connection. */
    @Test
    void theOrderOfAllFriendsFitsIntoOneFrame() {
        List<String> uuids = java.util.Collections.nCopies((int) LimitService.Limit.FRIENDS.max, MAX.uuid);
        String order = Js.op("friend.order").put("rid", Long.MAX_VALUE).put("uuids", Js.array(uuids, Js::prim)).toString();
        assertTrue(order.length() < 64 * 1024, "characters: " + order.length());
    }

    @Test
    void whatCannotBeStoredDoesNotApply() throws Exception {
        start();
        store.broken = true;
        assertThrows(IOException.class, () -> api.changeSetting(MOD.uuid, "groups.max", 5));
        assertEquals(30, value("groups.max"));
    }

    @Test
    void senselessStoredValuesCountAsNotSet() throws Exception {
        try (FileStore s = new FileStore(data)) {
            s.saveSetting("friends.max", 999_999L, null);
            s.saveSetting("groups.max", 7L, null);
            s.saveSetting("of.another.version", 7L, null);
        }
        start();
        assertEquals(Rules.FRIENDS_MAX, value("friends.max"));
        assertEquals(7, value("groups.max"));
    }

    @Test
    void ratesCountOverAllConnectionsAndSayWhenItWorksAgain() throws Exception {
        start();
        RawClient one = login(MAX);
        RawClient two = login(MAX);
        api.changeSetting(MOD.uuid, "rate.friends.requests", 2);
        assertEquals("friend.unknown_player", one.refused("{\"op\":\"friend.request\",\"name\":\"Niemand\"}"));
        assertEquals("friend.unknown_player", two.refused("{\"op\":\"friend.request\",\"name\":\"Niemand\"}"));
        assertFalse(last(two, "error").has("retryAfter"), "waiting does not help");
        for (RawClient c : List.of(one, two)) {
            assertEquals("rate.friend_requests", c.refused("{\"op\":\"friend.request\",\"name\":\"Niemand\"}"));
            long after = Js.num(last(c, "error"), "retryAfter", 0);
            assertTrue(after > 0 && after <= 60_001, "retryAfter " + after);
        }
        RawClient other = login(TOBY);
        assertEquals("friend.unknown_player", other.refused("{\"op\":\"friend.request\",\"name\":\"Niemand\"}"));
    }

    @Test
    void aLoweredRateWaitsUntilEnoughIsOver() {
        LimitService limits = new LimitService();
        LimitService.Limit l = LimitService.Limit.RATE_GROUPS;
        for (int i = 0; i < l.standard(); i++) {
            limits.take(MAX.uuid, l);
        }
        limits.set(l, 1);
        Hub.Refusal r = assertThrows(Hub.Refusal.class, () -> limits.take(MAX.uuid, l));
        long after = Js.num(Js.object(Hub.error(1, r)), "retryAfter", 0);
        assertTrue(after > l.windowMs - 5_000 && after <= l.windowMs + 1, "all of them have to be over: " + after);
        limits.take(TOBY.uuid, l);
    }

    @Test
    void lengthsAreToldAndChecked() throws Exception {
        start();
        api.changeSetting(MOD.uuid, "messages.length.max", 20);
        RawClient max = login(MAX);
        RawClient toby = login(TOBY);
        befriend(max, MAX, toby, TOBY);
        JsonObject limits = Js.obj(max.await("welcome"), "limits");
        assertEquals(20, Js.num(limits, "message", 0));
        assertEquals(Rules.GROUP_NAME_MAX, Js.num(limits, "groupName", 0));
        String conv = Conv.dm(MAX.uuid, TOBY.uuid);
        send(max, conv, "x".repeat(20));
        assertEquals("msg.too_long", max.refused(message(conv, "x".repeat(21))), "never cut unnoticed");
    }

    @Test
    void statusLinesOfOneConnectionAreLimited() throws Exception {
        start();
        api.changeSetting(MOD.uuid, "status.keys.max", 2);
        RawClient max = login(MAX);
        String set = "{\"op\":\"status.set\",\"key\":\"%s\",\"text\":\"%s\",\"scope\":\"all\"}";
        max.ok(set.formatted("a", "1"));
        max.ok(set.formatted("b", "1"));
        assertEquals("status.too_many", max.refused(set.formatted("c", "1")));
        max.ok(set.formatted("b", "2"));
        max.ok(set.formatted("a", ""));
        max.ok(set.formatted("c", "1"));
    }

    /** Clients send these without asking for an answer and would show an error the player cannot understand. */
    @Test
    void tooManyPresencesAreDroppedSilently() throws Exception {
        start();
        api.changeSetting(MOD.uuid, "rate.presence", 30);
        RawClient max = login(MAX);
        for (int i = 0; i < 35; i++) {
            max.send("{\"op\":\"presence\",\"presence\":{\"state\":\"MULTIPLAYER\",\"detail\":\"s" + i + "\"}}");
        }
        max.ok("{\"op\":\"settings.set\",\"showBadge\":true}");
        assertEquals(List.of(), all(max, "error"));
    }
}
