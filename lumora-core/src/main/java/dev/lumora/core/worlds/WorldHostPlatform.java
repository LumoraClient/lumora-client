package dev.lumora.core.worlds;

/**
 * Opening the own singleplayer world for friends, done by the version adapter. What is opened while
 * {@link FriendWorlds#local} is true may only be reached from this computer and is not announced in the home network.
 * All methods run on the client thread.
 */
public interface WorldHostPlatform {
    /** What guests start with. */
    enum GuestMode { SURVIVAL, CREATIVE, ADVENTURE }

    /** Where the own world is open; 0 if it is not, -1 if the player is in none. */
    int port();

    /**
     * Opens the own world like Minecraft's "Open to LAN".
     *
     * @param port a free one; Minecraft 1.12.2 and older choose their own
     * @return where it is open now, 0 if it did not work
     */
    int open(GuestMode mode, boolean cheats, int port);

    /** Closes it again; false in a version that can only do so by leaving the world. */
    boolean close();

    /** Whether guests can start with another game mode than the one of the world. */
    default boolean modes() {
        return true;
    }

    /** The name of the own world. */
    String worldName();

    /** Leaves the world or server the player is in, like the button of the pause menu. */
    void leave();

    /** Whether the game is done loading and shows its menus. */
    boolean ready();
}
