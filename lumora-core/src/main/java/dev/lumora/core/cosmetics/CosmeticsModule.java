package dev.lumora.core.cosmetics;

import dev.lumora.api.addon.AddonContext;
import dev.lumora.api.addon.LumoraAddon;
import dev.lumora.api.config.BooleanSetting;
import dev.lumora.api.config.SettingsGroup;
import dev.lumora.api.event.client.ClientStoppingEvent;
import dev.lumora.api.event.client.ClientTickEvent;
import dev.lumora.core.cosmetics.ui.JoinHint;
import dev.lumora.api.render.HudGraphics;
import dev.lumora.api.hud.RenderContext;
import dev.lumora.api.event.client.HudRenderEvent;
import dev.lumora.api.event.client.WorldLeaveEvent;
import dev.lumora.api.i18n.Translations;
import dev.lumora.api.input.Keybind;
import dev.lumora.api.input.Keys;
import dev.lumora.core.Platform;
import dev.lumora.core.cosmetics.ui.CosmeticsView;
import dev.lumora.core.cosmetics.ui.EmoteWheelView;
import dev.lumora.core.cosmetics.ui.EmotesView;
import dev.lumora.core.cosmetics.ui.UiHost;
import dev.lumora.core.extras.GameExtras;

import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Built-in module "Cosmetics & Emotes": cosmetics worn on the player model (wings, capes, hats, accessories, effects,
 * companions; GeckoLib models with animations) and emotes (whole-body animations without any item), with a menu,
 * an emote menu, an emote wheel, keybinds and a live preview. Everything is local: other players do not see it in
 * this version, nothing is sent.
 */
public final class CosmeticsModule implements LumoraAddon {
    public static final String ID = "lumora-cosmetics";
    static final String K = "lumora.cosmetics.";
    /** Come first in a new emote wheel. */
    static final List<String> DEFAULT_WHEEL = List.of("wave", "groove", "clap", "point", "sit", "celebrate", "facepalm", "spin",
            "laugh", "shrug");

    /** Particles for one keyframe of an emote. */
    private static final int PARTICLES = 6;

    private final Platform platform;
    private final java.util.function.Supplier<dev.lumora.core.social.LumoraSocial> social;
    private final java.util.function.Supplier<dev.lumora.core.render.NameTagRegistry> nameTags;
    private CosmeticNames names;
    /** The name decorator, registered only while someone wears a symbol or title. */
    private dev.lumora.api.Registration nameRegistration;
    private int nameTicks;
    /** Pixels of the window per unit of a menu, as the last frame had it. */
    private int guiScale = 3;
    private dev.lumora.core.cosmetics.ui.CardPictures pictures;
    BooleanSetting showOwn;
    BooleanSetting showOthers;
    dev.lumora.api.config.ChoiceSetting visibility;
    private Keybind wheelKey;
    private CosmeticsSync sync;
    BooleanSetting animate;
    BooleanSetting stopOnMove;
    BooleanSetting petsFirstPerson;
    BooleanSetting namesInTab;
    BooleanSetting namesInChat;
    BooleanSetting emoteCamera;
    BooleanSetting joinHint;
    private Keybind joinKey;
    private Translations translations;
    private Cosmetics cosmetics;
    private CosmeticRegistry registry;
    private CosmeticsState state;
    /** Perspective before an emote switched to third person, -1 if none. */
    private int previousPerspective = -1;
    private AddonContext context;
    private static volatile CosmeticsModule active;

    public CosmeticsModule(Platform platform) {
        this(platform, () -> null);
    }

    public CosmeticsModule(Platform platform, java.util.function.Supplier<dev.lumora.core.social.LumoraSocial> social) {
        this(platform, social, () -> null);
    }

    public CosmeticsModule(Platform platform, java.util.function.Supplier<dev.lumora.core.social.LumoraSocial> social,
                           java.util.function.Supplier<dev.lumora.core.render.NameTagRegistry> nameTags) {
        this.platform = platform;
        this.nameTags = nameTags == null ? () -> null : nameTags;
        this.social = social == null ? () -> null : social;
    }

