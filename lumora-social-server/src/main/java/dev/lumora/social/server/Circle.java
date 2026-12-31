package dev.lumora.social.server;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.SortedMap;
import java.util.TreeMap;

/**
 * What the server knows of an encrypted group ({@code docs/social-e2ee/GROUPS.md}): who is in it and what they may do, but not
 * what it is called. Never changed, always replaced ({@link #edit}).
 *
 * @param owner   null after the owner left, until the members have settled who follows
 * @param roles   the rights by the number of the role
 * @param members in the order in which they came
 * @param invites those who may come in and did not answer yet
 * @param links   by their ID
 */
record Circle(String owner, long created, SortedMap<Integer, Integer> roles, Map<String, Member> members, Map<String, Invite> invites,
              Map<String, Link> links) {
    static final int OWNER = 0;
    static final int ADMIN = 1;
    static final int MODERATOR = 2;
    static final int MEMBER = 3;

    static final int INVITE = 1;
    static final int KICK = 2;
    static final int ROLES = 4;
    static final int INFO = 8;
    static final int LINKS = 16;
    static final int PIN = 32;
    static final int DELETE = 64;
    static final int ALL = 127;

    /**
     * @param link  the link the member came with, or null
     * @param proof that the member had its code, for the device that lets the member in; the server cannot check it
     */
    record Member(int role, long joined, String link, byte[] proof) {
        Member as(int role) {
            return new Member(role, joined, link, proof);
        }
    }

    /** @param by null if that account was deleted */
    record Invite(String by, int role, long until) {
        Invite as(int role) {
            return new Invite(by, role, until);
        }
    }

    /**
     * @param data what somebody with the code sees of the group, encrypted
     * @param uses how many may come with it, 0 for any number
     */
    record Link(String by, byte[] data, int uses, int used, long until) {
        boolean open(long now) {
            return now < until && (uses == 0 || used < uses);
        }
    }

    /** A new one with nobody but its owner. */
    static Circle of(String owner, long now) {
        Draft d = new Draft(owner, now);
        d.roles.putAll(Map.of(OWNER, ALL, ADMIN, ALL, MODERATOR, INVITE | KICK | PIN | DELETE, MEMBER, 0));
        d.members.put(owner, new Member(OWNER, now, null, null));
        return d.done();
    }

    int rights(int role) {
        return role == OWNER ? ALL : roles.getOrDefault(role, 0);
    }

    int rights(String uuid) {
        Member m = members.get(uuid);
        return m == null ? 0 : rights(m.role);
    }

    boolean may(String uuid, int right) {
        return (rights(uuid) & right) != 0;
    }

    /** Whether a member may hand out these rights or take them away: they are really less than the own ones. */
    boolean over(String uuid, int rights) {
        int mine = rights(uuid);
        return uuid.equals(owner) || rights != mine && (rights & ~mine) == 0;
    }

    Draft edit() {
        Draft d = new Draft(owner, created);
        d.roles.putAll(roles);
        d.members.putAll(members);
        d.invites.putAll(invites);
        d.links.putAll(links);
        return d;
    }

    /** The next version of one. */
    static final class Draft {
        String owner;
        private final long created;
        final TreeMap<Integer, Integer> roles = new TreeMap<>();
        final Map<String, Member> members = new LinkedHashMap<>();
        final Map<String, Invite> invites = new LinkedHashMap<>();
        final Map<String, Link> links = new LinkedHashMap<>();

        Draft(String owner, long created) {
            this.owner = owner;
            this.created = created;
        }

        Circle done() {
            return new Circle(owner, created, Collections.unmodifiableSortedMap(roles), Collections.unmodifiableMap(members),
                    Collections.unmodifiableMap(invites), Collections.unmodifiableMap(links));
        }
    }
}
