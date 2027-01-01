package dev.lumora.core;

import dev.lumora.api.Lumora;
import dev.lumora.api.LumoraAPI;
import dev.lumora.api.Version;
import dev.lumora.api.addon.AddonDescriptor;
import dev.lumora.api.addon.AddonInfo;
import dev.lumora.api.addon.AddonPermission;
import dev.lumora.api.addon.LumoraAddon;
import dev.lumora.api.event.EventBus;
import dev.lumora.api.event.client.ClientStartedEvent;
import dev.lumora.api.event.client.ClientStoppingEvent;
import dev.lumora.api.event.client.ClientTickEvent;
import dev.lumora.api.event.client.PlayerChangedEvent;
import dev.lumora.api.event.client.ResourcesReloadedEvent;
import dev.lumora.api.event.client.ScreenChangedEvent;
import dev.lumora.api.event.client.WorldJoinEvent;
import dev.lumora.api.event.client.WorldLeaveEvent;
import dev.lumora.api.game.ConnectionInfo;
import dev.lumora.api.game.GameContext;
import dev.lumora.api.hud.HudEditor;
import dev.lumora.api.hud.RenderContext;
import dev.lumora.api.hud.WidgetInfo;
import dev.lumora.api.i18n.Translations;
import dev.lumora.api.notify.Notifications;
import dev.lumora.api.render.HudGraphics;
import dev.lumora.api.resource.Resources;
import dev.lumora.core.addon.AddonCandidate;
import dev.lumora.core.addon.AddonManager;
import dev.lumora.core.event.SimpleEventBus;
import dev.lumora.core.hud.HudEditorModel;
import dev.lumora.core.hud.HudRenderer;
import dev.lumora.core.hud.WidgetRegistryImpl;
import dev.lumora.core.input.KeybindManager;
import dev.lumora.core.notify.NotificationCenter;
import dev.lumora.core.task.TaskService;

import java.nio.file.Path;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.function.LongSupplier;

/**
 * The Lumora client framework without Minecraft: owns all services and is driven by the version adapter through
 * the hook methods ({@link #tick()}, {@link #renderHud}, {@link #worldJoin}, ...). Client thread unless noted.
 * <p>
 * Files (below {@code config/lumora/}): {@code hud-layout.json}, {@code keybinds.json}, {@code addons.json}
 * (switched-off addons) and {@code addons/<id>.json} (addon settings).
 */
public final class LumoraCore implements Lumora {
    private final Platform platform;
    private final CoreLogger log;
    private final TaskService tasks;
    private final SimpleEventBus events;
    private final NotificationCenter notifications;
    private final KeybindManager keybinds;
    private final WidgetRegistryImpl widgets;
    private final HudRenderer renderer;
    private final AddonManager addons;
    private final dev.lumora.core.addon.JarAddonLoader jarAddons;
    private final dev.lumora.core.addon.AddonStore addonStore;
    private final HudEditor hudEditor;
    private final dev.lumora.core.net.ChannelRegistry channels;
    private final dev.lumora.core.render.NameTagRegistry nameTags;
    private final dev.lumora.core.tablist.TabListService tabList;
    private final dev.lumora.core.screen.ViewManager views;
    private final dev.lumora.core.interaction.PlayerMenuRegistry playerMenu;
    private final dev.lumora.core.interaction.PlayerInteraction interaction;
    private final dev.lumora.core.theme.ThemeService themes;
    private final dev.lumora.core.chat.ChatApi chat;
    private final dev.lumora.core.building.BuildingApi building;
    private final dev.lumora.core.session.SessionServiceImpl session;
    private final dev.lumora.core.connection.ConnectionTracker connections;
    private final dev.lumora.core.hub.ScreenshotWatcher screenshots;
    private final LauncherStatus launcherStatus;
    private final HangWatchdog hangWatchdog;
    private HudEditorModel editor;
    private dev.lumora.core.social.LumoraSocial social;
    private boolean started;
    private boolean stopped;

    public LumoraCore(Platform platform) {
        this(platform, System::currentTimeMillis);
    }

