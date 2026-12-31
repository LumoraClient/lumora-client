package dev.lumora.core.social;

import dev.lumora.api.input.Keys;
import dev.lumora.api.render.HudGraphics;
import dev.lumora.core.theme.LumoraTheme;
import dev.lumora.core.ui.PopupMenu;
import dev.lumora.social.LocalNotes;
import dev.lumora.social.Rules;
import dev.lumora.social.SocialClient;
import dev.lumora.social.model.Folder;
import dev.lumora.social.model.Friend;
import dev.lumora.social.model.FriendMetas;
import dev.lumora.social.model.StatusText;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * The friends: a searchable list with folders on the left ({@link FriendRows}) and the chosen friend on the right. A
 * click chooses, a second one opens the chat, the right button opens a menu, dragging sorts; Ctrl with the arrow keys
 * sorts by keyboard.
 */
final class FriendsPane {
    static final int ROW = 22;
    private static final int NO_FOLDER = -1;
    /** No part of the list: the friend was chosen elsewhere. */
    private static final int ANYWHERE = Integer.MIN_VALUE;
    /** How fast the list moves while a friend is held at its edge, in pixels per second. */
    private static final int EDGE_SPEED = 140;
    private static final int DRAG_FROM = 4;
    private static final long DOUBLE_CLICK_MS = 400;
    private static final long NOTES_MS = 1000;

    private final SocialUi ui;
    private final SocialView view;
    private final FriendActions actions;
    private final FriendDetails details;
    private final TextInput search = new TextInput(100);
    private final TextInput addField = new TextInput(16);
    private final TextInput folderField = new TextInput(Rules.FOLDER_NAME_MAX);
    private final Set<Integer> closed = new HashSet<>();
    /** Folder being named: 0 for a new one. */
    private int naming = NO_FOLDER;
    private List<FriendRows.Row> rows = List.of();
    // what the rows were made of; 0: make them again
    private int rowsMade;
    private String rowsSearch = "";
    private double scroll;
    private int listX, listY, listW, listH;
    /** The chosen friend, null for none. */
    private String selected;
    /** Where in the list he was chosen: a friend can be in several parts. */
    private int selectedPart = ANYWHERE;
    /** His row, -1 for none. */
    private int selectedRow = -1;
    private String lastClicked;
    private long lastClickAt;
    private long notesAt;
    // dragging a friend
    private FriendRows.Row pressed;
    private double pressX, pressY;
    private boolean dragging;
    private long draggedAt;
    private final Runnable clickList = this::clickList;

    FriendsPane(SocialUi ui, SocialView view, FriendActions actions, FriendDetails details) {
        this.ui = ui;
        this.view = view;
        this.actions = actions;
        this.details = details;
        addField.enter = this::add;
        folderField.enter = this::saveFolder;
        folderField.leave = () -> naming = NO_FOLDER;
        search.enter = () -> ui.focus(null);
    }

    /** Shows a player, also one who is no friend. */
    void select(String uuid, String name) {
        select(uuid, name, ANYWHERE);
    }

    private void select(String uuid, String name, int part) {
        ui.focus(null); // saves a note being written about the one before
        selected = uuid;
        selectedPart = part;
        selectedRow = row(false);
        details.show(uuid, name);
    }

    /** The row of the chosen player: where he was chosen, else the first one; -1 for none. */
    private int row(boolean ownOrder) {
        int first = -1;
        for (int i = 0; i < rows.size(); i++) {
            FriendRows.Row r = rows.get(i);
            // "on this server" repeats friends of the other parts and has no order of its own
            if (r.heading() || !r.uuid().equals(selected) || ownOrder && r.part == FriendRows.HERE) {
                continue;
            }
            if (r.part == selectedPart) {
                return i;
            }
            first = first < 0 ? i : first;
        }
        return first;
    }

