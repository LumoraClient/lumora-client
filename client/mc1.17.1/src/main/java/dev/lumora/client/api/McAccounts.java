package dev.lumora.client.api;

import com.mojang.authlib.exceptions.AuthenticationException;
import com.mojang.authlib.minecraft.OfflineSocialInteractions;
import com.mojang.authlib.minecraft.SocialInteractionsService;
import com.mojang.authlib.yggdrasil.YggdrasilAuthenticationService;
import dev.lumora.client.mixin.AccountAccessor;
import dev.lumora.core.account.AccountPlatform;
import net.minecraft.client.Minecraft;
import net.minecraft.client.User;
import net.minecraft.client.gui.screens.social.PlayerSocialManager;

import java.util.UUID;

/** Puts another Minecraft account in place while no world is open: everything the game made for the old one at its start. */
final class McAccounts implements AccountPlatform {
    @Override
    public Runnable prepare(String name, UUID uuid, String accessToken) {
        Minecraft mc = Minecraft.getInstance();
        User user = new User(name, uuid.toString().replace("-", ""), accessToken, "msa");
        SocialInteractionsService api;
        try {
            api = new YggdrasilAuthenticationService(mc.getProxy()).createSocialInteractionsService(accessToken);
        } catch (AuthenticationException e) { // as at the start of the game
            api = new OfflineSocialInteractions();
        }
        SocialInteractionsService service = api;
        return () -> { // everything is made before anything is replaced: a failure leaves the old account whole
            AccountAccessor game = (AccountAccessor) mc;
            PlayerSocialManager social = new PlayerSocialManager(mc, service);
            game.lumora$setUser(user);
            game.lumora$setApi(service);
            game.lumora$setSocial(social);
            game.lumora$profileProperties().clear(); // the skin; fetched again when needed
        };
    }
}
