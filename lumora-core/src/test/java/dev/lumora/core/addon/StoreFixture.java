package dev.lumora.core.addon;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import dev.lumora.api.addon.AddonDescriptor;
import dev.lumora.api.notify.Notification;
import dev.lumora.core.FakePlatform;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.PublicKey;
import java.security.Signature;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** An addon store on this computer with its own key (never the release key), and a client for it. */
public final class StoreFixture implements AutoCloseable {
    /** One version in the list; the fields can be changed to what a broken or malicious server would send. */
    public static final class Entry {
        String version;
        String api = "1.3.0";
        String minecraft = "*";
        String depends = "{\"lumora\":\">=1.0.0\"}";
        byte[] jar;
        long size;
        String sha256;
        String statement;
        String signature;
    }

    private static final KeyPair KEYS = keys();

    final HttpServer server;
    final Path addons;
    final Path dir;
    final FakePlatform platform;
    /** The answer to {@code GET addons}. */
    volatile String list = "{\"addons\":[]}";
    volatile int listStatus = 200;
    final Map<String, byte[]> files = new ConcurrentHashMap<>();
    /** Path, If-None-Match and header names of every request. */
    final List<String> requests = new CopyOnWriteArrayList<>();
    final List<String> headers = new CopyOnWriteArrayList<>();
    final AtomicLong clock = new AtomicLong(1_766_580_000_000L);
    final List<Notification> notes = new CopyOnWriteArrayList<>();
    final Map<String, AddonDescriptor> loaded = new HashMap<>();
    PublicKey key = KEYS.getPublic();
    String minecraft = "26.3";
    private final Map<String, List<String>> versions = new LinkedHashMap<>();
    private final Map<String, String> extra = new HashMap<>();
    private final List<AddonStore> stores = new ArrayList<>();

    public StoreFixture(Path root) throws IOException {
        addons = root.resolve("game").resolve("addons");
        dir = root.resolve("config").resolve("addon-store");
        platform = new FakePlatform(root);
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", this::answer);
        server.start();
    }

