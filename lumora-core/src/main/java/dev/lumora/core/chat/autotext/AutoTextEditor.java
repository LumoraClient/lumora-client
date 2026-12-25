package dev.lumora.core.chat.autotext;

import dev.lumora.api.input.Keys;
import dev.lumora.api.render.HudGraphics;
import dev.lumora.api.screen.AddonView;
import dev.lumora.core.theme.LumoraTheme;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** The window for a new or existing {@link AutoText}: message, hotkey or player menu, name and options. */
final class AutoTextEditor implements AddonView {
    /** What the window needs from the module. */
    interface Host {
        String tr(String key, Object... args);

        String keys(List<Integer> keys);

        /** What else the keys do (Minecraft, Lumora, another AutoText), "" for nothing. */
        String usedBy(AutoText text);

        boolean keyDown(int key);

        /** Longest chat message of this version. */
        int messageLength();

        String server();

        String clipboard();

        void clickSound();

        void close(AddonView view);
    }

    static final int TEXT = 0xFFE8EEFA;
    static final int MUTED = 0xFF8D9BB8;
    static final int DIM = 0xFF5D6878;
    static final int ROW = 0xFF202633;
    static final int ROW_HOVER = 0xFF283041;
    static final int BORDER = 0xFF2C3444;
    static final int FIELD = 0xFF0B0F15;
    static final int DANGER = 0xFFD03755;
    private static final int PANEL = 0xF2131821;
    private static final int WARN = 0xFFF5B342;
    private static final int W = 320;
    private static final int PAD = 12;
    private static final int HEADER = 40;
    private static final int FOOTER = 28;
    private static final int KP_ENTER = 335;

    private record Region(int x, int y, int w, int h, Runnable action) {
        boolean contains(double mx, double my) {
            return mx >= x && mx < x + w && my >= y && my < y + h;
        }
    }

    private final AutoTexts texts;
    private final Host host;
    private final AutoText edit;
    private final LineEdit message;
    private final LineEdit name = new LineEdit(() -> AutoText.MAX_NAME);
    private final LineEdit server = new LineEdit(() -> 100);
    private boolean menu;
    private List<Integer> keys = List.of();
    private boolean sendNow = true;
    private boolean oneServer;
    private LineEdit focus;
    /** Keys pressed since the click on the hotkey field, null while not recording. */
    private Set<Integer> recording;
    private int scroll;
    private int maxScroll;
    private double clickX;
    private final List<Region> regions = new ArrayList<>();

    AutoTextEditor(AutoTexts texts, Host host, AutoText edit) {
        this.texts = texts;
        this.host = host;
        this.edit = edit;
        LineEdit[] self = new LineEdit[1];
        self[0] = new LineEdit(() -> self[0].get().startsWith("/") ? AutoText.MAX_MESSAGE : host.messageLength());
        message = self[0];
        focus = message;
        if (edit != null) {
            message.set(edit.message());
            name.set(edit.name());
            server.set(edit.server());
            menu = edit.menu();
            keys = edit.keys();
            sendNow = edit.sendNow();
            oneServer = !edit.server().isEmpty();
        }
    }

    private String tr(String key, Object... args) {
        return host.tr("editor." + key, args);
    }

    /** What the window shows right now. */
    AutoText draft() {
        return new AutoText(edit == null ? texts.newId() : edit.id(), name.get(), message.get(), menu, keys, sendNow,
                oneServer ? server.get() : "");
    }

    private boolean complete() {
        return recording == null && draft().complete() && (!oneServer || !server.get().isBlank());
    }

    // --- drawing

