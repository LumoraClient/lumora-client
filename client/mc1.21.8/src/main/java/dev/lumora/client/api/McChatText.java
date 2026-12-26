package dev.lumora.client.api;

import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import dev.lumora.api.render.HudGraphics;
import dev.lumora.core.chat.ChatPiece;
import dev.lumora.core.chat.text.ClickInfo;
import dev.lumora.core.chat.windows.ChatText;
import dev.lumora.core.extras.GameExtras;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.ChatComponent;
import net.minecraft.client.gui.components.ComponentRenderUtils;
import net.minecraft.client.gui.components.PlayerFaceRenderer;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentSerialization;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import net.minecraft.network.chat.TextColor;
import net.minecraft.resources.RegistryOps;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.world.entity.player.ChatVisiblity;

import java.util.ArrayList;
import java.util.List;

/**
 * Minecraft 1.21.8 for Lumora's chat windows: lines are FormattedCharSequences drawn with GuiGraphics, hover texts
 * and clicks go through Minecraft's own screen code, heads come from the tab list skins.
 */
final class McChatText implements ChatText {
    static final McChatText INSTANCE = new McChatText();

    private static Minecraft mc() {
        return Minecraft.getInstance();
    }

    private static GuiGraphics graphics(HudGraphics g) {
        return ((McHudGraphics) g).graphics();
    }

    @Override
    public List<Object> wrap(Object message, int width) {
        return new ArrayList<>(ComponentRenderUtils.wrapComponents((Component) message, width, mc().font));
    }

    @Override
    public void draw(HudGraphics g, Object line, int x, int y, int color, boolean shadow) {
        if (!dev.lumora.client.render.NameFxText.chat(graphics(g), mc().font, (FormattedCharSequence) line, x, y, color, shadow)) {
            graphics(g).drawString(mc().font, (FormattedCharSequence) line, x, y, color, shadow);
        }
    }

    @Override
    public Object styleAt(Object line, int x) {
        return x < 0 ? null : mc().font.getSplitter().componentStyleAtWidth((FormattedCharSequence) line, x);
    }

    @Override
    public void hover(HudGraphics g, Object style, int mouseX, int mouseY) {
        if (style instanceof Style s && s.getHoverEvent() != null) {
            graphics(g).renderComponentHoverEffect(mc().font, s, mouseX, mouseY);
        }
    }

    @Override
    public boolean click(Object style, boolean shift) {
        // Minecraft's own handling: click events, with shift the insertion
        return style instanceof Style s && mc().screen instanceof ChatScreen screen && screen.handleComponentClicked(s);
    }

    @Override
    public ClickInfo clickInfo(Object style) {
        ClickEvent c = style instanceof Style s ? s.getClickEvent() : null;
        if (c == null) {
            return null;
        }
        String value = c instanceof ClickEvent.OpenUrl u ? u.uri().toString()
                : c instanceof ClickEvent.OpenFile f ? f.path()
                : c instanceof ClickEvent.RunCommand r ? r.command()
                : c instanceof ClickEvent.SuggestCommand s ? s.command()
                : c instanceof ClickEvent.CopyToClipboard t ? t.value() : "";
        return new ClickInfo(ClickInfo.Kind.of(c.action().getSerializedName()), value);
    }

    @Override
    public boolean hasHover(Object style) {
        return style instanceof Style s && s.getHoverEvent() != null;
    }

    @Override
    public String plain(Object line) {
        StringBuilder b = new StringBuilder();
        ((FormattedCharSequence) line).accept((index, style, codePoint) -> {
            b.appendCodePoint(codePoint);
            return true;
        });
        return b.toString();
    }

    @Override
    public Object join(List<ChatPiece> before, Object message, List<ChatPiece> after) {
        MutableComponent out = Component.empty();
        before.forEach(p -> out.append(piece(p)));
        if (message != null) {
            out.append((Component) message);
        }
        after.forEach(p -> out.append(piece(p)));
        return out;
    }

    private static Component piece(ChatPiece p) {
        return Component.literal(p.text()).withStyle(s -> s.withColor(TextColor.fromRgb(p.rgb())));
    }

    @Override
    public Object decorate(Object message) {
        return dev.lumora.client.render.ChatEmojis.decorate((Component) message);
    }

    @Override
    public String toJson(Object message) {
        try {
            return ComponentSerialization.CODEC.encodeStart(json(), (Component) message).getOrThrow().toString();
        } catch (RuntimeException e) {
            return null; // the plain text is saved as well
        }
    }

    @Override
    public Object fromJson(String json) {
        try {
            return ComponentSerialization.CODEC.parse(json(), JsonParser.parseString(json)).getOrThrow();
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** JSON with the registries of the server (items in hover texts), without one Minecraft's built-in ones. */
    private static RegistryOps<JsonElement> json() {
        ClientPacketListener c = mc().getConnection();
        RegistryAccess registries = c == null ? RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY) : c.registryAccess();
        return registries.createSerializationContext(JsonOps.INSTANCE);
    }

    @Override
    public Object head(String name) {
        if (mc().getConnection() == null || name == null) {
            return null;
        }
        PlayerInfo info = mc().getConnection().getPlayerInfo(name);
        if (info == null) {
            for (PlayerInfo p : mc().getConnection().getOnlinePlayers()) {
                if (name.equalsIgnoreCase(p.getProfile().getName())) {
                    info = p;
                    break;
                }
            }
        }
        return info == null ? null : info.getSkin();
    }

    @Override
    public void drawHead(HudGraphics g, Object head, int x, int y, int size) {
        if (head instanceof net.minecraft.client.resources.PlayerSkin skin) {
            PlayerFaceRenderer.draw(graphics(g), skin, x, y, size);
        }
    }

    @Override
    public void layer(HudGraphics g) {
        graphics(g).nextStratum();
    }

    @Override
    public Options options() {
        var o = mc().options;
        return new Options(o.chatScale().get(), o.chatLineSpacing().get(), o.chatOpacity().get(), o.textBackgroundOpacity().get(),
                ChatComponent.getWidth(o.chatWidth().get()), ChatComponent.getHeight(o.chatHeightFocused().get()),
                ChatComponent.getHeight(o.chatHeightUnfocused().get()), o.chatVisibility().get() == ChatVisiblity.HIDDEN);
    }

    @Override
    public Parts parts(Object message) {
        GameExtras.ChatMessage m = McExtras.chatMessage((Component) message, 0, 0);
        return new Parts(m.text(), m.insertions(), m.commands(), m.links());
    }
}
