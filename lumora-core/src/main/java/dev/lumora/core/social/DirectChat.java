package dev.lumora.core.social;

import dev.lumora.api.render.HudGraphics;
import dev.lumora.core.theme.LumoraTheme;
import dev.lumora.core.ui.PopupMenu;
import dev.lumora.social.Conv;
import dev.lumora.social.Rules;
import dev.lumora.social.SocialClient;
import dev.lumora.social.e2ee.Chats;
import dev.lumora.social.e2ee.DeviceKeys;
import dev.lumora.social.model.Friend;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

/**
 * An encrypted direct chat: the messages, what can be done with one, the search, the pinned ones and choosing some for a
 * report. Everything comes ready from {@link Chats}; nothing here waits for the disk or the server.
 */
final class DirectChat {
    /** The pictures of the reactions 1 to 8, the same ones in the launcher (docs/social-e2ee/CHAT.md). */
    static final List<String> REACTIONS = List.of("+1", "heart", "joy", "open_mouth", "cry", "angry", "fire", "tada");
    private static final int ROW = 21;
    private static final int SEARCH_PAGE = 50;
    private static final long SEARCH_AFTER_MS = 300;
    private static final long SHOWN_MS = 1500;

    enum Mode { CHAT, SEARCH, PINS, REPORT }

    /** A message or (without one) a day, laid out for one width. {@code top} counts from the first one. */
    private record Item(Chats.Line line, String day, List<String> lines, String meta, int metaW, String quote, int width, int top, int h) {
    }

    private final SocialUi ui;
    private final SocialView view;
    private final FriendActions actions;
    private final TextInput field = new TextInput(Rules.MESSAGE_MAX, true);
    private final TextInput searchField = new TextInput(64);
    private String uuid;
    private String name = "";
    private Mode mode = Mode.CHAT;
    /** The message being answered or changed, null for none. */
    private Chats.Line quote;
    private Chats.Line editing;
    /** The message whose actions are shown. */
    private String chosen;
    /** What goes with a report, by id. */
    private final Map<String, Chats.Line> picked = new LinkedHashMap<>();
    /** A text that could not be stored: back into the field. */
    private final AtomicReference<String> returned = new AtomicReference<>();
    private String typed = "";

    private List<Item> items = List.of();
    private Chats.History made;
    private int madeWidth;
    private int madeState;
    private int total;
    private String firstId;
    /** Distance from the end. */
    private double scroll;
    private double listScroll;
    /** Goes there as soon as it is loaded. */
    private String target;
    private String shown;
    private long shownUntil;

    private String notice;
    private int noticeColor;
    private int noticeMade;
    private boolean writable;

    private volatile List<Chats.Line> found = List.of();
    private volatile boolean foundAll = true;
    private volatile boolean searching;
    private String asked = "";
    private String lastQuery = "";
    private long queryAt;
    private int x1, y1, x2, y2;
    private int origin;

    DirectChat(SocialUi ui, SocialView view, FriendActions actions) {
        this.ui = ui;
        this.view = view;
        this.actions = actions;
        field.enter = this::send;
        searchField.enter = this::search;
    }

    TextInput input() {
        return field;
    }

    void show(String player, String playerName) {
        name = playerName;
        if (player.equals(uuid)) {
            return;
        }
        uuid = player;
        field.clear();
        typed = "";
        returned.set(null);
        quote = null;
        editing = null;
        chosen = null;
        target = null;
        shown = null;
        made = null;
        items = List.of();
        firstId = null;
        scroll = 0;
        noticeMade = 0;
        mode(Mode.CHAT);
    }

    void mode(Mode m) {
        mode = m;
        chosen = null;
        listScroll = 0;
        picked.clear();
        searchField.clear();
        found = List.of();
        foundAll = true;
        asked = "";
        lastQuery = "";
        ui.focus(null);
    }

    private Chats chats() {
        return ui.social.client().chats();
    }

