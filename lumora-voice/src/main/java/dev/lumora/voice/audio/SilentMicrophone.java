package dev.lumora.voice.audio;

/**
 * Recognizes a microphone macOS does not let the game use: there is no error, the line only delivers exact zeros. A real
 * microphone always has some noise. Counts over several openings (push-to-talk opens the line for each press) until the
 * first sound; reports once per {@link #reset()}. Does nothing on other systems.
 */
final class SilentMicrophone {
    static final int LIMIT_SAMPLES = 3 * 48000;
    private final boolean mac;
    private int silent;
    private boolean done;
    SilentMicrophone(boolean mac) { this.mac = mac; }
    /** Takes the next raw samples; {@code true} exactly once, when the first three seconds were all zero. */
    boolean check(short[] pcm) {
        if (!mac || done) return false;
        for (short sample : pcm) if (sample != 0) { done = true; return false; }
        silent += pcm.length;
        return done = silent >= LIMIT_SAMPLES;
    }
    /** The devices are opened anew: watch and report again. */
    void reset() { silent = 0; done = false; }
}
