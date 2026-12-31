package dev.lumora.core.cosmetics;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.lumora.core.io.AtomicFiles;
import dev.lumora.core.io.Json;
import dev.lumora.social.Rules;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * What the player wears and likes, saved in {@code config/lumora/cosmetics.json}: equipped cosmetics, favourite
 * cosmetics and emotes and the order of the emotes in the emote wheel. Only this client knows it; nothing is sent
 * anywhere.
 */
public final class CosmeticsState {
    /** Slots on every page of the emote wheel. */
    public static final int WHEEL_SLOTS = 6;
    /** Places per page in the "wheel" list of older files (at most 10 were shown, 6 by default). */
    private static final int OLD_WHEEL_SLOTS = 10;
    /** Largest cosmetic offset in pixels per axis (as the sync server allows). */
    public static final float MAX_OFFSET = (float) Rules.COSMETIC_OFFSET_MAX;

    /**
     * Options of one cosmetic: variant id ({@code null}: default) and offset in Bedrock pixels (y up). Which of them a
     * cosmetic offers says {@link CosmeticOption}.
     *
     * @param scale   size in percent
     * @param lean    turned forward (degrees), {@code turn} around the player's axis, {@code tilt} to the side
     * @param color   colour chosen instead of the texture's own ones, {@code 0}: none, otherwise opaque ARGB
     * @param opacity percent
     * @param speed   of the animation, percent
     * @param glow    1 drawn with full light, -1 not (although made to glow), 0 as it is made
     * @param skin    name of the player whose skin a cosmetic with a skin shows, {@code null}: of the one who has it on
     */
    public record Options(String variant, float x, float y, float z, int scale, int lean, int turn, int tilt, int color,
                          int opacity, int speed, int glow, String skin) {
        public static final Options DEFAULT = new Options(null, 0, 0, 0);

        public Options {
            scale = Math.max(Rules.COSMETIC_SCALE_MIN, Math.min(Rules.COSMETIC_SCALE_MAX, scale));
            lean = Math.max(-Rules.COSMETIC_TILT_MAX, Math.min(Rules.COSMETIC_TILT_MAX, lean));
            turn = Math.max(-Rules.COSMETIC_TURN_MAX, Math.min(Rules.COSMETIC_TURN_MAX, turn));
            tilt = Math.max(-Rules.COSMETIC_TILT_MAX, Math.min(Rules.COSMETIC_TILT_MAX, tilt));
            color = color == 0 ? 0 : color | 0xFF000000;
            opacity = Math.max(Rules.COSMETIC_OPACITY_MIN, Math.min(100, opacity));
            speed = Math.max(Rules.COSMETIC_SPEED_MIN, Math.min(Rules.COSMETIC_SPEED_MAX, speed));
            glow = Integer.signum(glow);
            skin = dev.lumora.social.PlayerSkins.name(skin);
        }

        public Options(String variant, float x, float y, float z) {
            this(variant, x, y, z, 100, 0, 0, 0, 0, 100, 100, 0, null);
        }

        public Options(String variant, float x, float y, float z, int scale, int lean, int turn, int tilt, int color, int opacity, int speed, int glow) {
            this(variant, x, y, z, scale, lean, turn, tilt, color, opacity, speed, glow, null);
        }

        public boolean hasOffset() {
            return x != 0 || y != 0 || z != 0;
        }

        /** Whether the mesh gets another size or direction. */
        public boolean hasShape() {
            return scale != 100 || lean != 0 || turn != 0 || tilt != 0;
        }

        public Options withVariant(String v) {
            return new Options(v, x, y, z, scale, lean, turn, tilt, color, opacity, speed, glow, skin);
        }

        public Options withOffset(float nx, float ny, float nz) {
            return new Options(variant, clamp(nx), clamp(ny), clamp(nz), scale, lean, turn, tilt, color, opacity, speed, glow, skin);
        }

        public Options withScale(int percent) {
            return new Options(variant, x, y, z, percent, lean, turn, tilt, color, opacity, speed, glow, skin);
        }

        public Options withRotation(int nlean, int nturn, int ntilt) {
            return new Options(variant, x, y, z, scale, nlean, nturn, ntilt, color, opacity, speed, glow, skin);
        }

        /** {@code rgb} 0 with alpha 0 takes the colour away again. */
        public Options withColor(int argb) {
            return new Options(variant, x, y, z, scale, lean, turn, tilt, argb, opacity, speed, glow, skin);
        }

        public Options withOpacity(int percent) {
            return new Options(variant, x, y, z, scale, lean, turn, tilt, color, percent, speed, glow, skin);
        }

        public Options withSpeed(int percent) {
            return new Options(variant, x, y, z, scale, lean, turn, tilt, color, opacity, percent, glow, skin);
        }

        public Options withGlow(int g) {
            return new Options(variant, x, y, z, scale, lean, turn, tilt, color, opacity, speed, g, skin);
        }

        public Options withSkin(String player) {
            return new Options(variant, x, y, z, scale, lean, turn, tilt, color, opacity, speed, glow, player);
        }

        /** How the texture is drawn with these options, for a cosmetic made for {@code made}. */
        public RenderMode render(RenderMode made) {
            if (glow > 0) {
                return RenderMode.EMISSIVE;
            }
            return glow < 0 && made == RenderMode.EMISSIVE || opacity < 100 && made == RenderMode.CUTOUT ? RenderMode.TRANSLUCENT : made;
        }

        /** Everything but the variant and the skin that is not the default, as the file and the server have it. */
        void write(JsonObject to) {
            if (hasOffset()) {
                to.add("offset", numbers(x, y, z));
            }
            JsonObject all = new JsonObject();
            all.addProperty("scale", scale);
            all.addProperty("opacity", opacity);
            all.addProperty("speed", speed);
            all.add("rot", numbers(lean, turn, tilt));
            if (color != 0) {
                all.addProperty("color", String.format("#%06X", color & 0xFFFFFF));
            }
            if (glow != 0) {
                all.addProperty("glow", glow > 0);
            }
            Rules.cosmeticOptions(all, to); // leaves out what is the default
        }

        /** Reads what {@link #write} wrote; missing, unknown and broken values are the default. */
        static Options read(String variant, JsonObject from) {
            float[] off = new float[3];
            if (from.has("offset") && from.get("offset").isJsonArray()) {
                JsonArray a = from.getAsJsonArray("offset");
                for (int i = 0; i < 3 && i < a.size(); i++) {
                    off[i] = a.get(i).isJsonPrimitive() && a.get(i).getAsJsonPrimitive().isNumber() ? a.get(i).getAsFloat() : 0;
                }
            }
            JsonObject o = new JsonObject();
            Rules.cosmeticOptions(from, o);
            JsonArray rot = o.has("rot") ? o.getAsJsonArray("rot") : numbers(0, 0, 0);
            return new Options(variant, clamp(off[0]), clamp(off[1]), clamp(off[2]), number(o, "scale"),
                    rot.get(0).getAsInt(), rot.get(1).getAsInt(), rot.get(2).getAsInt(),
                    o.has("color") ? 0xFF000000 | Integer.parseInt(o.get("color").getAsString().substring(1), 16) : 0,
                    number(o, "opacity"), number(o, "speed"), !o.has("glow") ? 0 : o.get("glow").getAsBoolean() ? 1 : -1);
        }

        private static int number(JsonObject o, String percent) {
            return o.has(percent) ? o.get(percent).getAsInt() : 100;
        }

        private static JsonArray numbers(Number... values) {
            JsonArray a = new JsonArray();
            for (Number n : values) {
                a.add(new com.google.gson.JsonPrimitive(n));
            }
            return a;
        }

        static float clamp(float v) {
            float c = Math.max(-MAX_OFFSET, Math.min(MAX_OFFSET, v));
            return Math.round(c * 2) / 2f;
        }
    }