    // ------------------------------------------------------------------ below the messages

    /** Draws what is written in and what stands above it; returns where the messages end. */
    int composer(HudGraphics g, SocialClient c, boolean friend, int x, int y, int w, int h) {
        int iy = y + h - 21;
        ui.standard = null;
        switch (mode) {
            case SEARCH -> {
                ui.standard = searchField;
                ui.field(g, searchField, x + 6, iy, w - 12 - 54, 16, ui.t("chat.search.hint"));
                back(g, x + w - 56, iy);
                return iy - 3;
            }
            case PINS -> {
                back(g, x + w - 56, iy);
                return iy - 3;
            }
            case REPORT -> {
                SocialUi.small(g, ui.t("chat.report.chosen", picked.size() + "/" + SocialClient.REPORT_MESSAGES_MAX), x + 8, iy + 5, SocialUi.MUTED);
                boolean some = !picked.isEmpty();
                ui.button(g, x + w - 114, iy, 54, 16, ui.t("chat.report.next"), some ? LumoraTheme.accent() : SocialUi.SURFACE_2,
                        some ? 0xFF070B14 : SocialUi.DIM, this::report);
                back(g, x + w - 56, iy);
                return iy - 3;
            }
            default -> {
            }
        }
        notice(c);
        int top = iy;
        if (SocialUi.muted(c)) {
            g.card(x + 6, iy, w - 12, 16, 3, SocialUi.SURFACE_2, SocialUi.WARN);
            ui.small(g, ui.mutedText(c), x + 11, iy + 5, w - 22, SocialUi.WARN);
        } else if (writable) {
            String lost = returned.getAndSet(null);
            if (lost != null && field.isEmpty()) {
                field.set(lost);
            }
            field.max = Math.min(Rules.MESSAGE_MAX, c.limits().message());
            ui.standard = field;
            ui.field(g, field, x + 6, iy, w - 12 - 20, 16, friend ? ui.t("chat.write.encrypted") : ui.t("chat.no_friends"));
            ui.button(g, x + w - 6 - 17, iy, 17, 16, editing != null ? "✔" : "➤", LumoraTheme.accent(), 0xFF070B14, this::send);
            String now = field.value();
            if (!now.equals(typed)) {
                typed = now;
                if (field.edited && !now.isEmpty() && editing == null) {
                    c.typing(uuid);
                }
            }
            Chats.Line about = editing != null ? editing : quote;
            if (about != null) {
                top -= 13;
                g.fill(x + 6, top, x + 8, top + 11, LumoraTheme.accent());
                ui.small(g, (editing != null ? ui.t("chat.editing") : ui.t("chat.replying", who(about.mine()))) + "  " + flat(about.text()),
                        x + 12, top + 3, w - 40, SocialUi.MUTED);
                ui.button(g, x + w - 6 - 17, top, 17, 11, "✕", SocialUi.SURFACE_2, SocialUi.MUTED, this::cancel);
            }
        } else {
            top = iy + 18;
        }
        if (notice != null) {
            int lines = ui.wrap(g, notice, (int) ((w - 16) / 0.75)).size();
            top -= lines * 8 + 3;
            ui.paragraph(g, notice, x + 8, top, w - 16, noticeColor);
        }
        return top - 3;
    }

    private void back(HudGraphics g, int x, int y) {
        ui.button(g, x, y, 50, 16, ui.t("chat.back"), SocialUi.SURFACE_2, SocialUi.TEXT, () -> mode(Mode.CHAT));
    }

    private void cancel() {
        if (editing != null) {
            field.clear();
        }
        editing = null;
        quote = null;
    }

