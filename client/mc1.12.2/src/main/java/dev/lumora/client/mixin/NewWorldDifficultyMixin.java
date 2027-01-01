package dev.lumora.client.mixin;

import dev.lumora.client.api.NewWorldDifficulty;
import net.minecraft.server.integrated.IntegratedServer;
import net.minecraft.world.Difficulty;
import net.minecraft.world.level.LevelGeneratorType;
import net.minecraft.world.level.LevelInfo;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** A new world starts with the difficulty chosen in Lumora's menu (Minecraft 1.12.2 always starts with normal). */
@Mixin(IntegratedServer.class)
public abstract class NewWorldDifficultyMixin {
    @Shadow
    @Final
    private LevelInfo levelInfo;

    @Shadow
    public abstract void setDifficulty(Difficulty difficulty);

    @Inject(method = "setupWorld(Ljava/lang/String;Ljava/lang/String;JLnet/minecraft/world/level/LevelGeneratorType;Ljava/lang/String;)V",
            at = @At("TAIL"))
    private void lumora$difficulty(String folder, String name, long seed, LevelGeneratorType type, String options, CallbackInfo ci) {
        Difficulty chosen = NewWorldDifficulty.take();
        if (chosen != null && levelInfo != null) {
            setDifficulty(chosen);
        }
    }
}
