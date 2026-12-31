package dev.lumora.core.social;

import dev.lumora.api.input.Keys;
import dev.lumora.api.render.HudGraphics;
import dev.lumora.core.theme.LumoraTheme;
import dev.lumora.core.ui.PopupMenu;
import dev.lumora.social.Conv;
import dev.lumora.social.Rules;
import dev.lumora.social.SocialClient;
import dev.lumora.social.e2ee.Chats;
import dev.lumora.social.e2ee.DeviceKeys;
import dev.lumora.social.model.ChatMessage;
import dev.lumora.social.model.Circle;
import dev.lumora.social.model.ConversationInfo;
import dev.lumora.social.model.Friend;
import dev.lumora.social.model.Group;
import dev.lumora.social.model.GroupInvite;
import dev.lumora.social.model.Presence;
import dev.lumora.social.model.Role;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Messages: groups and direct conversations on the left, the chat, and a column about the group or friend. */
final class ChatPane {
    private static final int ROW = 22;
    static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm", Locale.GERMANY);

    /**
     * A line of the list: a heading or an invitation to a group ({@code conv} null), a group or a friend.
     *
     * @param icon      of a group, else null
     * @param mentioned something unread names this player
     * @param open      for the heading of the archive: whether it is open, else null
     */
    private record Row(String conv, String title, String line, String icon, int color, Friend friend, int unread, boolean mentioned,
            GroupInvite invite, Boolean open) {
        /** A heading. */
        Row(String title, Boolean open) {
            this(null, title, "", null, 0, null, 0, false, null, open);
        }
    }

    /**
     * What stands above the open chat, made again only after a change.
     *
     * @param group  one from before encryption, else null
     * @param circle the ID of an encrypted group, else null
     * @param other  the other player of a direct conversation, else null
     */
    private record Header(Group group, String circle, String icon, int tile, String other, Presence presence, String title, String line,
            int color, boolean muted, boolean canSend) {
    }

    private final SocialUi ui;
    private final SocialView view;
    private final FriendActions actions;
    private final GroupInfo groupInfo;
    private final CircleInfo circleInfo;
    private final FriendDetails details;
    private final DirectChat direct;
    private final TextInput groupField = new TextInput(Rules.GROUP_NAME_MAX);
    /** For the code of a group somebody wants to join. */
    private final TextInput codeField = new TextInput(100);
    /** The group behind the code, until the player has decided. */
    private volatile Chats.Preview preview;
    /** Something about a group is on its way to the server. */
    private volatile boolean asking;
    private List<Row> rows = List.of();
    private int rowsMade;
    private String selected;
    /** What the chat is about, null as long as none is chosen. */
    private Header header;
    private int headerMade;
    private boolean infoOpen = true;
    private boolean infoDecided;
    private double listScroll;
    private double chatScroll;
    private int lastContentHeight;
    private long lastFirstId = -1;
    /** Instead of the encrypted chat its old messages are shown, which everybody at the server could read. */
    private boolean plain;
    private boolean archiveOpen;
    private volatile String pendingSelect;
    private int listX, listY, listW, listH;
    private int chatX1, chatY1, chatX2, chatY2;
    private final Runnable clickList = this::clickList;

    ChatPane(SocialUi ui, SocialView view, FriendActions actions) {
        this.ui = ui;
        this.view = view;
        this.actions = actions;
        this.groupInfo = new GroupInfo(ui);
        this.circleInfo = new CircleInfo(ui, view, actions);
        this.details = new FriendDetails(ui, view, actions);
        this.direct = new DirectChat(ui, view, actions);
        groupField.enter = this::createGroup;
        codeField.enter = this::lookUp;
    }

    /** Whether {@link DirectChat} shows what is selected: a chat with a friend or an encrypted group. */
    private boolean encrypted() {
        return selected != null && !plain && (Conv.isDm(selected) || Conv.isEncryptedGroup(selected));
    }

    String selected() {
        return selected;
    }

    /** Opens a conversation; null leaves the choice to the list. */
    void select(String conv) {
        ui.focus(null);
        selected = conv;
        plain = false;
        rowsMade = 0;
        headerMade = 0;
        chatScroll = 0;
        lastFirstId = -1;
        ui.social.viewing(conv);
    }

