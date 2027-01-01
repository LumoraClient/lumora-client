package dev.lumora.core.social;

import dev.lumora.core.FakePlatform;
import dev.lumora.core.LanguageFiles;
import dev.lumora.core.LumoraCore;
import dev.lumora.social.e2ee.DeviceKeys;
import dev.lumora.social.e2ee.Library;
import dev.lumora.social.model.Rank;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;

/** Lumora Social after switching the account in the running game. */
class SwitchedAccountTest {
    private static final String ALEX = "11111111111141118111111111111111";
    private static final String TOBY = "22222222222242228222222222222222";

    @Test
    void connectsAgainWithTheNewAccountAndWithoutTheKeysOfTheOldOne(@TempDir Path dir) throws InterruptedException {
        System.setProperty("lumora.social.server", "ws://127.0.0.1:1/");
        FakePlatform platform = new FakePlatform(dir);
        platform.translations = LanguageFiles.translations("en_us");
        platform.gameSession = Optional.of(new GameSession("Alex", ALEX, () -> "t"));
        LumoraCore core = new LumoraCore(platform);
        try {
            core.clientStarted();
            core.tick();
            LumoraSocial first = core.social();
            core.tick();
            assertSame(first, core.social());
            assertEquals(ALEX, first.client().self().uuid);

            platform.gameSession = Optional.of(new GameSession("Toby", "22222222-2222-4222-8222-222222222222", () -> "u"));
            core.tick();
            LumoraSocial second = core.social();
            assertNotSame(first, second);
            assertEquals(TOBY, second.client().self().uuid);
            DeviceKeys keys = second.client().keys();
            for (int i = 0; i < 1000 && keys.status().state() == DeviceKeys.State.LOADING; i++) {
                Thread.sleep(5);
            }
            assertEquals(DeviceKeys.State.OFF, keys.status().state());
            assertEquals(Library.Reason.ACCOUNT, keys.status().reason());
            core.tick();
            assertSame(second, core.social());
            assertEquals(Rank.USER, second.ownRank("22222222-2222-4222-8222-222222222222"), "not confirmed by the server");
        } finally {
            core.stopping();
            System.clearProperty("lumora.social.server");
        }
    }
}