    /** What is in the way of writing, in words; made again only after a change. */
    private void notice(SocialClient c) {
        if (noticeMade == ui.state()) {
            return;
        }
        noticeMade = ui.state();
        notice = null;
        noticeColor = SocialUi.WARN;
        DeviceKeys.State s = c.keys() == null ? DeviceKeys.State.OFF : c.keys().status().state();
        writable = s != DeviceKeys.State.OFF && s != DeviceKeys.State.LOADING && s != DeviceKeys.State.NO_IDENTITY;
        Chats chats = c.chats();
        Chats.Chat chat = chats == null ? null : chats.chat(uuid);
        if (c.keys() == null) {
            notice = ui.t("keys.off.launcher");
        } else if (s != DeviceKeys.State.READY && s != DeviceKeys.State.OFFLINE && s != DeviceKeys.State.SIGNING_IN) {
            notice = SettingsPane.text(ui, c.keys().status());
        } else if (c.status() == SocialClient.Status.ONLINE && !c.can(Chats.CAP)) {
            notice = ui.t("chat.old_server");
        } else if (chat != null && chat.problem() != null) {
            notice = switch (chat.problem()) {
                case NO_DEVICE -> ui.t("chat.problem.no_device", name);
                case NO_IDENTITY -> ui.t("chat.problem.no_identity", name);
                case CHANGED -> ui.t("chat.problem.changed", name);
                case OWN -> ui.t("chat.problem.own");
            };
        } else if (chat != null && chat.held() > 0) {
            notice = ui.t("chat.held", Integer.toString(chat.held()));
        } else if (c.status() != SocialClient.Status.ONLINE) {
            notice = ui.t("chat.waits");
            noticeColor = SocialUi.MUTED;
        }
    }

    private void send() {
        SocialClient c = ui.social.client();
        String text = field.value();
        if (text.isBlank() || !writable) {
            return;
        }
        if (SocialUi.muted(c)) {
            ui.toast(ui.mutedText(c));
            return;
        }
        if (c.friend(uuid) == null) {
            ui.toast(ui.t("chat.friends_only"));
            return;
        }
        Chats.Line change = editing;
        (change != null ? chats().edit(uuid, change.id(), text) : chats().say(uuid, text, quote == null ? null : quote.id(), false))
                .whenComplete((r, e) -> {
                    if (e != null) {
                        ui.toastFailure(e);
                        if (change == null) {
                            returned.set(text);
                        }
                    }
                });
        field.clear();
        typed = "";
        quote = null;
        editing = null;
        scroll = change == null ? 0 : scroll;
    }

    // ------------------------------------------------------------------ the messages

    private String who(boolean mine) {
        return mine ? ui.t("chat.you") : name;
    }

    private static String flat(String text) {
        return text.replace('\n', ' ');
    }

    private String text(Chats.Line m) {
        return switch (m.kind()) {
            case TEXT -> m.text();
            case NEWER -> ui.t("chat.newer");
            case UNREADABLE -> ui.t("chat.unreadable");
            case DELETED -> ui.t("chat.deleted");
        };
    }

