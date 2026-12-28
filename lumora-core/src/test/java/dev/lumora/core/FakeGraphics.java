package dev.lumora.core;

import dev.lumora.api.render.HudGraphics;
import dev.lumora.api.render.TextureRef;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/** Records drawing calls; 6 px per character, 9 px lines. Checks push/pop balance. */
public final class FakeGraphics implements HudGraphics {
    public final List<String> texts = new ArrayList<>();
    /** "namespace:path" of every texture drawn. */
    public final List<String> textures = new ArrayList<>();
    /** x and y of every text, untransformed. */
    public final List<int[]> textAt = new ArrayList<>();
    /** The same moved by the translations around it, for small texts and overlays. */
    public final List<int[]> textOnScreen = new ArrayList<>();
    /** Texts whose width was asked for. */
    public final List<String> measured = new ArrayList<>();
    private final List<float[]> origins = new ArrayList<>();
    private float originX;
    private float originY;
    public int fills;
    /** x1, y1, x2, y2 of every plain fill (untransformed coordinates). */
    public final List<int[]> rects = new ArrayList<>();
    public int depth;
    public int maxDepth;
    public float tx;
    public float ty;

    @Override
    public int textWidth(String text) {
        measured.add(text);
        return text.length() * 6;
    }

    @Override
    public int lineHeight() {
        return 9;
    }

    @Override
    public void text(String text, int x, int y, int color, boolean shadow) {
        texts.add(text);
        textAt.add(new int[]{x, y});
        textOnScreen.add(new int[]{(int) originX + x, (int) originY + y});
    }

    @Override
    public void fill(int x1, int y1, int x2, int y2, int color) {
        fills++;
        rects.add(new int[]{x1, y1, x2, y2});
    }

    @Override
    public void texture(TextureRef texture, int x, int y, int width, int height, float u, float v, int regionWidth, int regionHeight,
                        int textureWidth, int textureHeight) {
        fills++;
        textures.add(texture.namespace() + ":" + texture.path());
    }

    @Override
    public void push() {
        depth++;
        maxDepth = Math.max(maxDepth, depth);
        origins.add(new float[]{originX, originY});
    }

    @Override
    public void pop() {
        depth--;
        if (depth < 0) {
            throw new IllegalStateException("pop without push");
        }
        float[] before = origins.remove(origins.size() - 1);
        originX = before[0];
        originY = before[1];
    }

    @Override
    public void translate(float x, float y) {
        translations.add(new float[]{x, y});
        tx += x;
        ty += y;
        originX += x;
        originY += y;
    }

    @Override
    public void scale(float x, float y) {
    }

    /** Scissor areas opened so far (x1, y1, x2, y2). */
    public final List<int[]> scissors = new ArrayList<>();
    /** Every translate call (x, y). */
    public final List<float[]> translations = new ArrayList<>();

    @Override
    public void enableScissor(int x1, int y1, int x2, int y2) {
        scissors.add(new int[]{x1, y1, x2, y2});
    }

    @Override
    public void disableScissor() {
    }

    @Override
    public <T> Optional<T> unwrap(Class<T> type) {
        return Optional.empty();
    }
}
