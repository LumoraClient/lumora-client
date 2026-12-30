package dev.lumora.core.extras;

import java.util.List;

/**
 * Game details for the built-in Lumora modules (potion HUD, item counter, combo counter, fullbright, toggle sprint),
 * supplied once per Minecraft version (client/mc&lt;version&gt;/api/McExtras). Everything is read on the client thread;
 * {@link #NONE} is used where a version adapter does not provide something.
 */
public interface GameExtras {
    /**
     * An active status effect: translated name, amplifier (0 = level I), remaining ticks (-1 = infinite), whether it
     * comes from a beacon or conduit ({@code ambient}) and its picture (null if the version has none).
     */
    record Effect(String name, int amplifier, int durationTicks, boolean beneficial, boolean ambient, EffectIcon icon) {
        public Effect(String name, int amplifier, int durationTicks, boolean beneficial) {
            this(name, amplifier, durationTicks, beneficial, false, null);
        }
    }

    /** The picture of a status effect: a texture and the square region in it (18x18 in Minecraft's files). */
    record EffectIcon(dev.lumora.api.render.TextureRef texture, int u, int v, int size, int textureWidth, int textureHeight) {
        private static final java.util.regex.Pattern ID = java.util.regex.Pattern.compile("([a-z0-9_.-]+):([a-z0-9_./-]+)");

        /** 1.13 to 1.21.11: {@code textures/mob_effect/<name>.png}; null for an invalid id. */
        public static EffectIcon file(String id) {
            java.util.regex.Matcher m = id == null ? null : ID.matcher(id);
            return m == null || !m.matches() || m.group(2).contains("..") ? null
                    : new EffectIcon(new dev.lumora.api.render.TextureRef(m.group(1), "textures/mob_effect/" + m.group(2) + ".png"),
                    0, 0, 18, 18, 18);
        }

        /** 26.x: the same picture from Minecraft's GUI sprite atlas ({@code mob_effect/<name>}); null for an invalid id. */
        public static EffectIcon sprite(String id) {
            java.util.regex.Matcher m = id == null ? null : ID.matcher(id);
            return m == null || !m.matches() || m.group(2).contains("..") ? null
                    : new EffectIcon(new dev.lumora.api.render.TextureRef(m.group(1), "textures/gui/sprites/mob_effect/" + m.group(2) + ".png"),
                    0, 0, 18, 18, 18);
        }

        /** 1.8.9 and 1.12.2: icon number in {@code textures/gui/container/inventory.png} (8 per row from y 198). */
        public static EffectIcon legacy(int index) {
            return index < 0 || index > 31 ? null : new EffectIcon(new dev.lumora.api.render.TextureRef("minecraft",
                    "textures/gui/container/inventory.png"), index % 8 * 18, 198 + index / 8 * 18, 18, 256, 256);
        }
    }

    List<Effect> effects();

    /**
     * The held item as Minecraft names it above the hotbar: registry id, shown name, rarity (0 common, 1 uncommon,
     * 2 rare, 3 epic: the colour of the name), whether it was renamed (italic), its enchantments and the hotbar slot.
     */
    record HeldItem(String id, String name, int rarity, boolean customName, List<Enchant> enchantments, int slot) {
    }

    /** One enchantment with level as Minecraft writes it ("Sharpness V"); curses are shown red. */
    record Enchant(String name, boolean curse) {
    }

    /** The item in the main hand, null when the hand is empty or the version cannot tell. */
    default HeldItem heldItem() {
        return null;
    }

    /** The picture of an effect by registry id ({@code minecraft:speed}), for the sample in menus; null if unknown. */
    default EffectIcon effectIcon(String id) {
        return null;
    }

    /** Number of items with this id (e.g. "minecraft:arrow") in the player's whole inventory, offhand included. */
    int count(String itemId);

    /** Registry id of the main-hand item, "" when empty. */
    String heldItemId();

    /** Display name of the main-hand item, "" when empty. */
    String heldItemName();