    private static boolean exists(SocialClient c, String conv) {
        if (Conv.isEncryptedGroup(conv)) {
            String id = Conv.groupId(conv);
            return c.circle(id) != null || c.chats() != null && c.chats().chat(id) != null;
        }
        if (Conv.isGroup(conv)) {
            return c.group(Conv.groupId(conv)) != null;
        }
        String other = Conv.other(conv, c.self().uuid);
        return c.friend(other) != null || !c.messages(conv).isEmpty() || c.chats() != null && c.chats().chat(other) != null;
    }

    private void autoSelect(SocialClient c) {
        if (c.status() != SocialClient.Status.ONLINE) {
            return;
        }
        rebuild(c);
        String next = null;
        for (Row r : rows) {
            if (r.conv != null && !r.conv.equals(selected)) {
                next = r.conv;
                break;
            }
        }
        if (next != null || selected != null) {
            select(next);
        }
    }

    void render(HudGraphics g, SocialClient c, int x, int y, int w, int h) {
        String created = pendingSelect;
        if (created != null && exists(c, created)) {
            pendingSelect = null;
            select(created);
        }
        if (headerMade != ui.state()) {
            if (selected == null || !exists(c, selected)) {
                autoSelect(c);
            }
            headerMade = ui.state();
            header = selected == null || Conv.isGroup(selected) && !exists(c, selected) ? null : header(c);
        }
        int sideW = Math.max(100, Math.min(170, (int) (w * 0.30)));
        direct.area(x, y, w, h);
        renderList(g, c, x, y, sideW, h);
        renderChat(g, c, x + sideW + 6, y, w - sideW - 6, h);
        direct.over(g);
    }

    // ------------------------------------------------------------------ list

    private static long at(ConversationInfo info, Chats.Chat chat) {
        long a = info == null || info.last == null ? 0 : info.last.at;
        long b = chat == null || chat.last() == null ? 0 : chat.last().at();
        return Math.max(a, b);
    }

    /** Invitations, groups in the order of their last message, then friends you wrote with; what was put away comes last. */
    private void rebuild(SocialClient c) {
        if (rowsMade == ui.state()) {
            return;
        }
        rowsMade = ui.state();
        List<Row> l = new ArrayList<>();
        List<Row> away = new ArrayList<>();
        l.add(new Row(ui.t("groups"), null));
        for (GroupInvite i : c.groupInvites()) {
            l.add(new Row(null, ui.t("invite.title"), i.from() == null ? "" : ui.t("invite.from", i.from().name), "flag", Rules.COLORS.get(2), null, 0,
                    false, i, null));
        }
        for (Row row : groups(c)) {
            (c.archived(row.conv) && row.unread == 0 ? away : l).add(row);
        }
        l.add(new Row(ui.t("chat.direct"), null));
        record Direct(Friend friend, String conv, ConversationInfo info, long at) {
        }
        List<Direct> direct = new ArrayList<>();
        Chats chats = c.chats();
        for (Friend f : c.friends()) {
            String conv = Conv.dm(c.self().uuid, f.profile.uuid);
            ConversationInfo ci = c.conversation(conv);
            long at = at(ci, chats == null ? null : chats.chat(f.profile.uuid));
            if (at > 0 || conv.equals(selected)) {
                direct.add(new Direct(f, conv, ci, at == 0 ? Long.MAX_VALUE : at)); // one just begun comes first
            }
        }
        direct.sort((a, b) -> Long.compare(b.at, a.at));
        for (Direct x : direct) {
            boolean muted = x.info != null && x.info.muted;
            Row row = new Row(x.conv, x.friend.profile.name, ui.friendLine(x.friend), null, 0, x.friend, muted ? 0 : c.unread(x.conv), false,
                    null, null);
            (c.archived(row.conv) && row.unread == 0 ? away : l).add(row);
        }
        if (!away.isEmpty()) {
            l.add(new Row((archiveOpen ? "▾ " : "▸ ") + ui.t("chat.archived", Integer.toString(away.size())), archiveOpen));
            if (archiveOpen) {
                l.addAll(away);
            }
        }
        rows = l;
    }

