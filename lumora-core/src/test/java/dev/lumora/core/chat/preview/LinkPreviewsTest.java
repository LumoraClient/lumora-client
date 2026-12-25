package dev.lumora.core.chat.preview;

import dev.lumora.core.FakeGraphics;
import dev.lumora.core.chat.preview.LinkPreviews.Preview;
import dev.lumora.core.chat.preview.LinkPreviews.State;
import dev.lumora.core.chat.text.ClickInfo;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Previews while the mouse rests on a link, and the card that shows them. */
class LinkPreviewsTest {
    /** Loads at once and never asks the web. */
    private static final class Loader extends PreviewLoader {
        final List<String> loaded = new CopyOnWriteArrayList<>();

        @Override
        PreviewImage load(String url, boolean allSites) throws IOException {
            loaded.add(url);
            if (url.contains("broken")) {
                throw new IOException("no picture");
            }
            return new PreviewImage(400, 100, new int[400 * 100], "A title");
        }
    }

    private static final class Textures implements LinkPreviews.Textures {
        final Set<String> live = new TreeSet<>();
        boolean works = true;

        @Override
        public boolean upload(String path, int width, int height, int[] argb) {
            return works && live.add(path);
        }

        @Override
        public void release(String path) {
            assertTrue(live.remove(path), path + " was not there");
        }
    }

    @TempDir
    Path dir;
    private final Loader loader = new Loader();
    private final Textures textures = new Textures();
    private final LinkPreviews previews = new LinkPreviews(textures, () -> dir.resolve("screenshots"), m -> { }, loader);

    private static Preview wait(Supplier<Preview> ask) {
        long end = System.currentTimeMillis() + 10_000;
        while (ask.get().state() == State.LOADING && System.currentTimeMillis() < end) {
            Thread.onSpinWait();
        }
        return ask.get();
    }

    @Test
    void loadsOnceAndKeepsTheTexture() {
        Preview p = wait(() -> previews.link("https://imgur.com/a", false));
        assertEquals(State.READY, p.state());
        assertEquals(400, p.width());
        assertEquals("A title", p.title());
        assertEquals(1, textures.live.size());
        previews.link("https://imgur.com/a", false);
        assertEquals(1, loader.loaded.size());
        previews.clear();
        assertEquals(Set.of(), textures.live);
    }

    @Test
    void unknownSitesAndForbiddenAddressesAreNotLoaded() {
        assertEquals(State.UNKNOWN_SITE, previews.link("https://evil-imgur.com/a", false).state());
        assertEquals(State.NONE, previews.link("http://localhost/a", true).state());
        assertEquals(State.NONE, previews.link("https://imgur.com:81/a", true).state());
        assertEquals(List.of(), loader.loaded);
        assertEquals(State.READY, wait(() -> previews.link("https://evil-imgur.com/a", true)).state(), "the player wants all sites");
    }

    @Test
    void aLinkWithoutPictureIsNotAskedAgainAtOnce() {
        assertEquals(State.NONE, wait(() -> previews.link("https://imgur.com/broken", false)).state());
        previews.link("https://imgur.com/broken", false);
        assertEquals(1, loader.loaded.size());
        textures.works = false;
        assertEquals(State.NONE, wait(() -> previews.link("https://imgur.com/a", false)).state(), "a version without textures");
    }

    @Test
    void onlyTheLastFewStayInMemory() {
        for (int i = 0; i < LinkPreviews.MAX_KEPT + 5; i++) {
            String url = "https://imgur.com/" + i;
            assertEquals(State.READY, wait(() -> previews.link(url, false)).state());
            previews.link("https://imgur.com/0", false); // looked at again and again: stays
        }
        assertEquals(LinkPreviews.MAX_KEPT, textures.live.size());
        assertEquals(1, loader.loaded.stream().filter(u -> u.endsWith("/0")).count());
    }

    @Test
    void ownScreenshotsOnly() throws IOException {
        Path shots = Files.createDirectories(dir.resolve("screenshots"));
        Files.write(shots.resolve("a.png"), PreviewLoaderTest.picture(8, 4, "png"));
        Files.write(dir.resolve("b.png"), PreviewLoaderTest.picture(8, 4, "png"));
        assertEquals(State.READY, wait(() -> previews.screenshot(shots.resolve("a.png").toString())).state());
        assertEquals(State.NONE, wait(() -> previews.screenshot(dir.resolve("b.png").toString())).state());
        assertEquals(List.of(), loader.loaded, "no file is ever a web address");
    }

    // --- the card

    private final class Host implements HoverCard.Host {
        boolean action = true;
        boolean preview = true;
        boolean all;

        @Override public boolean showAction() { return action; }
        @Override public boolean showPreview() { return preview; }
        @Override public boolean allSites() { return all; }
        @Override public LinkPreviews previews() { return previews; }
        @Override public String tr(String key, Object... args) { return args.length == 0 ? key : key + "=" + args[0]; }
    }

    private final Host host = new Host();
    private final HoverCard card = new HoverCard(host);

    private FakeGraphics draw(ClickInfo info, boolean clickable, boolean shift, long now) {
        FakeGraphics g = new FakeGraphics();
        card.render(g, 400, 300, 100, 200, info, clickable, false, shift, now);
        return g;
    }