    @Override
    public void render(HudGraphics g, int width, int height, int mx, int my) {
        record();
        regions.clear();
        g.fill(0, 0, width, height, 0x90000000);
        int w = Math.min(W, width - 12);
        int content = contentHeight();
        int h = Math.min(HEADER + content + FOOTER, height - 8);
        int x = (width - w) / 2;
        int y = (height - h) / 2;
        g.card(x, y, w, h, 6, PANEL, BORDER);

        int view = h - HEADER - FOOTER;
        maxScroll = Math.max(0, content - view);
        scroll = Math.max(0, Math.min(maxScroll, scroll));
        boolean inside = my >= y + HEADER && my < y + HEADER + view;
        g.enableScissor(x + 1, y + HEADER, x + w - 1, y + HEADER + view);
        content(g, x + PAD, y + HEADER - scroll, w - 2 * PAD, mx, inside ? my : -1);
        g.disableScissor();
        // what is scrolled away cannot be clicked
        int top = y + HEADER;
        regions.replaceAll(r -> {
            int from = Math.max(r.y, top);
            return new Region(r.x, from, r.w, Math.max(0, Math.min(r.y + r.h, top + view) - from), r.action);
        });
        if (maxScroll > 0) {
            int bar = Math.max(12, view * view / content);
            int by = top + (view - bar) * scroll / maxScroll;
            g.fill(x + w - 5, by, x + w - 3, by + bar, 0x80FFFFFF);
        }

        g.push();
        g.translate(x + PAD, y + 9);
        g.scale(1.25f);
        g.text(tr(edit == null ? "new" : "edit"), 0, 0, TEXT, false);
        g.pop();
        small(g, tr("subtitle"), x + PAD, y + 23, w - 2 * PAD - 18, MUTED);
        int cx = x + w - PAD - 14;
        g.card(cx, y + 9, 14, 14, 3, in(mx, my, cx, y + 9, 14, 14) ? ROW_HOVER : ROW, BORDER);
        for (int i = 0; i < 6; i++) {
            g.fill(cx + 4 + i, y + 13 + i, cx + 5 + i, y + 14 + i, TEXT);
            g.fill(cx + 9 - i, y + 13 + i, cx + 10 - i, y + 14 + i, TEXT);
        }
        regions.add(new Region(cx, y + 9, 14, 14, this::close));
        g.fill(x + PAD, y + 34, x + w - PAD, y + 35, BORDER);

        int fy = y + h - 22;
        int right = button(g, x + w - PAD, fy, tr("save"), true, complete(), mx, my, this::save);
        button(g, right - 6, fy, tr("cancel"), false, true, mx, my, this::close);
        if (edit != null) {
            String d = tr("delete");
            int bw = g.textWidth(d) + 18;
            g.card(x + PAD, fy, bw, 16, 4, in(mx, my, x + PAD, fy, bw, 16) ? DANGER : 0xFF3A1F27, DANGER);
            g.text(d, x + PAD + 9, fy + 4, TEXT, false);
            regions.add(new Region(x + PAD, fy, bw, 16, () -> {
                texts.remove(edit.id());
                close();
            }));
        }
    }

    private int contentHeight() {
        return 42 + 12 + 2 * 28 + 4 + (menu ? 0 : 42) + 32 + 12 + 2 * 28 + (oneServer ? 20 : 0);
    }

