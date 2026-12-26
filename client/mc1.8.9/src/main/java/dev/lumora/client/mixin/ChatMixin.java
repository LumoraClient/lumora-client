package dev.lumora.client.mixin;

import dev.lumora.core.extras.ChatModule;
import net.minecraft.client.gui.hud.ChatHud;
import net.minecraft.client.gui.hud.ChatHudLine;
import net.minecraft.client.util.Texts;
import net.minecraft.text.Text;
import net.minecraft.util.math.MathHelper;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.Constant;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.ModifyConstant;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Lumora chat module: timestamps, counted repeats, empty messages, chat size, background, text shadow, fade time and history. */
@Mixin(ChatHud.class)
public abstract class ChatMixin {
    @Shadow
    @Final
    private List<ChatHudLine> messages;

    @Shadow
    @Final
    private List<ChatHudLine> visibleMessages;

    @Shadow
    @Final
    private net.minecraft.client.MinecraftClient client;

    /** Entries of Lumora's chat windows for messages with an id. */
    @Unique
    private final Map<Integer, Long> lumora$byId = new HashMap<>();

    @Shadow
    public abstract int getWidth();

    @Shadow
    public abstract float getChatScale();

    @Shadow
    public void reset() {
        throw new AssertionError("mixin");
    }

    @ModifyVariable(method = "addMessage(Lnet/minecraft/text/Text;)V", at = @At("HEAD"), argsOnly = true, ordinal = 0)
    private Text lumora$chat(Text message) {
        return message == null ? null : (Text) ChatModule.incoming(message, message.asUnformattedString(), this::lumora$remove);
    }

    /** "Hide empty messages". */
    @Inject(method = "addMessage(Lnet/minecraft/text/Text;)V", at = @At("HEAD"), cancellable = true)
    private void lumora$hide(Text message, CallbackInfo ci) {
        if (message != null && ChatModule.hidden(message.asUnformattedString())) {
            ci.cancel();
        }
    }

    /** Takes out a line that the new one counts ("(2)"); {@code redraw}: Minecraft draws the chat itself. */
    @Unique
    private void lumora$remove(Object content, boolean redraw) {
        for (int i = 0; i < messages.size(); i++) {
            if (messages.get(i).getText() != content) {
                continue;
            }
            ChatHudLine line = messages.remove(i); // newest first
            if (redraw && !(i == 0 && lumora$removeNewest(line))) {
                reset();
            }
            return;
        }
    }

    /**
     * Takes the newest message off the screen without wrapping a long history again. The wrapped lines have no link to
     * their message, so they are counted by wrapping it once more; false if they do not fit together.
     */
    @Unique
    private boolean lumora$removeNewest(ChatHudLine message) {
        int n = Texts.wrapLines(message.getText(), MathHelper.floor((float) getWidth() / getChatScale()), client.textRenderer, false, false).size();
        if (n > visibleMessages.size()) {
            return false;
        }
        List<ChatHudLine> own = visibleMessages.subList(0, n);
        for (ChatHudLine line : own) {
            if (line.getCreationTick() != message.getCreationTick() || line.getId() != message.getId()) {
                return false;
            }
        }
        own.clear();
        return true;
    }

    /**
     * Messages with an id replace the one before (the list of Tab completions); they do not come through the method above,
     * so Lumora's chat windows get them here. Nothing is counted, stamped or saved.
     */
    @Inject(method = "addMessage(Lnet/minecraft/text/Text;I)V", at = @At("HEAD"))
    private void lumora$withId(Text message, int id, CallbackInfo ci) {
        if (id != 0 && message != null && ChatModule.drawsChat()) {
            long before = lumora$byId.getOrDefault(id, -1L);
            lumora$byId.put(id, ChatModule.windows().store().add(message, message.asUnformattedString(), null, null,
                    System.currentTimeMillis(), before, Integer.MAX_VALUE).id());
        }
    }

    // --- Lumora chat module: size, background, text shadow, fade time, history

