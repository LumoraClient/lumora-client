package dev.lumora.client.mixin;

import dev.lumora.client.render.NameFxText;
import dev.lumora.core.extras.ChatModule;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.ActiveTextCollector;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.TextAlignment;
import net.minecraft.client.gui.render.state.GuiRenderState;
import net.minecraft.client.gui.render.state.GuiTextRenderState;
import net.minecraft.util.FormattedCharSequence;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * Animated player names (cosmetics) in the lines of the chat, which draws through the GUI's text collector. Only what is
 * drawn changes: hover texts and clicks go on working with the original line. Not required: other mods may draw here too.
 */
@Mixin(targets = "net.minecraft.client.gui.GuiGraphics$RenderingTextCollector")
public abstract class ChatNamesMixin {
    @Redirect(method = "accept(Lnet/minecraft/client/gui/TextAlignment;IILnet/minecraft/client/gui/ActiveTextCollector$Parameters;Lnet/minecraft/util/FormattedCharSequence;)V",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/render/state/GuiRenderState;submitText(Lnet/minecraft/client/gui/render/state/GuiTextRenderState;)V"), require = 0)
    private void lumora$names(GuiRenderState gui, GuiTextRenderState text, TextAlignment alignment, int x, int y,
                              ActiveTextCollector.Parameters parameters, FormattedCharSequence line) {
        Font font = Minecraft.getInstance().font;
        if (!NameFxText.chat(font, line, alignment.calculateLeft(x, font, line), y, parameters, ChatModule.textShadow(true), gui::submitText)) {
            gui.submitText(text);
        }
    }
}