    void render(HudGraphics g, SocialClient c, int x, int y, int w, int h) {
        int sideW = Math.max(112, Math.min(200, (int) (w * 0.42)));
        renderList(g, c, x, y, sideW, h);
        int dx = x + sideW + 6;
        int dw = w - sideW - 6;
        g.card(dx, y, dw, h, 4, SocialUi.SURFACE, SocialUi.BORDER);
        if (selected == null) {
            ui.centered(g, c.status() == SocialClient.Status.ONLINE ? ui.t("friends.choose") : ui.t("chat.offline"), dx + 6,
                    y + h / 2 - 4, dw - 12, SocialUi.MUTED);
        } else {
            details.render(g, c, dx + 1, y + 1, dw - 2, h - 2, true);
        }
    }

    private void rebuild(SocialClient c) {
        if (rowsMade == ui.state() && rowsSearch.equals(search.value())) {
            return;
        }
        String linked = Rules.linkedPlayer(search.value());
        if (linked != null) { // a link to a profile was pasted
            search.clear();
            select(linked, "");
        }
        rowsMade = ui.state();
        rowsSearch = search.value();
        Set<String> here = ui.social.serverPlayers().uuids();
        String me = c.self().uuid;
        FriendMetas metas = c.metas();
        rows = FriendRows.build(new FriendRows.Source(c.requests(), c.friends(), metas, ui.notes, rowsSearch, closed, here::contains,
                u -> c.unread(dev.lumora.social.Conv.dm(me, u)), ui::friendLine, this::title));
        selectedRow = row(false);
        notesAt = 0;
    }

    private String title(int part) {
        return switch (part) {
            case FriendRows.REQUESTS -> ui.t("friends.requests");
            case FriendRows.HERE -> ui.t("friends.here");
            case FriendRows.PINNED -> ui.t("friends.pinned");
            case FriendRows.FAVORITES -> ui.t("friends.favorites");
            case FriendRows.OTHERS -> ui.t("friends");
            default -> actions.folderName(part);
        };
    }

    private void renderList(HudGraphics g, SocialClient c, int x, int y, int w, int h) {
        g.card(x, y, w, h, 4, SocialUi.SURFACE, SocialUi.BORDER);
        boolean folders = c.can("friend.meta");
        int buttons = folders ? 36 : 18;
        ui.field(g, search, x + 4, y + 4, w - 8 - buttons, 14, ui.t("friends.search"));
        ui.button(g, x + w - 4 - buttons + 4, y + 4, 14, 14, "+", SocialUi.SURFACE_2, SocialUi.TEXT, () -> {
            boolean close = ui.focused(addField);
            addField.clear();
            ui.focus(close ? null : addField);
        });
        if (folders) {
            ui.button(g, x + w - 18, y + 4, 14, 14, "▤", SocialUi.SURFACE_2, SocialUi.TEXT, () -> name(naming == 0 ? NO_FOLDER : 0));
        }
        int top = y + 21;
        if (ui.focused(addField)) {
            ui.field(g, addField, x + 4, top, w - 8, 15, ui.t("friends.name"));
            top += 18;
        } else if (naming != NO_FOLDER) {
            ui.field(g, folderField, x + 4, top, w - 8, 15, ui.t("folder.name"));
            top += 18;
        }
        rebuild(c);
        listX = x + 1;
        listY = top;
        listW = w - 2;
        listH = y + h - 1 - top;
        if (rows.isEmpty()) {
            boolean none = search.isEmpty();
            ui.paragraph(g, none ? c.friends().isEmpty() ? ui.t("friends.none") : "" : ui.t("friends.not_found"), x + 6, top + 4, w - 12,
                    SocialUi.MUTED);
            return;
        }
        int maxScroll = Math.max(0, rows.size() * ROW - listH);
        if (dragging) {
            scrollAtEdge();
        }
        scroll = Math.max(0, Math.min(maxScroll, scroll));
        ui.clip(g, listX, listY, listX + listW, listY + listH);
        ui.hit(listX, listY, listX + listW, listY + listH, clickList);
        int first = (int) scroll / ROW;
        int yy = listY - (int) scroll % ROW;
        notes(first);
        for (int i = first; i < rows.size() && yy < listY + listH; i++, yy += ROW) {
            FriendRows.Row r = rows.get(i);
            if (r.heading()) {
                heading(g, r, yy);
            } else if (r.request != null) {
                request(g, c, r, i, yy);
            } else {
                friend(g, r, i, yy);
            }
        }
        if (dragging) {
            dropMark(g);
        }
        ui.unclip(g);
        if (maxScroll > 0) {
            int bar = Math.max(12, listH * listH / (rows.size() * ROW));
            int by = listY + (int) ((listH - bar) * scroll / maxScroll);
            g.fill(listX + listW - 2, by, listX + listW - 1, by + bar, 0x60FFFFFF);
        }
    }

