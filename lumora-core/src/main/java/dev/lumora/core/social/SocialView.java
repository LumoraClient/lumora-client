package dev.lumora.core.social;

import dev.lumora.api.input.Keys;
import dev.lumora.api.render.HudGraphics;
import dev.lumora.api.screen.AddonView;
import dev.lumora.core.connection.ConnectionView;
import dev.lumora.core.screen.ViewManager;
import dev.lumora.core.theme.LumoraTheme;
import dev.lumora.core.ui.PopupMenu;
import dev.lumora.social.Conv;
import dev.lumora.social.Endpoint;
import dev.lumora.social.SocialClient;
import dev.lumora.social.SocialText;
import dev.lumora.social.e2ee.Chats;
import dev.lumora.social.model.Privacy;
import dev.lumora.social.model.Profile;

import java.util.List;
import java.util.function.Consumer;

/**
 * Lumora Social in the game, the same for every Minecraft version: friends ({@link FriendsPane}), messages
 * ({@link ChatPane}), party ({@link PartyPane}), finding players ({@link DiscoverPane}), what happened ({@link HistoryPane}) and settings ({@link SettingsPane}) behind a bar on the left. This class
 * has the frame around them, hands the input to the open part and draws what lies over it (menus, the report).
 */
public final class SocialView implements AddonView {
    enum Section { FRIENDS, MESSAGES, PARTY, DISCOVER, HISTORY, SETTINGS }

    /** Below this width the bar has symbols only. */
    private static final int WIDE = 420;

    private final LumoraSocial social;
    private final ViewManager.Platform screens;
    private final SocialUi ui;
    private final FriendsPane friends;
    private final ChatPane chat;
    private final PartyPane party;
    private final DiscoverPane discover;
    private final HistoryPane history;
    private final SettingsPane settings;
    /** What the screen knows this view as (guarded). */
    private AddonView shownAs = this;
    private boolean drawn;
    /** Where to go when the view is drawn for the first time, or null. */
    private final Consumer<SocialView> first;
    private Section section = Section.FRIENDS;
    private ReportDialog report;
    /** First half of a character typed as two UTF-16 units (0: none). */
    private char highSurrogate;
    // what title and navigation show, made again only after a change
    private int made;
    private String status = "";
    private int statusColor;
    private boolean rejected;
    private int requests;
    private int unread;
    private int invites;

    SocialView(LumoraSocial social, ViewManager.Platform screens, Consumer<SocialView> first) {
        this.first = first;
        this.social = social;
        this.screens = screens;
        this.ui = new SocialUi(social);
        FriendActions actions = new FriendActions(ui, this);
        this.friends = new FriendsPane(ui, this, actions, new FriendDetails(ui, this, actions));
        this.chat = new ChatPane(ui, this, actions);
        this.party = new PartyPane(ui, actions);
        this.discover = new DiscoverPane(ui, this);
        this.history = new HistoryPane(ui, this);
        this.settings = new SettingsPane(ui, this);
        String open = social.takeOpenConversation();
        if (open != null) {
            select(open); // opened from the player menu (Lumora message)
        }
    }

    void shownAs(AddonView guarded) {
        shownAs = guarded;
    }

    private void close() {
        screens.close(shownAs);
    }

    void copy(String text) {
        screens.setClipboard(text);
    }

    // ------------------------------------------------------------------ what the parts ask for

    /** Opens the messages on a conversation; null leaves the choice to the list. */
    public void select(String conv) {
        leave();
        section = Section.MESSAGES;
        chat.select(conv);
    }

    public String selected() {
        return chat.selected();
    }

    /** Opens the chat with a friend. */
    void chat(String uuid) {
        select(Conv.dm(social.client().self().uuid, uuid));
    }

    /** Shows a player, friend or not. */
    void profile(String uuid, String name) {
        show(Section.FRIENDS);
        friends.select(uuid, name);
    }

    void report(String uuid, String name) {
        report(uuid, name, List.of());
    }

