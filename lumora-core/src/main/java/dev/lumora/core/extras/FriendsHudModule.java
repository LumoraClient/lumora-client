package dev.lumora.core.extras;

import dev.lumora.api.addon.AddonContext;
import dev.lumora.api.addon.LumoraAddon;
import dev.lumora.api.config.BooleanSetting;
import dev.lumora.api.config.IntegerSetting;
import dev.lumora.api.config.SettingsGroup;
import dev.lumora.api.hud.RenderContext;
import dev.lumora.api.hud.WidgetCategory;
import dev.lumora.api.hud.WidgetPlacement;
import dev.lumora.api.render.HudGraphics;
import dev.lumora.core.Platform;
import dev.lumora.core.hud.WidgetDesign;
import dev.lumora.core.perf.TextWidths;
import dev.lumora.core.social.Faces;
import dev.lumora.core.social.HudFriends;
import dev.lumora.core.social.LumoraSocial;

import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/**
 * Built-in module "Friends HUD": how many friends are online and the first of them with face, state and what they are
 * doing. A click with the chat open opens the conversation. The rows come ready from {@link HudFriends}; they are
 * measured once, so a frame only draws.
 */
public final class FriendsHudModule implements LumoraAddon {
    public static final String ID = "lumora-friends-hud";
    static final int ROW = 11;
    private static final int FACE = 8;
    private static final int NAME_MAX = 110;
    private static final int LINE_MAX = 130;

    private final Supplier<LumoraSocial> social;
    private final BooleanSupplier inWorld;

    public FriendsHudModule(Platform platform, Supplier<LumoraSocial> social) {
        this(social, () -> platform.game().inWorld());
    }

    FriendsHudModule(Supplier<LumoraSocial> social, BooleanSupplier inWorld) {
        this.social = social;
        this.inWorld = inWorld;
    }

    @Override
    public void onEnable(AddonContext context) {
        context.widgets().register(widget());
    }

    Widget widget() {
        return new Widget();
    }

    final class Widget extends Panels.Panel {
        private final HudFriends friends = new HudFriends(social);
        IntegerSetting count;
        BooleanSetting onlyOnline;
        BooleanSetting onlyFavorites;
        BooleanSetting hereFirst;
        BooleanSetting faces;
        BooleanSetting activity;
        private HudFriends.Options options;
        private List<HudFriends.Row> rows = List.of();
        private String number = "";
        private boolean sample;
        private String title = "";
        // what fits, measured for these rows, this look and this font
        private boolean measured;
        private boolean measuredFaces;
        private WidgetDesign.Look look;
        private int epoch;
        private String[] names = new String[0];
        private String[] lines = new String[0];
        private int[] lineX = new int[0];
        private int width = 90;

        Widget() {
            super("friends");
        }

        @Override
        public String nameKey() {
            return "lumora-friends-hud.widget.friends";
        }

        @Override
        public String descriptionKey() {
            return nameKey() + ".description";
        }

        @Override
        public WidgetPlacement defaultPlacement() {
            return WidgetPlacement.anchored("center_right", 4, 0);
        }

        @Override
        public String category() {
            return WidgetCategory.SERVER;
        }

        @Override
        void extra(SettingsGroup s) {
            count = s.slider("count", 5, 1, 15);
            onlyOnline = s.toggle("only_online", true);
            onlyFavorites = s.toggle("only_favorites", false);
            hereFirst = s.toggle("here_first", true);
            faces = s.toggle("faces", true);
            activity = s.toggle("activity", true);
        }

        @Override
        public void initialize() {
            tick();
        }

        @Override
        public void tick() {
            HudFriends.Options o = options;
            if (o == null || o.count() != count.get() || o.onlyOnline() != onlyOnline.get() || o.onlyFavorites() != onlyFavorites.get()
                    || o.hereFirst() != hereFirst.get() || o.activity() != activity.get()) {
                o = new HudFriends.Options(count.get(), onlyOnline.get(), onlyFavorites.get(), hereFirst.get(), activity.get());
            }
            boolean chosen = o != options;
            options = o;
            boolean changed = friends.refresh(o, System.currentTimeMillis());
            boolean example = !inWorld.getAsBoolean() && friends.rows().isEmpty();
            if (changed || chosen || example != sample || number.isEmpty()) {
                sample = example;
                title = translations().translate("lumora-friends-hud.title");
                rows = example ? HudFriends.sample(translations(), o) : friends.rows();
                number = example ? rows.size() + "/12" : friends.count();
                measured = false;
            }
        }

        List<HudFriends.Row> rows() {
            return rows;
        }

        @Override
        public int width(RenderContext ctx) {
            return width;
        }

        @Override
        public int height(RenderContext ctx) {
            return Panels.PAD * 2 - 1 + Panels.LINE + rows.size() * ROW;
        }

        private void measure(HudGraphics g) {
            int left = left();
            int w = Panels.PAD + 2 + WidgetDesign.lineWidth(g::textWidth, title, number);
            names = new String[rows.size()];
            lines = new String[rows.size()];
            lineX = new int[rows.size()];
            for (int i = 0; i < rows.size(); i++) {
                HudFriends.Row r = rows.get(i);
                names[i] = HudFriends.fit(g, r.name(), NAME_MAX);
                lines[i] = r.line().isEmpty() ? "" : HudFriends.fit(g, r.line(), LINE_MAX);
                lineX[i] = left + g.textWidth(names[i]) + 5;
                w = Math.max(w, lines[i].isEmpty() ? lineX[i] - 5 : lineX[i] + g.textWidth(lines[i]));
            }
            width = w + Panels.PAD;
        }

        /** Where the names start: after the dot and the face. */
        private int left() {
            return Panels.PAD + 2 + 5 + (faces.get() ? FACE + 3 : 0);
        }

        @Override
        public void render(HudGraphics g, RenderContext ctx) {
            WidgetDesign.Look now = WidgetDesign.look();
            int font = TextWidths.epoch();
            if (!measured || now != look || font != epoch || faces.get() != measuredFaces) {
                measure(g);
                measured = true;
                measuredFaces = faces.get();
                look = now;
                epoch = font;
            }
            panel(g, width, height(ctx));
            WidgetDesign.line(g, Panels.PAD + 2, Panels.PAD, title, number, labelColor.argb(), valueColor.argb(), true, false);
            boolean shadow = WidgetDesign.shadow(true);
            int value = WidgetDesign.valueColor(valueColor.argb());
            int left = left();
            int y = Panels.PAD + Panels.LINE + 1;
            for (int i = 0; i < names.length; i++, y += ROW) {
                HudFriends.Row r = rows.get(i);
                g.fill(Panels.PAD + 2, y + 2, Panels.PAD + 5, y + 5, r.dot());
                if (measuredFaces) {
                    Faces.draw(g, r.uuid(), r.name(), Panels.PAD + 7, y, FACE);
                }
                g.text(names[i], left, y, r.color() == 0 ? value : 0xFF000000 | r.color(), shadow);
                if (!lines[i].isEmpty()) {
                    g.text(lines[i], lineX[i], y, HudFriends.MUTED, shadow);
                }
            }
        }

        @Override
        public boolean mouseClicked(double x, double y, int button) {
            int i = (int) Math.floor((y - Panels.PAD - Panels.LINE) / ROW);
            if (button != 0 || sample || i < 0 || i >= rows.size() || x < 0 || x >= width) {
                return false;
            }
            friends.open(rows.get(i));
            return true;
        }
    }
}
