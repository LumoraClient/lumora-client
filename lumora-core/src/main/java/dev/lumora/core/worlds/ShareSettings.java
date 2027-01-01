package dev.lumora.core.worlds;

import com.google.gson.JsonObject;
import dev.lumora.social.Js;
import dev.lumora.social.Rules;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

/**
 * How the player shares worlds; kept for the next time.
 *
 * @param friends  whether every friend may join, otherwise only invited ones
 * @param showName whether friends see the name of the world
 * @param mode     what guests start with
 * @param cheats   whether guests may use commands
 */
public record ShareSettings(boolean friends, boolean showName, int max, WorldHostPlatform.GuestMode mode, boolean cheats) {
    static final ShareSettings STANDARD = new ShareSettings(true, false, Rules.WORLD_GUESTS, WorldHostPlatform.GuestMode.SURVIVAL, false);

    public ShareSettings withFriends(boolean on) {
        return new ShareSettings(on, showName, max, mode, cheats);
    }

    public ShareSettings withName(boolean on) {
        return new ShareSettings(friends, on, max, mode, cheats);
    }

    public ShareSettings withMax(int n) {
        return new ShareSettings(friends, showName, n, mode, cheats);
    }

    public ShareSettings withMode(WorldHostPlatform.GuestMode m) {
        return new ShareSettings(friends, showName, max, m, cheats);
    }

    public ShareSettings withCheats(boolean on) {
        return new ShareSettings(friends, showName, max, mode, on);
    }

    /** What is missing or makes no sense is the standard. */
    static ShareSettings read(Path file) {
        try {
            JsonObject o = Js.object(new String(Files.readAllBytes(file), StandardCharsets.UTF_8));
            WorldHostPlatform.GuestMode mode = STANDARD.mode;
            for (WorldHostPlatform.GuestMode m : WorldHostPlatform.GuestMode.values()) {
                if (m.name().equalsIgnoreCase(Js.str(o, "mode", ""))) {
                    mode = m;
                }
            }
            long max = Js.num(o, "max", STANDARD.max);
            return new ShareSettings(Js.bool(o, "friends", STANDARD.friends), Js.bool(o, "showName", STANDARD.showName),
                    max < 1 || max > 1000 ? STANDARD.max : (int) max, mode, Js.bool(o, "cheats", STANDARD.cheats));
        } catch (IOException | RuntimeException e) {
            return STANDARD;
        }
    }

    void write(Path file) throws IOException {
        Files.createDirectories(file.toAbsolutePath().getParent());
        Files.write(file, Js.obj().put("friends", friends).put("showName", showName).put("max", max)
                .put("mode", mode.name().toLowerCase(Locale.ROOT)).put("cheats", cheats).toString().getBytes(StandardCharsets.UTF_8));
    }
}
