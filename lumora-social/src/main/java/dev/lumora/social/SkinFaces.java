package dev.lumora.social;

import com.google.gson.JsonObject;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 8x8 skin faces (face plus hat layer, ARGB) of players, loaded from Mojang's official profile service
 * (sessionserver.mojang.com, then the texture from textures.minecraft.net). Only the public profile UUID is sent.
 * {@link #face} returns null until the face is loaded (callers draw a placeholder and redraw next frame). The game draws
 * the 64 pixels as small rectangles, so no texture API of any Minecraft version is needed.
 */
public final class SkinFaces {
    private static final int[] NONE = new int[0];
    private static final Map<String, int[]> CACHE = new ConcurrentHashMap<>();
    static final ExecutorService LOADER = Executors.newFixedThreadPool(2, r -> {
        Thread t = new Thread(r, "lumora-skin-faces");
        t.setDaemon(true);
        return t;
    });
    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(8))
            .followRedirects(HttpClient.Redirect.NEVER).build();

    private SkinFaces() {
    }

    /** 64 ARGB pixels (row by row) or null while loading / when the player has no skin. */
    public static int[] face(String uuid) {
        if (uuid == null) {
            return null;
        }
        int[] f = CACHE.get(uuid);
        if (f == null) {
            if (CACHE.putIfAbsent(uuid, NONE) == null) {
                LOADER.execute(() -> {
                    int[] loaded = load(uuid);
                    CACHE.put(uuid, loaded != null ? loaded : NONE);
                });
            }
            return null;
        }
        return f.length == 64 ? f : null;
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

    static HttpResponse<byte[]> get(URI uri) throws IOException, InterruptedException {
        return HTTP.send(HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(10)).build(), HttpResponse.BodyHandlers.ofByteArray());
    }

    /** What the profile says about the skin ({@code url}, {@code metadata}); {@code null} if the player has none. */
    static JsonObject skin(String uuid) throws IOException, InterruptedException {
        HttpResponse<byte[]> profile = get(URI.create("https://sessionserver.mojang.com/session/minecraft/profile/" + uuid));
        if (profile.statusCode() == 204 || profile.statusCode() == 404) {
            return null;
        }
        if (profile.statusCode() != 200) {
            throw new IOException("status " + profile.statusCode());
        }
        JsonObject p = Js.object(new String(profile.body(), StandardCharsets.UTF_8));
        String value = p.getAsJsonArray("properties").get(0).getAsJsonObject().get("value").getAsString();
        return Js.object(new String(Base64.getDecoder().decode(value), StandardCharsets.UTF_8)).getAsJsonObject("textures").getAsJsonObject("SKIN");
    }

    /** The picture of a skin, only from Mojang's texture server; {@code null} if it is none. */
    static BufferedImage image(JsonObject skin) throws IOException, InterruptedException {
        URI uri = URI.create(skin.get("url").getAsString().replace("http://", "https://"));
        if (!"textures.minecraft.net".equals(uri.getHost())) {
            return null;
        }
        HttpResponse<byte[]> r = get(uri);
        if (r.statusCode() != 200) {
            throw new IOException("status " + r.statusCode());
        }
        return ImageIO.read(new ByteArrayInputStream(r.body()));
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