    /** @param messages what the player chose to show the team */
    void report(String uuid, String name, List<Chats.Line> messages) {
        ReportDialog next = new ReportDialog(ui, uuid, name, messages);
        ui.open(new SocialUi.Window(next.field(), () -> report = null)); // closes one that is open
        report = next;
    }

    String privacyName(Privacy.Key key) {
        return settings.name(key);
    }

    void privacyLevel(HudGraphics g, SocialClient c, Privacy.Key key, int x, int y, int w) {
        settings.level(g, c, key, x, y, w);
    }

    void show(Section s) {
        if (section == s) {
            return;
        }
        leave();
        section = s;
        // a conversation counts as read only while it is on the screen
        social.viewing(s == Section.MESSAGES ? chat.selected() : null);
    }

    /** Ends what belongs to the part that is open. */
    private void leave() {
        ui.menu = null;
        ui.closeWindow();
        ui.focus(null);
        friends.stopDragging();
    }

    Section section() {
        return section;
    }

    FriendsPane friends() {
        return friends;
    }

    // ------------------------------------------------------------------ drawing

    @Override
    public void render(HudGraphics g, int width, int height, int mx, int my) {
        if (!drawn) {
            drawn = true;
            social.showing(this);
            if (first != null && social.client() != null) {
                first.accept(this);
            }
        }
        ui.frame(mx, my);
        ui.standard = null;
        int pw = Math.min(width - 12, 780);
        int ph = Math.min(height - 12, 460);
        int px = (width - pw) / 2;
        int py = (height - ph) / 2;
        if (social.inWorld()) {
            g.fill(0, 0, width, height, 0x88000000);
        } else {
            ConnectionView.background(g, width, height);
        }
        g.card(px, py, pw, ph, 6, SocialUi.BG, SocialUi.BORDER);
        SocialClient c = social.client();
        if (made != ui.state()) {
            made = ui.state();
            make(c);
        }
        title(g, c, px, py, pw);
        int top = py + 26;
        int bottom = py + ph - 6;
        if (c == null) {
            List<String> lines = ui.wrap(g, social.disabledReason(ui.texts), Math.min(300, pw - 40));
            int y = top + (bottom - top - lines.size() * 11) / 2;
            for (String l : lines) {
                ui.centered(g, l, px, y, pw, SocialUi.MUTED);
                y += 11;
            }
            return;
        }
        int nav = pw >= WIDE ? 78 : 20;
        navigation(g, px + 6, top, nav, bottom - top);
        int x = px + 6 + nav + 6;
        int w = px + pw - 6 - x;
        int h = bottom - top;
        switch (section) {
            case FRIENDS -> friends.render(g, c, x, top, w, h);
            case MESSAGES -> chat.render(g, c, x, top, w, h);
            case PARTY -> party.render(g, c, x, top, w, h);
            case DISCOVER -> discover.render(g, c, x, top, w, h);
            case HISTORY -> history.render(g, c, x, top, w, h);
            case SETTINGS -> settings.render(g, c, x, top, w, h);
        }
        if (report != null) {
            g.fill(px + 1, py + 22, px + pw - 1, py + ph - 1, 0xA0070B14);
            ui.front();
            report.render(g, c, px, py + 20, pw, ph - 20);
        }
        ui.drawToast(g, px, py, pw, ph);
        if (ui.menu != null) {
            ui.menu.render(g, width, height, mx, my);
        }
    }

    /** The texts of title and navigation. */
    private void make(SocialClient c) {
        if (c == null) {
            return;
        }
        requests = c.incomingRequests();
        unread = c.unreadTotal();
        invites = c.partyInvites().size();
        rejected = false;
        switch (c.status()) {
            case ONLINE -> {
                Profile me = c.self();
                status = me.name + " · " + (me.rank.shown() ? social.rankName(me.rank) + " · " : "") + Endpoint.display(c.uri());
                statusColor = SocialUi.OK;
            }
            case CONNECTING -> {
                status = ui.t("connecting", Endpoint.display(c.uri()));
                statusColor = SocialUi.WARN;
            }
            case REJECTED -> {
                status = ui.texts.get(c.statusText());
                statusColor = SocialUi.FAIL;
                rejected = true;
            }
            default -> {
                SocialText why = c.statusText();
                status = why.isEmpty() ? ui.t("retrying") : ui.t("retrying") + " (" + ui.texts.get(why) + ")";
                statusColor = SocialUi.WARN;
            }
        }
    }

