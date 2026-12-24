package dev.lumora.social.server;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.Signature;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The addon store over HTTP on a real PostgreSQL. */
class AddonStoreTest {
    private static final HttpClient HTTP = HttpClient.newHttpClient();

    @TempDir
    Path dir;
    private EmbeddedPostgres pg;
    private ReleaseStore store;
    private ReleaseService service;
    private KeyPair key;
    private String manager;
    private String pipeline;

    @BeforeEach
    void start() throws Exception {
        pg = EmbeddedPostgres.builder().start();
        key = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        String url = pg.getJdbcUrl("postgres", "postgres");
        new PgStore(url, "postgres", null).close();
        store = new ReleaseStore(url, "postgres", null);
        service = new ReleaseService(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), store, dir,
                Map.of("production", key.getPublic()), (n, s) -> null, true);
        manager = token(ReleaseStore.MANAGE);
        pipeline = token(ReleaseStore.UPLOAD);
    }

    @AfterEach
    void end() throws Exception {
        service.close();
        pg.close();
    }

    private String token(String permission) throws Exception {
        String t = ReleaseService.random(32);
        store.saveToken(ReleaseService.sha256(t), permission, permission, 0, Long.MAX_VALUE);
        return t;
    }

    private HttpResponse<byte[]> send(String method, String path, String token, byte[] body, String... headers) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + service.port() + "/api/v1/" + path))
                .method(method, body == null ? BodyPublishers.noBody() : BodyPublishers.ofByteArray(body));
        if (token != null) {
            b.header("Authorization", "Bearer " + token);
        }
        if (headers.length > 0) {
            b.headers(headers);
        }
        return HTTP.send(b.build(), HttpResponse.BodyHandlers.ofByteArray());
    }

    private static String sha(byte[] b) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(b));
    }

    private static byte[] jar(String descriptor) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream z = new ZipOutputStream(out)) {
            z.putNextEntry(new ZipEntry("lumora-addon.json"));
            z.write(descriptor.getBytes(StandardCharsets.UTF_8));
        }
        return out.toByteArray();
    }

    private static String descriptor(String id, String version) {
        return "{\"schema\":1,\"id\":\"" + id + "\",\"name\":\"Name " + version + "\",\"version\":\"" + version + "\",\"description\":\"Tut etwas\","
                + "\"authors\":[\"Ich\"],\"api\":\"1.5.0\",\"minecraft\":[\"26.*\"],\"entrypoint\":\"a.B\",\"depends\":{\"lumora\":\">=1.5.0\"},"
                + "\"permissions\":[\"hud\"],\"secret\":1}";
    }

    private static byte[] png(int width, int height) {
        return ByteBuffer.allocate(40).put(new byte[]{(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n'}).putInt(13).putInt(0x49484452)
                .putInt(width).putInt(height).array();
    }

    private void upload(byte[] file) throws Exception {
        assertEquals(204, send("PUT", "admin/files/" + sha(file), manager, file).statusCode());
    }

    private JsonObject request(String id, String version, byte[] jar, KeyPair key) throws Exception {
        JsonObject s = new JsonObject();
        s.addProperty("type", "lumora-addon");
        s.addProperty("id", id);
        s.addProperty("version", version);
        s.addProperty("sha256", sha(jar));
        s.addProperty("size", jar.length);
        byte[] bytes = s.toString().getBytes(StandardCharsets.UTF_8);
        Signature sig = Signature.getInstance("Ed25519");
        sig.initSign(key.getPrivate());
        sig.update(bytes);
        JsonObject o = new JsonObject();
        o.addProperty("statement", Base64.getEncoder().encodeToString(bytes));
        o.addProperty("signature", Base64.getEncoder().encodeToString(sig.sign()));
        return o;
    }

    private HttpResponse<byte[]> post(String path, String token, JsonObject o) throws Exception {
        return send("POST", path, token, o.toString().getBytes(StandardCharsets.UTF_8));
    }

    private String refused(JsonObject o) throws Exception {
        HttpResponse<byte[]> r = post("admin/addons", manager, o);
        return r.statusCode() + " " + new String(r.body(), StandardCharsets.UTF_8);
    }

    private byte[] publish(String id, String version) throws Exception {
        byte[] jar = jar(descriptor(id, version));
        upload(jar);
        assertEquals(204, post("admin/addons", manager, request(id, version, jar, key)).statusCode());
        return jar;
    }

    private JsonArray list(String token) throws Exception {
        HttpResponse<byte[]> r = send("GET", "addons", token, null);
        assertEquals(200, r.statusCode());
        return JsonParser.parseString(new String(r.body(), StandardCharsets.UTF_8)).getAsJsonObject().getAsJsonArray("addons");
    }

    private static JsonObject status(String s) {
        JsonObject o = new JsonObject();
        o.addProperty("status", s);
        return o;
    }

    @Test
    void publishedAddonsAreThereForEveryoneAtOnce() throws Exception {
        assertEquals(0, list(null).size());
        byte[] first = publish("mein-addon", "1.9.0");
        byte[] icon = png(64, 64);
        upload(icon);
        byte[] second = jar(descriptor("mein-addon", "1.10.0"));
        upload(second);
        JsonObject o = request("mein-addon", "1.10.0", second, key);
        o.addProperty("notes", "Neu: alles");
        o.addProperty("icon", sha(icon));
        assertEquals(204, post("admin/addons", manager, o).statusCode());

        JsonObject a = list(null).get(0).getAsJsonObject();
        assertEquals("mein-addon", a.get("id").getAsString());
        assertEquals("Name 1.10.0", a.get("name").getAsString(), "as in the newest version");
        assertEquals("[\"Ich\"]", a.get("authors").toString());
        assertEquals(sha(icon), a.get("icon").getAsString());
        JsonArray versions = a.getAsJsonArray("versions");
        assertEquals(2, versions.size());
        JsonObject v = versions.get(0).getAsJsonObject();
        assertEquals("1.10.0", v.get("version").getAsString(), "1.10 is newer than 1.9");
        assertEquals("Neu: alles", v.get("notes").getAsString());
        assertEquals(second.length, v.get("size").getAsInt());
        assertEquals("{\"lumora\":\">=1.5.0\"}", v.get("depends").toString());
        assertEquals("[\"26.*\"]", v.get("minecraft").toString());
        assertEquals("[\"hud\"]", v.get("permissions").toString());
        assertFalse(v.has("secret"));
        assertEquals(o.get("statement"), v.get("statement"));
        assertEquals(o.get("signature"), v.get("signature"));

        assertArrayEquals(first, send("GET", "addons/mein-addon/1.9.0/file", null, null).body());
        assertArrayEquals(second, send("GET", "addons/mein-addon/1.10.0/file", null, null).body());
        assertEquals(206, send("GET", "addons/mein-addon/1.10.0/file", null, null, "Range", "bytes=5-").statusCode());
        assertArrayEquals(icon, send("GET", "addons/mein-addon/icon", null, null).body());
        assertEquals(2, list(null).get(0).getAsJsonObject().get("downloads").getAsInt());
        for (String none : new String[]{"addons/anderes/1.0.0/file", "addons/mein-addon/2.0.0/file", "addons/anderes/icon", "addons/mein-addon/x", "addons/a/b/c"}) {
            assertEquals(404, send("GET", none, null, null).statusCode(), none);
        }
    }

    @Test
    void anUnchangedListIsOnlyAStatus() throws Exception {
        publish("mein-addon", "1.0.0");
        String tag = send("GET", "addons", null, null).headers().firstValue("ETag").orElseThrow();
        HttpResponse<byte[]> r = send("GET", "addons", null, null, "If-None-Match", tag);
        assertEquals(304, r.statusCode());
        assertEquals(0, r.body().length);
        assertEquals(304, send("GET", "addons", null, null, "If-None-Match", "W/" + tag).statusCode());
        assertEquals(200, send("GET", "addons/mein-addon/1.0.0/file", null, null).statusCode());
        assertEquals(304, send("GET", "addons", null, null, "If-None-Match", tag).statusCode(), "a download changes nothing");
        publish("mein-addon", "1.0.1");
        assertEquals(200, send("GET", "addons", null, null, "If-None-Match", tag).statusCode());
    }

    @Test
    void onlyTheOwnerPublishes() throws Exception {
        byte[] jar = jar(descriptor("mein-addon", "1.0.0"));
        JsonObject o = request("mein-addon", "1.0.0", jar, key);
        assertEquals(409, post("admin/addons", manager, o).statusCode(), "the jar was not uploaded");
        upload(jar);
        assertEquals(401, post("admin/addons", null, o).statusCode());
        assertEquals(403, post("admin/addons", pipeline, o).statusCode(), "not the build pipeline");
        KeyPair other = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        assertTrue(refused(request("mein-addon", "1.0.0", jar, other)).contains("invalid_signature"));
        assertTrue(refused(request("anderes", "1.0.0", jar, key)).contains("statement_mismatch"));
        assertTrue(refused(request("mein-addon", "1.0.1", jar, key)).contains("statement_mismatch"));
        assertEquals(0, list(null).size());

        assertEquals(204, post("admin/addons", manager, o).statusCode());
        assertEquals(204, post("admin/addons", manager, o).statusCode(), "the same again is harmless");
        byte[] changed = jar(descriptor("mein-addon", "1.0.0") + " ");
        upload(changed);
        assertTrue(refused(request("mein-addon", "1.0.0", changed, key)).contains("version_exists"), "a published version never changes");
        byte[] same = jar(descriptor("mein-addon", "1.0"));
        upload(same);
        assertTrue(refused(request("mein-addon", "1.0", same, key)).contains("version_exists"), "1.0 is 1.0.0");
    }

    @Test
    void refusesWhatNoClientCouldLoad() throws Exception {
        String good = descriptor("mein-addon", "1.0.0");
        for (String bad : new String[]{"[]", "{", good.replace("mein-addon", "Mein Addon"), good.replace("mein-addon", "lumora-chat"),
                good.replace("mein-addon", "lumora"), good.replace("\"version\":\"1.0.0\"", "\"version\":\"../1\""),
                good.replace("\"version\":\"1.0.0\"", "\"version\":\"1.0.0/x\""), good.replace("\"api\":\"1.5.0\",", ""),
                good.replace("\"entrypoint\":\"a.B\",", ""), good.replace(">=1.5.0", "viel"), good.replace("Tut etwas", "\u00a7kTut")}) {
            byte[] jar = jar(bad);
            upload(jar);
            String r = refused(request("mein-addon", "1.0.0", jar, key));
            assertTrue(r.startsWith("400 ") && r.contains("invalid_addon"), bad + " -> " + r);
        }
        byte[] text = "no jar".getBytes();
        upload(text);
        assertTrue(refused(request("mein-addon", "1.0.0", text, key)).contains("invalid_addon"));

        byte[] jar = jar(good);
        upload(jar);
        for (byte[] icon : new byte[][]{"<svg/>".getBytes(), png(513, 10), png(0, 10)}) {
            upload(icon);
            JsonObject o = request("mein-addon", "1.0.0", jar, key);
            o.addProperty("icon", sha(icon));
            assertTrue(refused(o).contains("invalid_icon"));
        }
        assertEquals(0, list(null).size());
    }

    @Test
    void withdrawnVersionsAreGoneAndCanComeBack() throws Exception {
        publish("mein-addon", "1.0.0");
        publish("mein-addon", "1.1.0");
        assertEquals(403, post("admin/addons/mein-addon/1.1.0/status", pipeline, status("withdrawn")).statusCode());
        assertEquals(400, post("admin/addons/mein-addon/1.1.0/status", manager, status("weg")).statusCode());
        assertEquals(404, post("admin/addons/mein-addon/9/status", manager, status("withdrawn")).statusCode());
        assertEquals(204, post("admin/addons/mein-addon/1.1.0/status", manager, status("withdrawn")).statusCode());
        JsonObject a = list(null).get(0).getAsJsonObject();
        assertEquals("Name 1.0.0", a.get("name").getAsString());
        assertEquals(1, a.getAsJsonArray("versions").size());
        assertEquals(2, list(manager).get(0).getAsJsonObject().getAsJsonArray("versions").size());
        assertEquals(404, send("GET", "addons/mein-addon/1.1.0/file", null, null).statusCode());

        assertEquals(204, post("admin/addons/mein-addon/1.0.0/status", manager, status("withdrawn")).statusCode());
        assertEquals(0, list(null).size());
        assertEquals(204, post("admin/addons/mein-addon/1.1.0/status", manager, status("active")).statusCode());
        assertEquals(1, list(null).size());
    }

    @Test
    void theCleanUpLeavesAddonsAlone() throws Exception {
        byte[] jar = publish("mein-addon", "1.0.0");
        byte[] icon = png(16, 16);
        upload(icon);
        JsonObject o = request("mein-addon", "1.0.0", jar, key);
        o.addProperty("icon", sha(icon));
        assertEquals(204, post("admin/addons", manager, o).statusCode());
        assertEquals(204, post("admin/addons/mein-addon/1.0.0/status", manager, status("withdrawn")).statusCode());
        byte[] unused = "unused".getBytes();
        upload(unused);
        assertEquals(java.util.List.of(sha(unused)), store.cleanUp(20, Long.MAX_VALUE));
        assertTrue(Files.exists(dir.resolve(sha(jar).substring(0, 2)).resolve(sha(jar))));
    }
}
