package dev.lumora.client.mixin;

import com.google.common.collect.Ordering;
import net.minecraft.client.gui.hud.PlayerListHud;
import net.minecraft.client.network.PlayerListEntry;
import net.minecraft.text.Text;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** What the server put into the tab list, for addons that draw their own (Lumora API 1.14). */
@Mixin(PlayerListHud.class)
public interface PlayerListHudAccessor {
    @Accessor("ENTRY_ORDERING")
    static Ordering<PlayerListEntry> lumora$order() {
        throw new AssertionError();
    }

    @Accessor("header")
    Text lumora$header();

    @Accessor("footer")
    Text lumora$footer();
}