    /** What addons show at the visible friends, asked once a second. */
    private void notes(int first) {
        long now = System.currentTimeMillis();
        if (now - notesAt < NOTES_MS && first == notesFirst) {
            return;
        }
        notesAt = now;
        notesFirst = first;
        int last = Math.min(rows.size(), first + listH / ROW + 2);
        for (int i = first; i < last; i++) {
            FriendRows.Row r = rows.get(i);
            if (r.friend != null && r.friend.presence.online()) {
                r.note(ui.social.friendNote(r.friend.profile.uuid).orElse(null));
            }
        }
    }

    private int notesFirst = -1;

    private void heading(HudGraphics g, FriendRows.Row r, int y) {
        if (ui.over(listX, y, listW, ROW)) {
            g.roundedRect(listX + 1, y + 6, listW - 2, ROW - 7, 3, 0x6616213A);
        }
        SocialUi.small(g, r.open ? "▾" : "▸", listX + 4, y + 10, SocialUi.MUTED);
        int tx = listX + 12;
        if (r.color != 0) {
            g.roundedRect(tx, y + 11, 4, 4, 2, 0xFF000000 | r.color);
            tx += 7;
        }
        r.cut(g, ui, listX + listW - tx - 26, true);
        SocialUi.small(g, r.shownTitle, tx, y + 10, SocialUi.MUTED);
        SocialUi.small(g, r.line, listX + listW - 5 - r.lineWidth, y + 10, SocialUi.DIM);
    }

    private void request(HudGraphics g, SocialClient c, FriendRows.Row r, int index, int y) {
        boolean incoming = r.request.incoming;
        String uuid = r.request.profile.uuid;
        background(g, index, y);
        Faces.draw(g, uuid, r.title, listX + 4, y + 3, 16);
        int textW = listW - 26 - (incoming ? 32 : 18);
        ui.text(g, r.title, listX + 24, y + 3, textW, SocialUi.TEXT);
        ui.small(g, incoming ? ui.t("request.incoming") : ui.t("request.outgoing"), listX + 24, y + 13, textW,
                incoming ? LumoraTheme.accentHover() : SocialUi.MUTED);
        int bx = listX + listW - 17;
        ui.button(g, bx, y + 5, 12, 12, "✖", 0x55F2555A, SocialUi.FAIL, () -> ui.run(c.declineFriend(uuid), null));
        if (incoming) {
            ui.button(g, bx - 14, y + 5, 12, 12, "✔", 0x553DD68C, SocialUi.OK, () -> ui.run(c.acceptFriend(uuid), null));
        }
    }

    private void background(HudGraphics g, int index, int y) {
        boolean chosen = index == selectedRow;
        if (chosen || ui.over(listX, y, listW, ROW)) {
            g.roundedRect(listX + 1, y + 1, listW - 3, ROW - 2, 3, chosen ? SocialUi.SELECTED : 0x6616213A);
        }
    }