    private void layout(HudGraphics g, Chats.History h, int w) {
        if (h == made && w == madeWidth && ui.state() == madeState) {
            return;
        }
        made = h;
        madeWidth = w;
        madeState = ui.state();
        int max = Math.max(60, (int) ((w - 12) * 0.78));
        List<Item> l = new ArrayList<>(h.lines().size() + 8);
        LocalDate lastDay = null;
        int top = 4;
        for (Chats.Line m : h.lines()) {
            var when = Instant.ofEpochMilli(m.at()).atZone(ZoneId.systemDefault());
            LocalDate d = when.toLocalDate();
            if (!d.equals(lastDay)) {
                String day = ChatPane.dayLabel(ui, d);
                l.add(new Item(null, day, List.of(), "", SocialUi.smallWidth(g, day), null, 0, top, 14));
                top += 14;
                lastDay = d;
            }
            List<String> lines = ui.wrap(g, text(m), max - 10);
            String marks = !m.mine() || m.kind() == Chats.Kind.DELETED ? "" : switch (m.state()) {
                case WAITING -> " …";
                case FAILED -> " !";
                case SENT -> m.read() ? " ✔✔" : " ✔";
            };
            String meta = (m.pinned() ? "⚑ " : "") + (m.edited() ? ui.t("chat.edited") + " · " : "") + ChatPane.TIME.format(when) + marks;
            int metaW = SocialUi.smallWidth(g, meta);
            String q = m.quote() == null ? null : who(m.quote().mine()) + ": "
                    + (m.quote().text() == null ? ui.t("chat.quote.gone") : flat(m.quote().text()));
            int width = metaW;
            for (String s : lines) {
                width = Math.max(width, g.textWidth(s));
            }
            if (q != null) {
                width = Math.max(width, Math.min(max - 10, SocialUi.smallWidth(g, q) + 5));
            }
            if (m.forwarded()) {
                width = Math.max(width, SocialUi.smallWidth(g, ui.t("chat.forwarded")));
            }
            int height = 2 + (m.forwarded() ? 8 : 0) + (q == null ? 0 : 10) + lines.size() * 10 + 9
                    + (m.reaction() + m.theirs() > 0 ? 9 : 0) + (m.state() == Chats.Delivery.FAILED ? 9 : 0);
            l.add(new Item(m, null, lines, meta, metaW, q, Math.min(max, width + 10), top, height));
            top += height;
        }
        String first = h.lines().isEmpty() ? null : h.lines().get(0).id();
        if (scroll > 0 && first != null && first.equals(firstId)) {
            scroll += top + 4 - total; // a new one below: what is being read stays in its place
        }
        firstId = first;
        total = top + 4;
        items = l;
    }

    void messages(HudGraphics g, int ax1, int ay1, int ax2, int ay2) {
        x1 = ax1;
        y1 = ay1;
        x2 = ax2;
        y2 = ay2;
        if (mode == Mode.SEARCH) {
            search(g);
            return;
        }
        Chats chats = chats();
        Chats.History h = chats == null ? null : chats.history(uuid);
        if (h == null || h.lines().isEmpty() && h.complete()) {
            String s = h == null && writable ? ui.t("chat.loading") : ui.t("chat.empty.encrypted");
            List<String> lines = h == null && !writable ? List.of() : ui.wrap(g, s, Math.max(60, x2 - x1 - 24));
            for (int i = 0; i < lines.size(); i++) {
                ui.centered(g, lines.get(i), x1, y1 + 20 + i * 11, x2 - x1, SocialUi.MUTED);
            }
            return;
        }
        if (mode == Mode.PINS) {
            list(g, h.pins(), ui.t("chat.pins.none"), true);
            return;
        }
        layout(g, h, x2 - x1);
        int max = Math.max(0, total - (y2 - y1));
        go(chats, h, max);
        scroll = Math.max(0, Math.min(max, scroll));
        if (scroll >= max - 2) {
            chats.older();
        }
        origin = y1 - (max - (int) scroll);
        ui.clip(g, x1, y1, x2, y2);
        Item open = null;
        for (int i = first(y1 - origin); i < items.size(); i++) {
            Item it = items.get(i);
            if (origin + it.top >= y2) {
                break;
            }
            if (it.line == null) {
                day(g, it);
            } else {
                bubble(g, it);
                if (it.line.id().equals(chosen)) {
                    open = it;
                }
            }
        }
        if (open != null && mode == Mode.CHAT) {
            bar(g, open);
        }
        ui.unclip(g);
        if (scroll > 30) {
            ui.button(g, x2 - 22, y2 - 16, 16, 13, "▾", SocialUi.SURFACE_2, SocialUi.TEXT, () -> scroll = 0);
        }
    }

    /** The first one that ends below {@code y}; a long history costs no more than a short one. */
    private int first(int y) {
        int low = 0;
        int high = items.size();
        while (low < high) {
            int mid = (low + high) >>> 1;
            if (items.get(mid).top + items.get(mid).h <= y) {
                low = mid + 1;
            } else {
                high = mid;
            }
        }
        return low;
    }

