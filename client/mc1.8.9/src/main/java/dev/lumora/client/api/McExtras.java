package dev.lumora.client.api;

import dev.lumora.client.compat.Keys;
import dev.lumora.core.extras.GameExtras;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.resource.ResourcePackLoader;
import net.minecraft.client.resource.language.I18n;
import net.minecraft.entity.Entity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.effect.StatusEffect;
import net.minecraft.entity.effect.StatusEffectInstance;
import net.minecraft.entity.player.ClientPlayerEntity;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;

import java.util.ArrayList;
import java.util.List;

/** {@link GameExtras} for Minecraft 1.8.9 (Legacy Fabric, Yarn names, LWJGL 2 key codes). */
final class McExtras implements GameExtras {
    private static MinecraftClient mc() {
        return MinecraftClient.getInstance();
    }

    @Override
    public List<Effect> effects() {
        ClientPlayerEntity p = mc().player;
        List<Effect> out = new ArrayList<>();
        if (p == null) {
            return out;
        }
        for (StatusEffectInstance e : p.getStatusEffectInstances()) {
            int id = e.getEffectId();
            StatusEffect effect = id >= 0 && id < StatusEffect.STATUS_EFFECTS.length ? StatusEffect.STATUS_EFFECTS[id] : null;
            if (effect == null) {
                continue;
            }
            out.add(new Effect(I18n.translate(effect.getTranslationKey()), e.getAmplifier(), e.getDuration(), !effect.isNegative(),
                    e.isAmbient(), effect.hasIcon() ? EffectIcon.legacy(effect.getIconLevel()) : null));
        }
        return out;
    }

    @Override
    public EffectIcon effectIcon(String id) {
        // icon numbers in inventory.png, only for the menu sample
        return switch (id) {
            case "minecraft:speed" -> EffectIcon.legacy(0);
            case "minecraft:fire_resistance" -> EffectIcon.legacy(15);
            default -> null;
        };
    }

    private static String id(ItemStack s) {
        Object key = Item.REGISTRY.getIdentifier(s.getItem());
        return key == null ? "" : key.toString();
    }

    @Override
    public int count(String itemId) {
        ClientPlayerEntity p = mc().player;
        if (p == null || itemId.isEmpty()) {
            return 0;
        }
        int n = 0;
        for (int i = 0; i < p.inventory.getInvSize(); i++) {
            ItemStack s = p.inventory.getInvStack(i);
            if (s != null && s.getItem() != null && id(s).equals(itemId)) {
                n += s.count;
            }
        }
        return n;
    }

    @Override
    public String heldItemId() {
        ClientPlayerEntity p = mc().player;
        ItemStack s = p == null ? null : p.inventory.getMainHandStack();
        return s == null || s.getItem() == null ? "" : id(s);
    }

    @Override
    public String heldItemName() {
        ClientPlayerEntity p = mc().player;
        ItemStack s = p == null ? null : p.inventory.getMainHandStack();
        return s == null || s.getItem() == null ? "" : s.getCustomName();
    }

    @Override
    public HeldItem heldItem() {
        ClientPlayerEntity p = mc().player;
        net.minecraft.item.ItemStack s = p == null ? null : p.inventory.getMainHandStack();
        if (s == null || s.getItem() == null) {
            return null;
        }
        List<Enchant> en = new ArrayList<>();
        for (java.util.Map.Entry<Integer, Integer> e : net.minecraft.enchantment.EnchantmentHelper.get(s).entrySet()) {
            net.minecraft.enchantment.Enchantment ench = net.minecraft.enchantment.Enchantment.byRawId(e.getKey());
            if (ench != null && en.size() < 16) {
                en.add(new Enchant(ench.getTranslatedName(e.getValue()), false));
            }
        }
        return new HeldItem(heldItemId(), s.getCustomName(), s.getRarity().ordinal(), s.hasCustomName(), List.copyOf(en),
                p.inventory.selectedSlot);
    }

    @Override
    public long dayTime() {
        return mc().world == null ? -1 : mc().world.getTimeOfDay();
    }

