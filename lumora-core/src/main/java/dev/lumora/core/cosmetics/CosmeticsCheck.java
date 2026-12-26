package dev.lumora.core.cosmetics;

import dev.lumora.api.render.NameTags;
import dev.lumora.core.LumoraCore;
import dev.lumora.core.extras.GameExtras;
import dev.lumora.core.extras.NameTagsModule;
import dev.lumora.core.render.NameTagRegistry;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.IntSupplier;

/**
 * In-game smoke test of the module "Cosmetics & Emotes", the same for every Minecraft version: wears one cosmetic at
 * every place at once, looks at the player from behind and in front, plays emotes, opens the menus, and checks that
 * everything was drawn. Logs one line {@code LUMORA_COSMETICS} and puts everything back afterwards. The version's own
 * smoke test calls {@link #step} once per tick.
 */
public final class CosmeticsCheck {
    /** {@code -Dlumora.smokeTest.only=cosmetics}: straight into the world, only this check. */
    public static final boolean ONLY = "cosmetics".equals(System.getProperty("lumora.smokeTest.only"));

    /** One for every {@link CosmeticSlot}. */
    static final List<String> WEAR = List.of("top_hat", "ninja_mask", "sunglasses", "headphones", "forehead_gem", "halo",
            "sun_wreath", "scarf", "pauldrons", "amulet", "backpack", "angel_wings", "lumora_cape", "belt", "hip_pouch", "bracers",
            "gloves", "knee_pads", "winged_anklets", "sneakers", "rune_circle", "underglow", "flame_aura", "sparkle_trail", "puppy",
            "shoulder_fox", "spirit_orb", "fx_wave", "tag_star", "title_legend");

    /** What the check needs from the version. */
    public interface Game {
        /** Closes the open screen. */
        void closeScreen();

        void screenshot(String name);
    }

    private static Set<String> before = Set.of();
    private static int perspective;
    private static boolean nameTagsBefore;
    private static int verticesAtStart;
    private static int posedAtStart;
    /** Tick at which the player was first drawn: a slow computer still loads the world when the check starts. */
    private static int readyAt;
    private static final int MAX_WAIT = 600;

    private CosmeticsCheck() {
    }