    /** The encrypted ones this player is or was in, and those from before encryption. */
    private List<Row> groups(SocialClient c) {
        record Known(Row row, long at) {
        }
        List<Known> l = new ArrayList<>();
        Map<String, Chats.Chat> chats = new HashMap<>();
        if (c.chats() != null) {
            c.chats().all().stream().filter(Chats.Chat::group).forEach(x -> chats.put(x.uuid(), x));
        }
        Map<String, Circle> circles = c.circles(); // another thread may replace them meanwhile
        Set<String> ids = new HashSet<>(circles.keySet());
        ids.addAll(chats.keySet());
        for (String id : ids) {
            Circle circle = circles.get(id);
            Chats.Chat chat = chats.get(id);
            String conv = Conv.group(id);
            ConversationInfo ci = c.conversation(conv);
            boolean muted = ci != null && ci.muted;
            boolean gone = circle == null && chat.gone();
            int mentions = chat == null ? 0 : chat.mentions();
            String line = gone ? ui.t("chat.group.left") : ui.members(circle != null ? circle.members().size() : chat.members())
                    + (muted ? " · " + ui.t("chat.muted") : "");
            l.add(new Known(new Row(conv, ui.groupName(chat), line, chat == null ? "flag" : chat.icon(), chat == null ? Rules.COLORS.get(2)
                    : chat.color(), null, muted ? mentions : c.unread(conv), mentions > 0, null, null),
                    Math.max(at(ci, chat), circle == null ? 0 : circle.created())));
        }
        for (Group gr : c.groups()) {
            ConversationInfo ci = c.conversation(gr.conv());
            l.add(new Known(new Row(gr.conv(), gr.name, ui.t("chat.group.old"), gr.icon, gr.color, null, ci != null && ci.muted ? 0
                    : c.unread(gr.conv()), false, null, null), Math.max(at(ci, null), gr.created)));
        }
        l.sort(Comparator.comparingLong((Known k) -> -k.at).thenComparing(k -> k.row.title, String.CASE_INSENSITIVE_ORDER));
        return l.stream().map(Known::row).toList();
    }

    private void renderList(HudGraphics g, SocialClient c, int x, int y, int w, int h) {
        g.card(x, y, w, h, 4, SocialUi.SURFACE, SocialUi.BORDER);
        rebuild(c);
        int top = y + 3;
        if (ui.focused(groupField)) {
            ui.field(g, groupField, x + 4, top + 1, w - 8, 15, ui.t("groups.name"));
            top += 19;
        } else if (ui.focused(codeField)) {
            ui.field(g, codeField, x + 4, top + 1, w - 8, 15, ui.t("chat.link.enter"));
            top += 19;
        }
        Chats.Preview found = preview;
        if (found != null) {
            top = found(g, c, found, x, top, w);
        }
        listX = x + 1;
        listY = top;
        listW = w - 2;
        listH = y + h - 1 - top;
        int max = Math.max(0, rows.size() * ROW - listH);
        listScroll = Math.max(0, Math.min(max, listScroll));
        ui.clip(g, listX, listY, listX + listW, listY + listH);
        ui.hit(listX, listY, listX + listW, listY + listH, clickList);
        int first = (int) listScroll / ROW;
        int yy = listY - (int) listScroll % ROW;
        for (int i = first; i < rows.size() && yy < listY + listH; i++, yy += ROW) {
            row(g, rows.get(i), i, yy);
        }
        ui.unclip(g);
    }

    /** The group of a code, to look at before joining; returns where the list starts. */
    private int found(HudGraphics g, SocialClient c, Chats.Preview p, int x, int y, int w) {
        g.card(x + 4, y + 1, w - 8, 40, 3, SocialUi.SURFACE_2, LumoraTheme.accent());
        SocialUi.groupTile(g, p.icon(), p.color(), x + 8, y + 5, 16);
        ui.text(g, p.name(), x + 28, y + 5, w - 38, SocialUi.TEXT);
        ui.small(g, ui.members(p.members()), x + 28, y + 15, w - 38, SocialUi.MUTED);
        int half = (w - 20) / 2;
        ui.button(g, x + 8, y + 26, half, 12, ui.t("chat.link.join.button"), LumoraTheme.accent(), 0xFF070B14, () -> {
            if (!asking) {
                asking = true;
                c.join(p).whenComplete((r, e) -> {
                    asking = false;
                    if (e != null) {
                        ui.toastFailure(e);
                    } else {
                        preview = null;
                        pendingSelect = Conv.group(p.id());
                    }
                });
            }
        });
        ui.button(g, x + 12 + half, y + 26, half, 12, ui.t("cancel"), SocialUi.SURFACE, SocialUi.TEXT, () -> preview = null);
        return y + 44;
    }