    @Override
    public List<String> resourcePacks() {
        List<String> out = new ArrayList<>();
        for (ResourcePackLoader.Entry e : mc().getResourcePackLoader().getSelectedResourcePacks()) {
            out.add(e.getName());
        }
        return out;
    }

    @Override
    public int targetEntityId() {
        Entity e = mc().targetedEntity;
        return e == null ? -1 : e.getEntityId();
    }

    @Override
    public int hurtTime(int entityId) {
        if (mc().world == null) {
            return -1;
        }
        Entity e = mc().world.getEntityById(entityId);
        return e instanceof LivingEntity le ? le.hurtTime : -1;
    }

    @Override
    public int ownHurtTime() {
        return mc().player == null ? 0 : mc().player.hurtTime;
    }

    @Override
    public double gamma() {
        return mc().options.gamma;
    }

    @Override
    public void setGamma(double value) {
        mc().options.gamma = (float) value; // plain field: values above the slider work
    }

    /** GLFW code of a binding; mouse buttons (negative LWJGL codes) and unbound keys are -1. */
    private static int key(KeyBinding k) {
        int code = k.getCode();
        if (code <= 0) {
            return -1;
        }
        int glfw = Keys.toGlfw(code);
        return glfw <= 0 ? -1 : glfw;
    }

    @Override
    public int sprintKey() {
        return key(mc().options.sprintKey);
    }

    @Override
    public int sneakKey() {
        return key(mc().options.sneakKey);
    }

    @Override
    public void holdSprint(boolean down) {
        KeyBinding.setKeyPressed(mc().options.sprintKey.getCode(), down);
    }

    @Override
    public void holdSneak(boolean down) {
        KeyBinding.setKeyPressed(mc().options.sneakKey.getCode(), down);
    }

    @Override
    public void flyMomentum(float keep) {
        ClientPlayerEntity p = mc().player;
        if (p == null || !p.abilities.flying) {
            return;
        }
        var o = mc().options;
        if (o.forwardKey.isPressed() || o.backKey.isPressed() || o.leftKey.isPressed() || o.rightKey.isPressed()) {
            return;
        }
        p.velocityX *= keep;
        p.velocityZ *= keep;
    }
    private net.minecraft.util.math.BlockPos targetPos() {
        net.minecraft.util.hit.BlockHitResult r = mc().result;
        return mc().world != null && r != null && r.type == net.minecraft.util.hit.BlockHitResult.Type.BLOCK ? r.getBlockPos() : null;
    }

    @Override
    public long targetBlockPos() {
        net.minecraft.util.math.BlockPos p = targetPos();
        return p == null ? Long.MIN_VALUE : GameExtras.pack(p.getX(), p.getY(), p.getZ());
    }

    @Override
    public String targetBlockName() {
        net.minecraft.util.math.BlockPos p = targetPos();
        return p == null ? "" : mc().world.getBlockState(p).getBlock().getTranslatedName();
    }

    @Override
    public String targetBlockId() {
        net.minecraft.util.math.BlockPos p = targetPos();
        if (p == null) {
            return "";
        }
        Object id = net.minecraft.block.Block.REGISTRY.getIdentifier(mc().world.getBlockState(p).getBlock());
        return id == null ? "" : id.toString();
    }

    @Override
    public Progress progress(float partialTick) {
        MinecraftClient mc = mc();
        ClientPlayerEntity p = mc.player;
        if (p == null) {
            return Progress.NONE;
        }
        // 1.8.9 has no attack cooldown and no item cooldowns
        boolean target = mc.targetedEntity instanceof LivingEntity le && le.isAlive();
        String use = "";
        float useProgress = 0;
        ItemStack s = p.getUsedItem();
        if (p.isUsingItem() && s != null) {
            int ticks = s.getMaxUseTime() - p.getItemUseTicks();
            String anim = s.getUseAction().name().toLowerCase(java.util.Locale.ROOT);
            if (anim.equals("bow")) {
                float f = ticks / 20f;
                use = "bow";
                useProgress = Math.min(1f, (f * f + f * 2) / 3);
            } else if (anim.equals("eat") || anim.equals("drink")) {
                use = anim;
                useProgress = ticks / (float) Math.max(1, s.getMaxUseTime());
            }
        }
        float breaking = mc.interactionManager != null && mc.interactionManager.isBreakingBlock()
                ? ((dev.lumora.client.mixin.BreakingProgressAccessor) mc.interactionManager).lumora$breakingProgress() : -1;
        float sleep = p.isSleeping() ? Math.min(1f, p.getSleepTimer() / 100f) : -1;
        return new Progress(-1, target, mc.options.perspective == 0, java.util.List.of(), use, useProgress, breaking, sleep, 1);
    }

