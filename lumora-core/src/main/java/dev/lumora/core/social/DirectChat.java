package dev.lumora.core.social;

import dev.lumora.api.render.HudGraphics;
import dev.lumora.core.chat.emoji.EmojiPanel;
import dev.lumora.core.chat.emoji.EmojiRegistry;
import dev.lumora.core.theme.LumoraTheme;
import dev.lumora.core.ui.PopupMenu;
import dev.lumora.social.Conv;
import dev.lumora.social.Rules;
import dev.lumora.social.SocialClient;
import dev.lumora.social.e2ee.Chats;
import dev.lumora.social.e2ee.DeviceKeys;
import dev.lumora.social.model.Circle;
import dev.lumora.social.model.Friend;
import dev.lumora.social.model.GroupInvite;
import dev.lumora.social.model.Profile;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

/**
 * An encrypted chat with a friend or in a group: the messages, what can be done with one, the search, the pinned ones and choosing some for a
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

    /** After so long a pause a member is named again. */
    private static final long RUN_MS = 300_000;
    /** Where messages of others start in a group, beside the face. */
    private static final int FACE = 27;
    private static final int SUGGESTIONS = 5;

    /** Who wrote what follows, in a group; {@code role} is null for a simple member. */
    private record Head(String name, int color, String role, int roleX, int roleColor) {
    }

    /** A name in the text that stands out. */
    private record Mark(int line, int x, String text) {
    }

    /** A reaction and, from two on, how many have it. */
    private record Chip(int code, String count, int x, boolean own) {
    }

    /** A message or (without one) a day, laid out for one width. {@code top} counts from the first one. */
    private record Item(Chats.Line line, String day, Head head, List<String> lines, List<Mark> marks, List<Chip> chips, int chipsW, String meta,
            int metaW, String quote, int width, int top, int h, MessageParts.Layout parts, List<Emotes.Piece> pieces) {
        Item(String text, int width, int top) {
            this(null, text, null, List.of(), List.of(), List.of(), 0, "", width, null, 0, top, 14, MessageParts.Layout.NONE, List.of());
        }
    }

    private final SocialUi ui;
    private final SocialView view;
    private final FriendActions actions;
    private final TextInput field = new TextInput(Rules.MESSAGE_MAX, true);
    private final TextInput searchField = new TextInput(64);
    /** The friend, or the group. */
    private String uuid;
    private boolean group;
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
    private final Attachments attached;
    private final MessageParts parts;
    /** The emotes to choose from while they are open, else null. */
    private EmojiPanel panel;
    private int panelX, panelY;
    /** The whole pane, for what lies over it. */
    private int ax, ay, aw, ah;

    private List<Item> items = List.of();
    private Chats.History made;
    private int madeWidth;
    private int madeState;
    private boolean madeEmotes;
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
    /** The player is no longer in the group. */
    private boolean gone;
    /** The chat as the last look found it, null if there never was a message. */
    private Chats.Chat about;

    /** Members for the name behind an @ that is being typed. */
    private List<Profile> suggested = List.of();
    private String suggestedFor = "";
    private int suggestedMade;
    /** What was typed when the player did not want them. */
    private String unwanted;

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
        this.attached = new Attachments(ui, returned);
        this.parts = new MessageParts(ui, view::copy);
        field.enter = this::send;
        searchField.enter = this::search;
    }

    TextInput input() {
        return field;
    }

    /** @param chat a friend or, with {@code inGroup}, an encrypted group */
    void show(String chat, String title, boolean inGroup) {
        name = title;
        if (chat.equals(uuid)) {
            return;
        }
        uuid = chat;
        group = inGroup;
        suggested = List.of();
        suggestedFor = "";
        unwanted = null;
        field.clear();
        typed = "";
        returned.set(null);
        attached.show(chat);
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
        if (mode != Mode.CHAT || !group) {
            suggested = List.of();
        }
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
                boolean some = accused() != null;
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
            boolean more = editing == null && Attachments.possible(c);
            int fx = x + 6 + (more ? 20 : 0);
            if (more) {
                ui.button(g, x + 6, iy, 17, 16, "+", SocialUi.SURFACE_2, SocialUi.TEXT, attached::choose);
                attached.menu(actions);
            }
            ui.button(g, x + w - 6 - 37, iy, 17, 16, "☺", SocialUi.SURFACE_2, SocialUi.TEXT, this::emotes);
            ui.field(g, field, fx, iy, x + w - 6 - 40 - fx, 16, friend ? ui.t("chat.write.encrypted") : ui.t("chat.no_friends"));
            ui.button(g, x + w - 6 - 17, iy, 17, 16, editing != null ? "✔" : "➤", LumoraTheme.accent(), 0xFF070B14, this::send);
            String now = field.value();
            if (!now.equals(typed)) {
                typed = now;
                if (field.edited && !now.isEmpty() && editing == null) {
                    c.typing(uuid);
                }
            }
            if (group) {
                suggest(c);
            }
            Chats.Line on = editing != null ? editing : quote;
            if (on != null) {
                top -= 13;
                g.fill(x + 6, top, x + 8, top + 11, LumoraTheme.accent());
                ui.small(g, (editing != null ? ui.t("chat.editing") : ui.t("chat.replying", who(on))) + "  " + flat(said(on)),
                        x + 12, top + 3, w - 40, SocialUi.MUTED);
                ui.button(g, x + w - 6 - 17, top, 17, 11, "✕", SocialUi.SURFACE_2, SocialUi.MUTED, this::cancel);
            }
            if (editing == null) {
                top = attached.render(g, x + 6, top, w - 12, now);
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
        Chats chats = c.chats();
        Chats.Chat chat = chats == null ? null : chats.chat(uuid);
        about = chat;
        gone = group && c.status() == SocialClient.Status.ONLINE && c.can(Chats.CAP_GROUPS) ? c.circle(uuid) == null
                : chat != null && chat.gone();
        writable = !gone && s != DeviceKeys.State.OFF && s != DeviceKeys.State.LOADING && s != DeviceKeys.State.NO_IDENTITY;
        if (gone) {
            notice = ui.t("chat.group.gone");
            noticeColor = SocialUi.MUTED;
        } else if (c.keys() == null) {
            notice = ui.t("keys.off.launcher");
        } else if (s != DeviceKeys.State.READY && s != DeviceKeys.State.OFFLINE && s != DeviceKeys.State.SIGNING_IN) {
            notice = SettingsPane.text(ui, c.keys().status());
        } else if (c.status() == SocialClient.Status.ONLINE && !c.can(group ? Chats.CAP_GROUPS : Chats.CAP)) {
            notice = ui.t("chat.old_server");
        } else if (group && chat != null && chat.problem() != null) {
            notice = switch (chat.problem()) {
                case NO_DEVICE -> ui.t("client.group_no_device");
                case NO_IDENTITY -> ui.t("chat.group.no_identity", ui.names(chat.who()));
                case CHANGED -> ui.t("chat.group.changed", ui.names(chat.who()));
                case OWN -> ui.t("chat.problem.own");
                case OUTSIDE -> ui.t("chat.group.outside");
            };
        } else if (chat != null && chat.problem() != null) {
            notice = switch (chat.problem()) {
                case NO_DEVICE -> ui.t("chat.problem.no_device", name);
                case NO_IDENTITY -> ui.t("chat.problem.no_identity", name);
                case CHANGED -> ui.t("chat.problem.changed", name);
                case OWN -> ui.t("chat.problem.own");
                case OUTSIDE -> ui.t("chat.waits"); // only in groups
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
        boolean files = editing == null && !attached.isEmpty();
        if (text.isBlank() && !files || !writable) {
            return;
        }
        if (SocialUi.muted(c)) {
            ui.toast(ui.mutedText(c));
            return;
        }
        if (!group && c.friend(uuid) == null) {
            ui.toast(ui.t("chat.friends_only"));
            return;
        }
        Chats.Line change = editing;
        String answered = quote == null ? null : quote.id();
        if (files) {
            if (!attached.send(c, text, answered, named(text, c))) {
                return;
            }
        } else {
            (change != null ? chats().edit(uuid, change.id(), text) : chats().say(uuid, text, answered, named(text, c), attached.card(text)))
                    .whenComplete((r, e) -> {
                        if (e != null) {
                            ui.toastFailure(e);
                            if (change == null) {
                                returned.set(text);
                            }
                        }
                    });
            if (change == null) {
                attached.sent();
            }
        }
        field.clear();
        typed = "";
        quote = null;
        editing = null;
        scroll = change == null ? 0 : scroll;
    }

    // ------------------------------------------------------------------ emotes and what lies over the pane

    private void emotes() {
        EmojiRegistry r = ui.social.emojis();
        if (r == null) {
            return; // being loaded
        }
        EmojiPanel opened = new EmojiPanel(r, List::of, e -> {
            ui.closeWindow();
            field.insert(e.shortcode() + " ");
        }, ui.social::emojiText, 9);
        ui.open(new SocialUi.Window(null, () -> panel = null));
        panel = opened;
    }

    void area(int x, int y, int w, int h) {
        ax = x;
        ay = y;
        aw = w;
        ah = h;
    }

    /** Drawn last. */
    void over(HudGraphics g) {
        parts.over(g, ax, ay, aw, ah);
        if (panel == null) {
            return;
        }
        ui.front();
        ui.hitAround(ui::closeWindow);
        int pw = Math.min(panel.width(), aw - 8);
        int ph = Math.min(panel.height(), ah - 30);
        panelX = ax + aw - pw - 6;
        panelY = ay + ah - 25 - ph;
        ui.hit(panelX, panelY, panelX + pw, panelY + ph,
                () -> panel.mouseClicked((int) ui.clickX - panelX, (int) ui.clickY - panelY, 0));
        g.card(panelX - 1, panelY - 1, pw + 2, ph + 2, 3, SocialUi.BG, LumoraTheme.accent());
        panel.resized(pw, ph);
        g.push();
        g.translate(panelX, panelY);
        panel.render(g, ui.mx - panelX, ui.my - panelY);
        g.pop();
    }

    // ------------------------------------------------------------------ mentions

    private static boolean nameChar(char c) {
        return c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z' || c >= '0' && c <= '9' || c == '_';
    }

    /** The beginning of a name behind an @ at the end of {@code before}, or null. */
    static String partial(String before) {
        int at = before.length();
        while (at > 0 && nameChar(before.charAt(at - 1))) {
            at--;
        }
        return at == 0 || before.charAt(at - 1) != '@' || before.length() - at > 16 || at > 1 && nameChar(before.charAt(at - 2)) ? null
                : before.substring(at);
    }

    /** Where {@code @name} stands in the text from {@code from} on, or -1. */
    static int mention(String text, String name, int from) {
        for (int i = text.indexOf('@', from); i >= 0; i = text.indexOf('@', i + 1)) {
            int end = i + 1 + name.length();
            if (text.regionMatches(true, i + 1, name, 0, name.length()) && (end == text.length() || !nameChar(text.charAt(end)))) {
                return i;
            }
        }
        return -1;
    }

    private List<Profile> others(SocialClient c) {
        Circle circle = group ? c.circle(uuid) : null;
        String me = c.self().uuid;
        return circle == null ? List.of() : circle.members().stream().map(Circle.Seat::profile).filter(p -> !p.uuid.equals(me)).toList();
    }

    /** The members named in the text. */
    private List<String> named(String text, SocialClient c) {
        return text.indexOf('@') < 0 ? List.of() : others(c).stream().filter(p -> mention(text, p.name, 0) >= 0)
                .limit(Chats.MENTIONS_MAX).map(p -> p.uuid).toList();
    }

    private void suggest(SocialClient c) {
        String before = field.before();
        if (before.equals(suggestedFor) && suggestedMade == ui.state()) {
            return;
        }
        suggestedFor = before;
        suggestedMade = ui.state();
        String start = editing != null || before.equals(unwanted) ? null : partial(before);
        suggested = start == null ? List.of() : others(c).stream().filter(p -> p.name.regionMatches(true, 0, start, 0, start.length()))
                .sorted((a, b) -> a.name.compareToIgnoreCase(b.name)).limit(SUGGESTIONS).toList();
    }

    private void complete(Profile p) {
        String start = partial(field.before());
        if (start != null) {
            for (int i = 0; i < start.length(); i++) {
                field.backspace(false);
            }
            field.insert(p.name + " ");
        }
        suggested = List.of();
    }

    /** The tab key takes the first name; false if there is none. */
    boolean tab() {
        if (suggested.isEmpty()) {
            return false;
        }
        complete(suggested.get(0));
        return true;
    }

    private void suggestions(HudGraphics g) {
        if (suggested.isEmpty()) {
            return;
        }
        int w = Math.min(130, x2 - x1 - 10);
        int h = suggested.size() * 14 + 4;
        int x = x1 + 5;
        int y = y2 - h;
        g.card(x, y, w, h, 4, SocialUi.SURFACE, LumoraTheme.accent());
        ui.hit(x, y, x + w, y + h, () -> { });
        int yy = y + 2;
        for (int i = 0; i < suggested.size(); i++, yy += 14) {
            Profile p = suggested.get(i);
            if (i == 0 || ui.over(x, yy, w, 14)) {
                g.roundedRect(x + 2, yy, w - 4, 14, 3, SocialUi.SELECTED);
            }
            Faces.draw(g, p.uuid, p.name, x + 5, yy + 1, 12);
            ui.name(g, p, x + 21, yy + 3, w - 26, SocialUi.TEXT);
            ui.hit(x, yy, x + w, yy + 14, () -> complete(p));
        }
    }

    // ------------------------------------------------------------------ the messages

    private String who(boolean mine, String sender) {
        return mine ? ui.t("chat.you") : !group ? name : sender == null || sender.isEmpty() ? "?" : ui.social.client().nameOf(sender);
    }

    private String who(Chats.Line m) {
        return who(m.mine(), m.sender());
    }

    private static String flat(String text) {
        return text.replace('\n', ' ');
    }

    /** The text in a list or above the field, or what stands there instead of one. */
    private String said(Chats.Line m) {
        return m.kind() == Chats.Kind.TEXT && m.text().isEmpty() ? m.files().size() == 1 ? m.files().get(0).name() : files(m.files().size()) : text(m);
    }

    /** A name for a menu; its end says what the file is. */
    private static String brief(String name) {
        return name.length() <= 32 ? name : name.substring(0, 18) + "…" + name.substring(name.length() - 12);
    }

    private String files(int n) {
        return n == 1 ? ui.t("chat.file") : ui.t("chat.files", Integer.toString(n));
    }

    private String text(Chats.Line m) {
        return switch (m.kind()) {
            case TEXT -> m.text();
            case NEWER -> ui.t("chat.newer");
            case UNREADABLE -> ui.t("chat.unreadable");
            case DELETED -> ui.t("chat.deleted");
            case INVITE -> m.mine() ? ui.t("chat.invite.sent", m.text()) : ui.texts.text("chat.invite", who(m), m.text());
            case EVENT -> {
                List<String> l = new ArrayList<>();
                m.events().forEach(e -> l.add(event(m, e)));
                yield String.join("\n", l);
            }
        };
    }

    private String event(Chats.Line m, Chats.Event e) {
        return switch (e.what()) {
            case CREATED -> m.mine() ? ui.t("chat.event.created.me", e.text()) : ui.texts.text("chat.event.created", who(m), e.text());
            case RENAMED -> m.mine() ? ui.t("chat.event.renamed.me", e.text()) : ui.texts.text("chat.event.renamed", who(m), e.text());
            case JOINED -> ui.t("chat.event.joined", ui.names(e.who()));
            case GONE -> ui.t("chat.event.gone", ui.names(e.who()));
            case OWNER -> ui.t("chat.event.owner", ui.names(e.who()));
        };
    }

    private Head head(HudGraphics g, SocialClient c, Chats.Roster roster, String sender) {
        String who = c.nameOf(sender);
        Chats.Player p = roster == null ? null : roster.player(sender);
        Chats.Role r = p == null || p.role() == Chats.MEMBER ? null : roster.role(p.role());
        return new Head(who, 0xFF000000 | Rules.nameColor(sender), r == null ? null : SocialUi.glyph(r.icon()) + " " + ui.role(r),
                g.textWidth(who) + 6, r == null ? 0 : 0xFF000000 | r.color());
    }

    /** The names in the text that stand out. */
    private List<Mark> marks(HudGraphics g, SocialClient c, EmojiRegistry emotes, Chats.Line m, List<String> lines) {
        if (m.mentions().isEmpty()) {
            return List.of();
        }
        List<Mark> out = new ArrayList<>();
        for (String player : m.mentions()) {
            String who = c.nameOf(player);
            for (int i = 0; i < lines.size(); i++) {
                String l = lines.get(i);
                for (int at = mention(l, who, 0); at >= 0; at = mention(l, who, at + 1)) {
                    out.add(new Mark(i, Emotes.width(g, emotes, l.substring(0, at)), l.substring(at, at + 1 + who.length())));
                }
            }
        }
        return out;
    }

    private static List<Chip> chips(HudGraphics g, Chats.Line m, String me) {
        if (m.reactions().isEmpty()) {
            return List.of();
        }
        List<Chip> out = new ArrayList<>();
        int x = 3;
        for (Chats.Reaction r : m.reactions()) {
            if (r.code() < 1 || r.by().isEmpty()) {
                continue;
            }
            String count = r.by().size() > 1 ? Integer.toString(r.by().size()) : "";
            out.add(new Chip(r.code(), count, x, r.by().contains(me)));
            x += 11 + (count.isEmpty() ? 0 : SocialUi.smallWidth(g, count) + 2);
        }
        return out;
    }

    private static int chipsWidth(HudGraphics g, List<Chip> chips) {
        if (chips.isEmpty()) {
            return 0;
        }
        Chip last = chips.get(chips.size() - 1);
        return last.x + 11 + (last.count.isEmpty() ? 0 : SocialUi.smallWidth(g, last.count) + 2) + 1;
    }

    private void layout(HudGraphics g, Chats.History h, int w) {
        EmojiRegistry emotes = ui.social.emojis();
        if (h == made && w == madeWidth && ui.state() == madeState && madeEmotes == (emotes != null)) {
            return;
        }
        madeEmotes = emotes != null;
        made = h;
        madeWidth = w;
        madeState = ui.state();
        SocialClient c = ui.social.client();
        String me = c.self().uuid;
        Chats.Roster roster = group ? c.chats().roster(uuid) : null;
        int max = Math.max(60, (int) ((w - 12 - (group ? FACE - 6 : 0)) * 0.78));
        List<Item> l = new ArrayList<>(h.lines().size() + 8);
        LocalDate lastDay = null;
        Chats.Line last = null;
        int top = 4;
        for (Chats.Line m : h.lines()) {
            var when = Instant.ofEpochMilli(m.at()).atZone(ZoneId.systemDefault());
            LocalDate d = when.toLocalDate();
            if (!d.equals(lastDay)) {
                String day = ChatPane.dayLabel(ui, d);
                l.add(new Item(day, SocialUi.smallWidth(g, day), top));
                top += 14;
                lastDay = d;
                last = null;
            }
            if (m.kind() == Chats.Kind.EVENT) {
                List<String> lines = ui.wrap(g, text(m), (int) ((w - 40) / 0.75));
                int height = lines.size() * 9 + 4;
                l.add(new Item(m, null, null, lines, List.of(), List.of(), 0, "", 0, null, 0, top, height, MessageParts.Layout.NONE, List.of()));
                top += height;
                last = null;
                continue;
            }
            Head head = !group || m.mine() || last != null && !last.mine() && last.sender().equals(m.sender()) && m.at() - last.at() <= RUN_MS
                    ? null : head(g, c, roster, m.sender());
            last = m;
            String said = text(m);
            List<String> lines = said.isEmpty() ? List.of() : ui.wrap(g, said, max - 10);
            List<Mark> named = marks(g, c, emotes, m, lines);
            MessageParts.Layout more = parts.layout(g, m, max - 10);
            List<Emotes.Piece> pieces = List.of();
            String marks = !m.mine() || m.kind() == Chats.Kind.DELETED ? "" : switch (m.state()) {
                case WAITING -> " …";
                case FAILED -> " !";
                case SENT -> m.read() && !group ? " ✔✔" : " ✔";
            };
            String meta = (m.pinned() ? "⚑ " : "") + (m.edited() ? ui.t("chat.edited") + " · " : "") + ChatPane.TIME.format(when) + marks;
            int metaW = SocialUi.smallWidth(g, meta);
            String q = m.quote() == null ? null : who(m.quote().mine(), m.quote().sender()) + ": "
                    + (m.quote().text() == null ? ui.t("chat.quote.gone") : m.quote().text().isEmpty() && m.quote().files() > 0 ? files(m.quote().files()) : flat(m.quote().text()));
            int width = Math.max(metaW, more.width());
            for (int i = 0; i < lines.size(); i++) {
                String s = lines.get(i);
                width = Math.max(width, Emotes.width(g, emotes, s));
                if (m.kind() == Chats.Kind.TEXT && s.indexOf(':') >= 0) {
                    List<Emotes.Piece> found = new ArrayList<>(pieces);
                    if (Emotes.split(g, emotes, i, s, found)) {
                        pieces = found;
                        lines = new ArrayList<>(lines);
                        lines.set(i, ""); // its parts are drawn instead
                    }
                }
            }
            if (q != null) {
                width = Math.max(width, Math.min(max - 10, SocialUi.smallWidth(g, q) + 5));
            }
            if (m.forwarded()) {
                width = Math.max(width, SocialUi.smallWidth(g, ui.t("chat.forwarded")));
            }
            if (asks(m)) {
                width = Math.max(width, 116);
            }
            List<Chip> chips = chips(g, m, me);
            int height = 2 + (head == null ? 0 : 13) + (m.forwarded() ? 8 : 0) + (q == null ? 0 : 10) + lines.size() * 10 + 9 + more.filesH() + more.cardH()
                    + (asks(m) ? 16 : 0) + (chips.isEmpty() ? 0 : 9) + (m.state() == Chats.Delivery.FAILED ? 9 : 0);
            l.add(new Item(m, null, head, lines, named, chips, chipsWidth(g, chips), meta, metaW, q, Math.min(max, width + 10), top,
                    height, more, pieces));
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

    /** An invitation this player may answer. */
    private static boolean asks(Chats.Line m) {
        return m.kind() == Chats.Kind.INVITE && !m.mine() && m.invite() != null;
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
            String s = h == null && writable ? ui.t("chat.loading") : group ? ui.t("chat.group.empty") : ui.t("chat.empty.encrypted");
            List<String> lines = h == null && !writable || gone ? List.of() : ui.wrap(g, s, Math.max(60, x2 - x1 - 24));
            for (int i = 0; i < lines.size(); i++) {
                ui.centered(g, lines.get(i), x1, y1 + 20 + i * 11, x2 - x1, SocialUi.MUTED);
            }
            suggestions(g);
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
            } else if (it.line.kind() == Chats.Kind.EVENT) {
                for (int k = 0; k < it.lines.size(); k++) {
                    String l = it.lines.get(k);
                    SocialUi.small(g, l, (x1 + x2 - SocialUi.smallWidth(g, l)) / 2, origin + it.top + 4 + k * 9, SocialUi.MUTED);
                }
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
        suggestions(g);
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
        return it.line.mine() ? x2 - 6 - it.width : x1 + (group ? FACE : 6);
    }

    private void bubble(HudGraphics g, Item it) {
        Chats.Line m = it.line;
        int x = left(it);
        int y = origin + it.top + 2;
        boolean failed = m.state() == Chats.Delivery.FAILED;
        boolean reacted = !it.chips.isEmpty();
        int h = it.h - 2 - (reacted ? 9 : 0) - (failed ? 9 : 0);
        if (it.head != null) {
            Head who = it.head;
            Faces.draw(g, m.sender(), who.name, x1 + 6, y + 2, 16);
            g.text(who.name, x, y + 2, who.color, false);
            if (who.role != null) {
                g.text(who.role, x + who.roleX, y + 2, who.roleColor, false);
            }
            y += 13;
            h -= 13;
        }
        boolean marked = mode == Mode.REPORT ? picked.containsKey(m.id()) : m.id().equals(chosen)
                || m.id().equals(shown) && System.currentTimeMillis() < shownUntil;
        if (marked) {
            g.roundedRect(x - 1, y - 1, it.width + 2, h + 2, 5, LumoraTheme.accent());
        }
        g.roundedRect(x, y, it.width, h, 4, failed ? 0xFF5A1F24 : m.mine() ? SocialUi.OWN : SocialUi.SURFACE_2);
        if (m.mentioned() && !m.mine()) {
            g.fill(x - 3, y + 2, x - 1, y + h - 2, LumoraTheme.accent());
        }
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
        if (it.parts.filesH() > 0) {
            parts.files(g, m, it.parts, x + 5, yy, mode == Mode.CHAT);
            yy += it.parts.filesH();
        }
        int color = m.kind() == Chats.Kind.TEXT || m.kind() == Chats.Kind.INVITE ? SocialUi.TEXT : SocialUi.MUTED;
        int text = yy;
        for (String l : it.lines) {
            g.text(l, x + 5, yy, color, false);
            yy += 10;
        }
        for (Emotes.Piece p : it.pieces) {
            if (p.text() != null) {
                g.text(p.text(), x + 5 + p.x(), text + p.line() * 10, color, false);
            } else {
                ui.emoji(g, p.emote(), x + 5 + p.x(), text + p.line() * 10 - 1, Emotes.SIZE);
            }
        }
        if (it.parts.card() != null) {
            parts.card(g, it.parts, x + 5, yy + 1, it.width - 10, mode == Mode.CHAT);
        }
        for (Mark k : it.marks) {
            g.text(k.text, x + 5 + k.x, text + k.line * 10, LumoraTheme.accentHover(), false);
        }
        if (asks(m)) {
            invitation(g, m, x + 5, yy + 1, it.width - 10);
        }
        SocialUi.small(g, it.meta, x + it.width - 4 - it.metaW, y + h - 7, failed ? SocialUi.FAIL : m.mine() ? 0xFFC4D3EA : SocialUi.MUTED);
        yy = y + h;
        if (reacted) {
            int w = it.chipsW;
            int rx = m.mine() ? x + it.width - w - 3 : x + 3;
            g.roundedRect(rx, yy - 2, w, 11, 4, SocialUi.SELECTED);
            for (Chip k : it.chips) {
                reaction(g, k.code, rx + k.x, yy - 1, 9);
                if (!k.count.isEmpty()) {
                    SocialUi.small(g, k.count, rx + k.x + 11, yy + 1, k.own ? LumoraTheme.accentHover() : SocialUi.MUTED);
                }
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

    /** The buttons below an invitation to a group. */
    private void invitation(HudGraphics g, Chats.Line m, int x, int y, int w) {
        SocialClient c = ui.social.client();
        String id = m.invite();
        if (c.circle(id) != null) {
            ui.button(g, x, y, w, 13, ui.t("chat.invite.open"), SocialUi.SELECTED, SocialUi.TEXT, () -> view.select(Conv.group(id)));
            return;
        }
        for (GroupInvite i : c.groupInvites()) {
            if (i.id().equals(id)) {
                int half = (w - 4) / 2;
                ui.button(g, x, y, half, 13, ui.t("invite.accept"), LumoraTheme.accent(), 0xFF070B14, () -> ui.run(c.acceptGroup(id), null));
                ui.button(g, x + half + 4, y, half, 13, ui.t("invite.decline"), SocialUi.SURFACE, SocialUi.TEXT,
                        () -> ui.run(c.declineGroup(id), null));
                return;
            }
        }
        ui.small(g, ui.t("chat.invite.over"), x, y + 3, w, SocialUi.MUTED);
    }

    private void reaction(HudGraphics g, int code, int x, int y, int size) {
        if (code <= REACTIONS.size() && !ui.emoji(g, REACTIONS.get(code - 1), x, y, size)) {
            SocialUi.small(g, Integer.toString(code), x + 2, y + 2, SocialUi.TEXT); // the pictures are still being loaded
        }
    }

    private void clicked(Chats.Line m) {
        if (mode == Mode.REPORT) {
            String accused = accused();
            if (picked.remove(m.id()) == null && m.kind() == Chats.Kind.TEXT) {
                if (!m.provable()) {
                    ui.toast(ui.t("chat.report.unproven"));
                } else if (group && !m.mine() && accused != null && !accused.equals(m.sender())) {
                    ui.toast(ui.t("chat.report.one"));
                } else if (picked.size() >= SocialClient.REPORT_MESSAGES_MAX) {
                    ui.toast(ui.t("chat.report.full", Integer.toString(SocialClient.REPORT_MESSAGES_MAX)));
                } else {
                    picked.put(m.id(), m);
                }
            }
            return;
        }
        chosen = m.id().equals(chosen) ? null : m.id();
    }

    /** Who a report is about, null as long as nothing of him is chosen. */
    private String accused() {
        for (Chats.Line m : picked.values()) {
            if (!group) {
                return uuid;
            }
            if (!m.mine()) {
                return m.sender();
            }
        }
        return null;
    }

    private boolean may(int right) {
        return about == null || about.may(right);
    }

    private static boolean sent(Chats.Line m) {
        return m.kind() == Chats.Kind.TEXT && m.state() == Chats.Delivery.SENT;
    }

    /** The reactions and the menu of the chosen message, above it or, at the upper end, below. */
    private void bar(HudGraphics g, Item it) {
        Chats.Line m = it.line;
        boolean reactions = sent(m) && !gone;
        int mine = m.reaction(ui.social.client().self().uuid);
        int w = (reactions ? REACTIONS.size() * 14 : 0) + 18;
        int x = Math.max(x1 + 2, Math.min(x2 - 2 - w, m.mine() ? x2 - 6 - w : left(it)));
        int top = origin + it.top + 2 + (it.head == null ? 0 : 13);
        int y = top - 15 >= y1 ? top - 15 : Math.min(y2 - 16, top + it.h - 2);
        g.card(x, y, w, 15, 4, SocialUi.SURFACE, LumoraTheme.accent());
        ui.hit(x, y, x + w, y + 15, () -> { });
        int ex = x + 2;
        if (reactions) {
            for (int i = 1; i <= REACTIONS.size(); i++) {
                int code = i;
                if (mine == i || ui.over(ex, y + 1, 13, 13)) {
                    g.roundedRect(ex, y + 1, 13, 13, 3, SocialUi.SELECTED);
                }
                reaction(g, i, ex + 1, y + 2, 11);
                ui.hit(ex, y, ex + 14, y + 15, () -> {
                    chosen = null;
                    ui.run(chats().react(uuid, m.id(), mine == code ? 0 : code), null);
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
        if (sent(m) && !gone) {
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
            if (may(Chats.PIN)) {
                menu.add(PopupMenu.Item.of(m.pinned() ? ui.t("chat.unpin") : ui.t("chat.pin"),
                        () -> ui.run(chats().pin(uuid, id, !m.pinned()), null)));
            }
        }
        if (m.kind() == Chats.Kind.TEXT) {
            if (!m.text().isEmpty()) {
                menu.add(PopupMenu.Item.of(ui.t("chat.copy"), () -> view.copy(m.text())));
            }
            for (int i = 0; i < m.files().size(); i++) {
                int index = i;
                menu.add(PopupMenu.Item.of(ui.t("chat.file.save.name", brief(m.files().get(i).name())), () -> parts.save(m, index)));
            }
            String linked = dev.lumora.social.Rules.linkedPlayer(m.text());
            if (linked != null) {
                menu.add(PopupMenu.Item.of(ui.t("profile.link.open"), () -> view.profile(linked, "")));
            }
            menu.add(PopupMenu.Item.of(ui.t("chat.forward"), () -> forward(m)));
            if (!m.mine() && m.provable() && ui.social.client().can("report")) {
                menu.add(PopupMenu.Item.of(ui.t("chat.report"), () -> {
                    mode(Mode.REPORT);
                    picked.put(id, m);
                }));
            }
        }
        if (m.state() == Chats.Delivery.FAILED && !gone) {
            menu.add(PopupMenu.Item.of(ui.t("chat.retry"), () -> ui.run(chats().retry(uuid, id), null)));
        }
        menu.add(PopupMenu.Item.separator());
        if (group && sent(m) && !gone && (m.mine() || may(Chats.DELETE))) {
            menu.add(PopupMenu.Item.of(ui.t("chat.delete.all"), () -> actions.ask(ui.t("chat.delete.all.confirm"),
                    () -> ui.run(chats().delete(uuid, id), null))));
        } else if (!group && m.mine() && sent(m)) {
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
            menu.add(PopupMenu.Item.of(f.profile.name, () -> ui.run(chats().forward(to, uuid, m.id()),
                    to.equals(uuid) ? null : ui.t("chat.forward.done", f.profile.name))));
        }
        SocialClient c = ui.social.client();
        List<Chats.Chat> groups = chats().all().stream().filter(x -> x.group() && !x.gone() && c.circle(x.uuid()) != null)
                .sorted((a, b) -> ui.groupName(a).compareToIgnoreCase(ui.groupName(b))).toList();
        if (!groups.isEmpty()) {
            menu.add(PopupMenu.Item.header(ui.t("groups")));
        }
        for (Chats.Chat x : groups) {
            String title = ui.groupName(x);
            menu.add(PopupMenu.Item.of(title, () -> ui.run(chats().forward(x.uuid(), uuid, m.id()),
                    x.uuid().equals(uuid) ? null : ui.t("chat.forward.done", title))));
        }
    }

    /** What can be done with the whole chat, for the menu at its head. */
    void chatMenu(SocialClient c, Runnable old) {
        PopupMenu menu = actions.open();
        String conv = group ? Conv.group(uuid) : Conv.dm(c.self().uuid, uuid);
        String player = uuid;
        boolean readable = writable || gone;
        menu.add(PopupMenu.Item.header(name));
        if (readable) {
            menu.add(PopupMenu.Item.of(ui.t("chat.search"), () -> mode(Mode.SEARCH)));
            menu.add(PopupMenu.Item.of(ui.t("chat.pins"), () -> mode(Mode.PINS)));
        }
        if (!group && c.conversation(conv) != null && c.conversation(conv).last != null) {
            menu.add(PopupMenu.Item.of(ui.t("chat.plain"), old));
        }
        if (c.can(Chats.CAP)) {
            boolean away = c.archived(conv);
            menu.add(PopupMenu.Item.of(away ? ui.t("chat.unarchive") : ui.t("chat.archive"), () -> ui.run(c.archive(conv, !away), null)));
        }
        if (readable) {
            if (c.can("report")) {
                menu.add(PopupMenu.Item.of(ui.t("chat.report"), () -> mode(Mode.REPORT)));
            }
            menu.add(PopupMenu.Item.separator());
            menu.add(PopupMenu.Item.of(ui.t("chat.forget_all"), () -> actions.ask(ui.t("chat.forget_all.confirm"),
                    () -> ui.run(chats().forget(player, null), null))));
        }
    }

    private void report() {
        String who = accused();
        if (who != null) {
            List<Chats.Line> said = picked.values().stream().sorted((a, b) -> Long.compare(a.n(), b.n())).toList();
            mode(Mode.CHAT);
            view.report(who, group ? ui.social.client().nameOf(who) : name, said);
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
            ui.small(g, who(m) + " · " + ui.date(m.at()) + ", " + ChatPane.TIME.format(when), x1 + 7, y + 3, x2 - x1 - 14, SocialUi.MUTED);
            ui.text(g, flat(said(m)), x1 + 7, y + 11, x2 - x1 - 14, SocialUi.TEXT);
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
        if (panel != null) {
            panel.mouseScrolled((int) x - panelX, (int) y - panelY, delta);
            return true;
        }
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
        if (!suggested.isEmpty()) {
            unwanted = suggestedFor;
            suggested = List.of();
        } else if (chosen != null) {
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
