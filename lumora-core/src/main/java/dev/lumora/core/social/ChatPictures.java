package dev.lumora.core.social;

import dev.lumora.api.render.HudGraphics;
import dev.lumora.api.render.TextureRef;
import dev.lumora.core.chat.preview.LinkPreviews;
import dev.lumora.core.chat.preview.PreviewImage;
import dev.lumora.social.SocialClient;
import dev.lumora.social.SocialText;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

/**
 * Pictures of encrypted chats as textures: loaded and decoded in the background, the last ones are kept. Nothing of them is
 * written to the disk. Used on the render thread.
 */
final class ChatPictures {
    /** Longest side in a chat and when it is looked at alone. */
    static final int SMALL = 640, LARGE = 1600;
    private static final int KEPT = 24;
    /** One that was drawn just now is never given up for another. */
    private static final long IN_USE_MS = 2000;

    enum State { LOADING, READY, FAILED }

    static final class Picture {
        private final String path;
        private volatile State state = State.LOADING;
        private volatile PreviewImage image;
        private volatile SocialText why;
        private long used;
        private int width;
        private int height;
        private boolean uploaded;

        private Picture(String path) {
            this.path = path;
        }

        State state() {
            return state;
        }

        /** Why there is none, or null. */
        SocialText why() {
            return why;
        }

        /** As large as it fits into the rectangle, in its middle. */
        void draw(HudGraphics g, int x, int y, int w, int h) {
            double f = Math.min((double) w / width, (double) h / height);
            int pw = Math.max(1, (int) Math.round(width * f));
            int ph = Math.max(1, (int) Math.round(height * f));
            g.texture(new TextureRef("lumora", path), x + (w - pw) / 2, y + (h - ph) / 2, pw, ph, width, height);
        }
    }

    private final LinkPreviews.Textures textures;
    private final Map<String, Picture> kept = new LinkedHashMap<>(16, 0.75f, true);
    private int sequence;

    ChatPictures(LinkPreviews.Textures textures) {
        this.textures = textures;
    }

    /** The picture if it is known already, or null. */
    Picture known(String key) {
        Picture p = kept.get(key);
        return p == null ? null : ready(p);
    }

    /** @param bytes loads the file; asked only if the picture is not known */
    Picture get(String key, int side, Supplier<CompletableFuture<byte[]>> bytes) {
        Picture known = known(key);
        if (known != null) {
            return known;
        }
        Picture p = new Picture("social/picture" + ++sequence);
        p.used = System.currentTimeMillis();
        kept.put(key, p);
        evict(p.used);
        bytes.get().thenAccept(file -> {
            try {
                p.image = PreviewImage.decode(file, null, side); // uploaded with the next frame that shows it
            } catch (IOException e) {
                p.state = State.FAILED;
            }
        }).exceptionally(e -> {
            p.why = SocialClient.SocialException.textOf(e);
            p.state = State.FAILED;
            return null;
        });
        return p;
    }

    private Picture ready(Picture p) {
        p.used = System.currentTimeMillis();
        PreviewImage i = p.image;
        if (i != null) {
            p.image = null;
            p.width = i.width();
            p.height = i.height();
            p.uploaded = textures.upload(p.path, i.width(), i.height(), i.argb());
            p.state = p.uploaded ? State.READY : State.FAILED;
        }
        return p;
    }

    /** So that it is loaded again. */
    void forget(String key) {
        release(kept.remove(key));
    }

    private void evict(long now) {
        var i = kept.values().iterator();
        while (kept.size() > KEPT && i.hasNext()) {
            Picture old = i.next();
            if (now - old.used < IN_USE_MS) {
                return; // the others were used even later
            }
            i.remove();
            release(old);
        }
    }

    private void release(Picture p) {
        if (p != null && p.uploaded) {
            p.uploaded = false;
            textures.release(p.path);
        }
    }

    void clear() {
        kept.values().forEach(this::release);
        kept.clear();
    }
}