    @Override
    public void playSound(String kind, float volume) {
        if ("mention".equals(kind)) {
            mc().getSoundManager().play(net.minecraft.client.sound.PositionedSoundInstance.master(new net.minecraft.util.Identifier("note.pling"), 1.5f));
            return;
        }
        MinecraftClient.getInstance().getSoundManager().play(net.minecraft.client.sound.PositionedSoundInstance.master(
                new net.minecraft.util.Identifier("ready".equals(kind) ? "random.orb" : "random.successful_hit"),
                "ready".equals(kind) ? 1.6f : 1.2f));
    }

    @Override
    public Status status() {
        ClientPlayerEntity p = mc().player;
        if (p == null || mc().interactionManager == null || mc().world == null) {
            return Status.NONE;
        }
        String hearts = p.hasStatusEffect(StatusEffect.POISON) ? "poisoned" : p.hasStatusEffect(StatusEffect.WITHER) ? "withered" : "normal";
        return new Status(true, mc().interactionManager.hasStatusBars(), p.isSpectator(), p.getHealth(), p.getMaxHealth(),
                p.getAbsorption(), p.getArmorProtectionValue(), p.getHungerManager().getFoodLevel(), p.getAir(), 300,
                p.isSubmergedIn(net.minecraft.block.material.Material.WATER), p.experienceLevel, p.experienceProgress,
                mc().world.getLevelProperties().isHardcore(), hearts, p.hasStatusEffect(StatusEffect.HUNGER),
                p.inventory.selectedSlot);
    }

    /** Hotbar slot 0..8 or the offhand (9, none before 1.9); null or empty if nothing is there. */
    private static ItemStack slotStack(ClientPlayerEntity p, int slot) {
        return slot == 9 ? null : p.inventory.getInvStack(slot >= 10 ? slot - 1 : slot);
    }

    @Override
    public String slotItem(int slot) {
        ClientPlayerEntity p = mc().player;
        if (p == null || slot < 0 || slot > 9) {
            return "";
        }
        ItemStack s = slotStack(p, slot);
        return s == null ? "" : id(s);
    }

    @Override
    public void drawSlot(dev.lumora.api.render.HudGraphics g, int slot, int x, int y) {
        ClientPlayerEntity p = mc().player;
        if (p == null || slot < 0 || slot > 36) {
            return;
        }
        ItemStack s = slotStack(p, slot);
        if (s == null) {
            return;
        }
        dev.lumora.client.compat.GuiGraphics n = g.unwrap(dev.lumora.client.compat.GuiGraphics.class).orElse(null);
        if (n != null) {
            n.renderItem(s, x, y);
            n.renderItemDecorations(s, x, y);
        }
    }

    // --- armor HUD (module "Armor HUD")

    /** 0 helmet, 1 chestplate, 2 leggings, 3 boots, 4 main hand. */
    private static ItemStack equipmentStack(ClientPlayerEntity p, int piece) {
        // 1.8.9 armor slots: 0 boots .. 3 helmet
        return piece == 4 ? p.getMainHandStack() : p.getArmorSlot(3 - piece);
    }

    private static ItemStack sampleStack(int piece) {
        switch (piece) {
            case 0: return new ItemStack(net.minecraft.item.Items.DIAMOND_HELMET);
            case 1: return new ItemStack(net.minecraft.item.Items.DIAMOND_CHESTPLATE);
            case 2: return new ItemStack(net.minecraft.item.Items.DIAMOND_LEGGINGS);
            case 3: return new ItemStack(net.minecraft.item.Items.DIAMOND_BOOTS);
            default: return new ItemStack(net.minecraft.item.Items.DIAMOND_SWORD);
        }
    }

