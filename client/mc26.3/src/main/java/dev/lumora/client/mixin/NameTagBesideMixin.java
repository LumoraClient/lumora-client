package dev.lumora.client.mixin;

import dev.lumora.client.render.NameTagIcons;
import net.minecraft.client.gui.Font;
import net.minecraft.client.renderer.SubmitNodeCollection;
import net.minecraft.client.renderer.feature.TextFeatureRenderer;
import net.minecraft.client.renderer.feature.phase.TranslucentFeatureRenderPhase;
import net.minecraft.util.FormattedCharSequence;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * Addon icons beside the name tag instead of inside it: for every part of the name tag (normal and see-through) built
 * while an icon is pending ({@link NameTagIcons#current()}), the icon is submitted as its own text right of the box,
 * without a background, into the same phase as that part.
 */
@Mixin(SubmitNodeCollection.class)
public abstract class NameTagBesideMixin {
    @Shadow
    @Final
    public TranslucentFeatureRenderPhase seeThrough;

    @Shadow
    private static TextFeatureRenderer.Submit nameTag(Matrix4f pose, float x, float y, FormattedCharSequence text, int light, int color,
            int background, Font.DisplayMode mode) {
        throw new AssertionError();
    }

    @Shadow
    private void submitNameTagPart(TextFeatureRenderer.Submit submit) {
        throw new AssertionError();
    }

    @Redirect(method = "submitNameTag", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/SubmitNodeCollection;nameTag(Lorg/joml/Matrix4f;FFLnet/minecraft/util/FormattedCharSequence;IIILnet/minecraft/client/gui/Font$DisplayMode;)Lnet/minecraft/client/renderer/feature/TextFeatureRenderer$Submit;"))
    private TextFeatureRenderer.Submit lumora$nameBeside(Matrix4f pose, float x, float y, FormattedCharSequence text, int light, int color,
            int background, Font.DisplayMode mode) {
        NameTagIcons.Text icon = NameTagIcons.current();
        if (icon != null) {
            // the name starts at -width/2, so its end is at -x
            var beside = nameTag(pose, -x + NameTagIcons.GAP, y, icon.order(), light, color, 0, mode);
            if (mode == Font.DisplayMode.SEE_THROUGH) {
                seeThrough.submit(beside);
            } else {
                submitNameTagPart(beside);
            }
        }
        // the core's icon (Lumora Badge) left of the name, which starts at x
        NameTagIcons.Text lead = NameTagIcons.leading();
        if (lead != null) {
            var leadFont = net.minecraft.client.Minecraft.getInstance().font;
            var before = nameTag(pose, x - NameTagIcons.GAP - lead.width(leadFont), y, lead.order(), light, color, 0, mode);
            if (mode == Font.DisplayMode.SEE_THROUGH) {
                seeThrough.submit(before);
            } else {
                submitNameTagPart(before);
            }
        }
        // lines above and below the name (Lumora API 1.7 NameTags.Lines): like the name itself, with its box
        for (int i = 0; i < 2; i++) {
            NameTagIcons.Text line = i == 0 ? NameTagIcons.above() : NameTagIcons.below();
            if (line == null) {
                continue;
            }
            var font = net.minecraft.client.Minecraft.getInstance().font;
            var part = lumora$styled(pose, -line.width(font) / 2f, y + (i == 0 ? -NameTagIcons.LINE : NameTagIcons.LINE), line.order(), light,
                    color, background, mode);
            if (mode == Font.DisplayMode.SEE_THROUGH) {
                seeThrough.submit(part);
            } else {
                submitNameTagPart(part);
            }
        }
        var fx = NameTagIcons.effect();
        if (fx == null) {
            return lumora$styled(pose, x, y, text, light, color, background, mode);
        }
        // animated name: the box is submitted here, then the characters one by one; Minecraft submits an empty text
        lumora$submit(lumora$styled(pose, x, y, text, light, dev.lumora.client.render.NameFxText.HIDDEN, background, mode), mode);
        dev.lumora.client.render.NameFxText.draw(net.minecraft.client.Minecraft.getInstance().font, text, fx, NameTagIcons.effectName(), x, y, color,
                (glyph, style, gx, gy, z, c, main) -> lumora$submit(new TextFeatureRenderer.Submit(new Matrix4f(pose).translate(0, 0, z), mode, light,
                        new TextFeatureRenderer.Content.Text(gx, gy, FormattedCharSequence.forward(glyph, style),
                                main && dev.lumora.core.extras.NameTagsModule.shadow(false, mode == Font.DisplayMode.SEE_THROUGH), c, 0, 0)), mode));
        return nameTag(pose, x, y, FormattedCharSequence.EMPTY, light, color, 0, mode);
    }

    @org.spongepowered.asm.mixin.Unique
    private void lumora$submit(TextFeatureRenderer.Submit part, Font.DisplayMode mode) {
        if (mode == Font.DisplayMode.SEE_THROUGH) {
            seeThrough.submit(part);
        } else {
            submitNameTagPart(part);
        }
    }

    /**
     * A text part of the name tag as Minecraft builds it ({@code nameTag}), with the text shadow and background of the
     * module "Name Tags" (unchanged while it is off).
     */
    @org.spongepowered.asm.mixin.Unique
    private static TextFeatureRenderer.Submit lumora$styled(Matrix4f pose, float x, float y, FormattedCharSequence text, int light, int color,
            int background, Font.DisplayMode mode) {
        boolean shadow = dev.lumora.core.extras.NameTagsModule.shadow(false, mode == Font.DisplayMode.SEE_THROUGH);
        int box = dev.lumora.core.extras.NameTagsModule.background(background);
        return new TextFeatureRenderer.Submit(pose, mode, light, new TextFeatureRenderer.Content.Text(x, y, text, shadow, color, box, 0));
    }
}
