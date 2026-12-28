package dev.lumora.social.server;

import dev.lumora.social.Conv;
import dev.lumora.social.model.Privacy.Key;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Who may see and do what, for every combination of friendship, blocks, invisibility and settings. */
class PrivacyTest {
    private static final String A = SocialServerTest.MAX.uuid;
    private static final String B = SocialServerTest.TOBY.uuid;
    private static final String C = SocialServerTest.SARAH.uuid;
    private static final List<Boolean> BOTH = List.of(false, true);

    /** {@code A} looks at {@code B}. */
    private record Case(boolean friends, boolean aBlocks, boolean bBlocks, boolean aHides, boolean bHides, boolean bBadge) {
        boolean blocked() {
            return aBlocks || bBlocks;
        }

        State state() {
            State s = new State();
            for (String u : List.of(A, B, C)) {
                s.users.put(u, new State.User(u, "P" + u.charAt(0)));
            }
            if (friends) {
                s.befriend(A, B, 1);
            }
            if (aBlocks) {
                s.block(A, B, 1);
            }
            if (bBlocks) {
                s.block(B, A, 1);
            }
            s.editSettings(A).presenceMode = aHides ? "invisible" : "online";
            s.editSettings(B).presenceMode = bHides ? "invisible" : "busy";
            s.editSettings(B).showBadge = bBadge;
            return s;
        }
    }

    private static List<Case> cases() {
        List<Case> l = new ArrayList<>();
        for (boolean friends : BOTH) {
            for (boolean aBlocks : BOTH) {
                for (boolean bBlocks : BOTH) {
                    for (boolean aHides : BOTH) {
                        for (boolean bHides : BOTH) {
                            for (boolean bBadge : BOTH) {
                                l.add(new Case(friends, aBlocks, bBlocks, aHides, bHides, bBadge));
                            }
                        }
                    }
                }
            }
        }
        return l;
    }

    @Test
    void whatIsSeenOfAnotherPlayer() {
        for (Case c : cases()) {
            PrivacyService p = new PrivacyService(c.state());
            String what = c.toString();
            boolean reachable = !c.blocked() && !c.bHides;
            assertEquals(reachable, p.seesShared(A, B, "all"), what);
            assertEquals(reachable && c.friends, p.seesShared(A, B, "friends"), what);
            assertFalse(p.seesShared(A, B, "none"), what);
            assertFalse(p.seesShared(A, B, "something new"), what);
            assertEquals(reachable && c.bBadge, p.seesBadge(A, B), what);
            assertEquals(c.friends || c.bBadge, p.seesRank(A, B), what);
            for (Key live : List.of(Key.ONLINE, Key.ACTIVITY, Key.SERVER)) {
                assertEquals(reachable && c.friends, p.may(A, B, live), what);
            }
            assertEquals(reachable && c.friends, p.seesReads(A, B, Conv.dm(A, B)), what);
            assertEquals(reachable, p.seesReads(A, B, Conv.group("gruppe000001")), what);
            // the text and the time are there whether the player is or not
            assertEquals(!c.blocked() && c.friends, p.may(A, B, Key.STATUS_TEXT), what);
            assertEquals(!c.blocked() && c.friends, p.seesLastSeen(A, B), what);
            assertTrue(p.seesProfile(A, B) && p.finds(A, B), "a block must not make a player unknown");
            assertEquals(!reachable, p.hidden(A, B), what);
            // whether the viewer hides makes no difference to what the viewer sees
            assertEquals(c.aHides, p.invisible(A), what);
        }
    }

    @Test
    void whatIsAllowedWithAnotherPlayer() {
        for (Case c : cases()) {
            PrivacyService p = new PrivacyService(c.state());
            String what = c.toString();
            assertEquals(!c.friends ? "msg.friends_only" : c.blocked() ? "msg.not_accepting" : null, p.messageRefusal(A, B), what);
            assertEquals(!c.friends ? "group.friends_only" : c.blocked() ? "group.not_accepting" : null, p.groupRefusal(A, B), what);
            assertEquals(c.friends && !c.blocked() && !c.bHides, p.mayInviteToParty(A, B), what);
        }
    }

    @Test
    void thePlayerItselfSeesEverythingOfItself() {
        for (Case c : cases()) {
            PrivacyService p = new PrivacyService(c.state());
            assertFalse(p.hidden(B, B));
            for (String scope : List.of("all", "friends", "none")) {
                assertTrue(p.seesShared(B, B, scope));
            }
            assertFalse(p.seesBadge(B, B), "the own badge is up to the own client");
            assertFalse(p.mayInviteToParty(B, B));
        }
    }

    @Test
    void whoMayAskForAFriendship() {
        for (Case c : cases()) {
            for (String policy : List.of("everyone", "friends_of_friends", "nobody")) {
                for (boolean common : BOTH) {
                    for (boolean askedFirst : BOTH) {
                        State s = c.state();
                        s.editSettings(B).requestPolicy = policy;
                        if (common) {
                            s.befriend(A, C, 1);
                            s.befriend(B, C, 1);
                        }
                        if (askedFirst) {
                            s.request(B, A, 1, Long.MAX_VALUE);
                        }
                        String expected;
                        if (c.aBlocks) {
                            expected = "friend.blocked_by_you";
                        } else if (askedFirst) {
                            expected = null;
                        } else if (c.bBlocks || policy.equals("nobody")) {
                            expected = "friend.not_accepting"; // the same answer: a block stays private
                        } else if (policy.equals("friends_of_friends") && !common && !c.friends) {
                            expected = "friend.only_friends_of_friends";
                        } else {
                            expected = null;
                        }
                        assertEquals(expected, new PrivacyService(s).requestRefusal(A, B),
                                c + " " + policy + " " + common + " " + askedFirst);
                    }
                }
            }
        }
    }

    @Test
    void nothingIsKnownAboutUnknownPlayers() {
        PrivacyService p = new PrivacyService(new State());
        assertFalse(p.friends(A, B));
        for (Key k : Key.values()) {
            assertFalse(p.may(A, B, k), k.id);
        }
        assertFalse(p.seesProfile(A, B) || p.finds(A, B) || p.seesLastSeen(A, B));
        assertEquals("msg.friends_only", p.messageRefusal(A, B));
        assertEquals("group.friends_only", p.groupRefusal(A, B));
        assertFalse(p.seesShared(A, B, "friends"));
        assertEquals("friend.not_accepting", p.requestRefusal(A, B));
    }
}