    @Override
    public Equipment equipment(int piece) {
        ClientPlayerEntity p = mc().player;
        if (p == null || piece < 0 || piece > 4) {
            return Equipment.NONE;
        }
        ItemStack s = equipmentStack(p, piece);
        if (!(s != null)) {
            return Equipment.NONE;
        }
        boolean damageable = s.isDamageable() && s.getMaxDamage() > 0;
        return new Equipment(true, damageable ? s.getMaxDamage() - s.getDamage() : 0, damageable ? s.getMaxDamage() : 0, s.count);
    }

    @Override
    public void drawEquipment(dev.lumora.api.render.HudGraphics g, int piece, boolean sample, int x, int y) {
        if (piece < 0 || piece > 4) {
            return;
        }
        ClientPlayerEntity p = mc().player;
        ItemStack s = sample || p == null ? sampleStack(piece) : equipmentStack(p, piece);
        if (!(s != null)) {
            return;
        }
        dev.lumora.client.compat.GuiGraphics n = g.unwrap(dev.lumora.client.compat.GuiGraphics.class).orElse(null);
        if (n != null) {
            n.renderItem(s, x, y);
        }
    }

    // --- chat (module "Chat")

    private static net.minecraft.client.gui.hud.ChatHud chat() {
        return mc().inGameHud == null ? null : mc().inGameHud.getChatHud();
    }

    @Override
    public dev.lumora.core.chat.windows.ChatText chatText() {
        return McChatText.INSTANCE;
    }

    @Override
    public ChatView chatView() {
        net.minecraft.client.gui.hud.ChatHud chat = chat();
        if (chat == null) {
            return null;
        }
        dev.lumora.client.mixin.ChatHudAccessor a = (dev.lumora.client.mixin.ChatHudAccessor) chat;
        double scale = chat.getChatScale();
        int width = chat.getWidth();
        net.minecraft.client.util.Window w = new net.minecraft.client.util.Window(mc());
        int gw = w.getWidth();
        int gh = w.getHeight();
        int left = (int) Math.floor(2 - 2 * scale);
        int right = (int) Math.ceil(2 + (Math.ceil(width / scale) + 4) * scale);
        return new ChatView(left, right, gh - 28, 9 * scale, chat.getVisibleLineCount(), a.lumora$scroll(),
                a.lumora$visible().size(), width, chat.getHeight(), scale, gw, gh);
    }

    @Override
    public ChatMessage chatMessage(int line) {
        net.minecraft.client.gui.hud.ChatHud chat = chat();
        if (chat == null) {
            return null;
        }
        dev.lumora.client.mixin.ChatHudAccessor a = (dev.lumora.client.mixin.ChatHudAccessor) chat;
        List<net.minecraft.client.gui.hud.ChatHudLine> lines = a.lumora$visible();
        if (line < 0 || line >= lines.size()) {
            return null;
        }
        int time = lines.get(line).getCreationTick();
        int lo = line;
        while (lo > 0 && lines.get(lo - 1).getCreationTick() == time) {
            lo--;
        }
        int hi = line;
        while (hi + 1 < lines.size() && lines.get(hi + 1).getCreationTick() == time) {
            hi++;
        }
        // messages of the same tick: the one that contains the line under the mouse
        String part = letters(lines.get(line).getText());
        net.minecraft.text.Text found = null;
        for (net.minecraft.client.gui.hud.ChatHudLine m : a.lumora$all()) {
            if (m.getCreationTick() == time) {
                if (found == null) {
                    found = m.getText();
                }
                if (letters(m.getText()).contains(part)) {
                    found = m.getText();
                    break;
                }
            }
        }
        if (found == null) {
            return null;
        }
        List<String> insertions = new ArrayList<>();
        List<String> commands = new ArrayList<>();
        List<String> links = new ArrayList<>();
        for (net.minecraft.text.Text part2 : found) {
            net.minecraft.text.Style style = part2.getStyle();
            if (style.getInsertion() != null) {
                insertions.add(style.getInsertion());
            }
            net.minecraft.text.ClickEvent c = style.getClickEvent();
            if (c != null && c.getAction() == net.minecraft.text.ClickEvent.Action.OPEN_URL) {
                links.add(c.getValue());
            } else if (c != null && (c.getAction() == net.minecraft.text.ClickEvent.Action.SUGGEST_COMMAND
                    || c.getAction() == net.minecraft.text.ClickEvent.Action.RUN_COMMAND)) {
                commands.add(c.getValue());
            }
        }
        return new ChatMessage(found.asUnformattedString(), insertions, commands, links, lo, hi, found);
    }

