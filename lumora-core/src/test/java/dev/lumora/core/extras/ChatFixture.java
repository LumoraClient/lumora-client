package dev.lumora.core.extras;

import dev.lumora.api.addon.AddonContext;
import dev.lumora.api.addon.LumoraAddon;
import dev.lumora.api.config.ButtonSetting;
import dev.lumora.api.config.SettingsGroup;
import dev.lumora.api.game.ConnectionInfo;
import dev.lumora.api.game.PlayerSnapshot;
import dev.lumora.core.FakePlatform;
import dev.lumora.core.LumoraCore;
import dev.lumora.core.addon.AddonCandidate;
import dev.lumora.core.chat.FakeChatText;
import dev.lumora.core.chat.FakeChatText.Message;

import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.fail;

/** The chat module in a whole client with a clock of its own; {@link #minecraft} is Minecraft's list of messages. */
final class ChatFixture implements AutoCloseable {
    final FakePlatform platform;
    final FakeChatGame game = new FakeChatGame();
    final FakeChatText text = new FakeChatText();
    final LumoraCore core;
    final ChatModule chat;
    /** Oldest first. */
    final List<Message> minecraft = new ArrayList<>();
    /** The last removed line had to be redrawn by Minecraft. */
    Boolean redraw;
    private volatile long now = LocalDateTime.of(2026, 3, 4, 18, 5, 9).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
    private SettingsGroup settings;

    ChatFixture(Path dir) {
        platform = new FakePlatform(dir);
        platform.extras = game;
        platform.player = new PlayerSnapshot(UUID.randomUUID(), "Alex", 0, 64, 0, 0, 0, 20, 20, 20, 0, 0, true, false, false, 0);
        game.text = text;
        core = new LumoraCore(platform);
        chat = new ChatModule(platform, () -> now);
        // a module called lumora-info keeps the other built-in modules away
        core.loadAddons(List.of(
                AddonCandidate.of(LumoraCore.builtInDescriptor("lumora-info", "Info", "", Nothing.class), Nothing::new),
                AddonCandidate.of(LumoraCore.builtInDescriptor("lumora-chat", "Chat", "", ChatModule.class), () -> new LumoraAddon() {
                    @Override
                    public void onInitialize(AddonContext context) {
                        settings = context.configuration().settings();
                        chat.onInitialize(context);
                    }

                    @Override
                    public void onEnable(AddonContext context) {
                        chat.onEnable(context);
                    }

                    @Override
                    public void onDisable(AddonContext context) {
                        chat.onDisable(context);
                    }
                })));
    }

    public static final class Nothing implements LumoraAddon {
        @Override
        public void onEnable(AddonContext context) {
        }
    }

    ButtonSetting button(String key) {
        return (ButtonSetting) settings.get(key).orElseThrow();
    }

    void later(long seconds) {
        now += seconds * 1000;
    }

    /** A message arrives like in Minecraft's chat; returns what is shown for it, "" if it is left out. */
    String say(String plain) {
        if (ChatModule.hidden(plain)) {
            return "";
        }
        Message shown = (Message) ChatModule.incoming(new Message(plain), plain, (old, draw) -> {
            redraw = draw;
            minecraft.removeIf(m -> m == old);
        });
        minecraft.add(shown);
        return shown.toString();
    }

    List<String> lines() {
        return minecraft.stream().map(Message::toString).toList();
    }

    /** What Lumora's own list holds: the messages as they are shown, "---" for a session line. */
    List<String> stored() {
        return chat.windows.store().all().stream().map(e -> e.session() ? "---" : e.component().toString()).toList();
    }

    void join(String address) {
        platform.connection = new ConnectionInfo(ConnectionInfo.Kind.MULTIPLAYER, address, 5);
        enter();
    }

    void joinWorld(String folder) {
        platform.connection = new ConnectionInfo(ConnectionInfo.Kind.SINGLEPLAYER, "", 0);
        game.world = folder;
        enter();
    }

    private void enter() {
        platform.inWorld = true;
        core.worldJoin(platform.connection);
    }

    /** Leaves like Minecraft: the world goes, then the chat is cleared if the module lets it. */
    void leave() {
        platform.inWorld = false;
        core.worldLeave();
        platform.connection = ConnectionInfo.NONE;
        if (!ChatModule.chatCleared(true)) {
            minecraft.clear();
        }
    }

    /** Ticks until the condition holds (work of the background thread comes back with a tick). */
    void await(BooleanSupplier condition) {
        long end = System.currentTimeMillis() + 10_000;
        while (!condition.getAsBoolean()) {
            if (System.currentTimeMillis() > end) {
                fail("did not happen: " + stored());
            }
            core.tick();
            try {
                Thread.sleep(2);
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        }
    }

    @Override
    public void close() {
        core.stopping();
    }
}
