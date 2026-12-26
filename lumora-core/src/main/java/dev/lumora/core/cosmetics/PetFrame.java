package dev.lumora.core.cosmetics;

import dev.lumora.core.cosmetics.model.CosmeticMesh;

/**
 * The own pets of this frame at their places in the world, for first person, where Minecraft does not draw the player
 * they are otherwise drawn with. A copy: whatever builds the player again later in the same frame (the figure in the
 * inventory) does not change it. Owned by the core and reused; valid until the next {@link Cosmetics#pets}.
 */
public final class PetFrame {
    /** One pet to draw at {@link #x}, {@link #y}, {@link #z}. */
    public static final class Pet {
        private float[] data = new float[0];
        private int vertices;
        private String texture;
        private RenderMode render;
        private int color;
        private double x;
        private double y;
        private double z;
        /** The packed light at its place, filled in by the version. */
        public int light;

        /** Its vertices as in {@link CosmeticMesh}, but in blocks from its place and along the axes of the world (y up). */
        public float[] data() {
            return data;
        }

        public int vertices() {
            return vertices;
        }

        /** Texture id {@code namespace:path}. */
        public String texture() {
            return texture;
        }

        public RenderMode render() {
            return render;
        }

        /** As {@link PlayerFrame.Item#color}. */
        public int color() {
            return color;
        }

        public double x() {
            return x;
        }

        public double y() {
            return y;
        }

        public double z() {
            return z;
        }
    }

    private Pet[] pets = new Pet[0];
    private int count;

    /** Number of pets to draw. */
    public int count() {
        return count;
    }

    public Pet pet(int index) {
        return pets[index];
    }

    void clear() {
        count = 0;
    }

    void add(Follower follower, CosmeticMesh mesh, String texture, RenderMode render, int color) {
        if (mesh.isEmpty()) {
            return;
        }
        if (count == pets.length) {
            pets = java.util.Arrays.copyOf(pets, count + 2);
            for (int i = count; i < pets.length; i++) {
                pets[i] = new Pet();
            }
        }
        Pet p = pets[count++];
        p.data = follower.standing(mesh, p.data);
        p.vertices = mesh.totalVertices();
        p.texture = texture;
        p.render = render;
        p.color = color;
        p.x = follower.x();
        p.y = follower.y();
        p.z = follower.z();
    }
}
