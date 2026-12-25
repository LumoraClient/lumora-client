package dev.lumora.core.chat.history;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.lumora.core.io.AtomicFiles;
import dev.lumora.core.io.Json;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * One saved chat: a text file with one JSON object per line, newest last, so a message is saved by adding a line. A
 * repeated message ("(2)") names the line it replaces. Broken lines (a crash while writing) are skipped.
 */
public final class HistoryFile {
    /** Longest JSON of one message; longer ones are saved as plain text. */
    static final int MAX_JSON = 32 * 1024;
    /** Largest file {@link #write} makes: of very long messages only the newest are kept. */
    static final long MAX_WRITTEN = 64L * 1024 * 1024;
    /** A file larger than this is not read. */
    static final long MAX_BYTES = 256L * 1024 * 1024;

    public enum Kind { MESSAGE, SESSION, CLEAR }

    /**
     * @param id       increasing number, the same as the entry's in the chat windows
     * @param replaces id of the line this one takes the place of, 0 for none
     * @param time     when it came in (milliseconds)
     * @param sender   who wrote it, or null
     * @param plain    the message as plain text
     * @param json     Minecraft's message as Minecraft's own JSON, or null
     * @param count    how often it came in a row
     */
    public record Line(Kind kind, long id, long replaces, long time, String sender, String plain, String json, int count) {
        public static Line session(long id, long time) {
            return new Line(Kind.SESSION, id, 0, time, null, "", null, 1);
        }

        public static Line clear(long id, long time) {
            return new Line(Kind.CLEAR, id, 0, time, null, "", null, 1);
        }
    }

    private HistoryFile() {
    }

    static String encode(Line l) {
        JsonObject o = new JsonObject();
        if (l.kind() != Kind.MESSAGE) {
            o.addProperty("k", l.kind() == Kind.SESSION ? "session" : "clear");
        }
        o.addProperty("i", l.id());
        if (l.replaces() > 0) {
            o.addProperty("x", l.replaces());
        }
        o.addProperty("t", l.time());
        if (l.kind() == Kind.MESSAGE) {
            if (l.count() > 1) {
                o.addProperty("c", l.count());
            }
            if (l.sender() != null) {
                o.addProperty("s", l.sender());
            }
            o.addProperty("p", l.plain());
            if (l.json() != null && l.json().length() <= MAX_JSON) {
                o.addProperty("j", l.json());
            }
        }
        return o.toString();
    }

    /** The line, or null if it is broken or the header. */
    static Line decode(String text) {
        try {
            JsonElement e = text.isBlank() ? null : Json.parse(text);
            if (!(e instanceof JsonObject o) || !o.has("i") || !o.has("t")) {
                return null;
            }
            String k = o.has("k") ? o.get("k").getAsString() : "";
            Kind kind = k.equals("session") ? Kind.SESSION : k.equals("clear") ? Kind.CLEAR : k.isEmpty() ? Kind.MESSAGE : null;
            if (kind == null) {
                return null;
            }
            return new Line(kind, o.get("i").getAsLong(), o.has("x") ? o.get("x").getAsLong() : 0, o.get("t").getAsLong(),
                    o.has("s") ? o.get("s").getAsString() : null, o.has("p") ? o.get("p").getAsString() : "",
                    o.has("j") ? o.get("j").getAsString() : null, o.has("c") ? Math.max(1, o.get("c").getAsInt()) : 1);
        } catch (RuntimeException broken) {
            return null;
        }
    }

    static String header(String server) {
        JsonObject o = new JsonObject();
        o.addProperty("lumora-chat", 1);
        o.addProperty("server", server);
        return o.toString();
    }

    /** The newest {@code limit} messages (with the session lines between them), oldest first; empty if there is no file. */
    public static List<Line> read(Path file, int limit) throws IOException {
        if (!Files.isRegularFile(file)) {
            return new ArrayList<>();
        }
        if (Files.size(file) > MAX_BYTES) {
            throw new IOException(file.getFileName() + " is too large");
        }
        Map<Long, Line> lines = new LinkedHashMap<>();
        // broken bytes become a replacement character instead of an error
        try (BufferedReader r = new BufferedReader(new InputStreamReader(Files.newInputStream(file), StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPLACE).onUnmappableCharacter(CodingErrorAction.REPLACE)))) {
            String s;
            while ((s = r.readLine()) != null) {
                Line l = decode(s);
                if (l == null) {
                    continue;
                }
                if (l.kind() == Kind.CLEAR) {
                    lines.clear();
                    continue;
                }
                if (l.replaces() > 0) {
                    lines.remove(l.replaces());
                }
                lines.put(l.id(), l);
            }
        }
        List<Line> all = new ArrayList<>(lines.values());
        int messages = 0;
        int from = all.size();
        while (from > 0 && messages < limit) {
            if (all.get(--from).kind() == Kind.MESSAGE) {
                messages++;
            }
        }
        List<Line> out = new ArrayList<>();
        for (Line l : all.subList(from, all.size())) {
            if (l.kind() == Kind.SESSION && !out.isEmpty() && out.get(out.size() - 1).kind() == Kind.SESSION) {
                out.remove(out.size() - 1); // a session without a message
            }
            out.add(l);
        }
        return out;
    }

    /** Writes the file new with exactly these lines. */
    static void write(Path file, String server, List<Line> lines) throws IOException {
        List<String> encoded = new ArrayList<>();
        long size = 0;
        for (int i = lines.size() - 1; i >= 0; i--) {
            String s = encode(lines.get(i));
            size += s.length() + 1;
            if (size > MAX_WRITTEN) {
                break;
            }
            encoded.add(s);
        }
        StringBuilder b = new StringBuilder(header(server)).append('\n');
        for (int i = encoded.size() - 1; i >= 0; i--) {
            b.append(encoded.get(i)).append('\n');
        }
        // half characters (a cut emoji) become a question mark instead of an error
        AtomicFiles.write(file, new String(b.toString().getBytes(StandardCharsets.UTF_8), StandardCharsets.UTF_8));
    }
}
