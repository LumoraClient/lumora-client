package dev.lumora.api.addon;

/** Capabilities an addon must declare in {@code lumora-addon.json} before the API hands them out. */
public enum AddonPermission {
    /** Register HUD widgets. */
    HUD("hud"),
    /** Register Lumora keybinds. */
    KEYBINDS("keybinds"),
    /** Show notifications. */
    NOTIFICATIONS("notifications"),
    /** Delayed, repeating and background tasks. */
    TASKS("tasks"),
    /** Read player, world and connection information. */
    GAME("game"),
    /** Open own full-screen menus ({@code AddonContext.screens()}), since 1.1.0. */
    SCREENS("screens"),
    /** Other players with positions, tab list, line of sight ({@code AddonContext.world()}), since 1.1.0. */
    PLAYERS("players"),
    /** Account profile and Mojang session join ({@code AddonContext.session()}), since 1.1.0. */
    SESSION("session"),
    /** Plugin channels ({@code AddonContext.channels()}), since 1.1.0. */
    NETWORK("network"),
    /** Icons next to player names ({@code AddonContext.nameTags()}), since 1.1.0. */
    NAMETAGS("nametags"),
    /** Own entries in the player menu ({@code AddonContext.playerMenu()}), since 1.4.0. */
    PLAYER_MENU("playermenu"),
    /** Own accent colours in the hub ({@code AddonContext.theme().addAccent}), since 1.5.0. Reading the theme needs none. */
    DESIGN("design"),
    /** Own entries in the chat message menu, open the chat ({@code AddonContext.chat()}), since 1.5.0. */
    CHAT("chat"),
    /** Read Lumora Social friends and party, since 1.13.0 also share a status line ({@code AddonContext.social()}), since 1.5.0. */
    SOCIAL("social"),
    /** Building tools: break, place, pick, creative slots, click hooks ({@code AddonContext.building()}), since 1.10.0. */
    BUILDING("building"),
    /** Read the tab list with ping, teams, header and footer and draw an own one ({@code AddonContext.tabList()}), since 1.14.0. */
    TAB_LIST("tablist");

    private final String id;

    AddonPermission(String id) {
        this.id = id;
    }

    public String id() {
        return id;
    }

    /** Permission with this JSON name, or {@code null}. */
    public static AddonPermission byId(String id) {
        for (AddonPermission p : values()) {
            if (p.id.equals(id)) {
                return p;
            }
        }
        return null;
    }
}