    /** Create or join, for the button above the groups. */
    private void addGroup() {
        SocialClient c = ui.social.client();
        if (c.status() != SocialClient.Status.ONLINE) {
            ui.toast(ui.t("chat.offline"));
        } else if (!c.can(Chats.CAP_GROUPS)) {
            ui.toast(ui.t("chat.old_server"));
        } else if (c.keys() == null || c.keys().status().state() != DeviceKeys.State.READY) {
            ui.toast(ui.t("chat.group.keys_needed"));
        } else {
            actions.open().add(PopupMenu.Item.of(ui.t("groups.create"), () -> {
                groupField.clear();
                ui.focus(groupField);
            })).add(PopupMenu.Item.of(ui.t("chat.link.join"), () -> {
                codeField.clear();
                ui.focus(codeField);
            }));
        }
    }

    private void row(HudGraphics g, Row r, int index, int y) {
        if (r.invite != null) {
            SocialUi.groupTile(g, r.icon, r.color, listX + 4, y + 3, 16);
            ui.text(g, r.title, listX + 24, y + 3, listW - 56, SocialUi.TEXT);
            ui.small(g, r.line, listX + 24, y + 13, listW - 56, SocialUi.MUTED);
            SocialClient c = ui.social.client();
            String id = r.invite.id();
            ui.button(g, listX + listW - 16, y + 5, 12, 12, "✖", 0x55F2555A, SocialUi.FAIL, () -> ui.run(c.declineGroup(id), null));
            ui.button(g, listX + listW - 30, y + 5, 12, 12, "✔", 0x553DD68C, SocialUi.OK, () -> c.acceptGroup(id).whenComplete((x, e) -> {
                if (e != null) {
                    ui.toastFailure(e);
                } else {
                    pendingSelect = Conv.group(id);
                }
            }));
            return;
        }
        if (r.conv == null) {
            SocialUi.small(g, r.title, listX + 5, y + 10, SocialUi.MUTED);
            if (index == 0) {
                ui.button(g, listX + listW - 17, y + 7, 13, 11, "+", SocialUi.SURFACE_2, SocialUi.TEXT, this::addGroup);
            }
            return;
        }
        boolean chosen = r.conv.equals(selected);
        if (chosen || ui.over(listX, y, listW, ROW)) {
            g.roundedRect(listX + 1, y + 1, listW - 2, ROW - 2, 3, chosen ? SocialUi.SELECTED : 0x6616213A);
            if (chosen) {
                g.fill(listX + 1, y + 6, listX + 2, y + 16, LumoraTheme.accent());
            }
        }
        int textW = listW - 30 - (r.unread > 0 ? 16 : 0) - (r.mentioned ? 9 : 0);
        if (r.icon != null) {
            SocialUi.groupTile(g, r.icon, r.color, listX + 4, y + 3, 16);
            ui.text(g, r.title, listX + 24, y + 3, textW, SocialUi.TEXT);
        } else {
            Faces.draw(g, r.friend.profile.uuid, r.title, listX + 4, y + 3, 16);
            SocialUi.dot(g, r.friend.presence, listX + 17, y + 16, chosen ? SocialUi.SELECTED : SocialUi.SURFACE);
            ui.name(g, r.friend.profile, listX + 24, y + 3, textW, r.friend.presence.online() ? SocialUi.TEXT : SocialUi.MUTED);
        }
        ui.small(g, r.line, listX + 24, y + 13, textW, SocialUi.MUTED);
        ui.badge(g, r.unread, listX + listW - 5, y + 6);
        if (r.mentioned) {
            g.text("@", listX + listW - 28, y + 7, LumoraTheme.accentHover(), false);
        }
    }

    private Row at(double x, double y) {
        if (x < listX || x >= listX + listW || y < listY || y >= listY + listH) {
            return null;
        }
        int i = (int) (y - listY + (int) listScroll) / ROW;
        return i >= 0 && i < rows.size() ? rows.get(i) : null;
    }

    private void clickList() {
        Row r = at(ui.clickX, ui.clickY);
        if (r != null && r.conv != null) {
            select(r.conv);
        } else if (r != null && r.open != null) {
            archiveOpen = !r.open;
            rowsMade = 0;
        }
    }

