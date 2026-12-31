package dev.lumora.social.server;

import dev.lumora.social.Conv;
import dev.lumora.social.model.Activity;
import dev.lumora.social.model.Privacy;
import dev.lumora.social.model.Privacy.Key;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/**
 * The only place that says who may see or do what with whom. It knows the rules and the stored state, not the
 * connections: "may see the badge" does not mean that there is one right now. What is unknown means no.
 */
final class PrivacyService {
    /** What tells of a connection right now. For everything else an invisible player is like one who is offline. */
    private static final Set<Key> LIVE = Set.of(Key.ONLINE, Key.ACTIVITY, Key.SERVER, Key.PARTY);
    /** For friends only, whatever is allowed: there are no conversations and groups with strangers yet. */
    private static final Set<Key> FRIENDS_ONLY = Set.of(Key.MESSAGES, Key.GROUPS);

    private final State state;
    private final Predicate<String> banned;

    PrivacyService(State state) {
        this(state, uuid -> false);
    }

    PrivacyService(State state, Predicate<String> banned) {
        this.state = state;
        this.banned = banned;
    }

    /**
     * Whether {@code who} may do or see {@code what} with {@code player}. The first that applies decides: the own account,
     * a ban, a block (whoever made it), invisibility, a rule for this player, the level.
     */
    boolean may(String who, String player, Key what) {
        if (who.equals(player)) {
            return true;
        }
        if (what == null || LIVE.contains(what) && (invisible(player) || banned.test(player))) {
            return false;
        }
        return !banned.test(who) && !blocked(who, player) && permitted(who, player, what);
    }

    /** What the player set, apart from blocks and invisibility. */
    private boolean permitted(String who, String player, Key what) {
        if (!state.users.containsKey(player) || FRIENDS_ONLY.contains(what) && !friends(who, player)) {
            return false;
        }
        Boolean exception = state.exception(player, who, what);
        return exception != null ? exception : byLevel(who, player, what);
    }

    private boolean byLevel(String who, String player, Key what) {
        return switch (state.level(player, what)) {
            case EVERYONE -> true;
            case FRIENDS_OF_FRIENDS -> friends(who, player) || commonFriend(who, player);
            case FRIENDS -> friends(who, player);
            case NOBODY -> false;
        };
    }

    boolean friends(String a, String b) {
        return state.friends.getOrDefault(a, Map.of()).containsKey(b);
    }

    /** Whether one of the two blocked the other. */
    boolean blocked(String a, String b) {
        return state.blocked(a, b);
    }

    /** Whether the player chose to be seen offline. Nothing may reach others then that tells of a connection. */
    boolean invisible(String uuid) {
        return state.settingsOf(uuid).presenceMode.equals("invisible");
    }

    /** Whether nobody without a rule of their own sees the player online: such a time does not count as "last seen". */
    boolean withdrawn(String uuid) {
        return invisible(uuid) || state.level(uuid, Key.ONLINE) == Privacy.Level.NOBODY;
    }

    /** Whether the player lets the viewer see them online. That they are invisible or not there right now does not change the answer. */
    boolean showsOnline(String player, String viewer) {
        return viewer.equals(player) || permitted(viewer, player, Key.ONLINE);
    }

    /**
     * Whether {@code player} looks offline to {@code viewer} whatever is really the case. That a stranger does not see the
     * online state is the standard and no secret to the badge in the game; "nobody" and a rule against the viewer are meant.
     */
    boolean hidden(String viewer, String player) {
        if (viewer.equals(player)) {
            return false;
        }
        Boolean exception = state.exception(player, viewer, Key.ONLINE);
        return blocked(viewer, player) || invisible(player)
                || (exception != null ? !exception : state.level(player, Key.ONLINE) == Privacy.Level.NOBODY);
    }

    /** Cosmetics, emotes and status lines shared with {@code scope}: "all", "friends", anything else is nobody. */
    boolean seesShared(String viewer, String player, String scope) {
        return viewer.equals(player)
                || !hidden(viewer, player) && (scope.equals("all") || scope.equals("friends") && friends(viewer, player));
    }

    /**
     * Whether the viewer sees right now how far the player reads a conversation, which tells that the player is there. A direct
     * one can also be left over from a friendship. In a group the others need not be friends, only nothing may hide the player.
     */
    boolean seesReads(String viewer, String player, String conv) {
        return Conv.isDm(conv) ? may(viewer, player, Key.ONLINE) : !hidden(viewer, player);
    }

    /** The Lumora badge of a player who is in the game with Lumora. */
    boolean seesBadge(String viewer, String player) {
        return !viewer.equals(player) && state.settingsOf(player).showBadge && !hidden(viewer, player);
    }

    /** The Lumora rank on the player card, which says nothing about a connection. That it is gone would tell of a block. */
    boolean seesRank(String viewer, String player) {
        return friends(viewer, player) || state.settingsOf(player).showBadge;
    }

    /**
     * That the account exists, and its name. A block changes nothing about it: a player who was there and suddenly is
     * unknown would tell of it.
     */
    boolean seesProfile(String viewer, String player) {
        return viewer.equals(player) || permitted(viewer, player, Key.PROFILE);
    }