    /** World time in ticks (day = time / 24000), -1 without a world. */
    long dayTime();

    /** Names of the resource packs the player selected (without vanilla, Fabric and mod resources). */
    List<String> resourcePacks();

    /** Network id of the entity under the crosshair, -1 if none. */
    int targetEntityId();

    /** hurtTime of an entity in the client world (10 right after a hit, then counting down), -1 if unknown. */
    int hurtTime(int entityId);

    /** hurtTime of the local player, 0 without a player. */
    int ownHurtTime();

    /** Current brightness option (vanilla 0..1). */
    double gamma();

    /** Sets the brightness, also above vanilla's range (fullbright). */
    void setGamma(double value);

    /** GLFW key of the vanilla sprint binding, -1 when it is a mouse button or unbound. */
    int sprintKey();

    /** GLFW key of the vanilla sneak binding, -1 when it is a mouse button or unbound. */
    int sneakKey();

    /** Holds the vanilla sprint key down (toggle sprint) or releases it. */
    void holdSprint(boolean down);

    /** Holds the vanilla sneak key down (toggle sneak) or releases it. */
    void holdSneak(boolean down);

    /**
     * Fly momentum (toggle sprint): while the own player flies and no movement key (forward, back, left, right) is held,
     * the horizontal speed is multiplied by {@code keep} (0..1) once per tick, on top of Minecraft's own slowing down.
     */
    default void flyMomentum(float keep) {
    }

    /** Position of the block under the crosshair packed as x/y/z (any unique long), {@link Long#MIN_VALUE} if none. */
    default long targetBlockPos() {
        return Long.MIN_VALUE;
    }

    /** Display name of the block under the crosshair, "" if none. */
    default String targetBlockName() {
        return "";
    }

    /** Registry id of the block under the crosshair ("minecraft:stone"), "" if none. */
    default String targetBlockId() {
        return "";
    }

    /** An item on cooldown (ender pearl, chorus fruit, wind charge, shield after an axe hit …): id, name, remaining 0..1. */
    record Cooldown(String itemId, String name, float remaining) {
    }

    /**
     * Progress shown by the attack indicator. {@code attack}: attack strength 0..1, -1 without attack cooldown (1.8.9);
     * {@code target}: a living entity is under the crosshair; {@code use}: what the used item does ("bow", "crossbow",
     * "spear", "eat", "drink") or ""; {@code useProgress} 0..1; {@code breaking}: block breaking 0..1 or -1;
     * {@code sleep}: falling asleep 0..1 or -1; {@code vanillaMode}: Minecraft's own attack indicator option (0 off,
     * 1 crosshair, 2 hotbar); {@code firstPerson}: the crosshair is shown (first person camera).
     */
    record Progress(float attack, boolean target, boolean firstPerson, List<Cooldown> cooldowns, String use,
                    float useProgress, float breaking, float sleep, int vanillaMode) {
        public static final Progress NONE = new Progress(-1, false, true, List.of(), "", 0, -1, -1, 1);
    }

    /** Attack strength, cooldowns and use progress of the own player ({@link Progress#NONE} without a player). */
    default Progress progress(float partialTick) {
        return Progress.NONE;
    }

    /**
     * Plays a short UI sound: "ready" (attack ready), "cooldown" (an item cooldown ended) or "mention" (the own name in
     * the chat); volume 0..1.
     */
    default void playSound(String kind, float volume) {
    }

    /**
     * What the hotbar and the status bars show (module "Hotbar & Leisten").
     *
     * @param present    a player exists
     * @param survival   health, armor, food, air and experience are shown (not in creative or spectator)
     * @param spectator  spectator mode (no hotbar)
     * @param hearts     heart type: "normal", "poisoned", "withered" or "frozen"
     * @param hunger     the hunger effect is active (greenish food icons)
     * @param underwater the eyes are in water (air bubbles shown)
     * @param selected   selected hotbar slot 0..8
     */
    record Status(boolean present, boolean survival, boolean spectator, float health, float maxHealth, float absorption,
                  int armor, int food, int air, int maxAir, boolean underwater, int xpLevel, float xpProgress,
                  boolean hardcore, String hearts, boolean hunger, int selected) {
        public static final Status NONE = new Status(false, false, false, 0, 20, 0, 0, 0, 300, 300, false, 0, 0, false,
                "normal", false, 0);
    }