    /** Text without spaces and color codes (wrapped lines have their colors as codes, messages do not). */
    private static String letters(net.minecraft.text.Text text) {
        return net.minecraft.util.Formatting.strip(text.asUnformattedString()).replaceAll("\\s+", "");
    }

    @Override
    public Object chatLine(int line) {
        net.minecraft.client.gui.hud.ChatHud chat = chat();
        List<net.minecraft.client.gui.hud.ChatHudLine> lines = chat == null ? List.of() : ((dev.lumora.client.mixin.ChatHudAccessor) chat).lumora$visible();
        return line < 0 || line >= lines.size() ? null : lines.get(line).getText();
    }

    @Override
    public void setChat(List<Object> messages, int[] ages) {
        net.minecraft.client.gui.hud.ChatHud chat = chat();
        if (chat == null) {
            return;
        }
        List<net.minecraft.client.gui.hud.ChatHudLine> all = ((dev.lumora.client.mixin.ChatHudAccessor) chat).lumora$all();
        all.clear();
        int[] times = GameExtras.times(mc().inGameHud.getTicks(), ages);
        for (int i = messages.size() - 1; i >= 0; i--) {
            all.add(new net.minecraft.client.gui.hud.ChatHudLine(times[i], (net.minecraft.text.Text) messages.get(i), 0));
        }
        chat.reset();
    }

    /** The server reads at most 100 characters and disconnects the player for more; commandLength is the same. */
    @Override
    public int chatInputLength() {
        return 100;
    }

    @Override
    public void setChatInputLimit(int max) {
        if (mc().currentScreen instanceof net.minecraft.client.gui.screen.ChatScreen s) {
            var in = ((dev.lumora.client.mixin.ChatScreenAccessor) s).lumora$input();
            String t = in.getText();
            if (t.length() > max) {
                int cursor = Math.min(max, in.getCursor());
                in.setText(t.substring(0, max)); // setMaxLength would leave the cursor behind the end
                in.setCursor(cursor);
            }
            in.setMaxLength(max);
        }
    }

    @Override
    public boolean submitChat() {
        if (!(mc().currentScreen instanceof net.minecraft.client.gui.screen.ChatScreen s)) {
            return false;
        }
        var a = (dev.lumora.client.mixin.ChatScreenAccessor) s;
        String text = a.lumora$input().getText().trim();
        if (!text.isEmpty()) {
            s.sendMessage(text);
        }
        a.lumora$input().setText("");
        a.lumora$historyPos(chat().getMessageHistory().size());
        a.lumora$foundNames(false);
        a.lumora$waiting(false);
        chat().resetScroll();
        return true;
    }

    @Override
    public String worldId() {
        var server = mc().getServer();
        String folder = server == null ? null : server.getLevelName();
        return folder == null ? "" : folder;
    }

    @Override
    public void refreshChat() {
        net.minecraft.client.gui.hud.ChatHud chat = chat();
        if (chat != null) {
            chat.reset();
        }
    }

    @Override
    public void setChatInput(String text) {
        if (mc().currentScreen instanceof net.minecraft.client.gui.screen.ChatScreen s) {
            ((dev.lumora.client.mixin.ChatScreenAccessor) s).lumora$input().setText(text);
        }
    }

    // --- chat input for Lumora API 1.9 (buttons and panels at the chat input, emoji suggestions)

    @Override
    public ChatInput chatInput() {
        if (mc().currentScreen instanceof net.minecraft.client.gui.screen.ChatScreen s) {
            var in = ((dev.lumora.client.mixin.ChatScreenAccessor) s).lumora$input();
            String t = in.getText();
            return new ChatInput(t, Math.max(0, Math.min(t.length(), in.getCursor())));
        }
        return null;
    }