    private void content(HudGraphics g, int x, int y, int w, int mx, int my) {
        g.text(tr("message"), x, y, TEXT, false);
        field(g, message, x, y + 11, w, tr("message.hint"));
        small(g, tr("message.name", AutoText.PLAYER), x, y + 30, w, MUTED);
        y += 42;

        g.text(tr("with"), x, y, TEXT, false);
        y += 12;
        y = choice(g, x, y, w, "with.key", !menu, mx, my, () -> menu = false);
        y = choice(g, x, y, w, "with.menu", menu, mx, my, () -> menu = true) + 4;

        if (!menu) {
            g.text(tr("key"), x, y, TEXT, false);
            boolean rec = recording != null;
            g.card(x, y + 11, w, LineEdit.H, 3, FIELD, rec ? LumoraTheme.accent() : BORDER);
            List<Integer> shown = rec ? List.copyOf(recording) : keys;
            String label = shown.isEmpty() ? tr(rec ? "key.press" : "key.none") : host.keys(shown);
            g.text(fit(g, label, w - 12), x + 5, y + 15, shown.isEmpty() ? DIM : TEXT, false);
            regions.add(new Region(x, y + 11, w, LineEdit.H, () -> recording = new LinkedHashSet<>()));
            String used = rec || keys.isEmpty() ? "" : host.usedBy(draft());
            small(g, used.isEmpty() ? tr("key.hint") : tr("key.used", used), x, y + 30, w, used.isEmpty() ? MUTED : WARN);
            y += 42;
        }

        g.text(tr("name"), x, y, TEXT, false);
        field(g, name, x, y + 11, w, tr("name.hint"));
        y += 32;

        g.text(tr("options"), x, y, TEXT, false);
        y += 12;
        y = toggle(g, x, y, w, "send_now", sendNow, mx, my, () -> sendNow = !sendNow);
        y = toggle(g, x, y, w, "one_server", oneServer, mx, my, () -> {
            oneServer = !oneServer;
            if (oneServer && server.get().isBlank()) {
                server.set(host.server());
            }
            scroll = Integer.MAX_VALUE; // the address field appears at the end
        });
        if (oneServer) {
            field(g, server, x, y, w, tr("server.hint"));
        }
    }

    private void field(HudGraphics g, LineEdit f, int x, int y, int w, String hint) {
        f.render(g, x, y, w, hint, focus == f);
        regions.add(new Region(x, y, w, LineEdit.H, () -> {
            focus = f;
            f.click(clickX);
        }));
    }

    private int choice(HudGraphics g, int x, int y, int w, String key, boolean on, int mx, int my, Runnable pick) {
        int accent = LumoraTheme.accent();
        g.card(x, y, w, 26, 4, on ? tint(accent) : in(mx, my, x, y, w, 26) ? ROW_HOVER : ROW, on ? accent : BORDER);
        g.roundedRect(x + 8, y + 9, 8, 8, 4, on ? accent : 0xFF3A4252);
        if (on) {
            g.roundedRect(x + 10, y + 11, 4, 4, 2, 0xFFFFFFFF);
        }
        g.text(fit(g, tr(key), w - 30), x + 24, y + 4, TEXT, false);
        small(g, tr(key + ".description"), x + 24, y + 15, w - 30, MUTED);
        regions.add(new Region(x, y, w, 26, pick));
        return y + 28;
    }

    private int toggle(HudGraphics g, int x, int y, int w, String key, boolean on, int mx, int my, Runnable flip) {
        g.card(x, y, w, 26, 4, in(mx, my, x, y, w, 26) ? ROW_HOVER : ROW, BORDER);
        g.text(fit(g, tr(key), w - 44), x + 8, y + 4, TEXT, false);
        small(g, tr(key + ".description"), x + 8, y + 15, w - 44, MUTED);
        g.roundedRect(x + w - 28, y + 8, 20, 10, 5, on ? LumoraTheme.accent() : 0xFF3A4252);
        g.roundedRect(on ? x + w - 17 : x + w - 27, y + 9, 8, 8, 4, 0xFFFFFFFF);
        regions.add(new Region(x, y, w, 26, flip));
        return y + 28;
    }

    private int button(HudGraphics g, int right, int y, String label, boolean primary, boolean enabled, int mx, int my, Runnable action) {
        int bw = g.textWidth(label) + 18;
        int x = right - bw;
        boolean over = enabled && in(mx, my, x, y, bw, 16);
        if (primary) {
            g.roundedRect(x, y, bw, 16, 4, !enabled ? 0xFF2A3140 : over ? LumoraTheme.accentHover() : LumoraTheme.accent());
        } else {
            g.card(x, y, bw, 16, 4, over ? ROW_HOVER : ROW, BORDER);
        }
        g.text(label, x + 9, y + 4, enabled ? TEXT : DIM, false);
        if (enabled) {
            regions.add(new Region(x, y, bw, 16, action));
        }
        return x;
    }