    /** Values for the hotbar and status bars ({@link Status#NONE} without a player). */
    default Status status() {
        return Status.NONE;
    }

    /**
     * Draws the item of a slot at (x, y) as Minecraft's hotbar does (item, count, durability bar).
     *
     * @param slot 0..8 hotbar, 9 offhand, 10..36 the three rows of the main inventory (inventory index 9..35, row by row)
     */
    default void drawSlot(dev.lumora.api.render.HudGraphics g, int slot, int x, int y) {
    }

    /** Registry id of the item in a slot (0..8 hotbar, 9 offhand), "" if empty. */
    default String slotItem(int slot) {
        return "";
    }

    /**
     * One piece of the player's equipment (module "Armor HUD").
     *
     * @param present       something is in the slot
     * @param durability    durability left, 0 if the item has none
     * @param maxDurability maximum durability, 0 if the item has none (blocks, food …)
     * @param count         stack size
     */
    record Equipment(boolean present, int durability, int maxDurability, int count) {
        public static final Equipment NONE = new Equipment(false, 0, 0, 0);

        public boolean damageable() {
            return maxDurability > 0;
        }
    }

    /**
     * What the player wears or holds ({@link Equipment#NONE} if empty or without a player).
     *
     * @param piece 0 helmet, 1 chestplate, 2 leggings, 3 boots, 4 item in the main hand
     */
    default Equipment equipment(int piece) {
        return Equipment.NONE;
    }

    /**
     * Draws the item of a piece (16 x 16, no count or durability bar) at (x, y).
     *
     * @param sample draw the diamond piece (diamond sword for the main hand) instead of the player's own, for previews
     */
    default void drawEquipment(dev.lumora.api.render.HudGraphics g, int piece, boolean sample, int x, int y) {
    }

    /**
     * Where Minecraft's chat window is (module "Chat"), in GUI pixels.
     *
     * @param left      left edge of the chat background
     * @param right     right edge of the chat background
     * @param bottom    lower edge of the newest line
     * @param rowHeight height of one chat line on screen (line height times chat scale)
     * @param rows      lines that fit in the window (open or closed, whichever is shown)
     * @param scroll    lines scrolled up
     * @param lines     wrapped lines in the chat (index 0 is the newest)
     * @param width     Minecraft's chat width (as returned by its getWidth)
     * @param height    Minecraft's chat height (as returned by its getHeight)
     * @param scale     chat scale
     */
    record ChatView(int left, int right, int bottom, double rowHeight, int rows, int scroll, int lines, int width,
                    int height, double scale, int guiWidth, int guiHeight) {
        public int top() {
            return (int) Math.floor(bottom - rows * rowHeight);
        }
    }

    /**
     * One chat message (all its wrapped lines).
     *
     * @param text       plain text (with Lumora's own timestamp, if any)
     * @param insertions shift-click insertions of the message parts (servers put the sender's name there)
     * @param commands   commands of its click events (e.g. "/msg Name ")
     * @param links      URLs of its click events
     * @param firstLine  index of its lowest (newest) wrapped line
     * @param lastLine   index of its highest wrapped line
     * @param component  Minecraft's message object itself, null if unknown
     */
    record ChatMessage(String text, List<String> insertions, List<String> commands, List<String> links, int firstLine,
                       int lastLine, Object component) {
        public ChatMessage(String text, List<String> insertions, List<String> commands, List<String> links, int firstLine, int lastLine) {
            this(text, insertions, commands, links, firstLine, lastLine, null);
        }
    }

