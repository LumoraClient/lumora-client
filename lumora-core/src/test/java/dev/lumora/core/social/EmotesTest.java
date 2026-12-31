package dev.lumora.core.social;

import dev.lumora.core.FakeGraphics;
import dev.lumora.core.chat.emoji.EmojiRegistry;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/** Emotes in a message of an encrypted chat. */
class EmotesTest {
    private final FakeGraphics g = new FakeGraphics();
    private final EmojiRegistry r = EmojiRegistry.load();

    EmotesTest() throws IOException {
    }

    private List<String> parts(String text) {
        List<Emotes.Piece> out = new ArrayList<>();
        Emotes.split(g, r, 0, text, out);
        return out.stream().map(p -> p.text() == null ? "<" + p.emote() + ">" : p.text()).toList();
    }

    @Test
    void namesBecomePictures() {
        assertEquals(List.of("Hi ", "<lumi>", " and ", "<tada>"), parts("Hi :lumi: and :tada:"));
        assertEquals(List.of("<lumi>", "<lumi_gg>", "!"), parts(":lumi::lumi_gg:!"));
        assertEquals(List.of("at 12:30", "<lumi>"), parts("at 12:30:lumi:"), "a colon can belong to the next name");
    }

    @Test
    void everythingElseStaysAText() {
        for (String s : List.of("", ":", "::", "12:30", ":no_such_emote:", "a: b: c", ":lumi")) {
            assertEquals(List.of(), parts(s), s);
            assertEquals(g.textWidth(s), Emotes.width(g, r, s), s);
        }
        assertFalse(Emotes.split(g, null, 0, ":lumi:", new ArrayList<>()), "still being loaded");
        assertEquals(g.textWidth("Hi ") + Emotes.ADVANCE, Emotes.width(g, r, "Hi :lumi:"));
    }
}