    @Override
    public void setChatInput(String text, int cursor) {
        if (mc().currentScreen instanceof net.minecraft.client.gui.screen.ChatScreen s) {
            var in = ((dev.lumora.client.mixin.ChatScreenAccessor) s).lumora$input();
            in.setText(text);
            in.setCursor(Math.max(0, Math.min(in.getText().length(), cursor)));
        }
    }

    @Override
    public void setChatInputWidth(int width) {
        if (mc().currentScreen instanceof net.minecraft.client.gui.screen.ChatScreen s) {
            var in = ((dev.lumora.client.mixin.ChatScreenAccessor) s).lumora$input();
            var w = (dev.lumora.client.mixin.TextFieldWidgetAccessor) in;
            if (w.lumora$width() != width) {
                w.lumora$setWidth(width);
                in.setCursor(in.getCursor());
            }
        }
    }

    @Override
    public dev.lumora.core.extras.light.LightProbe lightProbe() {
        return dev.lumora.client.render.LightOverlayProbe.INSTANCE;
    }

    @Override
    public int[] guiSize() {
        var screen = mc().currentScreen;
        return screen == null ? null : new int[]{screen.width, screen.height};
    }

    @Override
    public boolean mouseLeftDown() {
        return org.lwjgl.input.Mouse.isButtonDown(0);
    }

    @Override
    public boolean mouseMiddleDown() {
        return org.lwjgl.input.Mouse.isButtonDown(2);
    }

    @Override
    public long pointer() {
        int buttons = 0;
        for (int i = 0; i < 5; i++) {
            buttons |= org.lwjgl.input.Mouse.isButtonDown(i) ? 1 << i : 0;
        }
        return GameExtras.pointer(org.lwjgl.input.Mouse.getX(), org.lwjgl.input.Mouse.getY(), buttons);
    }

    @Override
    public void openChat(String text) {
        mc().setScreen(new net.minecraft.client.gui.screen.ChatScreen(text));
    }

    @Override
    public boolean sendCommand(String command) {
        ClientPlayerEntity p = mc().player;
        if (p == null) {
            return false;
        }
        p.sendChatMessage("/" + command);
        return true;
    }

    @Override
    public boolean sendChat(String message) {
        ClientPlayerEntity p = mc().player;
        if (p == null) {
            return false;
        }
        p.sendChatMessage(message);
        return true;
    }

    @Override
    public int latency(java.util.UUID player) {
        net.minecraft.client.network.ClientPlayNetworkHandler c = mc().getNetworkHandler();
        net.minecraft.client.network.PlayerListEntry e = c == null ? null : c.getPlayerListEntry(player);
        return e == null ? -1 : e.getLatency();
    }
    // --- camera perspective and player rotation (module "Freelook")

    @Override
    public int perspective() {
        return mc().options.perspective;
    }

    @Override
    public void setPerspective(int perspective) {
        if (perspective >= 0 && perspective <= 2) {
            mc().options.perspective = perspective;
        }
    }

    @Override
    public float[] playerRotation() {
        net.minecraft.entity.Entity p = mc().player;
        return p == null ? null : new float[]{p.yaw, p.pitch};
    }

    // --- module "Cosmetics & Emotes"

