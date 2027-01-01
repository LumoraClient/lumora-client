package dev.lumora.core.browser;

import dev.lumora.api.addon.AddonContext;
import dev.lumora.api.addon.LumoraAddon;
import dev.lumora.api.config.BooleanSetting;
import dev.lumora.api.config.SettingsGroup;
import dev.lumora.api.screen.AddonView;
import dev.lumora.core.Platform;
import dev.lumora.core.account.AccountPlatform;
import dev.lumora.core.social.GameSession;
import dev.lumora.core.social.LumoraSocial;
import dev.lumora.social.Rules;
import dev.lumora.social.model.Rank;

import java.util.UUID;
import java.util.function.Supplier;

/**
 * Built-in module "Server- & Weltliste": Lumora's own multiplayer and singleplayer screens instead of Minecraft's
 * (layout like LiquidBounce's: account card, search, filters, server cards with ping). The version adapters call
 * {@link #replace(boolean)} where Minecraft opens its screen; null keeps the vanilla screen (module off, setting off,
 * or the ViaFabricPlus button was used).
 */
public final class BrowserModule implements LumoraAddon {
    private static volatile BrowserModule active;
    private static volatile boolean bypass;
    private static volatile boolean accountMenu;
    private static volatile Runnable smokeChange;
    private static volatile String smokeProblem;

    private final Platform platform;
    private final Supplier<LumoraSocial> social;
    BooleanSetting multiplayer;
    BooleanSetting singleplayer;
    BooleanSetting createMenu;
    BooleanSetting mappings;
    BooleanSetting gamemodes;

    public BrowserModule(Platform platform, Supplier<LumoraSocial> social) {
        this.platform = platform;
        this.social = social;
    }

    @Override
    public void onInitialize(AddonContext context) {
        SettingsGroup s = context.configuration().settings();
        multiplayer = s.toggle("multiplayer", true).name("lumora.extras.browser.multiplayer").section("lumora.extras.browser.section.menus");
        singleplayer = s.toggle("singleplayer", true).name("lumora.extras.browser.singleplayer");
        createMenu = s.toggle("createworld", true).name("lumora.extras.browser.createworld")
                .description("lumora.extras.browser.createworld.description").requires(singleplayer);
        mappings = s.toggle("mappings", true).name("lumora.extras.browser.mappings")
                .description("lumora.extras.browser.mappings.description").requires(multiplayer);
        gamemodes = s.toggle("gamemodes", true).name("lumora.extras.browser.gamemodes")
                .description("lumora.extras.browser.gamemodes.description").requires(multiplayer);
    }

    @Override
    public void onEnable(AddonContext context) {
        active = this;
    }

    @Override
    public void onDisable(AddonContext context) {
        active = null;
    }

    /** Whether the module is on and the version adapter supports it (smoke test). */
    public static boolean enabled() {
        BrowserModule m = active;
        return m != null && m.platform.browsers() != null && m.multiplayer.get() && m.singleplayer.get();
    }

    /**
     * Smoke test: runs one of the version-specific actions from the main menu ("classic", "create" or
     * "join:&lt;address&gt;"), so every version adapter is exercised once. "account" puts a made-up account in place and the
     * own one back, "account-menu" opens the next list with the menu of the account card.
     */
    public static void smoke(String action) {
        BrowserModule m = active;
        BrowserPlatform game = m == null ? null : m.platform.browsers();
        if (game == null) {
            return;
        }
        if (action.equals("classic")) {
            game.openClassic(true);
        } else if (action.equals("create")) {
            game.createWorld();
        } else if (action.startsWith("join:")) {
            game.join(action.substring(5), "Lumora Smoke");
        } else if (action.equals("account")) {
            smokeAccount(m.platform);
        } else if (action.equals("account-menu")) {
            accountMenu = true;
        }
    }

    /** Whether "Neue Welt" opens Lumora's menu (otherwise Minecraft's). */
    static boolean createMenuEnabled() {
        BrowserModule m = active;
        return m == null || m.createMenu == null || m.createMenu.get();
    }

    private static void smokeAccount(Platform platform) {
        GameSession own = platform.session().orElse(null);
        AccountPlatform game = platform.accounts();
        UUID id = own == null ? null : uuid(own.uuid());
        if (game == null || id == null) {
            smokeProblem = "switching the account: " + (game == null ? "not supported" : "no account");
            return;
        }
        smokeProblem = "switching the account: not finished";
        Thread t = new Thread(() -> {
            try {
                Runnable other = game.prepare("LumoraOther", new UUID(0x4000L, 0x8000000000000000L), "smoke");
                Runnable back = game.prepare(own.name(), id, own.accessToken().get());
                smokeChange = () -> {
                    other.run();
                    String now = platform.session().map(GameSession::name).orElse("");
                    back.run();
                    smokeProblem = now.equals("LumoraOther") && platform.session().map(GameSession::name).orElse("").equals(own.name()) ? null
                            : "switching the account: the game kept " + now;
                };
            } catch (Exception | LinkageError e) {
                smokeProblem = "switching the account: " + e;
            }
        }, "lumora-smoke-account");
        t.setDaemon(true);
        t.start();
    }

    private static UUID uuid(String uuid) {
        String id = Rules.uuid(uuid);
        return id == null ? null : new UUID(Long.parseUnsignedLong(id.substring(0, 16), 16), Long.parseUnsignedLong(id.substring(16), 16));
    }

    /** Smoke test, client thread: the change that "account" prepared, then whether it worked (null: yes). */
    public static String smokeAccountResult() {
        Runnable change = smokeChange;
        smokeChange = null;
        if (change != null) {
            try {
                change.run();
            } catch (RuntimeException | LinkageError e) {
                smokeProblem = "switching the account: " + e;
            }
        }
        return smokeProblem;
    }

    /** The Lumora rank of the account in the game; {@link Rank#USER} as long as the Lumora server has not confirmed one. */
    static Rank rank(String uuid) {
        BrowserModule m = active;
        LumoraSocial s = m == null ? null : m.social.get();
        return s == null ? Rank.USER : s.ownRank(uuid);
    }

    /** Once after the smoke test asked for the menu of the account card. */
    static boolean takeAccountMenu() {
        boolean menu = accountMenu;
        accountMenu = false;
        return menu;
    }

    /** Whether the server list shows the server mappings (pretty name, categories, icon, banner) of known servers. */
    static boolean mappingsEnabled() {
        BrowserModule m = active;
        return m != null && m.mappings != null && m.mappings.get();
    }

    /** Whether the server list shows the game modes of known servers (LabyMod/server-media). */
    static boolean gamemodesEnabled() {
        BrowserModule m = active;
        return m != null && m.gamemodes != null && m.gamemodes.get();
    }

    /** The next vanilla multiplayer or singleplayer screen is shown as is (ViaFabricPlus button, smoke test). */
    public static void bypassOnce() {
        bypass = true;
    }

    /** The Lumora view to show instead of Minecraft's multiplayer / singleplayer screen, or null for vanilla. */
    public static AddonView replace(boolean multiplayerScreen) {
        if (bypass) {
            bypass = false;
            return null;
        }
        BrowserModule m = active;
        if (m == null) {
            return null;
        }
        BrowserPlatform game = m.platform.browsers();
        if (game == null || !(multiplayerScreen ? m.multiplayer.get() : m.singleplayer.get())) {
            return null;
        }
        return multiplayerScreen ? new ServerBrowserView(m.platform, game) : new WorldBrowserView(m.platform, game);
    }
}
