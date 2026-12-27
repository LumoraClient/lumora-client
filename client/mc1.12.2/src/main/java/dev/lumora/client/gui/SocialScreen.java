package dev.lumora.client.gui;

import dev.lumora.client.api.LumoraRuntime;
import dev.lumora.client.compat.Component;

/** Lumora Social (friends, groups, chat) in the game: the view of lumora-core in the screen for Lumora's own views. */
public final class SocialScreen {
    private SocialScreen() {
    }

    /** The screen; it returns to {@code parent}. */
    public static net.minecraft.client.gui.screen.Screen create(net.minecraft.client.gui.screen.Screen parent) {
        return AddonViewScreen.create(parent, LumoraRuntime.core().social().newView());
    }

    /** "Freunde" with the number of unread messages and requests, for the menu buttons. */
    public static Component label() {
        var core = LumoraRuntime.core();
        int n = core == null || core.social() == null ? 0 : core.social().badge();
        Component c = Component.translatable("lumora.menu.social");
        return n > 0 ? Component.literal(c.getString() + " (" + n + ")") : c;
    }
}
