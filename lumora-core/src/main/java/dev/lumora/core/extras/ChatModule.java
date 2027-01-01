package dev.lumora.core.extras;

import dev.lumora.api.addon.AddonContext;
import dev.lumora.api.addon.LumoraAddon;
import dev.lumora.api.config.BooleanSetting;
import dev.lumora.api.config.ButtonSetting;
import dev.lumora.api.config.ChoiceSetting;
import dev.lumora.api.config.ColorSetting;
import dev.lumora.api.config.IntegerSetting;
import dev.lumora.api.config.SettingsGroup;
import dev.lumora.api.config.TextSetting;
import dev.lumora.api.event.client.ClientStoppingEvent;
import dev.lumora.api.event.client.WorldJoinEvent;
import dev.lumora.api.event.client.WorldLeaveEvent;
import dev.lumora.api.game.ConnectionInfo;
import dev.lumora.api.game.WorldAccess.TabEntry;
import dev.lumora.api.i18n.Translations;
import dev.lumora.api.input.Keys;
import dev.lumora.api.render.HudGraphics;
import dev.lumora.api.task.TaskScheduler;
import dev.lumora.core.Platform;
import dev.lumora.core.chat.ChatPiece;
import dev.lumora.core.chat.autotext.AutoTextChat;
import dev.lumora.core.chat.emoji.EmojiChat;
import dev.lumora.core.chat.history.ChatHistory;
import dev.lumora.core.chat.history.ChatSessions;
import dev.lumora.core.chat.history.HistoryFile;
import dev.lumora.core.chat.preview.HoverCard;
import dev.lumora.core.chat.preview.LinkPreviews;
import dev.lumora.core.chat.text.BlankMessages;
import dev.lumora.core.chat.text.CounterFormat;
import dev.lumora.core.chat.text.MessageStacker;
import dev.lumora.core.chat.text.Timestamps;
import dev.lumora.core.chat.windows.ChatEntry;
import dev.lumora.core.chat.windows.ChatStore;
import dev.lumora.core.chat.windows.ChatText;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Built-in module "Chat": repeated messages in one line with a counter, timestamps, a long history that is saved per
 * account and server, previews of links, emojis, AutoText, tabs and windows, a menu on every message (copy, reply), size, look and
 * a sound when the own name is mentioned. Every part can be switched off.
 * <p>
 * The version adapters give every line to {@link #incoming} before Minecraft adds it, ask {@link #hidden} whether to leave
 * it out, read the static getters in Minecraft's chat methods and pass the open chat screen to {@link #renderChatScreen}
 * and {@link #chatClick}.
 */
public final class ChatModule implements LumoraAddon {
    private static volatile ChatModule active;
    /** True while Minecraft draws the chat (versions that decide the text shadow outside the chat class). */
    private static boolean renderingChat;

    private static final String K = "lumora.extras.chat.";
    private static final int KP_ENTER = 335;
    static final Pattern NAME = Pattern.compile("\\.?[A-Za-z0-9_]{1,16}");
    private static final Pattern STAMP = Pattern.compile("^\\[\\d{1,2}:\\d{2}(?::\\d{2})?(?: [AP]M)?] ");
    private static final Pattern STACKED = Pattern.compile(" \\(x\\d+\\)$");
    private static final Pattern URL = Pattern.compile("(?i)\\b(?:https?://|www\\.)[^\\s<>\"]+");
    private static final Pattern COMMAND = Pattern.compile(
            "(?i)^/(?:msg|tell|w|whisper|m|pm|dm|message|r)\\s+(\\.?[A-Za-z0-9_]{1,16})(?![A-Za-z0-9_])");
    private static final Pattern VANILLA = Pattern.compile("^<(\\.?[A-Za-z0-9_]{1,16})> ");
    private static final Pattern PREFIXED = Pattern.compile(
            "^(?:\\[[^\\]]{0,24}]\\s*)*(?:[^A-Za-z0-9_\\s.]{1,3}\\s*)?(\\.?[A-Za-z0-9_]{3,16})\\s*(?::|»|>|\\||->)");
    private static final long MENTION_GAP_MS = 1000;
    private static final int GREY = 0xAAAAAA;
    /** Longest command in singleplayer (nothing on the way cuts it there). */
    static final int LONG_COMMAND = 32_500;
    /**
     * Commands that send a signed chat message to other players: its text may have 256 characters in every version, a longer
     * one would disconnect those who get it.
     */
    private static final Pattern MESSAGE_COMMAND = Pattern.compile(
            "(?i)(?:^\\s*/|\\srun\\s+)\\s*(?:minecraft:)?(?:say|me|msg|tell|w|teammsg|tm)(?:\\s|$)");
    /** How long "really delete?" waits for the second click. */
    private static final long CONFIRM_MS = 4000;

    BooleanSetting timestamps;
    ChoiceSetting timestampMode;
    BooleanSetting onlyChange;
    BooleanSetting seconds;
    ChoiceSetting format;
    ColorSetting timestampColor;
    ChoiceSetting brackets;
    TextSetting bracketOpen;
    TextSetting bracketClose;
    ColorSetting bracketColor;
    BooleanSetting stack;
    BooleanSetting stackConsecutive;
    IntegerSetting stackSeconds;
    ChoiceSetting stackFormat;
    ColorSetting stackColor;
    BooleanSetting hideBlank;
    IntegerSetting history;
    BooleanSetting saveHistory;
    BooleanSetting restoreHistory;
    BooleanSetting sessionLine;
    BooleanSetting clickInfo;
    BooleanSetting linkPreview;
    BooleanSetting linkAllSites;
    BooleanSetting shiftEnter;
    BooleanSetting longCommands;
    BooleanSetting fuzzy;
    BooleanSetting customSize;
    IntegerSetting width;
    IntegerSetting heightOpen;
    IntegerSetting heightClosed;
    BooleanSetting resize;
    BooleanSetting background;
    IntegerSetting backgroundOpacity;
    BooleanSetting textShadow;
    BooleanSetting fade;
    IntegerSetting fadeSeconds;
    BooleanSetting smooth;
    IntegerSetting smoothMs;
    BooleanSetting menu;
    BooleanSetting mention;
    IntegerSetting mentionVolume;
    BooleanSetting windowsOn;
    BooleanSetting keepOnLeave;
    /** Held: the chat shows like the open chat (all messages, no fading) without opening it. */
    private volatile dev.lumora.api.input.Keybind peekKey;
    BooleanSetting heads;
    /** Lumora's chat windows and tabs (null before the module is initialized). */
    dev.lumora.core.chat.windows.ChatWindows windows;

    private final MessageStacker stacker = new MessageStacker();
    private final LongSupplier clock;
    private final EmojiChat emoji = new EmojiChat();
    private final AutoTextChat autoText;
    /** The timestamp shown last ("only when the time changes"). */
    private String lastStamp;
    private ChatSessions sessions;
    private LinkPreviews previews;
    final HoverCard hoverCard = new HoverCard(new HoverHost());
    private TaskScheduler tasks;
    private final Platform platform;
    final ChatOverlay overlay = new ChatOverlay(this);
    private Translations translations;
    /** Counts incoming messages (line indexes shift with every message). */
    volatile int messages;
    private long lastMention;

    public ChatModule() {
        this(null, System::currentTimeMillis);
    }

    public ChatModule(Platform platform) {
        this(platform, System::currentTimeMillis);
    }

    ChatModule(Platform platform, LongSupplier clock) {
        this.platform = platform;
        this.clock = clock;
        autoText = new AutoTextChat(platform, () -> peekKey);
    }

    public static ChatModule active() {
        return active;
    }

    @Override
    public void onInitialize(AddonContext context) {
        translations = context.translations();
        SettingsGroup s = context.configuration().settings();
        String k = K;
        hideBlank = s.toggle("hide_blank", true).name(k + "hide_blank").description(k + "hide_blank.description")
                .section(k + "section.messages");
        menu = s.toggle("menu", true).name(k + "menu").description(k + "menu.description");

        stack = s.toggle("stack", true).name(k + "stack").description(k + "stack.description").section(k + "section.stack");
        stackConsecutive = s.toggle("stack_consecutive", true).name(k + "stack_consecutive")
                .description(k + "stack_consecutive.description").requires(stack);
        stackSeconds = s.slider("stack_seconds", 60, 5, 120).step(5).unit(" s").name(k + "stack_seconds")
                .description(k + "stack_seconds.description").requires(stack);
        stackFormat = s.dropdown("stack_format", CounterFormat.ROUND.id(), CounterFormat.ids()).name(k + "stack_format").requires(stack);
        stackColor = s.color("stack_color", 0xFFAAAAAA, false).name(k + "stack_color").requires(stack);

        timestamps = s.toggle("timestamps", true).name(k + "timestamps").section(k + "section.timestamps");
        seconds = s.toggle("seconds", false).name(k + "seconds").requires(timestamps);
        onlyChange = s.toggle("only_change", false).name(k + "only_change").description(k + "only_change.description")
                .visibleWhen(() -> timestamps.get() && !timestampMode.get().equals("hover"));
        timestampMode = s.selection("timestamp_mode", "always", "always", "hover").name(k + "timestamp_mode")
                .description(k + "timestamp_mode.description").requires(timestamps);
        format = s.selection("format", "24h", "24h", "12h").name(k + "format").requires(timestamps);
        timestampColor = s.color("timestamp_color", 0xFF8D9BB8, false).name(k + "timestamp_color").requires(timestamps);
        brackets = s.dropdown("brackets", "square", "square", "round", "angle", "curly", "none", "custom").name(k + "brackets")
                .requires(timestamps);
        bracketOpen = s.text("bracket_open", "[", 8).name(k + "bracket_open").visibleWhen(this::customBrackets);
        bracketClose = s.text("bracket_close", "]", 8).name(k + "bracket_close").visibleWhen(this::customBrackets);
        bracketColor = s.color("bracket_color", 0xFF8D9BB8, false).name(k + "bracket_color")
                .visibleWhen(() -> timestamps.get() && !brackets.get().equals("none"));

        keepOnLeave = s.toggle("keep_on_leave", true).name(k + "keep_on_leave").description(k + "keep_on_leave.description")
                .section(k + "section.history");
        saveHistory = s.toggle("save_history", true).name(k + "save_history").description(k + "save_history.description");
        restoreHistory = s.toggle("restore_history", true).name(k + "restore_history").description(k + "restore_history.description")
                .requires(saveHistory);
        sessionLine = s.toggle("session_line", true).name(k + "session_line").description(k + "session_line.description");
        history = s.slider("history", 2048, 128, 16384).step(128).name(k + "history").description(k + "history.description");
        deleteButton(s, "history_delete", () -> {
            if (sessions == null || !sessions.deleteCurrent()) {
                return "history_delete.none";
            }
            return "history_delete.done";
        });
        deleteButton(s, "history_delete_all", () -> {
            if (sessions != null) {
                sessions.deleteAll();
            }
            return "history_delete.done";
        });

        clickInfo = s.toggle("click_info", true).name(k + "click_info").description(k + "click_info.description")
                .section(k + "section.links");
        linkPreview = s.toggle("link_preview", true).name(k + "link_preview").description(k + "link_preview.description");
        linkAllSites = s.toggle("link_all_sites", false).name(k + "link_all_sites").description(k + "link_all_sites.description")
                .requires(linkPreview);

        shiftEnter = s.toggle("shift_enter", true).name(k + "shift_enter").description(k + "shift_enter.description")
                .section(k + "section.input");
        longCommands = s.toggle("long_commands", true).name(k + "long_commands").description(k + "long_commands.description");
        fuzzy = s.toggle("fuzzy_commands", true).name(k + "fuzzy_commands").description(k + "fuzzy_commands.description")
                .visibleWhen(this::hasFuzzy);

        autoText.settings(context, k + "section.autotext");
        emoji.settings(context, k + "section.emoji");

        background = s.toggle("background", true).name(k + "background").section(k + "section.look");
        textShadow = s.toggle("text_shadow", true).name(k + "text_shadow");
        heads = s.toggle("heads", true).name(k + "heads").description(k + "heads.description");
        fade = s.toggle("fade", true).name(k + "fade").description(k + "fade.description");
        smooth = s.toggle("smooth", true).name(k + "smooth").description(k + "smooth.description");
        backgroundOpacity = s.slider("background_opacity", 50, 0, 100).step(5).unit("%").name(k + "background_opacity")
                .requires(background);
        fadeSeconds = s.slider("fade_seconds", 10, 2, 120).unit(" s").name(k + "fade_seconds").requires(fade);
        smoothMs = s.slider("smooth_ms", 150, 50, 500).step(25).unit(" ms").name(k + "smooth_ms").requires(smooth);

        windowsOn = s.toggle("windows", true).name(k + "windows").description(k + "windows.description")
                .section(k + "section.window");
        resize = s.toggle("resize", true).name(k + "resize").description(k + "resize.description");
        customSize = s.toggle("custom_size", false).name(k + "custom_size").description(k + "custom_size.description");
        width = s.slider("width", 320, 40, 1000).step(5).unit(" px").name(k + "width").requires(customSize);
        heightOpen = s.slider("height_open", 180, 20, 800).step(5).unit(" px").name(k + "height_open").requires(customSize);
        heightClosed = s.slider("height_closed", 90, 20, 800).step(5).unit(" px").name(k + "height_closed")
                .description(k + "height_closed.description").requires(customSize);
        s.button("size_reset", () -> {
            customSize.set(false);
            width.reset();
            heightOpen.reset();
            heightClosed.reset();
            refreshChat();
        }).name(k + "size_reset");

        mention = s.toggle("mention_sound", true).name(k + "mention_sound").description(k + "mention_sound.description")
                .section(k + "section.sounds");
        mentionVolume = s.slider("mention_volume", 70, 5, 100).step(5).unit("%").name(k + "mention_volume").requires(mention);

        width.onChange(v -> refreshChat());
        customSize.onChange(v -> refreshChat());
        windowsOn.onChange(v -> {
            showInMinecraft();
            refreshChat();
        });

        java.nio.file.Path config = platform == null ? null : platform.configDir();
        dev.lumora.core.chat.windows.ChatLayout layout = new dev.lumora.core.chat.windows.ChatLayout(
                config == null ? null : config.resolve("lumora").resolve("chat-tabs.json"));
        layout.load();
        windows = new dev.lumora.core.chat.windows.ChatWindows(new WindowsHost(), layout);
        tasks = context.tasks();
        previews = new LinkPreviews(new PreviewTextures(), () -> platform == null || platform.gameDir() == null ? null
                : platform.gameDir().resolve("screenshots"), m -> { });
        if (config != null) {
            sessions = new ChatSessions(new SessionHost(), new ChatHistory(config.resolve("lumora").resolve("chat-history"),
                    context.logger()::warn));
        }
    }

    private boolean customBrackets() {
        return timestamps.get() && brackets.get().equals("custom");
    }

    /** Command suggestions of the game exist from 1.13 on; 1.12.2 completes with Tab, 1.8.9 is left as it is. */
    private boolean hasFuzzy() {
        return platform == null || !platform.minecraftVersion().startsWith("1.8");
    }

    /** A button that deletes on the second click; {@code action} returns the key of the text to show afterwards. */
    private void deleteButton(SettingsGroup s, String key, Supplier<String> action) {
        long[] asked = {0};
        ButtonSetting[] b = new ButtonSetting[1];
        b[0] = s.button(key, () -> {
            long now = System.currentTimeMillis();
            if (now - asked[0] > CONFIRM_MS) {
                asked[0] = now;
                b[0].label(K + "history_delete.confirm");
                tasks.delay((int) (CONFIRM_MS / 50), () -> {
                    if (System.currentTimeMillis() - asked[0] >= CONFIRM_MS - 100) {
                        b[0].label(null);
                    }
                });
                return;
            }
            asked[0] = 0;
            b[0].label(K + action.get());
            tasks.delay(40, () -> b[0].label(null));
        }).name(K + key).description(K + key + ".description");
    }

    @Override
    public void onEnable(AddonContext context) {
        stacker.reset();
        overlay.reset();
        peekKey = context.keybinds().register("peek", "lumora.extras.chat.peek", dev.lumora.api.input.Keys.Z, () -> {
        });
        active = this;
        lastStamp = null;
        autoText.enable(context); // its button is left of the emojis
        emoji.enable(context);
        context.events().subscribe(WorldJoinEvent.class, e -> joined());
        context.events().subscribe(WorldLeaveEvent.class, e -> {
            if (sessions != null) {
                sessions.left(clock.getAsLong());
            }
        });
        context.events().subscribe(ClientStoppingEvent.class, e -> {
            if (sessions != null) {
                sessions.close();
            }
        });
        if (platform != null && platform.game().inWorld()) {
            joined(); // switched on while playing
        }
        refreshChat();
    }

    /** On a server or in a world: its saved messages come back. */
    private void joined() {
        stacker.reset();
        lastStamp = null;
        if (sessions == null || platform == null) {
            return;
        }
        ConnectionInfo c = platform.game().connection();
        String id = "";
        if (c.kind() == ConnectionInfo.Kind.MULTIPLAYER) {
            dev.lumora.core.worlds.FriendWorlds.Visit friend = dev.lumora.core.worlds.FriendWorlds.here(c);
            id = friend == null ? ChatHistory.serverKey(c.address()) : "friend:" + friend.host;
        } else if (c.kind() == ConnectionInfo.Kind.SINGLEPLAYER) {
            String world = platform.extras().worldId();
            id = world == null || world.isBlank() ? "" : "world:" + world;
        }
        sessions.joined(id, clock.getAsLong());
    }

    @Override
    public void onDisable(AddonContext context) {
        active = null;
        autoText.disable();
        emoji.disable();
        previews.clear();
        if (sessions != null) {
            sessions.left(clock.getAsLong());
            sessions.close();
        }
        refreshChat();
    }

    private void refreshChat() {
        if (platform != null) {
            try {
                platform.extras().refreshChat();
            } catch (RuntimeException ignored) {
                // no chat yet (title screen)
            }
        }
    }

    // --- incoming messages

    /** Whether Minecraft leaves this message out ("Hide empty messages"); only looks, so it may be asked more than once. */
    public static boolean hidden(String plain) {
        ChatModule m = active;
        return m != null && m.hideBlank.get() && BlankMessages.isBlank(plain);
    }

    /**
     * A message Minecraft is about to add to its chat.
     *
     * @param message Minecraft's message object
     * @param plain   its plain text
     * @param remove  takes the line with the given message object (compared by identity) out of Minecraft's list, because
     *                the new line counts it ("(2)"); with {@code true} the lines on screen have to be built again
     * @return the message to add instead, with timestamp, counter and emojis
     */
    public static Object incoming(Object message, String plain, BiConsumer<Object, Boolean> remove) {
        if (message == null) {
            return null;
        }
        // every message for addons (Lumora API 1.5), also while the chat module is off
        dev.lumora.core.chat.ChatApi.received(plain);
        ChatModule m = active;
        ChatText text = m == null || m.platform == null ? dev.lumora.core.chat.ChatApi.chatText() : m.platform.extras().chatText();
        if (text == null) {
            return message;
        }
        return m == null ? text.decorate(message) : hidden(plain) ? message : m.add(text, message, plain, remove);
    }

    private synchronized Object add(ChatText text, Object message, String plain, BiConsumer<Object, Boolean> remove) {
        messages++;
        long now = clock.getAsLong();
        boolean newest = stacker.isNewest(plain);
        MessageStacker.Seen seen = null;
        if (stack.get()) {
            seen = stacker.add(plain, now, stackSeconds.get() * 1000L, stackConsecutive.get());
        } else {
            stacker.reset();
        }
        boolean again = seen != null && seen.count() > 1;
        if (again) {
            if (newest) {
                lastStamp = seen.stampBefore;
            } else {
                seen.stampBefore = lastStamp; // it moves down: another timestamp is above it now
            }
            if (seen.shown != null && remove != null) {
                remove.accept(seen.shown, !drawsChat());
            }
        } else {
            checkMention(plain);
            if (seen != null) {
                seen.stampBefore = lastStamp;
            }
        }
        String[] stamp = {lastStamp};
        Object shown = dress(text, message, now, seen == null ? 1 : seen.count(), stamp);
        lastStamp = stamp[0];
        long replaces = again ? seen.entry : -1;
        ChatEntry e = windows == null ? null : windows.received(shown, message, plain, replaces, now);
        if (seen != null) {
            seen.shown = shown;
            seen.entry = e == null ? -1 : e.id();
        }
        if (sessions != null) {
            sessions.received(e, message, replaces, seen == null ? 1 : seen.count());
        }
        return shown;
    }

    /** The message as it is shown; {@code lastStamp[0]} is the timestamp above it and becomes its own. */
    private Object dress(ChatText text, Object message, long time, int count, String[] lastStamp) {
        List<ChatPiece> before = List.of();
        if (timestamps.get() && timestampMode.get().equals("always")) {
            String t = timestamp(time);
            if (!onlyChange.get() || !t.equals(lastStamp[0])) {
                before = Timestamps.pieces(t, Timestamps.brackets(brackets.get(), bracketOpen.get(), bracketClose.get()),
                        timestampColor.argb(), bracketColor.argb());
            }
            lastStamp[0] = t;
        }
        List<ChatPiece> after = count > 1
                ? List.of(new ChatPiece(" " + CounterFormat.byId(stackFormat.get()).text(count), stackColor.argb())) : List.of();
        Object decorated = text.decorate(message);
        return before.isEmpty() && after.isEmpty() ? decorated : text.join(before, decorated, after);
    }

    /** The time a message came in, for the mouse over it; null if the message shows it itself. */
    String hoverTime(ChatEntry e) {
        if (!timestamps.get() || e.session() || timestampMode.get().equals("always") && !onlyChange.get()) {
            return null;
        }
        return Timestamps.withDate(Timestamps.local(e.time()), Timestamps.local(clock.getAsLong()).toLocalDate(),
                format.get().equals("12h"), seconds.get());
    }

    private void checkMention(String plain) {
        if (platform == null || mention == null || !mention.get()) {
            return;
        }
        String own = platform.game().player().map(p -> p.name()).orElse("");
        long now = System.currentTimeMillis();
        if (mentions(plain, own, tabNames()) && now - lastMention >= MENTION_GAP_MS) {
            lastMention = now;
            platform.extras().playSound("mention", mentionVolume.get() / 100f);
        }
    }

    /** Whether {@code text} contains {@code own} as a word and was not written by {@code own}. */
    static boolean mentions(String text, String own, Collection<String> online) {
        if (text == null || own == null || own.isEmpty() || indexOfWord(text, own) < 0) {
            return false;
        }
        String sender = sender(text, List.of(), List.of(), online);
        return sender == null || !sender.equalsIgnoreCase(own);
    }

    String timestamp(long time) {
        return Timestamps.time(Timestamps.local(time), format.get().equals("12h"), seconds.get());
    }

    // --- read by the chat mixins (every frame, so cheap)

    /** Chat width in pixels, -1 for Minecraft's own setting. */
    public static int width() {
        ChatModule m = active;
        return m != null && m.customSize.get() ? m.width.get() : -1;
    }

    /** Chat height in pixels (open or closed chat), -1 for Minecraft's own setting. */
    public static int height(boolean open) {
        ChatModule m = active;
        if (m == null || !m.customSize.get()) {
            return -1;
        }
        return open ? m.heightOpen.get() : Math.min(m.heightClosed.get(), m.heightOpen.get());
    }

    /** Opacity of the line background (0..1). */
    public static double backgroundOpacity(double vanilla) {
        ChatModule m = active;
        if (m == null) {
            return vanilla;
        }
        return m.background.get() ? m.backgroundOpacity.get() / 100.0 : 0;
    }

    public static boolean textShadow() {
        ChatModule m = active;
        return m == null || m.textShadow.get();
    }

    /** Shadow of chat text for drawing code outside the chat class: only changed while the chat is drawn. */
    public static boolean textShadow(boolean shadow) {
        return renderingChat ? shadow && textShadow() : shadow;
    }

    public static void renderingChat(boolean drawing) {
        renderingChat = drawing;
    }

    /** Ticks a message stays in the closed chat (Minecraft: 200, the last tenth fading out). */
    public static double fadeTicks(double vanilla) {
        ChatModule m = active;
        if (m == null) {
            return vanilla;
        }
        return m.fade.get() ? m.fadeSeconds.get() * 20.0 : 1.0e9;
    }

    public static int fadeTicks(int vanilla) {
        return (int) Math.min(Integer.MAX_VALUE / 2, fadeTicks((double) vanilla));
    }

    /**
     * Messages kept in Minecraft's own list (Minecraft: 100). While Lumora draws the chat its own list has the long
     * history and Minecraft's stays short.
     */
    public static int history(int vanilla) {
        ChatModule m = active;
        return m == null || drawsChat() ? vanilla : Math.max(vanilla, m.history.get());
    }

    // --- typing

    /** Whether command suggestions also find names with gaps and typos. */
    public static boolean fuzzyCommands() {
        ChatModule m = active;
        return m != null && m.fuzzy.get();
    }

    /** Longest text to send for {@code typed}: Minecraft's {@code vanilla} limit, more for commands where that works. */
    public static int sendLimit(String typed, int vanilla) {
        ChatModule m = active;
        if (m == null || m.platform == null || !m.longCommands.get() || typed == null || !typed.stripLeading().startsWith("/")
                || MESSAGE_COMMAND.matcher(typed).find()) {
            return vanilla;
        }
        return Math.max(vanilla, m.platform.game().connection().kind() == ConnectionInfo.Kind.SINGLEPLAYER ? LONG_COMMAND
                : m.platform.extras().commandLength());
    }

    /**
     * What is sent for {@code typed}.
     *
     * @param vanilla what Minecraft would send: the spaces tidied up and cut to its limit
     */
    public static String sentText(String typed, String vanilla) {
        if (typed == null || vanilla == null || typed.length() <= vanilla.length()) {
            return vanilla;
        }
        String whole = typed.strip().replaceAll("\\s+", " ");
        int limit = sendLimit(whole, vanilla.length());
        return whole.length() <= vanilla.length() || limit <= vanilla.length() ? vanilla
                : whole.substring(0, Math.min(whole.length(), limit));
    }

    /** Sends a message or a command (with its slash) as if typed into the chat: spaces tidied up, cut to what is allowed. */
    public static boolean send(GameExtras x, String typed) {
        String whole = typed.strip().replaceAll("\\s+", " ");
        String text = sentText(whole, whole.substring(0, Math.min(whole.length(), x.chatInputLength())));
        if (text.isEmpty() || text.equals("/")) {
            return false;
        }
        return text.startsWith("/") ? x.sendCommand(text.substring(1)) : x.sendChat(text);
    }

    /** Every frame of the open chat: how much fits into the text field. */
    private void inputLimit() {
        GameExtras x = platform.extras();
        GameExtras.ChatInput in = x.chatInput();
        if (in != null) {
            // a short text leaves room for a long command (pasting, arrow up to a sent one); too long texts are cut at once
            String t = in.text() == null ? "" : in.text();
            x.setChatInputLimit(sendLimit(t.length() < x.chatInputLength() ? "/" : t, x.chatInputLength()));
        }
    }

    /** Length of the text field while Minecraft builds the chat screen (also after resizing the window). */
    public static int fieldLimit(int vanilla) {
        return sendLimit("/", vanilla);
    }

    // --- open chat screen

    /** Smoke test: where the mouse is in the open chat, null for the real mouse. */
    private static int[] pointer;

    static void pointAt(int[] at) {
        pointer = at;
    }

    GameExtras extras() {
        return platform == null ? null : platform.extras();
    }

    dev.lumora.core.chat.windows.ChatWindows chatWindows() {
        return windows;
    }

    AutoTextChat autoText() {
        return autoText;
    }

    LinkPreviews linkPreviews() {
        return previews;
    }

    java.nio.file.Path gameDir() {
        return platform.gameDir();
    }

    /** Smoke test: as if the player had left a minute ago and joined again now. */
    void rejoin() {
        windows.clear();
        sessions.clearedOnLeaving();
        sessions.left(clock.getAsLong() - 60_000);
        joined();
    }

    /** Draws the resize frame, the message highlight and the menu on top of the open chat (GUI pixels). */
    public static void renderChatScreen(HudGraphics g, int mouseX, int mouseY) {
        if (pointer != null) {
            mouseX = pointer[0];
            mouseY = pointer[1];
        }
        ChatModule m = active;
        if (m != null && m.platform != null) {
            if (drawsChat()) {
                m.windows.renderScreen(g, mouseX, mouseY, System.currentTimeMillis());
            } else {
                m.overlay.render(g, m.platform.extras(), mouseX, mouseY, System.currentTimeMillis());
            }
            m.inputLimit();
        }
        // buttons and panels at the chat input (Lumora API 1.9), also while the chat module is off
        dev.lumora.core.chat.ChatApi.renderScreen(g, mouseX, mouseY);
    }

    /** A click in the open chat; true if Lumora used it (Minecraft must not see it). */
    public static boolean chatClick(double x, double y, int button) {
        if (dev.lumora.core.chat.ChatApi.screenClick(x, y, button)) {
            return true;
        }
        ChatModule m = active;
        if (m == null || m.platform == null) {
            return false;
        }
        return drawsChat() ? m.windows.click(x, y, button) : m.overlay.click(m.platform.extras(), x, y, button);
    }

    // --- Lumora's chat windows (tabs, windows, heads) instead of Minecraft's chat drawing

    /** The chat windows of the active chat module, null while it is off. */
    public static dev.lumora.core.chat.windows.ChatWindows windows() {
        ChatModule m = active;
        return m == null ? null : m.windows;
    }

    /** Lumora draws the chat: the module is on with "Tabs and windows" and the version can draw chat text. */
    public static boolean drawsChat() {
        ChatModule m = active;
        return m != null && m.windows != null && m.windowsOn.get() && m.platform != null && m.platform.extras().chatText() != null;
    }

    /** Draws the chat windows where Minecraft would draw its chat; {@code focused}: the chat screen is open. */
    public static void renderChat(HudGraphics g, int guiWidth, int guiHeight, boolean focused) {
        ChatModule m = active;
        if (drawsChat()) {
            // peek key held in game: the chat like the open chat, without opening it
            boolean peek = !focused && m.peekKey != null && m.peekKey.isDown();
            m.windows.render(g, guiWidth, guiHeight, focused, peek, System.currentTimeMillis());
        }
    }

    /** Minecraft's own list gets the messages of Lumora's when Minecraft draws the chat. */
    private void showInMinecraft() {
        if (platform == null || windows == null || active != this || drawsChat()) {
            return;
        }
        List<ChatEntry> all = windows.store().all().stream().filter(e -> e.component() != null).toList();
        long now = clock.getAsLong();
        platform.extras().setChat(all.stream().<Object>map(ChatEntry::component).toList(),
                all.stream().mapToInt(e -> (int) Math.max(0, Math.min(1_000_000, (now - e.time()) / 50))).toArray());
    }

    /** The entry of the chat windows for a line of Minecraft's list, or null. */
    ChatEntry entry(Object component) {
        List<ChatEntry> all = windows == null || component == null ? List.of() : windows.store().all();
        for (int i = all.size() - 1; i >= 0; i--) {
            if (all.get(i).component() == component) {
                return all.get(i);
            }
        }
        return null;
    }

    /**
     * Minecraft clears its chat: {@code leaving} a world or server, or on request (F3+D).
     *
     * @return true if the chat stays (setting "Keep when leaving"): Minecraft must not clear it either
     */
    public static boolean chatCleared(boolean leaving) {
        ChatModule m = active;
        if (m == null) {
            return false;
        }
        if (leaving && m.keepOnLeave != null && m.keepOnLeave.get()) {
            return true;
        }
        if (m.windows != null) {
            m.windows.clear();
        }
        m.stacker.reset();
        m.lastStamp = null;
        if (m.sessions != null) {
            if (leaving) {
                m.sessions.clearedOnLeaving();
            } else {
                m.sessions.clearedByPlayer(m.clock.getAsLong());
            }
        }
        return false;
    }

    /** The chat screen was closed or a message sent: back to the newest messages. */
    public static void chatScrollReset() {
        ChatModule m = active;
        if (m != null && m.windows != null) {
            m.windows.closed();
        }
    }

    /** The mouse wheel in the open chat (after the chat input panels); true if the windows scrolled. */
    public static boolean screenScroll(double x, double y, double amount) {
        return drawsChat() && active.windows.scroll(x, y, amount);
    }

    /** Shift + Enter (send and stay) and page up / down in the open chat; true if Lumora used the key. */
    public static boolean screenKey(int key) {
        ChatModule m = active;
        if (m != null && m.platform != null && (key == Keys.ENTER || key == KP_ENTER) && m.shiftEnter.get() && m.shiftDown()
                && m.platform.extras().submitChat()) {
            chatScrollReset();
            return true;
        }
        return drawsChat() && active.windows.key(key);
    }

    boolean shiftDown() {
        return platform != null && (platform.keys().isDown(Keys.LEFT_SHIFT) || platform.keys().isDown(Keys.RIGHT_SHIFT));
    }

    // --- parts of the module

    private final class PreviewTextures implements LinkPreviews.Textures {
        @Override
        public boolean upload(String path, int width, int height, int[] argb) {
            return platform != null && platform.uploadTexture(path, width, height, argb);
        }

        @Override
        public void release(String path) {
            if (platform != null) {
                platform.releaseTexture(path);
            }
        }
    }

    private final class HoverHost implements HoverCard.Host {
        @Override
        public boolean showAction() {
            return clickInfo.get();
        }

        @Override
        public boolean showPreview() {
            return linkPreview.get();
        }

        @Override
        public boolean allSites() {
            return linkAllSites.get();
        }

        @Override
        public LinkPreviews previews() {
            return previews;
        }

        @Override
        public String tr(String key, Object... args) {
            return ChatModule.this.tr(key, args);
        }
    }

    private final class SessionHost implements ChatSessions.Host {
        @Override
        public boolean save() {
            return saveHistory.get();
        }

        @Override
        public boolean restore() {
            return restoreHistory.get();
        }

        @Override
        public boolean sessionLine() {
            return sessionLine.get();
        }

        @Override
        public int limit() {
            return history.get();
        }

        @Override
        public ChatStore store() {
            return windows.store();
        }

        @Override
        public String account() {
            return platform.session().map(a -> a.uuid() == null || a.uuid().isBlank() ? a.name() : a.uuid()).orElseGet(ChatModule.this::ownName);
        }

        private ChatText text() {
            return platform.extras().chatText();
        }

        @Override
        public String json(Object message) {
            ChatText t = text();
            return t == null ? null : t.toJson(message);
        }

        @Override
        public Function<HistoryFile.Line, Object> rebuild() {
            ChatText t = text();
            String[] stamp = {null};
            return l -> {
                if (t == null) {
                    return null;
                }
                Object message = l.json() == null ? null : t.fromJson(l.json());
                if (message == null) {
                    message = t.join(List.of(new ChatPiece(l.plain(), 0xFFFFFF)), null, List.of()); // saved by another version
                }
                return message == null ? null : dress(t, message, l.time(), l.count(), stamp);
            };
        }

        @Override
        public Object sessionComponent(long time) {
            ChatText t = text();
            return t == null ? null : t.join(List.of(new ChatPiece("--- " + sessionText(time) + " ---", GREY)), null, List.of());
        }

        @Override
        public String sessionText(long time) {
            return Timestamps.date(Timestamps.local(time)) + " " + timestamp(time);
        }

        @Override
        public void onClientThread(Runnable task) {
            tasks.onClientThread(task);
        }

        @Override
        public void changed() {
            stacker.reset();
            showInMinecraft();
        }
    }

    /** What the chat module gives its windows. */
    private final class WindowsHost implements dev.lumora.core.chat.windows.ChatWindows.Host {
        @Override
        public dev.lumora.core.chat.windows.ChatText text() {
            return platform == null ? null : platform.extras().chatText();
        }

        @Override
        public String own() {
            return ownName();
        }

        @Override
        public List<String> online() {
            return tabNames();
        }

        @Override
        public boolean customSize() {
            return customSize.get();
        }

        @Override
        public int width() {
            return width.get();
        }

        @Override
        public int heightOpen() {
            return heightOpen.get();
        }

        @Override
        public int heightClosed() {
            return heightClosed.get();
        }

        @Override
        public void setMainSize(int w, int hOpen) {
            if (!customSize.get()) {
                dev.lumora.core.chat.windows.ChatText.Options o = text() == null ? null : text().options();
                if (o != null) {
                    heightClosed.set(Math.max(heightClosed.min(), Math.min(heightClosed.max(), o.heightClosed())));
                }
                customSize.set(true);
            }
            int nw = Math.max(width.min(), Math.min(width.max(), w));
            int nh = Math.max(heightOpen.min(), Math.min(heightOpen.max(), hOpen));
            if (nh != heightOpen.get()) {
                heightOpen.set(nh);
            }
            if (nw != width.get()) {
                width.set(nw);
            }
        }

        @Override
        public int widthMax() {
            return width.max();
        }

        @Override
        public int heightMax() {
            return heightOpen.max();
        }

        @Override
        public boolean fade() {
            return fade.get();
        }

        @Override
        public int fadeSeconds() {
            return fadeSeconds.get();
        }

        @Override
        public boolean smooth() {
            return smooth.get();
        }

        @Override
        public int smoothMs() {
            return smoothMs.get();
        }

        @Override
        public double backgroundOpacity(double vanilla) {
            return background.get() ? backgroundOpacity.get() / 100.0 : 0;
        }

        @Override
        public boolean textShadow() {
            return textShadow.get();
        }

        @Override
        public int history() {
            return history.get();
        }

        @Override
        public boolean heads() {
            return heads.get();
        }

        @Override
        public boolean resize() {
            return resize.get();
        }

        @Override
        public boolean menu() {
            return menu.get();
        }

        @Override
        public String tr(String key, Object... args) {
            return ChatModule.this.tr(key, args);
        }

        @Override
        public void copy(String text) {
            ChatModule.this.copy(text);
        }

        @Override
        public void clickSound() {
            click();
        }

        @Override
        public void tabSound() {
            if (platform != null) {
                platform.extras().playSound("mention", mentionVolume.get() / 100f);
            }
        }

        @Override
        public void setChatInput(String text) {
            if (platform != null) {
                platform.extras().setChatInput(text);
            }
        }

        @Override
        public boolean mouseLeftDown() {
            return platform != null && platform.extras().mouseLeftDown();
        }

        @Override
        public boolean shiftDown() {
            return ChatModule.this.shiftDown();
        }

        @Override
        public String hoverTime(ChatEntry e) {
            return ChatModule.this.hoverTime(e);
        }

        @Override
        public HoverCard hoverCard() {
            return hoverCard;
        }

        @Override
        public void show(dev.lumora.api.screen.AddonView view) {
            if (platform != null) {
                platform.views().show(view);
            }
        }

        @Override
        public void closeView(dev.lumora.api.screen.AddonView view) {
            if (platform != null) {
                platform.views().close(view);
            }
        }

        @Override
        public String clipboard() {
            return platform == null ? "" : platform.views().clipboard();
        }

        @Override
        public List<dev.lumora.core.chat.windows.ChatWindows.MenuEntry> addonEntries(String text, String sender, List<String> links) {
            dev.lumora.core.chat.ChatApi api = dev.lumora.core.chat.ChatApi.current();
            List<dev.lumora.core.chat.windows.ChatWindows.MenuEntry> out = new ArrayList<>();
            if (api != null) {
                for (dev.lumora.core.chat.ChatApi.MenuItem i : api.menuEntries(new dev.lumora.api.chat.ChatLine(text, sender, links))) {
                    out.add(new dev.lumora.core.chat.windows.ChatWindows.MenuEntry(i.label(), i.action()));
                }
            }
            return out;
        }
    }

    String tr(String key, Object... args) {
        return translations == null ? key : translations.translate(K + key, args);
    }

    void copy(String text) {
        if (platform != null) {
            platform.views().setClipboard(text);
        }
    }

    void click() {
        if (platform != null) {
            try {
                platform.world().playClickSound();
            } catch (RuntimeException ignored) {
                // no world access
            }
        }
    }

    /** A message for addons (Lumora API 1.5): plain text without Lumora's timestamp, the sender and the links. */
    public static dev.lumora.api.chat.ChatLine line(String plain, java.util.Collection<String> online) {
        String text = clean(plain);
        return new dev.lumora.api.chat.ChatLine(text, sender(text, List.of(), List.of(), online), links(text, List.of()));
    }

    String ownName() {
        return platform == null ? "" : platform.game().player().map(p -> p.name()).orElse("");
    }

    List<String> tabNames() {
        if (platform == null) {
            return List.of();
        }
        try {
            List<String> out = new ArrayList<>();
            for (TabEntry e : platform.world().tabList()) {
                out.add(e.name());
            }
            return out;
        } catch (RuntimeException e) {
            return List.of();
        }
    }

    // --- message text

    /** The message without Lumora's own timestamp and "(x3)". */
    public static String clean(String text) {
        String t = text == null ? "" : text.strip();
        t = STAMP.matcher(t).replaceFirst("");
        return STACKED.matcher(t).replaceFirst("");
    }

    /**
     * Who wrote a message: the name a server put in a shift-click insertion or in a /msg suggestion, Minecraft's
     * "&lt;Name&gt;", a player of the tab list in front of the first ":" / "»" / "&gt;", or a name in front of such
     * a separator.
     *
     * @return the name, or null if no sender can be found
     */
    public static String sender(String text, List<String> insertions, List<String> commands, Collection<String> online) {
        String t = clean(text);
        for (String s : insertions) {
            String n = s == null ? "" : s.strip();
            if (NAME.matcher(n).matches() && indexOfWord(t, n) >= 0) {
                return n;
            }
        }
        for (String c : commands) {
            Matcher m = COMMAND.matcher(c == null ? "" : c.strip());
            if (m.find()) {
                return m.group(1);
            }
        }
        Matcher v = VANILLA.matcher(t);
        if (v.find()) {
            return v.group(1);
        }
        int head = separator(t);
        String inHead = null;
        int inHeadAt = Integer.MAX_VALUE;
        String anywhere = null;
        int anywhereAt = Integer.MAX_VALUE;
        for (String n : online) {
            if (n == null || n.isEmpty()) {
                continue;
            }
            int i = indexOfWord(t, n);
            if (i < 0) {
                continue;
            }
            if (head >= 0 && i < head && (i < inHeadAt || i == inHeadAt && n.length() > inHead.length())) {
                inHead = n;
                inHeadAt = i;
            }
            if (i < anywhereAt || i == anywhereAt && n.length() > anywhere.length()) {
                anywhere = n;
                anywhereAt = i;
            }
        }
        if (inHead != null) {
            return inHead;
        }
        Matcher p = PREFIXED.matcher(t);
        if (p.find()) {
            return p.group(1);
        }
        return anywhere;
    }

    /** Links of a message: those of its click events first, then web addresses in the text (at most 3). */
    public static List<String> links(String text, List<String> clickLinks) {
        Set<String> out = new LinkedHashSet<>();
        for (String l : clickLinks) {
            if (l != null && !l.isBlank()) {
                out.add(l.strip());
            }
        }
        Matcher m = URL.matcher(text == null ? "" : text);
        while (m.find()) {
            String u = m.group().replaceAll("[.,;:!?)\\]}'\"]+$", "");
            if (out.stream().noneMatch(l -> l.contains(u))) {
                out.add(u);
            }
        }
        return out.stream().limit(3).toList();
    }

    private static int separator(String t) {
        int best = -1;
        for (String s : new String[] {":", "»", ">", "|", "->"}) {
            int i = t.indexOf(s);
            if (i > 0 && (best < 0 || i < best)) {
                best = i;
            }
        }
        return best;
    }

    /** Index of {@code word} in {@code text} as a whole name (case-insensitive), -1 if it is not there. */
    public static int indexOfWord(String text, String word) {
        String t = text.toLowerCase(Locale.ROOT);
        String w = word.toLowerCase(Locale.ROOT);
        int from = 0;
        while (true) {
            int i = t.indexOf(w, from);
            if (i < 0) {
                return -1;
            }
            int end = i + w.length();
            boolean before = i == 0 || !nameChar(t.charAt(i - 1));
            boolean after = end >= t.length() || !nameChar(t.charAt(end));
            if (before && after) {
                return i;
            }
            from = i + 1;
        }
    }

    private static boolean nameChar(char c) {
        return c == '_' || c >= '0' && c <= '9' || c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z';
    }
}
