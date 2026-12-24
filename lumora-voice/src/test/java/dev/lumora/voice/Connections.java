package dev.lumora.voice;

import dev.lumora.voice.platform.VoiceText;
import dev.lumora.voice.plasmo.*;
import dev.lumora.voice.protocol.*;
import dev.lumora.voice.svc.*;
import java.io.*;
import java.lang.reflect.Field;
import java.net.*;
import java.util.*;
import javax.crypto.spec.SecretKeySpec;

/**
 * Test helper: connects a client to voice services without a server, also for tests in other packages. The server voice
 * chats with groups are real connections that count as connected; what they send ends in a local socket nobody reads.
 */
public final class Connections implements AutoCloseable {
    /** A connected service with a scripted player list. */
    public static final class Fake implements VoiceService {
        public final Set<UUID> players = new HashSet<>();
        public VoiceChannels channels;
        public boolean connected = true, muted;
        @Override public String name() { return "fake"; }
        @Override public boolean connected() { return connected; }
        @Override public boolean serverMuted() { return muted; }
        @Override public void audio(byte[] opus) {}
        @Override public void silenceAudio() {}
        @Override public boolean participant(UUID id) { return players.contains(id); }
        @Override public VoiceChannels channels() { return channels; }
        @Override public void close() { connected = false; }
    }

    private final VoiceClient client;
    private final UUID self;
    private final DatagramSocket sink;

    public Connections(VoiceClient client, UUID self) throws IOException {
        this.client = client; this.self = self;
        sink = new DatagramSocket(0, InetAddress.getLoopbackAddress());
    }

    public Fake fake(VoiceConfig.Service service, UUID... players) {
        var fake = new Fake(); fake.players.addAll(List.of(players));
        client.useConnection(service, fake);
        return fake;
    }

    /** Laby Voice with the proximity channel and {@code names} as further channels (ids: {@link #id}). */
    public Fake laby(String... names) throws IOException {
        var laby = fake(VoiceConfig.Service.LABY);
        laby.channels = new VoiceChannels(self);
        receive(laby, VoicePackets.CHANNEL_SHOW, out -> {
            out.writeShort(names.length);
            for (String name : names) { VoiceProtocol.uuid(out, id(name)); VoiceChannels.properties(out, Map.of("name", name)); }
        });
        return laby;
    }

    /** {@code player} is in this Laby channel now. */
    public void labySwitch(Fake laby, UUID player, String name, UUID channel) throws IOException {
        receive(laby, VoicePackets.USER_SWITCH, out -> {
            VoiceProtocol.uuid(out, player); VoiceProtocol.uuid(out, VoiceChannels.PROXIMITY); VoiceProtocol.uuid(out, channel);
            VoiceChannels.properties(out, Map.of("name", name));
        });
    }

    /** Simple Voice Chat with these groups. */
    public SimpleVoiceConnection simple(String... names) {
        for (String name : names) ((SvcGroups) read(client, "svcGroups")).add(new SvcGroups.Group(id(name), name, false, false, false, SvcGroups.Type.NORMAL));
        var net = new SimpleVoiceConnection(new SimpleVoiceConnection.Init("127.0.0.1", sink.getLocalPort(), self, new byte[16], 48, 60_000, true), svcStates(), status -> { }, (id, sequence, opus) -> { });
        write(net, "connected", true);
        client.useConnection(VoiceConfig.Service.SIMPLE_VOICE_CHAT, net);
        return net;
    }

    /** {@code player} is in this Simple Voice Chat group now ({@code null}: in none). */
    public void simpleState(UUID player, String name, UUID group) { svcStates().put(player, new SimpleVoiceConnection.State(player, name, false, false, group)); }

    @SuppressWarnings("unchecked")
    private Map<UUID, SimpleVoiceConnection.State> svcStates() { return (Map<UUID, SimpleVoiceConnection.State>) read(client, "svcStates"); }

    /** Plasmo Voice with these groups. */
    public PlasmoVoiceConnection plasmo(String... names) throws Exception {
        var groups = (PlasmoGroups) read(client, "plasmoGroups");
        write(groups, "ready", true);
        write(groups, "groups", Arrays.stream(names).map(name -> new PlasmoGroups.Group(id(name), name, false, 1, 1, "JOINABLE")).toList());
        var net = new PlasmoVoiceConnection("127.0.0.1", sink.getLocalPort(), new UUID(3, 3), self, PlasmoVoiceProtocol.rsaKeyPair(), (VoiceText status) -> { }, (id, sequence, opus) -> { });
        write(net, "key", new SecretKeySpec(new byte[16], "AES"));
        write(net, "udpConnected", true);
        client.useConnection(VoiceConfig.Service.PLASMO_VOICE, net);
        return net;
    }

    /** The id of the group or channel with this name. */
    public static UUID id(String name) { return UUID.nameUUIDFromBytes(name.getBytes()); }

    @Override public void close() { sink.close(); }

    @FunctionalInterface private interface Body { void write(DataOutputStream out) throws IOException; }

    private static void receive(Fake laby, int packet, Body body) throws IOException {
        var bytes = new ByteArrayOutputStream(); body.write(new DataOutputStream(bytes));
        laby.channels.receive(packet, new DataInputStream(new ByteArrayInputStream(bytes.toByteArray())));
    }

    private static Field field(Object owner, String name) throws NoSuchFieldException { var field = owner.getClass().getDeclaredField(name); field.setAccessible(true); return field; }

    private static Object read(Object owner, String name) {
        try { return field(owner, name).get(owner); } catch (ReflectiveOperationException renamed) { throw new AssertionError(renamed); }
    }

    private static void write(Object owner, String name, Object value) {
        try { field(owner, name).set(owner, value); } catch (ReflectiveOperationException renamed) { throw new AssertionError(renamed); }
    }
}
