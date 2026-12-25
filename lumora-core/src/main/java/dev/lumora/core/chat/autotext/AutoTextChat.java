package dev.lumora.core.chat.autotext;

import dev.lumora.api.Registration;
import dev.lumora.api.addon.AddonContext;
import dev.lumora.api.chat.ChatInputButton;
import dev.lumora.api.config.BooleanSetting;
import dev.lumora.api.config.SettingsGroup;
import dev.lumora.api.event.client.ClientTickEvent;
import dev.lumora.api.game.ConnectionInfo;
import dev.lumora.api.i18n.Translations;
import dev.lumora.api.input.Keybind;
import dev.lumora.api.input.Keys;
import dev.lumora.api.interaction.PlayerMenuEntry;
import dev.lumora.api.notify.Notification;
import dev.lumora.api.notify.NotificationType;
import dev.lumora.api.render.TextureRef;
import dev.lumora.api.screen.AddonView;
import dev.lumora.core.Platform;
import dev.lumora.core.chat.ChatApi;
import dev.lumora.core.extras.ChatModule;
import dev.lumora.core.extras.GameExtras;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * AutoText of the chat module: a button at the chat input opens the list of messages and commands that are sent with a
 * hotkey or from the player menu.
 */
public final class AutoTextChat {
    private static final String K = "lumora.autotext.";
    private static final int KP_EQUAL = 336;
    private static final TextureRef ICON = new TextureRef("lumora", "textures/gui/autotext.png");

    private final Platform platform;
    /** The module's own key binding, asked for keys that are in use. */
    private final Supplier<Keybind> binding;
    private Translations translations;
    private AddonContext context;
    private BooleanSetting on;
    private BooleanSetting button;
    private AutoTexts texts;
    private final List<Registration> menuEntries = new ArrayList<>();
    private boolean enabled;

    public AutoTextChat(Platform platform, Supplier<Keybind> binding) {
        this.platform = platform;
        this.binding = binding;
    }

    /** Adds the settings to those of the chat module and reads the saved texts. */
    public void settings(AddonContext context, String section) {
        this.context = context;
        translations = context.translations();
        SettingsGroup s = context.configuration().settings();
        on = s.toggle("autotext", true).name(K + "setting.on").description(K + "setting.on.description").section(section);
        button = s.toggle("autotext_button", true).name(K + "setting.button").description(K + "setting.button.description").requires(on);
        Path config = platform == null ? null : platform.configDir();
        texts = new AutoTexts(new Game(), config == null ? null : config.resolve("lumora").resolve("autotext.json"), context.logger()::warn);
        texts.onChange(this::menu);
    }

    /** The switch for all of it. */
    public BooleanSetting on() {
        return on;
    }

    public AutoTexts texts() {
        return texts;
    }

    public void enable(AddonContext context) {
        if (platform == null) {
            return;
        }
        enabled = true;
        context.events().subscribe(ClientTickEvent.class, e -> {
            if (on.get()) {
                texts.tick();
            }
        });
        PanelHost host = new PanelHost();
        context.chat().addInputButton(ChatInputButton.builder("autotext", tr("title")).icon(ICON, 0, 0, 20, 20, 20, 20)
                .panel(() -> new AutoTextPanel(texts, host))
                .visibleWhen(() -> on.get() && button.get())
                .build());
        menu();
    }

    public void disable() {
        enabled = false;
        menuEntries.clear(); // removed with the module
    }

    /** The entries of the player menu follow the list. */
    private void menu() {
        menuEntries.forEach(Registration::unregister);
        menuEntries.clear();
        if (!enabled) {
            return;
        }
        for (AutoText a : texts.all()) {
            if (a.menu()) {
                menuEntries.add(context.playerMenu().add(PlayerMenuEntry.builder("autotext-" + a.id(), a.title())
                        .icon("»").category(tr("title"), "»")
                        .visibleWhen(t -> on.get() && a.worksOn(server()))
                        .enabledWhen(t -> !a.needsPlayer() || AutoTexts.playerName(t.name()))
                        .onSelect(t -> texts.run(a, t.name())).build()));
            }
        }
    }