    private final Path file;
    private final Set<String> equipped = new LinkedHashSet<>();
    private final Set<String> favorites = new LinkedHashSet<>();
    private final Set<String> emoteFavorites = new LinkedHashSet<>();
    /** Every own emote once, in the order of the wheel ({@link #arrangeWheel}). */
    private final List<String> wheel = new ArrayList<>();
    private final java.util.Map<String, Options> options = new java.util.LinkedHashMap<>();
    private volatile long touched;

    public CosmeticsState(Path file) {
        this.file = file;
    }

    public synchronized Set<String> equipped() {
        return new LinkedHashSet<>(equipped);
    }

    public synchronized boolean isEquipped(String id) {
        return equipped.contains(id);
    }

    /**
     * Puts on a cosmetic; others in the same slot come off. Returns the ids taken off.
     */
    public synchronized List<String> equip(CosmeticDefinition d, CosmeticRegistry registry) {
        List<String> off = new ArrayList<>();
        for (String id : new ArrayList<>(equipped)) {
            CosmeticDefinition other = registry.cosmetic(id);
            if (other != null && !id.equals(d.id()) && other.slot().equals(d.slot())) {
                equipped.remove(id);
                off.add(id);
            }
        }
        equipped.add(d.id());
        save();
        return off;
    }