    @Override
    public void onInitialize(AddonContext context) {
        this.context = context;
        translations = context.translations();
        SettingsGroup s = context.configuration().settings();
        showOwn = s.toggle("show_own", true).name(K + "setting.show_own").description(K + "setting.show_own.description")
                .section(K + "section.general");
        animate = s.toggle("animate", true).name(K + "setting.animate").description(K + "setting.animate.description");
        petsFirstPerson = s.toggle("pets_first_person", true).name(K + "setting.pets_first_person")
                .description(K + "setting.pets_first_person.description");
        namesInTab = s.toggle("names_in_tab", true).name(K + "setting.names_in_tab").description(K + "setting.names_in_tab.description")
                .section(K + "section.names");
        namesInChat = s.toggle("names_in_chat", true).name(K + "setting.names_in_chat")
                .description(K + "setting.names_in_chat.description");
        stopOnMove = s.toggle("stop_on_move", true).name(K + "setting.stop_on_move").description(K + "setting.stop_on_move.description")
                .section(K + "section.emotes");
        emoteCamera = s.toggle("emote_camera", true).name(K + "setting.emote_camera").description(K + "setting.emote_camera.description");
        joinHint = s.toggle("join_hint", true).name(K + "setting.join_hint").description(K + "setting.join_hint.description");
        showOthers = s.toggle("show_others", true).name(K + "setting.show_others").description(K + "setting.show_others.description")
                .section(K + "section.multiplayer");
        visibility = s.selection("visibility", "all", "all", "friends", "none").name(K + "setting.visibility")
                .description(K + "setting.visibility.description");
        showOthers.onChange(v -> applyOptions());
        visibility.onChange(v -> applyOptions());
        showOwn.onChange(v -> applyOptions());
        animate.onChange(v -> applyOptions());
        stopOnMove.onChange(v -> applyOptions());
        emoteCamera.onChange(v -> {
            if (!v) {
                restoreCamera();
            }
        });

        Path config = platform == null ? null : platform.configDir();
        Path lumora = config == null ? null : config.resolve("lumora");
        registry = new CosmeticRegistry(msg -> context.logger().warn("Cosmetics: " + msg));
        registry.loadBuiltIn();
        registry.loadCustom(lumora);
        state = new CosmeticsState(lumora == null ? null : lumora.resolve("cosmetics.json"));
        state.load();
        state.prune(registry);
        state.arrangeWheel(ownEmotes(registry));
        cosmetics = new Cosmetics(registry, state);
        names = new CosmeticNames(cosmetics, key -> translations.translate(key));
        cosmetics.uploader((key, w, h, argb) -> {
            String path = "cosmetics/custom/" + key;
            return platform != null && platform.uploadTexture(path, w, h, argb) ? "lumora:" + path : null;
        });
        sync = new CosmeticsSync(cosmetics, () -> {
            dev.lumora.core.social.LumoraSocial ls = social.get();
            return ls == null ? null : ls.client();
        }, () -> platform == null ? null : platform.world());
        cosmetics.remote(sync);
        cosmetics.emoteListener(sync::ownEmote);
        cosmetics.effects((e, x, y, z) -> {
            if (platform == null) {
                return;
            }
            if ("sound".equals(e.kind())) {
                extras().playSoundEvent(e.value(), 0.6f);
            } else {
                java.util.concurrent.ThreadLocalRandom r = java.util.concurrent.ThreadLocalRandom.current();
                for (int i = 0; i < PARTICLES; i++) { // around head and chest
                    extras().spawnParticle(e.value(), x + r.nextDouble(-0.6, 0.6), y + r.nextDouble(0.9, 2.2), z + r.nextDouble(-0.6, 0.6));
                }
            }
        });
        applyOptions();
    }

    @Override
    public void onEnable(AddonContext context) {
        active = this;
        Cosmetics.set(cosmetics);
        context.keybinds().register("menu", K + "key.menu", Keys.J, this::openMenu);
        wheelKey = context.keybinds().register("wheel", K + "key.wheel", Keys.R, this::openWheel);
        joinKey = context.keybinds().register("join", K + "key.join", Keys.B, cosmetics::join);
        context.events().subscribe(HudRenderEvent.class, e -> {
            guiScale = e.context().guiScale();
            joinHint(e.graphics(), e.context());
        });
        context.keybinds().register("beat", K + "key.beat", Keys.UNBOUND, this::tapBeat);
        context.events().subscribe(ClientTickEvent.class, e -> tick());
        context.events().subscribe(WorldLeaveEvent.class, e -> {
            cosmetics.reset();
            sync.reset();
            restoreCamera();
        });
        context.events().subscribe(ClientStoppingEvent.class, e -> restoreCamera());
    }