    /** Chat window position and size; null if there is no chat (module "Chat"). */
    default ChatView chatView() {
        return null;
    }

    /** The message a wrapped chat line belongs to (0 = newest line); null if there is none. */
    default ChatMessage chatMessage(int line) {
        return null;
    }

    /** The wrapped chat line itself (0 = newest) for {@link dev.lumora.core.chat.windows.ChatText#styleAt}; null if there is none. */
    default Object chatLine(int line) {
        return null;
    }

    /**
     * Replaces everything in Minecraft's own chat list by {@code messages} (oldest first) without Lumora's hooks seeing
     * them as new.
     *
     * @param ages how long ago each came in, in ticks: the closed chat only shows those of the last seconds
     */
    default void setChat(List<Object> messages, int[] ages) {
    }

    /**
     * Minecraft's tick for each of these ages (oldest first): never later than {@code now} and no tick twice, because the
     * wrapped lines of two messages are told apart by it.
     */
    static int[] times(int now, int[] ages) {
        int[] out = new int[ages.length];
        int next = now;
        for (int i = ages.length - 1; i >= 0; i--) {
            out[i] = Math.min(next, now - Math.max(0, ages[i]));
            next = out[i] - 1;
        }
        return out;
    }

    /** Longest chat text this version lets the player type (Minecraft's own limit). */
    default int chatInputLength() {
        return 256;
    }

    /**
     * Longest command (with the slash) that reaches the server the player is on; servers disconnect players who send
     * more. Singleplayer has no such limit.
     */
    default int commandLength() {
        return chatInputLength();
    }

    /** Lets the open chat's text field take up to {@code max} characters; called every frame. */
    default void setChatInputLimit(int max) {
    }

    /**
     * Sends what is typed in the open chat like the Enter key (also into the list of sent messages), then empties the
     * field and leaves the chat open; false without an open chat.
     */
    default boolean submitChat() {
        return false;
    }

    /** A name for the open singleplayer world that stays the same (its folder), "" if there is none. */
    default String worldId() {
        return "";
    }

    /** Chat text, heads and options for Lumora's chat windows; null if this version has none (Minecraft's chat stays). */
    default dev.lumora.core.chat.windows.ChatText chatText() {
        return null;
    }

    /** Wraps the chat lines again (after the chat width changed). */
    default void refreshChat() {
    }

    /** The open chat's input field: its text and the cursor position (0 .. text length). */
    record ChatInput(String text, int cursor) {
    }

    /** Text and cursor of the open chat's input (Lumora API 1.9, emoji chat), or null without an open chat. */
    default ChatInput chatInput() {
        return null;
    }

    /** Sets text and cursor of the open chat's input (no-op without an open chat). */
    default void setChatInput(String text, int cursor) {
        setChatInput(text);
    }

    /** Width of the open chat's text field in GUI pixels (room for the chat input buttons at its right end). */
    default void setChatInputWidth(int width) {
    }

    /** Size of the GUI in GUI pixels (width, height) after the GUI scale, or null if unknown. */
    default int[] guiSize() {
        return null;
    }

    /** Replaces the text in the open chat's input field. */
    default void setChatInput(String text) {
    }

    /** Middle mouse button (the mouse wheel) held: opens the player menu. */
    default boolean mouseMiddleDown() {
        return false;
    }

    /** Where the mouse points and which of its buttons are down, as one number that changes with either; 0 if unknown. */
    default long pointer() {
        return 0;
    }

    /** {@link #pointer()} from a position in the window; {@code buttons}: one bit per button. */
    static long pointer(double x, double y, int buttons) {
        return (long) x << 36 ^ ((long) y & 0xFFFFFFF) << 8 ^ buttons & 0xFF;
    }

    /** Own operator level on the current server or world, 0 to 4 (0 if the version does not tell). */
    default int permissionLevel() {
        return 0;
    }

    /** Opens the chat with {@code text} in the input field ("Privat schreiben" in the player menu). */
    default void openChat(String text) {
    }

