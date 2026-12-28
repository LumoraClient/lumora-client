package dev.lumora.core.social;

import dev.lumora.api.addon.AddonContext;
import dev.lumora.api.addon.LumoraAddon;
import dev.lumora.api.config.IntegerSetting;
import dev.lumora.api.config.SettingsGroup;
import dev.lumora.api.event.client.ClientTickEvent;
import dev.lumora.api.game.GameContext;
import dev.lumora.core.Platform;
import dev.lumora.core.input.ActivityTracker;
import dev.lumora.social.SocialClient;

import java.util.function.Supplier;

/**
 * Built-in module "AFK": friends see that nobody has touched the game for some minutes. The first input ends it, so do
 * leaving the world and switching the module off. Only "away or not" is told, never what was pressed.
 */
public final class AfkModule implements LumoraAddon {
    public static final String ID = "lumora-afk";
    static final String K = "lumora.afk.";

    private final Platform platform;
    private final Supplier<LumoraSocial> social;
    IntegerSetting minutes;
    private ActivityTracker tracker;
    private boolean away;

    public AfkModule(Platform platform, Supplier<LumoraSocial> social) {
        this.platform = platform;
        this.social = social;
    }

    @Override
    public void onInitialize(AddonContext context) {
        settings(context.configuration().settings());
    }

    void settings(SettingsGroup s) {
        minutes = s.slider("minutes", 5, 1, 30);
        minutes.name(K + "setting.minutes").description(K + "setting.minutes.description");
    }

    @Override
    public void onEnable(AddonContext context) {
        tracker = new ActivityTracker(platform.keys(), System.currentTimeMillis());
        context.events().subscribe(ClientTickEvent.class, e -> tick(System.currentTimeMillis()));
    }

    @Override
    public void onDisable(AddonContext context) {
        tell(false);
        tracker = null;
    }

    void tick(long now) {
        GameContext game = platform.game();
        tracker.tick(platform.extras(), platform.world(), game.screen().orElse(""), game.windowFocused(), now);
        tell(game.inWorld() && tracker.idle(now) >= minutes.get() * 60_000L);
    }

    private void tell(boolean now) {
        if (now == away) {
            return;
        }
        LumoraSocial s = social.get();
        SocialClient c = s == null ? null : s.client();
        if (c != null) {
            away = now;
            c.setAfk(now);
        }
    }

    /** Whether friends see "AFK" (tests). */
    boolean away() {
        return away;
    }
}
