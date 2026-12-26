package dev.lumora.client.diagnostics;

import dev.lumora.client.render.CosmeticsRender;
import dev.lumora.core.cosmetics.CosmeticsCheck;
import net.minecraft.client.MinecraftClient;

import java.util.List;
import java.util.function.Consumer;

/** Smoke test of the module "Cosmetics & Emotes": this version's side of {@link CosmeticsCheck}. */
final class CosmeticsSmoke {
    private CosmeticsSmoke() {
    }

    static boolean step(MinecraftClient mc, int tick, List<String> problems, Consumer<String> screenshot) {
        return CosmeticsCheck.step(tick, ApiSmoke.core(), new CosmeticsCheck.Game() {
            @Override
            public void closeScreen() {
                mc.setScreen(null);
            }

            @Override
            public void screenshot(String name) {
                screenshot.accept(name);
            }
        }, () -> CosmeticsRender.vertices, () -> CosmeticsRender.posed, problems);
    }
}
