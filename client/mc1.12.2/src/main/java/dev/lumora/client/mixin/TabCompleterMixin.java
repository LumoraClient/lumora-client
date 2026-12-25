package dev.lumora.client.mixin;

import dev.lumora.client.api.FuzzyCompletion;
import dev.lumora.core.extras.ChatModule;
import net.minecraft.client.gui.widget.TextFieldWidget;
import net.minecraft.entity.ai.pathing.PathNodeMaker;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.List;

/**
 * Lumora chat module: Tab also finds commands with gaps and typos ({@link FuzzyCompletion}). The class is Minecraft's
 * tab completer, the mappings have a wrong name for it; the chat screen makes a new one every time it opens.
 */
@Mixin(PathNodeMaker.class)
public abstract class TabCompleterMixin {
    @Shadow
    @Final
    protected TextFieldWidget field_13323;

    /** Completes the text of a command block. */
    @Shadow
    @Final
    protected boolean field_13324;

    /** Tab goes through the completions found. */
    @Shadow
    protected boolean field_13325;

    /** Waits for an answer (every other key ends that). */
    @Shadow
    protected boolean field_13326;

    /** The completion Tab takes next. */
    @Shadow
    protected int field_13327;

    @Shadow
    protected List<String> field_13328;

    @Unique
    private final FuzzyCompletion lumora$fuzzy = new FuzzyCompletion();
    /** Lumora is asking, not Minecraft. */
    @Unique
    private boolean lumora$asking;

    /** Tab. */
    @Shadow
    public abstract void method_12183();

    /** Asks the server. */
    @Shadow
    private void method_12184(String text) {
        throw new AssertionError("mixin");
    }

    @Unique
    private String lumora$typed() {
        return field_13323.getText().substring(0, field_13323.getCursor());
    }

    @Inject(method = "method_12184", at = @At("HEAD"))
    private void lumora$asked(String text, CallbackInfo ci) {
        if (!lumora$asking && !field_13324 && !text.isEmpty()) {
            lumora$fuzzy.asked(text, System.currentTimeMillis());
        }
    }

    /** Tab again before the second answer is there: keep waiting. */
    @Inject(method = "method_12183", at = @At("HEAD"), cancellable = true)
    private void lumora$wait(CallbackInfo ci) {
        if (!field_13325 && lumora$fuzzy.waiting(lumora$typed(), System.currentTimeMillis())) {
            field_13326 = true;
            ci.cancel();
        }
    }

    @Inject(method = "method_12185", at = @At("HEAD"), cancellable = true)
    private void lumora$answer(String[] matches, CallbackInfo ci) {
        FuzzyCompletion.Answer a = lumora$fuzzy.answered(matches, lumora$typed(), field_13326 && ChatModule.fuzzyCommands(), System.currentTimeMillis());
        if (a == null) {
            return;
        }
        if (a.ask() != null) {
            lumora$asking = true;
            try {
                method_12184(a.ask());
            } finally {
                lumora$asking = false;
            }
            return; // Minecraft takes the empty answer
        }
        ci.cancel();
        if (field_13326 && !a.results().isEmpty()) {
            // like a list with nothing in common: Tab takes the best one, then the next
            field_13328.clear();
            field_13328.addAll(a.results());
            field_13327 = 0;
            field_13325 = true;
            method_12183();
        }
    }
}
