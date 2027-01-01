package dev.lumora.core.social;

import dev.lumora.api.input.Keys;
import dev.lumora.api.render.HudGraphics;
import dev.lumora.core.chat.emoji.EmojiRegistry;
import dev.lumora.core.extras.ButtonStyleModule;
import dev.lumora.core.theme.LumoraTheme;
import dev.lumora.core.ui.PopupMenu;
import dev.lumora.social.LocalNotes;
import dev.lumora.social.SocialClient;
import dev.lumora.social.SocialText;
import dev.lumora.social.e2ee.Chats;
import dev.lumora.social.model.Friend;
import dev.lumora.social.model.Group;
import dev.lumora.social.model.Presence;
import dev.lumora.social.model.Profile;
import dev.lumora.social.model.Rank;
import dev.lumora.social.model.StatusText;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

/**
 * What the parts of the social view share: texts, colors, drawing helpers, the text field with the keyboard, notes at the
 * bottom, second clicks and the clickable areas. Immediate mode: every frame records its clickable areas, clicks are
 * matched against the last frame (later areas, i.e. overlays, first). Long lists record one area for all their rows.
 */
final class SocialUi {
    static final int BG = 0xF2070B14;
    static final int SURFACE = 0xFF0D1424;
    static final int SURFACE_2 = 0xFF16213A;
    static final int BORDER = 0xFF22314F;
    static final int TEXT = 0xFFE8EEFA;
    static final int MUTED = 0xFF8D9BB8;
    static final int DIM = 0xFF6B7280;
    static final int OK = 0xFF3DD68C;
    static final int WARN = 0xFFF5B342;
    static final int FAIL = 0xFFF2555A;
    static final int OWN = 0xFF2D518F;
    static final int SELECTED = 0xFF213552;
    static final int BADGE = 0xFF3B82F6;
    static final int DANGER = 0x33F2555A;
    static final int DANGER_NOW = 0xAAF2555A;
    /** Areas are cut to the visible part of the list they are drawn in; without one everything is visible. */
    private static final int OPEN = 1 << 20;
    private static final long CONFIRM_MS = 3000;
    /** The mouse is nowhere for what lies under something else. */
    private static final int AWAY = -10_000;
    /** Cut and wrapped texts kept before all are made again. */
    private static final int KEPT = 4000;
    private static final String[] COUNTS = new String[100];

    static {
        for (int i = 0; i < COUNTS.length; i++) {
            COUNTS[i] = Integer.toString(i);
        }
    }

    /** A clickable area; the objects are used again in the next frame. */
    private static final class Hit {
        int x1, y1, x2, y2;
        Runnable action;
    }

    /** A text cut to a width, and how wide it is then (in the size of normal text). */
    static final class Cut {
        final String text;
        final int width;
        private final int max;
        private final boolean small;
        /** The same text for another width. */
        private final Cut next;

        private Cut(HudGraphics g, String s, int max, boolean small, Cut next) {
            this.text = fit(g, s, max, small);
            this.width = g.textWidth(text);
            this.max = max;
            this.small = small;
            this.next = next;
        }

        int smallWidth() {
            return (int) Math.ceil(width * 0.75);
        }
    }

    private record Lines(int max, List<String> lines, Lines next) {
    }

    /**
     * Something over the view that has to be ended before the view can be used again (the report, the emojis).
     *
     * @param field gets everything typed while the window is open, null: nothing does
     * @param close takes the window away; called once
     */
    record Window(TextInput field, Runnable close) {
    }

    final LumoraSocial social;
    final SocialTexts texts;
    /** Dates such as "3. Mai 2026" in the language of the texts. */
    DateTimeFormatter dates;
    /** Position of the click whose action runs. */
    double clickX, clickY;
    int mx, my;
    private int mouseX, mouseY;
    /** The menu of a right click, drawn over everything. */
    PopupMenu menu;
    private Window window;
    /** The field that gets typed text when no other has the keyboard, or null. */
    TextInput standard;
    private TextInput focus;
    private boolean focusTouched;
    private final List<Hit> hits = new ArrayList<>();
    private int hitCount;
    /** The visible part of the list being drawn ({@link #clip}). */
    private int clipX1 = -OPEN, clipY1 = -OPEN, clipX2 = OPEN, clipY2 = OPEN;
    private final Map<String, Cut> cuts = new HashMap<>();
    private int cutCount;
    private final Map<String, Lines> wrapped = new HashMap<>();
    private int wrappedCount;
    /** Notes about friends as they are in this frame. */
    LocalNotes.View notes = LocalNotes.View.EMPTY;
    // what the parts make their contents of
    private int state;
    private long revision = -1;
    private long minute;
    private Set<String> here;
    private long mutedFor;
    private String mutedText;
    private volatile String toast;
    private volatile long toastUntil;
    private String confirm;
    private long confirmUntil;