    public LumoraCore(Platform platform, LongSupplier clock) {
        this.platform = platform;
        this.log = platform.logger();
        Path dir = platform.configDir().resolve("lumora");
        this.tasks = new TaskService(log);
        this.events = new SimpleEventBus(log);
        this.notifications = new NotificationCenter(clock);
        this.events.onListenerRemoved((owner, error) -> notifications.warning(
                platform.translations().translateOr("lumora.addon.listener.removed", "Addon listener removed"),
                owner + ": " + error.getClass().getSimpleName()));
        this.keybinds = new KeybindManager(platform.keys(), platform.translations(), log, dir.resolve("keybinds.json"),
                tasks.io(), tasks::currentTick);
        this.widgets = new WidgetRegistryImpl(events, platform.translations(), log, notifications, dir.resolve("hud-layout.json"),
                platform.configDir().resolve("lumora-hud.json"), tasks.io(), tasks::onClientThread, tasks::currentTick);
        this.renderer = new HudRenderer(widgets, events);
        this.channels = new dev.lumora.core.net.ChannelRegistry(platform.channels(), log);
        this.nameTags = new dev.lumora.core.render.NameTagRegistry(log);
        this.tabList = new dev.lumora.core.tablist.TabListService(log, platform::tabList, this::playsLumora,
                dev.lumora.core.social.LeadingMarks::tabListSymbols);
        this.views = new dev.lumora.core.screen.ViewManager(platform.views(), log);
        this.playerMenu = new dev.lumora.core.interaction.PlayerMenuRegistry(log);
        this.interaction = new dev.lumora.core.interaction.PlayerInteraction(this, playerMenu);
        this.themes = new dev.lumora.core.theme.ThemeService(platform.translations().language().startsWith("de"));
        this.chat = new dev.lumora.core.chat.ChatApi(events, log);
        this.building = new dev.lumora.core.building.BuildingApi(log, platform::building);
        new dev.lumora.core.render.ItemTooltips(events, log);
        chat.setOpener(text -> platform.extras().openChat(text));
        chat.setExtras(platform::extras);
        chat.setParser(text -> {
            java.util.List<String> online = new java.util.ArrayList<>();
            try {
                for (dev.lumora.api.game.WorldAccess.TabEntry e : platform.world().tabList()) {
                    online.add(e.name());
                }
            } catch (RuntimeException ignored) {
                // no tab list (menus)
            }
            return dev.lumora.core.extras.ChatModule.line(text, online);
        });
        this.session = new dev.lumora.core.session.SessionServiceImpl(platform::session,
                new dev.lumora.core.social.SocialTexts(platform.translations()));
        this.connections = new dev.lumora.core.connection.ConnectionTracker(events::post, clock);
        this.screenshots = new dev.lumora.core.hub.ScreenshotWatcher(this);
        this.launcherStatus = LauncherStatus.fromSystemProperty(platform::game, platform.minecraftVersion());
        this.hangWatchdog = HangWatchdog.fromSystemProperty(platform::gameDir, log);
        dev.lumora.core.chat.ChatMigration.run(dir.resolve("addons.json"), dir.resolve("addons"), log);
        this.addons = new AddonManager(this, dir.resolve("addons.json"), dir.resolve("addons"));
        this.jarAddons = new dev.lumora.core.addon.JarAddonLoader(platform.addonsDir(), platform.addonParentLoader(), log);
        this.addonStore = dev.lumora.core.addon.AddonStore.create(this, notifications);
        this.hudEditor = new HudEditor() {
            @Override
            public void open() {
                platform.openHudEditor();
            }

            @Override
            public boolean isOpen() {
                return platform.hudEditorOpen();
            }

            @Override
            public String activeProfile() {
                return widgets.activeProfile();
            }

            @Override
            public List<String> profiles() {
                return widgets.layout().profileIds();
            }

            @Override
            public boolean activateProfile(String profile) {
                return widgets.activateProfile(profile);
            }
        };
    }

    /** Descriptor for an addon that ships inside the Lumora client jar (always all permissions). */
    public static AddonDescriptor builtInDescriptor(String id, String name, String description, Class<? extends LumoraAddon> entry) {
        return builtInDescriptor(id, name, description, entry, List.of("*"));
    }

    /** Built-in addon that only runs on some Minecraft versions (the hub explains why on the others). */
    public static AddonDescriptor builtInDescriptor(String id, String name, String description, Class<? extends LumoraAddon> entry,
                                                    List<String> minecraft) {
        return new AddonDescriptor(id, name, Version.parse(LumoraAPI.API_VERSION), description, List.of("Lumora"),
                Version.parse(LumoraAPI.API_VERSION), minecraft, entry.getName(), List.of(),
                EnumSet.allOf(AddonPermission.class), true, "built-in");
    }

    /** Makes this instance available through {@link LumoraAPI#get()} (once per process). */
    public void installGlobal() {
        LumoraAPI.install(this);
        connections.installGlobal();
    }

