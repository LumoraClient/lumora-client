package dev.lumora.client.api;

import dev.lumora.client.mixin.AccountAccessor;
import dev.lumora.core.account.AccountPlatform;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.util.Session;

import java.util.UUID;

/** Puts another Minecraft account in place while no world is open. */
final class McAccounts implements AccountPlatform {
    @Override
    public Runnable prepare(String name, UUID uuid, String accessToken) {
        Session session = new Session(name, uuid.toString().replace("-", ""), accessToken, "msa");
        return () -> {
            AccountAccessor game = (AccountAccessor) MinecraftClient.getInstance();
            game.lumora$setSession(session);
            game.lumora$sessionProperties().clear(); // the skin; fetched again when needed
        };
    }
}
