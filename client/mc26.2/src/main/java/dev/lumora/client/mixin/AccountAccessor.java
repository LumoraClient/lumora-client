package dev.lumora.client.mixin;

import com.mojang.authlib.minecraft.UserApiService;
import com.mojang.authlib.yggdrasil.ProfileResult;
import com.mojang.realmsclient.gui.RealmsDataFetcher;
import net.minecraft.client.Minecraft;
import net.minecraft.client.User;
import net.minecraft.client.gui.screens.social.PlayerSocialManager;
import net.minecraft.client.gui.screens.social.RemoteFriendListUpdateHandler;
import net.minecraft.client.multiplayer.ProfileKeyPairManager;
import net.minecraft.client.multiplayer.chat.report.ReportingContext;
import net.minecraft.client.telemetry.ClientTelemetryManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.concurrent.CompletableFuture;

/** What belongs to the account that is signed in (Lumora's account menu puts another one in place). */
@Mixin(Minecraft.class)
public interface AccountAccessor {
    @Mutable
    @Accessor("user")
    void lumora$setUser(User value);

    @Mutable
    @Accessor("userApiService")
    void lumora$setApi(UserApiService value);

    @Mutable
    @Accessor("playerSocialManager")
    void lumora$setSocial(PlayerSocialManager value);

    @Mutable
    @Accessor("profileFuture")
    void lumora$setProfile(CompletableFuture<ProfileResult> value);

    @Mutable
    @Accessor("userPropertiesFuture")
    void lumora$setProperties(CompletableFuture<UserApiService.UserProperties> value);

    @Accessor("telemetryManager")
    ClientTelemetryManager lumora$telemetry();

    @Mutable
    @Accessor("telemetryManager")
    void lumora$setTelemetry(ClientTelemetryManager value);

    @Mutable
    @Accessor("profileKeyPairManager")
    void lumora$setKeyPairs(ProfileKeyPairManager value);

    @Accessor("reportingContext")
    void lumora$setReporting(ReportingContext value);

    @Mutable
    @Accessor("realmsDataFetcher")
    void lumora$setRealms(RealmsDataFetcher value);

    @Accessor("remoteFriendListUpdateHandler")
    RemoteFriendListUpdateHandler lumora$friendUpdates();

    @Mutable
    @Accessor("remoteFriendListUpdateHandler")
    void lumora$setFriendUpdates(RemoteFriendListUpdateHandler value);
}
