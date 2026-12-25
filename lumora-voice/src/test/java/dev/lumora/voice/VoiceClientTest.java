package dev.lumora.voice;

import dev.lumora.voice.audio.SilentAudio;
import dev.lumora.voice.audio.VoiceAudio;
import dev.lumora.voice.platform.VoicePlatform;
import dev.lumora.voice.protocol.*;
import dev.lumora.voice.render.NameTagState;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import java.io.*;
import java.nio.file.Path;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class VoiceClientTest {
    @TempDir Path directory;
    private FakePlatform platform;
    private VoiceConfig config;
    private VoiceClient client;

    @BeforeEach void setUp() {
        platform = new FakePlatform();
        config = VoiceConfig.load(directory.resolve("lumoravoice.json"));
    }

    @AfterEach void tearDown() { if (client != null) client.close(); }

    private VoiceClient client() {
        client = new VoiceClient(platform, config, "test", SilentAudio.create(config));
        return client;
    }

    private void ticks(int count) { for (int i = 0; i < count; i++) client.tick(); }

    private static VoicePlatform.Peer peer(String name, double x, double y, double z) {
        return new VoicePlatform.Peer(UUID.nameUUIDFromBytes(name.getBytes()), name, x, y, z, false, true, OptionalInt.empty());
    }

    private void inWorld() {
        platform.server = Optional.of(new VoicePlatform.Server("play.example.net", "203.0.113.5"));
        // standing at the origin, looking south (+Z): east (+X) is on the left, west (-X) on the right
        platform.listener = Optional.of(new VoicePlatform.Listener(UUID.randomUUID(), 0, 64, 0, 0, 0, 1, false));
    }

    @Test void playerMenuBlocksAndUnblocksAPlayer() {
        var c = client();
        UUID steve = UUID.nameUUIDFromBytes("Steve".getBytes());
        assertTrue(c.toggleBlock(steve, "Steve"));
        assertTrue(c.blocked(steve, "Steve"));
        assertTrue(platform.actionBar.get(platform.actionBar.size() - 1).contains("blockiert"));
        assertFalse(c.toggleBlock(steve, "Steve"), "a second time unblocks");
        assertFalse(c.blocked(steve, "Steve"));
    }

    @Test void noticesOfTheAudioThreadsAreShownOnTheClientThread() {
        var c = client();
        c.audioProblem(new VoiceAudio.Problem("lumoravoice.audio.no_access", true));
        assertTrue(platform.notices.isEmpty(), "shown on the client thread");
        ticks(3);
        assertEquals(1, platform.notices.size());
        assertTrue(platform.notices.getFirst().startsWith("Mikrofon: Zugriff erlauben | Systemeinstellungen"), platform.notices.toString());
        assertEquals("", c.problemLine(), "a notice is no lasting problem");
    }

    @Test void lastingAudioProblemsAreShownOnceHoweverOftenTheyAreReported() {
        var c = client();
        for (int second = 0; second < 5; second++) { c.audioProblem(new VoiceAudio.Problem(VoiceAudio.NO_OUTPUT, false, "OpenAL")); ticks(20); }
        assertEquals(List.of("Lautsprecher nicht verfügbar | Anderes Gerät wählen oder Audiogeräte neu öffnen (OpenAL)."), platform.notices);
        c.audioProblem(new VoiceAudio.Problem(VoiceAudio.NO_MICROPHONE, false, "OpenAL"));
        c.audioProblem(new VoiceAudio.Problem(VoiceAudio.NO_OUTPUT, false, "OpenAL"));
        c.tick();
        assertEquals(2, platform.notices.size(), "another device is another problem");
        assertTrue(c.problemLine().contains("Lautsprecher nicht verfügbar") && c.problemLine().contains("Mikrofon nicht verfügbar"), c.problemLine());
        assertTrue(c.deviceProblem(true).startsWith("Mikrofon nicht verfügbar"));
        c.devicesChanged();
        assertEquals("", c.audioStatus());
        c.audioProblem(new VoiceAudio.Problem(VoiceAudio.NO_OUTPUT, false, "OpenAL"));
        c.tick();
        assertEquals(3, platform.notices.size(), "told again after the devices were opened again by hand");
    }

    @Test void audioProblemsEndWhenTheDeviceWorksAndAreNotRepeatedWhenItFlickers() throws Exception {
        boolean[] works = {false};
        client = new VoiceClient(platform, config, "test", SilentAudio.create(config, p -> client.audioProblem(p), () -> works[0]));
        client.testMicrophone(true);
        tickUntil(() -> !client.deviceProblem(true).isEmpty(), "no microphone");
        works[0] = true;
        client.audio().testing(true);
        tickUntil(() -> client.deviceProblem(true).isEmpty(), "the microphone works");
        works[0] = false;
        client.audio().retryDevices();
        tickUntil(() -> !client.deviceProblem(true).isEmpty(), "gone again");
        assertEquals(1, platform.notices.stream().filter(n -> n.startsWith("Mikrofon nicht verfügbar")).count(), platform.notices.toString());
    }

    private void tickUntil(java.util.function.BooleanSupplier done, String what) throws InterruptedException {
        long end = System.nanoTime() + 10_000_000_000L;
        while (!done.getAsBoolean()) { assertTrue(System.nanoTime() < end, what); client.tick(); Thread.sleep(5); }
    }

    @Test void parsesServerAddresses() {
        assertArrayEquals(new String[]{"play.example.net", "25565"}, VoiceClient.hostAndPort("play.example.net"));
        assertArrayEquals(new String[]{"play.example.net", "25570"}, VoiceClient.hostAndPort(" play.example.net:25570 "));
        assertArrayEquals(new String[]{"2001:db8::1", "25565"}, VoiceClient.hostAndPort("[2001:db8::1]"));
        assertArrayEquals(new String[]{"2001:db8::1", "1234"}, VoiceClient.hostAndPort("[2001:db8::1]:1234"));
        assertArrayEquals(new String[]{"2001:db8::1", "25565"}, VoiceClient.hostAndPort("2001:db8::1"));
        assertArrayEquals(new String[]{"host", "25565"}, VoiceClient.hostAndPort("host:99999"));
    }

    @Test void statusFollowsEnabledAndMultiplayer() {
        client();
        client.tick();
        assertEquals("VoiceChat ist ausgeschaltet.", client.status());
        config.enabled = true;
        client.tick();
        assertTrue(client.status().startsWith("Für VoiceChat einen Multiplayer-Server"));
        assertFalse(client.connected());
    }

    @Test void labyNeedsASignedInAccount() {
        config.enabled = true; config.service = VoiceConfig.Service.LABY; inWorld();
        client();
        ticks(VoiceClient.CONNECT_DELAY_TICKS);
        assertTrue(client.status().startsWith("Keine gültige Minecraft-Sitzung"), client.status());
        assertTrue(platform.joins.isEmpty());
    }

    @Test void automaticServiceUsesSimpleVoiceChatWhenTheServerOffersIt() throws IOException {
        client();
        assertEquals(VoiceConfig.Service.LABY, client.chosenService());
        platform.serverChannels.add("voicechat:request_secret");
        assertEquals(VoiceConfig.Service.SIMPLE_VOICE_CHAT, client.chosenService());

        config.enabled = true; inWorld();
        ticks(VoiceClient.CONNECT_DELAY_TICKS);
        assertEquals(List.of("voicechat:request_secret"), platform.sent);
        var request = new DataInputStream(new ByteArrayInputStream(platform.lastPayload.get("voicechat:request_secret")));
        assertEquals(dev.lumora.voice.svc.SimpleVoiceProtocol.COMPATIBILITY_VERSION, request.readInt());
        assertTrue(client.status().contains("angefragt"), client.status());
    }

    @Test void installedSimpleVoiceChatModKeepsItsChannels() {
        platform.mods.add("voicechat");
        platform.serverChannels.add("voicechat:request_secret");
        client();
        assertTrue(client.simpleVoiceModInstalled());
        assertTrue(platform.receivers.keySet().stream().noneMatch(id -> id.startsWith("voicechat:")), "no channel may be registered next to the real mod");
        assertEquals(VoiceConfig.Service.LABY, client.chosenService());
    }

    @Test void automaticServiceUsesPlasmoVoiceAndAnswersTheServer() throws Exception {
        client();
        platform.serverChannels.add("plasmo:voice/v2");
        assertEquals(VoiceConfig.Service.PLASMO_VOICE, client.chosenService());
        platform.serverChannels.add("voicechat:request_secret");
        assertEquals(VoiceConfig.Service.SIMPLE_VOICE_CHAT, client.chosenService(), "Simple Voice Chat keeps its priority");
        platform.serverChannels.remove("voicechat:request_secret");

        config.enabled = true; inWorld();
        platform.deliver("plasmo:voice/v2", new byte[] {dev.lumora.voice.plasmo.PlasmoVoiceProtocol.PLAYER_INFO_REQUEST});
        assertTrue(platform.sent.isEmpty(), "answered only once the service is chosen (after the join delay)");
        ticks(VoiceClient.CONNECT_DELAY_TICKS);
        assertEquals(List.of("plasmo:voice/v2"), platform.sent);
        var hello = new DataInputStream(new ByteArrayInputStream(platform.lastPayload.get("plasmo:voice/v2")));
        assertEquals(dev.lumora.voice.plasmo.PlasmoVoiceProtocol.PLAYER_INFO, hello.readUnsignedByte());
        hello.readBoolean(); hello.readBoolean();
        assertEquals("test", hello.readUTF());
        assertEquals(dev.lumora.voice.plasmo.PlasmoVoiceProtocol.VERSION, hello.readUTF());
        byte[] key = new byte[hello.readInt()]; hello.readFully(key);
        assertEquals("RSA", java.security.KeyFactory.getInstance("RSA").generatePublic(new java.security.spec.X509EncodedKeySpec(key)).getAlgorithm());
        assertTrue(client.status().contains("Plasmo Voice"), client.status());
    }

    @Test void onlyTheChosenServiceAnswersWhenAllServicesIsOff() {
        config.service = VoiceConfig.Service.LABY; config.allServices = false;
        platform.serverChannels.add("plasmo:voice/v2");
        client(); config.enabled = true; inWorld();
        ticks(VoiceClient.CONNECT_DELAY_TICKS + 1);
        platform.deliver("plasmo:voice/v2", new byte[] {dev.lumora.voice.plasmo.PlasmoVoiceProtocol.PLAYER_INFO_REQUEST});
        assertFalse(platform.sent.contains("plasmo:voice/v2"), "Laby Voice stays as it is");
    }

    @Test void installedPlasmoVoiceModKeepsItsChannels() {
        platform.mods.add("plasmovoice");
        platform.serverChannels.add("plasmo:voice/v2");
        client();
        assertTrue(client.plasmoVoiceModInstalled());
        assertTrue(platform.receivers.keySet().stream().noneMatch(id -> id.startsWith("plasmo:")), "no channel next to the real mod");
        assertEquals(VoiceConfig.Service.LABY, client.chosenService());
    }

    @Test void blockedAndOutOfRangePlayersAreNotMixed() {
        config.enabled = true; inWorld();
        var near = peer("Near", 0, 64, 5);
        var far = peer("Far", 0, 64, 40);
        var blocked = peer("Blocked", 0, 64, 3);
        config.block(blocked.id(), blocked.name());
        platform.players.addAll(List.of(near, far, blocked));
        client(); client.tick();
        var names = client.nearby().stream().map(VoiceClient.Nearby::name).toList();
        assertEquals(List.of("Near"), names);
        assertEquals(5, client.nearby().getFirst().distance(), 1e-4);
    }

    @Test void panFollowsViewDirection() throws Exception {
        config.enabled = true; inWorld();
        var west = peer("West", -4, 64, 0); // on the right when looking south
        var east = peer("East", 4, 64, 0);
        platform.players.addAll(List.of(west, east));
        client(); client.tick();
        var field = client.audio().getClass().getDeclaredField("positions"); field.setAccessible(true);
        @SuppressWarnings("unchecked") var positions = (Map<UUID, dev.lumora.voice.audio.VoiceAudio.Spatial>) field.get(client.audio());
        assertEquals(1, positions.get(west.id()).pan(), 1e-4);
        assertEquals(-1, positions.get(east.id()).pan(), 1e-4);
    }

    @Test void ambientSoundMufflesOccludedAndEchoesInCaves() throws Exception {
        config.enabled = true; config.ambientSound = true; inWorld();
        var behindWall = peer("Wall", 0, 64, 4);
        var cave = new VoicePlatform.Peer(UUID.randomUUID(), "Cave", 0, 52, 2, false, false, OptionalInt.empty());
        platform.occluded.add(behindWall.id());
        platform.players.addAll(List.of(behindWall, cave));
        client(); client.tick();
        var field = client.audio().getClass().getDeclaredField("positions"); field.setAccessible(true);
        @SuppressWarnings("unchecked") var positions = (Map<UUID, dev.lumora.voice.audio.VoiceAudio.Spatial>) field.get(client.audio());
        assertTrue(positions.get(behindWall.id()).muffle());
        assertFalse(positions.get(behindWall.id()).echo());
        assertTrue(positions.get(cave.id()).echo());
    }

    @Test void serverChangeDropsOldState() {
        config.enabled = true; inWorld();
        platform.players.add(peer("Near", 0, 64, 2));
        client(); client.tick();
        assertEquals(1, client.nearby().size());
        platform.server = Optional.empty(); platform.listener = Optional.empty();
        client.tick();
        assertTrue(client.nearby().isEmpty());
    }

    @Test void blockKeyTogglesTheTargetAndExplainsItself() {
        client();
        client.toggleBlockTarget();
        assertEquals("Schau einen Spieler an, um ihn zu blockieren.", platform.actionBar.getLast());
        UUID id = UUID.randomUUID();
        platform.target = Optional.of(new VoicePlatform.Named(id, "Steve"));
        client.toggleBlockTarget();
        assertTrue(config.isBlocked(id));
        assertTrue(platform.actionBar.getLast().startsWith("Steve ist blockiert"));
        assertEquals(1, platform.sounds);
        assertTrue(VoiceConfig.load(directory.resolve("lumoravoice.json")).isBlocked(id), "block list is saved");
        client.toggleBlockTarget();
        assertFalse(config.isBlocked(id));
    }

    @Test void blockedByTabListNameAndNameTagsWithoutConnection() {
        UUID id = UUID.randomUUID();
        config.block(UUID.randomUUID(), "Griefer");
        platform.tabList.add(new VoicePlatform.Named(id, "Griefer"));
        client();
        assertTrue(client.blocked(id));
        config.enabled = true;
        assertEquals(NameTagState.ABSENT, client.nameTagState(UUID.randomUUID()));
    }

    @Test void ownNameTagShowsThePlugWhileVoiceIsNotConnected() {
        UUID self = UUID.randomUUID();
        platform.profile = Optional.of(new VoicePlatform.Profile(self, "Me"));
        client();
        config.enabled = true;
        assertEquals(NameTagState.ABSENT, client.nameTagState(self), "singleplayer: no voice expected");
        inWorld();
        assertEquals(NameTagState.DISCONNECTED, client.nameTagState(self), "on a server without a voice connection");
        assertEquals(NameTagState.ABSENT, client.nameTagState(UUID.randomUUID()), "others: unknown while you are not connected");
        config.enabled = false;
        assertEquals(NameTagState.ABSENT, client.nameTagState(self), "voice chat switched off");
        assertEquals(0xFFFFFF, NameTagState.DISCONNECTED.color(), "drawn in its own colors (red slash)");
        assertEquals(0xFFFFFF, NameTagState.MUTED.color());
    }

    @Test void playersMutedByTheVoiceServiceGetTheMutedMicrophone() {
        UUID self = UUID.randomUUID(), muted = UUID.randomUUID(), other = UUID.randomUUID(), grouped = UUID.randomUUID();
        platform.profile = Optional.of(new VoicePlatform.Profile(self, "Me"));
        client();
        config.enabled = true;
        inWorld();
        boolean[] selfMuted = {false};
        client.useConnection(VoiceConfig.Service.LABY, new dev.lumora.voice.protocol.VoiceService() {
            @Override public String name() { return "Laby Voice"; }
            @Override public boolean connected() { return true; }
            @Override public boolean serverMuted() { return selfMuted[0]; }
            @Override public boolean serverMuted(UUID id) { return id.equals(muted); }
            @Override public void audio(byte[] opus) {}
            @Override public void silenceAudio() {}
            @Override public boolean participant(UUID id) { return id.equals(other) || id.equals(grouped); }
            @Override public boolean otherGroup(UUID id) { return id.equals(grouped) || id.equals(self); }
            @Override public void close() {}
        });
        assertEquals(NameTagState.GROUP, client.nameTagState(grouped), "in a group you are not in");
        assertEquals(0xFFFFFF, NameTagState.GROUP.color());
        assertEquals(NameTagState.SERVER_MUTED, client.nameTagState(muted), "name tag and tab list");
        assertEquals(NameTagState.IDLE, client.nameTagState(other));
        assertEquals(NameTagState.IDLE, client.nameTagState(self));
        selfMuted[0] = true;
        assertEquals(NameTagState.SERVER_MUTED, client.nameTagState(self), "you yourself, muted by Laby");
        config.player(muted, "Muted").muted = true;
        assertEquals(NameTagState.SERVER_MUTED, client.nameTagState(muted), "the service mute comes before your own");
        config.block(muted, "Muted");
        assertEquals(NameTagState.ABSENT, client.nameTagState(muted), "blocked players show nothing");
        assertEquals(0xFFFFFF, NameTagState.SERVER_MUTED.color());
    }

    /** A connected service that records what it is told to send. */
    private static final class FakeService implements dev.lumora.voice.protocol.VoiceService {
        final Set<UUID> players = new HashSet<>(), otherGroups = new HashSet<>();
        final List<byte[]> sent = new ArrayList<>();
        VoiceChannels channels;
        boolean connected = true, muted, ended, closed;
        float range = -1;
        int silenced;
        @Override public String name() { return "fake"; }
        @Override public boolean connected() { return connected && !ended; }
        @Override public boolean ended() { return ended; }
        @Override public boolean serverMuted() { return muted; }
        @Override public void audio(byte[] opus) { sent.add(opus); }
        @Override public void silenceAudio() { silenced++; }
        @Override public boolean participant(UUID id) { return players.contains(id); }
        @Override public boolean otherGroup(UUID id) { return otherGroups.contains(id); }
        @Override public VoiceChannels channels() { return channels; }
        @Override public float range(UUID id) { return range; }
        @Override public void close() { closed = true; }
    }

    private final UUID self = UUID.nameUUIDFromBytes("Me".getBytes());
    private final FakeService simple = new FakeService(), plasmoVoice = new FakeService(), laby = new FakeService();

    /** On a server that offers everything, connected to all three services. */
    private VoiceClient everywhere() {
        platform.profile = Optional.of(new VoicePlatform.Profile(self, "Me"));
        platform.serverChannels.addAll(List.of("voicechat:request_secret", "plasmo:voice/v2"));
        config.enabled = true; inWorld();
        simple.range = 48; plasmoVoice.range = 32; laby.channels = new VoiceChannels(self);
        client();
        client.tick();
        client.useConnection(VoiceConfig.Service.SIMPLE_VOICE_CHAT, simple);
        client.useConnection(VoiceConfig.Service.PLASMO_VOICE, plasmoVoice);
        client.useConnection(VoiceConfig.Service.LABY, laby);
        return client;
    }

    private void joinLabyChannel(UUID channel) throws IOException {
        announceLabyChannel(channel);
        moveInLaby(channel);
    }

    private void announceLabyChannel(UUID channel) throws IOException {
        var bytes = new ByteArrayOutputStream(); var out = new DataOutputStream(bytes);
        out.writeShort(1); VoiceProtocol.uuid(out, channel); VoiceChannels.properties(out, Map.of("name", "Team"));
        laby.channels.receive(VoicePackets.CHANNEL_SHOW, new DataInputStream(new ByteArrayInputStream(bytes.toByteArray())));
    }

    private void moveInLaby(UUID channel) throws IOException {
        var bytes = new ByteArrayOutputStream(); var out = new DataOutputStream(bytes);
        VoiceProtocol.uuid(out, self); VoiceProtocol.uuid(out, VoiceChannels.PROXIMITY); VoiceProtocol.uuid(out, channel); VoiceChannels.properties(out, Map.of());
        laby.channels.receive(VoicePackets.USER_SWITCH, new DataInputStream(new ByteArrayInputStream(bytes.toByteArray())));
    }

    @Test void yourVoiceGoesToEveryConnectedService() {
        var c = everywhere();
        c.keys(() -> true, () -> false);
        ticks(VoiceClient.CONNECT_DELAY_TICKS);
        assertEquals(List.of(VoiceConfig.Service.SIMPLE_VOICE_CHAT, VoiceConfig.Service.PLASMO_VOICE, VoiceConfig.Service.LABY), c.talkingTo());
        assertEquals("SVC + PLASMO + LABY", c.serviceName());
        c.microphone(new byte[] {1});
        assertEquals(List.of(1, 1, 1), List.of(simple.sent.size(), plasmoVoice.sent.size(), laby.sent.size()));
        laby.muted = true;
        c.tick(); c.microphone(new byte[] {2});
        assertEquals(List.of(2, 2, 1), List.of(simple.sent.size(), plasmoVoice.sent.size(), laby.sent.size()), "muted by one service: the others go on");
        assertFalse(c.serverMuted());
        c.keys(() -> false, () -> false);
        c.tick(); c.microphone(new byte[] {3});
        assertEquals(2, simple.sent.size(), "push-to-talk released");
    }

    @Test void whisperingGoesToSimpleVoiceChatOnly() {
        var c = everywhere();
        c.keys(() -> false, () -> true);
        ticks(VoiceClient.CONNECT_DELAY_TICKS);
        c.microphone(new byte[] {1});
        assertEquals(List.of(1, 0, 0), List.of(simple.sent.size(), plasmoVoice.sent.size(), laby.sent.size()));
    }

    @Test void aPrivateChannelIsNotHeardInTheOtherVoiceChats() throws IOException {
        var c = everywhere();
        c.keys(() -> true, () -> false);
        joinLabyChannel(new UUID(5, 5));
        ticks(VoiceClient.CONNECT_DELAY_TICKS);
        c.microphone(new byte[] {1});
        assertEquals(List.of(0, 0, 1), List.of(simple.sent.size(), plasmoVoice.sent.size(), laby.sent.size()));
        assertEquals("Laby Voice", c.serviceName());
        laby.muted = true;
        c.tick(); c.microphone(new byte[] {2});
        assertEquals(List.of(0, 0, 1), List.of(simple.sent.size(), plasmoVoice.sent.size(), laby.sent.size()), "muted in the channel: nothing leaks to the others");
    }

    @Test void onlySimpleVoiceChatGroupsThatPeopleNearbyHearReachTheOtherServices() throws IOException {
        var c = everywhere();
        c.keys(() -> true, () -> false);
        UUID group = new UUID(7, 7);
        state(self, "Me", group);
        ticks(VoiceClient.CONNECT_DELAY_TICKS);
        assertEquals(List.of(VoiceConfig.Service.SIMPLE_VOICE_CHAT), c.talkingTo(), "a group of unknown type counts as private");
        state(self, "Me", null);
        assertEquals(3, c.talkingTo().size());
    }

    /** How many services got one frame of the microphone now: Simple Voice Chat, Plasmo Voice, Laby Voice. */
    private List<Integer> heardBy() {
        simple.sent.clear(); plasmoVoice.sent.clear(); laby.sent.clear();
        client.microphone(new byte[] {1});
        return List.of(simple.sent.size(), plasmoVoice.sent.size(), laby.sent.size());
    }

    @Test void aLostPrivateLabyChannelDoesNotSendYourVoiceToEverybody() throws IOException {
        var c = everywhere();
        c.keys(() -> true, () -> false);
        joinLabyChannel(new UUID(5, 5));
        ticks(VoiceClient.CONNECT_DELAY_TICKS);
        assertEquals(List.of(0, 0, 1), heardBy());
        laby.ended = true;
        ticks(3);
        assertEquals(List.of(0, 0, 0), heardBy());
        assertEquals(VoiceConfig.Service.LABY, c.lostGroup());
        assertTrue(c.problemLine().contains("Laby Voice"), c.problemLine());
        assertEquals(1, platform.notices.size(), "told once: " + platform.notices);
        // a new connection starts outside of the channel
        var again = new FakeService(); again.channels = new VoiceChannels(self);
        c.useConnection(VoiceConfig.Service.LABY, again);
        ticks(3);
        assertEquals(List.of(0, 0, 0), heardBy());
        assertTrue(again.sent.isEmpty());
        c.toggleMute(); c.tick(); c.toggleMute(); c.tick();
        assertNull(c.lostGroup(), "confirmed by muting yourself once");
        assertEquals(List.of(1, 1, 0), heardBy());
        assertEquals(1, again.sent.size());
    }

    @Test void aLostSimpleVoiceChatGroupDoesNotSendYourVoiceToEverybody() throws IOException {
        var c = everywhere();
        c.keys(() -> true, () -> false);
        state(self, "Me", new UUID(7, 7));
        ticks(VoiceClient.CONNECT_DELAY_TICKS);
        assertEquals(List.of(1, 0, 0), heardBy());
        simple.ended = true;
        ticks(3);
        assertEquals(List.of(0, 0, 0), heardBy());
        platform.serverChannels.remove("voicechat:request_secret");
        c.tick();
        assertEquals(List.of(0, 1, 1), heardBy(), "moved to a server without it: the group is gone");
    }

    @Test void whisperingNeverBecomesNormalSpeechInTheOtherServices() throws IOException {
        var c = everywhere();
        c.keys(() -> true, () -> true);
        ticks(VoiceClient.CONNECT_DELAY_TICKS);
        assertEquals(List.of(1, 0, 0), heardBy());
        simple.ended = true;
        c.tick();
        assertEquals(List.of(0, 0, 0), heardBy(), "Simple Voice Chat lost while the key is held");
        simple.ended = false; c.useConnection(VoiceConfig.Service.SIMPLE_VOICE_CHAT, simple);
        joinLabyChannel(new UUID(5, 5));
        c.tick();
        assertEquals(List.of(0, 0, 0), heardBy(), "in a private Laby channel people nearby hear nothing either");
    }

    @Test void aLabyChannelThatWasNotAnnouncedIsPrivate() throws IOException {
        var c = everywhere();
        c.keys(() -> true, () -> false);
        moveInLaby(new UUID(5, 5));
        ticks(VoiceClient.CONNECT_DELAY_TICKS);
        assertEquals(List.of(0, 0, 1), heardBy());
    }

    @Test void whileJoiningAPrivateChannelOnlyItsServiceGetsYourVoice() throws IOException {
        var c = everywhere();
        c.keys(() -> true, () -> false);
        ticks(VoiceClient.CONNECT_DELAY_TICKS);
        announceLabyChannel(new UUID(5, 5));
        c.control(VoicePackets.MOVE_USER, out -> { });
        c.tick();
        assertEquals(List.of(0, 0, 1), heardBy(), "before the service confirms");
        ticks(VoiceClient.JOIN_TICKS);
        assertEquals(List.of(1, 1, 1), heardBy(), "refused: as before");
        c.control(VoicePackets.MOVE_USER, out -> { });
        c.tick();
        moveInLaby(new UUID(5, 5));
        ticks(VoiceClient.JOIN_TICKS + 5);
        assertEquals(List.of(0, 0, 1), heardBy());
        moveInLaby(VoiceChannels.PROXIMITY);
        ticks(2);
        assertEquals(List.of(1, 1, 1), heardBy(), "left the channel");
    }

    /** {@code voicechat:secret}: key filled with {@code fill}, for the player {@code player} on this server. */
    private void secret(int port, int fill, UUID player) throws IOException {
        var bytes = new ByteArrayOutputStream(); var out = new DataOutputStream(bytes);
        for (int i = 0; i < 16; i++) out.writeByte(fill);
        out.writeInt(port); out.writeLong(player.getMostSignificantBits()); out.writeLong(player.getLeastSignificantBits());
        out.writeByte(0); out.writeInt(1024); out.writeDouble(48); out.writeInt(1000); out.writeBoolean(true); out.writeByte(0); out.writeBoolean(false);
        platform.deliver("voicechat:secret", bytes.toByteArray());
    }

    @Test void theGroupIsFoundWhenTheServerKnowsYouByAnotherId() throws Exception {
        var c = everywhere();
        c.keys(() -> true, () -> false);
        ticks(VoiceClient.CONNECT_DELAY_TICKS);
        UUID onServer = new UUID(3, 3);
        platform.server = Optional.of(new VoicePlatform.Server("play.example.net", "127.0.0.1"));
        secret(9, 1, onServer);
        c.useConnection(VoiceConfig.Service.SIMPLE_VOICE_CHAT, simple);
        state(onServer, "Me", new UUID(7, 7));
        c.tick();
        assertEquals(List.of(1, 0, 0), heardBy());
    }

    @Test void aKeyThatArrivesWhileVoiceIsOffIsUsedLater() throws Exception {
        platform.serverChannels.add("voicechat:request_secret");
        config.enabled = true; config.allServices = false; inWorld();
        platform.server = Optional.of(new VoicePlatform.Server("play.example.net", "127.0.0.1"));
        client();
        ticks(VoiceClient.CONNECT_DELAY_TICKS);
        try (var server = new java.net.DatagramSocket(0, java.net.InetAddress.getLoopbackAddress())) {
            server.setSoTimeout(5000);
            config.enabled = false;
            ticks(5);
            secret(server.getLocalPort(), 2, self);
            assertFalse(client.connected());
            platform.sent.clear();
            config.enabled = true;
            ticks(VoiceClient.CONNECT_DELAY_TICKS + 1);
            var packet = new java.net.DatagramPacket(new byte[2048], 2048);
            server.receive(packet);
            assertTrue(packet.getLength() > 0, "connects with the stored key, without asking again");
            assertFalse(platform.sent.contains("voicechat:request_secret"));
        }
    }

    @Test void aServerThatDoesNotAnswerIsNotAskedForever() {
        platform.serverChannels.add("voicechat:request_secret");
        config.enabled = true; config.allServices = false; inWorld();
        client();
        ticks(20 * 60 * 10);
        assertEquals(VoiceClient.MAX_REQUESTS, platform.sent.stream().filter(id -> id.equals("voicechat:request_secret")).count());
        assertTrue(client.status().contains("nicht auf Simple Voice Chat geantwortet"), client.status());
        client.reconnect();
        ticks(3);
        assertEquals(VoiceClient.MAX_REQUESTS + 1, platform.sent.stream().filter(id -> id.equals("voicechat:request_secret")).count(), "again by hand");
    }

    /** {@code voicechat:state} as the server sends it. */
    private void state(UUID id, String name, UUID group) throws IOException {
        var bytes = new ByteArrayOutputStream(); var out = new DataOutputStream(bytes);
        out.writeBoolean(false); out.writeBoolean(false);
        out.writeLong(id.getMostSignificantBits()); out.writeLong(id.getLeastSignificantBits());
        out.writeByte(name.length()); out.writeBytes(name);
        out.writeBoolean(group != null);
        if (group != null) { out.writeLong(group.getMostSignificantBits()); out.writeLong(group.getLeastSignificantBits()); }
        platform.deliver("voicechat:state", bytes.toByteArray());
    }

    @Test void showsWithWhichServicesAPlayerIsConnected() {
        var c = everywhere();
        var both = peer("Both", 0, 64, 30); var labyOnly = peer("Laby", 0, 64, 10); var labyFar = peer("Far", 0, 64, 30);
        simple.players.add(both.id());
        laby.players.addAll(List.of(both.id(), labyOnly.id(), labyFar.id()));
        platform.players.addAll(List.of(both, labyOnly, labyFar));
        ticks(VoiceClient.CONNECT_DELAY_TICKS);
        assertEquals(List.of(VoiceConfig.Service.SIMPLE_VOICE_CHAT, VoiceConfig.Service.LABY), c.services(both.id()));
        assertEquals(List.of(VoiceConfig.Service.LABY), c.services(labyOnly.id()));
        assertEquals(3, c.services(self).size(), "you yourself");
        assertEquals(List.of(), c.services(UUID.randomUUID()));
        assertEquals(c.services(both.id()), c.nearby().getFirst().services());
        config.block(both.id(), "Both");
        assertEquals(List.of(), c.services(both.id()), "blocked players show nothing");
    }

    @Test void theChosenServiceComesFirst() {
        config.service = VoiceConfig.Service.LABY;
        var c = everywhere();
        ticks(VoiceClient.CONNECT_DELAY_TICKS);
        assertEquals(VoiceConfig.Service.LABY, c.connectedServices().getFirst());
        config.allServices = false;
        c.tick();
        assertEquals(List.of(VoiceConfig.Service.LABY), c.connectedServices());
        assertTrue(simple.closed && plasmoVoice.closed);
    }

    @Test void simpleVoiceChatChosenOnAServerWithoutItStillWorks() {
        config.service = VoiceConfig.Service.SIMPLE_VOICE_CHAT; config.enabled = true; inWorld();
        client();
        ticks(VoiceClient.CONNECT_DELAY_TICKS);
        assertTrue(client.status().startsWith("Dieser Server hat kein Simple Voice Chat"), client.status());
        client.useConnection(VoiceConfig.Service.LABY, laby);
        client.keys(() -> true, () -> false);
        client.tick(); client.microphone(new byte[] {1});
        assertTrue(client.connected());
        assertEquals("Laby Voice", client.serviceName());
        assertEquals(1, laby.sent.size());
        // the server announces it later (or a proxy moves you to a server with it)
        platform.serverChannels.add("voicechat:request_secret");
        ticks(20);
        assertEquals(List.of("voicechat:request_secret"), platform.sent);
    }

    @Test void aLostConnectionIsOpenedAgainAfterAPause() {
        everywhere();
        ticks(VoiceClient.CONNECT_DELAY_TICKS);
        platform.sent.clear();
        simple.ended = true;
        ticks(100);
        assertTrue(simple.closed);
        assertEquals(List.of(), platform.sent.stream().filter(id -> id.equals("voicechat:request_secret")).toList(), "not at once");
        ticks(2);
        assertEquals(List.of("voicechat:request_secret"), platform.sent.stream().filter(id -> id.equals("voicechat:request_secret")).toList());
        assertTrue(client.connected(), "the others go on meanwhile");
    }

    private long requests() { return platform.sent.stream().filter(id -> id.equals("voicechat:request_secret")).count(); }

    @Test void anotherServerBehindTheSameAddressIsAskedForItsKeyAtOnce() throws Exception {
        platform.serverChannels.add("voicechat:request_secret");
        config.enabled = true; config.allServices = false; config.service = VoiceConfig.Service.SIMPLE_VOICE_CHAT; inWorld();
        platform.server = Optional.of(new VoicePlatform.Server("play.example.net", "127.0.0.1"));
        client();
        ticks(VoiceClient.CONNECT_DELAY_TICKS);
        try (var first = new java.net.DatagramSocket(0, java.net.InetAddress.getLoopbackAddress());
             var second = new java.net.DatagramSocket(0, java.net.InetAddress.getLoopbackAddress())) {
            second.setSoTimeout(5000);
            secret(first.getLocalPort(), 1, self);
            platform.sent.clear();
            client.worldChanged();
            ticks(VoiceClient.CONNECT_DELAY_TICKS - 1);
            assertEquals(0, requests(), "its channels are not known yet");
            ticks(200);
            assertEquals(1, requests(), "once per change");
            secret(second.getLocalPort(), 2, self);
            var packet = new java.net.DatagramPacket(new byte[2048], 2048);
            second.receive(packet);
            assertTrue(packet.getLength() > 0, "talks to the voice server of the new one");
        }
    }

    @Test void aFailureOnTheOldServerDoesNotDelayTheNewOne() {
        everywhere();
        ticks(VoiceClient.CONNECT_DELAY_TICKS);
        simple.ended = true;
        client.tick();
        platform.sent.clear();
        client.worldChanged();
        ticks(VoiceClient.CONNECT_DELAY_TICKS + 1);
        assertEquals(1, requests(), "without the pause of five seconds");
        assertTrue(client.connected(), "the others go on");
    }

    @Test void keyActionsSaveAndNotifyListeners() {
        client();
        int[] calls = {0};
        client.onChange(() -> calls[0]++);
        client.toggleMute();
        client.toggleOutputMute();
        client.toggleHud();
        assertTrue(config.muted); assertTrue(config.outputMuted); assertFalse(config.showHud);
        assertEquals(3, calls[0]);
        var stored = VoiceConfig.load(directory.resolve("lumoravoice.json"));
        assertTrue(stored.muted && stored.outputMuted && !stored.showHud);
    }
}