    private void title(HudGraphics g, SocialClient c, int px, int py, int pw) {
        g.text("✦", px + 8, py + 7, LumoraTheme.accent(), false);
        g.text(ui.t("title"), px + 19, py + 7, SocialUi.TEXT, false);
        ui.button(g, px + pw - 20, py + 4, 15, 14, "✕", SocialUi.SURFACE_2, SocialUi.MUTED, this::close);
        g.fill(px + 1, py + 21, px + pw - 1, py + 22, SocialUi.BORDER);
        if (c == null) {
            return;
        }
        SocialUi.Cut st = ui.cut(g, status, pw - 160, true);
        int sw = st.smallWidth();
        SocialUi.small(g, st.text, px + pw - 26 - sw, py + 9, statusColor);
        g.fill(px + pw - 32 - sw, py + 10, px + pw - 29 - sw, py + 13, statusColor);
        if (rejected) {
            ui.button(g, px + pw - 90 - sw, py + 4, 54, 14, ui.t("retry"), SocialUi.SURFACE_2, SocialUi.TEXT, c::reconnect);
        }
    }

    private void navigation(HudGraphics g, int x, int y, int w, int h) {
        g.card(x, y, w, h, 4, SocialUi.SURFACE, SocialUi.BORDER);
        item(g, Section.FRIENDS, "☻", ui.t("nav.friends"), requests, x, y + 3, w);
        item(g, Section.MESSAGES, "✉", ui.t("nav.messages"), unread, x, y + 23, w);
        item(g, Section.PARTY, "⚑", ui.t("nav.party"), invites, x, y + 43, w);
        item(g, Section.DISCOVER, "★", ui.t("nav.discover"), 0, x, y + 63, w);
        item(g, Section.HISTORY, "♪", ui.t("nav.history"), social.alerts().waiting(), x, y + 83, w);
        item(g, Section.SETTINGS, "⚙", ui.t("nav.settings"), 0, x, y + 103, w);
    }

    private void item(HudGraphics g, Section s, String symbol, String label, int count, int x, int y, int w) {
        boolean chosen = section == s;
        if (chosen || ui.over(x + 2, y, w - 4, 18)) {
            g.roundedRect(x + 2, y, w - 4, 18, 3, chosen ? SocialUi.SELECTED : 0x6616213A);
        }
        int color = chosen ? LumoraTheme.accent() : SocialUi.MUTED;
        if (w < 40) {
            ui.centered(g, symbol, x + 1, y + 5, w, color);
            if (count > 0) {
                g.fill(x + w - 6, y + 2, x + w - 3, y + 5, SocialUi.BADGE);
            }
        } else {
            g.text(symbol, x + 7, y + 5, color, false);
            ui.text(g, label, x + 19, y + 5, w - 24 - (count > 0 ? 14 : 0), chosen ? SocialUi.TEXT : SocialUi.MUTED);
            ui.badge(g, count, x + w - 5, y + 4);
        }
        ui.hit(x + 2, y, x + w - 2, y + 18, () -> show(s));
    }

    // ------------------------------------------------------------------ input

    @Override
    public boolean mouseClicked(double x, double y, int button) {
        PopupMenu m = ui.menu;
        if (m != null) {
            ui.clickX = x;
            ui.clickY = y;
            ui.menu = null; // an action may open the next one
            int i = m.itemAt(x, y);
            if (i >= 0) {
                m.items.get(i).action().run();
            } else if (m.contains(x, y)) {
                ui.menu = m;
            }
            return true;
        }
        if (button == 0) {
            ui.click(x, y);
        } else if (button == 1 && !ui.covered() && social.client() != null) {
            ui.clickX = x;
            ui.clickY = y;
            if (section == Section.FRIENDS) {
                friends.menu(x, y);
            } else if (section == Section.MESSAGES) {
                chat.menu(x, y);
            }
        }
        return true;
    }

