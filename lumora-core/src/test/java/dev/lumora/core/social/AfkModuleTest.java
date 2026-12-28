package dev.lumora.core.social;

import dev.lumora.api.addon.AddonContext;
import dev.lumora.api.config.SettingsGroup;
import dev.lumora.api.event.EventBus;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Proxy;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AfkModuleTest {
    @Test
    void awayAfterTheMinutesUntilTheNextInput(@TempDir Path dir) {
        try (SocialFixture f = new SocialFixture(dir)) {
            f.platform.inWorld = true;
            AfkModule m = new AfkModule(f.platform, () -> f.social);
            m.settings(new SettingsGroup("test."));
            m.minutes.set(1);
            AddonContext context = (AddonContext) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{AddonContext.class},
                    (proxy, method, args) -> method.getName().equals("events") ? f.core.events() : null);
            m.onEnable(context);
            long start = System.currentTimeMillis();
            m.tick(start + 1_000); // the window has the keyboard now
            m.tick(start + 60_000);
            assertFalse(m.away());
            m.tick(start + 61_000);
            assertTrue(m.away());
            f.platform.down.add(65);
            m.tick(start + 61_050);
            assertFalse(m.away());
            m.tick(start + 200_000);
            assertTrue(m.away());
            f.platform.inWorld = false;
            m.tick(start + 200_050);
            assertFalse(m.away(), "only in a world");
            f.platform.inWorld = true;
            m.tick(start + 200_100);
            assertTrue(m.away());
            m.onDisable(context);
            assertFalse(m.away());
        }
    }
}
