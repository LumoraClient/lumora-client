package dev.lumora.core.perf;

import java.util.HashMap;
import java.util.Map;

/** Groups of particles the module "Performance" can hide. Ids of all Minecraft versions, without namespace. */
public enum ParticleKind {
    EXPLOSION("explosion", "explosion", "explosion_emitter", "poof", "gust", "gust_emitter_large", "gust_emitter_small", "small_gust",
            // 1.8.9, 1.12.2
            "explode", "largeexplode", "hugeexplosion"),
    /** Breaking and hitting blocks; the version adapter also asks for it where Minecraft creates these directly. */
    BLOCK("block", "block", "block_crumble", "dust_pillar", "blockcrack", "blockdust"),
    POTION("potion", "effect", "entity_effect", "ambient_entity_effect", "instant_effect", "witch",
            "spell", "instantspell", "mobspell", "mobspellambient", "witchmagic"),
    TOTEM("totem", "totem_of_undying", "totem"),
    SMOKE("smoke", "smoke", "large_smoke", "white_smoke", "campfire_cosy_smoke", "campfire_signal_smoke", "largesmoke"),
    CRIT("crit", "crit", "enchanted_hit", "damage_indicator", "sweep_attack", "magiccrit", "damageindicator", "sweepattack"),
    FIREWORK("firework", "firework", "fireworksspark"),
    WATER("water", "rain", "splash", "bubble", "bubble_pop", "bubble_column_up", "current_down", "underwater", "fishing",
            "droplet", "wake", "suspended");

    private static final Map<String, ParticleKind> BY_ID = new HashMap<>();

    static {
        for (ParticleKind k : values()) {
            for (String id : k.ids) {
                BY_ID.put(id, k);
            }
        }
    }

    private final String key;
    private final String[] ids;

    ParticleKind(String key, String... ids) {
        this.key = key;
        this.ids = ids;
    }

    /** Suffix of the setting key ({@code particle_<key>}). */
    public String key() {
        return key;
    }

    /**
     * The group of a particle type, or null if it belongs to none.
     *
     * @param id path of the registry id, or the name in 1.8.9 and 1.12.2 (with or without a trailing {@code _}); look it up
     *           once per type, not per particle
     */
    public static ParticleKind of(String id) {
        if (id == null) {
            return null;
        }
        String s = id.toLowerCase(java.util.Locale.ROOT);
        int colon = s.indexOf(':');
        if (colon >= 0) {
            s = s.substring(colon + 1);
        }
        return BY_ID.get(s.endsWith("_") ? s.substring(0, s.length() - 1) : s);
    }
}