    /** Scrolls to the message somebody looks for, and loads until it is there. */
    private void go(Chats chats, Chats.History h, int max) {
        if (target == null) {
            return;
        }
        for (Item it : items) {
            if (it.line != null && it.line.id().equals(target)) {
                scroll = max - (it.top + it.h / 2.0 - (y2 - y1) / 2.0);
                shown = target;
                shownUntil = System.currentTimeMillis() + SHOWN_MS;
                target = null;
                return;
            }
        }
        if (h.complete()) {
            target = null;
            ui.toast(ui.t("chat.gone"));
        } else {
            chats.older();
        }
    }

    private void jump(String id) {
        mode(Mode.CHAT);
        target = id;
    }

    private void day(HudGraphics g, Item it) {
        int y = origin + it.top;
        int cx = (x1 + x2) / 2;
        g.fill(x1 + 16, y + 6, cx - it.metaW / 2 - 6, y + 7, SocialUi.BORDER);
        g.fill(cx + it.metaW / 2 + 6, y + 6, x2 - 16, y + 7, SocialUi.BORDER);
        SocialUi.small(g, it.day, cx - it.metaW / 2, y + 3, SocialUi.MUTED);
    }

    private int left(Item it) {
        return it.line.mine() ? x2 - 6 - it.width : x1 + 6;
    }

    private void bubble(HudGraphics g, Item it) {
        Chats.Line m = it.line;
        int x = left(it);
        int y = origin + it.top + 2;
        boolean failed = m.state() == Chats.Delivery.FAILED;
        boolean reacted = m.reaction() + m.theirs() > 0;
        int h = it.h - 2 - (reacted ? 9 : 0) - (failed ? 9 : 0);
        boolean marked = mode == Mode.REPORT ? picked.containsKey(m.id()) : m.id().equals(chosen)
                || m.id().equals(shown) && System.currentTimeMillis() < shownUntil;
        if (marked) {
            g.roundedRect(x - 1, y - 1, it.width + 2, h + 2, 5, LumoraTheme.accent());
        }
        g.roundedRect(x, y, it.width, h, 4, failed ? 0xFF5A1F24 : m.mine() ? SocialUi.OWN : SocialUi.SURFACE_2);
        ui.hit(x, y, x + it.width, y + h, () -> clicked(m));
        int yy = y + 3;
        if (m.forwarded()) {
            SocialUi.small(g, ui.t("chat.forwarded"), x + 5, yy, m.mine() ? 0xFFC4D3EA : SocialUi.MUTED);
            yy += 8;
        }
        if (it.quote != null) {
            g.fill(x + 5, yy, x + 6, yy + 8, LumoraTheme.accent());
            ui.small(g, it.quote, x + 9, yy + 1, it.width - 14, m.mine() ? 0xFFC4D3EA : SocialUi.MUTED);
            String to = m.quote().id();
            if (mode == Mode.CHAT) {
                ui.hit(x + 4, yy, x + it.width - 4, yy + 9, () -> target = to);
            }
            yy += 10;
        }
        int color = m.kind() == Chats.Kind.TEXT ? SocialUi.TEXT : SocialUi.MUTED;
        for (String l : it.lines) {
            g.text(l, x + 5, yy, color, false);
            yy += 10;
        }
        SocialUi.small(g, it.meta, x + it.width - 4 - it.metaW, y + h - 7, failed ? SocialUi.FAIL : m.mine() ? 0xFFC4D3EA : SocialUi.MUTED);
        yy = y + h;
        if (reacted) {
            int n = m.reaction() > 0 && m.theirs() > 0 ? 2 : 1;
            int w = n * 11 + 4;
            int rx = m.mine() ? x + it.width - w - 3 : x + 3;
            g.roundedRect(rx, yy - 2, w, 11, 4, SocialUi.SELECTED);
            int ex = rx + 3;
            if (m.theirs() > 0) {
                reaction(g, m.theirs(), ex, yy - 1, 9);
                ex += 11;
            }
            if (m.reaction() > 0) {
                reaction(g, m.reaction(), ex, yy - 1, 9);
            }
            yy += 9;
        }
        if (failed) {
            String tip = ui.t("chat.not_sent");
            int tw = SocialUi.smallWidth(g, tip);
            SocialUi.small(g, tip, x + it.width - tw, yy + 2, SocialUi.FAIL);
            ui.hit(x + it.width - tw, yy, x + it.width, yy + 9, () -> ui.run(chats().retry(uuid, m.id()), null));
        }
    }

