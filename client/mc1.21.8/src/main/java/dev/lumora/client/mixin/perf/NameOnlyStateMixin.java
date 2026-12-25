package dev.lumora.client.mixin.perf;

import dev.lumora.client.perf.NameOnly;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

/** Carries "only the name tag" from extraction to drawing (written at every extraction: states are reused). */
@Mixin(EntityRenderState.class)
public abstract class NameOnlyStateMixin implements NameOnly {
    @Unique
    private boolean lumora$nameOnly;

    @Override
    public boolean lumora$nameOnly() {
        return lumora$nameOnly;
    }

    @Override
    public void lumora$nameOnly(boolean nameOnly) {
        lumora$nameOnly = nameOnly;
    }
}
