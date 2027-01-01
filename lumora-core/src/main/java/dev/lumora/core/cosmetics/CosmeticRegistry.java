package dev.lumora.core.cosmetics;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.lumora.core.cosmetics.anim.Animation;
import dev.lumora.core.cosmetics.anim.AnimationParser;
import dev.lumora.core.cosmetics.model.GeoModel;
import dev.lumora.core.io.Json;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;

/**
 * All known cosmetics and emotes: the built-in ones from {@code assets/lumora/cosmetics/index.json} in the Lumora jar
 * and the player's own ones from the config folder:
 * <ul>
 * <li>{@code config/lumora/cosmetics/<folder>/} with a {@code .geo.json} model, a {@code .png} texture, optionally an
 * {@code .animation.json} file and a {@code cosmetic.json} with name, category, slot, attach point, animations;</li>
 * <li>{@code config/lumora/emotes/*.animation.json}: every animation in it becomes an emote; an
 * {@code .emotes.json} file with the same name says how they behave ({@code {"<animation>": {"type": ...}}}).</li>
 * </ul>
 * A {@code cosmetic.json} with {@code "symbol"} or {@code "title"} needs no model: it decorates the player's name.
 * {@code "options"} changes what the player can set for it, see {@link CosmeticOption}. A built-in one with
 * {@code "skin": true} is drawn with the skin of the player who has it on ({@link CosmeticDefinition#skin}); {@code "parts"}
 * names the texture of what it wears itself ({@link CosmeticDefinition#parts}).
 * {@code "sparks"} adds fireworks to a built-in one or, without a {@code "model"}, makes it of nothing else ({@link Fireworks.Kind}).
 * {@code "season"} puts a cosmetic or an emote into a {@link Season} as well.
 * New content needs only these files, no code. Broken files are skipped with a warning.
 */
public final class CosmeticRegistry {
    public static final String INDEX = "/assets/lumora/cosmetics/index.json";
    private static final String BASE = "/assets/lumora/cosmetics/";
    /** The model of what consists of sparks only. */
    private static final String NO_MODEL = "{\"minecraft:geometry\": [{\"bones\": []}]}";
    /** Largest own texture (the client's runtime texture limit). */
    static final int MAX_TEXTURE = 512;
    /** Largest own file read (models and animations are small text files). */
    static final long MAX_FILE = 2L * 1024 * 1024;

    private final Map<String, CosmeticDefinition> cosmetics = new LinkedHashMap<>();
    private final Map<String, EmoteDefinition> emotes = new LinkedHashMap<>();
    /** What can be chosen in emotes that are games, by the emote and by the id that is sent. */
    private final Map<String, List<EmoteDefinition>> choices = new HashMap<>();
    private final Map<String, EmoteDefinition> chosen = new HashMap<>();
    private final Consumer<String> warn;

    public CosmeticRegistry(Consumer<String> warn) {
        this.warn = warn == null ? s -> { } : warn;
    }

    public List<CosmeticDefinition> cosmetics() {
        return Collections.unmodifiableList(new ArrayList<>(cosmetics.values()));
    }

    public List<EmoteDefinition> emotes() {
        return Collections.unmodifiableList(new ArrayList<>(emotes.values()));
    }

    public CosmeticDefinition cosmetic(String id) {
        return id == null ? null : cosmetics.get(id);
    }

    public EmoteDefinition emote(String id) {
        return id == null ? null : emotes.getOrDefault(id, chosen.get(id));
    }

    public void register(CosmeticDefinition d) {
        cosmetics.put(d.id(), d);
    }

    public void register(EmoteDefinition d) {
        emotes.put(d.id(), d);
    }

    // --- built-in

    /** Loads the built-in content from the jar. */
    public void loadBuiltIn() {
        String index = resource(INDEX);
        if (index == null) {
            warn.accept("cosmetics index missing: " + INDEX);
            return;
        }
        loadIndex(index, this::resource);
    }