    /** The row colour with a fifth of {@code color}; opaque, because a card draws its border colour under the fill. */
    private static int tint(int color) {
        int out = 0xFF;
        for (int shift = 16; shift >= 0; shift -= 8) {
            out = out << 8 | ((ROW >> shift & 0xFF) * 4 + (color >> shift & 0xFF)) / 5;
        }
        return out;
    }

    private static boolean in(double mx, double my, int x, int y, int w, int h) {
        return mx >= x && mx < x + w && my >= y && my < y + h;
    }

    static String fit(HudGraphics g, String text, int width) {
        if (g.textWidth(text) <= width) {
            return text;
        }
        String s = text;
        while (!s.isEmpty() && g.textWidth(s + "...") > width) {
            s = s.substring(0, s.length() - 1);
        }
        return s + "...";
    }

    /** Text at 80 % size, cut at {@code width}. */
    static void small(HudGraphics g, String text, int x, int y, int width, int color) {
        g.push();
        g.translate(x, y);
        g.scale(0.8f);
        g.text(fit(g, text, (int) (width / 0.8)), 0, 0, color, false);
        g.pop();
    }

    static List<String> wrap(HudGraphics g, String text, int width) {
        List<String> out = new ArrayList<>();
        String line = "";
        for (String word : text.split(" ")) {
            String longer = line.isEmpty() ? word : line + " " + word;
            if (!line.isEmpty() && g.textWidth(longer) > width) {
                out.add(line);
                line = word;
            } else {
                line = longer;
            }
        }
        out.add(line);
        return out;
    }

    // --- input

    /** The hotkey is what was held together when the first key is let go. */
    private void record() {
        if (recording != null && !recording.isEmpty() && (recording.size() >= AutoText.MAX_KEYS || !recording.stream().allMatch(host::keyDown))) {
            keys = List.copyOf(recording);
            recording = null;
        }
    }

    @Override
    public boolean mouseClicked(double x, double y, int button) {
        if (button != 0) {
            return true;
        }
        focus = null;
        recording = null;
        clickX = x;
        for (int i = regions.size() - 1; i >= 0; i--) {
            if (regions.get(i).contains(x, y)) {
                host.clickSound();
                regions.get(i).action().run();
                break;
            }
        }
        return true;
    }

    @Override
    public boolean mouseScrolled(double x, double y, double delta) {
        scroll = Math.max(0, Math.min(maxScroll, scroll - (int) Math.signum(delta) * 20));
        return true;
    }

    @Override
    public boolean keyPressed(int key, boolean ctrl, boolean shift) {
        if (recording != null) {
            if (Keys.isBindable(key) && key != Keys.UNBOUND) {
                recording.add(key);
            }
            return true;
        }
        if (key == Keys.ENTER || key == KP_ENTER) {
            if (complete()) {
                save();
            }
            return true;
        }
        if (key == Keys.TAB) {
            List<LineEdit> fields = oneServer ? List.of(message, name, server) : List.of(message, name);
            focus = fields.get((fields.indexOf(focus) + (shift ? fields.size() - (focus == null ? 0 : 1) : 1)) % fields.size());
            scroll = focus == message ? 0 : Integer.MAX_VALUE;
            return true;
        }
        return focus != null && focus.key(key, ctrl, host.clipboard());
    }

    @Override
    public boolean charTyped(char ch) {
        if (recording == null && focus != null) {
            focus.insert(String.valueOf(ch));
        }
        return true;
    }

    /** Escape while recording only stops the recording. */
    @Override
    public boolean closeRequested() {
        if (recording != null) {
            recording = null;
            return false;
        }
        return true;
    }

    private void save() {
        texts.put(draft());
        close();
    }

    private void close() {
        host.close(this);
    }
}
