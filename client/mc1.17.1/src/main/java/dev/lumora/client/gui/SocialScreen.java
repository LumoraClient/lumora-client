package dev.lumora.client.gui;

import dev.lumora.client.api.LumoraRuntime;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/** Lumora Social (friends, groups, chat) in the game: the view of lumora-core in the screen for Lumora's own views. */
public final class SocialScreen {
    private SocialScreen() {
    }

    /** The screen; it returns to {@code parent}. */
    public static Screen create(Screen parent) {
        return AddonViewScreen.create(parent, LumoraRuntime.core().social().newView());
    }

    /** "Freunde" with the number of unread messages and requests, for the menu buttons. */
    public static Component label() {
        var core = LumoraRuntime.core();
        int n = core == null || core.social() == null ? 0 : core.social().badge();
        var c = new net.minecraft.network.chat.TranslatableComponent("lumora.menu.social");
        return n > 0 ? c.append(" (" + n + ")") : c;
    }
}
