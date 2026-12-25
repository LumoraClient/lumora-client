package dev.lumora.client.api;

import dev.lumora.core.chat.text.FuzzyMatch;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Tab completion of commands with gaps and typos (chat module). In 1.12.2 the server finds the names, and only those that
 * start with the typed word: when it finds none, it is asked once more without the word and its answer is matched loosely
 * ({@link FuzzyMatch}). Answers carry no text, they come in the order of the requests.
 */
public final class FuzzyCompletion {
    private static final int MAX = 30;
    /** A request without an answer after this time gets none any more. */
    private static final long TIMEOUT_MS = 10_000;
    private static final Pattern WORD = Pattern.compile("[\\p{L}\\p{N}_.:/+-]{2,}");

    /** @param word the typed word if this is the second question, null for Minecraft's own */
    private record Request(String typed, String word, long time) {
    }

    /**
     * What to do with an answer.
     *
     * @param ask     text to ask the server for now (Minecraft handles the answer itself), null for none
     * @param results the completions to use instead of the answer, empty for none
     */
    public record Answer(String ask, List<String> results) {
    }

    private final ArrayDeque<Request> open = new ArrayDeque<>();

    /** Minecraft asks the server for completions of {@code typed} (the text up to the cursor). */
    public void asked(String typed, long now) {
        add(typed, null, now);
    }

    private void add(String typed, String word, long now) {
        expire(now);
        open.add(new Request(typed, word, now));
    }

    private void expire(long now) {
        while (!open.isEmpty() && now - open.peek().time() > TIMEOUT_MS) {
            open.poll();
        }
    }

    /** Whether the second question for {@code typed} is still open (another Tab has to wait for it). */
    public boolean waiting(String typed, long now) {
        expire(now);
        return open.stream().anyMatch(r -> r.word() != null && r.typed().equals(typed));
    }

    /**
     * An answer of the server.
     *
     * @param typed   the text up to the cursor now
     * @param mayAsk  whether a second question is allowed
     * @return null if Minecraft handles it alone; with {@link Answer#ask} the question counts as sent
     */
    public Answer answered(String[] matches, String typed, boolean mayAsk, long now) {
        expire(now);
        Request r = open.poll();
        if (r == null) {
            return null;
        }
        if (r.word() != null) {
            return new Answer(null, r.typed().equals(typed) ? rank(r, matches) : List.of());
        }
        String word = mayAsk && matches.length == 0 && r.typed().equals(typed) ? word(typed) : null;
        if (word == null) {
            return null;
        }
        add(typed, word, now);
        return new Answer(typed.substring(0, typed.length() - word.length()), List.of());
    }

    /** The word to match loosely (a command name without its slash), null if there is none. */
    static String word(String typed) {
        if (!typed.startsWith("/")) {
            return null; // chat text: player names stay as they are
        }
        String word = typed.substring(Math.max(1, typed.lastIndexOf(' ') + 1));
        return WORD.matcher(word).matches() ? word : null;
    }

    private static List<String> rank(Request r, String[] matches) {
        boolean name = r.typed().indexOf(' ') < 0; // command names come with a slash
        List<String> all = new ArrayList<>();
        for (String m : matches) {
            all.add(name && m.startsWith("/") ? m.substring(1) : m);
        }
        List<String> ranked = FuzzyMatch.rank(r.word(), all, MAX);
        return name ? ranked.stream().map(m -> "/" + m).toList() : ranked;
    }
}