    /** One tick, counted from 1; returns {@code true} when the check is over. */
    public static boolean step(int tick, LumoraCore core, Game game, IntSupplier vertices, IntSupplier posed, List<String> problems) {
        Cosmetics c = Cosmetics.get();
        CosmeticsModule m = CosmeticsModule.active();
        if (c == null || m == null) {
            problems.add("cosmetics: module not running");
            return true;
        }
        GameExtras extras = core.platform().extras();
        if (tick > 1 && readyAt == 0) {
            if (vertices.getAsInt() > verticesAtStart || tick >= MAX_WAIT) {
                readyAt = tick;
            }
            return false;
        }
        switch (tick - readyAt) {
            case 1 -> {
                if (readyAt > 0) {
                    return false;
                }
                game.closeScreen();
                before = c.state().equipped();
                perspective = extras.perspective();
                nameTagsBefore = NameTagsModule.active() != null;
                core.addonManager().setWanted(NameTagsModule.ID, true); // the own name in third person
                c.setEquipped(WEAR);
                extras.setPerspective(1);
                verticesAtStart = vertices.getAsInt();
                posedAtStart = posed.getAsInt();
            }
            case 25 -> {
                game.screenshot("cosmetics-back");
                extras.setPerspective(2);
                c.state().setOptionsQuiet("halo", CosmeticsState.Options.DEFAULT.withVariant("pink").withOffset(0, 2, 0));
                c.state().setOptionsQuiet("angel_wings", CosmeticsState.Options.DEFAULT.withVariant("gold"));
            }
            case 35 -> {
                game.screenshot("cosmetics-front");
                if (vertices.getAsInt() - verticesAtStart <= 0) {
                    problems.add("cosmetics: no cosmetic vertices drawn");
                }
                worn(c, problems);
                names(c, m, problems);
                emote(c, "wave", problems);
            }
            case 44 -> {
                if (posed.getAsInt() - posedAtStart <= 0) {
                    problems.add("cosmetics: emote did not pose the player model");
                }
                if (c.currentEmote() == null) {
                    problems.add("cosmetics: emote ended too early");
                }
                game.screenshot("emote-wave");
                emote(c, "sit", problems);
            }
            case 57 -> {
                game.screenshot("emote-sit");
                m.openMenu();
            }
            case 69 -> {
                game.screenshot("cosmetics-menu");
                game.closeScreen();
                m.openWheel();
            }
            case 77 -> {
                game.screenshot("emote-wheel");
                game.closeScreen();
                m.openEmotes();
            }
            case 87 -> {
                game.screenshot("emote-menu");
                game.closeScreen();
                m.openWheelEditor();
            }
            case 95 -> {
                game.screenshot("emote-wheel-edit");
                game.closeScreen();
                m.openEmotePicker(0, 0);
            }
            case 103 -> {
                game.screenshot("emote-picker");
                game.closeScreen();
                core.logger().info("LUMORA_COSMETICS cosmetics=" + c.registry().cosmetics().size() + " emotes=" + c.registry().emotes().size()
                        + " worn=" + c.state().equipped().size() + " frames=" + c.frames() + " vertices=" + (vertices.getAsInt() - verticesAtStart)
                        + " posed=" + (posed.getAsInt() - posedAtStart));
                c.stopEmote();
                c.setEquipped(before);
                c.state().setOptionsQuiet("halo", null);
                c.state().setOptionsQuiet("angel_wings", null);
                c.state().flush();
                core.addonManager().setWanted(NameTagsModule.ID, nameTagsBefore);
                extras.setPerspective(Math.max(0, perspective));
                return true;
            }
            default -> { }
        }
        return false;
    }

    private static void emote(Cosmetics c, String id, List<String> problems) {
        EmoteDefinition e = c.registry().emote(id);
        if (e == null || !c.playEmote(e)) {
            problems.add("cosmetics: emote " + id + " could not be played");
        }
    }

    /** Every place is filled, and everything but the name cosmetics has a mesh. */
    private static void worn(Cosmetics c, List<String> problems) {
        List<String> missing = new ArrayList<>();
        int models = 0;
        for (CosmeticSlot s : CosmeticSlot.values()) {
            CosmeticDefinition d = c.equippedDefinitions().stream().filter(x -> x.slot().equals(s.id())).findFirst().orElse(null);
            if (d == null) {
                missing.add(s.id());
            } else if (d.nameStyle() == null) {
                models++;
            }
        }
        if (!missing.isEmpty()) {
            problems.add("cosmetics: nothing worn at " + missing);
        }
        PlayerInput in = new PlayerInput();
        in.self = true;
        in.id = c.self();
        // as in the menu: a frame without a place in the world would send the pets away
        in.preview = true;
        Set<String> tried = c.previewSet();
        c.setPreview(c.state().equipped());
        PlayerFrame f = in.id == null ? null : c.frame(in);
        if (f == null || f.count() != models) {
            problems.add("cosmetics: " + (f == null ? 0 : f.count()) + " of " + models + " models in the frame");
        }
        c.setPreview(tried);
    }

    /** The own symbol and title reach the name tags: symbol and line above in the world, both in the tab list. */
    private static void names(Cosmetics c, CosmeticsModule m, List<String> problems) {
        NameTagRegistry tags = m.nameTags();
        UUID me = c.self();
        if (tags == null || me == null) {
            problems.add("cosmetics: name tags not available");
            return;
        }
        if (Cosmetics.nameEffect(me) == null) {
            problems.add("cosmetics: the name is not animated");
        }
        if (tags.icon(me, NameTags.Place.WORLD).isEmpty() || tags.icon(me, NameTags.Place.TAB_LIST).isEmpty() || tags.lines(me).isEmpty()) {
            problems.add("cosmetics: symbol or title missing at the name");
        }
    }
}