    private static ClickInfo url(String url) {
        return new ClickInfo(ClickInfo.Kind.OPEN_URL, url);
    }

    @Test
    void nothingIsLoadedBeforeTheMouseRests() {
        ClickInfo a = url("https://imgur.com/a");
        assertEquals(List.of("action.open_url=https://imgur.com/a"), draw(a, true, false, 1000).texts);
        draw(a, true, false, 1000 + HoverCard.DELAY_MS - 1);
        draw(url("https://imgur.com/b"), true, false, 1200);
        draw(a, true, false, 1300);
        assertEquals(List.of(), loader.loaded, "the mouse only passed over them");
        draw(a, true, false, 1300 + HoverCard.DELAY_MS);
        wait(() -> previews.link("https://imgur.com/a", false));
        FakeGraphics g = draw(a, true, false, 2000);
        assertEquals(List.of("action.open_url=https://imgur.com/a", "A title", "preview.shift"), g.texts);
        assertEquals(1, g.textures.size());
        assertEquals(List.of(), draw(a, true, true, 2001).texts, "with shift only the picture");
        assertEquals(List.of("https://imgur.com/a"), loader.loaded);
    }

    @Test
    void theSwitchesWork() {
        ClickInfo a = url("https://imgur.com/a");
        host.preview = false;
        draw(a, true, false, 0);
        assertEquals(List.of("action.open_url=https://imgur.com/a"), draw(a, true, false, 5000).texts);
        assertEquals(List.of(), loader.loaded);
        host.action = false;
        assertEquals(0, draw(a, true, false, 5001).fills);
        host.action = true;
        assertEquals(0, draw(a, false, false, 5002).fills, "only text: a click does nothing");
        host.preview = true;
        ClickInfo unknown = url("https://example.com/a");
        draw(unknown, false, false, 6000);
        assertEquals(List.of("preview.unknown_site"), draw(unknown, false, false, 7000).texts);
        assertEquals(List.of(), loader.loaded);
    }

    @Test
    void whatAClickDoes() {
        assertEquals("action.run_command=/home", card.action(new ClickInfo(ClickInfo.Kind.RUN_COMMAND, "/home")));
        assertEquals("action.suggest_command=/msg Steve", card.action(new ClickInfo(ClickInfo.Kind.SUGGEST_COMMAND, "/msg Steve ")));
        assertEquals("action.copy=text", card.action(new ClickInfo(ClickInfo.Kind.COPY, "text")));
        assertNull(card.action(new ClickInfo(ClickInfo.Kind.OTHER, "x")));
        assertNull(card.action(new ClickInfo(ClickInfo.Kind.COPY, " ")));
        String hidden = card.action(url("https://a.de/\u202Egnp.exe\n§k"));
        assertFalse(hidden.contains("\u202E") || hidden.contains("\n") || hidden.contains("§"), "no tricks with the direction or codes");
    }

    @Test
    void theCardStaysOnTheScreen() {
        for (int mx = 0; mx <= 400; mx += 50) {
            for (int my = 0; my <= 300; my += 50) {
                int[] at = HoverCard.place(400, 300, mx, my, 150, 100, true);
                assertTrue(at[0] >= 2 && at[0] + 150 <= 398 && at[1] >= 2 && at[1] + 100 <= 298, mx + ", " + my);
            }
        }
        assertEquals(List.of(200, 50), List.of(HoverCard.fit(400, 100, 200, 112)[0], HoverCard.fit(400, 100, 200, 112)[1]));
        assertEquals(20, HoverCard.fit(20, 10, 200, 112)[0], "small pictures are not blown up");
    }

    @Test
    void longTextsBreakAndEnd() {
        List<String> words = HoverCard.wrap("run the command now please", 12, (s, w) -> s.length() <= w);
        assertEquals("run the command now please", String.join(" ", words));
        assertTrue(words.stream().allMatch(s -> s.length() <= 12));
        List<String> link = HoverCard.wrap("https://example.com/" + "x".repeat(500), 20, (s, w) -> s.length() <= w);
        assertEquals(HoverCard.MAX_LINES, link.size());
        assertTrue(link.get(3).endsWith("…"));
        assertTrue(link.stream().allMatch(s -> s.length() <= 20), link.toString());
    }

    // --- links that are only text

    @Test
    void theLinkUnderTheMouse() {
        String message = "look at https://example.com/a/very/long/path please";
        assertEquals("https://example.com/a/very/long/path", at(message, 10, message));
        assertNull(at(message, 2, message));
        assertNull(at(message, 47, message), "the word after it");
        assertNull(at(message, 500, message));
        // broken into two lines
        assertEquals("https://example.com/a/very/long/path", at("look at https://exam", 12, message));
        assertEquals("https://example.com/a/very/long/path", at("ple.com/a/very/long/path please", 3, message));
        assertNull(at("ple.com/a/very/long/path please", 27, message));
        assertNull(LinkAt.find(null, 1, String::length, message));
        assertNull(at("no link here", 1, "no link here"));
    }

    private static String at(String line, int x, String message) {
        return LinkAt.find(line, x, String::length, message);
    }
}
