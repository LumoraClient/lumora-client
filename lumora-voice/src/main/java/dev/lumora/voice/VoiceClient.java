package dev.lumora.voice;

import dev.lumora.voice.audio.VoiceAudio;
import dev.lumora.voice.platform.VoicePlatform;
import dev.lumora.voice.platform.VoiceText;
import dev.lumora.voice.protocol.*;
import dev.lumora.voice.render.NameTagState;
import dev.lumora.voice.render.ServiceBadge;
import dev.lumora.voice.plasmo.*;
import dev.lumora.voice.svc.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * The voice chat client: connects to the voice services (all that work on this server, or only the chosen one), opens
 * and closes the microphone, mixes speakers by position and keeps the state the UI shows. Your voice goes to every
 * connected service, except while you are in a private group or channel. Version independent; everything from the game
 * comes through {@link VoicePlatform}. {@link #tick()} runs once per client tick on the client thread.
 */
public final class VoiceClient implements AutoCloseable {
    /**
     * A speaker for HUD and settings; {@code distance} is -1 for speakers without position (channels, groups).
     *
     * @param services voice services the player is connected to, best first (empty: none known)
     * @param channel  heard through the Laby channel you are in, whatever the distance
     */
    public record Nearby(UUID id, String name, float distance, boolean talking, OptionalInt teamColor, List<VoiceConfig.Service> services, boolean channel) {
        public Nearby(UUID id, String name, float distance, boolean talking, OptionalInt teamColor) { this(id, name, distance, talking, teamColor, List.of(), false); }
    }

    static final VoiceText STATUS_OFF = new VoiceText("lumoravoice.status.off");
    /** A device that fails, works for a moment and fails again is not reported again within this time. */
    static final long PROBLEM_REPEAT_NANOS = 60_000_000_000L;
    static final int CONNECT_DELAY_TICKS = 30, ANSWER_TICKS = 200, JOIN_TICKS = 60, MAX_REQUESTS = 2, MAX_PLAYERS = 128;

    private final VoicePlatform platform;
    private final VoiceConfig config;
    private final VoiceAudio audio;
    private final String version;
    private final SimpleVoiceChannel svcChannel;
    /** Player states from the Simple Voice Chat server; may arrive before the secret. */
    private final Map<UUID, SimpleVoiceConnection.State> svcStates = new ConcurrentHashMap<>();
    /** Groups the Simple Voice Chat server announced. */
    private final SvcGroups svcGroups = new SvcGroups();
    private final PlasmoVoiceChannel plasmoChannel;
    /** The Plasmo Voice server asked for our player info on this server (it does that once, right after joining). */
    private boolean plasmoRequested;
    private java.security.KeyPair plasmoKeys;
    /** What the server sent for the connection with {@link #plasmoSecret}, for a new connection with the same secret. */
    private UUID plasmoSecret;
    private PlasmoVoiceProtocol.Config plasmoConfig;
    private final Map<UUID, PlasmoVoiceProtocol.PlayerInfo> plasmoPlayers = new HashMap<>();
    private final VoicePlatform.Channel plasmoGroupsChannel;
    private final PlasmoGroups plasmoGroups;
    /** One link per service, best service for everybody first (server voice chats know groups and the server's range). */
    private final VoiceLink svc = new VoiceLink(VoiceConfig.Service.SIMPLE_VOICE_CHAT), plasmo = new VoiceLink(VoiceConfig.Service.PLASMO_VOICE), laby = new VoiceLink(VoiceConfig.Service.LABY);
    private final List<VoiceLink> links = List.of(svc, plasmo, laby);
    /** The same links with the chosen service first. */
    private volatile List<VoiceLink> ranked = links;
    /** Plays only one copy of somebody who talks in several services. */
    private final SpeakerStreams streams;
    /** Where the microphone goes right now (audio thread). */
    private volatile List<VoiceService> targets = List.of();
    /** Why there is no connection at all (switched off, no server), or {@link VoiceText#NONE}. */
    private volatile VoiceText status = STATUS_OFF;
    /**
     * Newest key and address of the Simple Voice Chat server. It sends a key once on request, and a new one by itself after
     * a lost connection, also while this service is switched off here.
     */
    private SimpleVoiceConnection.Init svcInit;
    /** Requests without an answer: servers with another version answer each one with a chat message, so not endlessly. */
    private int svcUnanswered;
    /**
     * You were in a private Laby channel, with this connection. Stays after the connection is lost, so that what is meant
     * for the channel does not go to everybody nearby.
     */
    private boolean labyPrivate;
    private VoiceService labyPrivateNet;
    /** Simple Voice Chat group whose loss you confirmed by muting yourself: you talk to the others again until it is back. */
    private UUID givenUpGroup;
    private boolean lastLost;
    /** Joining a private group: until the service confirms it ({@link #joinTicks} at most), only that service gets your voice. */
    private VoiceLink joining;
    private UUID joinedFrom;
    private int joinTicks;
    /** Names of the tab list for the block check, read once per tick. */
    private volatile Map<UUID, String> tabNames;
    /** Reports of the audio threads, handled by the next tick. */
    private final Queue<VoiceAudio.Problem> reports = new java.util.concurrent.ConcurrentLinkedQueue<>();
    /** Problems that last (no notices) by key, and when each key was reported last ({@link System#nanoTime}); client thread. */
    private final Map<String, VoiceAudio.Problem> problems = new LinkedHashMap<>();
    private final Map<String, Long> lastReports = new HashMap<>();
    private String server = "";
    private int connectTicks;
    /** Ticks until another world of the same address is looked at ({@link #worldChanged}); 0 = nothing to do. */
    private int switchTicks;
    private boolean latched, lastEnabled, lastConnected;
    private volatile List<Nearby> nearby = List.of();
    private volatile String pausedFor;
    private BooleanSupplier pushToTalk = () -> false, whisper = () -> false;
    private final List<Runnable> listeners = new java.util.concurrent.CopyOnWriteArrayList<>();

    public VoiceClient(VoicePlatform platform, VoiceConfig config, String version) {
        this(platform, config, version, null);
    }

    /** {@code audio} for tests; {@code null} opens the real audio engine. */
    VoiceClient(VoicePlatform platform, VoiceConfig config, String version, VoiceAudio audio) {
        this.platform = platform;
        this.config = config;
        this.version = version;
        this.audio = audio != null ? audio : new VoiceAudio(config.audioSettings(), this::microphone, this::audioProblem);
        streams = new SpeakerStreams(this.audio::receive);
        svcChannel = SimpleVoiceChannel.register(platform, new SimpleVoiceChannel.Handler() {
            @Override public void secret(SimpleVoiceChannel.Secret packet) { simpleVoiceSecret(packet); }
            @Override public void states(List<SimpleVoiceConnection.State> states) { svcUnanswered = 0; svcStates.clear(); states.forEach(s -> svcStates.put(s.id(), s)); }
            @Override public void state(SimpleVoiceConnection.State state) { svcStates.put(state.id(), state); }
            @Override public void removeState(UUID id) { svcStates.remove(id); }
            @Override public void group(SvcGroups.Group group) { svcGroups.add(group); }
            @Override public void removeGroup(UUID id) { svcGroups.remove(id); }
            @Override public void joinedGroup(UUID group, boolean wrongPassword) { svcGroups.joined(group, wrongPassword); if (group == null && joining == svc) joining = null; }
        });
        if (svcChannel == null) VoiceLog.info("Simple Voice Chat mod is installed; LumoraVoice leaves its channels to it.");
        plasmoChannel = PlasmoVoiceChannel.register(platform, new PlasmoVoiceChannel.Handler() {
            // arrives right when joining (before the server shows up in tick) or again when the server restarts the handshake
            @Override public void playerInfoRequest() { plasmoRequested = true; if (connectTicks >= CONNECT_DELAY_TICKS && wanted(plasmo)) plasmoHello(); }
            @Override public void connection(PlasmoVoiceProtocol.Connection packet) { plasmoConnection(packet); }
            @Override public void config(PlasmoVoiceProtocol.Config packet) { plasmoConfig = packet; if (plasmo.net() instanceof PlasmoVoiceConnection p) p.config(packet); }
            @Override public void players(List<PlasmoVoiceProtocol.PlayerInfo> players) { plasmoPlayers.clear(); players.forEach(p -> plasmoPlayers.put(p.id(), p)); if (plasmo.net() instanceof PlasmoVoiceConnection p) p.players(players); }
            @Override public void player(PlasmoVoiceProtocol.PlayerInfo player) { plasmoPlayers.put(player.id(), player); if (plasmo.net() instanceof PlasmoVoiceConnection p) p.player(player); }
            @Override public void playerDisconnect(UUID id) { plasmoPlayers.remove(id); if (plasmo.net() instanceof PlasmoVoiceConnection p) p.playerDisconnect(id); }
            @Override public void source(PlasmoVoiceProtocol.Source source) { if (plasmo.net() instanceof PlasmoVoiceConnection p) p.source(source); }
        });
        if (plasmoChannel == null) VoiceLog.info("Plasmo Voice mod is installed; LumoraVoice leaves its channels to it.");
        // groups of the Plasmo Voice server addon pv-addon-groups; its own client mod keeps the channel if installed
        if (plasmoChannel != null && !platform.modLoaded("pv-addon-groups")) {
            PlasmoGroups[] holder = new PlasmoGroups[1];
            var channel = platform.channel(PlasmoGroups.CHANNEL, bytes -> { if (holder[0] != null) holder[0].receive(bytes); });
            plasmoGroupsChannel = channel;
            plasmoGroups = holder[0] = new PlasmoGroups(bytes -> { if (channel.serverSupports()) channel.send(bytes); });
        } else { plasmoGroupsChannel = null; plasmoGroups = null; }
    }

    /** Push-to-talk and whisper key state (held down). */
    public void keys(BooleanSupplier pushToTalk, BooleanSupplier whisper) {
        this.pushToTalk = pushToTalk;
        this.whisper = whisper;
    }

    /** Called after settings changed through a key or the menu (for screens that show the values). */
    public void onChange(Runnable listener) { listeners.add(listener); }

    public VoiceConfig config() { return config; }
    public VoiceAudio audio() { return audio; }
    public VoicePlatform platform() { return platform; }
    public String version() { return version; }

    // --- key actions (only while no screen is open, like the vanilla keys) ---

    public void toggleMute() { config.muted = !config.muted; saveAndApply(); }
    public void toggleOutputMute() { config.outputMuted = !config.outputMuted; saveAndApply(); }
    public void toggleHud() { config.showHud = !config.showHud; save(); }

    /** Push-to-talk pressed: switches the latch when "Push-to-talk umschalten" is on. */
    public void pushToTalkPressed() { if (config.togglePtt) latched = !latched; }

    /** Key "block the player you look at": blocks or unblocks the player under the crosshair. */
    public void toggleBlockTarget() {
        var target = platform.targetPlayer();
        if (target.isEmpty()) { platform.actionBar(platform.text("lumoravoice.block.no_target")); return; }
        toggleBlock(target.get().id(), target.get().name());
    }

    /** Blocks or unblocks a player (key or player menu); returns whether the player is blocked now. */
    public boolean toggleBlock(UUID id, String name) {
        boolean nowBlocked = !config.isBlocked(id, name);
        if (nowBlocked) config.block(id, name);
        else { config.unblock(id); config.blocked.entrySet().removeIf(e -> e.getValue().name.equalsIgnoreCase(name)); }
        save(); notifySound();
        platform.actionBar(platform.text(nowBlocked ? "lumoravoice.block.blocked_both" : "lumoravoice.block.unblocked", name));
        return nowBlocked;
    }

    /** A frame of your microphone (audio thread): the same one for every service you talk to. */
    void microphone(byte[] opus) { for (var net : targets) if (targets.contains(net)) net.audio(opus); }

    /** From the audio threads; the next tick shows it. */
    void audioProblem(VoiceAudio.Problem problem) { reports.add(problem); }

    /**
     * Shows reports of the audio threads as notifications. A problem that lasts is shown once, however often the audio
     * threads report it, and stays in {@link #audioStatus()} until the device works again or is opened again by hand.
     */
    private void showAudioProblems() {
        for (VoiceAudio.Problem problem; (problem = reports.poll()) != null; ) {
            if (!problem.notice()) {
                long now = System.nanoTime();
                Long last = lastReports.put(problem.key(), now);
                boolean known = problems.put(problem.key(), problem) != null;
                if (known || last != null && now - last < PROBLEM_REPEAT_NANOS) continue;
            }
            platform.notice(platform.text(problem.key() + ".title"), platform.text(problem.key(), problem.args()));
        }
        if (audio.microphoneOpen()) problems.remove(VoiceAudio.NO_MICROPHONE);
        if (audio.outputOpen()) problems.remove(VoiceAudio.NO_OUTPUT);
    }

    /** The devices are opened again on request: if one still fails, the player is told again. */
    private void forgetDeviceProblems() {
        reports.removeIf(problem -> !problem.notice());
        for (String key : List.of(VoiceAudio.NO_MICROPHONE, VoiceAudio.NO_OUTPUT)) { problems.remove(key); lastReports.remove(key); }
    }

    /** Starts or stops the local microphone test. */
    public void testMicrophone(boolean on) {
        if (on) forgetDeviceProblems();
        audio.testing(on);
    }

    // --- tick ---

    public void tick() {
        showAudioProblems();
        tabNames = null;
        var current = platform.server();
        String address = current.map(VoicePlatform.Server::address).orElse("");
        if (!address.equals(server)) { disconnect(); server = address; connectTicks = switchTicks = 0; forgetSimple(); if (address.isEmpty()) plasmoRequested = false; audio.testing(false); }
        var activation = activation();
        audio.configure(config.audioSettings(activation));
        if (config.enabled != lastEnabled) { lastEnabled = config.enabled; disconnect(); connectTicks = 0; }
        boolean multiplayer = current.isPresent();
        if (!config.enabled) { status = STATUS_OFF; disconnect(); }
        else if (!multiplayer) { status = new VoiceText("lumoravoice.status.no_server"); disconnect(); }
        // wait 1.5 s: by then the server has announced its plugin channels
        else if (connectTicks < CONNECT_DELAY_TICKS && ++connectTicks < CONNECT_DELAY_TICKS) { if (status == STATUS_OFF || connectTicks == 1) status = new VoiceText("lumoravoice.status.connecting", chosenService().label()); }
        else { status = VoiceText.NONE; connect(current.get()); }
        if (switchTicks > 0 && --switchTicks == 0 && config.enabled && multiplayer) serverSwitched();
        watchPrivacy();
        if (plasmo.net() instanceof PlasmoVoiceConnection p && plasmoChannel != null) {
            p.flush(plasmoChannel::send);
            // pv-addon-groups 2.x: start its channel once voice works; without the channel (1.x) the microphone always goes to
            // the group activation too (the server ignores it outside a group)
            boolean groupsChannel = plasmoGroups != null && plasmoGroupsChannel.serverSupports();
            if (groupsChannel && p.connected() && p.hasGroups()) plasmoGroups.start();
            p.groupVoice(!groupsChannel || !plasmoGroups.ready() || plasmoGroups.current() != null);
        }
        boolean screen = platform.screenOpen(), focused = platform.windowFocused();
        boolean whispering = wanted(svc) && offered(svc) && whisper.getAsBoolean() && (config.speakInMenus || !screen);
        if (svc.net() instanceof SimpleVoiceConnection s) s.whispering(whispering);
        var listener = multiplayer ? platform.listener() : Optional.<VoicePlatform.Listener>empty();
        var peers = listener.isPresent() ? platform.players(MAX_PLAYERS) : List.<VoicePlatform.Peer>of();
        pausedFor = blockedListener(listener.orElse(null), peers);
        // only Simple Voice Chat knows whispering: elsewhere everybody nearby would hear it at normal volume
        var reach = whispering ? reach().stream().filter(link -> link == svc).toList() : reach();
        boolean openMic = config.enabled && !reach.isEmpty() && !config.muted && !config.deafened
                && (!config.pauseUnfocused || focused) && (config.speakInMenus || !screen)
                && (activation != VoiceConfig.Activation.PUSH_TO_TALK || (config.togglePtt ? latched : pushToTalk.getAsBoolean()) || whispering)
                && pausedFor == null;
        targets = openMic ? reach.stream().map(VoiceLink::live).filter(Objects::nonNull).toList() : List.of();
        audio.gate(openMic, config.deafened || config.outputMuted);
        for (var link : links) { var net = link.net(); if (net != null && !targets.contains(net)) net.silenceAudio(); }
        if (config.pauseUnfocused && !focused && audio.testing()) audio.testing(false);
        updatePositions(listener.orElse(null), peers);
        boolean connected = connected();
        for (var link : links) if (link.justConnected()) sendState(link);
        if (connected != lastConnected) { if (connected) notifySound(); lastConnected = connected; }
    }

    /**
     * You entered a world or another dimension without leaving the address: behind a proxy this can be another server with
     * its own voice chat. Its plugin channels are known a moment later, so {@link #serverSwitched} follows then.
     */
    public void worldChanged() { if (!server.isEmpty() && connectTicks >= CONNECT_DELAY_TICKS) switchTicks = CONNECT_DELAY_TICKS; }

    /**
     * Asks for the key of the server you are on now. The one that already knows you ignores it, a new one answers with its
     * key, and the connection to the old voice server is replaced at once instead of after its timeout. What failed on the
     * old server is tried again without the rest of its pause.
     */
    private void serverSwitched() {
        svcUnanswered = 0;
        for (var link : links) link.retryNow();
        if (svcInit != null && wanted(svc) && offered(svc)) svcChannel.requestSecret();
    }

    /** The services your voice goes to: all connected ones, or only those in which you are in a private group or channel. */
    private List<VoiceLink> reach() {
        var open = ranked.stream().filter(link -> { var net = link.live(); return net != null && !net.serverMuted(); }).toList();
        // what is said in a private group must not be heard by people who stand next to you in another voice chat
        if (links.stream().noneMatch(this::inPrivateGroup)) return open;
        return open.stream().filter(link -> inPrivateGroup(link) && !groupLost(link)).toList();
    }

    /**
     * You are in a group or channel of this service that people nearby cannot hear, or about to join one. Also true while
     * the connection to it is lost.
     */
    private boolean inPrivateGroup(VoiceLink link) {
        if (!wanted(link) && !link.connected()) return false;
        if (joining == link) return true;
        if (link == laby) return labyPrivate || inSecretChannel();
        UUID own = link == svc ? ownGroup() : null;
        if (own == null || own.equals(givenUpGroup)) return false;
        var group = svcGroups.get(own);
        return group == null || group.type() != SvcGroups.Type.OPEN;
    }

    /** The private group of this service is out of reach: no connection, or a new one that put you out of the channel. */
    private boolean groupLost(VoiceLink link) {
        return inPrivateGroup(link) && (!link.connected() || link == laby && joining != laby && !inSecretChannel() && link.net() != labyPrivateNet);
    }

    private boolean inSecretChannel() { var net = laby.live(); return net != null && net.channels() != null && net.channels().secret(); }

    /**
     * The service of your private group while it is out of reach, else {@code null}. Nothing is sent then: it would reach
     * everybody nearby. Ends when the group is back, when you mute yourself once, or by reconnecting.
     */
    public VoiceConfig.Service lostGroup() {
        for (var link : links) if (groupLost(link)) return link.service;
        return null;
    }

    /** Keeps track of the private Laby channel and of a group being joined (once per tick). */
    private void watchPrivacy() {
        if (joining != null && (--joinTicks <= 0 || !Objects.equals(joinedFrom, currentGroup(joining)))) joining = null;
        if (svc.connected()) givenUpGroup = null;
        else if (config.muted) givenUpGroup = ownGroup();
        var net = laby.live();
        if (inSecretChannel()) { labyPrivate = true; labyPrivateNet = net; }
        // left the channel yourself or were moved out of it; or you confirmed the loss by muting yourself
        else if (labyPrivate && (net != null && net == labyPrivateNet || config.muted)) { labyPrivate = false; labyPrivateNet = null; }
        var lost = lostGroup();
        if (lost != null && !lastLost) platform.notice(platform.text("lumoravoice.status.group_lost.title"), platform.text("lumoravoice.status.group_lost", lost.label()));
        lastLost = lost != null;
    }

    private UUID currentGroup(VoiceLink link) {
        if (link == svc) return ownGroup();
        var channels = channels();
        return channels == null ? null : channels.currentId();
    }

    /** From now on only {@code link} gets your voice: its server moves you into the group before it tells us. */
    private void joining(VoiceLink link) { joinedFrom = currentGroup(link); joinTicks = JOIN_TICKS; joining = link; }

    /** How one service hears a player: its range, and whether distance and direction count. */
    private record Hearing(VoiceLink link, float range, boolean flat) {}

    private void updatePositions(VoicePlatform.Listener self, List<VoicePlatform.Peer> peers) {
        if (self == null) { nearby = List.of(); audio.positions(Map.of()); streams.routes(Map.of()); return; }
        var positions = new LinkedHashMap<UUID, VoiceAudio.Spatial>(); var entries = new ArrayList<Nearby>(); var visibleIds = new LinkedHashSet<UUID>();
        var routes = new HashMap<UUID, SpeakerStreams.Route>();
        var live = ranked.stream().filter(VoiceLink::connected).toList();
        var unpositioned = new HashMap<VoiceLink, Map<UUID, String>>();
        for (var link : live) { var net = link.live(); if (net != null) unpositioned.put(link, net.unpositioned()); }
        var channelState = channels();
        boolean channelMode = channelState != null && channelState.secret();
        boolean focusActive = config.players.values().stream().anyMatch(p -> p.focused);
        // right-hand vector: look × up
        double rx = -self.lookZ(), rz = self.lookX(), rl = Math.sqrt(rx * rx + rz * rz);
        if (rl > 1e-6) { rx /= rl; rz /= rl; }
        int seaLevel = -1;
        for (var other : peers) {
            // blocked players: never played, never reported to Laby as visible, never shown
            if (blocked(other.id(), other.name())) { if (config.rename(other.id(), other.name())) save(); continue; }
            visibleIds.add(other.id());
            double dx = other.x() - self.x(), dy = other.y() - self.y(), dz = other.z() - self.z();
            double distance = Math.sqrt(dx * dx + dy * dy + dz * dz);
            UUID id = other.id();
            var hearings = new ArrayList<Hearing>();
            for (var link : live) {
                var hearing = hearing(link, id, distance, unpositioned.getOrDefault(link, Map.of()).containsKey(id));
                if (hearing != null) hearings.add(hearing);
            }
            if (live.isEmpty() && distance <= config.surroundRange) hearings.add(new Hearing(null, config.surroundRange, false));
            if (hearings.isEmpty()) continue;
            // somebody in your own group or channel talks there and maybe nowhere else
            hearings.sort(Comparator.comparing(hearing -> !sameGroup(hearing.link(), id)));
            var present = servicesOf(id);
            var heard = heard(id, hearings, present);
            if (heard.link() != null) routes.put(id, route(hearings, present));
            VoiceConfig.Player preference = config.existing(id);
            boolean muted = preference != null && preference.muted;
            float gain = (heard.flat() ? 1 : (float) Math.pow(Math.max(0, 1 - distance / heard.range()), 1.3)) * volume(preference, focusActive);
            // 3D audio: side share -> stereo position; forward = (rz, -rx), behind is quieter on "Stark"
            var spatial = config.spatial();
            boolean positioned = !heard.flat() && distance > .01;
            float pan = positioned ? spatial.pan((float) ((dx * rx + dz * rz) / distance)) : 0;
            if (positioned) gain *= spatial.rearGain((float) ((dx * rz - dz * rx) / distance));
            boolean muffle = false, echo = false;
            if (config.ambientSound && !heard.flat()) {
                muffle = config.ambientMuffle && (other.inWater() || self.inWater() || platform.occluded(other));
                if (config.ambientEcho && !other.inWater() && !other.skyVisible()) {
                    if (seaLevel == -1) seaLevel = platform.seaLevel();
                    echo = other.y() < seaLevel - 6;
                }
            }
            if (!muted) positions.put(id, new VoiceAudio.Spatial(gain, pan, muffle, echo));
            entries.add(new Nearby(id, other.name(), (float) distance, !muted && audio.speaking(id), other.teamColor(), present, channelMode && channelState.remoteAllowed(id)));
        }
        // speakers without position who are not nearby: members of your Laby channel, groups of the server voice chats
        var far = new LinkedHashMap<UUID, String>(); var farHearings = new HashMap<UUID, List<Hearing>>();
        for (var link : live) {
            unpositioned.getOrDefault(link, Map.of()).forEach((id, name) -> {
                far.merge(id, name, (known, more) -> known.isEmpty() ? more : known);
                farHearings.computeIfAbsent(id, none -> new ArrayList<>()).add(new Hearing(link, -1, true));
            });
            if (link.net() == null || link.net().channels() != channelState || !channelMode) continue;
            for (var user : channelState.users()) if (channelState.remoteAllowed(user.id())) {
                far.putIfAbsent(user.id(), user.name());
                farHearings.computeIfAbsent(user.id(), none -> new ArrayList<>()).add(new Hearing(link, -1, true));
            }
        }
        far.forEach((id, name) -> {
            if (id.equals(self.id()) || contains(entries, id) || blocked(id, name)) return;
            var present = servicesOf(id);
            routes.put(id, route(farHearings.get(id), present));
            var preference = config.existing(id); boolean muted = preference != null && preference.muted;
            if (!muted) positions.put(id, new VoiceAudio.Spatial(volume(preference, focusActive), 0));
            entries.add(new Nearby(id, name, -1, !muted && audio.speaking(id), OptionalInt.empty(), present, channelMode && channelState.remoteAllowed(id)));
        });
        nearby = List.copyOf(entries); audio.positions(positions); streams.routes(routes);
        for (var link : live) { var net = link.live(); if (net != null) net.visible(visibleIds); }
    }

    /** {@code id} is in the group or private channel of this service that you are in. */
    private boolean sameGroup(VoiceLink link, UUID id) {
        if (link == laby) { var channels = channels(); return channels != null && channels.remoteAllowed(id); }
        if (link != svc) return false;
        UUID own = ownGroup(); var state = svcStates.get(id);
        return own != null && state != null && own.equals(state.group());
    }

    /** Whether and how {@code link} hears a player at this distance; {@code null}: not at all. */
    private Hearing hearing(VoiceLink link, UUID id, double distance, boolean group) {
        var net = link.live();
        if (net == null) return null;
        // in a Laby channel you hear its members only, wherever they are
        if (net.channels() != null && net.channels().secret()) return net.channels().remoteAllowed(id) ? new Hearing(link, -1, true) : null;
        // Simple Voice Chat sets the range per speaker (normal, whisper); Laby uses the own setting
        float range = net.range(id) <= 0 ? config.surroundRange : net.range(id);
        if (distance <= range) return new Hearing(link, range, false);
        return group ? new Hearing(link, -1, true) : null;
    }

    /** The hearing that counts now: of the service being played, else the best one the player is connected to. */
    private Hearing heard(UUID id, List<Hearing> hearings, List<VoiceConfig.Service> present) {
        if (hearings.size() == 1) return hearings.getFirst();
        var playing = streams.current(id);
        for (var hearing : hearings) if (hearing.link().service == playing) return hearing;
        for (var hearing : hearings) if (present.contains(hearing.link().service)) return hearing;
        return hearings.getFirst();
    }

    private static SpeakerStreams.Route route(List<Hearing> hearings, List<VoiceConfig.Service> present) {
        return new SpeakerStreams.Route(hearings.stream().map(h -> h.link().service).toList(), Set.copyOf(present));
    }

    /** Your volume for this player, including the focus. */
    private float volume(VoiceConfig.Player preference, boolean focusActive) {
        float volume = preference == null ? 1 : preference.volume;
        return focusActive ? volume * (preference != null && preference.focused ? config.focusedVolume : config.unfocusedVolume) : volume;
    }

    private static boolean contains(List<Nearby> entries, UUID id) {
        for (var entry : entries) if (entry.id().equals(id)) return true;
        return false;
    }

    // --- blocking ---

    public boolean blocked(UUID id, String name) { return config.isBlocked(id, name); }

    /** Block check with the tab-list name (for name tags and tab icons). */
    public boolean blocked(UUID id) {
        if (config.blocked.isEmpty() || id == null) return false;
        if (config.isBlocked(id)) return true;
        var names = tabNames;
        if (names == null) { names = new HashMap<>(); for (var entry : platform.tabList()) names.put(entry.id(), entry.name()); tabNames = names; }
        return names.containsKey(id) && config.isBlocked(id, names.get(id));
    }

    /** Microphone is paused because this blocked player could listen; otherwise {@code null}. */
    public String pausedFor() { return pausedFor; }

    /**
     * Servers send your voice to everyone in range or in the same channel/group; single listeners cannot be left out.
     * So nothing is sent while a blocked player could listen.
     */
    private String blockedListener(VoicePlatform.Listener self, List<VoicePlatform.Peer> peers) {
        if (!config.blockPauseMic || config.blocked.isEmpty() || self == null || !connected()) return null;
        double range = config.blockPauseRange;
        for (var other : peers) if (other.distance(self) <= range && config.isBlocked(other.id(), other.name())) return other.name();
        var channels = channels();
        if (channels != null && channels.secret())
            for (var user : channels.users()) if (channels.remoteAllowed(user.id()) && config.isBlocked(user.id(), user.name())) return user.name();
        var plasmoGroup = plasmoGroups();
        if (plasmoGroup != null && plasmoGroup.current() != null)
            for (var member : plasmoGroup.members()) if (member.online() && config.isBlocked(member.id(), member.name())) return member.name();
        if (svc.live() instanceof SimpleVoiceConnection s) {
            var own = svcStates.get(s.player());
            if (own != null && own.group() != null) for (var state : svcStates.values())
                if (!state.id().equals(s.player()) && own.group().equals(state.group()) && !state.disconnected() && config.isBlocked(state.id(), state.name())) return state.name();
        }
        return null;
    }

    // --- services ---

    /** Chosen service; AUTO decides by the plugin channels the server announced. */
    public VoiceConfig.Service chosenService() {
        if (config.service != VoiceConfig.Service.AUTO) return config.service;
        if (svcChannel != null && svcChannel.available()) return VoiceConfig.Service.SIMPLE_VOICE_CHAT;
        return plasmoChannel != null && plasmoChannel.available() ? VoiceConfig.Service.PLASMO_VOICE : VoiceConfig.Service.LABY;
    }

    /** Whether this service should be connected: the chosen one, and with "all voice chats" every one that works here. */
    private boolean wanted(VoiceLink link) {
        if (!config.enabled) return false;
        if (chosenService() == link.service) return true;
        return config.allServices && offered(link);
    }

    /** Laby Voice works on every server; the others need the server and must not have their own mod installed. */
    private boolean offered(VoiceLink link) {
        if (link == svc) return svcChannel != null && svcChannel.available();
        return link != plasmo || plasmoChannel != null && plasmoChannel.available();
    }

    /** Starts, restarts and ends the links (once per tick on a server). */
    private void connect(VoicePlatform.Server current) {
        var chosen = chosenService();
        if (ranked.getFirst().service != chosen) ranked = links.stream().sorted(Comparator.comparing(link -> link.service != chosen)).toList();
        // moved to a server without it: groups and key are gone
        if (!offered(svc) && (svcInit != null || svcUnanswered > 0 || !svcStates.isEmpty())) forgetSimple();
        for (var link : links) {
            if (!wanted(link)) { if (link.net() != null || !link.status().isEmpty()) close(link); continue; }
            var noAnswer = new VoiceText(link == svc ? "lumoravoice.status.simple.no_answer" : "lumoravoice.status.plasmo.no_answer");
            if (!link.tend(noAnswer)) continue;
            if (!offered(link)) { unavailable(link); link.lookAgain(20); }
            else if (link == svc) startSimple();
            else if (link == plasmo) startPlasmo();
            else startLaby(current);
        }
    }

    private void unavailable(VoiceLink link) {
        boolean mod = link == svc ? simpleVoiceModInstalled() : plasmoVoiceModInstalled();
        link.status(new VoiceText(mod ? "lumoravoice.status.mod_installed" : config.allServices ? "lumoravoice.status.not_offered_all" : "lumoravoice.status.not_offered", link.service.label()));
    }

    private void close(VoiceLink link) {
        if (link == plasmo && plasmoGroups != null) plasmoGroups.reset();
        link.close();
    }

    public boolean plasmoVoiceModInstalled() { return plasmoChannel == null; }

    /** Answers the server's player info request: versions, mute state and our RSA key (for the AES key in the config). */
    private void plasmoHello() {
        try {
            if (plasmoKeys == null) plasmoKeys = PlasmoVoiceProtocol.rsaKeyPair();
            plasmoChannel.send(PlasmoVoiceProtocol.playerInfo(platform.minecraftVersion(), PlasmoVoiceProtocol.VERSION, plasmoKeys.getPublic().getEncoded(),
                    config.outputMuted || config.deafened, config.muted || config.deafened));
            plasmo.status(new VoiceText("lumoravoice.status.plasmo.hello"));
            plasmo.awaitAnswer(ANSWER_TICKS);
        } catch (Exception failure) { plasmo.status(new VoiceText("lumoravoice.status.plasmo.key_failed")); plasmo.lookAgain(ANSWER_TICKS); }
    }

    /** The server sent the UDP address and secret (client thread). */
    private void plasmoConnection(PlasmoVoiceProtocol.Connection packet) {
        var current = platform.server(); var profile = platform.profile();
        if (!wanted(plasmo) || current.isEmpty() || profile.isEmpty() || plasmoKeys == null) return;
        // "0.0.0.0": the voice server runs on the Minecraft server's address (like the real client)
        String host = packet.ip();
        if (host.isBlank() || host.equals("0.0.0.0")) host = current.get().remoteIp().isEmpty() ? hostAndPort(current.get().address())[0] : current.get().remoteIp();
        String address = host;
        // the same secret: the server still knows our last connection and does not send config and players again
        if (!packet.secret().equals(plasmoSecret)) { plasmoSecret = packet.secret(); plasmoConfig = null; plasmoPlayers.clear(); }
        plasmo.open(message -> new PlasmoVoiceConnection(address, packet.port(), packet.secret(), profile.get().id(), plasmoKeys, message, receiver(plasmo)));
        if (plasmoConfig != null && plasmo.net() instanceof PlasmoVoiceConnection p) { p.config(plasmoConfig); p.players(List.copyOf(plasmoPlayers.values())); }
        VoiceLog.info("Plasmo Voice connection packet received, voice server " + host + ":" + packet.port());
    }

    /** Hands the sound of this service on, so that nobody is played twice. */
    private LabyVoiceConnection.AudioReceiver receiver(VoiceLink link) { return (id, sequence, opus) -> streams.receive(link.service, id, sequence, opus); }

    /**
     * Where your voice goes, for the HUD: the full name of one service, or the short names of several. Without a
     * connection the chosen service.
     */
    public String serviceName() {
        var reach = talkingTo();
        if (reach.isEmpty()) reach = connectedServices();
        return switch (reach.size()) {
            case 0 -> chosenService().label();
            case 1 -> reach.getFirst().label();
            default -> String.join(" + ", reach.stream().map(this::shortName).toList());
        };
    }

    /** Short name of a service in the language of the game, as on its badge. */
    public String shortName(VoiceConfig.Service service) {
        var badge = ServiceBadge.of(service);
        return badge == null ? service.label() : platform.text(badge.textKey());
    }

    /** The connected services, best first. */
    public List<VoiceConfig.Service> connectedServices() { return ranked.stream().filter(VoiceLink::connected).map(link -> link.service).toList(); }

    /** The services your voice goes to while you talk (only that of your group while you are in a private one), best first. */
    public List<VoiceConfig.Service> talkingTo() { return reach().stream().map(link -> link.service).toList(); }

    /** The voice services {@code id} is connected to as far as yours tell, best first; empty for blocked players. */
    public List<VoiceConfig.Service> services(UUID id) {
        return blocked(id) ? List.of() : servicesOf(id);
    }

    /** {@link #services} without the block check. */
    private List<VoiceConfig.Service> servicesOf(UUID id) {
        if (self(id)) return connectedServices();
        return ranked.stream().filter(link -> { var net = link.live(); return net != null && net.participant(id); }).map(link -> link.service).toList();
    }

    private boolean self(UUID id) { return svcInit != null && svcInit.player().equals(id) || platform.profile().map(p -> p.id().equals(id)).orElse(false); }

    public boolean simpleVoiceModInstalled() { return svcChannel == null; }

    private void startSimple() {
        // a server that still knows us ignores the request, a new one behind a proxy answers with its key
        boolean ask = svcInit == null ? svcUnanswered < MAX_REQUESTS : svc.retrying();
        if (ask) { svcUnanswered++; svcChannel.requestSecret(); }
        if (svcInit != null) openSimple(svcInit);
        else if (ask) { svc.status(new VoiceText("lumoravoice.status.simple.requesting")); svc.awaitAnswer(ANSWER_TICKS); }
        else svc.lookAgain(20);
    }

    private void forgetSimple() { svcInit = null; svcUnanswered = 0; svcStates.clear(); svcGroups.clear(); }

    private void startPlasmo() {
        if (plasmoRequested) plasmoHello();
        else { plasmo.status(new VoiceText("lumoravoice.status.plasmo.waiting")); plasmo.lookAgain(20); }
    }

    /** The server sent the UDP key (answer to voicechat:request_secret; client thread). */
    private void simpleVoiceSecret(SimpleVoiceChannel.Secret packet) {
        var current = platform.server();
        if (current.isEmpty()) return;
        // like Simple Voice Chat: the IP the game is actually connected to (SRV records already resolved)
        String host = current.get().remoteIp().isEmpty() ? "127.0.0.1" : current.get().remoteIp();
        String[] address = SimpleVoiceProtocol.voiceAddress(packet.voiceHost(), host, packet.port());
        svcInit = new SimpleVoiceConnection.Init(address[0], Integer.parseInt(address[1]), packet.player(), packet.secret(),
                (float) packet.distance(), packet.keepAlive(), packet.groups());
        svcUnanswered = 0;
        if (!wanted(svc) || connectTicks < CONNECT_DELAY_TICKS) return; // opened with this key when it is switched on
        openSimple(svcInit);
        VoiceLog.info("Simple Voice Chat secret received, voice server " + address[0] + ":" + address[1]);
    }

    private void openSimple(SimpleVoiceConnection.Init init) {
        svc.open(message -> new SimpleVoiceConnection(init, svcStates, message, receiver(svc)));
        svcChannel.updateState(config.deafened || config.outputMuted);
    }

    private void startLaby(VoicePlatform.Server current) {
        var profile = platform.profile();
        if (profile.isEmpty()) { laby.status(new VoiceText("lumoravoice.status.no_session")); laby.lookAgain(20); return; }
        String[] address = hostAndPort(current.address());
        laby.open(message -> new LabyVoiceConnection(profile.get().id(), profile.get().name(), address[0], Integer.parseInt(address[1]), config.backupServer, config.testServer,
                platform::joinServer, message, receiver(laby)));
    }

    /** {@code host}, {@code host:port}, {@code [v6]} or {@code [v6]:port} → host and port (default 25565). */
    static String[] hostAndPort(String address) {
        String value = address.trim();
        if (value.startsWith("[")) {
            int end = value.indexOf(']');
            if (end > 0) {
                String host = value.substring(1, end), rest = value.substring(end + 1);
                return new String[]{host, port(rest.startsWith(":") ? rest.substring(1) : "")};
            }
        }
        int colon = value.lastIndexOf(':');
        if (colon > 0 && value.indexOf(':') == colon) return new String[]{value.substring(0, colon), port(value.substring(colon + 1))};
        return new String[]{value, "25565"};
    }

    private static String port(String text) {
        try { int port = Integer.parseInt(text.trim()); return port > 0 && port < 65536 ? Integer.toString(port) : "25565"; }
        catch (NumberFormatException none) { return "25565"; }
    }

    // --- state for UI, HUD and name tags ---

    /** At least one voice service works. */
    public boolean connected() { return links.stream().anyMatch(VoiceLink::connected); }

    /** Every connected voice service muted you, so nobody hears you. */
    public boolean serverMuted() {
        boolean any = false;
        for (var link : links) { var net = link.live(); if (net == null) continue; if (!net.serverMuted()) return false; any = true; }
        return any;
    }

    /** Connection state in the language of the game: where you are connected, and what does not work. */
    public String status() {
        if (!status.isEmpty()) return status.in(platform);
        var connected = connectedServices();
        if (connected.isEmpty()) {
            for (var link : ranked) if (!link.status().isEmpty()) return link.status().in(platform);
            return "";
        }
        var out = new ArrayList<String>();
        if (connected.size() > 1) out.add(platform.text("lumoravoice.status.connected", String.join(", ", connected.stream().map(VoiceConfig.Service::label).toList())));
        for (var link : ranked) if (link.connected() && !link.status().isEmpty() && (connected.size() == 1 || link.net().serverMuted())) out.add(link.status().in(platform));
        for (var link : ranked) if (!link.connected() && !link.status().isEmpty()) out.add(link.status().in(platform));
        return String.join(" · ", out);
    }

    /** The audio problems that last, or empty (client thread). */
    public String audioStatus() { return String.join(" ", problems.values().stream().map(this::describe).toList()); }

    /** Why the microphone ({@code input}) or the playback device does not work, or empty (client thread). */
    public String deviceProblem(boolean input) {
        var problem = problems.get(input ? VoiceAudio.NO_MICROPHONE : VoiceAudio.NO_OUTPUT);
        return problem == null ? "" : describe(problem);
    }

    private String describe(VoiceAudio.Problem p) { return platform.text(p.key() + ".title") + ": " + platform.text(p.key(), p.args()); }

    /** Name of a Laby channel; the proximity channel and channels without a name get a translated one. */
    public String channelName(VoiceChannels.Channel channel) {
        if (!channel.name().isEmpty()) return channel.name();
        return platform.text(channel.id().equals(VoiceChannels.PROXIMITY) ? "lumoravoice.channel.proximity" : "lumoravoice.channel.unnamed");
    }
    public List<Nearby> nearby() { return nearby; }
    /** The Laby channels, or {@code null} without a Laby connection. */
    public VoiceChannels channels() { var net = laby.net(); return net == null ? null : net.channels(); }

    public VoiceConfig.Activation activation() {
        var state = channels();
        return config.useChannelActivation && state != null && state.secret() ? config.channelActivation : config.activation;
    }

    /** The group or channel {@code id} is in, or empty: groups of the server voice chats first, then the Laby channel. */
    public String channelOf(UUID id) {
        if (blocked(id)) return "";
        var groups = groups(); var player = svcStates.get(id);
        var group = groups == null || player == null ? null : groups.get(player.group());
        if (group != null) return group.name();
        var plasmo = plasmoGroups();
        if (plasmo != null && plasmo.current() != null && plasmo.members().stream().anyMatch(m -> m.id().equals(id))) return plasmo.current().name();
        var state = channels(); var channel = state == null ? null : state.channelOf(id);
        return channel == null ? "" : channelName(channel);
    }

    // --- Plasmo Voice groups (server addon pv-addon-groups) ---

    /** Groups of the Plasmo Voice server, or {@code null} (no Plasmo Voice, no groups addon, or an addon without channel). */
    public PlasmoGroups plasmoGroups() {
        return plasmo.live() instanceof PlasmoVoiceConnection && plasmoGroups != null && plasmoGroups.ready() ? plasmoGroups : null;
    }

    /** The Plasmo Voice server has groups, but they can only be managed by command (pv-addon-groups 1.x). */
    public boolean plasmoGroupsByCommand() { return plasmo.live() instanceof PlasmoVoiceConnection p && p.hasGroups() && plasmoGroups() == null; }

    // --- Simple Voice Chat groups ---

    /** Groups of the Simple Voice Chat server, or {@code null} without a Simple Voice Chat connection that allows groups. */
    public SvcGroups groups() {
        return svc.live() instanceof SimpleVoiceConnection s && s.groupsEnabled() ? svcGroups : null;
    }

    /** The group you are in (Simple Voice Chat), or {@code null}. */
    public UUID ownGroup() {
        // the server's id for you, which differs from the account's on offline servers and behind some proxies
        var self = svcInit != null ? svcInit.player() : platform.profile().map(p -> p.id()).orElse(null);
        var state = self == null ? null : svcStates.get(self);
        return state == null ? null : state.group();
    }

    /** Members of a Simple Voice Chat group by name (blocked players left out). */
    public List<VoicePlatform.Named> groupMemberList(UUID group) {
        return svcStates.values().stream().filter(s -> group.equals(s.group()) && !s.disconnected() && !blocked(s.id()))
                .map(s -> new VoicePlatform.Named(s.id(), s.name())).sorted(Comparator.comparing(VoicePlatform.Named::name, String.CASE_INSENSITIVE_ORDER)).toList();
    }

    /** Whether {@code id} is talking right now: you yourself (your microphone) or another speaker. */
    public boolean talking(UUID id) {
        return self(id) ? audio.talking() : audio.speaking(id);
    }

    public int groupMembers(UUID group) { return (int) svcStates.values().stream().filter(s -> group.equals(s.group()) && !s.disconnected()).count(); }

    public void joinGroup(UUID group, String password) {
        var target = svcGroups.get(group);
        joinSimple(target == null ? SvcGroups.Type.NORMAL : target.type(), () -> svcChannel.joinGroup(group, password));
    }

    public void createGroup(String name, String password, SvcGroups.Type type) { joinSimple(type, () -> svcChannel.createGroup(name, password, type)); }

    public void leaveGroup() { svcAction(svcChannel::leaveGroup); }

    private void joinSimple(SvcGroups.Type type, BooleanSupplier send) {
        svcAction(() -> {
            if (type != SvcGroups.Type.OPEN) joining(svc);
            boolean sent = send.getAsBoolean();
            if (!sent) joining = null;
            return sent;
        });
    }

    private void svcAction(BooleanSupplier send) {
        if (groups() == null || svcChannel == null) { svcGroups.alert(new VoiceText("lumoravoice.group.not_available")); return; }
        svcGroups.alert(send.getAsBoolean() ? VoiceText.NONE : new VoiceText("lumoravoice.group.not_accepted"));
    }

    /** Tests: use this connection for {@code service}. */
    void useConnection(VoiceConfig.Service service, VoiceService net) { for (var link : links) if (link.service == service) link.use(net); }

    public NameTagState nameTagState(UUID id) {
        if (!config.enabled || blocked(id)) return NameTagState.ABSENT; // blocked players look like players without voice chat
        var server = platform.server().orElse(null);
        if (!Objects.equals(server, seenOn)) { seenInVoice.clear(); seenOn = server; }
        boolean speaking = audio.speaking(id), online = connected(), self = self(id);
        if (self) {
            if (!online) return server != null ? NameTagState.DISCONNECTED : NameTagState.ABSENT;
        } else if (!online) {
            return NameTagState.ABSENT;
        }
        // the best service the player is in decides; he may be muted or in a group there and still be heard in another one
        var nets = ranked.stream().map(VoiceLink::live).filter(Objects::nonNull).toList();
        var net = nets.stream().filter(n -> n.participant(id)).findFirst().orElse(null);
        // muted by the voice service (Laby Voice): microphone with a red slash, before your own mute and presence
        if (self ? serverMuted() : net != null ? net.serverMuted(id) : nets.stream().anyMatch(n -> n.serverMuted(id))) { seenInVoice.add(id); return NameTagState.SERVER_MUTED; }
        // in a group/channel you are not in: you do not hear them, even when they stand next to you
        if (!self && !speaking && (net != null ? net.otherGroup(id) : nets.stream().anyMatch(n -> n.otherGroup(id)))) { seenInVoice.add(id); return NameTagState.GROUP; }
        if (!self && net == null && !speaking) {
            return nets.stream().anyMatch(n -> n.disconnected(id)) || seenInVoice.contains(id) ? NameTagState.DISCONNECTED : NameTagState.ABSENT;
        }
        seenInVoice.add(id);
        var preference = config.existing(id);
        if (preference != null && preference.muted) return NameTagState.MUTED;
        return speaking ? NameTagState.SPEAKING : NameTagState.IDLE;
    }

    /** Players seen in voice on {@link #seenOn}: they get the plug icon when they drop out of voice. */
    private final Set<UUID> seenInVoice = ConcurrentHashMap.newKeySet();
    private volatile VoicePlatform.Server seenOn;

    /** Sends a Laby control packet (channels); explains in the status line why not otherwise. */
    public void control(int id, VoiceProtocol.Writer writer) {
        var net = laby.live(); if (net == null) { laby.status(new VoiceText("lumoravoice.status.connect_first")); return; }
        if (net.channels() == null) { laby.status(new VoiceText("lumoravoice.status.channels_laby_only")); return; }
        if (id == VoicePackets.MOVE_USER || id == VoicePackets.CREATE_CHANNEL) joining(laby);
        try { net.control(VoiceProtocol.packet(id, writer)); } catch (Exception error) { laby.status(new VoiceText("lumoravoice.status.channel_failed", String.valueOf(error.getMessage()))); }
    }

    // --- changes ---

    public void save() {
        config.save();
        listeners.forEach(Runnable::run);
    }

    /** Saves and applies mute/deafen/audio changes immediately. */
    public void saveAndApply() { save(); changed(); }

    /** Mute, deafen or sending changed: applies it, tells the voice service and plays the notification sound. */
    public void changed() { apply(); latched = false; controlQuietProperties(); notifySound(); }

    /** Applies audio settings quietly (sliders in the settings card fire on every step). */
    public void apply() { audio.configure(config.audioSettings(activation())); audio.gate(false, config.deafened || config.outputMuted); }

    private void controlQuietProperties() { for (var link : links) if (link.connected()) sendState(link); }

    /** Tells one service whether your microphone and speakers are off. */
    private void sendState(VoiceLink link) {
        boolean input = config.muted || config.deafened, output = config.outputMuted || config.deafened;
        // Simple Voice Chat only knows "speaker off" (disabled); the microphone stays silent locally anyway
        if (link == svc) { if (svcChannel != null) svcChannel.updateState(output); }
        else if (link == plasmo) { if (link.net() instanceof PlasmoVoiceConnection p) p.localState(input, output); }
        else control(VoicePackets.USER_PROPERTIES, out -> VoiceChannels.properties(out, Map.of("inputMuted", Boolean.toString(input), "outputMuted", Boolean.toString(output))));
    }

    public void devicesChanged() { forgetDeviceProblems(); audio.configure(config.audioSettings()); audio.retryDevices(); }
    public void reconnect() { disconnect(); connectTicks = CONNECT_DELAY_TICKS - 1; devicesChanged(); status = new VoiceText("lumoravoice.status.reconnecting"); }

    /** Ends all connections; {@link #tick} opens them again while voice chat is on. */
    public void disconnect() {
        targets = List.of(); latched = false;
        for (var link : links) close(link);
        labyPrivate = false; labyPrivateNet = null; joining = null; givenUpGroup = null; lastLost = false; svcUnanswered = 0;
        audio.gate(false, config.deafened);
    }

    public void notifySound() { if (config.notificationSounds) platform.uiSound(); }

    /** What keeps you from talking or hearing although voice chat is on: pause reason or audio problem; else empty. */
    public String problemLine() {
        var paused = pausedFor;
        if (paused != null) return platform.text("lumoravoice.status.paused", paused);
        var lost = lostGroup();
        return lost != null ? platform.text("lumoravoice.status.group_lost", lost.label()) : audioStatus();
    }

    @Override public void close() { disconnect(); audio.close(); }

    /** Applies {@code change} to the config, saves and notifies listeners. */
    public void update(Consumer<VoiceConfig> change) { change.accept(config); save(); }
}