    @Override
    public void onDisable(AddonContext context) {
        active = null;
        if (nameRegistration != null) {
            nameRegistration.unregister();
            nameRegistration = null;
        }
        cosmetics.stopEmote();
        cosmetics.reset();
        restoreCamera();
        Cosmetics.set(null);
    }

    private void applyOptions() {
        if (cosmetics != null) {
            cosmetics.options(showOwn.get(), showOthers == null || showOthers.get(), animate.get(), stopOnMove.get());
            if (sync != null && visibility != null) {
                sync.configure(true, visibility.get());
            }
        }
    }

    dev.lumora.core.render.NameTagRegistry nameTags() {
        return nameTags.get();
    }

    private GameExtras extras() {
        return platform.extras();
    }

    /** Once per client tick: third-person camera while the own emote plays. */
    void tick() {
        if (platform == null) {
            return;
        }
        sync.tick();
        cosmetics.tick(platform.world());
        updateNames();
        GameExtras x = extras();
        boolean emoting = cosmetics.currentEmote() != null;
        if (emoting && emoteCamera.get() && previousPerspective < 0 && x.perspective() == 0) {
            previousPerspective = 0;
            x.setPerspective(1);
        } else if (!emoting && previousPerspective >= 0) {
            restoreCamera();
        }
    }

    /** While somebody close by has an emote to join: which key does it. */
    private void joinHint(HudGraphics g, RenderContext ctx) {
        Cosmetics.Invitation i = cosmetics.invitation();
        if (i == null || !joinHint.get() || joinKey == null) {
            return;
        }
        EmoteDefinition e = i.emote();
        boolean unbound = joinKey.key() == Keys.UNBOUND; // Minecraft or another module may use the usual key
        JoinHint.draw(g, unbound ? "?" : context.keybinds().keyName(joinKey.key()),
                translations.translate(K + (unbound ? "join.unbound" : "join.hint"), e.translated() ? translations.translate(e.name()) : e.name()), i.name(),
                ctx.screenWidth(), ctx.screenHeight());
    }

    /** The key is pressed on every beat of the music. */
    private void tapBeat() {
        BeatClock beat = cosmetics.beat();
        double now = Cosmetics.now();
        beat.tap(now);
        if (platform != null) {
            platform.world().actionBar(beat.counting(now) > 0 ? translations.translate(K + "beat.counting", beat.counting(now), BeatClock.MIN_TAPS)
                    : translations.translate(K + "beat.bpm", beat.bpm()));
        }
    }

    /** Every half second: registers the name decorator while a symbol or title is to be drawn, removes it otherwise. */
    private void updateNames() {
        if (++nameTicks < 10) {
            return;
        }
        nameTicks = 0;
        platform.session().ifPresent(s -> cosmetics.self(CosmeticsSync.uuid(s.uuid())));
        dev.lumora.core.render.NameTagRegistry registry = nameTags.get();
        boolean need = registry != null && (cosmetics.equippedDefinitions().stream().anyMatch(d -> d.nameStyle() != null) || sync.anyNames());
        if (need && nameRegistration == null) {
            nameRegistration = registry.registerFallback(names);
        } else if (!need && nameRegistration != null) {
            nameRegistration.unregister();
            nameRegistration = null;
        }
    }

    private void restoreCamera() {
        if (previousPerspective >= 0 && platform != null) {
            extras().setPerspective(previousPerspective);
        }
        previousPerspective = -1;
    }

    /** The emotes the player has, in the order of a new wheel. */
    static Set<String> ownEmotes(CosmeticRegistry registry) {
        Set<String> own = new LinkedHashSet<>(DEFAULT_WHEEL);
        registry.emotes().forEach(e -> own.add(e.id()));
        own.removeIf(id -> registry.emote(id) == null || !registry.emote(id).unlocked());
        return own;
    }

    // --- views

