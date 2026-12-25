package dev.lumora.core.perf;

/** Block entities whose view distance the module "Performance" can shorten. */
public enum BlockEntityKind {
    SIGN("signs"),
    HEAD("heads"),
    BANNER("banners"),
    /** Chests, trapped chests, ender chests and shulker boxes. */
    CHEST("chests");

    private final String key;

    BlockEntityKind(String key) {
        this.key = key;
    }

    /** Suffix of the setting key ({@code distance_<key>}). */
    public String key() {
        return key;
    }
}
