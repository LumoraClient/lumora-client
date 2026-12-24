package dev.lumora.core.addon;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.LongConsumer;
import java.util.regex.Pattern;

/**
 * Requests to the addon store: HTTPS only, no redirects, every answer limited in size and time, and nothing about the
 * player in the request.
 */
final class StoreHttp implements AutoCloseable {
    static final String OFFICIAL = "https://lumora.jardateien.de/api/v1";
    /** Another store for tests, only on this computer. */
    static final String PROPERTY = "lumora.addons.store";
    private static final Pattern LOOPBACK = Pattern.compile("localhost|127\\.\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}|\\[::1]");
    /** Rest of an error page that is read at most. */
    private static final int ERROR_MAX = 64 * 1024;

    /** @param complete false if the answer was larger than allowed */
    record Answer(int status, String etag, boolean complete) {
    }

    private final String base;
    private HttpClient client;

    StoreHttp(String base) {
        this.base = base;
    }

    /** The store address: the official one, or the override if it is a plain address on this computer. */
    static String base(String override) {
        if (override == null || override.isBlank()) {
            return OFFICIAL;
        }
        try {
            URI u = URI.create(override.strip());
            boolean http = "http".equals(u.getScheme()) || "https".equals(u.getScheme());
            if (http && u.getHost() != null && LOOPBACK.matcher(u.getHost()).matches() && u.getRawUserInfo() == null
                    && u.getRawQuery() == null && u.getRawFragment() == null) {
                String s = u.toString();
                return s.endsWith("/") ? s.substring(0, s.length() - 1) : s;
            }
        } catch (IllegalArgumentException ignored) {
            // not an address: the official store
        }
        return OFFICIAL;
    }

    String base() {
        return base;
    }

    private synchronized HttpClient client() {
        if (client == null) {
            client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(8))
                    .followRedirects(HttpClient.Redirect.NEVER).build();
        }
        return client;
    }

    /** GET into memory; {@code null} in {@code out} is not allowed, the stream is only written for status 200. */
    Answer get(String path, String etag, ByteArrayOutputStream out, int max) throws IOException, InterruptedException {
        return send(path, etag, out, max, Duration.ofSeconds(20), Duration.ofSeconds(20), n -> { });
    }

    /** GET of a large file: may take long, but not stand still. */
    Answer download(String path, OutputStream out, long max, LongConsumer progress) throws IOException, InterruptedException {
        return send(path, null, out, max, Duration.ofMinutes(20), Duration.ofSeconds(30), progress);
    }

    private Answer send(String path, String etag, OutputStream out, long max, Duration total, Duration idle, LongConsumer progress)
            throws IOException, InterruptedException {
        // a version may hold a plus sign, which some servers read as a space
        HttpRequest.Builder req = HttpRequest.newBuilder(URI.create(base + "/" + path.replace("+", "%2B")))
                .timeout(Duration.ofSeconds(20)).header("User-Agent", "Lumora-Client").GET();
        if (etag != null) {
            req.header("If-None-Match", etag);
        }
        long[] last = {System.nanoTime()};
        CompletableFuture<HttpResponse<Boolean>> f = client().sendAsync(req.build(), info -> info.statusCode() == 200
                ? new Sink(out, max, n -> {
                    synchronized (last) {
                        last[0] = System.nanoTime();
                    }
                    progress.accept(n);
                }) : new Sink(OutputStream.nullOutputStream(), ERROR_MAX, n -> { }));
        long start = System.nanoTime();
        try {
            while (true) {
                try {
                    HttpResponse<Boolean> r = f.get(200, TimeUnit.MILLISECONDS);
                    return new Answer(r.statusCode(), r.headers().firstValue("ETag").orElse(null), r.body());
                } catch (TimeoutException e) {
                    long now = System.nanoTime();
                    synchronized (last) {
                        if (now - start > total.toNanos() || now - last[0] > idle.toNanos()) {
                            throw new HttpTimeoutException("no answer in time");
                        }
                    }
                }
            }
        } catch (ExecutionException e) {
            throw e.getCause() instanceof IOException io ? io : new IOException(e.getCause());
        } finally {
            f.cancel(true); // no effect when it is done
        }
    }

    @Override
    public synchronized void close() {
        if (client != null) {
            client.shutdownNow();
            client = null;
        }
    }

    /** Writes the body to a stream and stops the transfer as soon as it is larger than allowed (result false). */
    private static final class Sink implements HttpResponse.BodySubscriber<Boolean> {
        private final OutputStream out;
        private final long max;
        private final LongConsumer progress;
        private final CompletableFuture<Boolean> done = new CompletableFuture<>();
        private Flow.Subscription subscription;
        private long received;

        Sink(OutputStream out, long max, LongConsumer progress) {
            this.out = out;
            this.max = max;
            this.progress = progress;
        }

        @Override
        public CompletionStage<Boolean> getBody() {
            return done;
        }

        @Override
        public void onSubscribe(Flow.Subscription s) {
            subscription = s;
            s.request(1);
        }

        @Override
        public void onNext(List<ByteBuffer> buffers) {
            if (done.isDone()) {
                return;
            }
            try {
                for (ByteBuffer b : buffers) {
                    received += b.remaining();
                    if (received > max) {
                        subscription.cancel();
                        done.complete(false);
                        return;
                    }
                    byte[] data = new byte[b.remaining()];
                    b.get(data);
                    out.write(data);
                }
            } catch (IOException e) {
                subscription.cancel();
                done.completeExceptionally(new WriteException(e));
                return;
            }
            progress.accept(received);
            subscription.request(1);
        }

        @Override
        public void onError(Throwable t) {
            done.completeExceptionally(t);
        }

        @Override
        public void onComplete() {
            done.complete(true);
        }
    }

    /** The file could not be written (not a problem of the connection). */
    static final class WriteException extends IOException {
        private static final long serialVersionUID = 1L;

        WriteException(IOException cause) {
            super(cause.getMessage(), cause);
        }
    }
}
