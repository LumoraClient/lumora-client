package dev.lumora.client.api;

import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import com.mojang.serialization.DynamicOps;
import com.mojang.serialization.JsonOps;
import dev.lumora.api.render.HudGraphics;
import dev.lumora.core.chat.ChatPiece;
import dev.lumora.core.chat.text.ClickInfo;
import dev.lumora.core.chat.windows.ChatText;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.ActiveTextCollector;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.TextAlignment;
import net.minecraft.client.gui.components.ChatComponent;
import net.minecraft.client.gui.components.ComponentRenderUtils;
import net.minecraft.client.gui.components.PlayerFaceExtractor;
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
import net.minecraft.resources.Identifier;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.world.entity.player.ChatVisiblity;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Minecraft 26.3 for Lumora's chat windows: lines are FormattedCharSequences, drawn through the GUI's text collector
 * (in the open chat with Minecraft's own hover tooltips and hand cursor), heads from the tab list skins.
 */
final class McChatText implements ChatText {
    static final McChatText INSTANCE = new McChatText();

    /** A tab list skin: texture and whether the hat layer shows. */
    private record Head(Identifier texture, boolean hat) {
    }

    private static Minecraft mc() {
        return Minecraft.getInstance();
    }

    private static GuiGraphicsExtractor graphics(HudGraphics g) {
        return ((McHudGraphics) g).graphics();
    }

    @Override
    public List<Object> wrap(Object message, int width) {
        return new ArrayList<>(ComponentRenderUtils.wrapComponents((Component) message, width, mc().font));
    }

    @Override
    public void draw(HudGraphics g, Object line, int x, int y, int color, boolean shadow) {
        GuiGraphicsExtractor gg = graphics(g);
        FormattedCharSequence seq = (FormattedCharSequence) line;
        if (mc().gui.screen() instanceof ChatScreen) {
            // open chat: Minecraft's hover tooltips and the hand cursor over click events
            ActiveTextCollector text = gg.textRenderer(GuiGraphicsExtractor.HoveredTextEffects.TOOLTIP_AND_CURSOR);
            float opacity = (color >>> 24) / 255f;
            text.accept(TextAlignment.LEFT, x, y, text.defaultParameters().withOpacity(opacity), seq);
        } else if (!dev.lumora.client.render.NameFxText.chat(gg, mc().font, seq, x, y, color, shadow)) {
            gg.text(mc().font, seq, x, y, color, shadow);
        }
    }

    @Override
    public Object styleAt(Object line, int x) {
        if (x < 0) {
            return null;
        }
        Style[] found = {null};
        int[] pos = {0};
        ((FormattedCharSequence) line).accept((index, style, codepoint) -> {
            int w = mc().font.width(FormattedCharSequence.codepoint(codepoint, style));
            if (x < pos[0] + w) {
                found[0] = style;
                return false;
            }
            pos[0] += w;
            return true;
        });
        return found[0];
    }

    @Override
    public void hover(HudGraphics g, Object style, int mouseX, int mouseY) {
        // drawn by the text collector in draw()
    }

    @Override
    public boolean click(Object style, boolean shift) {
        if (style instanceof Style s && mc().gui.screen() instanceof ChatScreen screen) {
            return ((dev.lumora.client.mixin.ChatScreenAccessor) screen).lumora$clicked(s, shift);
        }
        return false;
    }

    @Override
    public ClickInfo clickInfo(Object style) {
        ClickEvent c = style instanceof Style s ? s.getClickEvent() : null;
        if (c == null) {
            return null;
        }
        String value = switch (c) {
            case ClickEvent.OpenUrl u -> u.uri().toString();
            case ClickEvent.OpenFile o -> o.path();
            case ClickEvent.RunCommand r -> r.command();
            case ClickEvent.SuggestCommand s -> s.command();
            case ClickEvent.CopyToClipboard t -> t.value();
            default -> "";
        };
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

    /** Registries of the last connection: messages are still saved in the background after leaving. */
    private static volatile WeakReference<RegistryAccess> lastRegistries = new WeakReference<>(null);

    /** JSON with the server's registries (items and entities in hover texts); without a connection Minecraft's built-in ones. */
    private static DynamicOps<JsonElement> json() {
        ClientPacketListener c = mc().getConnection();
        RegistryAccess r = c == null ? lastRegistries.get() : c.registryAccess();
        if (r == null) {
            r = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY);
        } else if (lastRegistries.get() != r) {
            lastRegistries = new WeakReference<>(r);
        }
        return r.createSerializationContext(JsonOps.INSTANCE);
    }

    @Override
    public String toJson(Object message) {
        try {
            return ComponentSerialization.CODEC.encodeStart(json(), (Component) message).result().map(JsonElement::toString).orElse(null);
        } catch (RuntimeException e) {
            return null; // the plain text is saved as well
        }
    }

    @Override
    public Object fromJson(String json) {
        try {
            return ComponentSerialization.CODEC.parse(json(), JsonParser.parseString(json)).result().orElse(null);
        } catch (RuntimeException e) {
            return null;
        }
    }

    @Override
    public Object head(String name) {
        if (mc().getConnection() == null || name == null) {
            return null;
        }
        PlayerInfo info = mc().getConnection().getPlayerInfoIgnoreCase(name);
        return info == null ? null : new Head(info.getSkin().body().texturePath(), info.showHat());
    }

    @Override
    public void drawHead(HudGraphics g, Object head, int x, int y, int size) {
        if (head instanceof Head h) {
            PlayerFaceExtractor.extractRenderState(graphics(g), h.texture(), x, y, size, h.hat(), false, -1);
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
        Component content = (Component) message;
        List<String> insertions = new ArrayList<>();
        List<String> commands = new ArrayList<>();
        List<String> links = new ArrayList<>();
        content.<Object>visit((style, text) -> {
            if (style.getInsertion() != null) {
                insertions.add(style.getInsertion());
            }
            ClickEvent c = style.getClickEvent();
            if (c instanceof ClickEvent.OpenUrl u) {
                links.add(u.uri().toString());
            } else if (c instanceof ClickEvent.SuggestCommand s) {
                commands.add(s.command());
            } else if (c instanceof ClickEvent.RunCommand r) {
                commands.add(r.command());
            }
            return Optional.empty();
        }, Style.EMPTY);
        return new Parts(content.getString(), insertions, commands, links);
    }
}
