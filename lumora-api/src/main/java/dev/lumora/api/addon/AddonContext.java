package dev.lumora.api.addon;

import dev.lumora.api.Lumora;
import dev.lumora.api.event.EventBus;
import dev.lumora.api.game.GameContext;
import dev.lumora.api.hud.WidgetRegistry;
import dev.lumora.api.i18n.Translations;
import dev.lumora.api.input.KeybindRegistry;
import dev.lumora.api.notify.Notifications;
import dev.lumora.api.resource.Resources;
import dev.lumora.api.task.TaskScheduler;

/**
 * What an addon may use. Every registration made through this context belongs to the addon and is removed when
 * it is disabled. Services that need a permission throw {@link AddonPermissionException} if the permission is not
 * declared in {@code lumora-addon.json}; registering while the addon is not being enabled/enabled throws
 * {@link IllegalStateException}.
 * <p>
 * Note: permissions describe and limit what the API hands out. They are not a sandbox - an addon is ordinary Java
 * code running in the game process with the same rights as any other mod.
 */
public interface AddonContext {
    AddonDescriptor descriptor();

    /** Current lifecycle state of this addon. */
    AddonState state();

    AddonLogger logger();

    /** Read-only access to the client (version, other addons, widgets). */
    Lumora lumora();

    /** Event bus; listeners are owned by this addon. */
    EventBus events();

    /** HUD widgets ({@link AddonPermission#HUD}). */
    WidgetRegistry widgets();

    /** Lumora keybinds ({@link AddonPermission#KEYBINDS}). */
    KeybindRegistry keybinds();

    /** Timed and background work ({@link AddonPermission#TASKS}). */
    TaskScheduler tasks();

    /** Notifications ({@link AddonPermission#NOTIFICATIONS}). */
    Notifications notifications();

    /** Player, world and connection information ({@link AddonPermission#GAME}). */
    GameContext game();

    Translations translations();

    Resources resources();

    /** Addon-wide settings, stored in {@code config/lumora/addons/<id>.json} and editable in the Lumora hub. */
    AddonConfiguration configuration();

    boolean hasPermission(AddonPermission permission);

    // --- since 1.1.0; the defaults only exist so older implementations still compile ---

    /** Players, line of sight and in-game messages (permission {@code players}). @since 1.1.0 */
    default dev.lumora.api.game.WorldAccess world() {
        throw new UnsupportedOperationException("requires Lumora API 1.1");
    }

    /** Account profile and Mojang session join (permission {@code session}). @since 1.1.0 */
    default dev.lumora.api.session.SessionService session() {
        throw new UnsupportedOperationException("requires Lumora API 1.1");
    }

    /** Plugin channels (permission {@code network}). @since 1.1.0 */
    default dev.lumora.api.net.PluginChannels channels() {
        throw new UnsupportedOperationException("requires Lumora API 1.1");
    }

    /** Full-screen addon menus (permission {@code screens}). @since 1.1.0 */
    default dev.lumora.api.screen.AddonScreens screens() {
        throw new UnsupportedOperationException("requires Lumora API 1.1");
    }

    /** Icons next to player names (permission {@code nametags}). @since 1.1.0 */
    default dev.lumora.api.render.NameTags nameTags() {
        throw new UnsupportedOperationException("requires Lumora API 1.1");
    }

    /** Own entries in the player menu (permission {@code playermenu}). @since 1.4.0 */
    default dev.lumora.api.interaction.PlayerMenu playerMenu() {
        throw new UnsupportedOperationException("requires Lumora API 1.4");
    }

    /** The player's theme and accent colour; no permission ({@code addAccent} needs {@code design}). @since 1.5.0 */
    default dev.lumora.api.ui.Theme theme() {
        throw new UnsupportedOperationException("requires Lumora API 1.5");
    }

    /** Chat message menu entries and the chat input (permission {@code chat}). @since 1.5.0 */
    default dev.lumora.api.chat.Chat chat() {
        throw new UnsupportedOperationException("requires Lumora API 1.5");
    }

    /** Lumora Social friends and party, read only (permission {@code social}). @since 1.5.0 */
    default dev.lumora.api.social.SocialInfo social() {
        throw new UnsupportedOperationException("requires Lumora API 1.5");
    }

    /** The game's {@code config} folder (for the addon's own files). @since 1.1.0 */
    default java.nio.file.Path configDirectory() {
        throw new UnsupportedOperationException("requires Lumora API 1.1");
    }

    /** Whether a mod with this id is installed next to Lumora. @since 1.1.0 */
    default boolean modLoaded(String modId) {
        throw new UnsupportedOperationException("requires Lumora API 1.1");
    }

    /**
     * Building tools: the block under the crosshair, block states, break and place, pick-block, creative hotbar slots and
     * hooks into right-click and pick-block (permission {@code building}; creative mode only, Minecraft 26.1 and newer).
     *
     * @since 1.10.0
     */
    default dev.lumora.api.building.Building building() {
        throw new UnsupportedOperationException("requires Lumora API 1.10");
    }

    /**
     * Minecraft's tab list: its entries, header and footer, and an own renderer in its place (permission {@code tablist}).
     *
     * @since 1.14.0
     */
    default dev.lumora.api.tablist.TabList tabList() {
        throw new UnsupportedOperationException("requires Lumora API 1.14");
    }

    /** Textures this addon makes at runtime from pixels (e.g. an album cover); no permission. @since 1.8.0 */
    default dev.lumora.api.render.DynamicTextures textures() {
        throw new UnsupportedOperationException("requires Lumora API 1.8");
    }
}
