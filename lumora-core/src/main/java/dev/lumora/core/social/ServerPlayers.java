package dev.lumora.core.social;

import dev.lumora.api.game.WorldAccess;
import dev.lumora.social.Rules;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Who plays on the same server, read from the tab list and the players nearby once a second for everybody who asks. Only
 * real accounts count (UUID version 4; the NPCs of servers and players without a Minecraft account have others). This
 * says nothing about Lumora: a friend who hides from the server's list is not here, one who is invisible in Lumora is.
 */
public final class ServerPlayers {
    private static final long READ_NS = 900_000_000L;
    /** Nearby players come first. */
    static final int NEARBY = 64;

    private volatile Set<String> uuids = Set.of();
    private volatile List<UUID> players = List.of();
    private long readAt;
    private boolean read;

    /** Client thread; reads the game again if the last time is a second ago. */
    public void refresh(WorldAccess world) {
        long now = System.nanoTime();
        if (read && now - readAt < READ_NS) {
            return;
        }
        read = true;
        readAt = now;
        Set<UUID> all = new LinkedHashSet<>();
        Set<String> tab = new HashSet<>();
        if (world != null) {
            for (WorldAccess.PlayerInfo p : world.players(NEARBY)) {
                if (p.id() != null && p.id().version() == 4) {
                    all.add(p.id());
                }
            }
            for (WorldAccess.TabEntry e : world.tabList()) {
                String u = e.id() == null || e.id().version() != 4 ? null : Rules.uuid(e.id().toString());
                if (u != null) {
                    all.add(e.id());
                    tab.add(u);
                }
            }
        }
        if (!tab.equals(uuids)) {
            uuids = tab;
        }
        players = new ArrayList<>(all);
    }

    void clear() {
        read = false;
        uuids = Set.of();
        players = List.of();
    }

    /** The players in the tab list (UUIDs without dashes); the same set until somebody comes or goes. */
    public Set<String> uuids() {
        return uuids;
    }

    /** Players nearby, then the others of the tab list. */
    List<UUID> players() {
        return players;
    }

    public boolean contains(String uuid) {
        return uuids.contains(uuid);
    }
}
