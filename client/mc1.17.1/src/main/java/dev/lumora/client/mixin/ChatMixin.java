package dev.lumora.client.mixin;

import dev.lumora.core.extras.ChatModule;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.ChatComponent;
import net.minecraft.client.gui.components.ComponentRenderUtils;
import net.minecraft.client.GuiMessage;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.util.Mth;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.Constant;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyConstant;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.List;

/** Lumora chat module: timestamps, counted repeats, empty messages, chat size, background, text shadow, fade time and history. */
@Mixin(ChatComponent.class)
public abstract class ChatMixin {
    @Shadow
    @Final
    private List<GuiMessage<Component>> allMessages;

    @Shadow
    @Final
    private List<GuiMessage<FormattedCharSequence>> trimmedMessages;

    @Shadow
    private int chatScrollbarPos;

    @Shadow
    private boolean newMessageSinceScroll;

    @Shadow
    public void rescaleChat() {
        throw new AssertionError("mixin");
    }

    @Shadow
    public int getWidth() {
        throw new AssertionError("mixin");
    }

    @Shadow
    public double getScale() {
        throw new AssertionError("mixin");
    }

    // only new messages come through this method; wrapping the list again (rescaleChat) uses the private one with the time
    @ModifyVariable(method = "addMessage(Lnet/minecraft/network/chat/Component;)V", at = @At("HEAD"), argsOnly = true, ordinal = 0)
    private Component lumora$chat(Component message) {
        return message == null ? null : (Component) ChatModule.incoming(message, message.getString(), this::lumora$remove);
    }

    /** "Hide empty messages". */
    @Inject(method = "addMessage(Lnet/minecraft/network/chat/Component;)V", at = @At("HEAD"), cancellable = true)
    private void lumora$hide(Component message, CallbackInfo ci) {
        if (message != null && ChatModule.hidden(message.getString())) {
            ci.cancel();
        }
    }

    /** Takes out a line that the new one counts ("(2)"); {@code redraw}: Minecraft draws the chat itself. */
    @Unique
    private void lumora$remove(Object content, boolean redraw) {
        for (int i = 0; i < allMessages.size(); i++) {
            if (allMessages.get(i).getMessage() != content) {
                continue;
            }
            GuiMessage<Component> message = allMessages.remove(i); // newest first
            if (redraw && i == 0) {
                // the newest message: only its own lines go (wrapping a long history again would take too long); they carry
                // no mark where a message ends, and others of the same tick have the same time, so count them
                int lines = ComponentRenderUtils.wrapComponents(message.getMessage(), Mth.floor(getWidth() / getScale()), Minecraft.getInstance().font).size();
                while (lines-- > 0 && !trimmedMessages.isEmpty() && trimmedMessages.get(0).getAddedTime() == message.getAddedTime()) {
                    trimmedMessages.remove(0);
                }
            } else if (redraw) {
                int scroll = chatScrollbarPos;
                boolean unread = newMessageSinceScroll;
                rescaleChat(); // also scrolls to the newest message
                chatScrollbarPos = scroll;
                newMessageSinceScroll = unread;
            }
            return;
        }
    }

    // --- Lumora chat module: size, background, text shadow, fade time, history

    @Shadow
    private boolean isChatFocused() {
        throw new AssertionError("mixin");
    }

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

    @ModifyConstant(method = "addMessage(Lnet/minecraft/network/chat/Component;IIZ)V", constant = @Constant(intValue = 100))
    private int lumora$history(int max) {
        return ChatModule.history(max);
    }

    @Redirect(method = "render(Lcom/mojang/blaze3d/vertex/PoseStack;I)V", at = @At(value = "FIELD", target = "Lnet/minecraft/client/Options;textBackgroundOpacity:D", opcode = org.objectweb.asm.Opcodes.GETFIELD))
    private double lumora$opacity(net.minecraft.client.Options options) {
        return ChatModule.backgroundOpacity(options.textBackgroundOpacity);
    }

    @ModifyConstant(method = "getTimeFactor", constant = @Constant(doubleValue = 200.0))
    private static double lumora$fade(double ticks) {
        return ChatModule.fadeTicks(ticks);
    }

    @ModifyConstant(method = "render(Lcom/mojang/blaze3d/vertex/PoseStack;I)V", constant = @Constant(intValue = 200))
    private int lumora$visible(int ticks) {
        return ChatModule.fadeTicks(ticks);
    }

    @Redirect(method = "render(Lcom/mojang/blaze3d/vertex/PoseStack;I)V", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/Font;drawShadow(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/util/FormattedCharSequence;FFI)I"))
    private int lumora$text(net.minecraft.client.gui.Font font, com.mojang.blaze3d.vertex.PoseStack pose, net.minecraft.util.FormattedCharSequence text, float x, float y, int color) {
        if (dev.lumora.client.render.NameFxText.chat(pose, font, text, x, y, color, ChatModule.textShadow())) {
            return 0; // names with an animation (cosmetics) stand in it
        }
        return ChatModule.textShadow() ? font.drawShadow(pose, text, x, y, color) : font.draw(pose, text, x, y, color);
    }

    // --- Lumora chat windows (tabs, windows, heads) instead of Minecraft's chat

    @Inject(method = "render(Lcom/mojang/blaze3d/vertex/PoseStack;I)V", at = @At("HEAD"), cancellable = true)
    private void lumora$windows(com.mojang.blaze3d.vertex.PoseStack pose, int ticks, org.spongepowered.asm.mixin.injection.callback.CallbackInfo ci) {
        if (ChatModule.drawsChat()) {
            dev.lumora.client.compat.GuiGraphics g = dev.lumora.client.compat.GuiGraphics.of(pose);
            dev.lumora.client.api.McHudGraphics hud = dev.lumora.client.api.LumoraRuntime.graphics(g);
            hud.push();
            hud.translate(0, -(g.guiHeight() - 48)); // Minecraft moved the chat down to its place
            ChatModule.renderChat(hud, g.guiWidth(), g.guiHeight(), isChatFocused());
            hud.pop();
            ci.cancel();
        }
    }

    /** Lumora chat windows: Minecraft's own lines are not on screen, so neither hover texts nor clicks find them. */
    @Inject(method = "getClickedComponentStyleAt", at = @At("HEAD"), cancellable = true)
    private void lumora$noStyle(double x, double y, org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable<net.minecraft.network.chat.Style> cir) {
        if (ChatModule.drawsChat()) {
            cir.setReturnValue(null);
        }
    }

    @Inject(method = "handleChatQueueClicked", at = @At("HEAD"), cancellable = true)
    private void lumora$noQueue(double x, double y, org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable<Boolean> cir) {
        if (ChatModule.drawsChat()) {
            cir.setReturnValue(false);
        }
    }

    @Inject(method = "clearMessages", at = @At("HEAD"), cancellable = true)
    private void lumora$cleared(boolean history, org.spongepowered.asm.mixin.injection.callback.CallbackInfo ci) {
        if (ChatModule.chatCleared(history)) {
            ci.cancel(); // "Keep when leaving": the chat stays
        }
    }
}
