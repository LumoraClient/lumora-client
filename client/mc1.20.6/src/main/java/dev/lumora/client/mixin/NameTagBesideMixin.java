package dev.lumora.client.mixin;

import dev.lumora.client.render.NameTagIcons;
import dev.lumora.core.extras.NameTagsModule;
import org.joml.Matrix4f;
import net.minecraft.client.gui.Font;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * Addon icons beside the name tag instead of inside it: the name is drawn as usual (box sized to the name), then the
 * icon remembered by {@link PlayerNameTagMixin} right of the box without a background, in both passes (see-through and
 * normal).
 */
@Mixin(EntityRenderer.class)
public abstract class NameTagBesideMixin {
    @Redirect(method = "renderNameTag", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/gui/Font;drawInBatch(Lnet/minecraft/network/chat/Component;FFIZLorg/joml/Matrix4f;Lnet/minecraft/client/renderer/MultiBufferSource;Lnet/minecraft/client/gui/Font$DisplayMode;II)I"))
    private int lumora$drawBeside(Font font, Component text, float x, float y, int color, boolean shadow, Matrix4f pose, MultiBufferSource buffers, Font.DisplayMode mode, int background, int light) {
        var fx = NameTagIcons.effect();
        // animated name: Minecraft draws only the box, the characters follow one by one
        int result = font.drawInBatch(text, x, y, fx == null ? color : dev.lumora.client.render.NameFxText.HIDDEN, fx == null && NameTagsModule.shadow(shadow, mode == Font.DisplayMode.SEE_THROUGH), pose, buffers, mode, NameTagsModule.background(background), light);
        if (fx != null) {
            dev.lumora.client.render.NameFxText.draw(font, text.getVisualOrderText(), fx, NameTagIcons.effectName(), x, y, color, (glyph, style, gx, gy, z, c, main) -> {
                Matrix4f at = new Matrix4f(pose).translate(0, 0, z);
                font.drawInBatch(net.minecraft.util.FormattedCharSequence.forward(glyph, style), gx, gy, c,
                        main && NameTagsModule.shadow(shadow, mode == Font.DisplayMode.SEE_THROUGH), at, buffers, mode, 0, light);
            });
        }
        NameTagIcons.Text icon = NameTagIcons.current();
        if (icon != null) {
            // the name starts at -width/2, so its end is at -x
            font.drawInBatch(icon.order(), -x + NameTagIcons.GAP, y, color, shadow, pose, buffers, mode, 0, light);
        }
        // the core's icon (Lumora Badge) left of the name, which starts at x
        NameTagIcons.Text lead = NameTagIcons.leading();
        if (lead != null) {
            font.drawInBatch(lead.order(), x - NameTagIcons.GAP - lead.width(font), y, color, shadow, pose, buffers, mode, 0, light);
        }
        // lines above and below the name: like the name itself, with its box
        NameTagIcons.Text above = NameTagIcons.above();
        if (above != null) {
            font.drawInBatch(above.order(), -above.width(font) / 2f, y - NameTagIcons.LINE, color, NameTagsModule.shadow(shadow, mode == Font.DisplayMode.SEE_THROUGH), pose, buffers, mode, NameTagsModule.background(background), light);
        }
        NameTagIcons.Text below = NameTagIcons.below();
        if (below != null) {
            font.drawInBatch(below.order(), -below.width(font) / 2f, y + NameTagIcons.LINE, color, NameTagsModule.shadow(shadow, mode == Font.DisplayMode.SEE_THROUGH), pose, buffers, mode, NameTagsModule.background(background), light);
        }
        return result;
    }
}
