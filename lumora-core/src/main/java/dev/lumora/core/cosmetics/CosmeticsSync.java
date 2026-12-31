package dev.lumora.core.cosmetics;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.lumora.api.game.WorldAccess;
import dev.lumora.social.Rules;
import dev.lumora.social.SocialClient;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * Shows the cosmetics and emotes of other Lumora players through the Lumora Social server (the address set in the
 * launcher under "Friends"): this client publishes what it wears (built-in cosmetics with variant and offset, with
 * the chosen visibility), tells the server which players are near it and gets their loadouts, then only changes;
 * an own emote goes to the players nearby, nothing is stored. Players without Lumora or on another social server
 * simply have no data and are drawn as usual. The local preview never goes through here.
 * <p>
 * Network use: the own loadout when it changes (and once after a login; while a setting of a cosmetic is being
 * changed only after a moment of rest), the list of nearby players when it changes (checked every second, at most
 * every two seconds), one message per emote start or stop.
 */
public final class CosmeticsSync implements Cosmetics.RemoteSource, SocialClient.CosmeticsListener {
    /** Players further away do not get an emote (blocks). */
    static final double EMOTE_RANGE = 48;
    /** Nearest players watched at most; the rest up to the server's limit is filled from the tab list (titles). */
    static final int WATCH_LIMIT = 64;
    static final long WATCH_MIN_MS = 2000;
    /** A changed option is sent when nothing was changed for this long (a slider is dragged). */
    static final long QUIET_MS = 1500;
    /** At least this long between two loadouts: the server takes 30 a minute. */
    static final long PUBLISH_MIN_MS = 2500;

    /**
     * A chosen skin travels in front of the variant, {@code skin-<player>[-<variant>]}: servers pass on only the fields they
     * know, and older clients take an unknown variant for the first one and show the wearer's skin.
     */
    static final String SKIN = "skin-";

    private final Cosmetics cosmetics;
    private final Supplier<SocialClient> client;
    private final Supplier<WorldAccess> world;
    private final Map<UUID, List<Cosmetics.Worn>> loadouts = new ConcurrentHashMap<>();
    private final Map<UUID, RemoteEmote> emotes = new ConcurrentHashMap<>();
    private SocialClient listening;
    private Set<String> watched;
    private long lastWatch;
    private JsonArray published;
    private String publishedScope;
    private long lastPublish;
    private int ticks;
    private volatile String scope = "all";
    private volatile boolean enabled = true;

    record RemoteEmote(EmoteDefinition emote, double start) {
    }

    public CosmeticsSync(Cosmetics cosmetics, Supplier<SocialClient> client, Supplier<WorldAccess> world) {
        this.cosmetics = cosmetics;
        this.client = client;
        this.world = world;
    }

    /** Who sees the own cosmetics and emotes: "all", "friends" or "none"; {@code enabled} false sends nothing. */
    public void configure(boolean enabled, String scope) {
        this.enabled = enabled;
        this.scope = Rules.statusScope(scope);
        ticks = 19; // publish with the next tick
    }

    // --- RemoteSource (render thread)

    @Override
    public Collection<Cosmetics.Worn> loadout(UUID player) {
        List<Cosmetics.Worn> l = loadouts.get(player);
        return l == null ? List.of() : l;
    }

    @Override
    public EmoteDefinition emote(UUID player) {
        RemoteEmote e = emotes.get(player);
        return e == null ? null : e.emote;
    }

    @Override
    public boolean syncedEmotes() {
        for (RemoteEmote e : emotes.values()) {
            if (e.emote.sync() != SyncType.NONE) {
                return true;
            }
        }
        return false;
    }

    @Override
    public double emoteStart(UUID player) {
        RemoteEmote e = emotes.get(player);
        return e == null ? 0 : e.start;
    }

    // --- pushes from the server (WebSocket thread)

    @Override
    public void loadout(String uuid, JsonArray loadout) {
        UUID id = uuid(uuid);
        if (id == null) {
            return;
        }
        List<Cosmetics.Worn> l = parse(loadout);
        if (l.isEmpty()) {
            loadouts.remove(id);
        } else {
            loadouts.put(id, l);
        }
    }

    @Override
    public void emote(String uuid, String emoteId) {
        UUID id = uuid(uuid);
        if (id == null) {
            return;
        }
        EmoteDefinition e = emoteId == null || emoteId.isEmpty() ? null : cosmetics.registry().emote(emoteId);
        if (e == null || e.custom()) {
            emotes.remove(id);
        } else {
            emotes.put(id, new RemoteEmote(e, Cosmetics.now()));
        }
    }

    // --- client thread

    /** Every client tick. */
    public void tick() {
        if (++ticks < 20) {
            return;
        }
        ticks = 0;
        SocialClient c = client.get();
        if (c == null || c.status() != SocialClient.Status.ONLINE) {
            watched = null;
            if (!loadouts.isEmpty() || !emotes.isEmpty()) {
                loadouts.clear();
                emotes.clear();
            }
            return;
        }
        if (c != listening) {
            c.setCosmeticsListener(this);
            listening = c;
            watched = null;
        }
        JsonArray own = enabled ? ownLoadout() : new JsonArray();
        String to = enabled ? scope : "none";
        if (mayPublish(own, to, System.currentTimeMillis())) {
            c.setCosmetics(own, to);
        }
        watchNearby(c);
    }