    @Shadow
    public abstract boolean isChatFocused();

    @Inject(method = "getWidth()I", at = @At("HEAD"), cancellable = true)
    private void lumora$width(CallbackInfoReturnable<Integer> cir) {
        int w = ChatModule.width();
        if (w > 0) {
            cir.setReturnValue(w);
        }
    }

    @Inject(method = "getHeight()I", at = @At("HEAD"), cancellable = true)
    private void lumora$height(CallbackInfoReturnable<Integer> cir) {
        int h = ChatModule.height(isChatFocused());
        if (h > 0) {
            cir.setReturnValue(h);
        }
    }

    @ModifyConstant(method = "addMessage(Lnet/minecraft/text/Text;IIZ)V", constant = @Constant(intValue = 100))
    private int lumora$history(int max) {
        return ChatModule.history(max);
    }

    /** Line background: Minecraft uses half the text alpha (chat opacity and fading); Lumora's opacity replaces the half. */
    @ModifyArg(method = "render(I)V", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/hud/ChatHud;fill(IIIII)V", ordinal = 0), index = 4)
    private int lumora$background(int color) {
        int alpha = Math.min(255, (int) Math.round((color >>> 24) * 2 * ChatModule.backgroundOpacity(0.5)));
        return (alpha << 24) | (color & 0xFFFFFF);
    }

    @ModifyConstant(method = "render(I)V", constant = @Constant(intValue = 200))
    private int lumora$visible(int ticks) {
        return ChatModule.fadeTicks(ticks);
    }

    @ModifyConstant(method = "render(I)V", constant = @Constant(doubleValue = 200.0))
    private double lumora$fade(double ticks) {
        return ChatModule.fadeTicks(ticks);
    }

    @Redirect(method = "render(I)V", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/font/TextRenderer;drawWithShadow(Ljava/lang/String;FFI)I"))
    private int lumora$text(net.minecraft.client.font.TextRenderer font, String text, float x, float y, int color) {
        if (dev.lumora.client.render.NameFxText.chat(font, text, x, y, color, ChatModule.textShadow())) {
            return 0; // names with an animation (cosmetics) stand in it
        }
        return font.draw(text, x, y, color, ChatModule.textShadow());
    }

    // --- Lumora chat windows (tabs, windows, heads) instead of Minecraft's chat

    @Inject(method = "render(I)V", at = @At("HEAD"), cancellable = true)
    private void lumora$windows(int ticks, org.spongepowered.asm.mixin.injection.callback.CallbackInfo ci) {
        if (ChatModule.drawsChat()) {
            dev.lumora.client.compat.GuiGraphics g = dev.lumora.client.compat.GuiGraphics.create();
            dev.lumora.client.api.McHudGraphics hud = dev.lumora.client.api.LumoraRuntime.graphics(g);
            hud.push();
            hud.translate(0, -(g.guiHeight() - 48)); // Minecraft moved the chat down to its place
            ChatModule.renderChat(hud, g.guiWidth(), g.guiHeight(), isChatFocused());
            hud.pop();
            ci.cancel();
        }
    }

    /** Lumora chat windows: Minecraft's own lines are not on screen, so neither hover texts nor clicks find them. */
    @Inject(method = "getTextAt", at = @At("HEAD"), cancellable = true)
    private void lumora$noText(int x, int y, org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable<net.minecraft.text.Text> cir) {
        if (ChatModule.drawsChat()) {
            cir.setReturnValue(null);
        }
    }

    @Inject(method = "clear()V", at = @At("HEAD"), cancellable = true)
    private void lumora$cleared(org.spongepowered.asm.mixin.injection.callback.CallbackInfo ci) {
        // F3+D and the title screen clear the chat in the same way; without a world it is the title screen
        if (ChatModule.chatCleared(net.minecraft.client.MinecraftClient.getInstance().world == null)) {
            ci.cancel(); // "Keep when leaving": the chat stays
        }
    }
}