    private void reaction(HudGraphics g, int code, int x, int y, int size) {
        if (code <= REACTIONS.size() && !ui.emoji(g, REACTIONS.get(code - 1), x, y, size)) {
            SocialUi.small(g, Integer.toString(code), x + 2, y + 2, SocialUi.TEXT); // the pictures are still being loaded
        }
    }

    private void clicked(Chats.Line m) {
        if (mode == Mode.REPORT) {
            if (picked.remove(m.id()) == null && m.kind() == Chats.Kind.TEXT) {
                if (picked.size() >= SocialClient.REPORT_MESSAGES_MAX) {
                    ui.toast(ui.t("chat.report.full", Integer.toString(SocialClient.REPORT_MESSAGES_MAX)));
                } else {
                    picked.put(m.id(), m);
                }
            }
            return;
        }
        chosen = m.id().equals(chosen) ? null : m.id();
    }

    private static boolean sent(Chats.Line m) {
        return m.kind() == Chats.Kind.TEXT && m.state() == Chats.Delivery.SENT;
    }

    /** The reactions and the menu of the chosen message, above it or, at the upper end, below. */
    private void bar(HudGraphics g, Item it) {
        Chats.Line m = it.line;
        boolean reactions = sent(m);
        int w = (reactions ? REACTIONS.size() * 14 : 0) + 18;
        int x = Math.max(x1 + 2, Math.min(x2 - 2 - w, m.mine() ? x2 - 6 - w : x1 + 6));
        int top = origin + it.top + 2;
        int y = top - 15 >= y1 ? top - 15 : Math.min(y2 - 16, top + it.h - 2);
        g.card(x, y, w, 15, 4, SocialUi.SURFACE, LumoraTheme.accent());
        ui.hit(x, y, x + w, y + 15, () -> { });
        int ex = x + 2;
        if (reactions) {
            for (int i = 1; i <= REACTIONS.size(); i++) {
                int code = i;
                if (m.reaction() == i || ui.over(ex, y + 1, 13, 13)) {
                    g.roundedRect(ex, y + 1, 13, 13, 3, SocialUi.SELECTED);
                }
                reaction(g, i, ex + 1, y + 2, 11);
                ui.hit(ex, y, ex + 14, y + 15, () -> {
                    chosen = null;
                    ui.run(chats().react(uuid, m.id(), m.reaction() == code ? 0 : code), null);
                });
                ex += 14;
            }
        }
        ui.button(g, ex + 1, y + 2, 13, 11, "⋯", SocialUi.SURFACE_2, SocialUi.TEXT, () -> menu(m));
    }

    // ------------------------------------------------------------------ what can be done

