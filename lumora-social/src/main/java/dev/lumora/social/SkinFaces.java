package dev.lumora.social;

import com.google.gson.JsonObject;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * 8x8 skin faces (face plus hat layer, ARGB) of players, loaded from Mojang's official profile service
 * (sessionserver.mojang.com, then the texture from textures.minecraft.net). Only the public profile UUID is sent.
 * {@link #face} returns null until the face is loaded (callers draw a placeholder and ask again). Ask only for players on
 * screen: every new one is a request to Mojang, which answers only some hundred in a minute.
 */
public final class SkinFaces {
    private static final int KEPT = 512;
    private static final int WAITING_MAX = 64;
    static final int PROFILE_MAX = 64 * 1024;
    private static final int SKIN_MAX = 1024 * 1024;
    /** Mojang did not answer or the player has no skin: asked again after this time. */
    private static final long RETRY_MS = 10 * 60_000;
    /** The tests must not ask Mojang. */
    private static final boolean OFF = "off".equals(System.getProperty("lumora.skinFaces"));

    /** {@code pixels} is null while loading and after a failure, {@code retryAt} 0 while loading. */
    private record Face(int[] pixels, long retryAt) {
    }

    private static final Face LOADING = new Face(null, 0);
    /** The ones used last stay. */
    private static final Map<String, Face> CACHE = new LinkedHashMap<>(64, 0.75f, true) {
        private static final long serialVersionUID = 1L;

        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Face> eldest) {
            return size() > KEPT;
        }
    };
    /** Refuses work when {@link #WAITING_MAX} are waiting. */
    static final ThreadPoolExecutor LOADER = new ThreadPoolExecutor(2, 2, 30, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(WAITING_MAX), r -> {
        Thread t = new Thread(r, "lumora-skin-faces");
        t.setDaemon(true);
        return t;
    });
    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(8))
            .followRedirects(HttpClient.Redirect.NEVER).build();

    private SkinFaces() {
    }

    /** 64 ARGB pixels (row by row, always the same array for a face) or null while loading / when the player has no skin. */
    public static int[] face(String uuid) {
        if (uuid == null || OFF) {
            return null;
        }
        synchronized (CACHE) {
            Face f = CACHE.get(uuid);
            if (f != null && (f.pixels != null || f == LOADING || System.currentTimeMillis() < f.retryAt)) {
                return f.pixels;
            }
            if (LOADER.getQueue().remainingCapacity() == 0) {
                return null; // asked again as long as the player is on screen
            }
            CACHE.put(uuid, LOADING);
        }
        try {
            LOADER.execute(() -> {
                int[] loaded = load(uuid);
                keep(uuid, new Face(loaded, loaded == null ? System.currentTimeMillis() + RETRY_MS : 0));
            });
        } catch (RejectedExecutionException full) {
            keep(uuid, new Face(null, 1));
        }
        return null;
    }

    private static void keep(String uuid, Face f) {
        synchronized (CACHE) {
            CACHE.put(uuid, f);
        }
    }

    /** What a server of Mojang answered; {@code body} is empty unless {@code status} is 200. */
    record Answer(int status, byte[] body) {
    }

    /** @throws IOException also if the answer is larger than {@code max} */
    static Answer get(URI uri, int max) throws IOException, InterruptedException {
        HttpResponse<InputStream> r = HTTP.send(HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(10)).build(),
                HttpResponse.BodyHandlers.ofInputStream());
        try (InputStream in = r.body()) {
            byte[] b = r.statusCode() == 200 ? in.readNBytes(max + 1) : new byte[0];
            if (b.length > max) {
                throw new IOException("answer too large");
            }
            return new Answer(r.statusCode(), b);
        }
    }

    static int[] load(String uuid) {
        try {
            JsonObject skin = skin(uuid);
            BufferedImage s = skin == null ? null : image(skin);
            return s == null || s.getWidth() < 64 ? null : crop(s);
        } catch (Exception e) {
            return null;
        }
    }

    /** What the profile says about the skin ({@code url}, {@code metadata}); {@code null} if the player has none. */
    static JsonObject skin(String uuid) throws IOException, InterruptedException {
        Answer profile = get(URI.create("https://sessionserver.mojang.com/session/minecraft/profile/" + uuid), PROFILE_MAX);
        if (profile.status == 204 || profile.status == 404) {
            return null;
        }
        if (profile.status != 200) {
            throw new IOException("status " + profile.status);
        }
        JsonObject p = Js.object(new String(profile.body, StandardCharsets.UTF_8));
        String value = p.getAsJsonArray("properties").get(0).getAsJsonObject().get("value").getAsString();
        return Js.object(new String(Base64.getDecoder().decode(value), StandardCharsets.UTF_8)).getAsJsonObject("textures").getAsJsonObject("SKIN");
    }

    /** The picture of a skin, only from Mojang's texture server; {@code null} if it is none. */
    static BufferedImage image(JsonObject skin) throws IOException, InterruptedException {
        URI uri = URI.create(skin.get("url").getAsString().replace("http://", "https://"));
        if (!"textures.minecraft.net".equals(uri.getHost())) {
            return null;
        }
        Answer r = get(uri, SKIN_MAX);
        if (r.status != 200) {
            throw new IOException("status " + r.status);
        }
        return ImageIO.read(new ByteArrayInputStream(r.body));
    }

    /** Face (8,8) with the hat layer (40,8) on top where it is not transparent. */
    static int[] crop(BufferedImage s) {
        int[] out = new int[64];
        for (int y = 0; y < 8; y++) {
            for (int x = 0; x < 8; x++) {
                int base = s.getRGB(8 + x, 8 + y) | 0xFF000000;
                int hat = s.getRGB(40 + x, 8 + y);
                out[y * 8 + x] = (hat >>> 24) > 0x80 ? hat | 0xFF000000 : base;
            }
        }
        return out;
    }
}
