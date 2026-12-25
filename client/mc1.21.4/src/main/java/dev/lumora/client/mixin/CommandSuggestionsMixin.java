package dev.lumora.client.mixin;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.ParseResults;
import com.mojang.brigadier.suggestion.Suggestions;
import net.minecraft.client.gui.components.CommandSuggestions;
import net.minecraft.commands.SharedSuggestionProvider;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

import java.util.concurrent.CompletableFuture;

/** Lumora chat module: command suggestions also find names with gaps and typos. */
@Mixin(CommandSuggestions.class)
public abstract class CommandSuggestionsMixin {
    @Redirect(method = "updateCommandInfo", at = @At(value = "INVOKE", remap = false, target = "Lcom/mojang/brigadier/CommandDispatcher;getCompletionSuggestions(Lcom/mojang/brigadier/ParseResults;I)Ljava/util/concurrent/CompletableFuture;"))
    private CompletableFuture<Suggestions> lumora$fuzzy(CommandDispatcher<SharedSuggestionProvider> commands, ParseResults<SharedSuggestionProvider> parse, int cursor) {
        return dev.lumora.client.api.FuzzyCommands.suggest(commands, parse, cursor);
    }
}
