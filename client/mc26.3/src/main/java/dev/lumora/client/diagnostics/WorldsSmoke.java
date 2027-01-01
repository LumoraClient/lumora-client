package dev.lumora.client.diagnostics;

import dev.lumora.core.browser.WorldsCheck;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.PauseScreen;

import java.lang.reflect.Field;
import java.util.List;
import java.util.function.Consumer;

/** Smoke test of "create world" and "play with friends": this version's side of {@link WorldsCheck}. */
final class WorldsSmoke {
    private WorldsSmoke() {
    }

    static boolean step(Minecraft mc, List<String> problems, Consumer<String> screenshot) {
        return WorldsCheck.step(ApiSmoke.core(), new WorldsCheck.Game() {
            @Override
            public void closeScreen() {
                mc.gui.setScreen(null);
            }

            @Override
            public void pauseMenu() {
                mc.gui.setScreen(new PauseScreen(true));
            }

            @Override
            public void screenshot(String name) {
                screenshot.accept(name);
            }

            @Override
            public void noDemo() throws ReflectiveOperationException {
                Field demo = Minecraft.class.getDeclaredField("demo");
                demo.setAccessible(true);
                demo.setBoolean(mc, false);
            }

            @Override
            public void offline() {
                mc.getSingleplayerServer().setUsesAuthentication(false);
            }
        }, problems);
    }
}
