package dev.lumora.core.cosmetics;

import dev.lumora.core.cosmetics.model.CosmeticMesh;
import dev.lumora.core.cosmetics.model.MeshBuilder;

/**
 * The point that stays where it is when the player makes a cosmetic larger or turns it: where it touches the player,
 * so a big hat still sits on the head and big glasses still sit on the nose. Blocks in the part's own space, y down
 * (head, body and root begin at the neck, one pixel is 1/16).
 */
final class CosmeticPivot {
    private static final float PX = 1 / 16f;
    /** The feet below the neck. */
    private static final float FEET = 24 * PX;

    private CosmeticPivot() {
    }

    /** One point per {@link AttachPoint} (by ordinal), {@code null} for parts without anything on them. */
    static float[][] of(CosmeticDefinition d) {
        CosmeticMesh rest = new MeshBuilder(d.model()).build(null);
        AttachPoint[] points = AttachPoint.values();
        float[][] out = new float[points.length][];
        float[] b = new float[6];
        for (AttachPoint p : points) {
            if (rest.bounds(p, b)) {
                out[p.ordinal()] = d.follow() != null ? new float[] {0, 1.501f, 0} : of(CosmeticSlot.of(d.slot()), b);
            }
        }
        if (d.sparks() != null) {
            AttachPoint p = d.sparks().attach;
            float[] box = {0, (24 - d.sparks().high) * PX, 0, 0, (24 - d.sparks().low) * PX, 0};
            if (out[p.ordinal()] == null) {
                out[p.ordinal()] = d.follow() != null ? new float[] {0, 1.501f, 0} : of(CosmeticSlot.of(d.slot()), box);
            }
        }
        return out;
    }

    private static float[] of(CosmeticSlot slot, float[] b) {
        float cx = (b[0] + b[3]) / 2;
        float cy = (b[1] + b[4]) / 2;
        float cz = (b[2] + b[5]) / 2;
        float bottom = b[4];
        if (slot == null) {
            return new float[] {cx, cy, cz};
        }
        return switch (slot) {
            // a hat grows up from its brim, what covers the head from the middle of the head
            case HEAD, EARS -> new float[] {0, Math.max(-8 * PX, Math.min(-4 * PX, bottom)), 0};
            case FACE, EYES, FOREHEAD -> new float[] {0, cy, -4 * PX};
            case CHEST -> new float[] {0, cy, -2 * PX};
            case BACK -> new float[] {0, cy, 2 * PX};
            case WINGS -> new float[] {0, 4 * PX, 2 * PX};
            case CAPE -> new float[] {0, 0, 2 * PX};
            case NECK, SHOULDERS, WAIST -> new float[] {0, cy, 0};
            case ABOVE_HEAD, BEHIND_HEAD, AROUND -> new float[] {0, cy, cz};
            case FEET, SHOULDER_PET -> new float[] {cx, bottom, cz};
            case GROUND, PARTICLES, PET, COMPANION -> new float[] {0, FEET, 0};
            default -> new float[] {cx, cy, cz};
        };
    }
}
