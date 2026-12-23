package dev.lumora.core.input;

import dev.lumora.api.input.Keys;
import dev.lumora.core.hub.OsFiles;

import java.util.function.IntPredicate;

/**
 * The shortcut key of the Lumora screens: Ctrl, on macOS also Cmd (like Minecraft's own screens). Modifiers and key
 * codes are those of GLFW.
 */
public final class Shortcuts {
    private static final int CONTROL = 2;
    private static final int SUPER = 8;
    private static final int LEFT_SUPER = 343;
    private static final int RIGHT_SUPER = 347;

    private Shortcuts() {
    }

    /** Whether the shortcut key is among the modifier bits of a key event. */
    public static boolean active(int modifiers) {
        return active(modifiers, OsFiles.mac());
    }

    static boolean active(int modifiers, boolean mac) {
        return (modifiers & (mac ? CONTROL | SUPER : CONTROL)) != 0;
    }

    /** Whether this key is a shortcut key itself. */
    public static boolean isKey(int key) {
        return isKey(key, OsFiles.mac());
    }

    static boolean isKey(int key, boolean mac) {
        return key == Keys.LEFT_CONTROL || key == Keys.RIGHT_CONTROL || mac && (key == LEFT_SUPER || key == RIGHT_SUPER);
    }

    /** Whether a shortcut key is held; {@code down} tells the state of a key. */
    public static boolean isDown(IntPredicate down) {
        return isDown(down, OsFiles.mac());
    }

    static boolean isDown(IntPredicate down, boolean mac) {
        return down.test(Keys.LEFT_CONTROL) || down.test(Keys.RIGHT_CONTROL) || mac && (down.test(LEFT_SUPER) || down.test(RIGHT_SUPER));
    }

    /** Whether this key removes something: Del, on macOS also Backspace (Mac keyboards often have no Del). */
    public static boolean isDelete(int key) {
        return isDelete(key, OsFiles.mac());
    }

    static boolean isDelete(int key, boolean mac) {
        return key == Keys.DELETE || mac && key == Keys.BACKSPACE;
    }

    /** A hint with the name of the shortcut key: "Strg" and "Ctrl" become "Cmd" on macOS. */
    public static String hint(String text) {
        return hint(text, OsFiles.mac());
    }

    static String hint(String text, boolean mac) {
        return mac ? text.replace("Strg", "Cmd").replace("Ctrl", "Cmd") : text;
    }
}