    public synchronized void unequip(String id) {
        if (equipped.remove(id)) {
            save();
        }
    }

    /** Replaces everything worn (the preview's "apply"). */
    public synchronized void setEquipped(Collection<String> ids) {
        equipped.clear();
        equipped.addAll(ids);
        save();
    }

    public synchronized boolean isFavorite(String id) {
        return favorites.contains(id);
    }

    public synchronized void toggleFavorite(String id) {
        if (!favorites.remove(id)) {
            favorites.add(id);
        }
        save();
    }

    public synchronized boolean isEmoteFavorite(String id) {
        return emoteFavorites.contains(id);
    }

    public synchronized void toggleEmoteFavorite(String id) {
        if (!emoteFavorites.remove(id)) {
            emoteFavorites.add(id);
        }
        save();
    }

    /** Emote in wheel slot {@code index}, {@code null} for the free ones at the end of the last page. */
    public synchronized String slot(int index) {
        return index < 0 || index >= wheel.size() ? null : wheel.get(index);
    }

    /** Pages of the emote wheel: as many as the own emotes need. */
    public synchronized int wheelPages() {
        return Math.max(1, (wheel.size() + WHEEL_SLOTS - 1) / WHEEL_SLOTS);
    }

    /** Index of slot {@code i} on wheel page {@code page}. */
    public static int slotIndex(int page, int i) {
        return page * WHEEL_SLOTS + i;
    }

    /** Variant and offset chosen for a cosmetic ({@link Options#DEFAULT} if none). */
    public synchronized Options options(String id) {
        Options o = options.get(id);
        return o == null ? Options.DEFAULT : o;
    }

    /** When an option was changed last ({@link System#currentTimeMillis}); the sync waits until it stays as it is. */
    long touched() {
        return touched;
    }

    /** Like {@link #setOptions} but without writing the file yet (while a slider is dragged); {@link #flush} writes. */
    public synchronized void setOptionsQuiet(String id, Options o) {
        touched = System.currentTimeMillis();
        if (o == null || o.equals(Options.DEFAULT)) {
            options.remove(id);
        } else {
            options.put(id, o);
        }
    }

    /** Writes the file now. */
    public synchronized void flush() {
        save();
    }

    public synchronized void setOptions(String id, Options o) {
        if (o == null || o.equals(Options.DEFAULT)) {
            if (options.remove(id) == null) {
                return;
            }
        } else if (o.equals(options.put(id, o))) {
            return;
        }
        touched = System.currentTimeMillis();
        save();
    }

    /** Puts an emote of the wheel into slot {@code index}; the one that was there takes its place. */
    public synchronized void swapSlot(int index, String emoteId) {
        int from = wheel.indexOf(emoteId);
        if (from >= 0 && index >= 0 && index < wheel.size() && index != from) {
            java.util.Collections.swap(wheel, index, from);
            save();
        }
    }

    /**
     * Makes the wheel hold every emote of {@code owned} exactly once: those with a slot keep it, the others fill the
     * gaps, first the ones that had a slot further back, then in the order of {@code owned}.
     */
    public synchronized void arrangeWheel(Collection<String> owned) {
        Set<String> rest = new LinkedHashSet<>(owned);
        String[] next = new String[rest.size()];
        for (int i = 0; i < next.length && i < wheel.size(); i++) {
            if (rest.remove(wheel.get(i))) {
                next[i] = wheel.get(i);
            }
        }
        Set<String> order = new LinkedHashSet<>(wheel);
        order.retainAll(rest);
        order.addAll(rest);
        java.util.Iterator<String> it = order.iterator();
        for (int i = 0; i < next.length; i++) {
            if (next[i] == null) {
                next[i] = it.next();
            }
        }
        List<String> arranged = List.of(next);
        if (!arranged.equals(wheel)) {
            wheel.clear();
            wheel.addAll(arranged);
            save();
        }
    }