    /** Reads an index; {@code files} gives the text of {@code models/x.geo.json} and {@code animations/x.animation.json}. */
    void loadIndex(String json, java.util.function.Function<String, String> files) {
        JsonObject root;
        try {
            root = Json.parse(json).getAsJsonObject();
        } catch (RuntimeException e) {
            warn.accept("cosmetics index unreadable: " + e.getMessage());
            return;
        }
        Map<String, Map<String, Animation>> animationFiles = new HashMap<>();
        java.util.function.Function<String, Map<String, Animation>> anim = name -> animationFiles.computeIfAbsent(name, n -> {
            String text = files.apply(BASE + "animations/" + n + ".animation.json");
            if (text == null) {
                warn.accept("animation file missing: " + n);
                return Map.of();
            }
            try {
                return AnimationParser.parse(text);
            } catch (IllegalArgumentException e) {
                warn.accept("animation file " + n + ": " + e.getMessage());
                return Map.of();
            }
        });
        if (root.has("cosmetics") && root.get("cosmetics").isJsonArray()) {
            for (JsonElement el : root.getAsJsonArray("cosmetics")) {
                try {
                    JsonObject o = el.getAsJsonObject();
                    String id = str(o, "id", null);
                    String modelName = str(o, "model", id);
                    String modelText = files.apply(BASE + "models/" + modelName + ".geo.json");
                    NameStyle style = nameStyle(o);
                    if (id != null && style != null) {
                        register(new CosmeticDefinition(id, "lumora.cosmetics.item." + id, "lumora.cosmetics.item." + id + ".description",
                                true, CosmeticCategory.NAMETAGS, str(o, "type", ""), nameSlot(o, style), Rarity.of(str(o, "rarity", null)),
                                !o.has("unlocked") || o.get("unlocked").getAsBoolean(), null, null, null, 0, 0, Map.of(), null,
                                RenderMode.CUTOUT, 0, false, variants(o, null), style, null, options(o, style, null, Map.of(), null, false), false, null, null, false, season(o, id)));
                        continue;
                    }
                    Fireworks.Kind sparks = Fireworks.Kind.of(str(o, "sparks", null));
                    if (modelText == null && sparks != null && !o.has("model")) {
                        modelText = NO_MODEL;
                    }
                    if (id == null || modelText == null) {
                        warn.accept("cosmetic without id or model: " + o);
                        continue;
                    }
                    AttachPoint attach = attach(o);
                    GeoModel model = GeoModel.parse(modelText, attach);
                    Map<String, Animation> available = o.has("animationFile") ? anim.apply(str(o, "animationFile", id)) : Map.of();
                    Map<String, Animation> states = stateAnimations(o, available, id);
                    Animation overlay = overlay(o, available, id);
                    String slot = CosmeticSlot.normalize(str(o, "slot", id));
                    boolean skin = o.has("skin") && o.get("skin").getAsBoolean();
                    String parts = skin ? str(o, "parts", null) : null;
                    register(new CosmeticDefinition(id, "lumora.cosmetics.item." + id, "lumora.cosmetics.item." + id + ".description",
                            true, CosmeticCategory.of(str(o, "category", null), CosmeticSlot.of(slot)), str(o, "type", ""), slot,
                            Rarity.of(str(o, "rarity", null)), !o.has("unlocked") || o.get("unlocked").getAsBoolean(), model,
                            "lumora:textures/cosmetics/" + str(o, "texture", id) + ".png", null, 0, 0,
                            states, overlay, RenderMode.of(str(o, "render", null)),
                            o.has("previewYaw") ? o.get("previewYaw").getAsFloat() : 0, false, variants(o, parts != null ? parts : str(o, "texture", id)), null, follow(o),
                            options(o, null, slot, states, overlay, skin), skin, parts == null ? null : "lumora:textures/cosmetics/" + parts + ".png",
                            sparks, o.has("swims") && o.get("swims").getAsBoolean(), season(o, id)));
                } catch (RuntimeException e) {
                    warn.accept("cosmetic skipped: " + e.getMessage());
                }
            }
        }
        if (root.has("emotes") && root.get("emotes").isJsonArray()) {
            for (JsonElement el : root.getAsJsonArray("emotes")) {
                try {
                    JsonObject o = el.getAsJsonObject();
                    String id = str(o, "id", null);
                    Animation a = anim.apply(str(o, "file", "emotes")).get(str(o, "animation", "animation.lumora." + id));
                    if (id == null || a == null) {
                        warn.accept("emote without animation: " + id);
                        continue;
                    }
                    EmoteDefinition e = emote(id, o, a, anim.apply(str(o, "file", "emotes")))
                            .translated("lumora.cosmetics.emote." + id, "lumora.cosmetics.emote." + id + ".description")
                            .icon(str(o, "icon", "")).build();
                    register(e);
                    choices(e, o, anim.apply(str(o, "file", "emotes")), files);
                } catch (RuntimeException e) {
                    warn.accept("emote skipped: " + e.getMessage());
                }
            }
        }
    }