    private void friend(HudGraphics g, FriendRows.Row r, int index, int y) {
        Friend f = r.friend;
        boolean online = f.presence.online();
        background(g, index, y);
        if (r.color != 0) {
            g.fill(listX + 1, y + 4, listX + 3, y + ROW - 4, 0xFF000000 | r.color);
        }
        Faces.draw(g, f.profile.uuid, f.profile.name, listX + 5, y + 3, 16);
        SocialUi.dot(g, f.presence, listX + 18, y + 16, index == selectedRow ? SocialUi.SELECTED : SocialUi.SURFACE);
        int right = listX + listW - 5;
        if (r.unread > 0) {
            ui.badge(g, r.unread, right, y + 6);
            right -= 16;
        }
        StatusText s = f.statusText;
        if (s != null && !s.emoji.isEmpty() && s.visible(System.currentTimeMillis()) && ui.emoji(g, s.emoji, right - 10, y + 6, 10)) {
            right -= 13;
        }
        int textX = listX + 25;
        r.cut(g, ui, right - textX, false);
        g.text(r.shownTitle, textX, y + 3, online ? SocialUi.TEXT : SocialUi.MUTED, false);
        if (f.profile.rank.shown()) {
            g.text(Ranks.symbol(f.profile.rank), textX + r.titleWidth + 3, y + 3, 0xFF000000 | f.profile.rank.color, false);
        }
        SocialUi.small(g, r.shownLine, textX, y + 13, online ? SocialUi.MUTED : SocialUi.DIM);
    }

    // ------------------------------------------------------------------ input

    private int index(double x, double y) {
        if (x < listX || x >= listX + listW || y < listY || y >= listY + listH) {
            return -1;
        }
        int i = (int) (y - listY + (int) scroll) / ROW;
        return i < rows.size() ? i : -1;
    }

    private FriendRows.Row at(double x, double y) {
        int i = index(x, y);
        return i < 0 ? null : rows.get(i);
    }

    private void clickList() {
        FriendRows.Row r = at(ui.clickX, ui.clickY);
        if (r == null) {
            return;
        }
        if (r.heading()) {
            if (r.part != FriendRows.FOUND) {
                toggle(r.part);
            }
            return;
        }
        String uuid = r.uuid();
        long now = System.currentTimeMillis();
        boolean twice = uuid.equals(lastClicked) && now - lastClickAt < DOUBLE_CLICK_MS;
        lastClicked = twice ? null : uuid;
        lastClickAt = now;
        select(uuid, r.title, r.part);
        if (r.friend != null) {
            if (twice) {
                view.chat(uuid);
                return;
            }
            pressed = r;
            pressX = ui.clickX;
            pressY = ui.clickY;
        }
    }

    private void toggle(int part) {
        if (!closed.remove(part)) {
            closed.add(part);
        }
        rowsMade = 0;
    }

    /** The right mouse button. */
    void menu(double x, double y) {
        FriendRows.Row r = at(x, y);
        if (r == null) {
            return;
        }
        if (r.friend != null) {
            select(r.friend.profile.uuid, r.title, r.part);
            actions.menu(r.friend);
        } else if (r.heading() && r.part > 0) {
            folderMenu(r.part);
        }
    }

    private void folderMenu(int id) {
        SocialClient c = ui.social.client();
        List<Folder> all = FriendRows.folders(c.metas());
        Folder f = c.metas().folder(id);
        if (f == null) {
            return;
        }
        int at = all.indexOf(f);
        PopupMenu m = new PopupMenu((int) ui.clickX, (int) ui.clickY);
        m.add(PopupMenu.Item.header(actions.folderName(id)));
        m.add(PopupMenu.Item.of(ui.t("folder.rename"), () -> name(id)));
        m.add(PopupMenu.Item.of(ui.t("friend.color"), () -> actions.colors(actions.folderName(id), f.color,
                rgb -> ui.run(c.saveFolder(id, f.position, rgb, f.icon), null))));
        if (at > 0) {
            m.add(PopupMenu.Item.of(ui.t("folder.up"), () -> swap(c, all, at, at - 1)));
        }
        if (at < all.size() - 1) {
            m.add(PopupMenu.Item.of(ui.t("folder.down"), () -> swap(c, all, at, at + 1)));
        }
        m.add(PopupMenu.Item.of(ui.t("folder.delete"), () -> actions.ask(ui.t("folder.delete.confirm", actions.folderName(id)), () ->
                c.deleteFolder(id).whenComplete((r, e) -> {
                    if (e != null) {
                        ui.toastFailure(e);
                    } else {
                        ui.social.nameFolder(id, "");
                    }
                }))));
        ui.open(m);
    }