    SocialUi(LumoraSocial social) {
        this.social = social;
        this.texts = social.newTexts();
        language();
    }

    private void language() {
        dates = DateTimeFormatter.ofPattern("d. MMMM yyyy", texts.dates());
        wrapped.clear();
        wrappedCount = 0;
        cuts.clear();
        cutCount = 0;
        mutedText = null;
    }

    /** At the start of a frame. */
    void frame(int mouseX, int mouseY) {
        hitCount = 0;
        this.mouseX = mouseX;
        this.mouseY = mouseY;
        mx = covered() ? AWAY : mouseX;
        my = covered() ? AWAY : mouseY;
        boolean changed = state == 0;
        if (texts.frame()) {
            language();
            changed = true;
        }
        SocialClient c = social.client();
        LocalNotes n = social.notes();
        long nowRevision = c == null ? 0 : c.revision();
        long nowMinute = System.currentTimeMillis() / 60_000;
        LocalNotes.View nowNotes = n == null ? LocalNotes.View.EMPTY : n.view();
        Set<String> nowHere = social.serverPlayers().uuids();
        if (changed || nowRevision != revision || nowMinute != minute || nowNotes != notes || nowHere != here) {
            state++;
            revision = nowRevision;
            minute = nowMinute;
            notes = nowNotes;
            here = nowHere;
        }
    }

    /**
     * Counts up when something a part may show is different: friends, groups, messages, the language, notes, who is on this
     * server, and every minute ("5 min ago"). A part makes its contents again only then, not in every frame. Never 0.
     */
    int state() {
        return state;
    }

    String t(String key) {
        return texts.get(key);
    }

    String t(String key, String arg) {
        return texts.get(key, arg);
    }

