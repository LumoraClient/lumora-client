package dev.lumora.core.addon;

import dev.lumora.api.i18n.Translations;

import java.util.List;
import java.util.Locale;
import java.util.function.Supplier;

/**
 * Texts of the addon store from the language files ({@code lumora.store.*}), used by the hub page and by the
 * notifications; English without translations.
 */
public final class StoreTexts {
    private final Supplier<Translations> translations;

    public StoreTexts(Supplier<Translations> translations) {
        this.translations = translations;
    }

    /** The text of {@code lumora.store.<key>} with %s arguments. */
    public String text(String key, String fallback, Object... args) {
        Translations tr = translations.get();
        String full = "lumora.store." + key;
        if (tr != null && tr.has(full)) {
            return tr.translate(full, args);
        }
        return args.length == 0 ? fallback : String.format(Locale.ROOT, fallback, args);
    }

    /** What went wrong, for the player. */
    public String error(StoreFailure f) {
        Object[] args = f.args().toArray();
        return switch (f.kind()) {
            case OFFLINE -> text("error.offline", "The addon store cannot be reached right now. Try again later.");
            case DOWNLOAD -> text("error.download", "The download did not work. Try again later.");
            case SIGNATURE -> text("error.signature", "Lumora's signature is missing or wrong. For your safety nothing was installed.");
            case CONTENT -> text("error.content", "The file is damaged or was changed. For your safety nothing was installed.");
            case MISMATCH -> text("error.mismatch", "The file does not match its entry in the store. For your safety nothing was installed.");
            case TOO_LARGE -> text("error.too_large", "The file is too large. Nothing was installed.");
            case DEPENDENCY -> text("error.dependency", "%s needs the addon \"%s\", which is not available for you. Nothing was installed.", args);
            case INCOMPATIBLE -> text("error.incompatible", "This addon does not run with your version.");
            case GONE -> text("error.gone", "This addon is no longer in the store.");
            case DISK -> text("error.disk", "The file could not be saved. Is there space left on the disk?");
            case FOLDER -> text("error.folder", "The game has no addon folder. Start it with the Lumora launcher.");
            case REMOVE -> text("error.remove", "The addon could not be removed.");
        };
    }

    /** Why an addon does not run here. */
    public String reason(StoreCatalog.Unfit u, String name) {
        List<String> s = u.supported();
        String oldest = s.isEmpty() ? "?" : s.get(0);
        return switch (u.reason()) {
            case TOO_OLD -> text("reason.too_old", "%s does not run with Minecraft %s. You need at least %s.", name, u.current(), oldest);
            case TOO_NEW -> text("reason.too_new", "%s does not run with Minecraft %s yet. It works up to %s.", name, u.current(),
                    s.isEmpty() ? "?" : s.get(s.size() - 1));
            case NOT_LISTED -> text("reason.not_listed", "%s does not run with Minecraft %s. It works with: %s.", name, u.current(),
                    String.join(", ", s));
            case LUMORA_TOO_OLD -> text("reason.lumora_too_old", "%s needs a newer Lumora (API %s, you have %s). Update Lumora.", name,
                    oldest, u.current());
            case OUTDATED -> text("reason.outdated", "%s was made for an older Lumora and does not run any more.", name);
        };
    }

    /** What an addon with this permission may do; the plain name for one this version does not know. */
    public String permission(String id) {
        return switch (id) {
            case "hud" -> text("permission.hud", "show things on the screen");
            case "keybinds" -> text("permission.keybinds", "use its own keys");
            case "notifications" -> text("permission.notifications", "show notifications");
            case "tasks" -> text("permission.tasks", "work in the background");
            case "game" -> text("permission.game", "read information about you and the world");
            case "screens" -> text("permission.screens", "open its own menus");
            case "players" -> text("permission.players", "see other players and the tab list");
            case "session" -> text("permission.session", "read your Minecraft profile and confirm your login");
            case "network" -> text("permission.network", "exchange data with the server");
            case "nametags" -> text("permission.nametags", "show icons next to player names");
            case "playermenu" -> text("permission.playermenu", "add entries to the player menu");
            case "design" -> text("permission.design", "add colours to the hub");
            case "chat" -> text("permission.chat", "open the chat and add to its menu");
            case "social" -> text("permission.social", "read your Lumora friends and your party");
            case "building" -> text("permission.building", "break and place blocks");
            case "tablist" -> text("permission.tablist", "show its own tab list");
            default -> id;
        };
    }

    /** File size in KB or MB. */
    public String size(long bytes) {
        if (bytes < 1024 * 1024) {
            return text("size.kb", "%s KB", String.valueOf(Math.max(1, Math.round(bytes / 1024.0))));
        }
        Translations tr = translations.get();
        String lang = tr == null || tr.language() == null ? "" : tr.language().toLowerCase(Locale.ROOT);
        return text("size.mb", "%s MB", String.format(lang.startsWith("de") ? Locale.GERMANY : Locale.ROOT, "%.1f",
                bytes / (1024.0 * 1024.0)));
    }
}