    /** Whether to hand this loadout to the server now; it only sends what is new. */
    boolean mayPublish(JsonArray own, String to, long now) {
        if (!own.equals(published) || !to.equals(publishedScope)) {
            // who may see them counts at once
            if (to.equals(publishedScope) && (now - cosmetics.state().touched() < QUIET_MS || now - lastPublish < PUBLISH_MIN_MS)) {
                return false; // asked again with the next second
            }
            published = own;
            publishedScope = to;
            lastPublish = now;
        }
        return true;
    }

    private void watchNearby(SocialClient c) {
        WorldAccess w = world.get();
        Set<String> near = new TreeSet<>();
        if (w != null) {
            for (WorldAccess.PlayerInfo p : w.players(WATCH_LIMIT)) {
                String u = Rules.uuid(p.id().toString());
                if (u != null) {
                    near.add(u);
                }
            }
        }
        if (w != null) {
            for (WorldAccess.TabEntry p : w.tabList()) {
                if (near.size() >= Rules.COSMETICS_WATCH_MAX) {
                    break;
                }
                // NPCs of servers use other UUID versions: no real players
                String u = p.id() == null || p.id().version() != 4 ? null : Rules.uuid(p.id().toString());
                if (u != null) {
                    near.add(u);
                }
            }
        }
        long now = System.currentTimeMillis();
        if (near.equals(watched) || now - lastWatch < WATCH_MIN_MS) {
            return;
        }
        watched = near;
        lastWatch = now;
        // forget players that left; their emotes too
        loadouts.keySet().removeIf(id -> !near.contains(Rules.uuid(id.toString())));
        emotes.keySet().removeIf(id -> !near.contains(Rules.uuid(id.toString())));
        c.watchCosmetics(near).thenAccept(found -> {
            for (Map.Entry<String, JsonArray> e : found.entrySet()) {
                loadout(e.getKey(), e.getValue());
            }
        }).exceptionally(t -> null);
    }

    /** The own emote started ({@code e}) or stopped ({@code null}): tell the players nearby. */
    public void ownEmote(EmoteDefinition e) {
        SocialClient c = client.get();
        if (!enabled || c == null || c.status() != SocialClient.Status.ONLINE || e != null && e.custom()) {
            return;
        }
        List<String> targets = new ArrayList<>();
        WorldAccess w = world.get();
        if (w != null) {
            WorldAccess.ViewPoint me = w.viewPoint().orElse(null);
            for (WorldAccess.PlayerInfo p : w.players(WATCH_LIMIT)) {
                if (me == null || dist2(me, p) <= EMOTE_RANGE * EMOTE_RANGE) {
                    targets.add(p.id().toString());
                }
            }
        }
        c.sendEmote(e == null ? "" : e.id(), targets);
    }

    private static double dist2(WorldAccess.ViewPoint a, WorldAccess.PlayerInfo b) {
        double dx = a.x() - b.x();
        double dy = a.y() - b.y();
        double dz = a.z() - b.z();
        return dx * dx + dy * dy + dz * dz;
    }

    /** Leaving a world: forget everything received. */
    public void reset() {
        loadouts.clear();
        emotes.clear();
        watched = null;
    }

    /** Whether a player with data wears a symbol or title (the name tags are only asked then). */
    public boolean anyNames() {
        for (List<Cosmetics.Worn> l : loadouts.values()) {
            for (Cosmetics.Worn w : l) {
                CosmeticDefinition d = cosmetics.registry().cosmetic(w.id());
                if (d != null && d.nameStyle() != null) {
                    return true;
                }
            }
        }
        return false;
    }

    /** Players with data (diagnostics). */
    public int players() {
        return loadouts.size();
    }

    // --- conversion

    /** Built-in cosmetics worn now with their options, as the server expects them. */
    JsonArray ownLoadout() {
        JsonArray a = new JsonArray();
        for (CosmeticDefinition d : cosmetics.equippedDefinitions()) {
            if (d.custom()) {
                continue; // own files: other players do not have them
            }
            JsonObject o = new JsonObject();
            o.addProperty("id", d.id());
            CosmeticsState.Options opt = cosmetics.state().options(d.id());
            CosmeticDefinition.Variant v = d.variant(opt.variant());
            String variant = v == null || v.id().equals(d.variants().get(0).id()) ? null : v.id();
            if (d.skin() && opt.skin() != null) {
                variant = SKIN + opt.skin().toLowerCase(java.util.Locale.ROOT) + (variant == null ? "" : "-" + variant);
            }
            if (variant != null) {
                o.addProperty("variant", variant);
            }
            opt.write(o);
            a.add(o);
        }
        return a;
    }

    static List<Cosmetics.Worn> parse(JsonArray loadout) {
        List<Cosmetics.Worn> out = new ArrayList<>();
        for (JsonElement e : Rules.cosmetics(loadout)) {
            JsonObject o = e.getAsJsonObject();
            String variant = o.has("variant") ? o.get("variant").getAsString() : null;
            String skin = null;
            if (variant != null && variant.startsWith(SKIN)) {
                String[] parts = variant.split("-", 3); // no name has a "-"
                skin = parts[1];
                variant = parts.length > 2 ? parts[2] : null;
            }
            out.add(new Cosmetics.Worn(o.get("id").getAsString(), CosmeticsState.Options.read(variant, o).withSkin(skin)));
        }
        return List.copyOf(out);
    }

    static UUID uuid(String dashless) {
        String u = Rules.uuid(dashless);
        if (u == null) {
            return null;
        }
        return UUID.fromString(u.substring(0, 8) + "-" + u.substring(8, 12) + "-" + u.substring(12, 16) + "-"
                + u.substring(16, 20) + "-" + u.substring(20));
    }
}