    @Override
    public boolean mouseDragged(double x, double y, int button) {
        if (button == 0 && section == Section.FRIENDS && !ui.covered() && social.client() != null) {
            friends.dragged(x, y);
        }
        return true;
    }

    @Override
    public boolean mouseReleased(double x, double y, int button) {
        if (button == 0 && section == Section.FRIENDS && social.client() != null) {
            friends.released(x, y);
        }
        return true;
    }

    @Override
    public boolean mouseScrolled(double x, double y, double delta) {
        if (ui.menu != null) {
            if (!ui.menu.scrolled(x, y, delta)) {
                ui.menu = null;
            }
            return true;
        }
        if (report != null) {
            report.scrolled(delta);
            return true;
        }
        if (social.client() == null) {
            return true;
        }
        switch (section) {
            case FRIENDS -> friends.scrolled(x, y, delta);
            case MESSAGES -> chat.scrolled(x, y, delta);
            case PARTY -> party.scrolled(x, y, delta);
            case DISCOVER -> discover.scrolled(x, y, delta);
            case HISTORY -> history.scrolled(x, y, delta);
            case SETTINGS -> settings.scrolled(x, y, delta);
        }
        return true;
    }

    /** The text field that gets the typed text, or null. */
    TextInput field() {
        return ui.focused();
    }

    /** Escape ends what is open inside the view first. */
    @Override
    public boolean closeRequested() {
        if (ui.menu != null) {
            ui.menu = null;
        } else if (ui.windowOpen()) {
            ui.closeWindow();
        } else if (ui.editing()) {
            ui.focus(null);
        } else if (!(section == Section.FRIENDS && friends.back() || section == Section.MESSAGES && chat.back())) {
            return true;
        }
        return false;
    }

    /** GLFW key codes (the legacy adapters translate LWJGL 2 keys). True when the key was used. */
    @Override
    public boolean keyPressed(int key, boolean ctrl, boolean shift) {
        if (social.client() == null) {
            return false;
        }
        if (!ui.covered()) {
            if (section == Section.FRIENDS && friends.key(key, ctrl) || section == Section.MESSAGES && chat.key(key)) {
                return true;
            }
            if (ctrl && key == Keys.F) {
                show(Section.FRIENDS);
                friends.search();
                return true;
            }
            if (key == Keys.TAB) {
                Section[] all = Section.values();
                show(all[Math.floorMod(section.ordinal() + (shift ? -1 : 1), all.length)]);
                return true;
            }
        }
        TextInput f = ui.focused();
        if (f == null) {
            return ui.covered(); // nothing below a window or a menu may use the key
        }
        if (SocialUi.enter(key)) {
            if (f.lines && shift) {
                f.insert("\n");
            } else {
                f.enter.run();
            }
            return true;
        }
        if (key == Keys.V && ctrl) {
            String s = screens.clipboard();
            f.insert(f.lines ? s : s.replace('\n', ' '));
            return true;
        }
        return f.key(key, ctrl) || ui.covered();
    }

    /** A typed UTF-16 unit; a character of two units (emoji) arrives as two calls. */
    @Override
    public boolean charTyped(char ch) {
        char high = highSurrogate;
        highSurrogate = 0;
        if (Character.isHighSurrogate(ch)) {
            highSurrogate = ch;
            return true;
        }
        int c = ch;
        if (Character.isLowSurrogate(ch)) {
            if (high == 0) {
                return true;
            }
            c = Character.toCodePoint(high, ch);
        }
        TextInput f = ui.focused();
        if (f == null) {
            return ui.covered();
        }
        if (c < 32 || c == 127) {
            return false;
        }
        f.insert(Character.toString(c));
        return true;
    }

    @Override
    public void removed() {
        leave(); // saves a note being written
        social.closed(this);
        social.viewing(null);
    }
}