    /**
     * A part of the profile that the player wrote or that never changes. Whoever is blocked sees what any stranger sees: that
     * something public is suddenly gone would tell of the block. Only what was allowed to them alone is over.
     */
    boolean seesPart(String viewer, String player, Key part) {
        if (viewer.equals(player)) {
            return true;
        }
        if (banned.test(player) || !state.users.containsKey(player)) {
            return false;
        }
        Boolean exception = state.exception(player, viewer, part);
        return exception == null || exception && blocked(viewer, player) ? byLevel(viewer, player, part) : exception;
    }

    /**
     * The time a player spends in worlds. It grows only while they are there, so it needs what tells that directly: the online
     * state and the activity.
     */
    boolean seesTime(String viewer, String player, Key part) {
        return viewer.equals(player) || !banned.test(player) && may(viewer, player, part) && permitted(viewer, player, Key.ONLINE)
                && permitted(viewer, player, Key.ACTIVITY);
    }

    /** Whether {@code who} may follow the player: only somebody whose profile they may see, and who lets them. */
    boolean mayFollow(String who, String player) {
        return !who.equals(player) && !blocked(who, player) && permitted(who, player, Key.FOLLOW) && seesProfile(who, player);
    }

    /**
     * An activity of a friend or of somebody the viewer follows. It never tells more than the other settings do, whenever it
     * happened: what comes from being there needs all that says so directly. That the player is invisible right now makes no
     * difference, or it would show.
     */
    boolean seesActivity(String viewer, String player, Activity.Kind kind) {
        if (viewer.equals(player)) {
            return true;
        }
        if (banned.test(player) || !may(viewer, player, Key.FEED) || !friends(viewer, player) && !mayFollow(viewer, player)) {
            return false;
        }
        boolean there = permitted(viewer, player, Key.ONLINE) && permitted(viewer, player, Key.ACTIVITY)
                && permitted(viewer, player, Key.LAST_SEEN);
        return switch (kind) {
            case RANK -> seesRank(viewer, player);
            case COSMETIC -> there;
            case SERVER -> there && permitted(viewer, player, Key.SERVER);
            case MILESTONE -> there && permitted(viewer, player, Key.PLAYTIME);
        };
    }

    /** By the full name, for a friend request. The same goes for a block. */
    boolean finds(String who, String player) {
        return permitted(who, player, Key.SEARCH);
    }

    /**
     * When the player was online last. Only together with the online state, or the time would tell what that hides. Not
     * while invisible: whoever is really offline does not hide it either.
     */
    boolean seesLastSeen(String viewer, String player) {
        return may(viewer, player, Key.LAST_SEEN) && (viewer.equals(player) || permitted(viewer, player, Key.ONLINE));
    }

    /** Friends both have, as far as both let others see such a thing; by uuid, in no order. */
    List<String> mutual(String a, String b) {
        List<String> l = new ArrayList<>();
        if (!a.equals(b) && may(a, b, Key.FRIEND_LIST) && may(b, a, Key.FRIEND_LIST)) {
            Map<String, Long> few = few(a, b);
            Map<String, Long> many = few == friendsOf(a) ? friendsOf(b) : friendsOf(a);
            few.keySet().stream().filter(many::containsKey).forEach(l::add);
        }
        return l;
    }

    /**
     * Why {@code from} may not write to {@code to}, also not a new text for an old message, as the code of the refusal;
     * null if they may.
     */
    String messageRefusal(String from, String to) {
        return !friends(from, to) ? "msg.friends_only" : may(from, to, Key.MESSAGES) ? null : "msg.not_accepting";
    }

    /** The same for putting {@code to} into a group. */
    String groupRefusal(String from, String to) {
        return !friends(from, to) ? "group.friends_only" : may(from, to, Key.GROUPS) ? null : "group.not_accepting";
    }

    /**
     * Whether an invitation may tell that this account exists. Only what the player set and a friendship count: that a block, a
     * ban or the online state changes the answer would tell of these.
     */
    boolean knownForParty(String from, String to) {
        return friends(from, to) || seesProfile(from, to) || permitted(from, to, Key.PARTY);
    }

    boolean mayInviteToParty(String from, String to) {
        return !from.equals(to) && !hidden(from, to) && may(from, to, Key.PARTY);
    }

    /**
     * Why {@code from} may not ask {@code to} for a friendship, as the code of the refusal; null if they may. Whoever was
     * asked first may always answer with a request.
     */
    String requestRefusal(String from, String to) {
        if (state.blocks.getOrDefault(from, Map.of()).containsKey(to)) {
            return "friend.blocked_by_you";
        }
        if (state.asked(to, from) || may(from, to, Key.REQUESTS)) {
            return null;
        }
        // blocked by the other and a rule against the player look exactly like "accepts no requests"
        return !blocked(from, to) && state.exception(to, from, Key.REQUESTS) == null
                && state.level(to, Key.REQUESTS) == Privacy.Level.FRIENDS_OF_FRIENDS
                ? "friend.only_friends_of_friends" : "friend.not_accepting";
    }

    private Map<String, Long> friendsOf(String uuid) {
        return state.friends.getOrDefault(uuid, Map.of());
    }

    /** The shorter list of the two. */
    private Map<String, Long> few(String a, String b) {
        return friendsOf(a).size() <= friendsOf(b).size() ? friendsOf(a) : friendsOf(b);
    }

    /** At most as much work as the shorter list is long. */
    private boolean commonFriend(String a, String b) {
        Map<String, Long> few = few(a, b);
        Map<String, Long> many = few == friendsOf(a) ? friendsOf(b) : friendsOf(a);
        return few.keySet().stream().anyMatch(many::containsKey);
    }
}
