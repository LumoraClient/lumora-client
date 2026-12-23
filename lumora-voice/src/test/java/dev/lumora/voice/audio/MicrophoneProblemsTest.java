package dev.lumora.voice.audio;

import cn.enaium.rnnoise.NativeLoader;
import com.google.gson.Gson;
import dev.lumora.voice.VoiceConfig;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** Microphone problems that must not stop the capture: no RNNoise native, no microphone permission on macOS. */
class MicrophoneProblemsTest {
    private static final short[] SILENCE = new short[960], SOUND = new short[960];
    static { SOUND[500] = 1; }

    /** Checks frames until the first report; -1 without one in ten seconds. */
    private static int reportedAfter(SilentMicrophone silence) {
        for (int frame = 1; frame <= 500; frame++) if (silence.check(SILENCE)) return frame;
        return -1;
    }

    @Test void threeSecondsOfExactZerosAreReportedOnceOnMacOnly() {
        var silence = new SilentMicrophone(true);
        assertEquals(150, reportedAfter(silence), "3 s in frames of 20 ms");
        assertEquals(-1, reportedAfter(silence), "only once");
        silence.reset();
        assertEquals(150, reportedAfter(silence), "again after the devices were reopened");
        assertEquals(-1, reportedAfter(new SilentMicrophone(false)));
    }

    @Test void aMicrophoneThatEverDeliveredSoundIsNotReported() {
        var silence = new SilentMicrophone(true);
        for (int frame = 0; frame < 100; frame++) assertFalse(silence.check(SILENCE));
        assertFalse(silence.check(SOUND), "a single sample is enough");
        assertEquals(-1, reportedAfter(silence));
    }

    /** Input without waiting: zeros, from frame 200 on a tone. */
    private static final class Fake implements VoiceAudio.Devices {
        final AtomicInteger denoisers = new AtomicInteger();
        final boolean mac;
        Fake(boolean mac) { this.mac = mac; }
        @Override public AudioDevices.Input input(AudioBackend backend, String id) {
            return new AudioDevices.Input() {
                volatile boolean open = true; int frame;
                public int read(byte[] data, int offset, int length) {
                    if (!open) return 0;
                    try { Thread.sleep(1); } catch (InterruptedException stop) { return 0; }
                    Arrays.fill(data, offset, offset + length, (byte) 0);
                    if (frame++ >= 200) for (int i = 0; i < length / 2; i++) data[offset + 2 * i + 1] = (byte) (Math.sin(i * 2 * Math.PI * 200 / 48000) * 60);
                    return length;
                }
                public boolean isOpen() { return open; }
                public void cancel() { open = false; }
                public void close() { open = false; }
            };
        }
        @Override public AudioDevices.Output output(AudioBackend backend, String id) { throw new IllegalStateException("no speaker in tests"); }
        @Override public NoiseSuppression denoiser() { denoisers.incrementAndGet(); throw new UnsatisfiedLinkError("built for a newer macOS"); }
        @Override public boolean mac() { return mac; }
    }

    private static List<String> run(Fake devices, VoiceConfig config) throws Exception {
        var problems = new CopyOnWriteArrayList<VoiceAudio.Problem>(); var sent = new CountDownLatch(300);
        config.activation = VoiceConfig.Activation.CONTINUOUS;
        try (var audio = new VoiceAudio(config.audioSettings(), bytes -> sent.countDown(), problems::add, devices)) {
            audio.gate(true, false);
            assertTrue(sent.await(20, TimeUnit.SECONDS), "capture must go on, still missing " + sent.getCount() + " frames");
        }
        assertTrue(problems.stream().allMatch(VoiceAudio.Problem::notice), problems.toString());
        return problems.stream().map(VoiceAudio.Problem::key).toList();
    }

    @Test void captureGoesOnWithoutNoiseSuppression() throws Exception {
        var devices = new Fake(false); var config = new VoiceConfig();
        assertTrue(config.noiseSuppression, "on by default");
        assertEquals(List.of("lumoravoice.audio.no_noise_suppression"), run(devices, config));
        assertEquals(1, devices.denoisers.get(), "not tried again for every frame");
    }

    @Test void captureGoesOnWithoutPermissionAndRecovers() throws Exception {
        var config = new VoiceConfig(); config.noiseSuppression = false;
        assertEquals(List.of("lumoravoice.audio.no_access"), run(new Fake(true), config));
        assertEquals(List.of(), run(new Fake(false), config), "other systems stay as they are");
    }

    @Test void everyProblemHasGermanAndEnglishTexts() throws Exception {
        for (String language : List.of("de_de", "en_us")) try (var in = getClass().getResourceAsStream("/assets/lumoravoice/lang/" + language + ".json")) {
            Map<?, ?> lang = new Gson().fromJson(new InputStreamReader(in, StandardCharsets.UTF_8), Map.class);
            for (String problem : List.of("no_access", "no_noise_suppression", "no_microphone", "no_output", "no_encoder")) for (String key : List.of(problem, problem + ".title"))
                assertTrue(lang.containsKey("lumoravoice.audio." + key), language + ": " + key);
        }
    }

    /** The natives lie where the library looks them up (its own private lookup, with the system properties of each platform). */
    @Test void rnnoiseNativesAreFoundOnEverySupportedPlatform() throws Exception {
        String os = System.getProperty("os.name"), arch = System.getProperty("os.arch");
        try {
            assertNative("Windows 11", "amd64", "windows-x86_64/rnnoise_jni.dll", new byte[]{'M', 'Z'});
            assertNative("Mac OS X", "aarch64", "darwin-aarch64/librnnoise_jni.dylib", new byte[]{(byte) 0xCF, (byte) 0xFA, (byte) 0xED, (byte) 0xFE, 0x0C, 0, 0, 1});
            assertNative("Mac OS X", "x86_64", "darwin-x86_64/librnnoise_jni.dylib", new byte[]{(byte) 0xCF, (byte) 0xFA, (byte) 0xED, (byte) 0xFE, 0x07, 0, 0, 1});
        } finally { System.setProperty("os.name", os); System.setProperty("os.arch", arch); }
    }

    private static void assertNative(String os, String arch, String expected, byte[] magic) throws Exception {
        System.setProperty("os.name", os); System.setProperty("os.arch", arch);
        String classifier = lookup("detectClassifier"), prefix = classifier.startsWith("windows") ? "" : "lib";
        String name = classifier + "/" + prefix + "rnnoise_jni." + lookup("libExtension");
        assertEquals(expected, name);
        try (var in = NativeLoader.class.getResourceAsStream("/cn/enaium/rnnoise/native/" + name)) {
            assertNotNull(in, name);
            assertArrayEquals(magic, in.readNBytes(magic.length), name + ": file format and processor");
        }
    }

    private static String lookup(String method) throws Exception {
        var instance = NativeLoader.class.getField("INSTANCE").get(null);
        var lookup = NativeLoader.class.getDeclaredMethod(method); lookup.setAccessible(true);
        return (String) lookup.invoke(instance);
    }
}
