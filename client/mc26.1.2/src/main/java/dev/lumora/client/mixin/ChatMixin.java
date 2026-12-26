package dev.lumora.client.mixin;

import dev.lumora.core.extras.ChatModule;
import net.minecraft.client.gui.components.ChatComponent;
import net.minecraft.client.multiplayer.chat.GuiMessage;
import net.minecraft.client.multiplayer.chat.GuiMessageSource;
import net.minecraft.client.multiplayer.chat.GuiMessageTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MessageSignature;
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
import java.util.function.Predicate;

/** Lumora chat module: timestamps, counted repeats, empty messages, chat size, background, text shadow, fade time and history. */
@Mixin(ChatComponent.class)
public abstract class ChatMixin {
    @Shadow
    @Final
    private List<GuiMessage> allMessages;

    @Shadow
    @Final
    private List<GuiMessage.Line> trimmedMessages;

    @Shadow
    private Predicate<GuiMessage> visibleMessageFilter;

    /** Player, server and client messages all come through here once; wrapping the list again does not. */
    @ModifyVariable(method = "addMessage(Lnet/minecraft/network/chat/Component;Lnet/minecraft/network/chat/MessageSignature;Lnet/minecraft/client/multiplayer/chat/GuiMessageSource;Lnet/minecraft/client/multiplayer/chat/GuiMessageTag;)V", at = @At("HEAD"), argsOnly = true, ordinal = 0)
    private Component lumora$chat(Component message, Component same, MessageSignature signature, GuiMessageSource source, GuiMessageTag tag) {
        if (message == null || !visibleMessageFilter.test(new GuiMessage(0, message, signature, source, tag))) {
            return message; // chat restricted (options, account): Minecraft leaves this message out
        }
        return (Component) ChatModule.incoming(message, message.getString(), this::lumora$remove);
    }

    /** "Hide empty messages". */
    @Inject(method = "addMessage(Lnet/minecraft/network/chat/Component;Lnet/minecraft/network/chat/MessageSignature;Lnet/minecraft/client/multiplayer/chat/GuiMessageSource;Lnet/minecraft/client/multiplayer/chat/GuiMessageTag;)V", at = @At("HEAD"), cancellable = true)
    private void lumora$hide(Component message, MessageSignature signature, GuiMessageSource source, GuiMessageTag tag, CallbackInfo ci) {
        if (message != null && ChatModule.hidden(message.getString())) {
            ci.cancel();
        }
    }

    /** Takes out a line that the new one counts ("(2)"); {@code redraw}: Minecraft draws the chat itself. */
    @Unique
    private void lumora$remove(Object content, boolean redraw) {
        for (int i = 0; i < allMessages.size(); i++) {
            GuiMessage m = allMessages.get(i);
            if (m.content() == content) {
                allMessages.remove(i);
                if (redraw) {
                    // only its own lines go (wrapping a long history again would take too long)
                    trimmedMessages.removeIf(l -> l.parent() == m);
                }
                return;
            }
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

    @ModifyConstant(method = {"addMessageToDisplayQueue", "addMessageToQueue"}, constant = @Constant(intValue = 100))
    private int lumora$history(int max) {
        return ChatModule.history(max);
    }

    @Redirect(method = "extractRenderState(Lnet/minecraft/client/gui/components/ChatComponent$ChatGraphicsAccess;IILnet/minecraft/client/gui/components/ChatComponent$DisplayMode;)V", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/OptionInstance;get()Ljava/lang/Object;"))
    private Object lumora$opacity(net.minecraft.client.OptionInstance<?> option) {
        Object value = option.get();
        if (value instanceof Double d && option == net.minecraft.client.Minecraft.getInstance().options.textBackgroundOpacity()) {
            return ChatModule.backgroundOpacity(d);
        }
        return value;
    }

    @Inject(method = "extractRenderState(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/client/gui/Font;IIILnet/minecraft/client/gui/components/ChatComponent$DisplayMode;Z)V", at = @At("HEAD"), cancellable = true)
    private void lumora$drawStart(net.minecraft.client.gui.GuiGraphicsExtractor graphics, net.minecraft.client.gui.Font font, int ticks,
                                  int mouseX, int mouseY, ChatComponent.DisplayMode mode, boolean insertions, CallbackInfo ci) {
        ChatModule.renderingChat(true);
        dev.lumora.client.render.NameFxText.drawingChat(true);
        if (ChatModule.drawsChat()) {
            // Lumora's chat windows (tabs, heads) instead of Minecraft's chat
            try {
                ChatModule.renderChat(dev.lumora.client.api.LumoraRuntime.graphics(graphics), graphics.guiWidth(), graphics.guiHeight(), mode.foreground);
            } finally {
                ChatModule.renderingChat(false);
                dev.lumora.client.render.NameFxText.drawingChat(false);
            }
            ci.cancel();
        }
    }

    /** Lumora chat windows: Minecraft's own line positions are not on screen, so clicks find nothing there. */
    @Inject(method = "captureClickableText", at = @At("HEAD"), cancellable = true)
    private void lumora$clickable(net.minecraft.client.gui.ActiveTextCollector collector, int screenHeight, int ticks,
                                  ChatComponent.DisplayMode mode, CallbackInfo ci) {
        if (ChatModule.drawsChat()) {
            ci.cancel();
        }
    }

    @Inject(method = "clearMessages", at = @At("HEAD"), cancellable = true)
    private void lumora$cleared(boolean history, CallbackInfo ci) {
        if (ChatModule.chatCleared(history)) {
            ci.cancel(); // "Keep when leaving": the chat stays
        }
    }

    @Inject(method = "extractRenderState(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/client/gui/Font;IIILnet/minecraft/client/gui/components/ChatComponent$DisplayMode;Z)V", at = @At("RETURN"))
    private void lumora$drawEnd(CallbackInfo ci) {
        ChatModule.renderingChat(false);
        dev.lumora.client.render.NameFxText.drawingChat(false);
    }
}
