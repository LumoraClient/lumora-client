package dev.lumora.client.mixin;

import com.mojang.authlib.properties.PropertyMap;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.util.Session;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.gen.Accessor;

/** What belongs to the account that is signed in (Lumora's account menu puts another one in place). */
@Mixin(MinecraftClient.class)
public interface AccountAccessor {
    @Mutable
    @Accessor("session")
    void lumora$setSession(Session session);

    /** Without the request of the getter of the game. */
    @Accessor("sessionPropertyMap")
    PropertyMap lumora$sessionProperties();
}
