package dev.lumora.social;

import org.junit.jupiter.api.Test;

import java.awt.image.BufferedImage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PlayerSkinsTest {
    private static BufferedImage image(int w, int h) {
        BufferedImage i = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                i.setRGB(x, y, 0xFF000000 | y << 8 | x);
            }
        }
        return i;
    }

    @Test
    void onlyNamesOfPlayers() {
        assertEquals("NetflixHD", PlayerSkins.name(" NetflixHD "));
        for (String bad : new String[] {null, "", " ", "a b", "../x", "x?y=1", "12345678901234567", "ä"}) {
            assertNull(PlayerSkins.name(bad), bad);
            assertEquals(PlayerSkins.State.UNKNOWN, PlayerSkins.of(bad).state());
        }
    }

    /** The body has no holes, the second layer keeps them. */
    @Test
    void skinOfToday() {
        BufferedImage i = image(64, 64);
        i.setRGB(8, 8, 0);
        i.setRGB(20, 50, 0);
        i.setRGB(40, 8, 0);
        i.setRGB(20, 40, 0);
        int[] p = PlayerSkins.pixels(i);
        assertEquals(0xFF000000, p[8 * 64 + 8]);
        assertEquals(0xFF000000, p[50 * 64 + 20]);
        assertEquals(0, p[8 * 64 + 40]);
        assertEquals(0, p[40 * 64 + 20]);
        assertEquals(0xFF000000 | 60 << 8 | 40, p[60 * 64 + 40]);
        assertNull(PlayerSkins.pixels(image(128, 128)));
        assertNull(PlayerSkins.pixels(image(32, 32)));
    }

    /** Old skins: left leg (16, 48) and arm (32, 48) are the mirrored right ones, a solid hat layer is none. */
    @Test
    void oldSkin() {
        int[] p = PlayerSkins.pixels(image(64, 32));
        assertEquals(0xFF000000 | 20 << 8 | 7, p[52 * 64 + 20], "front of the leg");
        assertEquals(0xFF000000 | 20 << 8 | 47, p[52 * 64 + 36], "front of the arm");
        assertEquals(0xFF000000 | 16 << 8 | 7, p[48 * 64 + 20], "top of the leg");
        assertEquals(0xFF000000 | 20 << 8 | 11, p[52 * 64 + 16], "the outer side of one is the outer side of the other");
        assertEquals(0, p[8 * 64 + 40] >>> 24);
    }

    @Test
    void arms() {
        assertTrue(PlayerSkins.slim(Js.object("{\"url\":\"x\",\"metadata\":{\"model\":\"slim\"}}")));
        assertFalse(PlayerSkins.slim(Js.object("{\"url\":\"x\"}")));
    }
}
