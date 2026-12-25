package dev.lumora.core.tablist;

import dev.lumora.api.Registration;
import dev.lumora.api.render.HudGraphics;
import dev.lumora.api.render.NameTags;
import dev.lumora.api.tablist.StyledText;
import dev.lumora.api.tablist.TabList;
import dev.lumora.api.tablist.TabListRenderer;
import dev.lumora.api.tablist.TabPlayer;
import dev.lumora.core.CoreLogger;
import dev.lumora.core.RegistrationTracker;
import dev.lumora.core.social.LumoraBadgeModule;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * The tab list for addons ({@code AddonContext.tabList()}). The version adapter's tab list mixin calls {@link #render}
 * before Minecraft draws; the newest renderer that draws replaces Minecraft's list. A failing renderer is logged once and
 * skipped from then on, so the player always has a tab list.
 */
public final class TabListService {
    private record Entry(String addon, TabListRenderer renderer) {}

    /** Two texts side by side; the version adapters know only their own texts. */
    private record Pair(StyledText first, StyledText second) implements StyledText {
        static final int GAP = 3;

        @Override
        public int width() {
            return first.width() + GAP + second.width();
        }

        @Override
        public String plain() {
            return first.plain() + " " + second.plain();
        }
    }

    private static boolean plainNames;

    private final CoreLogger log;
    private final Supplier<TabListPlatform> platform;
    private final Predicate<UUID> lumora;
    /** The symbol of a player's Lumora rank, if any; goes before what addons show after the name. */
    private final Function<UUID, Optional<NameTags.Icon>> rank;
    private final CopyOnWriteArrayList<Entry> renderers = new CopyOnWriteArrayList<>();
    /** What the server sent is read again after this many ticks, and only while somebody asks (not every frame). */
    static final int REFRESH_TICKS = 5;
    private int age;
    private List<TabPlayer> players;
    private final Map<Integer, List<StyledText>> headers = new HashMap<>();
    private final Map<Integer, List<StyledText>> footers = new HashMap<>();
    private StyledText badge;

    public TabListService(CoreLogger log, Supplier<TabListPlatform> platform, Predicate<UUID> lumora) {
        this(log, platform, lumora, id -> Optional.empty());
    }

    public TabListService(CoreLogger log, Supplier<TabListPlatform> platform, Predicate<UUID> lumora,
                          Function<UUID, Optional<NameTags.Icon>> rank) {
        this.log = log;
        this.platform = platform;
        this.lumora = lumora;
        this.rank = rank;
    }

    /** True while names are read for addons: the adapter's name mixin then leaves out badge and addon icons. */
    public static boolean plainNames() {
        return plainNames;
    }

    /** Client tick: lets go of what is older than {@link #REFRESH_TICKS}. */
    public void tick() {
        if (players == null && headers.isEmpty() && footers.isEmpty()) {
            age = 0;
        } else if (++age >= REFRESH_TICKS) {
            clear();
        }
    }

    /** Another world or server: nothing of the old one may show. */
    public void clear() {
        age = 0;
        players = null;
        headers.clear();
        footers.clear();
    }

    /** Resources were reloaded (fonts): texts are built again. */
    public void resourcesReloaded() {
        badge = null;
        clear();
    }

    /** Whether an addon wants to draw the list (lets the mixin skip all work otherwise). */
    public boolean active() {
        return !renderers.isEmpty();
    }

    /** Draws the list; {@code false}: Minecraft draws its own. */
    public boolean render(HudGraphics graphics, int width, int height) {
        for (int i = renderers.size() - 1; i >= 0; i--) {
            Entry e = renderers.get(i);
            try {
                if (e.renderer.render(graphics, width, height)) {
                    return true;
                }
            } catch (RuntimeException | LinkageError error) {
                renderers.remove(e);
                log.warn("Tab list of " + e.addon + " failed and is switched off", error);
            }
        }
        return false;
    }

    private List<TabPlayer> players() {
        if (players == null) {
            plainNames = true;
            try {
                players = platform.get().players(lumora).stream().map(this::ranked).toList();
            } finally {
                plainNames = false;
            }
        }
        return players;
    }

    /** The entry with the rank symbol in its icon. */
    private TabPlayer ranked(TabPlayer p) {
        Optional<NameTags.Icon> symbol = rank.apply(p.id());
        if (symbol.isEmpty()) {
            return p;
        }
        StyledText first = platform.get().icon(symbol.get());
        StyledText icon = p.icon().isEmpty() ? first : new Pair(first, p.icon().get());
        return new TabPlayer(p.id(), p.name(), p.displayName(), p.ping(), p.gameMode(), p.team(), p.teamName(), p.teamColor(), p.score(),
                Optional.of(icon), p.lumora());
    }

    private void draw(HudGraphics g, StyledText text, int x, int y, int color, boolean shadow) {
        if (text instanceof Pair p) {
            draw(g, p.first, x, y, color, shadow);
            draw(g, p.second, x + p.first.width() + Pair.GAP, y, color, shadow);
        } else {
            platform.get().drawText(g, text, x, y, color, shadow);
        }
    }

    private StyledText badge() {
        if (badge == null) {
            badge = platform.get().icon(LumoraBadgeModule.BADGE);
        }
        return badge;
    }

    /** The service for one addon; {@code guard} checks state and permission before registering. */
    public TabList scoped(String addon, RegistrationTracker tracker, Runnable guard) {
        return new TabList() {
            @Override
            public Registration replace(TabListRenderer renderer) {
                guard.run();
                if (renderer == null) {
                    throw new IllegalArgumentException("renderer");
                }
                Entry entry = new Entry(addon, renderer);
                renderers.add(entry);
                return tracker.track(RegistrationTracker.of(() -> renderers.remove(entry)));
            }

            @Override
            public List<TabPlayer> players() {
                return TabListService.this.players();
            }

            @Override
            public List<StyledText> header(int maxWidth) {
                return headers.computeIfAbsent(maxWidth, w -> List.copyOf(platform.get().header(w)));
            }

            @Override
            public List<StyledText> footer(int maxWidth) {
                return footers.computeIfAbsent(maxWidth, w -> List.copyOf(platform.get().footer(w)));
            }

            @Override
            public void drawText(HudGraphics g, StyledText text, int x, int y, int color, boolean shadow) {
                draw(g, text, x, y, color, shadow);
            }

            @Override
            public void drawHead(HudGraphics g, UUID player, int x, int y, int size, int alpha) {
                if (alpha > 0 && size > 0) {
                    platform.get().drawHead(g, player, x, y, size, Math.min(255, alpha));
                }
            }

            @Override
            public StyledText lumoraBadge() {
                return badge();
            }
        };
    }
}