    String date(long millis) {
        return dates.format(Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()));
    }

    // ------------------------------------------------------------------ windows

    /** Opens a window over the view; the field below loses the keyboard. */
    void open(Window w) {
        closeWindow();
        focus(null);
        window = w;
        hitCount = 0; // nothing below can be clicked, also before the window is drawn
    }

    void open(PopupMenu m) {
        focus(null);
        menu = m;
    }

    void closeWindow() {
        Window w = window;
        window = null;
        if (w != null) {
            hitCount = 0; // its areas are gone
            w.close.run();
        }
    }

    boolean windowOpen() {
        return window != null;
    }

    /** Something lies over the view: what is below gets neither the mouse nor the keyboard. */
    boolean covered() {
        return window != null || menu != null;
    }

    /** What is drawn from here on belongs to the open window. */
    void front() {
        hitCount = 0;
        if (menu == null) {
            mx = mouseX;
            my = mouseY;
        }
    }

    // ------------------------------------------------------------------ keyboard

    /** Gives the keyboard to {@code f}; null: to the standard field. A window keeps it until it is closed. */
    void focus(TextInput f) {
        focusTouched = true;
        if (f != null && window != null) {
            return;
        }
        TextInput before = focus;
        if (f == before) {
            return;
        }
        focus = f;
        if (before != null) {
            before.leave.run();
        }
    }

    boolean focused(TextInput f) {
        return focused() == f;
    }

    /** The field that gets the typed text, or null. */
    TextInput focused() {
        if (menu != null) {
            return null;
        }
        return window != null ? window.field : focus == null ? standard : focus;
    }

    static boolean enter(int key) {
        return key == Keys.ENTER || key == 335; // the keypad has its own
    }

    /** Whether a field other than the standard one has the keyboard. */
    boolean editing() {
        return focus != null;
    }

    // ------------------------------------------------------------------ results

    void toast(String text) {
        toast = text;
        toastUntil = System.currentTimeMillis() + 5000;
    }

    <T> void run(CompletableFuture<T> f, String success) {
        f.whenComplete((r, e) -> {
            if (e != null) {
                toastFailure(e);
            } else if (success != null) {
                toast(success);
            }
        });
    }

    void toastFailure(Throwable e) {
        String why = texts.reason(e);
        toast(why.isEmpty() ? t("failed") : why);
    }

    /** True for the second click on the same thing within three seconds. */
    boolean confirmed(String key) {
        long now = System.currentTimeMillis();
        if (key.equals(confirm) && now < confirmUntil) {
            confirm = null;
            return true;
        }
        confirm = key;
        confirmUntil = now + CONFIRM_MS;
        return false;
    }

    boolean confirming(String key) {
        return key.equals(confirm) && System.currentTimeMillis() < confirmUntil;
    }

    void drawToast(HudGraphics g, int px, int py, int pw, int ph) {
        String tt = toast;
        if (tt == null || System.currentTimeMillis() >= toastUntil) {
            return;
        }
        Cut shown = cut(g, tt, pw - 52, false);
        int tw = shown.width + 12;
        int tx = px + (pw - tw) / 2;
        int ty = py + ph - 44;
        g.card(tx, ty, tw, 16, 4, 0xF01F3048, LumoraTheme.accent());
        g.text(shown.text, tx + 6, ty + 4, TEXT, false);
    }

    // ------------------------------------------------------------------ clickable areas

    /** Starts a list: drawing and clicks only inside this area until {@link #unclip}. */
    void clip(HudGraphics g, int x1, int y1, int x2, int y2) {
        g.enableScissor(x1, y1, x2, y2);
        clipX1 = x1;
        clipY1 = y1;
        clipX2 = x2;
        clipY2 = y2;
    }

    /** What is above or below these two is not seen. */
    int clipTop() {
        return clipY1;
    }

    int clipBottom() {
        return clipY2;
    }

    void unclip(HudGraphics g) {
        g.disableScissor();
        clipX1 = clipY1 = -OPEN;
        clipX2 = clipY2 = OPEN;
    }

    /** Records a clickable area, only the part that is not scrolled out of the list. */
    void hit(int x1, int y1, int x2, int y2, Runnable action) {
        int left = Math.max(x1, clipX1);
        int top = Math.max(y1, clipY1);
        int right = Math.min(x2, clipX2);
        int bottom = Math.min(y2, clipY2);
        if (left >= right || top >= bottom) {
            return;
        }
        if (hitCount == hits.size()) {
            hits.add(new Hit());
        }
        Hit h = hits.get(hitCount++);
        h.x1 = left;
        h.y1 = top;
        h.x2 = right;
        h.y2 = bottom;
        h.action = action;
    }

    /** Whatever is clicked beside the window drawn next. */
    void hitAround(Runnable action) {
        hit(-OPEN, -OPEN, OPEN, OPEN, action);
    }

    /** A left click; a click elsewhere takes the keyboard from a field. */
    void click(double x, double y) {
        clickX = x;
        clickY = y;
        focusTouched = false;
        for (int i = hitCount - 1; i >= 0; i--) {
            Hit h = hits.get(i);
            if (x >= h.x1 && x < h.x2 && y >= h.y1 && y < h.y2) {
                h.action.run();
                break;
            }
        }
        if (!focusTouched) {
            focus(null);
        }
    }

    /** Whether the mouse is on the visible part of this area. */
    boolean over(int x, int y, int w, int h) {
        return mx >= x && mx < x + w && my >= y && my < y + h && mx >= clipX1 && mx < clipX2 && my >= clipY1 && my < clipY2;
    }

    // ------------------------------------------------------------------ drawing

    static void small(HudGraphics g, String s, int x, int y, int color) {
        g.push();
        g.translate(x, y);
        g.scale(0.75f);
        g.text(s, 0, 0, color, false);
        g.pop();
    }

    static int smallWidth(HudGraphics g, String s) {
        return (int) Math.ceil(g.textWidth(s) * 0.75);
    }

    /** {@link #fit}, done once for each text and width. */
    Cut cut(HudGraphics g, String s, int max, boolean smallText) {
        Cut first = cuts.get(s);
        for (Cut c = first; c != null; c = c.next) {
            if (c.max == max && c.small == smallText) {
                return c;
            }
        }
        if (cutCount >= KEPT) {
            cuts.clear();
            cutCount = 0;
            first = null;
        }
        Cut c = new Cut(g, s, max, smallText, first);
        cuts.put(s, c);
        cutCount++;
        return c;
    }

    /** Draws as much of {@code s} as fits in {@code max}; returns how wide that is. */
    int text(HudGraphics g, String s, int x, int y, int max, int color) {
        Cut c = cut(g, s, max, false);
        g.text(c.text, x, y, color, false);
        return c.width;
    }

    /** {@link #text} in small. */
    int small(HudGraphics g, String s, int x, int y, int max, int color) {
        Cut c = cut(g, s, max, true);
        small(g, c.text, x, y, color);
        return c.smallWidth();
    }

    /** {@link #text} in the middle of {@code w}. */
    void centered(HudGraphics g, String s, int x, int y, int w, int color) {
        Cut c = cut(g, s, w, false);
        g.text(c.text, x + (w - c.width) / 2, y, color, false);
    }

    void name(HudGraphics g, Profile p, int x, int y, int max, int color) {
        name(g, p.name, p.rank, x, y, max, color);
    }

    /** A name with the symbol of the Lumora rank behind it; the symbol stays when the name has to be cut. */
    void name(HudGraphics g, String name, Rank rank, int x, int y, int max, int color) {
        if (!rank.shown()) {
            text(g, name, x, y, max, color);
            return;
        }
        Cut symbol = cut(g, Ranks.symbol(rank), OPEN, false);
        int w = text(g, name, x, y, max - symbol.width - 3, color);
        g.text(symbol.text, x + w + 3, y, 0xFF000000 | rank.color, false);
    }

    /** {@code s}, or as much of its start as fits in {@code max} with "…"; never cuts a formatting code in half. */
    static String fit(HudGraphics g, String s, int max, boolean smallText) {
        if ((smallText ? smallWidth(g, s) : g.textWidth(s)) <= max) {
            return s;
        }
        // at least one character stays; notes of addons are long, so halve instead of step
        int lo = Math.min(1, s.length());
        int hi = Math.max(lo, s.length() - 1);
        while (lo < hi) {
            int mid = (lo + hi + 1) >>> 1;
            String r = s.substring(0, whole(s, mid)) + "…";
            if ((smallText ? smallWidth(g, r) : g.textWidth(r)) <= max) {
                lo = mid;
            } else {
                hi = mid - 1;
            }
        }
        return s.substring(0, whole(s, lo)) + "…";
    }

    /** The nearest end at or before {@code end} that splits neither a surrogate pair nor a formatting code ("§a"). */
    static int whole(String s, int end) {
        int e = end;
        if (e > 0 && e < s.length() && Character.isSurrogatePair(s.charAt(e - 1), s.charAt(e))) {
            e--;
        }
        while (e > 0 && s.charAt(e - 1) == '§') {
            e--;
        }
        return e;
    }

    static int presenceColor(Presence p) {
        if (p.online() && ("away".equals(p.mode) || p.afk != 0)) {
            return WARN;
        }
        if (p.online() && "busy".equals(p.mode)) {
            return FAIL;
        }
        return p.online() ? OK : DIM;
    }

    String presenceText(Presence p) {
        String v = p.version.isEmpty() ? "" : " · " + p.version;
        String s = switch (p.state) {
            case OFFLINE -> t("presence.offline");
            case LAUNCHER -> p.activity ? t("presence.launcher") : t("presence.online");
            case MENU -> p.activity ? t("presence.menu") + v : t("presence.online");
            case SINGLEPLAYER -> t("presence.singleplayer") + v;
            case MULTIPLAYER -> (p.detail.isEmpty() ? t("presence.multiplayer") : t("presence.server", p.detail)) + v;
        };
        return p.afk != 0 ? t("presence.afk") + " · " + s : s;
    }

    /** "3 minutes ago"; whole minutes, hours or days. */
    String ago(long since, long now) {
        long minutes = Math.max(0, now - since) / 60_000;
        if (minutes < 1) {
            return t("ago.now");
        }
        if (minutes < 60) {
            return t("ago.minutes", Long.toString(minutes));
        }
        return minutes < 48 * 60 ? t("ago.hours", Long.toString(minutes / 60)) : t("ago.days", Long.toString(minutes / 1440));
    }

    /** "3 h 20 min" of so many minutes. */
    String span(long minutes) {
        return minutes < 60 ? t("span.minutes", Long.toString(minutes)) : texts.text("span.hours", minutes / 60, minutes % 60);
    }

    /** What to say about a friend under his name: his own words, else where he is or was last. */
    String friendLine(Friend f) {
        StatusText s = f.statusText;
        long now = System.currentTimeMillis();
        dev.lumora.social.model.FriendWorld world = social.client().world(f.profile.uuid);
        if (world != null) {
            return t("friend.world.line", world.version());
        }
        if (f.presence.online()) {
            return s != null && !s.text.isEmpty() && s.visible(now) ? s.text : presenceText(f.presence);
        }
        return f.lastSeen > 0 ? t("presence.seen", ago(f.lastSeen, now)) : presenceText(f.presence);
    }

    static void dot(HudGraphics g, Presence p, int x, int y, int ring) {
        g.fill(x - 1, y - 1, x + 4, y + 4, ring);
        g.fill(x, y, x + 3, y + 3, presenceColor(p));
    }

    /** BMP symbols that every Minecraft font can draw (unifont / unicode pages). */
    static String glyph(String icon) {
        return switch (icon == null ? "" : icon) {
            case "crown" -> "♛";
            case "shield" -> "☗"; // U+26E8 is missing in the font of 1.8.9 and 1.12.2
            case "sword" -> "⚔";
            case "star" -> "★";
            case "bow" -> "➶";
            case "pickaxe" -> "⚒"; // as is U+26CF
            case "heart" -> "❤";
            case "flame" -> "♨";
            case "bolt" -> "⚡";
            case "gem" -> "♦";
            case "flag" -> "⚑";
            default -> "●";
        };
    }

    static void groupTile(HudGraphics g, Group gr, int x, int y, int size) {
        groupTile(g, gr.icon, gr.color, x, y, size);
    }

    static void groupTile(HudGraphics g, String icon, int color, int x, int y, int size) {
        g.roundedRect(x, y, size, size, 3, (0x55 << 24) | color);
        String s = glyph(icon);
        g.text(s, x + (size - g.textWidth(s)) / 2 + 1, y + (size - 8) / 2, 0xFF000000 | color, false);
    }

    /** What an encrypted group is called; this device may not know it yet. */
    String groupName(Chats.Chat chat) {
        return chat == null || chat.name().isEmpty() ? t("chat.group.unnamed") : chat.name();
    }

    /** What a role of an encrypted group is called. */
    String role(Chats.Role r) {
        return !r.name().isEmpty() ? r.name() : switch (r.id()) {
            case Chats.OWNER -> t("role.owner");
            case Chats.ADMIN -> t("role.admin");
            case Chats.MODERATOR -> t("role.moderator");
            default -> t("role.member");
        };
    }

    /** The names of players, one after the other. */
    String names(List<String> players) {
        return players.stream().map(social.client()::nameOf).collect(java.util.stream.Collectors.joining(", "));
    }

    void badge(HudGraphics g, int n, int right, int y) {
        if (n <= 0) {
            return;
        }
        Cut s = cut(g, n > 99 ? "99+" : COUNTS[n], OPEN, false);
        int w = Math.max(11, s.width + 5);
        g.roundedRect(right - w, y, w, 10, 3, BADGE);
        g.text(s.text, right - w + (w - s.width) / 2 + 1, y + 1, 0xFFFFFFFF, false);
    }

    /** The picture of an emoji by its gemoji name; false (nothing drawn) for a name this version does not know. */
    boolean emoji(HudGraphics g, String name, int x, int y, int size) {
        EmojiRegistry r = social.emojis();
        EmojiRegistry.Emoji e = r == null || name.isEmpty() ? null : r.byName(name);
        if (e == null) {
            return false;
        }
        g.texture(r.sheet(e), x, y, size, size, r.u(e), r.v(e), r.cell(), r.cell(), r.sheetSize(), r.sheetSize());
        return true;
    }

    boolean button(HudGraphics g, int x, int y, int w, int h, String label, int fill, int fg, Runnable action) {
        boolean hover = over(x, y, w, h);
        if (!ButtonStyleModule.drawViewButton(g, this, label, x, y, w, h, hover)) {
            g.roundedRect(x, y, w, h, 3, hover ? brighten(fill) : fill);
        }
        Cut s = cut(g, label, w - 2, false);
        g.text(s.text, x + (w - s.width) / 2 + 1, y + (h - 8) / 2, fg, false);
        hit(x, y, x + w, y + h, action);
        return hover;
    }

    /** A button for something that cannot be undone: the first click asks, the second one within three seconds does it. */
    void danger(HudGraphics g, int x, int y, int w, int h, String key, String label, String question, Runnable action) {
        boolean asks = confirming(key);
        asking(g, x, y, w, h, key, asks ? question : label, asks ? DANGER_NOW : DANGER, asks ? TEXT : FAIL, action);
    }

    /** {@link #danger} for something the player only should not click by accident; {@code advised}: the better choice. */
    void sure(HudGraphics g, int x, int y, int w, int h, String key, String label, String question, boolean advised, Runnable action) {
        boolean asks = confirming(key);
        asking(g, x, y, w, h, key, asks ? question : label, asks ? SELECTED : advised ? LumoraTheme.accent() : SURFACE_2,
                advised && !asks ? 0xFF070B14 : TEXT, action);
    }

    private void asking(HudGraphics g, int x, int y, int w, int h, String key, String label, int fill, int fg, Runnable action) {
        button(g, x, y, w, h, label, fill, fg, () -> {
            if (confirmed(key)) {
                action.run();
            }
        });
    }

    /** A line with a switch. */
    void toggle(HudGraphics g, String label, boolean on, int x, int y, int w, Runnable action) {
        int bw = Math.min(64, (w - 16) / 3);
        small(g, label, x + 6, y + 5, w - 18 - bw, TEXT);
        onOff(g, on, x + w - 6 - bw, y + 1, bw, action);
    }

    void onOff(HudGraphics g, boolean on, int x, int y, int w, Runnable action) {
        button(g, x, y, w, 14, on ? t("alerts.on") : t("alerts.off"), on ? SELECTED : SURFACE_2, on ? OK : MUTED, action);
    }

    /** The name of one of {@link dev.lumora.social.Rules#INTERESTS}. */
    String interest(String id) {
        return switch (id) {
            case "survival" -> t("interest.survival");
            case "hardcore" -> t("interest.hardcore");
            case "building" -> t("interest.building");
            case "creative" -> t("interest.creative");
            case "redstone" -> t("interest.redstone");
            case "technical" -> t("interest.technical");
            case "exploring" -> t("interest.exploring");
            case "farming" -> t("interest.farming");
            case "modded" -> t("interest.modded");
            case "pvp" -> t("interest.pvp");
            case "bedwars" -> t("interest.bedwars");
            case "skywars" -> t("interest.skywars");
            case "skyblock" -> t("interest.skyblock");
            case "minigames" -> t("interest.minigames");
            case "parkour" -> t("interest.parkour");
            case "speedrun" -> t("interest.speedrun");
            case "roleplay" -> t("interest.roleplay");
            case "economy" -> t("interest.economy");
            case "events" -> t("interest.events");
            case "streaming" -> t("interest.streaming");
            default -> id;
        };
    }

    static int brighten(int argb) {
        int a = argb >>> 24;
        int r = Math.min(255, ((argb >> 16) & 0xFF) + 24);
        int gg = Math.min(255, ((argb >> 8) & 0xFF) + 24);
        int b = Math.min(255, (argb & 0xFF) + 24);
        return (a << 24) | (r << 16) | (gg << 8) | b;
    }

    void field(HudGraphics g, TextInput f, int x, int y, int w, int h, String placeholder) {
        boolean focused = focused(f);
        g.card(x, y, w, h, 3, SURFACE_2, focused ? LumoraTheme.accent() : BORDER);
        int tx = x + 5;
        int ty = y + (h - 8) / 2;
        int room = w - 10;
        boolean caret = focused && (System.currentTimeMillis() / 500) % 2 == 0;
        if (f.isEmpty()) {
            text(g, placeholder, tx, ty, room, DIM);
            if (caret) {
                g.fill(tx, ty - 1, tx + 1, ty + 9, TEXT);
            }
        } else {
            int cw = g.textWidth(f.before());
            int shift = Math.max(0, cw - room + 4);
            int left = Math.max(x + 2, clipX1);
            int top = Math.max(y + 1, clipY1);
            int right = Math.min(x + w - 2, clipX2);
            int bottom = Math.min(y + h - 1, clipY2);
            if (left < right && top < bottom) {
                boolean list = clipX2 != OPEN;
                if (list) {
                    g.disableScissor(); // old versions cannot nest them
                }
                g.enableScissor(left, top, right, bottom);
                g.text(f.shown(), tx - shift, ty, TEXT, false);
                if (caret) {
                    g.fill(tx - shift + cw, ty - 1, tx - shift + cw + 1, ty + 9, TEXT);
                }
                g.disableScissor();
                if (list) {
                    g.enableScissor(clipX1, clipY1, clipX2, clipY2);
                }
            }
        }
        hit(x, y, x + w, y + h, () -> focus(f == standard ? null : f)); // the standard field has it anyway
    }

    /** The heading of a part of a column; returns where its content starts. */
    static int section(HudGraphics g, String title, int x, int y) {
        small(g, title, x + 6, y + 4, MUTED);
        return y + 13;
    }

    /** Small text over several lines; returns the y below it. */
    int paragraph(HudGraphics g, String text, int x, int y, int w, int color) {
        List<String> lines = wrap(g, text, (int) (w / 0.75));
        for (int i = 0; i < lines.size(); i++) {
            small(g, lines.get(i), x, y, color);
            y += 8;
        }
        return y;
    }

    /** The lines of a text in a width, kept for the next frames. */
    List<String> wrap(HudGraphics g, String text, int max) {
        Lines first = wrapped.get(text);
        for (Lines l = first; l != null; l = l.next) {
            if (l.max == max) {
                return l.lines;
            }
        }
        List<String> out = new ArrayList<>();
        for (String para : text.split("\n", -1)) {
            StringBuilder line = new StringBuilder();
            for (String word : para.split(" ")) {
                String cand = line.length() == 0 ? word : line + " " + word;
                if (g.textWidth(cand) <= max) {
                    line.setLength(0);
                    line.append(cand);
                    continue;
                }
                if (line.length() > 0) {
                    out.add(line.toString());
                    line.setLength(0);
                }
                String w = word;
                while (w.length() > 1 && g.textWidth(w) > max) {
                    int cut = w.length() - 1;
                    while (cut > 1 && g.textWidth(w.substring(0, cut)) > max) {
                        cut--;
                    }
                    if (Character.isSurrogatePair(w.charAt(cut - 1), w.charAt(cut))) {
                        cut += cut > 1 ? -1 : 1; // never half a character
                    }
                    out.add(w.substring(0, cut));
                    w = w.substring(cut);
                }
                line.append(w);
            }
            out.add(line.toString());
        }
        if (wrappedCount >= KEPT) {
            wrapped.clear();
            wrappedCount = 0;
            first = null;
        }
        wrapped.put(text, new Lines(max, out, first));
        wrappedCount++;
        return out;
    }

    String members(int n) {
        String count = Integer.toString(n);
        return n == 1 ? t("members.one", count) : t("members.many", count);
    }

    /** Whether the account may not write now. */
    static boolean muted(SocialClient c) {
        long until = c.mutedUntil();
        return until < 0 || until > System.currentTimeMillis();
    }

    /** Why the player cannot write. */
    String mutedText(SocialClient c) {
        long until = c.mutedUntil();
        if (mutedText == null || until != mutedFor) {
            mutedFor = until;
            mutedText = texts.get(until < 0 ? new SocialText("account.muted", List.of(), "")
                    : new SocialText("account.muted_until", List.of(Long.toString(until)), ""));
        }
        return mutedText;
    }
}
