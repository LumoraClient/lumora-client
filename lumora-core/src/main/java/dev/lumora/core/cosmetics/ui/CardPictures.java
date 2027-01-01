package dev.lumora.core.cosmetics.ui;

import dev.lumora.api.render.TextureRef;
import dev.lumora.core.cosmetics.CosmeticDefinition;
import dev.lumora.core.cosmetics.CosmeticPicture;
import dev.lumora.core.cosmetics.CosmeticRegistry;
import dev.lumora.core.cosmetics.CosmeticsState;
import dev.lumora.core.cosmetics.EmoteDefinition;
import dev.lumora.social.PlayerSkins;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.IntSupplier;

/**
 * The pictures on the cards of the cosmetics and the emotes. Each is computed on another thread when its card is first seen, uploaded
 * once and kept until the cosmetic looks different or the card has another size; until the new one is there the old one stays.
 * One texture per card. Render thread only.
 */
public final class CardPictures {
    /** Uploads per frame at most. */
    private static final int PER_FRAME = 4;

    /** Registers pixels (ARGB) as a texture; {@code false} if this version cannot. */
    public interface Uploader {
        boolean upload(String path, int width, int height, int[] argb);
    }

    /** What a picture shows; {@code skin}: whether that of the named player is there yet. */
    private record Look(CosmeticsState.Options options, PlayerSkins.State skin, int width, int height) {
    }

    private static final class Entry {
        Look shown;
        TextureRef texture;
        Look making;
        CompletableFuture<int[]> made;
    }

    private final CosmeticPicture painter;
    private final Uploader uploader;
    private final Executor worker;
    private final IntSupplier scale;
    private final Map<String, Entry> entries = new HashMap<>();
    private boolean unsupported;
    private int uploads;

    /**
     * @param worker runs one task at a time
     * @param scale  pixels of the window per unit of the menu
     */
    public CardPictures(CosmeticRegistry registry, Uploader uploader, Executor worker, IntSupplier scale) {
        this.painter = new CosmeticPicture(registry);
        this.uploader = uploader;
        this.worker = worker;
        this.scale = scale;
    }

    /** To be called once per frame before {@link #draw}. */
    void begin() {
        uploads = 0;
    }

    /** Draws the picture if it is there; {@code false} if there is none to wait for either. */
    boolean draw(dev.lumora.api.render.HudGraphics g, CosmeticDefinition d, CosmeticsState.Options o, int x, int y, int w, int h) {
        if (unsupported || d.model() == null || w <= 0 || h <= 0) {
            return false;
        }
        int s = scale();
        Look look = new Look(o.withSpeed(100), d.skin() && o.skin() != null ? PlayerSkins.of(o.skin()).state() : null, w * s, h * s);
        return draw(g, d.id(), look, () -> painter.draw(d, look.options, look.width, look.height), x, y, w, h);
    }

    /** The same for an emote. */
    boolean draw(dev.lumora.api.render.HudGraphics g, EmoteDefinition e, int x, int y, int w, int h) {
        if (unsupported || w <= 0 || h <= 0) {
            return false;
        }
        int s = scale();
        Look look = new Look(null, null, w * s, h * s);
        return draw(g, "emote/" + e.id(), look, () -> painter.draw(e, look.width, look.height), x, y, w, h);
    }

    private int scale() {
        return Math.max(1, Math.min(4, scale.getAsInt()));
    }

    private boolean draw(dev.lumora.api.render.HudGraphics g, String key, Look look, java.util.function.Supplier<int[]> paint, int x, int y, int w, int h) {
        Entry e = entries.computeIfAbsent(key, id -> new Entry());
        if (e.made != null && e.made.isDone() && uploads < PER_FRAME) {
            finish(key, e);
        }
        if (e.made == null && !look.equals(e.shown)) {
            e.making = look;
            e.made = CompletableFuture.supplyAsync(paint, worker);
        }
        if (e.texture != null) {
            g.texture(e.texture, x, y, w, h, e.shown.width, e.shown.height);
            return true;
        }
        return e.made != null;
    }

    private void finish(String key, Entry e) {
        int[] pixels = e.made.isCompletedExceptionally() ? null : e.made.join();
        e.made = null;
        e.shown = e.making;
        e.texture = null;
        if (pixels != null) {
            String path = "cosmetics/card/" + key.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_./-]", "_");
            uploads++;
            if (uploader.upload(path, e.shown.width, e.shown.height, pixels)) {
                e.texture = new TextureRef("lumora", path);
            } else {
                unsupported = true;
            }
        }
    }
}
