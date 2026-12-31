package dev.lumora.social;

import com.google.gson.JsonObject;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.regex.Pattern;

/**
 * Whole skins of players by their name, from Mojang's official services: the name gives the profile
 * (api.mojang.com), the rest is as for {@link SkinFaces}. Only the name is sent. {@link #of} never waits: it answers
 * {@link State#LOADING} until the skin is there. Every name is asked once, after an error again a minute later.
 */
public final class PlayerSkins {
    public enum State {
        LOADING,
        READY,
        /** There is no such player, or it has no skin of its own. */
        UNKNOWN,
        /** Mojang could not be reached. */
        FAILED
    }

    /** @param pixels 64 x 64 ARGB, {@code null} unless {@link State#READY}; {@code slim}: arms three pixels wide */
    public record Skin(State state, boolean slim, int[] pixels) {
    }

    private record Entry(Skin skin, long at) {
    }

    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9_]{1,16}");
    /** Names kept at most; other players choose some of them. */
    private static final int MAX = 256;
    private static final long RETRY_MS = 60_000;
    private static final Skin LOADING = new Skin(State.LOADING, false, null);
    private static final Skin UNKNOWN = new Skin(State.UNKNOWN, false, null);
    private static final Skin FAILED = new Skin(State.FAILED, false, null);
    private static final Map<String, Entry> CACHE = new ConcurrentHashMap<>();

    private PlayerSkins() {
    }

    /** The name without spaces around it, or {@code null} if no player can be called that. */
    public static String name(String s) {
        String n = s == null ? "" : s.trim();
        return NAME.matcher(n).matches() ? n : null;
    }

    public static Skin of(String player) {
        String name = name(player);
        if (name == null) {
            return UNKNOWN;
        }
        String key = name.toLowerCase(Locale.ROOT);
        Entry e = CACHE.get(key);
        long now = System.currentTimeMillis();
        if (e != null && (e.skin != FAILED || now - e.at < RETRY_MS)) {
            return e.skin;
        }
        if (e == null && CACHE.size() >= MAX) {
            return FAILED;
        }
        CACHE.put(key, new Entry(LOADING, now));
        try {
            SkinFaces.LOADER.execute(() -> {
                Skin s;
                try {
                    s = load(key);
                } catch (InterruptedException x) {
                    Thread.currentThread().interrupt();
                    s = FAILED;
                } catch (IOException | RuntimeException x) {
                    s = FAILED;
                }
                CACHE.put(key, new Entry(s, System.currentTimeMillis()));
            });
        } catch (RejectedExecutionException full) {
            CACHE.put(key, new Entry(FAILED, now)); // too many are waiting: again a minute later
            return FAILED;
        }
        return LOADING;
    }

    private static Skin load(String name) throws IOException, InterruptedException {
        SkinFaces.Answer r = SkinFaces.get(URI.create("https://api.mojang.com/users/profiles/minecraft/" + name), SkinFaces.PROFILE_MAX);
        if (r.status() == 404 || r.status() == 204) {
            return UNKNOWN;
        }
        if (r.status() != 200) {
            throw new IOException("status " + r.status());
        }
        String id = Rules.uuid(Js.object(new String(r.body(), StandardCharsets.UTF_8)).get("id").getAsString());
        JsonObject skin = id == null ? null : SkinFaces.skin(id);
        BufferedImage image = skin == null ? null : SkinFaces.image(skin);
        int[] pixels = image == null ? null : pixels(image);
        return pixels == null ? UNKNOWN : new Skin(State.READY, slim(skin), pixels);
    }

    static boolean slim(JsonObject skin) {
        return skin.has("metadata") && skin.get("metadata").isJsonObject() && skin.getAsJsonObject("metadata").has("model")
                && "slim".equals(skin.getAsJsonObject("metadata").get("model").getAsString());
    }

    /**
     * The skin as Minecraft uses it: old ones (64 x 32) get the left arm and leg from the right ones, and the body below
     * the second layer has no holes. {@code null} for another size.
     */
    static int[] pixels(BufferedImage s) {
        boolean old = s.getHeight() == 32;
        if (s.getWidth() != 64 || !old && s.getHeight() != 64) {
            return null;
        }
        int[] p = new int[64 * 64];
        s.getRGB(0, 0, 64, s.getHeight(), p, 0, 64);
        if (old) {
            // from x, y; moved by x, y; size: every face is mirrored
            int[][] faces = {{4, 16, 16, 32, 4}, {8, 16, 16, 32, 4}, {0, 20, 24, 32, 12}, {4, 20, 16, 32, 12}, {8, 20, 8, 32, 12}, {12, 20, 16, 32, 12},
                    {44, 16, -8, 32, 4}, {48, 16, -8, 32, 4}, {40, 20, 0, 32, 12}, {44, 20, -8, 32, 12}, {48, 20, -16, 32, 12}, {52, 20, -8, 32, 12}};
            for (int[] f : faces) {
                for (int y = 0; y < f[4]; y++) {
                    for (int x = 0; x < 4; x++) {
                        p[(f[1] + f[3] + y) * 64 + f[0] + f[2] + 3 - x] = p[(f[1] + y) * 64 + f[0] + x];
                    }
                }
            }
            boolean solid = true;
            for (int y = 0; y < 16; y++) {
                for (int x = 32; x < 64; x++) {
                    solid &= p[y * 64 + x] >>> 24 >= 128;
                }
            }
            if (solid) { // painted before there was a hat layer
                fill(p, 32, 0, 64, 16, 0x00FFFFFF, 0);
            }
        }
        fill(p, 0, 0, 32, 16, -1, 0xFF000000);
        fill(p, 0, 16, 64, 32, -1, 0xFF000000);
        fill(p, 16, 48, 48, 64, -1, 0xFF000000);
        return p;
    }

    private static void fill(int[] p, int x0, int y0, int x1, int y1, int and, int or) {
        for (int y = y0; y < y1; y++) {
            for (int x = x0; x < x1; x++) {
                p[y * 64 + x] = p[y * 64 + x] & and | or;
            }
        }
    }
}
