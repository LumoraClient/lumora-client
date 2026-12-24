package dev.lumora.core.social;

import dev.lumora.social.Rules;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Shared status lines: batched lookups, refresh, one lookup per addon at a time, forgetting, errors. */
class SharedStatusesTest {
    static final String A = "11111111111111111111111111111111";
    static final String B = "22222222222222222222222222222222";

    /** Records the lookups; each one is answered by hand. */
    static final class Recorder implements SharedStatuses.Lookup {
        final List<List<String>> asked = new ArrayList<>();
        final List<CompletableFuture<Map<String, String>>> answers = new ArrayList<>();

        @Override
        public CompletableFuture<Map<String, String>> ask(String key, List<String> uuids) {
            asked.add(List.copyOf(uuids));
            CompletableFuture<Map<String, String>> f = new CompletableFuture<>();
            answers.add(f);
            return f;
        }
    }

    @Test
    void asksInBatchesAndRefreshes() {
        SharedStatuses s = new SharedStatuses();
        Recorder r = new Recorder();
        assertEquals(Optional.empty(), s.get("spotify", A, 0), "unknown at first");
        s.get("spotify", B, 0);
        s.tick(r, 0);
        assertEquals(1, r.asked.size());
        assertTrue(r.asked.get(0).containsAll(List.of(A, B)), "one lookup for both");

        s.tick(r, 5_000);
        assertEquals(1, r.asked.size(), "no second lookup while one is open");
        r.answers.get(0).complete(Map.of(A, "♪ Song - Artist"));
        assertEquals(Optional.of("♪ Song - Artist"), s.get("spotify", A, 5_000));
        assertEquals(Optional.empty(), s.get("spotify", B, 5_000), "B shares nothing");

        s.tick(r, 6_000);
        assertEquals(1, r.asked.size(), "answers are fresh for a while");
        s.tick(r, SharedStatuses.REFRESH_MS + 1);
        assertEquals(2, r.asked.size(), "asked again after the refresh time");

        // a failed lookup keeps the old answer
        r.answers.get(1).completeExceptionally(new RuntimeException("offline"));
        assertEquals(Optional.of("♪ Song - Artist"), s.get("spotify", A, SharedStatuses.REFRESH_MS + 2));
    }

    @Test
    void everyPlayerOfABigServerGetsAnAnswer() {
        SharedStatuses s = new SharedStatuses();
        Recorder r = new Recorder();
        int players = 450; // five lookups, longer than an answer counts
        Map<String, Integer> asked = new HashMap<>();
        Map<String, Long> last = new HashMap<>();
        long longest = 0;
        for (int round = 0; round < 40; round++) {
            long now = round * SharedStatuses.BATCH_MS;
            for (int i = 0; i < players; i++) {
                s.get("spotify", String.format("%032x", i), now);
            }
            s.tick(r, now);
            assertEquals(round + 1, r.asked.size(), "always somebody to ask for");
            List<String> batch = r.asked.get(round);
            assertTrue(batch.size() <= Rules.STATUS_LOOKUP_MAX);
            Set<String> distinct = new HashSet<>(batch);
            assertEquals(batch.size(), distinct.size());
            for (String u : batch) {
                asked.merge(u, 1, Integer::sum);
                Long before = last.put(u, now);
                longest = Math.max(longest, before == null ? 0 : now - before);
            }
            r.answers.get(round).complete(Map.of());
            if (round == 4) {
                assertEquals(players, asked.size(), "everybody once before anybody twice needs the place");
            }
        }
        assertTrue(longest <= 5 * SharedStatuses.BATCH_MS, "nobody waits longer than one turn: " + longest);
    }

    @Test
    void newPlayersComeBeforeOldAnswers() {
        SharedStatuses s = new SharedStatuses();
        Recorder r = new Recorder();
        for (int i = 0; i < Rules.STATUS_LOOKUP_MAX; i++) {
            s.get("spotify", String.format("%032x", i), 0);
        }
        s.tick(r, 0);
        r.answers.get(0).complete(Map.of());
        long later = SharedStatuses.REFRESH_MS;
        for (int i = 0; i < Rules.STATUS_LOOKUP_MAX; i++) {
            s.get("spotify", String.format("%032x", i), later);
        }
        s.get("spotify", A, later);
        s.get("spotify", B, later);
        s.tick(r, later);
        assertEquals(List.of(A, B), r.asked.get(1).subList(0, 2).stream().sorted().toList());
        assertEquals(Rules.STATUS_LOOKUP_MAX, r.asked.get(1).size());
    }

    @Test
    void forgetsPlayersNobodyAsksFor() {
        SharedStatuses s = new SharedStatuses();
        Recorder r = new Recorder();
        s.get("spotify", A, 0);
        s.tick(r, 0);
        r.answers.get(0).complete(Map.of(A, "x"));
        s.get("other", B, 0);
        s.tick(r, SharedStatuses.FORGET_MS + SharedStatuses.REFRESH_MS);
        assertEquals(1, r.asked.size(), "A and B were forgotten, nothing to ask");
        assertEquals(Optional.empty(), s.get("spotify", A, SharedStatuses.FORGET_MS + SharedStatuses.REFRESH_MS + 1));
    }
}