    /**
     * Sends {@code command} (without the slash) to the server as if typed into the chat ("In Party einladen" in the
     * player menu); false if not connected to a world.
     */
    default boolean sendCommand(String command) {
        return false;
    }

    /** Sends {@code message} (no command) as if typed into the chat (AutoText); false if not connected to a world. */
    default boolean sendChat(String message) {
        return false;
    }

    /** Ping of {@code player} in the tab list of the server in milliseconds, -1 if unknown. */
    default int latency(java.util.UUID player) {
        return -1;
    }

    /** Left mouse button held (dragging the chat edges). */
    default boolean mouseLeftDown() {
        return false;
    }

    /** Camera perspective of the game options: 0 first person, 1 third person behind, 2 third person in front, -1 unknown. */
    default int perspective() {
        return -1;
    }

    /** Sets the camera perspective of the game options (0, 1 or 2 as in {@link #perspective()}). */
    default void setPerspective(int perspective) {
    }

    /**
     * Module "Cosmetics & Emotes": draws the own player into the rectangle (GUI coordinates of {@code g}) as the
     * inventory does, turned by {@code yaw}/{@code pitch} degrees and scaled by {@code zoom} (1 = fits the height),
     * marked as the local preview so the cosmetics hooks use the preview selection and emote. Returns {@code false}
     * outside a world or on versions without it (then the menu shows a hint instead).
     */
    default boolean drawPlayerPreview(dev.lumora.api.render.HudGraphics g, int x, int y, int width, int height,
                                      float yaw, float pitch, float zoom) {
        return false;
    }

    /**
     * Plays a Minecraft sound at the own player for this client only (sound keyframes of emotes), e.g.
     * {@code "minecraft:entity.player.attack.weak"}; a name without namespace is a Lumora name ({@code "clap"}) that
     * the version maps to a fitting vanilla sound. Unknown names are ignored.
     */
    default void playSoundEvent(String sound, float volume) {
    }

    /**
     * One particle at {@code x, y, z} for this client only (particle keyframes of emotes), e.g. {@code "minecraft:heart"}.
     * Unknown names and particles that need more than a name (blocks, colours) are ignored.
     */
    default void spawnParticle(String particle, double x, double y, double z) {
    }

    /** Yaw and pitch of the own player in degrees, or null outside a world. */
    default float[] playerRotation() {
        return null;
    }

    /** World access of the module "Light Block Overlay" (spawnable blocks and their light), or null if not supported. */
    default dev.lumora.core.extras.light.LightProbe lightProbe() {
        return null;
    }

    /** Packs a block position into one long (26 bits x/z, 12 bits y), like Minecraft's BlockPos#asLong. */
    static long pack(int x, int y, int z) {
        return ((long) (x & 0x3FFFFFF) << 38) | ((long) (z & 0x3FFFFFF) << 12) | (y & 0xFFF);
    }

    GameExtras NONE = new GameExtras() {
        @Override
        public List<Effect> effects() {
            return List.of();
        }

        @Override
        public int count(String itemId) {
            return 0;
        }

        @Override
        public String heldItemId() {
            return "";
        }

        @Override
        public String heldItemName() {
            return "";
        }

        @Override
        public long dayTime() {
            return -1;
        }

        @Override
        public List<String> resourcePacks() {
            return List.of();
        }

        @Override
        public int targetEntityId() {
            return -1;
        }

        @Override
        public int hurtTime(int entityId) {
            return -1;
        }

        @Override
        public int ownHurtTime() {
            return 0;
        }

        @Override
        public double gamma() {
            return 0.5;
        }

        @Override
        public void setGamma(double value) {
        }

        @Override
        public int sprintKey() {
            return -1;
        }

        @Override
        public int sneakKey() {
            return -1;
        }

        @Override
        public void holdSprint(boolean down) {
        }

        @Override
        public void holdSneak(boolean down) {
        }
    };
}
