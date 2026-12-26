package dev.lumora.client.mixin;

import dev.lumora.client.render.NameTagIcons;
import net.minecraft.client.renderer.SubmitNodeStorage;
import net.minecraft.client.renderer.feature.NameTagFeatureRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

import java.util.List;

/**
 * Addon icons beside the name tag instead of inside it: next to every part of the name tag (see-through and normal)
 * that is stored while an icon is pending ({@link NameTagIcons#current()}), the icon is stored as its own text right
 * of the box, without a background.
 */
@Mixin(NameTagFeatureRenderer.Storage.class)
public abstract class NameTagBesideMixin {
    @Redirect(method = "add", at = @At(value = "INVOKE", target = "Ljava/util/List;add(Ljava/lang/Object;)Z"))
    private boolean lumora$addBeside(List<Object> list, Object submit) {
        var fx = NameTagIcons.effect();
        boolean added;
        if (fx != null && submit instanceof SubmitNodeStorage.NameTagSubmit name) {
            // animated name: the box alone, then the characters one by one
            added = list.add(new SubmitNodeStorage.NameTagSubmit(name.pose(), name.x(), name.y(), name.text(), name.lightCoords(),
                    dev.lumora.client.render.NameFxText.HIDDEN, name.backgroundColor(), name.distanceToCameraSq()));
            dev.lumora.client.render.NameFxText.draw(net.minecraft.client.Minecraft.getInstance().font, name.text().getVisualOrderText(), fx,
                    NameTagIcons.effectName(), name.x(), name.y(), name.color(), (glyph, style, gx, gy, z, c, main) ->
                            list.add(new SubmitNodeStorage.NameTagSubmit(new org.joml.Matrix4f(name.pose()).translate(0, 0, z), gx, gy,
                                    dev.lumora.client.render.NameFxText.component(glyph, style), name.lightCoords(), c, 0, name.distanceToCameraSq())));
        } else {
            added = list.add(submit);
        }
        NameTagIcons.Text icon = NameTagIcons.current();
        if (icon != null && submit instanceof SubmitNodeStorage.NameTagSubmit name) {
            // the name starts at -width/2, so its end is at -x
            list.add(new SubmitNodeStorage.NameTagSubmit(name.pose(), -name.x() + NameTagIcons.GAP, name.y(), icon.component, name.lightCoords(),
                    name.color(), 0, name.distanceToCameraSq()));
        }
        // the core's icon (Lumora Badge) left of the name, which starts at x
        NameTagIcons.Text lead = NameTagIcons.leading();
        if (lead != null && submit instanceof SubmitNodeStorage.NameTagSubmit name) {
            var font = net.minecraft.client.Minecraft.getInstance().font;
            list.add(new SubmitNodeStorage.NameTagSubmit(name.pose(), name.x() - NameTagIcons.GAP - lead.width(font), name.y(), lead.component, name.lightCoords(),
                    name.color(), 0, name.distanceToCameraSq()));
        }
        if (submit instanceof SubmitNodeStorage.NameTagSubmit name) {
            // lines above and below the name: like the name itself, with its box
            var font = net.minecraft.client.Minecraft.getInstance().font;
            NameTagIcons.Text above = NameTagIcons.above();
            if (above != null) {
                list.add(new SubmitNodeStorage.NameTagSubmit(name.pose(), -above.width(font) / 2f, name.y() - NameTagIcons.LINE, above.component,
                        name.lightCoords(), name.color(), name.backgroundColor(), name.distanceToCameraSq()));
            }
            NameTagIcons.Text below = NameTagIcons.below();
            if (below != null) {
                list.add(new SubmitNodeStorage.NameTagSubmit(name.pose(), -below.width(font) / 2f, name.y() + NameTagIcons.LINE, below.component,
                        name.lightCoords(), name.color(), name.backgroundColor(), name.distanceToCameraSq()));
            }
        }
        return added;
    }
}
