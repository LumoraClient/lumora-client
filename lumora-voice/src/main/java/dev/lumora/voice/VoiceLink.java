package dev.lumora.voice;

import dev.lumora.voice.platform.VoiceText;
import dev.lumora.voice.protocol.VoiceService;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * One voice service of the {@link VoiceClient}: its connection, its status text and when to try again. The client keeps
 * one link per service, so several can be connected at the same time. Client thread, except where noted.
 */
final class VoiceLink {
    /** Seconds before the next attempt after a failure; the last value repeats. */
    private static final int[] RETRY_SECONDS = {5, 10, 20, 40, 60, 120, 300};
    /** Connected this long: the next failure starts with the shortest wait again. */
    private static final int STABLE_TICKS = 600;

    final VoiceConfig.Service service;
    /** Read by other threads (name tags, audio). */
    private volatile VoiceService net;
    private volatile VoiceText status = VoiceText.NONE;
    private volatile long generation;
    /** Ticks until the next attempt; the server's answer to a request is waited for until {@link #answerTicks} is over. */
    private int waitTicks, answerTicks, failures, connectedTicks;
    private boolean announced;

    VoiceLink(VoiceConfig.Service service) { this.service = service; }

    VoiceService net() { return net; }

    boolean connected() { var current = net; return current != null && current.connected(); }

    /** The connection if it is ready to talk, else {@code null}. */
    VoiceService live() { var current = net; return current != null && current.connected() ? current : null; }

    VoiceText status() { return status; }

    void status(VoiceText value) { status = value; }

    /** Replaces the connection; {@code open} gets the status receiver, which is ignored once this connection is replaced. */
    void open(Function<Consumer<VoiceText>, VoiceService> open) {
        drop();
        long session = generation;
        net = open.apply(message -> { if (session == generation) status = message; });
    }

    /** Tests: use this connection. */
    void use(VoiceService value) { net = value; }

    /** Asked the server through its plugin channel; without an answer within {@code ticks} the link fails with {@link #tend}. */
    void awaitAnswer(int ticks) { answerTicks = ticks; }

    /** Nothing to do right now (service not offered, no account): look again after {@code ticks}. */
    void lookAgain(int ticks) { waitTicks = ticks; }

    /**
     * Once per tick while the service is wanted; {@code true} when it should be started now. A connection that ended is
     * dropped and started again after a growing pause; its status stays visible until then.
     */
    boolean tend(VoiceText noAnswer) {
        var current = net;
        if (current != null && !current.ended()) {
            if (current.connected() && ++connectedTicks >= STABLE_TICKS) failures = 0;
            return false;
        }
        if (current != null) {
            drop();
            failed();
            return false;
        }
        if (answerTicks > 0) {
            if (--answerTicks == 0) { status = noAnswer; failed(); }
            return false;
        }
        return waitTicks <= 0 || --waitTicks <= 0;
    }

    /** Another server may have what the last one had not: the next {@link #tend} starts without the rest of the pause. */
    void retryNow() { if (net == null && answerTicks == 0) waitTicks = failures = 0; }

    private void failed() { waitTicks = RETRY_SECONDS[Math.min(failures++, RETRY_SECONDS.length - 1)] * 20; }

    /** Whether an earlier attempt failed. */
    boolean retrying() { return failures > 0; }

    /** {@code true} once per connection, when it is ready (to send the mute state). */
    boolean justConnected() {
        boolean connected = connected(), first = connected && !announced;
        announced = connected;
        return first;
    }

    private void drop() {
        var old = net;
        generation++; net = null; answerTicks = 0; connectedTicks = 0; announced = false;
        if (old != null) old.close();
    }

    /** Ends the connection and forgets earlier failures. */
    void close() {
        drop();
        waitTicks = failures = 0;
        status = VoiceText.NONE;
    }
}
