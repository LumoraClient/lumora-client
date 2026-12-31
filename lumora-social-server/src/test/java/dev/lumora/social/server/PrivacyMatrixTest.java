package dev.lumora.social.server;

import dev.lumora.social.model.Privacy;
import dev.lumora.social.model.Privacy.Key;
import dev.lumora.social.model.Privacy.Level;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link PrivacyService#may} for every combination of key, level, relation, exception, block, invisibility and ban, against
 * the rules written down here a second time. A new key is red until it has a line in {@link #RULES}.
 */
class PrivacyMatrixTest {
    private static final String WHO = "a".repeat(32);
    private static final String PLAYER = "b".repeat(32);
    private static final String BRIDGE = "c".repeat(32);
    private static final List<Boolean> BOTH = List.of(false, true);

    /**
     * @param levels      those that can be chosen, the standard first
     * @param live        tells of a connection, so there is nothing of it while invisible
     * @param friendsOnly not for others, whatever is set
     */
    private record Rule(List<String> levels, boolean live, boolean friendsOnly) {
    }

    private static final List<String> ALL_FROM_FRIENDS = List.of("friends", "everyone", "friends_of_friends", "nobody");
    private static final Map<String, Rule> RULES = Map.ofEntries(
            Map.entry("requests", new Rule(List.of("everyone", "friends_of_friends", "nobody"), false, false)),
            Map.entry("search", new Rule(List.of("everyone", "friends_of_friends", "nobody"), false, false)),
            Map.entry("messages", new Rule(List.of("friends", "nobody"), false, true)),
            Map.entry("groups", new Rule(List.of("friends", "nobody"), false, true)),
            Map.entry("online", new Rule(ALL_FROM_FRIENDS, true, false)),
            Map.entry("activity", new Rule(ALL_FROM_FRIENDS, true, false)),
            Map.entry("server", new Rule(ALL_FROM_FRIENDS, true, false)),
            Map.entry("party", new Rule(ALL_FROM_FRIENDS, true, false)),
            Map.entry("last_seen", new Rule(ALL_FROM_FRIENDS, false, false)),
            Map.entry("status_text", new Rule(ALL_FROM_FRIENDS, false, false)),
            Map.entry("profile", new Rule(List.of("everyone", "friends_of_friends", "friends", "nobody"), false, false)),
            Map.entry("about", new Rule(ALL_FROM_FRIENDS, false, false)),
            Map.entry("links", new Rule(ALL_FROM_FRIENDS, false, false)),
            Map.entry("favorite_servers", new Rule(ALL_FROM_FRIENDS, false, false)),
            Map.entry("joined", new Rule(ALL_FROM_FRIENDS, false, false)),
            Map.entry("playtime", new Rule(List.of("nobody", "everyone", "friends_of_friends", "friends"), false, false)),
            Map.entry("stats", new Rule(List.of("nobody", "everyone", "friends_of_friends", "friends"), false, false)),
            Map.entry("discover", new Rule(List.of("nobody", "everyone", "friends_of_friends"), false, false)),
            Map.entry("follow", new Rule(List.of("nobody", "everyone", "friends_of_friends", "friends"), false, false)),
            Map.entry("feed", new Rule(ALL_FROM_FRIENDS, false, false)),
            Map.entry("friend_list", new Rule(List.of("nobody", "everyone", "friends_of_friends", "friends"), false, false)));

    private enum Relation {
        FRIEND, FRIEND_OF_FRIEND, STRANGER;

        boolean within(String level) {
            return switch (level) {
                case "everyone" -> true;
                case "friends_of_friends" -> this != STRANGER;
                case "friends" -> this == FRIEND;
                case "nobody" -> false;
                default -> throw new AssertionError(level);
            };
        }
    }

    private enum Block { NONE, BY_WHO, BY_PLAYER, BOTH }

    private enum Ban { NONE, WHO, PLAYER }

    private record Case(Relation relation, String level, Boolean exception, Block block, boolean invisible, boolean viewerInvisible,
            Ban ban) {
        /** What the player set, without blocks and the like. */
        boolean set(Rule r) {
            return (!r.friendsOnly || relation == Relation.FRIEND) && (exception != null ? exception : relation.within(level));
        }

        boolean allowed(Rule r) {
            return block == Block.NONE && ban != Ban.WHO && !(r.live && (invisible || ban == Ban.PLAYER)) && set(r);
        }
    }

    private static List<Case> cases(Rule r) {
        List<Case> l = new ArrayList<>();
        for (Relation relation : Relation.values()) {
            for (String level : r.levels) {
                for (Boolean exception : Arrays.asList(null, true, false)) {
                    for (Block block : Block.values()) {
                        for (boolean invisible : BOTH) {
                            for (boolean viewerInvisible : BOTH) {
                                for (Ban ban : Ban.values()) {
                                    l.add(new Case(relation, level, exception, block, invisible, viewerInvisible, ban));
                                }
                            }
                        }
                    }
                }
            }
        }
        return l;
    }

    /** Only {@code key} is set as in the case. */
    private static State state(Case c, Key key) {
        State s = new State();
        for (String u : List.of(WHO, PLAYER, BRIDGE)) {
            s.users.put(u, new State.User(u, "P" + u.charAt(0)));
        }
        if (c.relation == Relation.FRIEND) {
            s.befriend(WHO, PLAYER, 1);
        }
        if (c.relation != Relation.STRANGER) {
            s.befriend(WHO, BRIDGE, 1);
            s.befriend(PLAYER, BRIDGE, 1);
        }
        s.level(PLAYER, key, Level.of(c.level));
        if (c.exception != null) {
            s.exception(PLAYER, WHO, key, c.exception);
        }
        if (c.block == Block.BY_WHO || c.block == Block.BOTH) {
            s.block(WHO, PLAYER, 1);
        }
        if (c.block == Block.BY_PLAYER || c.block == Block.BOTH) {
            s.block(PLAYER, WHO, 1);
        }
        s.editSettings(PLAYER).presenceMode = c.invisible ? "invisible" : "online";
        s.editSettings(WHO).presenceMode = c.viewerInvisible ? "invisible" : "busy";
        return s;
    }

    private static PrivacyService service(Case c, State s) {
        String banned = c.ban == Ban.WHO ? WHO : c.ban == Ban.PLAYER ? PLAYER : "";
        return new PrivacyService(s, banned::equals);
    }

    @Test
    void theKeysAndTheirLevelsAreTheOnesAgreedOn() {
        Set<String> keys = new HashSet<>();
        for (Key k : Key.values()) {
            keys.add(k.id);
            Rule r = RULES.get(k.id);
            assertNotNull(r, "a new key needs a rule here: " + k.id);
            assertEquals(new HashSet<>(r.levels), new HashSet<>(k.levels.stream().map(l -> l.id).toList()), k.id);
            assertEquals(r.levels.get(0), k.standard.id, k.id);
            assertEquals(k.standard, Privacy.STANDARD.level(k));
            State s = new State();
            s.users.put(PLAYER, new State.User(PLAYER, "Pb"));
            assertEquals(k.standard, s.level(PLAYER, k), "without a choice");
        }
        assertEquals(RULES.keySet(), keys);
    }

    @Test
    void everyCombination() {
        int n = 0;
        for (Key key : Key.values()) {
            Rule r = RULES.get(key.id);
            for (Case c : cases(r)) {
                PrivacyService p = service(c, state(c, key));
                assertEquals(c.allowed(r), p.may(WHO, PLAYER, key), () -> key + " " + c);
                assertTrue(p.may(PLAYER, PLAYER, key), () -> "the own account: " + key + " " + c);
                n++;
            }
        }
        assertTrue(n > 5000, "cases: " + n);
    }

    /** What one key is set to never changes another one. */
    @Test
    void everyKeyStandsForItself() {
        for (Key set : Key.values()) {
            for (Level level : set.levels) {
                Case c = new Case(Relation.FRIEND_OF_FRIEND, level.id, level == Level.NOBODY, Block.NONE, false, false, Ban.NONE);
                PrivacyService p = service(c, state(c, set));
                for (Key other : Key.values()) {
                    if (other != set) {
                        Rule r = RULES.get(other.id);
                        assertEquals(!r.friendsOnly && Relation.FRIEND_OF_FRIEND.within(r.levels.get(0)), p.may(WHO, PLAYER, other),
                                other + " after " + set + " was set to " + level);
                    }
                }
            }
        }
    }

    @Test
    void anExceptionCountsForOnePlayerOnly() {
        for (Key key : Key.values()) {
            for (boolean allow : BOTH) {
                Case c = new Case(Relation.STRANGER, allow ? "nobody" : RULES.get(key.id).levels.contains("everyone") ? "everyone"
                        : "friends",
                        allow, Block.NONE, false, false, Ban.NONE);
                State s = state(c, key);
                s.befriend(PLAYER, BRIDGE, 1);
                assertEquals(!allow, service(c, s).may(BRIDGE, PLAYER, key), key + " " + allow);
                // and only in one direction
                assertEquals(!RULES.get(key.id).friendsOnly && Relation.STRANGER.within(RULES.get(key.id).levels.get(0)),
                        service(c, s).may(PLAYER, WHO, key), key + " " + allow);
            }
        }
    }

    /** Whether a profile exists and whether a name is found must not change with a block: that would tell of it. */
    @Test
    void aBlockIsNotToldByTheProfileOrTheSearch() {
        for (Case c : cases(RULES.get("profile"))) {
            assertEquals(c.set(RULES.get("profile")), service(c, state(c, Key.PROFILE)).seesProfile(WHO, PLAYER), c.toString());
        }
        for (Case c : cases(RULES.get("search"))) {
            assertEquals(c.set(RULES.get("search")), service(c, state(c, Key.SEARCH)).finds(WHO, PLAYER), c.toString());
        }
    }

    /** The time somebody was seen last tells about the online state, but not that somebody is invisible right now. */
    @Test
    void lastSeenNeedsBothKeys() {
        for (Case c : cases(RULES.get("last_seen"))) {
            for (Level online : Key.ONLINE.levels) {
                State s = state(c, Key.LAST_SEEN);
                s.level(PLAYER, Key.ONLINE, online);
                assertEquals(c.allowed(RULES.get("last_seen")) && c.relation.within(online.id), service(c, s).seesLastSeen(WHO, PLAYER),
                        c + ", online for " + online);
            }
        }
    }

    @Test
    void nothingIsAllowedWithWhatIsUnknown() {
        State s = new State();
        s.users.put(WHO, new State.User(WHO, "Pa"));
        PrivacyService p = new PrivacyService(s);
        for (Key key : Key.values()) {
            assertFalse(p.may(WHO, PLAYER, key), "a player nobody knows: " + key);
        }
        assertFalse(p.may(WHO, BRIDGE, null));
        s.users.put(PLAYER, new State.User(PLAYER, "Pb"));
        assertFalse(p.may(WHO, PLAYER, null), "a key nobody knows");
        assertTrue(p.mutual(WHO, PLAYER).isEmpty());
    }
}
