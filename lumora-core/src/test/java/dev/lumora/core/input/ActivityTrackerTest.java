package dev.lumora.core.input;

import dev.lumora.api.game.WorldAccess;
import dev.lumora.core.FakePlatform;
import dev.lumora.core.extras.GameExtras;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

class ActivityTrackerTest {
    private long pointer;
    private double look;
    private double x;
    private final GameExtras extras = (GameExtras) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{GameExtras.class},
            (proxy, m, args) -> m.getName().equals("pointer") ? pointer : m.isDefault() ? InvocationHandler.invokeDefault(proxy, m, args)
                    : null);
    private final WorldAccess world = (WorldAccess) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{WorldAccess.class},
            (proxy, m, args) -> m.getName().equals("viewPoint")
                    ? Optional.of(new WorldAccess.ViewPoint(new UUID(1, 1), x++, 0, 0, look, 0, 1, false)) : null);
    private long now;

    private void ticks(ActivityTracker t, int n, String screen, boolean focused) {
        for (int i = 0; i < n; i++) {
            now += 50;
            t.tick(extras, world, screen, focused, now);
        }
    }

    @Test
    void onlyInputCounts(@TempDir Path dir) {
        FakePlatform p = new FakePlatform(dir);
        ActivityTracker t = new ActivityTracker(p.keys(), 0);
        ticks(t, 40, "", true);
        ticks(t, 200, "", true);
        assertEquals(11_000, t.idle(now), "moving without input (water, minecarts) is no input");
        p.down.add(87);
        ticks(t, 1, "", true);
        assertEquals(0, t.idle(now));
        ticks(t, 100, "", true);
        assertEquals(5_000, t.idle(now), "a key held down says nothing");
        p.down.remove(87);
        ticks(t, 1, "", true);
        assertEquals(0, t.idle(now), "letting go does");
        pointer = GameExtras.pointer(10, 20, 0);
        ticks(t, 1, "", true);
        assertEquals(0, t.idle(now));
        look = 0.5;
        ticks(t, 20, "", true);
        assertEquals(true, t.idle(now) < 1_000, "turned with a controller");
        ticks(t, 20, "", true);
        long before = t.idle(now);
        ticks(t, 1, "", false);
        assertEquals(before + 50, t.idle(now), "leaving the window is no use of the game");
        ticks(t, 1, "", true);
        assertEquals(0, t.idle(now));
    }

    @Test
    void everyMoveAndButtonChangesThePointer() {
        long p = GameExtras.pointer(100, 50, 0);
        assertNotEquals(p, GameExtras.pointer(101, 50, 0));
        assertNotEquals(p, GameExtras.pointer(100, 51, 0));
        assertNotEquals(p, GameExtras.pointer(100, 50, 1));
        assertNotEquals(GameExtras.pointer(-1, 0, 0), GameExtras.pointer(0, -1, 0));
    }
}