    /** Forgets what no longer exists, and all but the first of several cosmetics whose places have become one. */
    public synchronized void prune(CosmeticRegistry registry) {
        Set<String> taken = new java.util.HashSet<>();
        if (equipped.removeIf(id -> {
            CosmeticDefinition d = registry.cosmetic(id);
            return d == null || !taken.add(d.slot());
        })) {
            save();
        }
    }

    public synchronized void load() {
        if (file == null || !Files.isRegularFile(file)) {
            return;
        }
        try {
            JsonObject o = Json.parse(new String(Files.readAllBytes(file), StandardCharsets.UTF_8)).getAsJsonObject();
            readSet(o, "equipped", equipped);
            readSet(o, "favorites", favorites);
            readSet(o, "emoteFavorites", emoteFavorites);
            options.clear();
            if (o.has("options") && o.get("options").isJsonObject()) {
                for (java.util.Map.Entry<String, JsonElement> e : o.getAsJsonObject("options").entrySet()) {
                    if (!e.getValue().isJsonObject()) {
                        continue;
                    }
                    JsonObject op = e.getValue().getAsJsonObject();
                    String variant = op.has("variant") && op.get("variant").isJsonPrimitive() ? op.get("variant").getAsString() : null;
                    Options opt = Options.read(variant, op);
                    if (op.has("skin") && op.get("skin").isJsonPrimitive()) {
                        opt = opt.withSkin(op.get("skin").getAsString());
                    }
                    if (!opt.equals(Options.DEFAULT)) {
                        options.put(e.getKey(), opt);
                    }
                }
            }
            wheel.clear();
            if (o.has("wheelOrder") && o.get("wheelOrder").isJsonArray()) {
                for (JsonElement e : o.getAsJsonArray("wheelOrder")) {
                    wheel.add(e.isJsonPrimitive() ? e.getAsString() : null);
                }
            } else if (o.has("wheel") && o.get("wheel").isJsonArray()) {
                readOldWheel(o.getAsJsonArray("wheel"));
            }
        } catch (IOException | RuntimeException e) {
            // a broken file starts empty; the next change writes a good one
        }
    }

    /** The first six places of every page stay where they are, what stood behind them comes last. */
    private void readOldWheel(JsonArray a) {
        List<String> behind = new ArrayList<>();
        for (int i = 0; i < a.size(); i++) {
            String id = a.get(i).isJsonPrimitive() && !a.get(i).getAsString().isEmpty() ? a.get(i).getAsString() : null;
            if (i % OLD_WHEEL_SLOTS < WHEEL_SLOTS) {
                wheel.add(id);
            } else if (id != null) {
                behind.add(id);
            }
        }
        wheel.addAll(behind);
    }

    private static void readSet(JsonObject o, String key, Set<String> into) {
        into.clear();
        if (o.has(key) && o.get(key).isJsonArray()) {
            for (JsonElement e : o.getAsJsonArray(key)) {
                if (e.isJsonPrimitive()) {
                    into.add(e.getAsString());
                }
            }
        }
    }

    private void save() {
        if (file == null) {
            return;
        }
        JsonObject o = new JsonObject();
        o.add("equipped", array(equipped));
        o.add("favorites", array(favorites));
        o.add("emoteFavorites", array(emoteFavorites));
        JsonArray w = new JsonArray();
        for (String s : wheel) {
            w.add(new com.google.gson.JsonPrimitive(s == null ? "" : s));
        }
        o.add("wheelOrder", w);
        JsonObject opts = new JsonObject();
        for (java.util.Map.Entry<String, Options> e : options.entrySet()) {
            JsonObject op = new JsonObject();
            if (e.getValue().variant() != null) {
                op.addProperty("variant", e.getValue().variant());
            }
            if (e.getValue().skin() != null) {
                op.addProperty("skin", e.getValue().skin());
            }
            e.getValue().write(op);
            opts.add(e.getKey(), op);
        }
        o.add("options", opts);
        try {
            AtomicFiles.write(file, o.toString());
        } catch (IOException | RuntimeException e) {
            // not saved: the choice stays for this session
        }
    }

    private static JsonArray array(Set<String> s) {
        JsonArray a = new JsonArray();
        for (String id : s) {
            a.add(new com.google.gson.JsonPrimitive(id));
        }
        return a;
    }
}
