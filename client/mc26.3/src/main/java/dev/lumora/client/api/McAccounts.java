package dev.lumora.client.api;

import com.mojang.authlib.exceptions.AuthenticationException;
import com.mojang.authlib.minecraft.UserApiService;
import com.mojang.authlib.services.FriendsService;
import com.mojang.authlib.services.MinecraftServicesDiscoveryService;
import com.mojang.authlib.services.ProfileResult;
import com.mojang.realmsclient.client.RealmsClient;
import com.mojang.realmsclient.gui.RealmsDataFetcher;
import dev.lumora.client.mixin.AccountAccessor;
import dev.lumora.client.mixin.RealmsAvailabilityAccessor;
import dev.lumora.client.mixin.RealmsClientAccessor;
import dev.lumora.core.account.AccountPlatform;
import net.minecraft.client.Minecraft;
import net.minecraft.client.User;
import net.minecraft.client.gui.screens.social.PlayerSocialManager;
import net.minecraft.client.gui.screens.social.RemoteFriendListUpdateHandler;
import net.minecraft.client.multiplayer.ProfileKeyPairManager;
import net.minecraft.client.multiplayer.chat.report.ReportEnvironment;
import net.minecraft.client.multiplayer.chat.report.ReportingContext;
import net.minecraft.client.telemetry.ClientTelemetryManager;

import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/** Puts another Minecraft account in place while no world is open: everything the game made for the old one at its start. */
final class McAccounts implements AccountPlatform {
    @Override
    public Runnable prepare(String name, UUID uuid, String accessToken) {
        Minecraft mc = Minecraft.getInstance();
        User user = new User(name, uuid, accessToken, Optional.empty(), Optional.empty());
        MinecraftServicesDiscoveryService services = MinecraftServicesDiscoveryService.create(mc.getProxy(), true);
        UserApiService service = services.createUserApiService(accessToken);
        ProfileResult profile = mc.services().sessionService().fetchProfile(uuid, true);
        UserApiService.UserProperties found;
        try {
            found = service.fetchProperties();
        } catch (AuthenticationException e) { // as at the start of the game
            found = UserApiService.OFFLINE_PROPERTIES;
        }
        UserApiService.UserProperties properties = found;
        FriendsService friends = services.createFriendsService(accessToken);
        return () -> { // everything is made before anything is replaced: a failure leaves the old account whole
            AccountAccessor game = (AccountAccessor) mc;
            RemoteFriendListUpdateHandler updates = new RemoteFriendListUpdateHandler(friends, mc);
            PlayerSocialManager social = new PlayerSocialManager(mc, service, friends, updates);
            ClientTelemetryManager telemetry = new ClientTelemetryManager(mc, service, user);
            ProfileKeyPairManager keyPairs = ProfileKeyPairManager.create(service, user, mc.gameDirectory.toPath());
            ReportingContext reporting = ReportingContext.create(ReportEnvironment.local(), service);
            ClientTelemetryManager oldTelemetry = game.lumora$telemetry();
            RemoteFriendListUpdateHandler oldUpdates = game.lumora$friendUpdates();
            game.lumora$setUser(user);
            game.lumora$setApi(service);
            game.lumora$setSocial(social);
            game.lumora$setProfile(CompletableFuture.completedFuture(profile));
            game.lumora$setProperties(CompletableFuture.completedFuture(properties));
            game.lumora$setTelemetry(telemetry);
            game.lumora$setKeyPairs(keyPairs);
            game.lumora$setReporting(reporting);
            oldTelemetry.close();
            game.lumora$setFriendUpdates(updates);
            oldUpdates.close();
            if (social.isFriendListEnabled()) {
                updates.start();
            }
            // Realms, which takes the account of the game
            RealmsClientAccessor.lumora$setInstance(null);
            RealmsAvailabilityAccessor.lumora$setFuture(null);
            game.lumora$setRealms(new RealmsDataFetcher(RealmsClient.getOrCreate(mc)));
        };
    }
}