    private static KeyPair keys() {
        try {
            return KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private void answer(HttpExchange x) throws IOException {
        try (x) {
            String path = x.getRequestURI().getRawPath().substring("/api/v1/".length());
            String tag = x.getRequestHeaders().getFirst("If-None-Match");
            requests.add(path + (tag == null ? "" : " " + tag));
            x.getRequestHeaders().forEach((k, v) -> headers.add(k + ": " + String.join(",", v)));
            byte[] body = path.equals("addons") ? list.getBytes(StandardCharsets.UTF_8) : files.get(path);
            int status = path.equals("addons") ? listStatus : body == null ? 404 : 200;
            if (path.equals("addons")) {
                String etag = "\"" + sha(body).substring(0, 16) + "\"";
                x.getResponseHeaders().add("ETag", etag);
                x.getResponseHeaders().add("Location", "/api/v1/elsewhere");
                if (etag.equals(tag)) {
                    x.sendResponseHeaders(304, -1);
                    return;
                }
            }
            if (body == null || body.length == 0) {
                x.sendResponseHeaders(status, -1);
                return;
            }
            x.sendResponseHeaders(status, body.length);
            x.getResponseBody().write(body);
        }
    }

    String base() {
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/api/v1";
    }

    /** A new client (like after a restart: the same folders, nothing in memory). */
    public AddonStore store() {
        AddonStore s = new AddonStore(new AddonLibrary(null, addons, minecraft), dir, StoreHttp.base(base()), () -> key, minecraft,
                loaded::get, platform::translations, notes::add, platform.logger(), clock::get);
        stores.add(s);
        return s;
    }

    // --- what the store holds

    public static String sha(byte[] data) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    public static byte[] jar(String id, String version, String minecraft, String depends) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(out)) {
            zip.putNextEntry(new ZipEntry(JarAddonLoader.DESCRIPTOR));
            zip.write(("{\"schema\":1,\"id\":\"" + id + "\",\"name\":\"" + id + " name\",\"version\":\"" + version
                    + "\",\"api\":\"1.3.0\",\"minecraft\":[\"" + minecraft + "\"],\"entrypoint\":\"com.example.Addon\",\"depends\":"
                    + depends + "}").getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        return out.toByteArray();
    }

    static String statement(String id, String version, String sha, long size) {
        return "{\"type\":\"lumora-addon\",\"id\":\"" + id + "\",\"version\":\"" + version + "\",\"sha256\":\"" + sha + "\",\"size\":"
                + size + "}";
    }

    static String sign(String statement) {
        try {
            Signature s = Signature.getInstance("Ed25519");
            s.initSign(KEYS.getPrivate());
            s.update(statement.getBytes(StandardCharsets.UTF_8));
            return Base64.getEncoder().encodeToString(s.sign());
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    /** A correct version (jar, hash, signature), not in the list yet. */
    static Entry entry(String id, String version, String minecraft, String depends) {
        Entry e = new Entry();
        e.version = version;
        e.minecraft = minecraft;
        e.depends = depends;
        e.jar = jar(id, version, minecraft, depends);
        e.size = e.jar.length;
        e.sha256 = sha(e.jar);
        e.statement = statement(id, version, e.sha256, e.size);
        e.signature = sign(e.statement);
        return e;
    }

    /** Puts a version into the store, newest first. */
    StoreFixture put(String id, Entry e) {
        files.put("addons/" + id + "/" + e.version + "/file", e.jar);
        versions.computeIfAbsent(id, k -> new ArrayList<>()).add(0, "{\"version\":\"" + e.version + "\",\"api\":\"" + e.api
                + "\",\"minecraft\":[\"" + e.minecraft + "\"],\"permissions\":[\"hud\",\"game\",\"from_the_future\"],\"depends\":" + e.depends
                + ",\"size\":" + e.size + ",\"sha256\":\"" + e.sha256 + "\",\"notes\":\"Notes of " + id + " " + e.version
                + "\",\"published\":1766580000000,\"statement\":\""
                + Base64.getEncoder().encodeToString(e.statement.getBytes(StandardCharsets.UTF_8)) + "\",\"signature\":\"" + e.signature + "\"}");
        list();
        return this;
    }

    public StoreFixture put(String id, String version) {
        return put(id, version, "*");
    }

    public StoreFixture put(String id, String version, String minecraft) {
        return put(id, entry(id, version, minecraft, "{\"lumora\":\">=1.0.0\"}"));
    }

    /** More fields of an addon, e.g. {@code "created":1,}. */
    public StoreFixture with(String id, String json) {
        extra.merge(id, json, String::concat);
        list();
        return this;
    }

    public StoreFixture icon(String id, byte[] png) {
        files.put("addons/" + id + "/icon", png);
        return with(id, "\"icon\":\"" + sha(png) + "\",");
    }

    public static byte[] png(int w, int h) {
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        img.setRGB(0, 0, 0xFF3366FF);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try {
            ImageIO.write(img, "png", out);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        return out.toByteArray();
    }

    private void list() {
        StringBuilder b = new StringBuilder("{\"future\":{\"x\":[1]},\"addons\":[");
        versions.forEach((id, v) -> b.append(b.charAt(b.length() - 1) == '[' ? "" : ",").append("{\"id\":\"").append(id)
                .append("\",\"name\":\"").append(id).append(" name\",\"description\":\"About ").append(id)
                .append(" and everything it can do in the game, in a text that is longer than two lines of a card")
                .append("\",\"authors\":[\"Lumora\"],").append(extra.getOrDefault(id, ""))
                .append("\"downloads\":12,\"unknown\":true,\"versions\":[").append(String.join(",", v)).append("]}"));
        list = b.append("]}").toString();
    }

    /** The file of a version is gone from the server. */
    public void breakFile(String id, String version) {
        files.remove("addons/" + id + "/" + version + "/file");
    }

    public void stopAnswering() {
        server.stop(0);
    }

    // --- running it

    /** A client that has read its files and asked the store once. */
    public AddonStore checked() {
        AddonStore s = store();
        s.load();
        s.check();
        return s;
    }

    static AddonStore.Item item(AddonStore s, String id) {
        return s.snapshot().items().stream().filter(i -> i.id().equals(id)).findFirst().orElseThrow();
    }

    /** Installs and waits for the end. */
    public static AddonStore.Item install(AddonStore s, String id) {
        s.install(id);
        long end = System.nanoTime() + 20_000_000_000L;
        while (s.state(item(s, id)) == AddonStore.State.INSTALLING) {
            if (System.nanoTime() > end) {
                throw new AssertionError("installation does not end");
            }
            pause();
        }
        return item(s, id);
    }

    static void pause() {
        try {
            Thread.sleep(5);
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    public static void write(Path file, byte[] data) throws IOException {
        java.nio.file.Files.createDirectories(file.getParent());
        try (OutputStream out = java.nio.file.Files.newOutputStream(file)) {
            out.write(data);
        }
    }

    @Override
    public void close() {
        stores.forEach(AddonStore::close);
        server.stop(0);
    }
}
