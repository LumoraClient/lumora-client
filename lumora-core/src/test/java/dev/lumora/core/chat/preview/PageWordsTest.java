package dev.lumora.core.chat.preview;

import org.junit.jupiter.api.Test;

import java.net.URI;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** For which links a card is offered. */
class PageWordsTest {
    @Test
    void theFirstLinkOfATextCounts() {
        assertEquals("https://example.com/a?b=c", PageWords.address("Look: https://example.com/a?b=c, or https://other.com").toString());
        assertEquals("https://example.com/", PageWords.address("(https://example.com)").toString());
        assertEquals("https://example.com/%C3%BC", PageWords.address("https://example.com/ü").toString());
    }

    @Test
    void onlyAddressesOfTheWeb() {
        for (String s : List.of("", "no link", "http://example.com", "https://localhost/a", "https://user@example.com/", "https://example.com:8443/",
                "ftp://example.com", "https://", "https://example.com/" + "a".repeat(1000))) {
            assertNull(PageWords.address(s), s);
        }
    }

    @Test
    void aPageDescribesItself() {
        PageImage.Found f = PageImage.find("<title>T</title><meta name=\"description\" content=\"plain\">"
                + "<meta property=\"og:description\" content=\"A &amp; B\">", URI.create("https://example.com/"));
        assertEquals("T", f.title());
        assertEquals("A & B", f.description());
    }
}