    /** An emote with everything {@code o} says about how it behaves. */
    private EmoteDefinition.Builder emote(String id, JsonObject o, Animation a, Map<String, Animation> available) {
        EmoteDefinition.Builder b = EmoteDefinition.builder().id(id).keyframes(canonical(a)).rarity(Rarity.of(str(o, "rarity", null)))
                .unlocked(flag(o, "unlocked")).sound(flag(o, "sound")).particles(flag(o, "particles"))
                .type(choice(o, "type", EmoteType.class, null, id))
                .duration(choice(o, "duration", EmoteDuration.class, null, id))
                .season(season(o, id))
                .together(o.has("together") && o.get("together").getAsBoolean())
                .distance(o.has("distance") ? o.get("distance").getAsDouble() : 0)
                .body(choice(o, "body", BodyType.class, BodyType.FULL_BODY, id))
                .beats(o.has("beats") ? o.get("beats").getAsInt() : 0);
        Animation joins = available.get(str(o, "partner", ""));
        if (joins != null) {
            Animation waits = available.get(str(o, "waiting", ""));
            b.partner(canonical(joins), waits == null ? null : canonical(waits));
        }
        return b;
    }

    /** {@code "choices": ["rock", ...]}: the emote is a game, models and texture {@code <id>_<choice>} and {@code <id>}. */
    private void choices(EmoteDefinition e, JsonObject o, Map<String, Animation> available, java.util.function.Function<String, String> files) {
        if (!o.has("choices")) {
            return;
        }
        JsonArray names = o.getAsJsonArray("choices");
        Animation win = canonical(available.get(str(o, "win", null))).with(e.keyframes().loop());
        Animation lose = canonical(available.get(str(o, "lose", null))).with(e.keyframes().loop());
        List<EmoteDefinition> all = new ArrayList<>();
        for (int i = 0; i < names.size(); i++) {
            String name = names.get(i).getAsString();
            GeoModel model = GeoModel.parse(files.apply(BASE + "models/" + e.id() + "_" + name + ".geo.json"), AttachPoint.RIGHT_ARM);
            all.add(e.with(name, new EmoteChoice(e, i, names.size(), model, "lumora:textures/cosmetics/" + e.id() + ".png", win, lose)));
        }
        choices.put(e.id(), List.copyOf(all));
        all.forEach(c -> chosen.put(c.id(), c));
    }

    /** What can be chosen in an emote that is a game, otherwise empty. */
    public List<EmoteDefinition> choices(EmoteDefinition e) {
        return choices.getOrDefault(e.id(), List.of());
    }

    private Season season(JsonObject o, String id) {
        String name = str(o, "season", null);
        Season s = Season.of(name);
        if (name != null && s == null) {
            warn.accept(id + ": season \"" + name + "\" unknown");
        }
        return s;
    }

    /** {@code true} unless switched off. */
    private static boolean flag(JsonObject o, String key) {
        return !o.has(key) || o.get(key).getAsBoolean();
    }

    /** The value of {@code type} named in {@code o} ({@code "upper_body"}); an unknown name is reported. */
    private <E extends Enum<E>> E choice(JsonObject o, String key, Class<E> type, E fallback, String id) {
        String name = str(o, key, null);
        if (name == null) {
            return fallback;
        }
        for (E e : type.getEnumConstants()) {
            if (e.name().equalsIgnoreCase(name.trim())) {
                return e;
            }
        }
        warn.accept(id + ": " + key + " \"" + name + "\" unknown");
        return fallback;
    }

    /** What can be set for it: what suits its kind, changed by its own {@code "options"} block. */
    private static List<CosmeticOption.Spec> options(JsonObject o, NameStyle style, String slot, Map<String, Animation> states, Animation overlay, boolean skin) {
        java.util.Set<CosmeticOption> all = CosmeticOption.defaults(style, slot, RenderMode.of(str(o, "render", null)),
                overlay != null || !states.isEmpty() || o.has("sparks"), follow(o));
        if (skin) {
            all.add(CosmeticOption.SKIN);
        }
        return CosmeticOption.specs(all, o.get("options"));
    }