    /** The right mouse button. */
    void menu(double x, double y) {
        Row r = at(x, y);
        if (r == null || r.conv == null) {
            if (encrypted()) {
                direct.menu(x, y);
            }
            return;
        }
        select(r.conv);
        SocialClient c = ui.social.client();
        PopupMenu menu;
        if (r.friend != null) {
            actions.menu(r.friend);
            menu = ui.menu;
        } else {
            menu = actions.open().add(PopupMenu.Item.header(r.title));
            ConversationInfo ci = c.conversation(r.conv);
            boolean muted = ci != null && ci.muted;
            menu.add(PopupMenu.Item.of(muted ? ui.t("chat.unmute") : ui.t("chat.mute"), () -> ui.run(c.setMuted(r.conv, !muted), null)));
        }
        if (menu != null && c.can(Chats.CAP)) {
            boolean away = c.archived(r.conv);
            menu.add(PopupMenu.Item.of(away ? ui.t("chat.unarchive") : ui.t("chat.archive"), () -> ui.run(c.archive(r.conv, !away), null)));
        }
    }

    /** The old messages of the direct chat on the screen, or back to the encrypted ones. */
    private void plain(boolean on) {
        plain = on;
        chatScroll = 0;
        lastFirstId = -1;
        if (on) {
            ui.social.client().readPlain(selected);
        } else {
            ui.social.viewing(selected);
        }
    }

    private void createGroup() {
        String name = groupField.value().strip();
        if (!name.isEmpty()) {
            ui.social.client().chats().found(name, "", "flag", Rules.COLORS.get(2)).whenComplete((id, e) -> {
                if (e != null) {
                    ui.toastFailure(e);
                } else {
                    pendingSelect = Conv.group(id);
                    ui.toast(ui.t("groups.created", name));
                }
            });
        }
        groupField.clear();
        ui.focus(null);
    }

    private void lookUp() {
        String code = codeField.value().strip();
        codeField.clear();
        ui.focus(null);
        if (code.isEmpty()) {
            return;
        }
        ui.social.client().lookUp(code).whenComplete((p, e) -> {
            if (e != null) {
                ui.toastFailure(e);
            } else if (p.member()) {
                ui.toast(ui.t("chat.link.member"));
                pendingSelect = Conv.group(p.id());
            } else {
                preview = p;
            }
        });
    }

    // ------------------------------------------------------------------ chat

    private Header header(SocialClient c) {
        ConversationInfo ci = c.conversation(selected);
        boolean muted = ci != null && ci.muted;
        if (Conv.isEncryptedGroup(selected)) {
            String id = Conv.groupId(selected);
            Circle circle = c.circle(id);
            Chats.Chat chat = c.chats() == null ? null : c.chats().chat(id);
            return new Header(null, id, chat == null ? "flag" : chat.icon(), chat == null ? Rules.COLORS.get(2) : chat.color(), null, null,
                    ui.groupName(chat), circle != null ? ui.members(circle.members().size()) : chat != null && !chat.gone()
                    ? ui.members(chat.members()) : ui.t("chat.group.left"), SocialUi.MUTED, muted, true);
        }
        if (Conv.isGroup(selected)) {
            Group gr = c.group(Conv.groupId(selected));
            return new Header(gr, null, gr.icon, gr.color, null, null, gr.name, ui.members(gr.members.size()) + " · " + ui.t("chat.group.old"),
                    SocialUi.WARN, muted, false);
        }
        String other = Conv.other(selected, c.self().uuid);
        Presence p = c.presenceOf(other);
        return new Header(null, null, null, 0, other, p, c.nameOf(other), ui.presenceText(p), p.online() ? SocialUi.MUTED : SocialUi.DIM, muted,
                c.friend(other) != null);
    }

    /** Who is writing here right now, or null. */
    private String typing(SocialClient c, Header head) {
        if (head.other != null) {
            return c.isTyping(head.other) ? ui.t("chat.typing") : null;
        }
        List<String> who = head.circle == null ? List.of() : c.typingIn(head.circle);
        return switch (who.size()) {
            case 0 -> null;
            case 1 -> ui.t("chat.typing.one", c.nameOf(who.get(0)));
            default -> ui.t("chat.typing.many");
        };
    }