    /** Validates, initializes and enables the addons (built-in ones included in the list). */
    public void loadAddons(List<AddonCandidate> candidates) {
        // the core's own modules (crosshair, toggle sprint, fullbright, chat, tab list, info widgets) come first
        List<AddonCandidate> all = new java.util.ArrayList<>(candidates);
        if (candidates.stream().noneMatch(c -> c.descriptor() != null && c.descriptor().id().equals("lumora-info"))) {
            all.addAll(Math.min(1, all.size()), dev.lumora.core.extras.Extras.candidates(platform, this::social, () -> nameTags));
        }
        // addon jars from the addons folder, loaded by Lumora itself (after the adapter's own candidates)
        all.addAll(jarAddons.discover());
        addons.offByDefault(dev.lumora.core.extras.Extras.OFF_BY_DEFAULT);
        addons.load(all);
        addons.initializeAll();
        addons.enableAll();
    }

    // --- hooks called by the version adapter

    public void clientStarted() {
        if (!started) {
            started = true;
            keybinds.register("lumora", "social", "lumora.key.social", dev.lumora.api.input.Keys.U, () -> {
                if (social != null) {
                    social.open();
                }
            });
            keybinds.register("lumora", "social_chat", "lumora.key.social_chat", dev.lumora.api.input.Keys.UNBOUND, () -> {
                if (social != null) {
                    social.openMessages();
                }
            });
            keybinds.register("lumora", "party_invite", "lumora.key.party_invite", dev.lumora.api.input.Keys.UNBOUND,
                    interaction::inviteToParty);
            social = dev.lumora.core.social.LumoraSocial.start(this, platform);
            addonStore.start();
            events.post(new ClientStartedEvent());
        }
    }

    public void tick() {
        if (hangWatchdog != null) {
            hangWatchdog.tick();
        }
        tasks.tick();
        tabList.tick();
        keybinds.tick();
        if (social != null) {
            if (social.outdated()) { // the account was switched
                social.stop();
                social = dev.lumora.core.social.LumoraSocial.start(this, platform);
            }
            social.tick();
        }
        widgets.tick();
        addons.tick();
        addonStore.tick();
        try {
            interaction.tick();
        } catch (RuntimeException | LinkageError e) {
            log.warn("Player menu failed: " + e);
        }
        try {
            connections.tick();
        } catch (RuntimeException | LinkageError e) {
            // a broken version adapter must never stop the core tick
            log.warn("Connection tracking failed: " + e);
        }
        try {
            screenshots.tick();
        } catch (RuntimeException | LinkageError e) {
            log.warn("Screenshot albums failed: " + e);
        }
        if (launcherStatus != null) {
            try {
                launcherStatus.tick();
            } catch (RuntimeException | LinkageError e) {
                log.warn("Launcher status failed: " + e);
            }
        }
        if (events.hasListeners(ClientTickEvent.class)) {
            events.post(new ClientTickEvent(tasks.currentTick()));
        }
    }

    public void worldJoin(ConnectionInfo connection) {
        connections.worldJoined(connection != null && connection.multiplayer());
        events.post(new WorldJoinEvent(connection));
    }

    public void worldLeave() {
        tabList.clear();
        connections.worldLeft();
        events.post(new WorldLeaveEvent());
    }

    public void playerChanged(PlayerChangedEvent.Reason reason, String dimension) {
        events.post(new PlayerChangedEvent(reason, dimension));
    }

    public void screenChanged(String previous, String current) {
        events.post(new ScreenChangedEvent(previous, current));
    }

    public void resourcesReloaded() {
        tabList.resourcesReloaded();
        events.post(new ResourcesReloadedEvent());
    }

    /** In-game HUD: widgets, then notifications on top. */
    public void renderHud(HudGraphics g, RenderContext ctx) {
        renderer.render(g, ctx);
        if (!ctx.preview()) {
            interaction.frame();
        }
    }

    /** Notifications only (also drawn over menus by the adapter). */
    public void renderNotifications(HudGraphics g, int screenWidth) {
        notifications.render(g, screenWidth);
    }

    public boolean hudClick(double x, double y, int button) {
        return renderer.click(x, y, button);
    }