    /** The own player as in the inventory (SurvivalInventoryScreen.renderEntity), but turned freely. */
    @Override
    public boolean drawPlayerPreview(dev.lumora.api.render.HudGraphics g, int x, int y, int width, int height,
                                     float yaw, float pitch, float zoom) {
        net.minecraft.client.MinecraftClient mc = net.minecraft.client.MinecraftClient.getInstance();
        net.minecraft.entity.player.ClientPlayerEntity p = mc.player;
        if (p == null || width < 8 || height < 8) {
            return false;
        }
        float size = height * 0.78f / 1.8f * zoom;
        float bodyYaw = p.bodyYaw;
        float playerYaw = p.yaw;
        float playerPitch = p.pitch;
        float prevHead = p.prevHeadYaw;
        float head = p.headYaw;
        g.enableScissor(x, y, x + width, y + height);
        com.mojang.blaze3d.platform.GlStateManager.enableColorMaterial();
        com.mojang.blaze3d.platform.GlStateManager.pushMatrix();
        dev.lumora.client.render.CosmeticsRender.preview = true;
        try {
            com.mojang.blaze3d.platform.GlStateManager.translate(x + width / 2.0F, y + height * 0.89F, 50.0F);
            com.mojang.blaze3d.platform.GlStateManager.scale(-size, size, size);
            com.mojang.blaze3d.platform.GlStateManager.rotate(180.0F, 0.0F, 0.0F, 1.0F);
            com.mojang.blaze3d.platform.GlStateManager.rotate(135.0F, 0.0F, 1.0F, 0.0F);
            net.minecraft.client.render.DiffuseLighting.enableNormally();
            com.mojang.blaze3d.platform.GlStateManager.rotate(-135.0F, 0.0F, 1.0F, 0.0F);
            com.mojang.blaze3d.platform.GlStateManager.rotate(-pitch, 1.0F, 0.0F, 0.0F);
            p.bodyYaw = yaw;
            p.yaw = yaw;
            p.pitch = 0;
            p.headYaw = yaw;
            p.prevHeadYaw = yaw;
            net.minecraft.client.render.entity.EntityRenderDispatcher dispatcher = mc.getEntityRenderManager();
            dispatcher.setYaw(180.0F);
            dispatcher.setRenderShadows(false);
            dispatcher.render(p, 0.0, 0.0, 0.0, 0.0F, 1.0F);
            dispatcher.setRenderShadows(true);
        } finally {
            dev.lumora.client.render.CosmeticsRender.preview = false;
            p.bodyYaw = bodyYaw;
            p.yaw = playerYaw;
            p.pitch = playerPitch;
            p.prevHeadYaw = prevHead;
            p.headYaw = head;
            com.mojang.blaze3d.platform.GlStateManager.popMatrix();
            net.minecraft.client.render.DiffuseLighting.disable();
            com.mojang.blaze3d.platform.GlStateManager.disableRescaleNormal();
            com.mojang.blaze3d.platform.GlStateManager.activeTexture(com.mojang.blaze3d.platform.GLX.lightmapTextureUnit);
            com.mojang.blaze3d.platform.GlStateManager.disableTexture();
            com.mojang.blaze3d.platform.GlStateManager.activeTexture(com.mojang.blaze3d.platform.GLX.textureUnit);
            g.disableScissor();
        }
        return true;
    }

    @Override
    public void spawnParticle(String particle, double x, double y, double z) {
        if (mc().world == null || particle == null) {
            return;
        }
        // today's names, which this version does not know
        net.minecraft.client.particle.ParticleType type = switch (particle.startsWith("minecraft:") ? particle.substring(10) : particle) {
            case "heart" -> net.minecraft.client.particle.ParticleType.HEART;
            case "note" -> net.minecraft.client.particle.ParticleType.NOTE;
            case "crit" -> net.minecraft.client.particle.ParticleType.CRIT;
            case "flame" -> net.minecraft.client.particle.ParticleType.FIRE;
            case "firework" -> net.minecraft.client.particle.ParticleType.FIREWORK_SPARK;
            case "happy_villager" -> net.minecraft.client.particle.ParticleType.HAPPY_VILLAGER;
            case "angry_villager" -> net.minecraft.client.particle.ParticleType.ANGRY_VILLAGER;
            case "cloud" -> net.minecraft.client.particle.ParticleType.CLOUD;
            case "portal" -> net.minecraft.client.particle.ParticleType.NETHER_PORTAL;
            case "explosion" -> net.minecraft.client.particle.ParticleType.LARGE_EXPLOSION;
            case "poof" -> net.minecraft.client.particle.ParticleType.EXPLOSION;
            case "smoke" -> net.minecraft.client.particle.ParticleType.SMOKE;
            default -> null;
        };
        if (type != null) {
            mc().world.addParticle(type, x, y, z, 0, 0, 0);
        }
    }
}