    private void renderChat(HudGraphics g, SocialClient c, int x, int y, int w, int h) {
        g.card(x, y, w, h, 4, SocialUi.SURFACE, SocialUi.BORDER);
        Header head = header;
        ui.standard = null;
        if (head == null) {
            String s = c.status() == SocialClient.Status.ONLINE ? c.groups().isEmpty() && c.circles().isEmpty() ? ui.t("groups.none") : ui.t("chat.choose")
                    : ui.t("chat.offline");
            List<String> lines = ui.wrap(g, s, w - 20);
            for (int i = 0; i < lines.size(); i++) {
                ui.centered(g, lines.get(i), x, y + h / 2 - 4 + i * 11, w, SocialUi.MUTED);
            }
            return;
        }
        Group gr = head.group;
        String other = head.other;
        int hy = y + 4;
        if (other == null) {
            SocialUi.groupTile(g, head.icon, head.tile, x + 6, hy, 16);
        } else {
            Faces.draw(g, other, head.title, x + 6, hy, 16);
            SocialUi.dot(g, head.presence, x + 19, hy + 13, SocialUi.SURFACE);
        }
        boolean muted = head.muted;
        int bw = 34;
        int bxInfo = x + w - 6 - bw;
        int bxMute = bxInfo - 4 - bw;
        int titleW = bxMute - (x + 27) - 4 - (gr != null ? 0 : 17);
        ui.text(g, head.title, x + 27, hy, titleW, SocialUi.TEXT);
        String typing = typing(c, head);
        if (typing != null) {
            ui.small(g, typing, x + 27, hy + 10, titleW, LumoraTheme.accentHover());
        } else {
            ui.small(g, head.line, x + 27, hy + 10, titleW, head.color);
        }
        if (gr == null) {
            direct.show(other != null ? other : head.circle, head.title, other == null);
            ui.button(g, bxMute - 17, hy + 1, 13, 13, "⋯", SocialUi.SURFACE_2, SocialUi.TEXT, () -> direct.chatMenu(c, () -> plain(true)));
        }
        ui.button(g, bxInfo, hy + 1, bw, 13, infoOpen ? ui.t("chat.info.open") : ui.t("chat.info.closed"),
                infoOpen ? SocialUi.SELECTED : SocialUi.SURFACE_2, SocialUi.TEXT, () -> {
                    infoOpen = !infoOpen;
                    groupInfo.back();
                    circleInfo.back();
                });
        String sel = selected;
        ui.button(g, bxMute, hy + 1, bw, 13, muted ? ui.t("chat.unmute") : ui.t("chat.mute"), SocialUi.SURFACE_2, muted ? SocialUi.WARN
                : SocialUi.TEXT,
                () -> ui.run(c.setMuted(sel, !muted), null));
        g.fill(x + 1, y + 23, x + w - 1, y + 24, SocialUi.BORDER);
        // input
        int iy = y + h - 21;
        int end = iy - 3;
        if (gr == null && !plain) {
            end = direct.composer(g, c, head.canSend, x, y, w, h);
        } else if (other != null) {
            ui.small(g, ui.t("chat.plain.hint"), x + 8, iy + 5, w - 70, SocialUi.WARN);
            ui.button(g, x + w - 56, iy, 50, 16, ui.t("chat.back"), SocialUi.SURFACE_2, SocialUi.TEXT, () -> plain(false));
        } else {
            ui.small(g, ui.t("chat.plain.hint"), x + 8, iy + 5, w - 16, SocialUi.WARN);
        }
        // info column: beside the chat when both fit, else (small GUI) as an overlay that starts closed
        int columnW = Math.max(120, Math.min(170, (int) (w * 0.42)));
        boolean fits = w - columnW >= 200;
        if (!infoDecided) {
            infoDecided = true;
            infoOpen = fits;
        }
        boolean overlay = infoOpen && !fits;
        int infoW = infoOpen ? (overlay ? Math.min(w - 30, 170) : columnW) : 0;
        chatX1 = x + 1;
        chatY1 = y + 25;
        chatX2 = overlay ? x + w - 1 : x + w - 1 - infoW;
        chatY2 = end;
        if (gr == null && !plain) {
            int unseen = other == null ? 0 : c.plainUnread(selected);
            if (unseen > 0) { // from a friend whose Lumora is too old
                ui.button(g, chatX1 + 5, chatY1 + 2, chatX2 - chatX1 - 10, 13, ui.t("chat.plain.new", Integer.toString(unseen)),
                        SocialUi.SURFACE_2, SocialUi.WARN, () -> plain(true));
                chatY1 += 17;
            }
            direct.messages(g, chatX1, chatY1, chatX2, chatY2);
        } else {
            renderMessages(g, c, gr, chatX1, chatY1, chatX2, chatY2);
        }
        if (infoW > 0) {
            int ix = x + w - infoW;
            if (overlay) {
                g.fill(ix - 1, y + 24, x + w - 1, end, SocialUi.SURFACE);
                // clicks on the overlay background must not reach the messages below
                ui.hit(ix, y + 24, x + w - 1, end, () -> { });
            }
            g.fill(ix, y + 24, ix + 1, end, SocialUi.BORDER);
            if (gr != null) {
                groupInfo.render(g, c, gr, ix + 1, y + 24, infoW - 2, end - (y + 24));
            } else if (other == null) {
                circleInfo.render(g, c, head.circle, ix + 1, y + 24, infoW - 2, end - (y + 24));
            } else {
                details.show(other, head.title);
                details.render(g, c, ix + 1, y + 24, infoW - 2, end - (y + 24), false);
            }
        }
    }

