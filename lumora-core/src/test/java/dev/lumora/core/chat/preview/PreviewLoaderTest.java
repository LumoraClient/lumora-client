package dev.lumora.core.chat.preview;

import dev.lumora.core.chat.preview.PreviewLoader.Response;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Loading the picture behind a link; the web is a map, nothing is ever asked. */
class PreviewLoaderTest {
    static byte[] picture(int w, int h, String format) {
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        img.setRGB(0, 0, 0xFF0000);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try {
            assertTrue(ImageIO.write(img, format, out));
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        return out.toByteArray();
    }

    /** The internet of a test. */
    static final class Web extends PreviewLoader {
        final Map<String, Object[]> pages = new HashMap<>();
        final Map<String, String> addresses = new HashMap<>();
        final List<String> asked = new ArrayList<>();

        void put(String url, int status, String type, String location, byte[] body) {
            pages.put(url, new Object[] {status, type, location, body});
        }

        void html(String url, String html) {
            put(url, 200, "text/html; charset=utf-8", null, html.getBytes(StandardCharsets.UTF_8));
        }

        void redirect(String url, String to) {
            put(url, 302, null, to, new byte[0]);
        }

        void image(String url) {
            put(url, 200, "image/png", null, picture(20, 10, "png"));
        }

        @Override
        InetAddress[] resolve(URI uri) throws IOException {
            if (LinkGuard.host(uri).matches("[0-9.]+|\\[.*")) {
                return super.resolve(uri); // an IP address: nothing is looked up
            }
            return new InetAddress[] {InetAddress.getByName("1.1.1.1"),
                    InetAddress.getByName(addresses.getOrDefault(LinkGuard.host(uri), "8.8.8.8"))};
        }

        @Override
        Response request(URI uri, long timeoutMs) throws IOException {
            asked.add(uri.toString());
            Object[] p = pages.get(uri.toString());
            if (p == null) {
                throw new IOException("nothing at " + uri);
            }
            return new Response((int) p[0], (String) p[1], (String) p[2], new ByteArrayInputStream((byte[]) p[3]));
        }
    }

    private final Web web = new Web();

    private void refused(String url, boolean allSites) {
        assertThrows(IOException.class, () -> web.load(url, allSites));
    }

    @Test
    void aPictureOrThePictureOfAPage() throws Exception {
        web.image("https://i.imgur.com/a.png");
        PreviewImage i = web.load("https://i.imgur.com/a.png", false);
        assertEquals(20, i.width());
        assertEquals(10, i.height());
        assertEquals(0xFFFF0000, i.argb()[0]);
        assertNull(i.title());

        web.html("https://imgur.com/page", "<html><head><meta property=\"og:title\" content=\"Cats &amp; dogs\">"
                + "<meta content='//i.imgur.com/a.png' property='og:image'></head>");
        assertEquals("Cats & dogs", web.load("https://imgur.com/page", false).title(), "an address without https: takes that of the page");
    }

    @Test
    void youtubeWithoutAskingItsPage() throws Exception {
        web.image("https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg");
        for (String url : List.of("https://www.youtube.com/watch?v=dQw4w9WgXcQ", "https://youtu.be/dQw4w9WgXcQ?t=3",
                "https://m.youtube.com/watch?list=x&v=dQw4w9WgXcQ", "https://youtube.com/shorts/dQw4w9WgXcQ")) {
            web.load(url, false);
        }
        assertEquals(List.of("https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg"), web.asked.stream().distinct().toList());
        assertNull(PageImage.youtube("https://evil.tld/watch?v=dQw4w9WgXcQ"));
        assertNull(PageImage.youtube("https://youtube.com.evil.tld/watch?v=dQw4w9WgXcQ"));
        assertNull(PageImage.youtube("https://www.youtube.com/@channel"));
    }

    @Test
    void redirectsAreCheckedLikeTheFirstAddress() throws Exception {
        web.image("https://i.imgur.com/a.png");
        web.redirect("https://imgur.com/1", "/2");
        web.redirect("https://imgur.com/2", "https://i.imgur.com/a.png");
        assertNotNull(web.load("https://imgur.com/1", false));

        web.asked.clear();
        web.redirect("https://imgur.com/evil", "https://evil.tld/track.png");
        web.redirect("https://imgur.com/local", "http://127.0.0.1/admin");
        web.redirect("https://imgur.com/local6", "http://[::1]/admin");
        web.redirect("https://imgur.com/port", "https://imgur.com:8443/x");
        web.redirect("https://imgur.com/file", "file:///C:/x.png");
        web.redirect("https://imgur.com/loop", "https://imgur.com/loop");
        refused("https://imgur.com/evil", false);
        refused("https://imgur.com/local", true);
        refused("https://imgur.com/local6", true);
        refused("https://imgur.com/port", true);
        refused("https://imgur.com/file", true);
        assertTrue(web.asked.stream().allMatch(u -> u.startsWith("https://imgur.com/")), web.asked.toString());
        web.asked.clear();
        refused("https://imgur.com/loop", true);
        assertEquals(PreviewLoader.MAX_REDIRECTS + 1, web.asked.size(), "not forever");
    }

    @Test
    void aNameThatLeadsHomeIsNotAsked() {
        web.addresses.put("i.imgur.com", "192.168.1.1");
        web.image("https://i.imgur.com/a.png");
        refused("https://i.imgur.com/a.png", true);
        assertEquals(List.of(), web.asked, "one address in the home network is enough to refuse it");
    }

    @Test
    void thePictureOfAPageIsCheckedToo() {
        web.html("https://imgur.com/p1", "<meta property='og:image' content='https://evil.tld/track.png'>");
        web.html("https://imgur.com/p2", "<meta property='og:image' content='http://127.0.0.1/x.png'>");
        refused("https://imgur.com/p1", false);
        refused("https://imgur.com/p2", true);
        assertEquals(List.of("https://imgur.com/p1", "https://imgur.com/p2"), web.asked);
    }

    @Test
    void unknownSitesOnlyWithTheSetting() throws Exception {
        web.image("https://example.com/a.png");
        refused("https://example.com/a.png", false);
        assertEquals(List.of(), web.asked);
        assertNotNull(web.load("https://example.com/a.png", true));
    }

    @Test
    void everythingElseIsRefused() {
        web.put("https://imgur.com/404", 404, "image/png", null, picture(5, 5, "png"));
        web.put("https://imgur.com/zip", 200, "application/zip", null, new byte[10]);
        web.put("https://imgur.com/none", 200, null, null, picture(5, 5, "png"));
        web.put("https://imgur.com/broken", 200, "image/png", null, new byte[] {1, 2, 3});
        web.put("https://imgur.com/huge", 200, "image/png", null, new byte[PreviewLoader.MAX_IMAGE + 1]);
        web.html("https://imgur.com/empty", "<html><title>Nothing</title></html>");
        web.html("https://imgur.com/page", "<meta property='og:image' content='/empty'>");
        for (String page : List.of("404", "zip", "none", "broken", "huge", "empty", "page")) {
            refused("https://imgur.com/" + page, false);
        }
    }

    @Test
    void longPagesAreCutLongPicturesRefused() throws IOException {
        long end = System.currentTimeMillis() + 10_000;
        assertArrayEquals(new byte[100], PreviewLoader.read(new ByteArrayInputStream(new byte[5000]), 100, true, end));
        assertThrows(IOException.class, () -> PreviewLoader.read(new ByteArrayInputStream(new byte[5000]), 100, false, end));
        assertEquals(100, PreviewLoader.read(new ByteArrayInputStream(new byte[100]), 100, false, end).length);
        assertThrows(IOException.class, () -> PreviewLoader.read(new ByteArrayInputStream(new byte[100]), 100, false, 0), "too slow");
    }

    @Test
    void pageHeads() {
        URI page = URI.create("https://a.de/dir/page.html");
        assertEquals("https://a.de/dir/x.png", PageImage.find("<META NAME=twitter:image CONTENT=x.png>", page).image());
        assertEquals("https://a.de/og.png", PageImage.find("<meta name='twitter:image' content='/tw.png'><meta property='og:image' content='/og.png'>",
                page).image(), "Open Graph first");
        assertEquals("https://a.de/b%20c.png", PageImage.find("<link rel=\"image_src\" href=\"/b c.png\">", page).image());
        PageImage.Found none = PageImage.find("<title>\n  A   title &#33;&#x21; </title><meta property='og:image' content=''>", page);
        assertNull(none.image());
        assertEquals("A title !!", none.title());
        assertNull(PageImage.find("", page).title());
        assertEquals("&unknown; &#99999999; <a> $1", PageImage.unescape("&unknown; &#99999999; &lt;a&gt; $1"));
    }

    @Test
    void picturesAreScaledDownAndBombsRefused() throws IOException {
        PreviewImage wide = PreviewImage.decode(picture(4000, 1000, "jpg"), "t");
        assertEquals(PreviewImage.MAX_SIDE, wide.width());
        assertEquals(400, wide.height());
        assertEquals(wide.width() * wide.height(), wide.argb().length);
        assertEquals("t", wide.title());
        assertThrows(IOException.class, () -> PreviewImage.decode(picture(1, 1, "png"), null), "a tracking pixel is no picture");
        assertThrows(IOException.class, () -> PreviewImage.decode("<svg/>".getBytes(StandardCharsets.UTF_8), null));
        byte[] bomb = picture(20, 20, "png");
        bomb[17] = 0x7F; // the header says it is millions of pixels wide
        assertThrows(IOException.class, () -> PreviewImage.decode(bomb, null));
    }

    @Test
    void onlyOwnScreenshots(@TempDir Path dir) throws IOException {
        Path shots = Files.createDirectories(dir.resolve("game/screenshots"));
        Path own = Files.write(shots.resolve("2026-03-04_18.05.09.png"), picture(8, 8, "png"));
        Path secret = Files.write(dir.resolve("game/secret.png"), picture(8, 8, "png"));
        Files.write(Files.createDirectories(shots.resolve("sub")).resolve("a.png"), picture(8, 8, "png"));
        Files.write(Files.createDirectories(dir.resolve("game/screenshots2")).resolve("b.png"), picture(8, 8, "png"));
        Files.writeString(shots.resolve("notes.txt"), "x");

        assertEquals(own, PreviewLoader.ownScreenshot(own.toString(), shots));
        assertEquals(own, PreviewLoader.ownScreenshot(own.getFileName().toString(), shots), "only the name");
        assertEquals(8, PreviewLoader.screenshot(own.toString(), shots).width());
        for (String no : new String[] {null, "", secret.toString(), "../secret.png", shots + "/../secret.png", shots.resolve("sub/a.png").toString(),
                dir.resolve("game/screenshots2/b.png").toString(), shots.resolve("notes.txt").toString(), shots.resolve("missing.png").toString(),
                "\\\\server\\share\\a.png", "//server/share/a.png", "http://evil.tld/a.png", "a\u0000.png", shots + "/sub/../../secret.png"}) {
            assertNull(PreviewLoader.ownScreenshot(no, shots), no);
        }
        assertNull(PreviewLoader.ownScreenshot(own.toString(), null));
        assertThrows(IOException.class, () -> PreviewLoader.screenshot(secret.toString(), shots));
    }
}
