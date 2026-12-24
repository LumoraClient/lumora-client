package dev.lumora.client.mixin;

import com.google.common.collect.Ordering;
import net.minecraft.client.gui.components.PlayerTabOverlay;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** What the server put into the tab list, for addons that draw their own (Lumora API 1.14). */
@Mixin(PlayerTabOverlay.class)
public interface PlayerTabOverlayAccessor {
    @Accessor("PLAYER_ORDERING")
    static Ordering<PlayerInfo> lumora$order() {
        throw new AssertionError();
    }

    @Accessor("header")
    Component lumora$header();

    @Accessor("footer")
    Component lumora$footer();
}