    /** Messages from before encryption: of a group, or the old ones of a direct chat. */
    private void renderMessages(HudGraphics g, SocialClient c, Group gr, int x1, int y1, int x2, int y2) {
        String me = c.self().uuid;
        List<ChatMessage> msgs = c.messages(selected);
        ConversationInfo ci = c.conversation(selected);
        long othersRead = ci == null ? 0 : ci.othersRead;
        int w = x2 - x1;
        int maxBubble = Math.max(60, (int) ((w - 30) * 0.75));
        int textMax = maxBubble - 10;
        // layout pass
        record Item(int kind, String sender, String text, long at, boolean own, boolean header, int status, List<String> lines, int h) {
        }
        List<Item> items = new ArrayList<>();
        LocalDate lastDay = null;
        String lastSender = null;
        long lastAt = 0;
        int total = 4;
        for (ChatMessage m : msgs) {
            LocalDate d = Instant.ofEpochMilli(m.at).atZone(ZoneId.systemDefault()).toLocalDate();
            if (!d.equals(lastDay)) {
                items.add(new Item(0, null, dayLabel(ui, d), m.at, false, false, 0, List.of(), 14));
                total += 14;
                lastDay = d;
                lastSender = null;
            }
            boolean own = m.sender.equals(me);
            boolean header = !own && (!m.sender.equals(lastSender) || m.at - lastAt > 300_000);
            List<String> lines = ui.wrap(g, m.text, textMax);
            int bh = lines.size() * 10 + 9;
            int ih = bh + (header ? 11 : 0) + (header ? 4 : 2);
            items.add(new Item(1, m.sender, m.text, m.at, own, header, own ? (othersRead >= m.id ? 2 : 1) : 0, lines, ih));
            total += ih;
            lastSender = m.sender;
            lastAt = m.at;
        }
        total += 4;
        int view = y2 - y1;
        long firstId = msgs.isEmpty() ? -1 : msgs.get(0).id;
        if (firstId == lastFirstId && chatScroll > 0) {
            chatScroll += total - lastContentHeight; // a new one below: what is being read stays in its place
        }
        lastFirstId = firstId;
        lastContentHeight = total;
        int maxScroll = Math.max(0, total - view);
        chatScroll = Math.max(0, Math.min(maxScroll, chatScroll));
        if (chatScroll >= maxScroll - 2 && !c.historyComplete(selected)) {
            c.loadHistory(selected); // also the first page again if it could not be loaded
        }
        int y = y1 - (maxScroll - (int) chatScroll);
        ui.clip(g, x1, y1, x2, y2);
        if (items.isEmpty()) {
            String s = c.historyLoaded(selected) ? ui.t("chat.empty") : ui.t("chat.loading");
            ui.centered(g, s, x1, y1 + 20, w, SocialUi.MUTED);
        }
        y += 4;
        for (Item it : items) {
            if (y > y2 + 20) {
                break;
            }
            if (y + it.h < y1 - 20) {
                y += it.h;
                continue;
            }
            if (it.kind == 0) {
                int tw = SocialUi.smallWidth(g, it.text);
                int cx = x1 + w / 2;
                g.fill(x1 + 16, y + 6, cx - tw / 2 - 6, y + 7, SocialUi.BORDER);
                g.fill(cx + tw / 2 + 6, y + 6, x2 - 16, y + 7, SocialUi.BORDER);
                SocialUi.small(g, it.text, cx - tw / 2, y + 3, SocialUi.MUTED);
                y += it.h;
                continue;
            }
            int top = y + (it.header ? 4 : 2);
            if (it.header) {
                Faces.draw(g, it.sender, c.nameOf(it.sender), x1 + 6, top, 16);
                String name = c.nameOf(it.sender);
                g.text(name, x1 + 27, top, 0xFF000000 | Rules.nameColor(it.sender), false);
                if (gr != null) {
                    Role r = gr.roleOf(it.sender);
                    if (!Role.MEMBER.equals(r.id)) {
                        String tag = SocialUi.glyph(r.icon) + " " + r.name;
                        g.text(tag, x1 + 27 + g.textWidth(name) + 6, top, 0xFF000000 | r.color, false);
                    }
                }
                top += 11;
            }
            int lw = 0;
            for (String l : it.lines) {
                lw = Math.max(lw, g.textWidth(l));
            }
            String time = TIME.format(Instant.ofEpochMilli(it.at).atZone(ZoneId.systemDefault()));
            String marks = it.status == 2 ? " ✔✔" : it.status == 1 ? " ✔" : "";
            int metaW = SocialUi.smallWidth(g, time + marks);
            int bw = Math.min(maxBubble, Math.max(lw, metaW) + 10);
            int bh = it.lines.size() * 10 + 9;
            int bx = it.own ? x2 - 6 - bw : x1 + 27;
            int fill = it.own ? SocialUi.OWN : SocialUi.SURFACE_2;
            g.roundedRect(bx, top, bw, bh, 4, fill);
            int ly = top + 3;
            for (String l : it.lines) {
                g.text(l, bx + 5, ly, SocialUi.TEXT, false);
                ly += 10;
            }
            int mxr = bx + bw - 4 - metaW;
            SocialUi.small(g, time, mxr, top + bh - 7, it.own ? 0xFFC4D3EA : SocialUi.MUTED);
            if (!marks.isEmpty()) {
                SocialUi.small(g, marks, mxr + SocialUi.smallWidth(g, time), top + bh - 7, it.status == 2 ? 0xFFB5D7FD : 0xFFA9BEDC);
            }
            y += it.h;
        }
        ui.unclip(g);
        if (chatScroll > 30) {
            ui.button(g, x2 - 22, y2 - 16, 16, 13, "▾", SocialUi.SURFACE_2, SocialUi.TEXT, () -> chatScroll = 0);
        }
    }

