package dev.lumora.client.mixin;

import com.mojang.authlib.minecraft.SocialInteractionsService;
import com.mojang.authlib.properties.PropertyMap;
import net.minecraft.client.Minecraft;
import net.minecraft.client.User;
import net.minecraft.client.gui.screens.social.PlayerSocialManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.gen.Accessor;

/** What belongs to the account that is signed in (Lumora's account menu puts another one in place). */
@Mixin(Minecraft.class)
public interface AccountAccessor {
    @Mutable
    @Accessor("user")
    void lumora$setUser(User value);

    @Mutable
    @Accessor("socialInteractionsService")
    void lumora$setApi(SocialInteractionsService value);

    @Mutable
    @Accessor("playerSocialManager")
    void lumora$setSocial(PlayerSocialManager value);

    @Accessor("profileProperties")
    PropertyMap lumora$profileProperties();
}
