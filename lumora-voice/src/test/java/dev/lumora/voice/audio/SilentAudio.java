package dev.lumora.voice.audio;

import dev.lumora.voice.VoiceConfig;
import java.util.Arrays;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** Test helper: a real {@link VoiceAudio} without real devices (no microphone, no speaker). */
public final class SilentAudio {
    private SilentAudio() {}

    /** The devices never open. */
    public static VoiceAudio create(VoiceConfig config) { return create(config, problem -> {}, () -> false); }

    /** The microphone opens (and is silent) while {@code microphone} says so; there is never a speaker. */
    public static VoiceAudio create(VoiceConfig config, Consumer<VoiceAudio.Problem> problems, BooleanSupplier microphone) {
        return new VoiceAudio(config.audioSettings(), bytes -> {}, problems, new VoiceAudio.Devices() {
            public AudioDevices.Input input(AudioBackend backend, String id) {
                if (!microphone.getAsBoolean()) throw new IllegalStateException("no microphone in this test");
                return new Input();
            }
            public AudioDevices.Output output(AudioBackend backend, String id) { throw new IllegalStateException("tests never open a speaker"); }
        });
    }

    private static final class Input implements AudioDevices.Input {
        private volatile boolean open = true;
        public int read(byte[] bytes, int offset, int length) {
            try { Thread.sleep(5); } catch (InterruptedException stop) { return 0; }
            if (!open) return 0;
            Arrays.fill(bytes, offset, offset + length, (byte) 0);
            return length;
        }
        public boolean isOpen() { return open; }
        public void cancel() { open = false; }
        public void close() { open = false; }
    }
}
