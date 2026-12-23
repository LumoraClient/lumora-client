package dev.lumora.core.input;

import dev.lumora.api.input.Keys;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ShortcutsTest {
    @Test
    void cmdIsAShortcutKeyOnMacOnly() {
        for (boolean mac : new boolean[]{true, false}) {
            assertTrue(Shortcuts.active(2, mac), "Ctrl works everywhere");
            assertTrue(Shortcuts.active(1 | 2, mac));
            assertFalse(Shortcuts.active(1 | 4, mac), "Shift and Alt are no shortcut keys");
            assertTrue(Shortcuts.isKey(Keys.LEFT_CONTROL, mac));
            assertTrue(Shortcuts.isKey(Keys.RIGHT_CONTROL, mac));
            assertFalse(Shortcuts.isKey(Keys.LEFT_SHIFT, mac));
            assertEquals(mac, Shortcuts.active(8, mac));
            assertEquals(mac, Shortcuts.isKey(343, mac));
            assertEquals(mac, Shortcuts.isKey(347, mac));
            assertTrue(Shortcuts.isDown(key -> key == Keys.RIGHT_CONTROL, mac));
            assertEquals(mac, Shortcuts.isDown(key -> key == 343, mac));
            assertEquals(mac, Shortcuts.isDown(key -> key == 347, mac));
            assertFalse(Shortcuts.isDown(key -> key == Keys.LEFT_SHIFT, mac));
        }
    }

    @Test
    void backspaceDeletesOnMacOnly() {
        assertTrue(Shortcuts.isDelete(Keys.DELETE, true));
        assertTrue(Shortcuts.isDelete(Keys.DELETE, false));
        assertTrue(Shortcuts.isDelete(Keys.BACKSPACE, true));
        assertFalse(Shortcuts.isDelete(Keys.BACKSPACE, false));
    }

    @Test
    void hintsNameTheKeyOfTheSystem() {
        assertEquals("Doppelklick = Optionen · Cmd+Z/Y", Shortcuts.hint("Doppelklick = Optionen · Strg+Z/Y", true));
        assertEquals("Cmd + F", Shortcuts.hint("Ctrl + F", true));
        assertEquals("Strg + F", Shortcuts.hint("Strg + F", false));
    }
}
