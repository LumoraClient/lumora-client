package dev.lumora.core.social;

import dev.lumora.api.render.HudGraphics;
import dev.lumora.api.render.TextureRef;
import dev.lumora.core.Platform;
import dev.lumora.social.Rules;
import dev.lumora.social.SkinFaces;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * The 8x8 skin faces of players as textures. Drawing a face is one map lookup and one quad; the ones used last stay, at
 * most {@link #UPLOADS} new ones go to the graphics card in a frame. A version that cannot upload textures draws
 * rectangles. Render thread only.
 */
public final class Faces {
    private static final int KEPT = 256;
    private static final int UPLOADS = 2;
    private static final long FRAME_NS = 12_000_000;

    private static final Map<String, TextureRef> TEXTURES = new LinkedHashMap<>(64, 0.75f, true);
    private static final Map<String, String> INITIALS = new LinkedHashMap<>();
    private static Platform platform;
    private static boolean unsupported;
    private static long frame;
    private static int uploads;

    private Faces() {
    }

    /** Where the textures go; without it (tests of other parts) faces are drawn as rectangles. */
    static void use(Platform p) {
        platform = p;
        unsupported = false;
        TEXTURES.clear();
    }

    /** Colored initial until the face is loaded. */
    public static void draw(HudGraphics g, String uuid, String name, int x, int y, int size) {
        TextureRef known = uuid == null ? null : TEXTURES.get(uuid);
        if (known != null) {
            g.texture(known, x, y, size, size, 0, 0, 8, 8, 8, 8);
            return;
        }
        int[] px = SkinFaces.face(uuid);
        if (px == null) {
            g.roundedRect(x, y, size, size, 2, 0xFF000000 | Rules.nameColor(uuid) & 0x7F7F7F);
            String l = initial(name);
            g.text(l, x + (size - g.textWidth(l)) / 2 + 1, y + (size - 8) / 2, SocialUi.TEXT, false);
        } else if (!upload(uuid, px)) {
            pixels(g, px, x, y, size);
        } else {
            g.texture(TEXTURES.get(uuid), x, y, size, size, 0, 0, 8, 8, 8, 8);
        }
    }

    private static boolean upload(String uuid, int[] px) {
        if (platform == null || unsupported || Rules.uuid(uuid) == null) {
            return false;
        }
        long now = System.nanoTime();
        if (now - frame > FRAME_NS) {
            frame = now;
            uploads = 0;
        }
        if (++uploads > UPLOADS) {
            return false;
        }
        String path = "social/face/" + uuid;
        if (!platform.uploadTexture(path, 8, 8, px)) {
            unsupported = true;
            return false;
        }
        TEXTURES.put(uuid, new TextureRef("lumora", path));
        if (TEXTURES.size() > KEPT) {
            var eldest = TEXTURES.entrySet().iterator();
            platform.releaseTexture(eldest.next().getValue().path());
            eldest.remove();
        }
        return true;
    }

    private static void pixels(HudGraphics g, int[] px, int x, int y, int size) {
        for (int row = 0; row < 8; row++) {
            int y0 = y + row * size / 8;
            int y1 = y + (row + 1) * size / 8;
            int col = 0;
            while (col < 8) {
                int c = px[row * 8 + col];
                int end = col + 1;
                while (end < 8 && px[row * 8 + end] == c) {
                    end++;
                }
                g.fill(x + col * size / 8, y0, x + end * size / 8, y1, c);
                col = end;
            }
        }
    }

    private static String initial(String name) {
        if (name == null || name.isEmpty()) {
            return "?";
        }
        String known = INITIALS.get(name);
        if (known == null) {
            if (INITIALS.size() > 1000) {
                INITIALS.clear();
            }
            known = name.substring(0, 1).toUpperCase(Locale.ROOT);
            INITIALS.put(name, known);
        }
        return known;
    }
}
