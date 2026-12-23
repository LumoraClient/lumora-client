package dev.lumora.client.gui;

import dev.lumora.client.api.LumoraRuntime;
import dev.lumora.core.social.SocialView;
import com.mojang.blaze3d.vertex.PoseStack;
import dev.lumora.client.compat.GuiGraphics;
import dev.lumora.core.input.Shortcuts;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/**
 * Lumora Social (friends, groups, chat) in the game. The screen only adapts Minecraft 1.18.2's rendering and
 * input; layout, drawing and logic are the version-independent {@link SocialView} of lumora-core.
 */
public final class SocialScreen extends Screen {
    private final Screen parent;
    private final SocialView view;

    public SocialScreen(Screen parent) {
        super(new net.minecraft.network.chat.TextComponent("Lumora Social"));
        this.parent = parent;
        this.view = new SocialView(LumoraRuntime.core().social(), new SocialView.Host() {
            @Override
            public void close() {
                onClose();
            }

            @Override
            public String clipboard() {
                String s = minecraft.keyboardHandler.getClipboard();
                return s == null ? "" : s;
            }
        });
    }

    /** "Freunde" with the number of unread messages and requests, for the menu buttons. */
    public static Component label() {
        var core = LumoraRuntime.core();
        int n = core == null || core.social() == null ? 0 : core.social().badge();
        var c = new net.minecraft.network.chat.TranslatableComponent("lumora.menu.social");
        return n > 0 ? c.append(" (" + n + ")") : c;
    }

    /** For the smoke test and notifications: open on a conversation. */
    public SocialView view() {
        return view;
    }

    @Override
    public void render(PoseStack pose, int mouseX, int mouseY, float delta) {
        GuiGraphics g = GuiGraphics.of(pose);
        if (minecraft.level == null) {
            LumoraUi.background(g, width, height, LumoraUi.BACKGROUND_MENU);
        }
        super.render(g.pose(), mouseX, mouseY, delta);
        view.render(LumoraRuntime.graphics(g), width, height, mouseX, mouseY);
    }

    @Override
    public boolean mouseClicked(double mx, double my, int button) {
        return view.mouseClicked(mx, my, button) || super.mouseClicked(mx, my, button);
    }

    @Override
    public boolean mouseScrolled(double mx, double my, double sy) {
        return view.mouseScrolled(mx, my, sy);
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        return view.keyPressed(keyCode, Shortcuts.active(modifiers)) || super.keyPressed(keyCode, scanCode, modifiers);
    }

    @Override
    public boolean charTyped(char chr, int modifiers) {
        return view.charTyped(chr) || super.charTyped(chr, modifiers);
    }


    @Override
    public void onClose() {
        minecraft.setScreen(parent);
    }

    @Override
    public void removed() {
        view.removed();
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
