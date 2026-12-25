package dev.lumora.core.chat.preview;

import dev.lumora.core.extras.ChatModule;

import java.util.List;
import java.util.function.ToIntFunction;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Finds a web link that is only text (many servers do not make links clickable) under the mouse. */
public final class LinkAt {
    private static final Pattern WORD = Pattern.compile("\\S+");

    private LinkAt() {
    }

    /**
     * @param line    plain text of one wrapped line
     * @param x       distance from the start of the line
     * @param width   width of a text
     * @param message the whole message: a link can go on in the next line
     * @return the whole link, or null
     */
    public static String find(String line, int x, ToIntFunction<String> width, String message) {
        if (line == null || line.isEmpty() || x < 0) {
            return null;
        }
        List<String> links = ChatModule.links(message, List.of());
        if (links.isEmpty()) {
            return null;
        }
        Matcher m = WORD.matcher(line);
        while (m.find()) {
            if (x < width.applyAsInt(line.substring(0, m.start())) || x >= width.applyAsInt(line.substring(0, m.end()))) {
                continue;
            }
            String word = m.group();
            for (String l : links) {
                if (word.contains(l) || word.length() >= 8 && l.contains(word) || m.end() == line.length() && start(word, l)) {
                    return l;
                }
            }
            return null;
        }
        return null;
    }

    /** Whether the end of {@code word} is the start of the link ("(https://a.de/x" at the end of a line). */
    private static boolean start(String word, String link) {
        int i = word.toLowerCase(java.util.Locale.ROOT).indexOf(link.toLowerCase(java.util.Locale.ROOT).startsWith("www.") ? "www." : "http");
        return i >= 0 && link.startsWith(word.substring(i));
    }
}