    /** Built-in variants: the first uses the base texture, the others {@code <texture>_<variant>.png}. */
    private static List<CosmeticDefinition.Variant> variants(JsonObject o, String texture) {
        List<CosmeticDefinition.Variant> out = new ArrayList<>();
        if (o.has("variants") && o.get("variants").isJsonArray()) {
            for (JsonElement e : o.getAsJsonArray("variants")) {
                String v = e.isJsonObject() ? str(e.getAsJsonObject(), "id", null) : e.isJsonPrimitive() ? e.getAsString() : null;
                if (v == null || !v.matches("[a-z0-9_-]{1,32}")) {
                    continue;
                }
                // a model runs through the rainbow with its first texture, sparks have one with all colours
                boolean first = out.isEmpty() || v.equals(Fireworks.RGB) && o.has("model");
                String file = first ? texture : texture + "_" + v;
                boolean onlySparks = o.has("sparks") && !o.has("model");
                out.add(new CosmeticDefinition.Variant(v, "lumora.cosmetics.variant." + v,
                        onlySparks ? Fireworks.texture(v) : texture == null ? null : "lumora:textures/cosmetics/" + file + ".png"));
            }
        }
        return List.copyOf(out);
    }

    /** The attach point named in {@code o}, else the one of its slot, else the root. */
    private static AttachPoint attach(JsonObject o) {
        CosmeticSlot slot = CosmeticSlot.of(str(o, "slot", null));
        return AttachPoint.of(str(o, "attach", null), slot == null ? AttachPoint.ROOT : slot.attach);
    }

    /**
     * Symbol ({@code "symbol": "★"}) or title ({@code "title": "text"}, or {@code true} for the cosmetic's name) at the
     * player's name, or an animation of the name itself ({@code "effect": "wave"}); {@code null} if {@code o} has none.
     */
    private static NameStyle nameStyle(JsonObject o) {
        String symbol = NameStyle.clean(str(o, "symbol", null), NameStyle.MAX_SYMBOL);
        boolean isTitle = false;
        String text = null;
        if (o.has("title") && o.get("title").isJsonPrimitive()) {
            if (o.get("title").getAsJsonPrimitive().isBoolean()) {
                isTitle = o.get("title").getAsBoolean();
            } else {
                text = NameStyle.clean(o.get("title").getAsString(), NameStyle.MAX_TITLE);
                isTitle = text != null;
            }
        }
        NameFx.Effect effect = NameFx.Effect.of(str(o, "effect", null));
        return symbol == null && !isTitle && effect == null ? null
                : new NameStyle(symbol, isTitle, text, NameStyle.Color.of(str(o, "color", ""), NameStyle.Color.WHITE), effect);
    }

    /** {@code "follow": "ground"} or {@code "air"}: walks or floats after the player on its own. */
    private static Follower.Mode follow(JsonObject o) {
        return switch (str(o, "follow", "")) {
            case "ground" -> Follower.Mode.GROUND;
            case "air" -> Follower.Mode.AIR;
            case "perch" -> Follower.Mode.PERCH;
            default -> null;
        };
    }

    private static String nameSlot(JsonObject o, NameStyle style) {
        String slot = CosmeticSlot.normalize(str(o, "slot", style.title() ? "title" : style.symbol() != null ? "name_tag" : CosmeticSlot.NAME_STYLE.id()));
        CosmeticSlot s = CosmeticSlot.of(slot);
        if (style.effect() != null && (s == CosmeticSlot.NAME_STYLE || s == CosmeticSlot.NAME_EFFECT)) {
            // which of the two is up to the animation; older own files only know "name_style"
            return (style.effect().colorsOnly() ? CosmeticSlot.NAME_EFFECT : CosmeticSlot.NAME_STYLE).id();
        }
        return slot;
    }

    private Map<String, Animation> stateAnimations(JsonObject o, Map<String, Animation> available, String id) {
        Map<String, Animation> out = new LinkedHashMap<>();
        if (o.has("animations") && o.get("animations").isJsonObject()) {
            for (Map.Entry<String, JsonElement> e : o.getAsJsonObject("animations").entrySet()) {
                Animation a = available.get(e.getValue().getAsString());
                if (a == null) {
                    warn.accept(id + ": animation " + e.getValue().getAsString() + " not found");
                } else {
                    out.put(e.getKey().toLowerCase(Locale.ROOT), a);
                }
            }
        }
        return out;
    }

    private Animation overlay(JsonObject o, Map<String, Animation> available, String id) {
        String name = str(o, "overlay", null);
        if (name == null) {
            return null;
        }
        Animation a = available.get(name);
        if (a == null) {
            warn.accept(id + ": overlay animation " + name + " not found");
        }
        return a;
    }

    // --- own content

