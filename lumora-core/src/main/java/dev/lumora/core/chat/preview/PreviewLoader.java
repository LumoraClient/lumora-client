package dev.lumora.core.chat.preview;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Locale;
import java.util.function.Predicate;

/**
 * Loads the picture for a link: the picture itself, or the one its page names. Every address on the way (redirects, the
 * picture of a page) passes {@link LinkGuard} again. No cookies, no referrer, nothing about the player is sent.
 */
class PreviewLoader {
    static final int MAX_PAGE = 768 * 1024;
    static final int MAX_IMAGE = 12 * 1024 * 1024;
    static final int MAX_REDIRECTS = 4;
    static final long DEADLINE_MS = 12_000;
    private static final String AGENT = "Mozilla/5.0 (compatible; LumoraClient link preview)";

    /** An answer: status, type, redirect target and body. */
    record Response(int status, String type, String location, InputStream body) {
    }

    private volatile HttpClient client;

    /** The picture, or an exception with the reason. */
    PreviewImage load(String url, boolean allSites) throws IOException, InterruptedException {
        long end = System.currentTimeMillis() + DEADLINE_MS;
        Predicate<URI> allowed = u -> allSites || LinkGuard.known(u);
        String video = PageImage.youtube(url);
        Fetched f = fetch(video != null ? video : url, allowed, end);
        if (f.image()) {
            return PreviewImage.decode(f.bytes(), null);
        }
        PageImage.Found found = PageImage.find(new String(f.bytes(), StandardCharsets.UTF_8), f.uri());
        if (found.image() == null) {
            throw new IOException("the page names no picture");
        }
        Fetched image = fetch(found.image(), allowed, end);
        if (!image.image()) {
            throw new IOException("the picture of the page is none");
        }
        return PreviewImage.decode(image.bytes(), found.title());
    }

    /** What a page says about itself; only https on the whole way. */
    PageImage.Found page(String url) throws IOException, InterruptedException {
        Fetched f = fetch(url, u -> "https".equals(u.getScheme()), System.currentTimeMillis() + DEADLINE_MS);
        if (f.image()) {
            throw new IOException("a picture and no page");
        }
        return PageImage.find(new String(f.bytes(), StandardCharsets.UTF_8), f.uri());
    }

    /** A picture from the own screenshots folder; every other file is refused. */
    static PreviewImage screenshot(String file, Path screenshots) throws IOException {
        Path p = ownScreenshot(file, screenshots);
        if (p == null || Files.size(p) > 4L * MAX_IMAGE) {
            throw new IOException("no own screenshot");
        }
        return PreviewImage.decode(Files.readAllBytes(p), null);
    }

    /** The file if it is a picture directly in the screenshots folder, or null. */
    static Path ownScreenshot(String file, Path screenshots) {
        if (file == null || screenshots == null) {
            return null;
        }
        String n = file.toLowerCase(Locale.ROOT);
        if (!n.endsWith(".png") && !n.endsWith(".jpg") && !n.endsWith(".jpeg")) {
            return null;
        }
        if (file.startsWith("\\\\") || file.startsWith("//")) {
            return null; // looking at a network path would already contact that computer
        }
        try {
            Path folder = screenshots.toAbsolutePath().normalize();
            Path given = Path.of(file);
            Path p = (given.isAbsolute() ? given : folder.resolve(given.getFileName())).normalize();
            if (!folder.equals(p.getParent()) || !Files.isRegularFile(p)) {
                return null;
            }
            return p.toRealPath().startsWith(folder.toRealPath()) ? p : null;
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    private record Fetched(URI uri, boolean image, byte[] bytes) {
    }

    private Fetched fetch(String url, Predicate<URI> allowed, long end) throws IOException, InterruptedException {
        String next = url;
        for (int hop = 0; hop <= MAX_REDIRECTS; hop++) {
            URI uri = LinkGuard.parse(next);
            if (uri == null || !allowed.test(uri)) {
                throw new IOException("address not allowed");
            }
            for (InetAddress a : resolve(uri)) {
                if (!LinkGuard.isPublic(a)) {
                    throw new IOException("address in the home network");
                }
            }
            long left = end - System.currentTimeMillis();
            if (left <= 0) {
                throw new IOException("took too long");
            }
            Response r = request(uri, left);
            try (InputStream body = r.body()) {
                if (r.status() >= 300 && r.status() < 400 && r.location() != null) {
                    try {
                        next = uri.resolve(r.location().replace(" ", "%20")).toString();
                    } catch (IllegalArgumentException e) {
                        throw new IOException("broken redirect");
                    }
                    continue;
                }
                if (r.status() != 200) {
                    throw new IOException("status " + r.status());
                }
                String type = r.type() == null ? "" : r.type().toLowerCase(Locale.ROOT);
                if (type.startsWith("image/")) {
                    return new Fetched(uri, true, read(body, MAX_IMAGE, false, end));
                }
                if (type.startsWith("text/html") || type.startsWith("application/xhtml")) {
                    return new Fetched(uri, false, read(body, MAX_PAGE, true, end));
                }
                throw new IOException("neither a page nor a picture: " + type);
            }
        }
        throw new IOException("too many redirects");
    }

    /** Reads at most {@code max} bytes; a longer page is cut (the head comes first), a longer picture is refused. */
    static byte[] read(InputStream in, int max, boolean cut, long end) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[16 * 1024];
        int n;
        while ((n = in.read(buffer)) > 0) {
            if (out.size() + n > max) {
                if (cut) {
                    out.write(buffer, 0, max - out.size());
                    break;
                }
                throw new IOException("larger than " + max + " bytes");
            }
            out.write(buffer, 0, n);
            if (System.currentTimeMillis() > end) {
                throw new IOException("took too long");
            }
        }
        return out.toByteArray();
    }

    /** The IP addresses of a host; Java keeps them for a moment, so the request goes to the checked ones. */
    InetAddress[] resolve(URI uri) throws IOException {
        return InetAddress.getAllByName(LinkGuard.host(uri));
    }

    Response request(URI uri, long timeoutMs) throws IOException, InterruptedException {
        if (client == null) {
            client = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).connectTimeout(Duration.ofSeconds(5)).build();
        }
        HttpRequest q = HttpRequest.newBuilder(uri).timeout(Duration.ofMillis(Math.max(1, timeoutMs)))
                .header("User-Agent", AGENT).header("Accept", "text/html,image/png,image/jpeg,image/gif;q=0.9,*/*;q=0.1").GET().build();
        HttpResponse<InputStream> r = client.send(q, HttpResponse.BodyHandlers.ofInputStream());
        return new Response(r.statusCode(), r.headers().firstValue("Content-Type").orElse(null),
                r.headers().firstValue("Location").orElse(null), r.body());
    }
}