    private void menu(Chats.Line m) {
        chosen = null;
        PopupMenu menu = actions.open();
        String id = m.id();
        if (sent(m)) {
            menu.add(PopupMenu.Item.of(ui.t("chat.reply"), () -> {
                cancel();
                quote = m;
            }));
            if (m.mine()) {
                menu.add(PopupMenu.Item.of(ui.t("chat.edit"), () -> {
                    quote = null;
                    editing = m;
                    field.set(m.text());
                }));
            }
            menu.add(PopupMenu.Item.of(m.pinned() ? ui.t("chat.unpin") : ui.t("chat.pin"),
                    () -> ui.run(chats().pin(uuid, id, !m.pinned()), null)));
        }
        if (m.kind() == Chats.Kind.TEXT) {
            menu.add(PopupMenu.Item.of(ui.t("chat.forward"), () -> forward(m)));
            if (!m.mine() && ui.social.client().can("report")) {
                menu.add(PopupMenu.Item.of(ui.t("chat.report"), () -> {
                    mode(Mode.REPORT);
                    picked.put(id, m);
                }));
            }
        }
        if (m.state() == Chats.Delivery.FAILED) {
            menu.add(PopupMenu.Item.of(ui.t("chat.retry"), () -> ui.run(chats().retry(uuid, id), null)));
        }
        menu.add(PopupMenu.Item.separator());
        if (m.mine() && sent(m)) {
            menu.add(PopupMenu.Item.of(ui.t("chat.delete"), () -> actions.ask(ui.t("chat.delete.confirm", name),
                    () -> ui.run(chats().delete(uuid, id), null))));
        }
        menu.add(PopupMenu.Item.of(ui.t("chat.forget"), () -> actions.ask(ui.t("chat.forget.confirm"),
                () -> ui.run(chats().forget(uuid, id), null))));
    }

    private void forward(Chats.Line m) {
        PopupMenu menu = actions.open();
        menu.add(PopupMenu.Item.header(ui.t("chat.forward.to")));
        for (Friend f : ui.social.client().friends()) {
            String to = f.profile.uuid;
            menu.add(PopupMenu.Item.of(f.profile.name, () -> ui.run(chats().say(to, m.text(), null, true),
                    to.equals(uuid) ? null : ui.t("chat.forward.done", f.profile.name))));
        }
    }

    /** What can be done with the whole chat, for the menu at its head. */
    void chatMenu(SocialClient c, Runnable old) {
        PopupMenu menu = actions.open();
        String conv = Conv.dm(c.self().uuid, uuid);
        String player = uuid;
        menu.add(PopupMenu.Item.header(name));
        if (writable) {
            menu.add(PopupMenu.Item.of(ui.t("chat.search"), () -> mode(Mode.SEARCH)));
            menu.add(PopupMenu.Item.of(ui.t("chat.pins"), () -> mode(Mode.PINS)));
        }
        if (c.conversation(conv) != null && c.conversation(conv).last != null) {
            menu.add(PopupMenu.Item.of(ui.t("chat.plain"), old));
        }
        if (c.can(Chats.CAP)) {
            boolean away = c.archived(conv);
            menu.add(PopupMenu.Item.of(away ? ui.t("chat.unarchive") : ui.t("chat.archive"), () -> ui.run(c.archive(conv, !away), null)));
        }
        if (writable) {
            if (c.can("report")) {
                menu.add(PopupMenu.Item.of(ui.t("chat.report"), () -> mode(Mode.REPORT)));
            }
            menu.add(PopupMenu.Item.separator());
            menu.add(PopupMenu.Item.of(ui.t("chat.forget_all"), () -> actions.ask(ui.t("chat.forget_all.confirm"),
                    () -> ui.run(chats().forget(player, null), null))));
        }
    }

    private void report() {
        if (!picked.isEmpty()) {
            List<Chats.Line> said = picked.values().stream().sorted((a, b) -> Long.compare(a.n(), b.n())).toList();
            mode(Mode.CHAT);
            view.report(uuid, name, said);
        }
    }

    // ------------------------------------------------------------------ search and pinned ones

    private void search(HudGraphics g) {
        String now = searchField.value().strip();
        long time = System.currentTimeMillis();
        if (!now.equals(lastQuery)) {
            lastQuery = now;
            queryAt = time + SEARCH_AFTER_MS;
        } else if (!now.equals(asked) && time >= queryAt) {
            search();
        }
        list(g, found, asked.isEmpty() ? ui.t("chat.search.where") : searching ? ui.t("chat.loading") : ui.t("chat.search.none"), foundAll);
    }