    /** Loads the player's own cosmetics and emotes from {@code config/lumora} ({@code configDir} = that folder). */
    public void loadCustom(Path lumoraConfig) {
        if (lumoraConfig == null) {
            return;
        }
        Path cosmeticsDir = lumoraConfig.resolve("cosmetics");
        if (Files.isDirectory(cosmeticsDir)) {
            try (DirectoryStream<Path> dirs = Files.newDirectoryStream(cosmeticsDir)) {
                for (Path dir : dirs) {
                    if (Files.isDirectory(dir)) {
                        try {
                            loadCustomCosmetic(dir);
                        } catch (IOException | RuntimeException e) {
                            warn.accept("own cosmetic " + dir.getFileName() + " skipped: " + e.getMessage());
                        }
                    }
                }
            } catch (IOException e) {
                warn.accept("cosmetics folder unreadable: " + e.getMessage());
            }
        }
        Path emotesDir = lumoraConfig.resolve("emotes");
        if (Files.isDirectory(emotesDir)) {
            try (DirectoryStream<Path> files = Files.newDirectoryStream(emotesDir, "*.animation.json")) {
                for (Path f : files) {
                    try {
                        String name = f.getFileName().toString().replace(".animation.json", "");
                        Path how = f.resolveSibling(name + ".emotes.json");
                        loadCustomEmotes(name, read(f), Files.isRegularFile(how) ? read(how) : "{}");
                    } catch (IOException | RuntimeException e) {
                        warn.accept("own emotes " + f.getFileName() + " skipped: " + e.getMessage());
                    }
                }
            } catch (IOException e) {
                warn.accept("emotes folder unreadable: " + e.getMessage());
            }
        }
    }

    void loadCustomEmotes(String fileName, String json, String how) {
        Map<String, Animation> all = AnimationParser.parse(json);
        JsonObject settings = Json.parse(how).getAsJsonObject();
        java.util.Set<String> parts = new java.util.HashSet<>(); // of a partner emote: no emotes of their own
        for (Map.Entry<String, JsonElement> e : settings.entrySet()) {
            if (!all.containsKey(e.getKey()) || !e.getValue().isJsonObject()) {
                warn.accept("own emotes " + fileName + ": no animation " + e.getKey());
                continue;
            }
            parts.add(str(e.getValue().getAsJsonObject(), "partner", ""));
            parts.add(str(e.getValue().getAsJsonObject(), "waiting", ""));
        }
        for (Map.Entry<String, Animation> e : all.entrySet()) {
            String anim = e.getKey();
            if (parts.contains(anim)) {
                continue;
            }
            String shortName = anim.startsWith("animation.") ? anim.substring(anim.lastIndexOf('.') + 1) : anim;
            String id = "custom:" + safe(fileName) + "/" + safe(anim);
            JsonObject o = settings.has(anim) && settings.get(anim).isJsonObject() ? settings.getAsJsonObject(anim) : new JsonObject();
            try {
                register(emote(id, o, e.getValue(), all).text(str(o, "name", pretty(shortName)), str(o, "description", fileName))
                        .custom(true).build());
            } catch (RuntimeException ex) {
                warn.accept("own emote " + id + " skipped: " + ex.getMessage());
            }
        }
    }