    /** Opens the window for a new (null) or an existing AutoText; the result closes it again (smoke test). */
    public Runnable edit(AutoText text) {
        EditorHost host = new EditorHost();
        AutoTextEditor view = new AutoTextEditor(texts, host, text);
        platform.views().show(view);
        return () -> host.close(view);
    }

    private String tr(String key, Object... args) {
        return translations == null ? key : translations.translate(K + key, args);
    }

    private String server() {
        ConnectionInfo c = platform.game().connection();
        return c.kind() == ConnectionInfo.Kind.MULTIPLAYER && c.address() != null ? c.address() : "";
    }

    private String keyNames(List<Integer> keys) {
        return keys.stream().map(this::keyName).collect(Collectors.joining(" + "));
    }

    /** Many versions call the 1 of the number pad just "1". */
    private String keyName(int key) {
        String name = platform.keys().keyName(key);
        return key >= Keys.KP_0 && key <= KP_EQUAL && name.length() == 1 ? tr("numpad", name) : name;
    }

    private void click() {
        try {
            platform.world().playClickSound();
        } catch (RuntimeException ignored) {
            // no world access
        }
    }

    private final class Game implements AutoTexts.Host {
        @Override
        public boolean keyDown(int key) {
            return platform.keys().isDown(key);
        }

        @Override
        public boolean acceptsKeys() {
            return platform.keys().acceptsKeybinds();
        }

        @Override
        public String server() {
            return AutoTextChat.this.server();
        }

        @Override
        public String playerInFront() {
            return platform.world().crosshairPlayer().map(p -> p.name()).orElse("");
        }

        @Override
        public void send(String text) {
            ChatModule.send(platform.extras(), text);
        }

        @Override
        public void type(String text) {
            GameExtras x = platform.extras();
            if (x.chatInput() != null) {
                x.setChatInput(text, text.length());
            } else {
                x.openChat(text);
            }
        }

        @Override
        public void noPlayer(AutoText text) {
            context.notifications().show(Notification.builder(tr("title")).message(tr("no_player", text.title()))
                    .type(NotificationType.INFO).duration(3000).build());
        }
    }

    private final class PanelHost implements AutoTextPanel.Host {
        @Override
        public String tr(String key, Object... args) {
            return AutoTextChat.this.tr(key, args);
        }

        @Override
        public String keys(AutoText text) {
            return keyNames(text.keys());
        }

        @Override
        public String server() {
            return AutoTextChat.this.server();
        }

        @Override
        public void edit(AutoText text) {
            AutoTextChat.this.edit(text);
        }

        @Override
        public void clickSound() {
            click();
        }
    }

    private final class EditorHost implements AutoTextEditor.Host {
        @Override
        public String tr(String key, Object... args) {
            return AutoTextChat.this.tr(key, args);
        }

        @Override
        public String keys(List<Integer> keys) {
            return keyNames(keys);
        }

        @Override
        public String usedBy(AutoText text) {
            for (AutoText a : texts.all()) {
                if (!a.id().equals(text.id()) && a.keys().equals(text.keys())) {
                    return a.title();
                }
            }
            if (text.keys().size() != 1) {
                return ""; // Minecraft and Lumora only use single keys
            }
            int key = text.keys().get(0);
            Keybind own = binding.get();
            if (own != null) {
                return own.key() == key ? translations.translate(own.nameKey()) : own.conflictWith(key).orElse("");
            }
            Map<Integer, String> minecraft = platform.keys().minecraftBindings();
            return minecraft.getOrDefault(key, "");
        }

        @Override
        public boolean keyDown(int key) {
            return platform.keys().isDown(key);
        }

        @Override
        public int messageLength() {
            return platform.extras().chatInputLength();
        }

        @Override
        public String server() {
            return AutoTextChat.this.server();
        }

        @Override
        public String clipboard() {
            return platform.views().clipboard();
        }

        @Override
        public void clickSound() {
            click();
        }

        @Override
        public void close(AddonView view) {
            ChatApi.keepPanel(); // back in the chat the list is still open
            platform.views().close(view);
        }
    }
}