    private void search() {
        String q = searchField.value().strip();
        if (q.equals(asked)) {
            return;
        }
        asked = q;
        found = List.of();
        foundAll = true;
        listScroll = 0;
        if (!q.isEmpty()) {
            more();
        }
    }

    /** The next part of what was found. */
    private void more() {
        String q = asked;
        String player = uuid;
        List<Chats.Line> before = found;
        searching = true;
        foundAll = true; // one part at a time
        chats().search(player, q, before.isEmpty() ? 0 : before.get(before.size() - 1).n()).whenComplete((l, e) -> {
            if (!q.equals(asked) || !player.equals(uuid)) {
                return; // something else is looked for by now
            }
            searching = false;
            if (e != null) {
                ui.toastFailure(e);
                return;
            }
            List<Chats.Line> all = new ArrayList<>(before);
            all.addAll(l);
            found = List.copyOf(all);
            foundAll = l.size() < SEARCH_PAGE;
        });
    }

    private void list(HudGraphics g, List<Chats.Line> lines, String empty, boolean complete) {
        if (lines.isEmpty()) {
            List<String> l = ui.wrap(g, empty, Math.max(60, x2 - x1 - 24));
            for (int i = 0; i < l.size(); i++) {
                ui.centered(g, l.get(i), x1, y1 + 20 + i * 11, x2 - x1, SocialUi.MUTED);
            }
            return;
        }
        int max = Math.max(0, lines.size() * ROW - (y2 - y1));
        listScroll = Math.max(0, Math.min(max, listScroll));
        if (!complete && listScroll >= max - 2) {
            more();
        }
        ui.clip(g, x1, y1, x2, y2);
        int y = y1 - (int) listScroll % ROW;
        for (int i = (int) listScroll / ROW; i < lines.size() && y < y2; i++, y += ROW) {
            Chats.Line m = lines.get(i);
            if (ui.over(x1, y, x2 - x1, ROW)) {
                g.roundedRect(x1 + 3, y + 1, x2 - x1 - 6, ROW - 2, 3, 0x6616213A);
            }
            var when = Instant.ofEpochMilli(m.at()).atZone(ZoneId.systemDefault());
            ui.small(g, who(m.mine()) + " · " + ui.date(m.at()) + ", " + ChatPane.TIME.format(when), x1 + 7, y + 3, x2 - x1 - 14, SocialUi.MUTED);
            ui.text(g, flat(text(m)), x1 + 7, y + 11, x2 - x1 - 14, SocialUi.TEXT);
            ui.hit(x1, y, x2, y + ROW, () -> jump(m.id()));
        }
        ui.unclip(g);
    }

    // ------------------------------------------------------------------ input

    /** The right mouse button. */
    void menu(double x, double y) {
        if (mode != Mode.CHAT || x < x1 || x >= x2 || y < y1 || y >= y2 || items.isEmpty()) {
            return;
        }
        int i = first((int) y - origin);
        Item it = i < items.size() ? items.get(i) : null;
        if (it != null && it.line != null && x >= left(it) && x < left(it) + it.width) {
            menu(it.line);
        }
    }

    boolean scrolled(double x, double y, double delta) {
        if (x < x1 || x >= x2 || y < y1 || y >= y2) {
            return false;
        }
        scroll(delta * 20);
        return true;
    }

    void scroll(double by) {
        if (mode == Mode.SEARCH || mode == Mode.PINS) {
            listScroll -= by;
        } else {
            scroll = Math.max(0, scroll + by);
        }
    }

    /** Escape: true if there was something to end here. */
    boolean back() {
        if (chosen != null) {
            chosen = null;
        } else if (mode != Mode.CHAT) {
            mode(Mode.CHAT);
        } else if (quote != null || editing != null) {
            cancel();
        } else {
            return false;
        }
        return true;
    }
}
