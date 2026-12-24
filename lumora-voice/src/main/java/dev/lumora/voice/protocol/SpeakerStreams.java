package dev.lumora.voice.protocol;

import dev.lumora.voice.VoiceConfig.Service;
import java.util.*;

/**
 * Makes one stream per speaker out of several voice services. Somebody who talks in more than one of them arrives
 * several times; only one copy is played: the best service the speaker is audible in, another one as soon as that one is
 * silent. Every service counts its packets on its own, so the numbers are translated into one rising sequence.
 */
public final class SpeakerStreams {
    /**
     * How a player can be heard right now.
     *
     * @param audible services in which the player is within earshot (or in your group), best first
     * @param present services the player is connected to
     */
    public record Route(List<Service> audible, Set<Service> present) {}

    /** A pause this long ends a sentence: the next packet may come from another service. */
    static final long PAUSE_NANOS = 400_000_000L;
    /** The better service gets this much time to deliver a sentence before the copy of a lesser one is played. */
    static final long HOLD_NANOS = 300_000_000L;
    /** Longer than any gap the playback fills up, so it starts a new sentence instead of inventing sound. */
    static final long JUMP = 100;
    private static final long RESTART_NANOS = 200_000_000L, FORGET_NANOS = 60_000_000_000L;
    /** A number this far behind after a pause is a sender that counts from the start again, not a late packet. */
    private static final long RESTART_DISTANCE = 32;

    private static final class Stream {
        Service service;
        /** Added to the numbers of {@link #service}. */
        long offset;
        long lastIn, lastOut, last;
        /** Since when, and when last, services other than {@link #service} had packets without a pause. */
        long waitingSince, waitingLast;
    }

    private final LabyVoiceConnection.AudioReceiver output;
    private final Map<UUID, Stream> streams = new HashMap<>();
    private volatile Map<UUID, Route> routes = Map.of();

    public SpeakerStreams(LabyVoiceConnection.AudioReceiver output) { this.output = output; }

    /** Who can be heard through what; players without a route are not played. */
    public void routes(Map<UUID, Route> value) {
        routes = Map.copyOf(value);
        long now = System.nanoTime();
        // the playback forgets a speaker much earlier, so a new count from the start fits
        synchronized (streams) { streams.values().removeIf(s -> now - Math.max(s.last, s.waitingLast) > FORGET_NANOS); }
    }

    /** The service {@code id} is heard through right now, or {@code null} while silent. */
    public Service current(UUID id) {
        synchronized (streams) {
            var stream = streams.get(id);
            return stream == null || stream.service == null || System.nanoTime() - stream.last > PAUSE_NANOS ? null : stream.service;
        }
    }

    /** A packet of {@code service} (network threads). */
    public void receive(Service service, UUID id, long sequence, byte[] opus) { receive(service, id, sequence, opus, System.nanoTime()); }

    void receive(Service service, UUID id, long sequence, byte[] opus, long now) {
        var route = routes.get(id);
        int rank = route == null ? -1 : route.audible().indexOf(service);
        if (rank < 0) return;
        long number;
        synchronized (streams) {
            var stream = streams.get(id);
            if (stream == null) { stream = new Stream(); stream.last = stream.waitingLast = stream.waitingSince = now; streams.put(id, stream); }
            if (stream.service != service) {
                if (!takesOver(stream, service, rank, route, now)) return;
                start(stream, service, sequence);
            } else if (now - stream.last > RESTART_NANOS && (sequence == 0 || sequence + RESTART_DISTANCE < stream.lastIn)) {
                start(stream, service, sequence);
            }
            number = sequence + stream.offset;
            stream.last = now;
            stream.lastIn = Math.max(stream.lastIn, sequence);
            stream.lastOut = Math.max(stream.lastOut, number);
        }
        output.receive(id, number, opus);
    }

    private static boolean takesOver(Stream stream, Service service, int rank, Route route, long now) {
        if (now - stream.waitingLast > PAUSE_NANOS) stream.waitingSince = now;
        stream.waitingLast = now;
        int current = stream.service == null ? -1 : route.audible().indexOf(stream.service);
        if (current >= 0 && now - stream.last <= PAUSE_NANOS) return rank < current;
        // the last sentence came from a lesser service: nothing to wait for
        if (current > rank) return true;
        boolean betterPresent = route.audible().subList(0, rank).stream().anyMatch(route.present()::contains);
        return !betterPresent || now - stream.waitingSince >= HOLD_NANOS;
    }

    private static void start(Stream stream, Service service, long sequence) {
        stream.service = service;
        stream.offset = stream.lastOut + JUMP - sequence;
        stream.lastIn = sequence;
    }
}
