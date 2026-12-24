package dev.lumora.voice.protocol;

import dev.lumora.voice.VoiceConfig.Service;
import java.util.*;
import org.junit.jupiter.api.Test;
import static dev.lumora.voice.VoiceConfig.Service.*;
import static org.junit.jupiter.api.Assertions.*;

class SpeakerStreamsTest {
    private static final long MS = 1_000_000L;
    private final UUID id = new UUID(1, 1);
    private final List<String> played = new ArrayList<>();
    private final List<Long> numbers = new ArrayList<>();
    private final SpeakerStreams streams = new SpeakerStreams((who, number, opus) -> { played.add(new String(opus)); numbers.add(number); });
    private long now = System.nanoTime();

    private void route(List<Service> audible, Service... present) { streams.routes(Map.of(id, new SpeakerStreams.Route(audible, Set.of(present)))); }

    private void packet(Service service, long sequence, String data) { streams.receive(service, id, sequence, data.getBytes(), now); }

    @Test void somebodyInTwoServicesIsPlayedOnce() {
        route(List.of(SIMPLE_VOICE_CHAT, LABY), SIMPLE_VOICE_CHAT, LABY);
        for (int i = 0; i < 50; i++) { packet(LABY, 900 + i, "l"); packet(SIMPLE_VOICE_CHAT, i, "s"); now += 20 * MS; }
        assertEquals(Collections.nCopies(50, "s"), played);
        for (int i = 1; i < numbers.size(); i++) assertEquals(numbers.get(i - 1) + 1, numbers.get(i));
    }

    @Test void theOtherServiceTakesOverWhenTheBetterOneIsSilent() {
        route(List.of(SIMPLE_VOICE_CHAT, LABY), SIMPLE_VOICE_CHAT, LABY);
        for (int i = 0; i < 10; i++) { packet(SIMPLE_VOICE_CHAT, i, "s"); packet(LABY, i, "l"); now += 20 * MS; }
        for (int i = 10; i < 60; i++) { packet(LABY, i, "l"); now += 20 * MS; }
        assertEquals("s".repeat(10), String.join("", played).substring(0, 10));
        assertEquals("l", played.getLast());
        assertTrue(played.size() > 10 + 14, "at most 0.7 s missing: " + played.size());
        long jump = numbers.get(10) - numbers.get(9);
        assertTrue(jump > 4, "a new sentence for the playback: " + jump);
        packet(SIMPLE_VOICE_CHAT, 60, "s");
        assertEquals("s", played.getLast(), "the better one is back");
        packet(LABY, 60, "l");
        assertEquals("s", played.getLast());
    }

    @Test void alternatingLesserServicesDoNotKeepASpeakerSilent() {
        route(List.of(SIMPLE_VOICE_CHAT, PLASMO_VOICE, LABY), SIMPLE_VOICE_CHAT, PLASMO_VOICE, LABY);
        for (int i = 0; i < 100; i++) { packet(LABY, i, "l"); packet(PLASMO_VOICE, i, "p"); now += 20 * MS; }
        assertTrue(played.size() > 80, "played: " + played.size());
        assertEquals("p", played.getLast(), "the better one of those that talk");
    }

    @Test void withoutABetterServiceNothingIsDelayed() {
        route(List.of(SIMPLE_VOICE_CHAT, LABY), LABY);
        packet(LABY, 5, "l");
        assertEquals(List.of("l"), played);
        assertEquals(LABY, streams.current(id));
    }

    @Test void inaudibleServicesAndUnknownPlayersAreDropped() {
        packet(LABY, 1, "l");
        route(List.of(SIMPLE_VOICE_CHAT), SIMPLE_VOICE_CHAT, LABY);
        packet(LABY, 1, "l");
        assertEquals(List.of(), played);
        packet(SIMPLE_VOICE_CHAT, 1, "s");
        assertEquals(List.of("s"), played);
    }

    @Test void aSenderThatCountsFromTheStartAgainIsStillHeard() {
        route(List.of(LABY), LABY);
        for (int i = 500; i < 510; i++) { packet(LABY, i, "a"); now += 20 * MS; }
        now += 1000 * MS;
        packet(LABY, 0, "b"); packet(LABY, 1, "b");
        assertEquals("b", played.getLast());
        assertTrue(numbers.get(10) > numbers.get(9));
        assertEquals(numbers.get(10) + 1, numbers.get(11));
    }

    @Test void latePacketsKeepTheirPlace() {
        route(List.of(LABY), LABY);
        packet(LABY, 10, "a"); packet(LABY, 12, "c"); packet(LABY, 11, "b");
        assertEquals(numbers.get(0) + 2, numbers.get(1));
        assertEquals(numbers.get(0) + 1, numbers.get(2));
    }
}