    /** Changes the places of two folders; folders from before with the same place get new ones. */
    private void swap(SocialClient c, List<Folder> all, int a, int b) {
        for (int i = 0; i < all.size(); i++) {
            int to = i == a ? b : i == b ? a : i;
            int position = (to + 1) * Rules.POSITION_STEP;
            Folder f = all.get(i);
            if (f.position != position) {
                ui.run(c.saveFolder(f.id, position, f.color, f.icon), null);
            }
        }
    }

    private void name(int id) {
        if (id == NO_FOLDER) {
            ui.focus(null);
            return;
        }
        ui.focus(null);
        LocalNotes n = ui.social.notes();
        folderField.set(id == 0 || n == null ? "" : n.view().folder(id));
        naming = id;
        ui.focus(folderField);
    }

    private void saveFolder() {
        String name = folderField.value().strip();
        int id = naming;
        ui.focus(null);
        if (name.isEmpty()) {
            return;
        }
        if (id > 0) {
            ui.social.nameFolder(id, name);
            return;
        }
        SocialClient c = ui.social.client();
        int position = Rules.POSITION_STEP;
        for (Folder f : c.metas().folders) {
            position = Math.max(position, Rules.position((long) f.position + Rules.POSITION_STEP));
        }
        c.saveFolder(0, position, 0, "").whenComplete((created, e) -> {
            if (e != null) {
                ui.toastFailure(e);
            } else {
                ui.social.nameFolder(created, name);
            }
        });
    }

    private void add() {
        String name = addField.value().strip();
        if (!name.isEmpty()) {
            ui.run(ui.social.client().addFriend(name), ui.t("request.sent", name));
        }
        addField.clear();
        ui.focus(null);
    }

    void dragged(double x, double y) {
        if (pressed == null || !ui.social.client().can("friend.meta") || pressed.part == FriendRows.HERE
                || pressed.part == FriendRows.FOUND) {
            return;
        }
        if (!dragging && Math.abs(x - pressX) + Math.abs(y - pressY) >= DRAG_FROM) {
            dragging = true;
            draggedAt = System.nanoTime();
        }
    }

    /** Moves the list while a friend is held at its upper or lower edge, also when the mouse rests there. */
    private void scrollAtEdge() {
        long now = System.nanoTime();
        double seconds = Math.min(0.1, (now - draggedAt) / 1e9);
        draggedAt = now;
        if (ui.my < listY + 10) {
            scroll -= EDGE_SPEED * seconds;
        } else if (ui.my > listY + listH - 10) {
            scroll += EDGE_SPEED * seconds;
        }
    }

    /** Another part of the view opens: the friend stays where he is. */
    void stopDragging() {
        lastClicked = null;
        pressed = null;
        dragging = false;
    }

    /** Whether the dragged friend can go to the part of this row. */
    private static boolean droppable(FriendRows.Row to) {
        return to != null && to.part != FriendRows.HERE && to.part != FriendRows.REQUESTS;
    }

    void released(double x, double y) {
        FriendRows.Row from = pressed;
        boolean moved = dragging;
        pressed = null;
        dragging = false;
        if (!moved || from == null) {
            return;
        }
        FriendRows.Row to = at(x, y);
        if (!droppable(to)) {
            return;
        }
        String uuid = from.friend.profile.uuid;
        if (to.part != from.part) {
            actions.moveTo(uuid, from.part, to.part);
        } else if (to.friend != null && !to.friend.profile.uuid.equals(uuid)) {
            boolean below = lowerHalf(y);
            actions.order(uuid, below ? after(to) : to.friend.profile.uuid);
        }
    }