    /** Game is closing: event, addons off, files written, threads stopped. Safe to call twice. */
    public void stopping() {
        if (stopped) {
            return;
        }
        stopped = true;
        events.post(new ClientStoppingEvent());
        if (editor != null && !editor.isClosed()) {
            editor.close(true);
        }
        if (social != null) {
            social.stop();
        }
        addonStore.close();
        addons.shutdown();
        jarAddons.close();
        if (widgets.dirty()) {
            widgets.saveNow();
        }
        keybinds.flush();
        tasks.shutdown();
    }

    // --- editor

    /** Starts an editor session (the screen calls {@link HudEditorModel#close} when it closes). */
    public HudEditorModel openEditor() {
        if (editor != null && !editor.isClosed()) {
            editor.close(true);
        }
        editor = new HudEditorModel(widgets, renderer, events);
        editor.setTrashLabel(platform.translations().translateOr("lumora.hud.trash", "Drop here to remove"));
        return editor;
    }

    // --- internals for the adapter and the addon context

    public CoreLogger logger() {
        return log;
    }

    public SimpleEventBus eventBus() {
        return events;
    }

    public WidgetRegistryImpl widgetRegistry() {
        return widgets;
    }

    public HudRenderer renderer() {
        return renderer;
    }

    public KeybindManager keybindManager() {
        return keybinds;
    }

    public TaskService taskService() {
        return tasks;
    }

    /** Lumora Social (friends, groups, chat); null before the client started. */
    public dev.lumora.core.social.LumoraSocial social() {
        return social;
    }

    public NotificationCenter notificationCenter() {
        return notifications;
    }

    /** Lumora's own loader for addon jars in the addons folder. */
    public dev.lumora.core.addon.JarAddonLoader jarAddons() {
        return jarAddons;
    }

    /** Lumora's addon store (page "Addon-Store" of the hub). */
    public dev.lumora.core.addon.AddonStore addonStore() {
        return addonStore;
    }

    public AddonManager addonManager() {
        return addons;
    }

    /** Plugin channels; the version adapter delivers received payloads here. */
    public dev.lumora.core.net.ChannelRegistry channelRegistry() {
        return channels;
    }

    /** Name tag icons; asked by the version adapter's name tag and tab list mixins. */
    public dev.lumora.core.render.NameTagRegistry nameTags() {
        return nameTags;
    }

    public dev.lumora.core.tablist.TabListService tabList() {
        return tabList;
    }

    /** Whether another player plays with Lumora right now, as far as known. */
    private boolean playsLumora(java.util.UUID player) {
        dev.lumora.social.SocialClient c = social == null ? null : social.client();
        return c != null && c.isLumoraPlayer(player.toString().replace("-", ""));
    }

    /** Entries of the player menu (Lumora's own and those of addons). */
    public dev.lumora.core.interaction.PlayerMenuRegistry playerMenu() {
        return playerMenu;
    }

    /** The player menu (middle mouse button on a player). */
    public dev.lumora.core.interaction.PlayerInteraction interaction() {
        return interaction;
    }

    /** The player's theme for addons (Lumora API 1.5). */
    public dev.lumora.core.theme.ThemeService themes() {
        return themes;
    }

    /** Chat menu entries and messages for addons (Lumora API 1.5). */
    public dev.lumora.core.chat.ChatApi chat() {
        return chat;
    }

    /** Building tools of the Lumora API 1.10 (click handlers and delays of the addons). */
    public dev.lumora.core.building.BuildingApi building() {
        return building;
    }

    public dev.lumora.core.screen.ViewManager views() {
        return views;
    }

    public dev.lumora.core.session.SessionServiceImpl session() {
        return session;
    }

    public Platform platform() {
        return platform;
    }

    // --- Lumora

    @Override
    public String apiVersion() {
        return LumoraAPI.API_VERSION;
    }

    @Override
    public String clientVersion() {
        return platform.clientVersion();
    }

    @Override
    public String minecraftVersion() {
        return platform.minecraftVersion();
    }

    @Override
    public EventBus events() {
        return events;
    }

    @Override
    public GameContext game() {
        return platform.game();
    }

    @Override
    public Translations translations() {
        return platform.translations();
    }

    @Override
    public Resources resources() {
        return platform.resources();
    }

    @Override
    public Notifications notifications() {
        return notifications;
    }

    @Override
    public List<AddonInfo> addons() {
        return addons.addons();
    }

    @Override
    public Optional<AddonInfo> addon(String id) {
        return addons.record(id).map(r -> r);
    }

    @Override
    public List<WidgetInfo> widgets() {
        return widgets.all();
    }

    @Override
    public HudEditor hudEditor() {
        return hudEditor;
    }
}
