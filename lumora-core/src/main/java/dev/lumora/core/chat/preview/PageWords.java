package dev.lumora.core.chat.preview;

import java.io.IOException;
import java.net.URI;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Title and description of a web page, for the card below a link in an encrypted message. Only the sender looks, and only
 * when asked to; every address passes {@link LinkGuard}, and everything on the way has to be https.
 */
public final class PageWords {
    /** Longest address of a card. */
    private static final int ADDRESS_MAX = 1000;
    private static final Pattern LINK = Pattern.compile("(?i)\\bhttps://[^\\s<>\"\\\\]+");
    private static final PreviewLoader LOADER = new PreviewLoader();

    /** @param title and description are empty if the page names none */
    public record Words(String title, String description) {
    }

    private PageWords() {
    }

    /** The first link in a text that a card can be made for, or null. */
    public static URI address(String text) {
        if (text.indexOf("://") < 0) {
            return null;
        }
        Matcher m = LINK.matcher(text);
        while (m.find()) {
            String s = m.group();
            int end = s.length();
            while (end > 0 && ".,;:!?)]}'*".indexOf(s.charAt(end - 1)) >= 0) {
                end--;
            }
            URI uri = LinkGuard.parse(s.substring(0, end));
            if (uri != null) {
                URI plain = URI.create(uri.toASCIIString());
                if (plain.toString().length() <= ADDRESS_MAX) {
                    return plain;
                }
            }
        }
        return null;
    }

    /** Asks the site; takes some seconds at most and does not belong on the render thread. */
    public static Words look(URI address) throws IOException, InterruptedException {
        PageImage.Found f = LOADER.page(address.toString());
        String title = f.title() == null ? "" : f.title();
        String description = f.description() == null ? "" : f.description();
        if (title.isBlank() && description.isBlank()) {
            throw new IOException("the page says nothing about itself");
        }
        return new Words(title, description);
    }
}
