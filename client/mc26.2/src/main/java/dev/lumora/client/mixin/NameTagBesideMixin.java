package dev.lumora.client.mixin;

import dev.lumora.client.render.NameTagIcons;
import net.minecraft.client.renderer.SubmitNodeCollection;
import net.minecraft.client.renderer.feature.NameTagFeatureRenderer;
import net.minecraft.client.renderer.feature.phase.SimpleFeatureRenderPhase;
import net.minecraft.client.renderer.feature.phase.TranslucentFeatureRenderPhase;
import net.minecraft.client.renderer.feature.submit.SubmitNode;
import net.minecraft.client.renderer.feature.submit.TranslucentSubmit;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * Addon icons beside the name tag instead of inside it: next to every part of the name tag (normal and see-through)
 * submitted while an icon is pending ({@link NameTagIcons#current()}), the icon is submitted as its own text right of
 * the box, without a background.
 */
@Mixin(SubmitNodeCollection.class)
public abstract class NameTagBesideMixin {
    @Redirect(method = "submitNameTag", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/feature/phase/SimpleFeatureRenderPhase;submit(Lnet/minecraft/client/renderer/feature/submit/SubmitNode;)V"))
    private void lumora$normalBeside(SimpleFeatureRenderPhase phase, SubmitNode submit) {
        if (NameTagIcons.effect() != null && submit instanceof NameTagFeatureRenderer.Submit name) {
            lumora$animated(name, phase::submit);
        } else {
            phase.submit(submit);
        }
        var icon = lumora$beside(submit);
        if (icon != null) {
            phase.submit(icon);
        }
        var lead = lumora$lead(submit);
        if (lead != null) {
            phase.submit(lead);
        }
        for (var line : lumora$lines(submit)) {
            phase.submit(line);
        }
    }

    @Redirect(method = "submitNameTag", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/feature/phase/TranslucentFeatureRenderPhase;submit(Lnet/minecraft/client/renderer/feature/submit/TranslucentSubmit;)V"))
    private void lumora$seeThroughBeside(TranslucentFeatureRenderPhase phase, TranslucentSubmit submit) {
        if (NameTagIcons.effect() != null && submit instanceof NameTagFeatureRenderer.Submit name) {
            lumora$animated(name, phase::submit);
        } else {
            phase.submit(submit);
        }
        var icon = lumora$beside(submit);
        if (icon != null) {
            phase.submit(icon);
        }
        var lead = lumora$lead(submit);
        if (lead != null) {
            phase.submit(lead);
        }
        for (var line : lumora$lines(submit)) {
            phase.submit(line);
        }
    }

    /** Animated name: the box alone, then the characters one by one. */
    private static void lumora$animated(NameTagFeatureRenderer.Submit name, java.util.function.Consumer<NameTagFeatureRenderer.Submit> out) {
        out.accept(new NameTagFeatureRenderer.Submit(name.pose(), name.x(), name.y(), name.text(), name.lightCoords(),
                dev.lumora.client.render.NameFxText.HIDDEN, name.backgroundColor(), name.displayMode()));
        dev.lumora.client.render.NameFxText.draw(net.minecraft.client.Minecraft.getInstance().font, name.text().getVisualOrderText(), NameTagIcons.effect(),
                NameTagIcons.effectName(), name.x(), name.y(), name.color(), (glyph, style, gx, gy, z, c, main) ->
                        out.accept(new NameTagFeatureRenderer.Submit(new org.joml.Matrix4f(name.pose()).translate(0, 0, z), gx, gy,
                                dev.lumora.client.render.NameFxText.component(glyph, style), name.lightCoords(), c, 0, name.displayMode())));
    }

    /** The lines above and below the name (Lumora API 1.7 NameTags.Lines): like the name itself, with its box. */
    private static java.util.List<NameTagFeatureRenderer.Submit> lumora$lines(Object submit) {
        NameTagIcons.Text above = NameTagIcons.above();
        NameTagIcons.Text below = NameTagIcons.below();
        if ((above == null && below == null) || !(submit instanceof NameTagFeatureRenderer.Submit name)) {
            return java.util.List.of();
        }
        var font = net.minecraft.client.Minecraft.getInstance().font;
        var lines = new java.util.ArrayList<NameTagFeatureRenderer.Submit>(2);
        if (above != null) {
            lines.add(new NameTagFeatureRenderer.Submit(name.pose(), -above.width(font) / 2f, name.y() - NameTagIcons.LINE, above.component, name.lightCoords(),
                    name.color(), name.backgroundColor(), name.displayMode()));
        }
        if (below != null) {
            lines.add(new NameTagFeatureRenderer.Submit(name.pose(), -below.width(font) / 2f, name.y() + NameTagIcons.LINE, below.component, name.lightCoords(),
                    name.color(), name.backgroundColor(), name.displayMode()));
        }
        return lines;
    }

    /** The core's icon (Lumora Badge) left of the name's box, or {@code null}. */
    private static NameTagFeatureRenderer.Submit lumora$lead(Object submit) {
        NameTagIcons.Text lead = NameTagIcons.leading();
        if (lead == null || !(submit instanceof NameTagFeatureRenderer.Submit name)) {
            return null;
        }
        var font = net.minecraft.client.Minecraft.getInstance().font;
        // the name starts at x
        return new NameTagFeatureRenderer.Submit(name.pose(), name.x() - NameTagIcons.GAP - lead.width(font), name.y(), lead.component, name.lightCoords(),
                name.color(), 0, name.displayMode());
    }

    /** The icon right of the name's box, or {@code null} when no icon is pending. */
    private static NameTagFeatureRenderer.Submit lumora$beside(Object submit) {
        NameTagIcons.Text icon = NameTagIcons.current();
        if (icon == null || !(submit instanceof NameTagFeatureRenderer.Submit name)) {
            return null;
        }
        // the name starts at -width/2, so its end is at -x
        return new NameTagFeatureRenderer.Submit(name.pose(), -name.x() + NameTagIcons.GAP, name.y(), icon.component, name.lightCoords(), name.color(), 0,
                name.displayMode());
    }
}
