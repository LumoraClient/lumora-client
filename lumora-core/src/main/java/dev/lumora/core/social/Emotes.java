package dev.lumora.core.social;

import dev.lumora.api.render.HudGraphics;
import dev.lumora.core.chat.emoji.EmojiRegistry;

import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Emotes in a text, written {@code :name:}, as pictures. A name this version does not know stays as it is written. */
final class Emotes {
    private static final Pattern NAME = Pattern.compile(":([a-z0-9_+-]{1,40}):");
    /** Of one picture and the room behind it. */
    static final int SIZE = 9, ADVANCE = 10;

    /** A part of a line: a text or an emote, the other one is null. */
    record Piece(int line, int x, String text, String emote) {
    }

    private Emotes() {
    }

    private static boolean next(Matcher m, int from, EmojiRegistry r) {
        for (int at = from; m.find(at); at = m.end() - 1) { // its last colon can be the first one of the next name
            if (r.byName(m.group(1)) != null) {
                return true;
            }
        }
        return false;
    }

    /**
     * Puts the parts of a line with emotes into {@code out}.
     *
     * @param r null as long as the emotes are being loaded
     * @return false if there is none in it
     */
    static boolean split(HudGraphics g, EmojiRegistry r, int line, String text, List<Piece> out) {
        int first = text.indexOf(':');
        if (r == null || first < 0 || text.indexOf(':', first + 1) < 0) {
            return false;
        }
        Matcher m = NAME.matcher(text);
        int done = 0;
        int x = 0;
        while (next(m, done, r)) {
            if (m.start() > done) {
                String before = text.substring(done, m.start());
                out.add(new Piece(line, x, before, null));
                x += g.textWidth(before);
            }
            out.add(new Piece(line, x, null, m.group(1)));
            x += ADVANCE;
            done = m.end();
        }
        if (done > 0 && done < text.length()) {
            out.add(new Piece(line, x, text.substring(done), null));
        }
        return done > 0;
    }

    /** The width of a text with its emotes as pictures. */
    static int width(HudGraphics g, EmojiRegistry r, String text) {
        int first = text.indexOf(':');
        if (r == null || first < 0 || text.indexOf(':', first + 1) < 0) {
            return g.textWidth(text);
        }
        Matcher m = NAME.matcher(text);
        int done = 0;
        int x = 0;
        while (next(m, done, r)) {
            x += g.textWidth(text.substring(done, m.start())) + ADVANCE;
            done = m.end();
        }
        return x + g.textWidth(text.substring(done));
    }
}