    /** The pictures of the menu, made when it is opened first and kept. */
    private dev.lumora.core.cosmetics.ui.CardPictures pictures() {
        if (pictures == null && platform != null) {
            java.util.concurrent.ThreadPoolExecutor worker = new java.util.concurrent.ThreadPoolExecutor(1, 1, 10, java.util.concurrent.TimeUnit.SECONDS,
                    new java.util.concurrent.LinkedBlockingQueue<>(), r -> {
                Thread t = new Thread(r, "Lumora cosmetic pictures");
                t.setDaemon(true);
                t.setPriority(Thread.MIN_PRIORITY);
                return t;
            });
            worker.allowCoreThreadTimeOut(true);
            pictures = new dev.lumora.core.cosmetics.ui.CardPictures(registry, platform::uploadTexture, worker, () -> guiScale);
        }
        return pictures;
    }

    private UiHost host() {
        return new UiHost() {
            @Override
            public String tr(String key, Object... args) {
                return translations == null ? key : translations.translate(key, args);
            }

            @Override
            public String clipboard() {
                return platform == null ? "" : platform.views().clipboard();
            }

            @Override
            public void close(dev.lumora.api.screen.AddonView view) {
                if (platform != null) {
                    platform.views().close(view);
                }
            }

            @Override
            public void show(dev.lumora.api.screen.AddonView view) {
                if (platform != null) {
                    platform.views().show(view);
                }
            }

            @Override
            public boolean drawPreview(dev.lumora.api.render.HudGraphics g, int x, int y, int w, int h, float yaw, float pitch, float zoom) {
                cosmetics.previewYaw(yaw);
                return platform != null && extras().drawPlayerPreview(g, x, y, w, h, yaw, pitch, zoom);
            }

            @Override
            public dev.lumora.core.cosmetics.ui.CardPictures pictures() {
                return CosmeticsModule.this.pictures();
            }

            @Override
            public CosmeticNames.Look previewName() {
                return names.look(cosmetics.previewWorn());
            }

            @Override
            public NameFx.Style previewEffect() {
                return cosmetics.effect(cosmetics.previewWorn());
            }

            @Override
            public boolean inWorld() {
                return platform != null && extras().playerRotation() != null;
            }

            @Override
            public boolean wheelKeyDown() {
                return platform != null && wheelKey != null && wheelKey.key() != Keys.UNBOUND && platform.keys().isDown(wheelKey.key());
            }

            @Override
            public String joinKey() {
                return joinKey == null ? "" : context.keybinds().keyName(joinKey.key());
            }

            @Override
            public String bindJoinKey(int key) {
                return joinKey == null || joinKey.setKey(key) ? null : joinKey.conflictWith(key).orElse("?");
            }

            @Override
            public void openSettings() {
                if (platform != null) {
                    platform.views().openAddonSettings(ID);
                }
            }
        };
    }

    /** The running module, {@code null} while switched off. */
    public static CosmeticsModule active() {
        return active;
    }

    /** Whether the own pets are drawn in first person. */
    public static boolean petsInFirstPerson() {
        CosmeticsModule m = active;
        return m != null && m.petsFirstPerson.get();
    }

    /** Whether animated names are drawn in the tab list. */
    public static boolean namesInTab() {
        CosmeticsModule m = active;
        return m != null && m.namesInTab.get();
    }

    /** Whether animated names are drawn in the chat. */
    public static boolean namesInChat() {
        CosmeticsModule m = active;
        return m != null && m.namesInChat.get();
    }

    /** Opens the cosmetics menu. */
    public void openMenu() {
        if (platform != null) {
            platform.views().show(new CosmeticsView(cosmetics, host()));
        }
    }

    /** Opens the emote menu. */
    public void openEmotes() {
        if (platform != null) {
            platform.views().show(new EmotesView(cosmetics, host()));
        }
    }

    /** Opens the emote wheel editor (all pages; a slot opens the emote list to swap). */
    public void openWheelEditor() {
        if (platform != null) {
            platform.views().show(new EmoteWheelView(cosmetics, host(), true, 0));
        }
    }

    /** Opens the emote list for one wheel slot. */
    public void openEmotePicker(int page, int slot) {
        if (platform != null) {
            platform.views().show(new dev.lumora.core.cosmetics.ui.EmotePickerView(cosmetics, host(), page, slot));
        }
    }

    /** Opens the emote wheel (only in a world). */
    public void openWheel() {
        if (platform != null && extras().playerRotation() != null) {
            platform.views().show(new EmoteWheelView(cosmetics, host()));
        }
    }
}
