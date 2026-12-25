package dev.lumora.core.chat.emoji;

import dev.lumora.api.addon.AddonContext;
import dev.lumora.api.chat.ChatIcons;
import dev.lumora.api.chat.ChatInputButton;
import dev.lumora.api.config.BooleanSetting;
import dev.lumora.api.config.IntegerSetting;
import dev.lumora.api.config.SettingsGroup;
import dev.lumora.api.config.TextSetting;
import dev.lumora.api.i18n.Translations;
import dev.lumora.core.chat.ChatApi;

import java.util.ArrayList;
import java.util.List;

/**
 * The emojis of the chat module: {@code :name:} in chat messages becomes the emoji (Twemoji, from Minecraft 1.16.5 on;
 * 1.8.9 and 1.12.2 have no custom fonts and keep the text), an emoji button at the chat input opens a picker, and typing
 * {@code :jo} suggests matching emojis. Uses the Lumora API 1.9 like any addon ({@code chat().addIcons},
 * {@code addInputButton}, {@code insertText}); only the suggestions are a core layer. A module of its own until 0.4.4
 * ({@link dev.lumora.core.chat.ChatMigration} takes over its settings). Idea after the LabyMod addon "EmojiChat" and
 * LabyMod's chat input buttons; own code, see THIRD_PARTY_NOTICES.
 */
public final class EmojiChat {
    /** Addon id of the module this was until 0.4.4. */
    public static final String OLD_ID = "lumora-emojichat";
    static final int MAX_RECENT = 27;
    static final String K = "lumora.emojichat.";

    private EmojiRegistry registry;
    private Translations translations;
    BooleanSetting on;
    BooleanSetting inline;
    BooleanSetting button;
    BooleanSetting suggestions;
    IntegerSetting columns;
    TextSetting recent;
    private Runnable removeLayer;

    public EmojiChat() {
    }

    /** With a ready registry (tests). */
    EmojiChat(EmojiRegistry registry) {
        this.registry = registry;
    }

    /** Adds the emoji settings to those of the chat module. */
    public void settings(AddonContext context, String section) {
        translations = context.translations();
        SettingsGroup s = context.configuration().settings();
        on = s.toggle("emoji", true).name(K + "setting.on").description(K + "setting.on.description").section(section);
        inline = s.toggle("emoji_inline", true).name(K + "setting.inline").description(K + "setting.inline.description").requires(on);
        button = s.toggle("emoji_button", true).name(K + "setting.button").description(K + "setting.button.description").requires(on);
        suggestions = s.toggle("emoji_suggestions", true).name(K + "setting.suggestions")
                .description(K + "setting.suggestions.description").requires(on);
        columns = s.slider("emoji_columns", 9, 6, 12).name(K + "setting.columns").visibleWhen(() -> on.get() && button.get());
        // recently used emojis, newest first (not shown)
        recent = s.text("emoji_recent", "", 600).name(K + "setting.recent");
        recent.visibleWhen(() -> false);
    }

    public void enable(AddonContext context) {
        if (registry == null) {
            try {
                registry = EmojiRegistry.load();
            } catch (java.io.IOException | RuntimeException e) {
                context.logger().warn("Emojis could not be loaded", e);
                return;
            }
        }
        EmojiRegistry r = registry;
        context.chat().addIcons(name -> {
            if (!on.get() || !inline.get()) {
                return null;
            }
            EmojiRegistry.Emoji e = r.byName(name);
            return e == null ? null : new ChatIcons.Icon(EmojiRegistry.FONT, e.glyph());
        });
        EmojiRegistry.Emoji smiley = r.byName("smiley");
        ChatInputButton.Builder b = ChatInputButton.builder("emojis", tr("button"));
        if (smiley != null) {
            b.icon(r.sheet(smiley), r.u(smiley), r.v(smiley), r.cell(), r.cell(), r.sheetSize(), r.sheetSize());
        } else {
            b.label(":)");
        }
        context.chat().addInputButton(b
                .panel(() -> new EmojiPanel(r, this::recentEmojis, e -> {
                    context.chat().insertText(e.shortcode());
                    remember(e);
                }, this::tr, columns.get()))
                .visibleWhen(() -> on.get() && button.get())
                .build());
        ChatApi api = ChatApi.current();
        if (api != null) {
            removeLayer = api.addLayer(new EmojiSuggestions(r, api::input, api::replaceBeforeCursor, this::remember,
                    () -> on.get() && suggestions.get()));
        }
    }

    public void disable() {
        if (removeLayer != null) {
            removeLayer.run();
            removeLayer = null;
        }
    }

    String tr(String key) {
        return translations == null ? key : translations.translateOr(K + key, key);
    }

    /** Recently used emojis, newest first. */
    List<EmojiRegistry.Emoji> recentEmojis() {
        List<EmojiRegistry.Emoji> out = new ArrayList<>();
        if (registry == null || recent == null) {
            return out;
        }
        for (String name : recent.get().split(",")) {
            EmojiRegistry.Emoji e = registry.byName(name.trim());
            if (e != null && !out.contains(e)) {
                out.add(e);
            }
        }
        return out;
    }

    /** Puts {@code e} first in the recently used ones (at most {@link #MAX_RECENT}). */
    void remember(EmojiRegistry.Emoji e) {
        if (e == null || recent == null) {
            return;
        }
        List<String> names = new ArrayList<>();
        names.add(e.name());
        for (EmojiRegistry.Emoji old : recentEmojis()) {
            if (!old.equals(e) && names.size() < MAX_RECENT) {
                names.add(old.name());
            }
        }
        recent.set(String.join(",", names));
    }

    EmojiRegistry registry() {
        return registry;
    }
}
