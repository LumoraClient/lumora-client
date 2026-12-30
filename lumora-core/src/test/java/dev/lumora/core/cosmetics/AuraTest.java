package dev.lumora.core.cosmetics;

import dev.lumora.core.cosmetics.model.CosmeticMesh;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The auras, and what glows in general: equally bright from every side and drawn after everything else. */
class AuraTest {
    private final List<String> warnings = new ArrayList<>();
    private final CosmeticRegistry registry = new CosmeticRegistry(warnings::add);
    private final Cosmetics cosmetics;

    AuraTest() {
        registry.loadBuiltIn();
        cosmetics = new Cosmetics(registry, new CosmeticsState(null));
        cosmetics.worker(Runnable::run);
    }

    private PlayerFrame frame(String... ids) {
        cosmetics.setPreview(List.of(ids));
        PlayerInput in = new PlayerInput();
        in.id = UUID.randomUUID();
        in.self = true;
        in.preview = true;
        return cosmetics.frame(in);
    }

    @Test
    void whatGlowsLooksUpEverywhere() {
        for (String id : List.of("flame_aura", "enchanted_aura", "cyber_visor")) {
            CosmeticMesh mesh = frame(id).item(0).mesh();
            assertTrue(mesh.totalVertices() > 0, id);
            for (AttachPoint p : AttachPoint.values()) {
                for (int v = 0; v < mesh.vertices(p); v++) {
                    int o = v * CosmeticMesh.STRIDE;
                    assertEquals(0, mesh.data(p)[o + 5], id);
                    assertEquals(-1, mesh.data(p)[o + 6], id);
                    assertEquals(0, mesh.data(p)[o + 7], id);
                }
            }
        }
        assertEquals(List.of(), warnings);
    }

    @Test
    void whatGlowsIsDrawnLast() {
        PlayerFrame f = frame("flame_aura", "straw_hat", "cyber_visor", "sneakers", "enchanted_aura");
        assertEquals(5, f.count());
        List<Boolean> glows = new ArrayList<>();
        for (int i = 0; i < f.count(); i++) {
            glows.add(f.item(i).render() == RenderMode.EMISSIVE);
        }
        assertEquals(List.of(false, false, true, true, true), glows);
    }

    @Test
    void theirPlacesAndColours() {
        assertEquals(CosmeticSlot.GROUND.id(), registry.cosmetic("flame_aura").slot());
        assertEquals(CosmeticSlot.PARTICLES.id(), registry.cosmetic("enchanted_aura").slot());
        assertEquals(List.of("orange", "blue", "green"), registry.cosmetic("flame_aura").variants().stream().map(CosmeticDefinition.Variant::id).toList());
        assertEquals(List.of("purple", "cyan", "gold"), registry.cosmetic("enchanted_aura").variants().stream().map(CosmeticDefinition.Variant::id).toList());
    }
}
