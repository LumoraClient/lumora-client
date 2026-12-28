package dev.lumora.core.extras;

import dev.lumora.api.config.SettingsGroup;
import dev.lumora.api.hud.RenderContext;
import dev.lumora.api.hud.WidgetHost;
import dev.lumora.api.i18n.Translations;
import dev.lumora.core.FakeGraphics;
import dev.lumora.core.LumoraCore;
import dev.lumora.core.TestContexts;
import dev.lumora.core.social.SocialFixture;
import dev.lumora.social.model.Friend;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FriendsHudModuleTest {
    @TempDir
    Path dir;

    @Test
    void theModuleIsOnButTheWidgetIsAddedByThePlayer() {
        LumoraCore core = new LumoraCore(new dev.lumora.core.FakePlatform(dir));
        core.loadAddons(List.of());
        assertFalse(core.widgetRegistry().entry("lumora-friends-hud:friends").orElseThrow().isEnabled());
        core.stopping();
    }

    @Test
    void drawsTheRowsAndOpensAConversation() {
        try (SocialFixture f = new SocialFixture(dir)) {
            f.core.loadAddons(List.of());
            f.platform.inWorld = true;
            f.receive(SocialFixture.welcome(List.of(new Friend(SocialFixture.ALEX, SocialFixture.MENU, 1))));
            FriendsHudModule.Widget w = new FriendsHudModule(() -> f.social, () -> true).widget();
            w.attach(new WidgetHost() {
                @Override public String fullId() { return "lumora-friends-hud:friends"; }
                @Override public String addonId() { return "lumora-friends-hud"; }
                @Override public Translations translations() { return f.platform.translations; }
            }, new SettingsGroup("lumora-friends-hud.widget.friends."));
            w.configure(w.settings());
            w.tick();
            RenderContext ctx = TestContexts.ctx(f.platform, 400, 300, false);
            FakeGraphics g = new FakeGraphics();
            w.render(g, ctx);
            assertTrue(g.texts.contains("Alex") && g.texts.contains("1/1"), g.texts.toString());
            assertTrue(w.width(ctx) > 60 && w.height(ctx) > FriendsHudModule.ROW);
            assertFalse(w.mouseClicked(5, 5, 0), "the title");
            assertTrue(w.mouseClicked(20, w.height(ctx) - 6, 0));
            assertEquals(1, f.platform.screenStack.size(), "the conversation is open");
        }
    }
}