    private boolean lowerHalf(double y) {
        return Math.floorMod((int) (y - listY + (int) scroll), ROW) >= ROW / 2;
    }

    /** The friend below a row in the same part, or null at its end. */
    private String after(FriendRows.Row r) {
        int i = rows.indexOf(r) + 1;
        return i < rows.size() && rows.get(i).part == r.part && rows.get(i).friend != null ? rows.get(i).friend.profile.uuid : null;
    }

    private void dropMark(HudGraphics g) {
        int i = index(ui.mx, ui.my);
        FriendRows.Row to = i < 0 ? null : rows.get(i);
        if (pressed != null) {
            SocialUi.Cut name = ui.cut(g, pressed.title, listW, false);
            g.roundedRect(ui.mx + 6, ui.my - 6, name.width + 8, 12, 3, 0xE01F3048);
            g.text(name.text, ui.mx + 10, ui.my - 4, SocialUi.TEXT, false);
        }
        if (pressed == null || !droppable(to)) {
            return;
        }
        int y = listY - (int) scroll + i * ROW;
        if (to.part != pressed.part) {
            while (i > 0 && !rows.get(i).heading()) {
                i--;
            }
            y = listY - (int) scroll + i * ROW;
            g.outline(listX + 1, y + 5, listW - 2, ROW - 5, LumoraTheme.accent());
        } else if (to.friend != null) {
            int ly = y + (lowerHalf(ui.my) ? ROW : 0);
            g.fill(listX + 2, ly - 1, listX + listW - 2, ly + 1, LumoraTheme.accent());
        }
    }

    boolean scrolled(double x, double y, double delta) {
        if (x >= listX && x < listX + listW && y >= listY && y < listY + listH) {
            scroll -= delta * ROW;
            return true;
        }
        return details.scrolled(x, y, delta);
    }

    boolean key(int key, boolean ctrl) {
        if (ui.editing() && !ui.focused(search)) {
            return false;
        }
        if (SocialUi.enter(key) && ui.focused(search)) {
            for (FriendRows.Row r : rows) {
                if (r.friend != null) {
                    select(r.friend.profile.uuid, r.title, r.part);
                    break;
                }
            }
            return true;
        }
        if (SocialUi.enter(key) && selected != null && ui.social.client().friend(selected) != null) {
            view.chat(selected);
            return true;
        }
        if (key != Keys.UP && key != Keys.DOWN) {
            return false;
        }
        int step = key == Keys.UP ? -1 : 1;
        int at = row(ctrl);
        int to = at < 0 ? step > 0 ? 0 : rows.size() - 1 : at + step;
        while (to >= 0 && to < rows.size() && rows.get(to).friend == null) {
            to += step;
        }
        if (to < 0 || to >= rows.size()) {
            return true;
        }
        FriendRows.Row row = rows.get(to);
        if (ctrl && at >= 0) {
            if (row.part == rows.get(at).part && row.part != FriendRows.FOUND && ui.social.client().can("friend.meta")) {
                actions.order(selected, step < 0 ? row.friend.profile.uuid : after(row));
            }
            return true;
        }
        select(row.friend.profile.uuid, row.title, row.part);
        if (to * ROW < scroll) {
            scroll = to * ROW;
        } else if ((to + 1) * ROW > scroll + listH) {
            scroll = (to + 1) * ROW - listH;
        }
        return true;
    }

    /** Gives the keyboard to the search (Ctrl+F). */
    void search() {
        ui.focus(search);
    }

    /** Escape: true if there was something to end here. */
    boolean back() {
        if (!search.isEmpty()) {
            search.clear();
            return true;
        }
        return false;
    }

    List<FriendRows.Row> rows() {
        return rows;
    }

    /** The row the keyboard is on, -1 for none. */
    int selectedRow() {
        return selectedRow;
    }

    /** A friend is being moved. */
    boolean dragging() {
        return dragging;
    }

    String selected() {
        return selected;
    }
}