    private void loadCustomCosmetic(Path dir) throws IOException {
        JsonObject o = new JsonObject();
        Path meta = dir.resolve("cosmetic.json");
        if (Files.isRegularFile(meta)) {
            o = Json.parse(read(meta)).getAsJsonObject();
        }
        String folder = dir.getFileName().toString();
        String id = "custom:" + safe(str(o, "id", folder));
        NameStyle style = nameStyle(o);
        if (style != null) {
            register(new CosmeticDefinition(id, str(o, "name", style.text() != null ? style.text() : pretty(folder)),
                    str(o, "description", ""), false, CosmeticCategory.NAMETAGS, str(o, "type", ""), nameSlot(o, style),
                    Rarity.of(str(o, "rarity", null)), true, null, null, null, 0, 0, Map.of(), null, RenderMode.CUTOUT, 0, true,
                    List.of(), style, null, options(o, style, null, Map.of(), null, false), false, null, null, false, season(o, id)));
            return;
        }
        Path model = file(dir, str(o, "model", null), ".geo.json");
        Path texture = file(dir, str(o, "texture", null), ".png");
        if (model == null || texture == null) {
            throw new IOException("needs a .geo.json model and a .png texture");
        }
        AttachPoint attach = attach(o);
        GeoModel geo = GeoModel.parse(read(model), attach);
        if (o.has("offset") && o.get("offset").isJsonArray() && o.getAsJsonArray("offset").size() == 3) {
            JsonArray by = o.getAsJsonArray("offset");
            geo = geo.moved(by.get(0).getAsFloat(), by.get(1).getAsFloat(), by.get(2).getAsFloat());
        }
        int[] size = new int[2];
        int[] pixels = pixels(texture, size);
        Map<String, Animation> available = Map.of();
        Path animFile = file(dir, str(o, "animationFile", null), ".animation.json");
        String animText = animFile == null ? "{}" : read(animFile);
        if (!animText.trim().matches("\\{\\s*}")) { // an empty file: a model that does not move
            available = AnimationParser.parse(animText);
        }
        Map<String, Animation> states = stateAnimations(o, available, id);
        if (states.isEmpty() && !available.isEmpty() && !o.has("animations")) {
            states = Map.of("idle", available.values().iterator().next()); // one animation file, no mapping: always play it
        }
        Animation overlay = overlay(o, available, id);
        String slot = CosmeticSlot.normalize(str(o, "slot", id));
        register(new CosmeticDefinition(id, str(o, "name", pretty(folder)), str(o, "description", ""), false,
                CosmeticCategory.of(str(o, "category", null), CosmeticSlot.of(slot)), str(o, "type", ""), slot, Rarity.of(str(o, "rarity", null)),
                true, geo, null, pixels, size[0], size[1], states, overlay, RenderMode.of(str(o, "render", null)),
                o.has("previewYaw") ? o.get("previewYaw").getAsFloat() : 0, true, List.of(), null, follow(o),
                options(o, null, slot, states, overlay, false), false, null, null, false, season(o, id)));
    }

    private static Path file(Path dir, String named, String suffix) throws IOException {
        if (named != null) {
            Path p = dir.resolve(named).normalize();
            if (!p.startsWith(dir) || !Files.isRegularFile(p)) {
                throw new IOException("file not found: " + named);
            }
            return p;
        }
        try (DirectoryStream<Path> s = Files.newDirectoryStream(dir, "*" + suffix)) {
            for (Path p : s) {
                return p;
            }
        }
        return null;
    }

    private static int[] pixels(Path png, int[] size) throws IOException {
        if (Files.size(png) > MAX_FILE) {
            throw new IOException("texture too large");
        }
        java.awt.image.BufferedImage img = javax.imageio.ImageIO.read(png.toFile());
        if (img == null) {
            throw new IOException("not a PNG image");
        }
        if (img.getWidth() > MAX_TEXTURE || img.getHeight() > MAX_TEXTURE) {
            throw new IOException("texture larger than " + MAX_TEXTURE + " px");
        }
        size[0] = img.getWidth();
        size[1] = img.getHeight();
        return img.getRGB(0, 0, size[0], size[1], null, 0, size[0]);
    }

    private static String read(Path p) throws IOException {
        if (Files.size(p) > MAX_FILE) {
            throw new IOException("file too large: " + p.getFileName());
        }
        return new String(Files.readAllBytes(p), StandardCharsets.UTF_8);
    }

    // --- helpers

    /** Emote bones under the names of other rigs ({@code rightArm}, {@code torso}, {@code bipedHead}) get Lumora's names. */
    static Animation canonical(Animation a) {
        Map<String, Animation.BoneTrack> bones = new LinkedHashMap<>();
        boolean changed = false;
        for (int i = 0; i < a.boneCount(); i++) {
            String name = a.boneName(i);
            AttachPoint p = AttachPoint.byBone(name);
            String canon = p == null ? name : p.boneName();
            changed |= !canon.equals(name);
            bones.put(canon, a.bone(i));
        }
        return changed ? new Animation(a.name(), a.length(), a.loop(), bones, a.events()) : a;
    }

    private static String safe(String s) {
        return s.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_.\\-/]", "_");
    }

    static String pretty(String s) {
        String t = s.replace('_', ' ').replace('-', ' ').trim();
        return t.isEmpty() ? s : Character.toUpperCase(t.charAt(0)) + t.substring(1);
    }

    private static String str(JsonObject o, String key, String fallback) {
        if (o != null && o.has(key) && o.get(key).isJsonPrimitive()) {
            return o.get(key).getAsString();
        }
        return fallback;
    }

    private String resource(String path) {
        try (InputStream in = CosmeticRegistry.class.getResourceAsStream(path)) {
            if (in == null) {
                return null;
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
            return out.toString(StandardCharsets.UTF_8.name());
        } catch (IOException e) {
            warn.accept("cannot read " + path + ": " + e.getMessage());
            return null;
        }
    }
}
