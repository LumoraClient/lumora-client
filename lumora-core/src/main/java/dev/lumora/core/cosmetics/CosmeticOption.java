package dev.lumora.core.cosmetics;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.lumora.core.cosmetics.CosmeticsState.Options;
import dev.lumora.social.Rules;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Everything that can be set for a single cosmetic, in the order the menu shows it. This is the only place that knows
 * which setting exists, its range and where {@link Options} keeps it; the menu draws whatever a definition lists.
 * A new setting needs a constant here, a value in {@link Options} (with its file and server form) and its use where
 * the cosmetic is drawn.
 * <p>
 * Which ones a cosmetic has follows from what it is ({@link #defaults}); a definition can change that with
 * {@code "options": {"turn": true, "color": false, "size": {"min": 80, "max": 120}}}.
 */
public enum CosmeticOption {
    /** Name of the player whose skin it shows; only for cosmetics with a skin, see {@link Options#skin}. */
    SKIN(Kind.TEXT, 0, 0, 0, 0, ""),
    /** Up (positive) and down. */
    HEIGHT(Kind.SLIDER, -CosmeticsState.MAX_OFFSET, CosmeticsState.MAX_OFFSET, 0.5f, 0, "px"),
    SIDE(Kind.SLIDER, -CosmeticsState.MAX_OFFSET, CosmeticsState.MAX_OFFSET, 0.5f, 0, "px"),
    /** Forward (positive) and back; the offset counts the other way round. */
    DEPTH(Kind.SLIDER, -CosmeticsState.MAX_OFFSET, CosmeticsState.MAX_OFFSET, 0.5f, 0, "px"),
    SIZE(Kind.SLIDER, Rules.COSMETIC_SCALE_MIN, Rules.COSMETIC_SCALE_MAX, 5, 100, "%"),
    TURN(Kind.SLIDER, -Rules.COSMETIC_TURN_MAX, Rules.COSMETIC_TURN_MAX, 5, 0, "°"),
    LEAN(Kind.SLIDER, -Rules.COSMETIC_TILT_MAX, Rules.COSMETIC_TILT_MAX, 1, 0, "°"),
    TILT(Kind.SLIDER, -Rules.COSMETIC_TILT_MAX, Rules.COSMETIC_TILT_MAX, 1, 0, "°"),
    /** The value is an opaque ARGB colour, 0 for the colours of the texture. */
    COLOR(Kind.COLOR, 0, 0, 0, 0, ""),
    OPACITY(Kind.SLIDER, Rules.COSMETIC_OPACITY_MIN, 100, 5, 100, "%"),
    /** 0 or 1; the default is what the cosmetic is made for. */
    GLOW(Kind.SWITCH, 0, 1, 1, 0, ""),
    SPEED(Kind.SLIDER, Rules.COSMETIC_SPEED_MIN, Rules.COSMETIC_SPEED_MAX, 5, 100, "%"),
    /** Speed and strength of an animated name: older than the other settings, so they are kept in the offset. */
    NAME_SPEED(Kind.SLIDER, -CosmeticsState.MAX_OFFSET, CosmeticsState.MAX_OFFSET, 0.5f, 0, ""),
    NAME_STRENGTH(Kind.SLIDER, -CosmeticsState.MAX_OFFSET, CosmeticsState.MAX_OFFSET, 0.5f, 0, "");

    /** How the menu shows it. */
    public enum Kind { SLIDER, COLOR, SWITCH, TEXT }

    /** A setting one cosmetic has, with the range it allows. */
    public record Spec(CosmeticOption option, float min, float max) {
        public Spec(CosmeticOption option) {
            this(option, option.min, option.max);
        }

        /** In range and on a step. */
        public float clamp(float value) {
            float c = Math.max(min, Math.min(max, value));
            return option.step <= 0 ? c : Math.max(min, Math.min(max, Math.round(c / option.step) * option.step));
        }
    }

    private static final Set<NameFx.Effect> STEADY = EnumSet.of(NameFx.Effect.GRADIENT);
    /** Name animations without anything the strength could change. */
    private static final Set<NameFx.Effect> ONE_STRENGTH = EnumSet.of(NameFx.Effect.GRADIENT, NameFx.Effect.SCROLLING,
            NameFx.Effect.RAINBOW, NameFx.Effect.TYPEWRITER, NameFx.Effect.BLINKING, NameFx.Effect.METALLIC,
            NameFx.Effect.GOLDEN_SHINE, NameFx.Effect.OUTLINE, NameFx.Effect.RADAR, NameFx.Effect.STRIPES, NameFx.Effect.OPAL,
            NameFx.Effect.DECODE);
    /** Name animations that are not made of a palette. */
    private static final Set<NameFx.Effect> OWN_COLORS = EnumSet.of(NameFx.Effect.RAINBOW, NameFx.Effect.DRAGON, NameFx.Effect.OPAL,
            NameFx.Effect.DISCO);

    public final Kind kind;
    public final float min;
    public final float max;
    /** The menu moves it by this much. */
    public final float step;
    private final float normal;
    /** What stands behind the number in the menu. */
    public final String unit;

    CosmeticOption(Kind kind, float min, float max, float step, float normal, String unit) {
        this.kind = kind;
        this.min = min;
        this.max = max;
        this.step = step;
        this.normal = normal;
        this.unit = unit;
    }

    public String id() {
        return name().toLowerCase(Locale.ROOT);
    }

    /** The value a cosmetic has without any choice. */
    public float normal(CosmeticDefinition d) {
        return this == GLOW ? d.render() == RenderMode.EMISSIVE ? 1 : 0 : normal;
    }

    /** The value of a slider or switch ({@link #COLOR}: see {@link Options#color}). */
    public float get(CosmeticDefinition d, Options o) {
        return switch (this) {
            case HEIGHT, NAME_STRENGTH -> o.y();
            case SIDE, NAME_SPEED -> o.x();
            case DEPTH -> 0f - o.z();
            case SIZE -> o.scale();
            case TURN -> o.turn();
            case LEAN -> o.lean();
            case TILT -> o.tilt();
            case COLOR -> o.color();
            case SKIN -> o.skin() == null ? 0 : 1;
            case OPACITY -> o.opacity();
            case GLOW -> o.glow() == 0 ? normal(d) : o.glow() > 0 ? 1 : 0;
            case SPEED -> o.speed();
        };
    }

    /** {@code o} with this value. */
    public Options with(CosmeticDefinition d, Options o, float v) {
        int n = Math.round(v);
        return switch (this) {
            case HEIGHT, NAME_STRENGTH -> o.withOffset(o.x(), v, o.z());
            case SIDE, NAME_SPEED -> o.withOffset(v, o.y(), o.z());
            case DEPTH -> o.withOffset(o.x(), o.y(), 0f - v);
            case SIZE -> o.withScale(n);
            case TURN -> o.withRotation(o.lean(), n, o.tilt());
            case LEAN -> o.withRotation(n, o.turn(), o.tilt());
            case TILT -> o.withRotation(o.lean(), o.turn(), n);
            case COLOR, SKIN -> throw new IllegalArgumentException(id() + " is no number");
            case OPACITY -> o.withOpacity(n);
            case GLOW -> o.withGlow(v == normal(d) ? 0 : n > 0 ? 1 : -1);
            case SPEED -> o.withSpeed(n);
        };
    }

    /** {@code o} without this choice. */
    public Options reset(CosmeticDefinition d, Options o) {
        return this == COLOR ? o.withColor(0) : this == SKIN ? o.withSkin(null) : with(d, o, normal(d));
    }

    /** Whether the player changed it. */
    public boolean changed(CosmeticDefinition d, Options o) {
        return this == COLOR ? o.color() != 0 : get(d, o) != normal(d);
    }

    /** The settings that do something for a cosmetic of this kind. */
    static Set<CosmeticOption> defaults(NameStyle name, String slotId, RenderMode render, boolean animated, Follower.Mode follow) {
        Set<CosmeticOption> out = EnumSet.noneOf(CosmeticOption.class);
        if (name != null) {
            // symbols and titles have Minecraft's chat colours to choose from (their variants) and nothing else
            NameFx.Effect e = name.effect();
            if (e != null) {
                if (!STEADY.contains(e)) {
                    out.add(NAME_SPEED);
                }
                if (!ONE_STRENGTH.contains(e)) {
                    out.add(NAME_STRENGTH);
                }
                if (!OWN_COLORS.contains(e)) {
                    out.add(COLOR);
                }
            }
            return out;
        }
        out.addAll(EnumSet.of(HEIGHT, SIZE, COLOR, GLOW));
        if (follow == null) {
            // a pet runs where it wants, there is no "beside" for it
            out.addAll(EnumSet.of(SIDE, DEPTH));
            CosmeticSlot slot = CosmeticSlot.of(slotId);
            if (slot == null) {
                out.addAll(EnumSet.of(TURN, LEAN, TILT));
            } else {
                switch (slot) {
                    case HEAD, ABOVE_HEAD -> out.addAll(EnumSet.of(TURN, LEAN, TILT));
                    case EYES, FACE, EARS, FOREHEAD, BEHIND_HEAD, BACK, AROUND -> out.addAll(EnumSet.of(LEAN, TILT));
                    case WINGS, CAPE -> out.add(LEAN);
                    case SHOULDER_PET -> out.add(TURN);
                    default -> { }
                }
            }
        }
        if (render != RenderMode.CUTOUT) {
            out.add(OPACITY);
        }
        if (animated) {
            out.add(SPEED);
        }
        return out;
    }

    /** The settings of a cosmetic: {@link #defaults}, changed by the {@code "options"} block of its JSON (may be null). */
    static List<Spec> specs(Set<CosmeticOption> defaults, JsonElement block) {
        JsonObject o = block != null && block.isJsonObject() ? block.getAsJsonObject() : new JsonObject();
        List<Spec> out = new ArrayList<>();
        boolean model = defaults.contains(HEIGHT);
        for (CosmeticOption option : values()) {
            JsonElement e = o.get(option.id());
            boolean has = defaults.contains(option);
            if (!has && (!model || option == NAME_SPEED || option == NAME_STRENGTH || option == SKIN)) {
                continue; // a model has no name to animate and the other way round
            }
            if (e != null && e.isJsonPrimitive() && e.getAsJsonPrimitive().isBoolean()) {
                has = e.getAsBoolean();
            } else if (e != null && e.isJsonObject()) {
                float lo = number(e.getAsJsonObject(), "min", option.min, option);
                float hi = number(e.getAsJsonObject(), "max", option.max, option);
                if (option.kind == Kind.SLIDER && lo < hi) {
                    out.add(new Spec(option, lo, hi));
                    continue;
                }
                has = true;
            }
            if (has) {
                out.add(new Spec(option));
            }
        }
        return List.copyOf(out);
    }

    private static float number(JsonObject o, String key, float fallback, CosmeticOption option) {
        JsonElement e = o.get(key);
        if (e == null || !e.isJsonPrimitive() || !e.getAsJsonPrimitive().isNumber() || Float.isNaN(e.getAsFloat())) {
            return fallback;
        }
        return Math.max(option.min, Math.min(option.max, e.getAsFloat()));
    }
}
