package dev.lumora.core.chat.preview;

import dev.lumora.api.render.TextureRef;

import java.net.URI;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * The pictures behind the links in the chat: loaded in the background when a link is looked at, kept as textures for the
 * last few links. Used on the render thread.
 */
public final class LinkPreviews {
    static final int MAX_KEPT = 8;
    /** A link without a picture is asked again after this time at the earliest. */
    static final long RETRY_MS = 5 * 60_000;

    /** Where the textures go ({@link dev.lumora.core.Platform#uploadTexture}). */
    public interface Textures {
        boolean upload(String path, int width, int height, int[] argb);

        void release(String path);
    }

    public enum State { LOADING, READY, NONE, UNKNOWN_SITE }

    /** What there is to show for a link. */
    public static final class Preview {
        private final String path;
        private volatile State state;
        private volatile PreviewImage image;
        private long since;
        private int width;
        private int height;
        private String title;
        private boolean uploaded;

        private Preview(String path, State state, long since) {
            this.path = path;
            this.state = state;
            this.since = since;
        }

        public State state() {
            return state;
        }

        public int width() {
            return width;
        }

        public int height() {
            return height;
        }

        /** The page's title, or null. */
        public String title() {
            return title;
        }

        public TextureRef texture() {
            return new TextureRef("lumora", path);
        }
    }

    private static final Preview UNKNOWN = new Preview("chat/none", State.UNKNOWN_SITE, 0);
    private static final Preview NONE = new Preview("chat/none", State.NONE, 0);

    private final Textures textures;
    private final Supplier<Path> screenshots;
    private final PreviewLoader loader;
    private final Consumer<String> debug;
    private final Map<String, Preview> kept = new LinkedHashMap<>(16, 0.75f, true);
    private final ThreadPoolExecutor pool;
    private final ScheduledThreadPoolExecutor watch;
    private int sequence;

    public LinkPreviews(Textures textures, Supplier<Path> screenshots, Consumer<String> debug) {
        this(textures, screenshots, debug, new PreviewLoader());
    }

    LinkPreviews(Textures textures, Supplier<Path> screenshots, Consumer<String> debug, PreviewLoader loader) {
        this.textures = textures;
        this.screenshots = screenshots;
        this.debug = debug;
        this.loader = loader;
        this.pool = new ThreadPoolExecutor(2, 2, 20, TimeUnit.SECONDS, new LinkedBlockingQueue<>(8), r -> daemon(r, "Lumora link preview"));
        this.pool.allowCoreThreadTimeOut(true);
        this.watch = new ScheduledThreadPoolExecutor(1, r -> daemon(r, "Lumora link preview timer"));
        this.watch.setKeepAliveTime(20, TimeUnit.SECONDS);
        this.watch.allowCoreThreadTimeOut(true);
        this.watch.setRemoveOnCancelPolicy(true);
    }

    private static Thread daemon(Runnable r, String name) {
        Thread t = new Thread(r, name);
        t.setDaemon(true);
        return t;
    }

    /** The preview of a web link, loading it on first use. */
    public Preview link(String url, boolean allSites) {
        URI uri = LinkGuard.parse(url);
        if (uri == null) {
            return NONE;
        }
        if (!allSites && !LinkGuard.known(uri)) {
            return UNKNOWN;
        }
        return get(url, () -> loader.load(url, allSites));
    }

    /** The preview of a screenshot in the own screenshots folder. */
    public Preview screenshot(String file) {
        return get("file:" + file, () -> PreviewLoader.screenshot(file, screenshots.get()));
    }

    private interface Job {
        PreviewImage run() throws Exception;
    }

    private Preview get(String key, Job job) {
        long now = System.currentTimeMillis();
        Preview p = kept.get(key);
        if (p != null && p.state == State.NONE && now - p.since > RETRY_MS) {
            p = null;
        }
        if (p == null) {
            p = new Preview("chat/preview" + ++sequence, State.LOADING, now);
            release(kept.put(key, p));
            evict();
            start(p, job);
        }
        PreviewImage i = p.image;
        if (i != null && !p.uploaded) {
            p.image = null;
            if (textures.upload(p.path, i.width(), i.height(), i.argb())) {
                p.uploaded = true;
                p.width = i.width();
                p.height = i.height();
                p.title = i.title();
                p.state = State.READY;
            } else {
                p.state = State.NONE;
            }
        }
        return p;
    }

    private void start(Preview p, Job job) {
        try {
            java.util.concurrent.FutureTask<?>[] self = new java.util.concurrent.FutureTask<?>[1];
            self[0] = new java.util.concurrent.FutureTask<Void>(() -> {
                // an answer that never ends: the thread is needed for the next link
                Future<?> limit = watch.schedule(() -> self[0].cancel(true), PreviewLoader.DEADLINE_MS + 2000, TimeUnit.MILLISECONDS);
                try {
                    p.image = job.run(); // uploaded with the next frame that shows it
                } catch (Exception | LinkageError | OutOfMemoryError e) {
                    debug.accept("No link preview: " + e.getMessage());
                    p.state = State.NONE;
                } finally {
                    limit.cancel(false);
                }
                return null;
            });
            pool.execute(self[0]);
        } catch (RejectedExecutionException busy) {
            p.state = State.NONE;
            p.since = 0;
        }
    }

    private void evict() {
        var i = kept.values().iterator();
        while (kept.size() > MAX_KEPT && i.hasNext()) {
            Preview old = i.next();
            i.remove();
            release(old);
        }
    }

    private void release(Preview p) {
        if (p != null && p.uploaded) {
            p.uploaded = false;
            textures.release(p.path);
        }
    }

    /** Frees all textures (the module is switched off). */
    public void clear() {
        kept.values().forEach(this::release);
        kept.clear();
    }
}
