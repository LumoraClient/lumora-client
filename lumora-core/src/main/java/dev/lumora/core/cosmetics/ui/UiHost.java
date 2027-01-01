package dev.lumora.core.cosmetics.ui;

import dev.lumora.api.render.HudGraphics;
import dev.lumora.api.screen.AddonView;

/** What the cosmetics views need from the client. */
public interface UiHost {
    /** Translated text of a full language key. */
    String tr(String key, Object... args);

    String clipboard();

    void close(AddonView view);

    void show(AddonView view);

    /** Draws the own player as preview; {@code false} outside a world or where the version cannot. */
    boolean drawPreview(HudGraphics g, int x, int y, int width, int height, float yaw, float pitch, float zoom);

    /** Pictures of the cosmetics and emotes for the cards, {@code null} if there are none. */
    default CardPictures pictures() {
        return null;
    }

    /** Symbol and title of the cosmetics tried in the menu, {@code null} if there are none. */
    default dev.lumora.core.cosmetics.CosmeticNames.Look previewName() {
        return null;
    }

    /** Animation of the name tried in the menu, {@code null} for none. */
    default dev.lumora.core.cosmetics.NameFx.Style previewEffect() {
        return null;
    }

    /** {@code true} while playing in a world (emotes can be played). */
    boolean inWorld();

    /** {@code true} while the emote wheel key is physically held (also with the wheel open). */
    default boolean wheelKeyDown() {
        return false;
    }

    /** Name of the key that joins the emote of another player. */
    default String joinKey() {
        return "";
    }

    /** Changes that key ({@code Keys.UNBOUND}: none); {@code null} if it worked, else what the key is used for already. */
    default String bindJoinKey(int key) {
        return null;
    }

    /** Opens the module's settings in the hub. */
    void openSettings();
}
