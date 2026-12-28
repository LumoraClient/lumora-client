package dev.lumora.core.input;

import dev.lumora.api.game.WorldAccess;
import dev.lumora.api.input.Keys;
import dev.lumora.core.extras.GameExtras;

import java.util.BitSet;
import java.util.Optional;

/**
 * Notices whether somebody uses the game: a key goes down or up, the mouse moves or clicks, the view turns, another
 * screen opens or the window gets the keyboard. A key held down for a long time says nothing (a stuck one, a weight on
 * the key), nor does moving (water, minecarts). Client thread, once per tick; the view, which costs an object, once a second.
 */
public final class ActivityTracker {
    private static final int FIRST_KEY = Keys.SPACE;
    private static final double TURN = 1e-4;

    private final KeyPlatform keys;
    private BitSet down = new BitSet(Keys.LAST + 1);
    private BitSet next = new BitSet(Keys.LAST + 1);
    private long pointer;
    private String screen = "";
    private boolean focused;
    private double lookX, lookY, lookZ;
    private long lastInput;
    private int ticks;

    public ActivityTracker(KeyPlatform keys, long now) {
        this.keys = keys;
        this.lastInput = now;
    }

    /** @param screen name of the open screen, "" without one */
    public void tick(GameExtras extras, WorldAccess world, String screen, boolean focused, long now) {
        boolean used = false;
        next.clear();
        for (int k = FIRST_KEY; k <= Keys.LAST; k++) {
            if (keys.isDown(k)) {
                next.set(k);
            }
        }
        if (!next.equals(down)) {
            used = true;
            BitSet before = down;
            down = next;
            next = before;
        }
        long p = extras.pointer();
        if (p != pointer) {
            pointer = p;
            used = true;
        }
        if (!screen.equals(this.screen) || focused != this.focused) {
            this.screen = screen;
            used |= focused; // leaving the window is no use of the game
            this.focused = focused;
        }
        if (++ticks >= 20) {
            ticks = 0;
            Optional<WorldAccess.ViewPoint> v = world.viewPoint();
            if (v.isPresent()) {
                WorldAccess.ViewPoint at = v.get();
                if (Math.abs(at.lookX() - lookX) + Math.abs(at.lookY() - lookY) + Math.abs(at.lookZ() - lookZ) > TURN) {
                    lookX = at.lookX();
                    lookY = at.lookY();
                    lookZ = at.lookZ();
                    used = true;
                }
            }
        }
        if (used) {
            lastInput = now;
        }
    }

    /** Milliseconds since the last input. */
    public long idle(long now) {
        return Math.max(0, now - lastInput);
    }
}
