package dev.lumora.core.browser;

import dev.lumora.core.FakePlatform;
import dev.lumora.core.LanguageFiles;
import dev.lumora.core.social.GameSession;
import dev.lumora.social.model.Rank;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The account card of the server list with the accounts of a made-up launcher folder. */
@DisabledOnOs(OS.MAC)
class AccountMenuTest {
    private static final String ALEX = "11111111111141118111111111111111";
    private static final String TOBY = "22222222222242228222222222222222";
    private static final int W = 427;
    private static final int H = 240;
    @TempDir
    Path dir;
    private String diagnostics;
    private FakePlatform platform;
    private ServerBrowserView view;

    @BeforeEach
    void setUp() throws IOException {
        diagnostics = System.getProperty("lumora.diagnosticsDir");
        System.setProperty("lumora.diagnosticsDir", dir.resolve("diagnostics").toString());
        Files.createDirectories(dir.resolve("auth"));
        Files.writeString(dir.resolve("auth/accounts.json"), "{\"active\":\"" + ALEX + "\",\"accounts\":["
                + "{\"uuid\":\"" + ALEX + "\",\"username\":\"Alex\"},{\"uuid\":\"" + TOBY + "\",\"username\":\"Toby\"}]}");
        platform = new FakePlatform(dir.resolve("game"));
        platform.accounts = (name, uuid, token) -> () -> { };
        platform.translations = LanguageFiles.translations("en_us");
        platform.gameSession = Optional.of(new GameSession("Alex", ALEX, () -> "t"));
        view = new ServerBrowserView(platform, new BrowserViewTest.FakeGame());
    }

    @AfterEach
    void tearDown() {
        view.removed();
        if (diagnostics == null) {
            System.clearProperty("lumora.diagnosticsDir");
        } else {
            System.setProperty("lumora.diagnosticsDir", diagnostics);
        }
    }

    private BrowserViewTest.FakeGraphics draw() {
        BrowserViewTest.FakeGraphics g = new BrowserViewTest.FakeGraphics();
        view.render(g, W, H, -1, -1);
        return g;
    }

    private void click(BrowserViewTest.FakeGraphics.Text t) {
        assertNotNull(t);
        assertTrue(view.mouseClicked(t.x() + 2, t.y() + 2, 0));
    }

    private void open() {
        click(draw().find("Alex"));
        assertNotNull(draw().find("Switch account"));
    }

    @Test
    void theCardOpensTheMenuAtTheTopRight() {
        assertNull(draw().find("Switch account"));
        open();
        BrowserViewTest.FakeGraphics g = draw();
        for (String label : new String[]{"Switch account", "Active", "Toby", "Add account"}) {
            BrowserViewTest.FakeGraphics.Text t = g.findLast(label);
            assertNotNull(t, label);
            assertTrue(t.x() > W / 2 && t.x() + g.textWidth(label) < W - 8 && t.y() > 36 && t.y() < H - 8, label + " is in the menu");
        }
        assertEquals(1, g.texts.stream().filter(t -> t.text().equals("×")).count(), "the account in use cannot be removed");
    }

    @Test
    void theCardNamesTheLumoraRankInItsColour() {
        assertNotNull(draw().find("Premium"), "no rank, or the server has not answered yet");
        for (Rank rank : Rank.values()) {
            view.ranks = uuid -> uuid.equals(ALEX) ? rank : Rank.USER;
            BrowserViewTest.FakeGraphics g = draw();
            assertEquals(rank.shown(), g.find("Premium") == null);
            if (rank.shown()) {
                BrowserViewTest.FakeGraphics.Text t = g.find(platform.translations.translate("lumora.rank." + rank.id));
                assertNotNull(t, rank.id);
                assertEquals(0xFF000000 | rank.color, t.color());
            }
        }
        view.ranks = uuid -> Rank.FOUNDER;
        platform.gameSession = Optional.of(new GameSession("Alex", "11111111111131118111111111111111", () -> "t"));
        assertNotNull(draw().find("Offline account"));
    }

    @Test
    void clickBesideEscapeAndTheCardCloseIt() {
        open();
        assertTrue(view.mouseClicked(20, 120, 0));
        assertNull(draw().find("Switch account"));
        open();
        assertFalse(view.closeRequested(), "Escape closes the menu, not the list");
        assertNull(draw().find("Switch account"));
        assertTrue(view.closeRequested());
        open();
        assertFalse(view.charTyped('x'), "nothing is typed below the menu");
        click(draw().find("Alex"));
        assertNull(draw().find("Switch account"));
    }

    @Test
    void anAccountWithoutSessionSaysThatItHasExpired() throws InterruptedException {
        open();
        click(draw().findLast("Toby"));
        BrowserViewTest.FakeGraphics g = draw();
        for (int i = 0; i < 1000 && g.texts.stream().noneMatch(t -> t.text().contains("expired")); i++) {
            Thread.sleep(5);
            g = draw();
        }
        assertTrue(g.texts.stream().anyMatch(t -> t.text().contains("expired")));
        assertNotNull(g.find("Switch account"), "the menu stays for another try");
    }

    @Test
    void removingAsksFirst() throws IOException {
        open();
        click(draw().find("×"));
        assertNotNull(view.dialog);
        assertFalse(view.closeRequested());
        assertNotNull(draw().findLast("Toby"));
        click(draw().find("×"));
        click(draw().findLast("Remove"));
        assertNull(view.dialog);
        assertNull(draw().find("Toby"));
        assertFalse(Files.readString(dir.resolve("auth/accounts.json")).contains("Toby"));
    }

    @Test
    void withoutTheLauncherTheCardOnlyShowsTheAccount() {
        System.setProperty("lumora.diagnosticsDir", "");
        view = new ServerBrowserView(platform, new BrowserViewTest.FakeGame());
        BrowserViewTest.FakeGraphics.Text name = draw().find("Alex");
        view.mouseClicked(name.x() + 2, name.y() + 2, 0);
        assertNull(draw().find("Switch account"));
    }
}
