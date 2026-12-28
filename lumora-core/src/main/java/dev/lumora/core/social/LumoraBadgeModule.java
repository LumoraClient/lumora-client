package dev.lumora.core.social;

import dev.lumora.api.addon.AddonContext;
import dev.lumora.api.addon.LumoraAddon;
import dev.lumora.api.config.BooleanSetting;
import dev.lumora.api.config.SettingsGroup;
import dev.lumora.api.event.client.ClientTickEvent;
import dev.lumora.api.event.client.WorldLeaveEvent;
import dev.lumora.api.game.WorldAccess;
import dev.lumora.api.render.NameTags;
import dev.lumora.social.Rules;
import dev.lumora.social.SocialClient;
import dev.lumora.social.model.Rank;

import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Built-in module "Lumora Badge": a small Lumora star in front of the names of players who play with Lumora right now,
 * above their heads and in the tab list. Which players that are, only the official Lumora server knows: this client
 * asks it about the players in the tab list and nearby (one lookup at most every {@link #LOOKUP_MIN_MS} when the list
 * changed, else every {@link #REFRESH_MS}); the server answers only yes or no and leaves out players who hide their
 * badge or blocked this player (or were blocked). Players near this one also arrive as pushes through the cosmetics
 * watch. Other clients see nothing of this.
 * <p>
 * The star is Lumora's mark and the same for everybody. A player with a Lumora rank (LAC+, Gremium, Team, Founder; given
 * by the server only) has the symbol of the rank behind it ({@link Ranks}).
 * <p>
 * The icon itself is put together and drawn by {@link LeadingMarks}; who has it is looked at once a second.
 */
public final class LumoraBadgeModule implements LumoraAddon {
    public static final String ID = "lumora-badge";
    static final String K = "lumora.badge.";
    /** Font of the badge glyph ({@code assets/lumora/font/badge.json}). */
    static final String FONT = "lumora:badge";
    static final String GLYPH = "\uE000";
    /** Drawn on 1.8.9 and 1.12.2 (no custom fonts): an aqua star (the code wins over the white of {@link #COLOR}). */
    static final String FALLBACK = "\u00a7b\u2726";
    static final int COLOR = 0xFFFFFF;
    static final long LOOKUP_MIN_MS = 5_000;
    static final long REFRESH_MS = 30_000;

    private final Supplier<SocialClient> client;
    private final Supplier<WorldAccess> world;
    private final LeadingMarks marks;
    private final Supplier<ServerPlayers> players;
    BooleanSetting aboveHead;
    BooleanSetting tabList;
    BooleanSetting ranks;
    BooleanSetting own;
    BooleanSetting share;
    /** Players with the badge, the own one too. */
    private Map<UUID, Rank> shown = Map.of();
    private UUID self;
    private Set<String> asked = Set.of();
    private long lastLookup;
    private boolean lookupRunning;
    private SocialClient synced;
    private int ticks;

    /** @param players the list Lumora Social reads as well */
    public LumoraBadgeModule(Supplier<SocialClient> client, Supplier<WorldAccess> world, LeadingMarks marks,
            Supplier<ServerPlayers> players) {
        this.client = client;
        this.world = world;
        this.marks = marks;
        this.players = players;
    }

    @Override
    public void onInitialize(AddonContext context) {
        settings(context.configuration().settings());
    }

    void settings(SettingsGroup s) {
        aboveHead = s.toggle("above_head", true).name(K + "setting.above_head")
                .description(K + "setting.above_head.description").section(K + "section.show");
        tabList = s.toggle("tab_list", true).name(K + "setting.tab_list").description(K + "setting.tab_list.description");
        ranks = s.toggle("ranks", true).name(K + "setting.ranks").description(K + "setting.ranks.description");
        own = s.toggle("own", true).name(K + "setting.own").description(K + "setting.own.description");
        share = s.toggle("share", true).name(K + "setting.share").description(K + "setting.share.description")
                .section(K + "section.privacy");
        share.onChange(v -> synced = null);
        // a changed setting shows in the next tick
        aboveHead.onChange(v -> ticks = 20);
        tabList.onChange(v -> ticks = 20);
        ranks.onChange(v -> ticks = 20);
        own.onChange(v -> ticks = 20);
    }

    @Override
    public void onEnable(AddonContext context) {
        context.events().subscribe(ClientTickEvent.class, e -> tick());
        context.events().subscribe(WorldLeaveEvent.class, e -> reset());
    }

    @Override
    public void onDisable(AddonContext context) {
        reset();
    }

    public static final NameTags.Icon BADGE = new NameTags.Icon(FONT, GLYPH, COLOR, FALLBACK, "");

    /** Once per client tick; the real work once a second. */
    void tick() {
        if (++ticks < 20) {
            return;
        }
        ticks = 0;
        SocialClient c = client.get();
        if (c == null || c.status() != SocialClient.Status.ONLINE) {
            asked = Set.of();
            synced = null;
            show(Map.of());
            return;
        }
        self = c.self() == null ? null : uuid(c.self().uuid);
        // the own choice "others see my badge" goes to the server after every login and on change
        if (synced != c) {
            synced = c;
            if (c.showBadge() != share.get()) {
                c.setShowBadge(share.get()).exceptionally(t -> null);
            }
        }
        Set<String> players = players();
        long now = System.currentTimeMillis();
        boolean changed = !players.equals(asked);
        if (!lookupRunning && !players.isEmpty()
                && (changed && now - lastLookup >= LOOKUP_MIN_MS || now - lastLookup >= REFRESH_MS)) {
            asked = players;
            lastLookup = now;
            lookupRunning = true;
            c.lookupLumora(players).whenComplete((r, t) -> lookupRunning = false);
        }
        Map<UUID, Rank> next = new HashMap<>();
        for (String u : players) {
            if (c.isLumoraPlayer(u)) {
                next.put(uuid(u), ranks.get() ? c.rankOf(u) : Rank.USER);
            }
        }
        if (own.get() && self != null) {
            next.put(self, ranks.get() ? c.self().rank : Rank.USER);
        }
        show(next);
    }

    private void show(Map<UUID, Rank> players) {
        shown = players;
        marks.badges(players, aboveHead.get(), tabList.get());
    }

    /** Players nearby first, then the tab list; dashless UUIDs, at most {@link Rules#LUMORA_LOOKUP_MAX}. */
    private Set<String> players() {
        ServerPlayers server = players.get();
        server.refresh(world.get());
        Set<String> out = new LinkedHashSet<>();
        UUID me = self;
        for (UUID id : server.players()) {
            if (id.equals(me)) {
                continue;
            }
            String u = Rules.uuid(id.toString());
            if (u != null) {
                out.add(u);
                if (out.size() >= Rules.LUMORA_LOOKUP_MAX) {
                    break;
                }
            }
        }
        return out;
    }

    void reset() {
        show(Map.of());
        asked = Set.of();
        lastLookup = 0;
    }

    /** Players shown with the badge now, the own one included (diagnostics, smoke test). */
    public int shownCount() {
        return shown.size();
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
