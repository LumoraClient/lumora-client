package dev.lumora.core.cosmetics;

import dev.lumora.api.game.WorldAccess;
import dev.lumora.core.cosmetics.anim.Animation;
import dev.lumora.core.cosmetics.anim.AnimationController;
import dev.lumora.core.cosmetics.anim.Molang;
import dev.lumora.core.cosmetics.anim.PoseBuffer;
import dev.lumora.core.cosmetics.model.CosmeticMesh;
import dev.lumora.core.cosmetics.model.MeshBuilder;
import dev.lumora.social.PlayerSkins;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * The cosmetics and emote runtime ("AnimationManager"): per drawn player it keeps the animation controllers (emote
 * layer over Minecraft's motion, per cosmetic a state controller plus an overlay controller) and builds a
 * {@link PlayerFrame}. Work happens only for players that are actually drawn, in the frame they are drawn; state of
 * players not drawn for a while is dropped.
 * <p>
 * Synchronisation with other players is not part of this version ("local only"): other players come from a
 * {@link RemoteSource}, which is empty, so players without data are drawn exactly as Minecraft draws them. The local
 * preview has its own state and never touches what is equipped.
 * <p>
 * Called from the render thread (frames) and the client thread (commands); both are the same thread in Minecraft.
 */
public final class Cosmetics {
    /** Cross-fade between emotes and from Minecraft's motion into an emote (seconds). */
    static final double EMOTE_FADE_IN = 0.2;
    static final double EMOTE_FADE_OUT = 0.3;
    static final double STATE_FADE = 0.25;
    /** States of players not drawn for this long are dropped (ms). */
    static final long FORGET_MS = 10_000;
    private static final AttachPoint[] POINTS = AttachPoint.values();
    private static final String[] EMOTE_BONES = {"head", "body", "right_arm", "left_arm", "right_leg", "left_leg", "root", EmotePose.FLASH, EmotePose.CHOICE,
            EmotePose.PAINT};
    /** How long two players take to turn to each other and step closer (seconds). */
    private static final double APPROACH = 0.35;

    /** One worn cosmetic: id and its options (variant, offset). */
    public record Worn(String id, CosmeticsState.Options options) {
    }

    /** A worn cosmetic with its definition. */
    public record WornDefinition(CosmeticDefinition definition, CosmeticsState.Options options) {
    }

    /** Cosmetics and emotes of other players (from the sync), none by default. Read on the render thread. */
    public interface RemoteSource {
        RemoteSource NONE = new RemoteSource() {
        };

        default Collection<Worn> loadout(UUID player) {
            return List.of();
        }

        default EmoteDefinition emote(UUID player) {
            return null;
        }

        /** Whether anybody has an emote that others can join ({@link EmoteDefinition#joinable}). */
        default boolean syncedEmotes() {
            return false;
        }

        /** When the player's current emote started (seconds on {@link #now()}'s clock); a new value restarts it. */
        default double emoteStart(UUID player) {
            return 0;
        }
    }

    /** A sound or particle keyframe of an emote, at the feet of the player who performs it. */
    public interface Effects {
        void play(Animation.Event event, double x, double y, double z);
    }

    /** Uploads an own cosmetic's texture; returns the texture id or {@code null} (render thread). */
    public interface TextureUploader {
        String upload(String key, int width, int height, int[] argb);
    }

    private static volatile Cosmetics instance;

    private final CosmeticRegistry registry;
    private final CosmeticsState state;
    private RemoteSource remote = RemoteSource.NONE;
    private TextureUploader uploader;
    private final Map<String, String> uploaded = new HashMap<>();
    private final Map<String, String> skinTextures = new HashMap<>();
    private java.util.function.Function<String, PlayerSkins.Skin> skins = PlayerSkins::of;
    private final Set<String> failedUploads = new java.util.HashSet<>();
    private final Map<String, Tinted> tinted = new HashMap<>();
    /** Reads and prepares textures for picked colours away from the render thread. */
    private java.util.concurrent.Executor worker = java.util.concurrent.ForkJoinPool.commonPool();
    private final PlayerAnimState self = new PlayerAnimState();
    private final PlayerAnimState preview = new PlayerAnimState();
    private final Map<UUID, PlayerAnimState> others = new HashMap<>();
    private volatile List<CosmeticDefinition> equipped = List.of();
    /** The own player, as the account says or as it was last drawn. */
    private volatile UUID selfId;
    private final Set<String> previewSet = new LinkedHashSet<>();
    private List<CosmeticDefinition> previewDefs = List.of();
    private double previewYaw;
    private boolean showOwn = true;
    private boolean showOthers = true;
    private final List<CosmeticDefinition> defsBuf = new ArrayList<>();
    private final List<CosmeticsState.Options> optsBuf = new ArrayList<>();
    private boolean animate = true;
    /** Shown is always this moment ({@link CosmeticPicture}), NaN: time goes on. */
    private double moment = Double.NaN;
    private boolean stopOnMove = true;
    private Effects effects = (e, x, y, z) -> { };
    private final BeatClock beat = new BeatClock();
    private final EmoteGroups groups = new EmoteGroups(this::ended);
    /** The own eyes at the last tick, {@code null} outside a world. */
    private WorldAccess.ViewPoint me;
    /** Told when the own emote starts ({@code def}) or is stopped by the player or by walking ({@code null}). */
    private Consumer<EmoteDefinition> emoteListener = e -> { };
    private long lastCleanup;

    /** How far to each side of its player a pet runs, strolls and sits, half its own size included (blocks). */
    public static final double PET_REACH = 3.5;

    /** Whether a loadout has a pet; looked up again when the server sent a new one. */
    private record PetCheck(Collection<Worn> loadout, boolean pet) {
    }

    private final Map<UUID, PetCheck> pets = new HashMap<>();
    /** Frames built (diagnostics, smoke test). */
    private volatile int frames;

    public Cosmetics(CosmeticRegistry registry, CosmeticsState state) {
        this.registry = registry;
        this.state = state;
        refreshEquipped();
    }

    /** The running instance, {@code null} while the module is off. */
    public static Cosmetics get() {
        return instance;
    }

    public static void set(Cosmetics c) {
        instance = c;
    }

    public CosmeticRegistry registry() {
        return registry;
    }

    public CosmeticsState state() {
        return state;
    }

    public void remote(RemoteSource source) {
        this.remote = source == null ? RemoteSource.NONE : source;
    }

    public void uploader(TextureUploader u) {
        this.uploader = u;
    }

    void worker(java.util.concurrent.Executor e) {
        this.worker = e;
    }

    /** Plays the effects of emotes: sounds of the own player only, particles of every player drawn. */
    public void effects(Effects sink) {
        this.effects = sink == null ? (e, x, y, z) -> { } : sink;
    }

    /** The beat emotes dance to. */
    public BeatClock beat() {
        return beat;
    }

    public void emoteListener(Consumer<EmoteDefinition> listener) {
        this.emoteListener = listener == null ? e -> { } : listener;
    }

    public void options(boolean showOwn, boolean showOthers, boolean animate, boolean stopOnMove) {
        this.showOwn = showOwn;
        this.showOthers = showOthers;
        this.animate = animate;
        this.stopOnMove = stopOnMove;
    }

    /** The own player's id: its name in the world and the tab list shows the own name cosmetics. */
    public void self(UUID id) {
        if (id != null) {
            selfId = id;
        }
    }

    UUID self() {
        return selfId;
    }

    /** Symbol and title cosmetics of {@code player} (own or synced), empty if there are none or they are hidden. */
    public List<WornDefinition> names(UUID player) {
        if (player == null) {
            return List.of();
        }
        List<WornDefinition> out = null;
        if (player.equals(selfId)) {
            if (!showOwn) {
                return List.of();
            }
            for (CosmeticDefinition d : equipped) {
                if (d.nameStyle() != null) {
                    out = out == null ? new ArrayList<>(2) : out;
                    out.add(new WornDefinition(d, state.options(d.id())));
                }
            }
        } else if (showOthers) {
            for (Worn w : remote.loadout(player)) {
                CosmeticDefinition d = registry.cosmetic(w.id());
                if (d != null && d.nameStyle() != null && !d.custom()) {
                    out = out == null ? new ArrayList<>(2) : out;
                    out.add(new WornDefinition(d, w.options() == null ? CosmeticsState.Options.DEFAULT : w.options()));
                }
            }
        }
        return out == null ? List.of() : out;
    }

    /** How the name of {@code player} is animated, {@code null} for not at all. */
    public static NameFx.Style nameEffect(UUID player) {
        Cosmetics c = instance;
        return c == null || player == null ? null : c.effect(c.names(player));
    }

    /** The first effect and the first style of the name among these, together. */
    NameFx.Style effect(Iterable<WornDefinition> worn) {
        NameFx.Style colors = null;
        NameFx.Style moves = null;
        for (WornDefinition w : worn) {
            NameFx.Style s = NameFx.Style.of(w.definition(), w.options());
            if (s == null) {
                continue;
            }
            if (s.effect().colorsOnly()) {
                colors = colors == null ? s : colors;
            } else {
                moves = moves == null ? s : moves;
            }
        }
        return NameFx.Style.of(colors, moves);
    }

    /** The clock of the name animations; stands still while animations are switched off. */
    public static double nameTime() {
        Cosmetics c = instance;
        return c != null && !c.animate ? 1.35 : now();
    }

    /** What the preview shows, with the chosen options. */
    public List<WornDefinition> previewWorn() {
        List<WornDefinition> out = new ArrayList<>();
        for (CosmeticDefinition d : previewDefs) {
            out.add(new WornDefinition(d, state.options(d.id())));
        }
        return out;
    }

    public int frames() {
        return frames;
    }

    /** The runtime clock in seconds. */
    public static double now() {
        return System.nanoTime() / 1e9;
    }

    // --- equipping

    public void equip(CosmeticDefinition d) {
        if (d != null && d.unlocked()) {
            state.equip(d, registry);
            refreshEquipped();
        }
    }

    public void unequip(String id) {
        state.unequip(id);
        refreshEquipped();
    }

    public void setEquipped(Collection<String> ids) {
        state.setEquipped(ids);
        refreshEquipped();
    }

    private void refreshEquipped() {
        List<CosmeticDefinition> list = new ArrayList<>();
        for (String id : state.equipped()) {
            CosmeticDefinition d = registry.cosmetic(id);
            if (d != null) {
                list.add(d);
            }
        }
        equipped = List.copyOf(list);
    }

    public List<CosmeticDefinition> equippedDefinitions() {
        return equipped;
    }

    // --- preview (local only)

    /** What the preview shows (starts as what is worn). */
    public Set<String> previewSet() {
        return new LinkedHashSet<>(previewSet);
    }

    public void setPreview(Collection<String> ids) {
        previewSet.clear();
        previewSet.addAll(ids);
        List<CosmeticDefinition> list = new ArrayList<>();
        for (String id : previewSet) {
            CosmeticDefinition d = registry.cosmetic(id);
            if (d != null) {
                list.add(d);
            }
        }
        previewDefs = List.copyOf(list);
    }

    /** Adds or removes one cosmetic in the preview; others of the same slot leave it. */
    public void togglePreview(CosmeticDefinition d) {
        Set<String> next = new LinkedHashSet<>(previewSet);
        if (!next.remove(d.id())) {
            next.removeIf(id -> {
                CosmeticDefinition o = registry.cosmetic(id);
                return o != null && o.slot().equals(d.slot());
            });
            next.add(d.id());
        }
        setPreview(next);
    }

    /** How far the preview is turned (degrees, 0: the player looks at the viewer). */
    public void previewYaw(double yaw) {
        previewYaw = yaw;
    }

    public void previewEmote(EmoteDefinition e) {
        if (e == null) {
            preview.stopEmote(now());
        } else {
            // the preview has nobody to wait for
            preview.playEmote(chosen(e), new EmoteGroups.Part(e.keyframes(), now(), false));
        }
    }

    public EmoteDefinition previewEmote() {
        return preview.emoteDef == null ? null : preview.emoteDef.game();
    }

    /**
     * {@code true} while the preview emote still plays (not yet at its end). Ended emotes are noticed when the preview
     * is drawn, so the menu can start them again for a looping preview.
     */
    public boolean previewEmoteRunning() {
        if (preview.emote.current() == null) {
            return false;
        }
        advance(preview, null, now());
        return preview.emote.current() != null;
    }

    // --- own emotes

    /** Plays an emote on the own player (restarts if it is already playing). */
    public boolean playEmote(EmoteDefinition e) {
        if (e == null || !e.unlocked()) {
            return false;
        }
        EmoteDefinition plays = chosen(e);
        self.playEmote(plays, EmoteGroups.alone(plays, now()));
        emoteListener.accept(plays);
        return true;
    }

    /** In a game one of the choices, by chance; any other emote is played as it is. */
    private EmoteDefinition chosen(EmoteDefinition e) {
        List<EmoteDefinition> all = registry.choices(e);
        return all.isEmpty() ? e : all.get(java.util.concurrent.ThreadLocalRandom.current().nextInt(all.size()));
    }

    /** Somebody close by with an emote the own player can join. */
    public record Invitation(UUID player, String name, EmoteDefinition emote) {
    }

    private Invitation invitation;

    /** The nearest player whose emote can be joined right now, {@code null} if there is none. */
    public Invitation invitation() {
        return invitation;
    }

    /** Starts the emote of {@link #invitation()}; doing that close by is all it takes to join. */
    public boolean join() {
        Invitation i = invitation;
        EmoteDefinition e = i == null ? null : joinable(i.player);
        invitation = null;
        return e != null && playEmote(e);
    }

    /** Once per client tick: finds out who performs an emote with whom. */
    void tick(WorldAccess world) {
        invitation = null;
        me = world == null ? null : world.viewPoint().orElse(null);
        EmoteDefinition own = self.emote.current() == null ? null : self.emoteDef;
        boolean synced = own != null && own.joinable();
        if (me == null || !synced && !(showOthers && remote.syncedEmotes())) {
            groups.clear();
            return;
        }
        List<EmoteGroups.Performer> list = new ArrayList<>();
        List<WorldAccess.PlayerInfo> near = showOthers ? world.players(CosmeticsSync.WATCH_LIMIT) : List.of();
        if (synced) {
            list.add(new EmoteGroups.Performer(me.id(), own, self.started, me.x(), me.y(), me.z()));
        }
        for (WorldAccess.PlayerInfo p : near) {
            EmoteDefinition e = remote.emote(p.id());
            if (e != null && e.joinable()) {
                list.add(new EmoteGroups.Performer(p.id(), e, remote.emoteStart(p.id()), p.x(), p.y(), p.z()));
            }
        }
        groups.update(list, now());
        double best = Double.MAX_VALUE;
        for (WorldAccess.PlayerInfo p : near) {
            EmoteDefinition e = joinable(p.id());
            double d = (p.x() - me.x()) * (p.x() - me.x()) + (p.y() - me.y()) * (p.y() - me.y()) + (p.z() - me.z()) * (p.z() - me.z());
            if (e != null && d < best) {
                best = d;
                invitation = new Invitation(p.id(), p.name(), e);
            }
        }
    }

    /** The emote {@code player} performs and the own player could join by starting it, {@code null} if there is none. */
    public EmoteDefinition joinable(UUID player) {
        EmoteDefinition e = me == null || player == null || !showOthers ? null : groups.joinable(player, me.x(), me.y(), me.z(), now());
        return e == null || !e.unlocked() || e == currentEmote() ? null : e;
    }

    private boolean ended(EmoteDefinition e, EmoteGroups.Part part, double now) {
        double led = part.waiting() ? Double.NaN : beat.time(e, part.keyframes(), part.start(), now);
        return part.keyframes().finished(Double.isNaN(led) ? now - part.start() : led);
    }

    public void stopEmote() {
        boolean was = self.emote.current() != null;
        self.stopEmote(now());
        if (was) {
            emoteListener.accept(null);
        }
    }

    /** The emote the own player plays, {@code null} if none (also while it fades out). */
    public EmoteDefinition currentEmote() {
        return self.emote.current() == null ? null : self.emoteDef.game();
    }

    /** {@code true} while an own emote plays or fades out. */
    public boolean emoting() {
        return self.emote.active(now());
    }

    /**
     * Whether an emote moves another player's body right now or is about to (it may lie, jump or turn outside the player's
     * bounding box, so the player culling leaves these players alone). Render thread; no allocation.
     */
    public static boolean emoting(UUID player) {
        Cosmetics c = instance;
        if (c == null || !c.showOthers || player == null) {
            return false;
        }
        PlayerAnimState st = c.others.get(player);
        if (st != null && st.emote.active(now())) {
            return true;
        }
        // started, but the player has not been drawn since
        return c.remote.emote(player) != null && (st == null || st.remoteStart != c.remote.emoteStart(player));
    }

    /**
     * Whether another player has a pet or companion that runs around on its own. It is drawn together with its player, so
     * the player culling must not leave that player out while the pet can be seen. Render thread; allocates only when the
     * player's cosmetics changed.
     */
    public static boolean hasPet(UUID player) {
        Cosmetics c = instance;
        if (c == null || !c.showOthers || player == null) {
            return false;
        }
        Collection<Worn> worn = c.remote.loadout(player);
        if (worn.isEmpty()) {
            return false;
        }
        PetCheck known = c.pets.get(player);
        if (known == null || known.loadout != worn) {
            boolean pet = false;
            for (Worn w : worn) {
                CosmeticDefinition d = c.registry.cosmetic(w.id());
                if (d != null && d.follow() != null && !d.custom()) {
                    pet = true;
                    break;
                }
            }
            if (known == null && c.pets.size() >= 512) {
                c.pets.clear(); // long sessions on big servers
            }
            known = new PetCheck(worn, pet);
            c.pets.put(player, known);
        }
        return known.pet;
    }

    /**
     * Whether a pet of this player is right now outside the space the player culling looks at: more than
     * {@link #PET_REACH} beside the player at {@code x, z} or out of the heights {@code y0} to {@code y1}.
     */
    public static boolean petStrays(UUID player, double x, double z, double y0, double y1) {
        Cosmetics c = instance;
        PlayerAnimState st = c == null ? null : c.others.get(player);
        if (st == null) {
            return false;
        }
        double now = now();
        for (CosmeticInstance i : st.cosmetics.values()) {
            Follower f = i.follower;
            if (f != null && f.present(now) && (Math.abs(f.x() - x) > PET_REACH - 0.5 || Math.abs(f.z() - z) > PET_REACH - 0.5
                    || f.y() < y0 || f.y() + 0.6 > y1)) {
                return true;
            }
        }
        return false;
    }

    /** Leaving a world: emotes end, other players are forgotten. */
    public void reset() {
        pets.clear();
        groups.clear();
        me = null;
        self.emote.reset();
        self.emoteDef = null;
        others.clear();
    }

    // --- frames

    /** What the own player has on under this id (tests). */
    CosmeticInstance instance(String id) {
        return self.cosmetics.get(id);
    }

    private final PetFrame ownPets = new PetFrame();

    /**
     * The own pets where they are in the world, for pictures without the own player (first person). {@code in} is filled
     * as for {@link #frame}.
     */
    public PetFrame pets(PlayerInput in) {
        ownPets.clear();
        boolean any = false;
        for (CosmeticDefinition d : equipped) {
            any |= d.follow() != null;
        }
        if (!any || !showOwn || !in.self || in.id == null) {
            return ownPets;
        }
        in.petsOnly = true;
        PlayerFrame f = frame(in);
        in.petsOnly = false;
        for (int i = 0; f != null && i < f.count(); i++) {
            PlayerFrame.Item it = f.item(i);
            ownPets.add(self.cosmetics.get(it.id()).follower, it.mesh(), it.texture(), it.render(), it.color());
        }
        return ownPets;
    }

    /**
     * The frame for a player about to be drawn, or {@code null} if there is nothing to draw or pose (then the
     * adapter does nothing at all).
     */
    public PlayerFrame frame(PlayerInput in) {
        if (in == null || in.id == null && !in.self) {
            return null;
        }
        long ms = System.currentTimeMillis();
        double now = Double.isNaN(moment) ? now() : moment;
        PlayerAnimState st;
        defsBuf.clear();
        optsBuf.clear();
        if (in.preview) {
            st = preview;
            for (CosmeticDefinition d : previewDefs) {
                defsBuf.add(d);
                optsBuf.add(state.options(d.id()));
            }
        } else if (in.self) {
            st = self;
            self(in.id);
            if (showOwn) {
                for (CosmeticDefinition d : equipped) {
                    defsBuf.add(d);
                    optsBuf.add(state.options(d.id()));
                }
            }
        } else {
            if (!showOthers) {
                return null;
            }
            Collection<Worn> worn = remote.loadout(in.id);
            EmoteDefinition e = remote.emote(in.id);
            PlayerAnimState existing = others.get(in.id);
            if (worn.isEmpty() && e == null && existing == null) {
                return null;
            }
            st = existing != null ? existing : new PlayerAnimState();
            others.put(in.id, st);
            double start = remote.emoteStart(in.id);
            if (e == null) {
                if (st.emote.current() != null) {
                    st.stopEmote(now);
                }
                st.remoteStart = 0;
            } else if (start != st.remoteStart) {
                st.remoteStart = start;
                st.playEmote(e, EmoteGroups.alone(e, start > 0 ? Math.min(start, now) : now));
            }
            for (Worn w : worn) {
                CosmeticDefinition d = registry.cosmetic(w.id());
                if (d != null && !d.custom()) {
                    defsBuf.add(d);
                    optsBuf.add(w.options() == null ? CosmeticsState.Options.DEFAULT : w.options());
                }
            }
        }
        st.lastSeen = ms;
        cleanup(ms);
        st.fillScope(in);
        // the figure in the inventory is built besides the player in the world and must not change what that one shows
        boolean menu = !in.preview && !in.petsOnly && dev.lumora.core.extras.NameTagsModule.inMenu();
        PlayerFrame frame = menu ? st.menuFrame : st.frame;
        if (!in.petsOnly) {
            emote(st, frame, in, now);
            if (!in.preview && !menu) {
                approach(st, frame.pose, in, now);
            }
        }
        // cosmetics
        frame.clearItems();
        if (!in.petsOnly) {
            st.showChoice(frame);
            paint(st, frame, in, menu, now);
        }
        String playerState = in.state();
        boolean emoting = st.emote.current() != null;
        for (int i = 0; i < defsBuf.size(); i++) {
            CosmeticDefinition d = defsBuf.get(i);
            if (d.model() == null) {
                continue; // symbols and titles: drawn with the name (CosmeticNames)
            }
            if (in.petsOnly && d.follow() == null) {
                continue;
            }
            CosmeticsState.Options opts = optsBuf.get(i);
            // the skin of a named player as soon as it is there, else the wearer's
            String named = d.skin() && opts.skin() != null ? skinTexture(opts.skin()) : null;
            String texture = !d.skin() ? texture(d, opts) : named != null ? named : in.skin != null ? in.skin : d.texture();
            if (texture == null) {
                continue;
            }
            boolean follows = d.follow() != null;
            Map<String, CosmeticInstance> made = follows && menu ? st.menuPets : st.cosmetics;
            CosmeticInstance c = made.get(d.id());
            if (c == null || c.def != d) {
                c = new CosmeticInstance(d, st.scope);
                made.put(d.id(), c);
            }
            c.used = ms;
            if (d.skin()) {
                boolean slim = named != null ? skins.apply(opts.skin()).slim() : in.slim;
                c.builder.without(slim ? "_wide" : "_slim");
            }
            boolean still = in.preview || menu;
            if (follows && !still) {
                c.follow(in, now, !emoting);
                if (c.follower.size() <= 0) {
                    continue;
                }
            }
            CosmeticMesh mesh = c.build(now, !follows ? playerState : still ? Follower.stillState(d.follow()) : c.follower.state(), emoting && !follows, animate,
                    opts.speed(), in.age / 20.0);
            CosmeticMesh parts = c.parts();
            CosmeticMesh sparks = c.sparks == null ? null : c.sparks(opts, in, frame.pose, still, viewer(in, menu), animate);
            place(c, mesh, opts, in, frame, still);
            if (parts != null) {
                place(c, parts, opts, in, frame, still);
            }
            if (sparks != null) {
                place(c, sparks, opts, in, frame, still);
            }
            RenderMode render = opts.render(d.render());
            if (render == RenderMode.EMISSIVE) {
                mesh.glow();
                if (parts != null) {
                    parts.glow();
                }
            }
            int alpha = opts.opacity() * 255 / 100 << 24;
            CosmeticDefinition.Variant v = d.variant(opts.variant());
            int picked = d.skin() ? 0 : opts.color(); // a skin keeps its colours, whatever another client sends
            boolean rgb = v != null && v.id().equals(Fireworks.RGB) && opts.color() == 0;
            int rainbow = rgb ? 0xFF000000 | java.awt.Color.HSBtoRGB((float) (animate ? now * 0.12 * opts.speed() / 100 % 1 : 0), 0.8f, 1) : 0;
            if (parts != null) {
                add(frame, d, parts, v == null ? d.parts() : v.texture(), render, alpha, rainbow, follows);
            }
            if (!d.onlySparks()) {
                add(frame, d, mesh, texture, render, alpha, rainbow != 0 && !d.skin() ? rainbow : picked, follows);
            }
            if (sparks != null) {
                add(frame, d, sparks, Fireworks.texture(v == null ? null : v.id()), RenderMode.EMISSIVE, alpha, picked, follows);
            }
        }
        if (st.cosmetics.size() > defsBuf.size()) {
            st.cosmetics.values().removeIf(c -> c.used != ms);
        }
        if (menu && st.menuPets.size() > defsBuf.size()) {
            st.menuPets.values().removeIf(c -> c.used != ms);
        }
        frame.glowLast();
        frames++;
        return frame.isEmpty() ? null : frame;
    }

    /** Adds a mesh in the colours of its texture ({@code color} 0) or in one the player picked. */
    private void add(PlayerFrame frame, CosmeticDefinition d, CosmeticMesh mesh, String texture, RenderMode render, int alpha, int color, boolean follows) {
        if (color == 0) {
            frame.add(d.id(), mesh, texture, render, alpha | 0xFFFFFF, follows);
            return;
        }
        int argb = alpha | color & 0xFFFFFF;
        Tinted t = tinted(d, texture);
        if (t.neutral == null) {
            frame.add(d.id(), mesh, texture, render, argb, follows); // not ready yet
            return;
        }
        frame.add(d.id(), mesh, t.neutral, render, argb, follows);
        if (t.details != null) {
            frame.add(d.id(), mesh, t.details, render, alpha | 0xFFFFFF, follows);
        }
    }

    /** Where the viewer is, from the direction the player's body looks in (radians, clockwise from above; 0: in front). */
    private double viewer(PlayerInput in, boolean menu) {
        if (in.preview) {
            return Math.toRadians(-previewYaw);
        }
        if (menu) {
            return 0;
        }
        if (in.self || me == null) {
            return Math.toRadians(in.seenFromFront ? in.headYaw : in.headYaw + 180);
        }
        return Math.atan2(-(me.x() - in.x), me.z() - in.z) - Math.toRadians(in.bodyYaw);
    }

    /** Light painting: the year in the air as far as it is written, and the arm that writes it. */
    private void paint(PlayerAnimState st, PlayerFrame frame, PlayerInput in, boolean menu, double now) {
        double done = frame.pose.painted();
        double seen = frame.pose.paintSeen();
        if (done <= 0 || seen <= 0) {
            st.paintSide = 0;
            return;
        }
        if (st.paintSide == 0 || in.preview) {
            // written for whoever watches when it begins, and kept that way
            st.paintSide = Math.cos(viewer(in, menu)) >= 0 ? 1 : -1;
        }
        if (st.painting == null) {
            st.painting = new dev.lumora.core.cosmetics.model.SparkMesh(AttachPoint.ROOT);
        }
        dev.lumora.core.cosmetics.model.SparkMesh out = st.painting;
        out.begin((int) Math.floor(now * 3));
        float[] pen = new float[4];
        Fireworks.paint(out, now, done, seen, st.paintSide < 0, pen);
        if (done < 1) {
            // from the raised arm to the pen and back again
            double w = Math.min(1, Math.min(done / 0.03, (1 - done) / 0.03));
            frame.pose.aim(AttachPoint.RIGHT_ARM, pen[0], 24 - pen[1], pen[2], w);
            // a sparkler from the hand to where it writes
            float dx = pen[0] + 5;
            float dy = pen[1] - 22;
            float len = (float) Math.sqrt(dx * dx + dy * dy + pen[2] * pen[2]);
            float hand = 10 / len;
            out.line(-5 + dx * hand, 22 + dy * hand, pen[2] * hand, pen[0], pen[1], pen[2], 0.45f, 0, 0.5f);
            out.star(pen[0], pen[1], pen[2], (float) (pen[3] * 2.2 + 1.6 + 1.4 * Fireworks.noise((long) (now * 20), 1)), 0);
            for (int s = 0; s < 8; s++) {
                long step = (long) (now * 20);
                float a = (float) (Fireworks.noise(step, s + 5) * Math.PI * 2);
                float r = (float) (1.2 + 2.6 * Fireworks.noise(step, s + 20)) * (0.4f + 0.6f * pen[3]);
                out.streak(pen[0] + (float) Math.cos(a) * r, pen[1] + (float) Math.sin(a) * r, pen[2], pen[0], pen[1], pen[2], 0.5f, s * 2, 0.1f);
            }
        }
        frame.add("light_painting", out.mesh(), Fireworks.texture(Fireworks.RGB), RenderMode.EMISSIVE, -1, false);
    }

    /** Brings a mesh into the shape the player chose and to its place; {@code still}: beside the figure of a menu. */
    private static void place(CosmeticInstance c, CosmeticMesh mesh, CosmeticsState.Options opts, PlayerInput in, PlayerFrame frame, boolean still) {
        if (opts.hasShape()) {
            c.shape(mesh, opts);
        }
        if (opts.hasOffset()) {
            mesh.translate(opts.x() / 16f, -opts.y() / 16f, opts.z() / 16f);
        }
        if (c.follower != null && still) {
            Follower.applyStill(c.def.follow(), mesh);
        } else if (c.follower != null && !in.petsOnly) {
            c.follower.apply(mesh, in, frame.pose);
        }
    }

    /** The emote layer of a frame. */
    private void emote(PlayerAnimState st, PlayerFrame frame, PlayerInput in, double now) {
        if (!in.preview && st.emoteDef != null && st.emote.current() != null && st.emoteDef.joinable()) {
            st.take(groups.part(in.id, st.started), now);
        }
        boolean playing = st.emote.current() != null;
        advance(st, in.preview ? null : in, now);
        if (in.self && !in.preview && playing && st.emote.current() == null && st.emoteDef.synced()) {
            // others may not have seen the partner and would let this player wait on
            emoteListener.accept(null);
        }
        if (in.self && !in.preview && stopOnMove && st.emoteDef != null && st.emoteDef.stopOnMove()
                && st.emote.current() != null && moving(in) && now - st.emote.currentStart() > 0.3) {
            st.stopEmote(now);
            emoteListener.accept(null);
        }
        if (st.emote.active(now)) {
            st.emoteBuffer.clear();
            st.emote.sample(now, st.emoteBuffer, 1);
            frame.pose.from(st.emoteBuffer);
        } else {
            frame.pose.clear();
            if (st.emote.current() == null) {
                st.emoteDef = null;
            }
        }
    }

    /** Two players who perform a synced emote turn to each other and are drawn as close as it needs. */
    private void approach(PlayerAnimState st, EmotePose pose, PlayerInput in, double now) {
        EmoteDefinition e = st.emote.current() == null ? null : st.emoteDef;
        EmoteGroups.Performer with = e == null || e.distance() <= 0 || st.part.waiting() ? null : groups.partner(in.id);
        double step = Math.max(0, now - st.approachTime) / APPROACH;
        st.approachTime = now;
        st.near = Math.max(0, Math.min(1, with == null ? st.near - step : st.near + step));
        if (with != null) {
            double dx = with.x() - in.x;
            double dz = with.z() - in.z;
            double far = Math.sqrt(dx * dx + dz * dz);
            if (far > 0.05) { // inside each other there is no direction
                // into the space the body turn leaves: the player looks along -z
                double b = Math.toRadians(180 - in.bodyYaw);
                double x = (dx * Math.cos(b) - dz * Math.sin(b)) / far;
                double z = (dx * Math.sin(b) + dz * Math.cos(b)) / far;
                double go = (far - e.distance()) / 2 / in.scale;
                double turn = Math.atan2(-x, -z);
                st.toX = x * go;
                st.toZ = z * go;
                st.toTurn = turn + 2 * Math.PI * Math.round((st.toTurn - turn) / (2 * Math.PI)); // never the long way round
            }
        }
        if (st.near <= 0) {
            st.toTurn = 0;
            return;
        }
        double w = st.near * st.near * (3 - 2 * st.near);
        pose.approach((float) (st.toX * w), (float) (st.toZ * w), (float) (st.toTurn * w));
    }

    /** Moves an emote on, with the beat if there is one; {@code in}: whose effects are played, {@code null} for nobody's. */
    private void advance(PlayerAnimState st, PlayerInput in, double now) {
        Animation a = st.emote.current();
        if (a == null) {
            st.emote.update(now, EMOTE_FADE_OUT, null);
            return;
        }
        EmoteDefinition e = st.emoteDef;
        st.emote.lead(st.part.waiting() ? Double.NaN : beat.time(e, a, st.part.start(), now), now);
        st.emote.update(now, EMOTE_FADE_OUT, in == null || in.invisible || a.events().isEmpty() ? null : event -> {
            boolean plays = switch (event.kind()) {
                case "sound" -> e.sound() && in.self;
                case "particle" -> e.particles();
                default -> false;
            };
            if (plays) {
                effects.play(event, in.x, in.y, in.z);
            }
        });
    }

    private static boolean moving(PlayerInput in) {
        return in.groundSpeed > 0.06f || !in.onGround && in.verticalSpeed > 0.1f || in.swimming || in.gliding;
    }

    private String texture(CosmeticDefinition d, CosmeticsState.Options opts) {
        if (d.texture() != null) {
            CosmeticDefinition.Variant v = d.variant(opts.variant());
            return v == null ? d.texture() : v.texture();
        }
        String done = uploaded.get(d.id());
        if (done != null || uploader == null || d.pixels() == null || failedUploads.contains(d.id())) {
            return done;
        }
        String key = d.id().toLowerCase(java.util.Locale.ROOT).replaceAll("[^a-z0-9_.-]", "_");
        String id = uploader.upload(key, d.pixelWidth(), d.pixelHeight(), d.pixels());
        if (id == null) {
            failedUploads.add(d.id());
        } else {
            uploaded.put(d.id(), id);
        }
        return id;
    }

    /** The uploaded skin of this player, {@code null} while it is loading or if there is none. */
    private String skinTexture(String player) {
        String done = skinTextures.get(player);
        if (done != null || uploader == null || skinTextures.containsKey(player)) {
            return done;
        }
        PlayerSkins.Skin s = skins.apply(player);
        if (s.state() == PlayerSkins.State.READY) {
            done = uploader.upload("player_skin_" + player.toLowerCase(java.util.Locale.ROOT), 64, 64, s.pixels());
            skinTextures.put(player, done); // null: the version cannot, not asked again
        }
        return done;
    }

    /** How far the skin of this player is (for the menu). */
    public PlayerSkins.State skinState(String player) {
        return skins.apply(player).state();
    }

    /** Where skins of named players come from (tests). */
    public void skins(java.util.function.Function<String, PlayerSkins.Skin> source) {
        skins = source;
        skinTextures.clear();
    }

    /** The two textures a cosmetic in a picked colour is drawn with, {@code neutral} is {@code null} until they are there. */
    private static final class Tinted {
        java.util.concurrent.CompletableFuture<CosmeticTint> loading;
        String neutral;
        String details;
    }

    private Tinted tinted(CosmeticDefinition d, String texture) {
        Tinted t = tinted.get(texture);
        if (t == null) {
            t = new Tinted();
            tinted.put(texture, t);
            if (uploader != null) {
                t.loading = java.util.concurrent.CompletableFuture.supplyAsync(() -> d.pixels() == null ? CosmeticTint.load(texture)
                        : CosmeticTint.of(d.pixelWidth(), d.pixelHeight(), d.pixels()), worker);
            }
        }
        if (t.loading != null && t.loading.isDone()) {
            CosmeticTint made = t.loading.isCompletedExceptionally() ? null : t.loading.join();
            t.loading = null;
            if (made != null) {
                // "tint/": own cosmetics cannot have a slash in their key
                String key = texture.substring(Math.max(texture.lastIndexOf('/'), texture.lastIndexOf(':')) + 1).replace(".png", "");
                String details = made.details() == null ? null : uploader.upload("tint/details_" + key, made.width(), made.height(), made.details());
                if (made.details() == null || details != null) {
                    t.details = details;
                    t.neutral = uploader.upload("tint/" + (d.custom() ? "own_" : "") + key, made.width(), made.height(), made.neutral());
                }
            }
        }
        return t;
    }

    void moment(double t) {
        moment = t;
    }

    /** For pictures: the preview performs this part of an emote, beginning at the {@link #moment}. */
    void previewPart(EmoteDefinition e, dev.lumora.core.cosmetics.anim.Animation part) {
        preview.playEmote(e, new EmoteGroups.Part(part, moment, false));
    }

    /** The textures of a picked colour are still being made. */
    boolean preparing() {
        return tinted.values().stream().anyMatch(t -> t.loading != null);
    }

    private void cleanup(long ms) {
        if (ms - lastCleanup < 2000) {
            return;
        }
        lastCleanup = ms;
        Iterator<PlayerAnimState> it = others.values().iterator();
        while (it.hasNext()) {
            if (ms - it.next().lastSeen > FORGET_MS) {
                it.remove();
            }
        }
    }

    /** Number of other players with state (diagnostics; 0 in the local-only version). */
    public int trackedPlayers() {
        return others.size();
    }

    // --- per player

    static final class PlayerAnimState {
        final Molang.Scope scope = new Molang.Scope();
        final AnimationController emote = new AnimationController(scope);
        final PoseBuffer emoteBuffer = new PoseBuffer(EMOTE_BONES);
        final Map<String, CosmeticInstance> cosmetics = new HashMap<>();
        final PlayerFrame frame = new PlayerFrame();
        /** The figure in the inventory: its own frame and pets, those in the world go on at the same time. */
        final PlayerFrame menuFrame = new PlayerFrame();
        final Map<String, CosmeticInstance> menuPets = new HashMap<>();
        EmoteDefinition emoteDef;
        /** What of {@code emoteDef} is shown, and when the player started it. */
        EmoteGroups.Part part;
        double started;
        long lastSeen;
        /** Start of the remote emote being shown (to notice a replay of the same emote). */
        double remoteStart;
        private double lastAge = Double.NaN;
        /** How far the player has come towards the partner of a synced emote (0 to 1), and where to (blocks, radians). */
        double near;
        double approachTime;
        double toX;
        double toZ;
        double toTurn;
        private MeshBuilder choice;
        /** What is written into the air, and for whom: 1 for those in front, -1 for those behind, 0 while nothing is. */
        dev.lumora.core.cosmetics.model.SparkMesh painting;
        int paintSide;

        /** What the hand holds up in a game. */
        void showChoice(PlayerFrame frame) {
            EmoteChoice c = emoteDef == null ? null : emoteDef.choice();
            float size = frame.pose.choice();
            if (c == null || size <= 0.01f) {
                return;
            }
            if (choice == null || choice.model() != c.model()) {
                choice = new MeshBuilder(c.model());
            }
            CosmeticMesh mesh = choice.build(null);
            mesh.shape(AttachPoint.RIGHT_ARM, -1 / 16f, 10 / 16f, 0, size, 0, 0, 0); // grows out of the hand
            frame.add(emoteDef.id(), mesh, c.texture(), RenderMode.CUTOUT, -1, false);
        }

        void playEmote(EmoteDefinition e, EmoteGroups.Part p) {
            emoteDef = e;
            part = p;
            started = p.start();
            emote.play(p.keyframes(), p.start(), EMOTE_FADE_IN, true);
        }

        /** Others came to perform the emote together or left; {@code null}: nothing known. */
        void take(EmoteGroups.Part p, double now) {
            if (p == null || p.equals(part)) {
                return;
            }
            if (p.keyframes() == part.keyframes()) {
                emote.seek(p.start(), now);
            } else {
                emote.play(p.keyframes(), p.start(), EMOTE_FADE_IN, true);
            }
            part = p;
        }

        void stopEmote(double now) {
            emote.stop(now, EMOTE_FADE_OUT);
        }

        void fillScope(PlayerInput in) {
            scope.set(Molang.Query.LIFE_TIME, in.age / 20.0);
            scope.set(Molang.Query.DELTA_TIME, Double.isNaN(lastAge) ? 0 : Math.max(0, (in.age - lastAge) / 20.0));
            lastAge = in.age;
            scope.set(Molang.Query.GROUND_SPEED, in.groundSpeed * 20); // blocks per second, as Bedrock
            scope.set(Molang.Query.VERTICAL_SPEED, in.verticalSpeed * 20);
            scope.set(Molang.Query.IS_ON_GROUND, in.onGround ? 1 : 0);
            scope.set(Molang.Query.IS_SNEAKING, in.sneaking ? 1 : 0);
            scope.set(Molang.Query.IS_SPRINTING, in.sprinting ? 1 : 0);
            scope.set(Molang.Query.IS_SWIMMING, in.swimming ? 1 : 0);
            scope.set(Molang.Query.IS_GLIDING, in.gliding ? 1 : 0);
            scope.set(Molang.Query.IS_MOVING, in.groundSpeed > 0.02f || !in.onGround ? 1 : 0);
            scope.set(Molang.Query.HEAD_X_ROTATION, in.headPitch);
            scope.set(Molang.Query.HEAD_Y_ROTATION, in.headYaw);
            scope.set(Molang.Query.BODY_Y_ROTATION, in.bodyYaw);
            scope.set(Molang.Query.LIMB_SWING, in.limbSwing);
            scope.set(Molang.Query.LIMB_SWING_AMOUNT, in.limbAmount);
            scope.set(Molang.Query.IS_FIRST_PERSON, in.firstPerson ? 1 : 0);
            scope.set(Molang.Query.IS_IN_WATER, in.underwater ? 1 : 0);
        }
    }

    /** One worn cosmetic of one player: mesh builder and its animation controllers. */
    static final class CosmeticInstance {
        final CosmeticDefinition def;
        final MeshBuilder builder;
        /** What it wears with a texture of its own, {@code null} if there is nothing. */
        private final MeshBuilder parts;
        private boolean posed;
        final PoseBuffer pose;
        final AnimationController state;
        final AnimationController overlay;
        /** Its own movement, {@code null} if it hangs on the player. */
        final Follower follower;
        /** The fireworks it is made of or has, {@code null} for none. */
        final Fireworks sparks;
        private final Fireworks.Moment moment = new Fireworks.Moment();
        private final Molang.Scope scope;
        long used;
        /** How far its own clock is ahead of the real one, because its animation runs at another speed (seconds). */
        double ahead;
        private double lastBuild = Double.POSITIVE_INFINITY;
        /** Around which point each part is made larger or turned (x, y, z), worked out when first needed. */
        private float[][] pivots;

        CosmeticInstance(CosmeticDefinition def, Molang.Scope playerScope) {
            this.def = def;
            // a pet's animations read its own speed, not the player's
            this.scope = def.follow() == null ? playerScope : new Molang.Scope();
            this.follower = def.follow() == null ? null : new Follower(def.follow(), def.swims(), System.nanoTime());
            this.sparks = def.sparks() == null ? null : new Fireworks(def.sparks());
            this.builder = new MeshBuilder(def.model());
            this.parts = def.parts() == null ? null : new MeshBuilder(def.model());
            if (parts != null) {
                builder.part(CosmeticDefinition.PART, false);
                parts.part(CosmeticDefinition.PART, true);
            }
            this.pose = new PoseBuffer(def.model().boneNames());
            this.state = new AnimationController(scope);
            this.overlay = new AnimationController(scope);
        }

        void follow(PlayerInput in, double now, boolean calm) {
            follower.update(in, now, calm);
            scope.set(Molang.Query.LIFE_TIME, in.age / 20.0);
            scope.set(Molang.Query.GROUND_SPEED, follower.groundSpeed());
            scope.set(Molang.Query.LIMB_SWING, follower.steps());
            scope.set(Molang.Query.VERTICAL_SPEED, follower.verticalSpeed());
            scope.set(Molang.Query.IS_ON_GROUND, follower.onGround() ? 1 : 0);
            scope.set(Molang.Query.IS_MOVING, follower.groundSpeed() > 0.25 ? 1 : 0);
            scope.set(Molang.Query.HEAD_Y_ROTATION, follower.look());
            scope.set(Molang.Query.IS_IN_WATER, in.underwater ? 1 : 0);
        }

        /** Its fireworks, after {@link #build} because they can come from its bones. */
        CosmeticMesh sparks(CosmeticsState.Options o, PlayerInput in, EmotePose pose, boolean still, double viewer, boolean animate) {
            moment.time = animate ? lastBuild + ahead : 1.7;
            moment.in = in;
            moment.pose = in.petsOnly ? null : pose;
            moment.still = still;
            moment.viewer = viewer;
            moment.model = builder;
            moment.wet = !still && in.underwater;
            CosmeticDefinition.Variant v = def.variant(o.variant());
            moment.variant = v == null ? null : v.id();
            return sparks.build(moment);
        }

        /** Size and direction chosen by the player. */
        void shape(CosmeticMesh mesh, CosmeticsState.Options o) {
            if (pivots == null) {
                pivots = CosmeticPivot.of(def);
            }
            float scale = o.scale() / 100f;
            float lean = (float) Math.toRadians(o.lean());
            float turn = (float) Math.toRadians(o.turn());
            float tilt = (float) Math.toRadians(o.tilt());
            for (AttachPoint p : POINTS) {
                float[] at = pivots[p.ordinal()];
                if (at != null) {
                    mesh.shape(p, at[0], at[1], at[2], scale, lean, turn, tilt);
                }
            }
        }

        /** @param age the player's age in seconds, which animations may read */
        CosmeticMesh build(double real, String playerState, boolean emoting, boolean animate, int speed, double age) {
            posed = animate && def.animated();
            if (!posed) {
                return builder.build(null);
            }
            if (speed != 100) {
                ahead += Math.max(0, Math.min(1, real - lastBuild)) * (speed / 100.0 - 1);
            }
            lastBuild = real;
            scope.set(Molang.Query.LIFE_TIME, age + ahead);
            CosmeticMesh mesh = build(real + ahead, playerState, emoting);
            scope.set(Molang.Query.LIFE_TIME, age); // shared with the player's other cosmetics
            return mesh;
        }

        /** What it wears itself, in the pose of the last {@link #build}; {@code null} if there is nothing. */
        CosmeticMesh parts() {
            return parts == null ? null : parts.build(posed ? pose : null);
        }

        private CosmeticMesh build(double now, String playerState, boolean emoting) {
            Animation a = emoting ? def.animations().get("emote") : null;
            String s = playerState;
            while (a == null) {
                a = def.animations().get(s);
                if (a != null || s.equals("idle")) {
                    break;
                }
                s = PlayerInput.fallback(s);
            }
            if (a != null) {
                state.play(a, now, STATE_FADE, false);
            } else {
                state.stop(now, STATE_FADE);
            }
            state.update(now, STATE_FADE, null);
            if (def.overlay() != null) {
                overlay.play(def.overlay(), now, 0, false);
                overlay.update(now, 0, null);
            }
            pose.clear();
            state.sample(now, pose, 1);
            overlay.sampleAdditive(now, pose, 1);
            return builder.build(pose);
        }
    }
}