    static String dayLabel(SocialUi ui, LocalDate d) {
        LocalDate today = LocalDate.now();
        if (d.equals(today)) {
            return ui.t("chat.today");
        }
        if (d.equals(today.minusDays(1))) {
            return ui.t("chat.yesterday");
        }
        return ui.dates.format(d).toUpperCase(Locale.ROOT);
    }

    // ------------------------------------------------------------------ input

    void scrolled(double x, double y, double delta) {
        if (x >= listX && x < listX + listW && y >= listY && y < listY + listH) {
            listScroll -= delta * ROW;
        } else if (infoOpen && selected != null
                && (Conv.isEncryptedGroup(selected) ? circleInfo.scrolled(x, y, delta) : Conv.isGroup(selected)
                ? groupInfo.scrolled(x, y, delta) : details.scrolled(x, y, delta))) {
            return;
        } else if (encrypted()) {
            direct.scrolled(x, y, delta);
        } else if (x >= chatX1 && x < chatX2 && y >= chatY1 && y < chatY2) {
            chatScroll += delta * 20;
        }
    }

    boolean key(int key) {
        if (key == Keys.TAB) {
            return encrypted() && direct.tab();
        }
        if (encrypted() && (key == Keys.PAGE_UP || key == Keys.PAGE_DOWN)) {
            direct.scroll(key == Keys.PAGE_UP ? 80 : -80);
        } else if (key == Keys.PAGE_UP) {
            chatScroll += 80;
        } else if (key == Keys.PAGE_DOWN) {
            chatScroll = Math.max(0, chatScroll - 80);
        } else {
            return false;
        }
        return true;
    }

    /** Escape: true if there was something to end here. */
    boolean back() {
        if (preview != null) {
            preview = null;
            return true;
        }
        if (plain) {
            plain(false);
            return true;
        }
        return encrypted() ? direct.back() || Conv.isEncryptedGroup(selected) && circleInfo.back() : groupInfo.back();
    }
}
