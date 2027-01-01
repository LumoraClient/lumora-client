package dev.lumora.core.social;

import dev.lumora.core.ui.PopupMenu;
import dev.lumora.core.worlds.FriendWorlds;
import dev.lumora.social.LocalNotes;
import dev.lumora.social.Rules;
import dev.lumora.social.SocialClient;
import dev.lumora.social.model.Folder;
import dev.lumora.social.model.Friend;
import dev.lumora.social.model.FriendMeta;
import dev.lumora.social.model.FriendWorld;
import dev.lumora.social.model.Privacy;
import dev.lumora.social.model.Profile;

import java.util.ArrayList;
import java.util.List;

/** What the player can do with a friend, for the menu of a right click and the column with the details. */
final class FriendActions {
    private final SocialUi ui;
    private final SocialView view;

    FriendActions(SocialUi ui, SocialView view) {
        this.ui = ui;
        this.view = view;
    }

    private SocialClient client() {
        return ui.social.client();
    }

    private FriendMeta meta(String uuid) {
        return client().metas().of(uuid);
    }

    void favorite(String uuid) {
        FriendMeta m = meta(uuid);
        ui.run(client().saveMeta(uuid, new FriendMeta(!m.favorite, m.pinned, m.position, m.color, m.folders)), null);
    }

    void pin(String uuid) {
        FriendMeta m = meta(uuid);
        ui.run(client().saveMeta(uuid, new FriendMeta(m.favorite, !m.pinned, m.position, m.color, m.folders)), null);
    }

    void color(String uuid, int rgb) {
        FriendMeta m = meta(uuid);
        ui.run(client().saveMeta(uuid, new FriendMeta(m.favorite, m.pinned, m.position, rgb, m.folders)), null);
    }

    void folder(String uuid, int id) {
        List<Integer> l = new ArrayList<>(meta(uuid).folders);
        if (!l.remove((Integer) id)) {
            l.add(id);
        }
        folders(uuid, l);
    }

    private void folders(String uuid, List<Integer> l) {
        FriendMeta m = meta(uuid);
        ui.run(client().saveMeta(uuid, new FriendMeta(m.favorite, m.pinned, m.position, m.color, l)), null);
    }

    /** Dragged from one part of the list into another. */
    void moveTo(String uuid, int from, int to) {
        FriendMeta m = meta(uuid);
        if (to == FriendRows.PINNED || to == FriendRows.FAVORITES) {
            if (to == FriendRows.PINNED ? !m.pinned : !m.favorite) {
                if (to == FriendRows.PINNED) {
                    pin(uuid);
                } else {
                    favorite(uuid);
                }
            }
            return;
        }
        if (to == FriendRows.OTHERS && from == FriendRows.PINNED) {
            pin(uuid); // out of the part he was dragged from
            return;
        }
        if (to == FriendRows.OTHERS && from == FriendRows.FAVORITES) {
            favorite(uuid);
            return;
        }
        if (to < 0) {
            return;
        }
        List<Integer> l = new ArrayList<>(m.folders);
        l.remove((Integer) from);
        if (to != FriendRows.OTHERS && !l.contains(to)) {
            l.add(to);
        }
        folders(uuid, l);
    }

    /** Puts a friend before another one (null: to the end) in the player's own order. */
    void order(String uuid, String before) {
        SocialClient c = client();
        FriendRows.Move move = FriendRows.move(c.friends(), c.metas(), uuid, before);
        if (move.order().isEmpty()) {
            FriendMeta m = meta(uuid);
            ui.run(c.saveMeta(uuid, m.withPosition(move.position())), null);
        } else {
            ui.run(c.orderFriends(move.order()), null);
        }
    }

    String folderName(int id) {
        LocalNotes n = ui.social.notes();
        String name = n == null ? "" : n.view().folder(id);
        return name.isEmpty() ? ui.t("folder.unnamed", Integer.toString(id)) : name;
    }

    void invite(String uuid, String name) {
        ui.run(client().inviteToParty(uuid), ui.t("party.invite.sent", name));
    }

    /** The friend's world this game can join, or null. */
    FriendWorld world(String uuid) {
        FriendWorlds w = ui.social.worlds();
        return w != null && w.canJoin() ? client().world(uuid) : null;
    }

    /** Joins it, or says which version it needs. */
    void join(String uuid, FriendWorld world) {
        FriendWorlds w = ui.social.worlds();
        if (w.fits(world)) {
            w.join(uuid);
        } else {
            ui.toast(ui.t("friend.world.version", world.version()));
        }
    }

    /** Whether the friend can be invited into the own world now. */
    boolean canInviteToWorld(Friend f) {
        FriendWorlds w = ui.social.worlds();
        return w != null && w.sharing() && f.presence.online();
    }

    void inviteToWorld(String uuid, String name) {
        ui.run(client().inviteToWorld(uuid), ui.t("friend.world.sent", name));
    }

    void block(String uuid, String name) {
        ui.run(client().block(uuid), ui.t("friend.blocked", name));
    }

    // ------------------------------------------------------------------ menus

    /** A new menu at the mouse. */
    PopupMenu open() {
        PopupMenu m = new PopupMenu((int) ui.clickX, (int) ui.clickY);
        ui.open(m);
        return m;
    }

    /** The menu of a right click on a friend. */
    void menu(Friend f) {
        SocialClient c = client();
        String uuid = f.profile.uuid;
        String name = f.profile.name;
        FriendMeta m = meta(uuid);
        PopupMenu menu = open();
        menu.add(PopupMenu.Item.header(name));
        menu.add(PopupMenu.Item.of(ui.t("friend.message"), () -> view.chat(uuid)));
        if (f.presence.online()) {
            menu.add(PopupMenu.Item.of(ui.t("friend.party"), () -> invite(uuid, name)));
        }
        FriendWorld world = world(uuid);
        if (world != null) {
            menu.add(PopupMenu.Item.of(ui.t("friend.world.join"), () -> join(uuid, world)));
        }
        if (canInviteToWorld(f)) {
            menu.add(PopupMenu.Item.of(ui.t("friend.world.invite"), () -> inviteToWorld(uuid, name)));
        }
        if (c.can("friend.meta")) {
            menu.add(PopupMenu.Item.separator());
            menu.add(PopupMenu.Item.of(m.favorite ? ui.t("friend.favorite.remove") : ui.t("friend.favorite.add"), () -> favorite(uuid)));
            menu.add(PopupMenu.Item.of(m.pinned ? ui.t("friend.pin.remove") : ui.t("friend.pin.add"), () -> pin(uuid)));
            menu.add(PopupMenu.Item.of(ui.t("friend.color"), () -> colors(name, m.color, rgb -> color(uuid, rgb))));
            if (!c.metas().folders.isEmpty()) {
                menu.add(PopupMenu.Item.of(ui.t("friend.folders"), () -> folderMenu(uuid, name)));
            }
        }
        menu.add(PopupMenu.Item.separator());
        menu.add(PopupMenu.Item.of(ui.t("profile.link.copy"), () -> copyLink(f.profile)));
        if (c.privacy() != null) {
            menu.add(PopupMenu.Item.of(ui.t("privacy.for_player"), () -> privacyMenu(uuid, name)));
        }
        if (c.can("report")) {
            menu.add(PopupMenu.Item.of(ui.t("report"), () -> view.report(uuid, name)));
        }
        menu.add(PopupMenu.Item.of(ui.t("friend.remove"), () -> ask(ui.t("friend.remove.confirm", name),
                () -> ui.run(c.removeFriend(uuid), ui.t("removed", name)))));
        menu.add(PopupMenu.Item.of(ui.t("friend.block"), () -> ask(ui.t("friend.block.confirm", name), () -> block(uuid, name))));
    }

    void copyLink(Profile p) {
        view.copy(Rules.playerLink(p));
        ui.toast(ui.t("profile.link.copied"));
    }

    /** A second menu that asks before something that cannot be undone. */
    void ask(String question, Runnable action) {
        open().add(PopupMenu.Item.header(question)).add(PopupMenu.Item.of(ui.t("yes"), action)).add(PopupMenu.Item.of(ui.t("cancel"),
                () -> { }));
    }

    void colors(String title, int now, java.util.function.IntConsumer pick) {
        PopupMenu menu = open().add(PopupMenu.Item.header(title)).add(PopupMenu.Item.choice(ui.t("color.none"), now == 0, 0,
                () -> pick.accept(0)));
        for (int rgb : Rules.COLORS) {
            menu.add(PopupMenu.Item.choice(colorName(rgb), now == rgb, rgb, () -> pick.accept(rgb)));
        }
    }

    private String colorName(int rgb) {
        return switch (rgb) {
            case 0x18B4CC -> ui.t("color.cyan");
            case 0x4F7CFF -> ui.t("color.blue");
            case 0x8B5CF6 -> ui.t("color.purple");
            case 0xEC4899 -> ui.t("color.pink");
            case 0xF2555A -> ui.t("color.red");
            case 0xF5B342 -> ui.t("color.orange");
            case 0x3DD68C -> ui.t("color.green");
            case 0x22C3A6 -> ui.t("color.teal");
            case 0x98A1AD -> ui.t("color.gray");
            default -> ui.t("color.white");
        };
    }

    void folderMenu(String uuid, String name) {
        PopupMenu menu = open().add(PopupMenu.Item.header(name));
        List<Integer> in = meta(uuid).folders;
        for (Folder f : FriendRows.folders(client().metas())) {
            menu.add(PopupMenu.Item.choice(folderName(f.id), in.contains(f.id), f.color, () -> folder(uuid, f.id)));
        }
    }

    /** Which of the levels does not count for one player. */
    void privacyMenu(String uuid, String name) {
        PopupMenu menu = open().add(PopupMenu.Item.header(name));
        for (Privacy.Key key : Privacy.Key.values()) {
            if (!key.known(client().can("profile"), client().can("discover"))) {
                continue;
            }
            menu.add(PopupMenu.Item.choice(view.privacyName(key), rule(uuid, key) != null, 0, () -> privacyRule(uuid, name, key)));
        }
    }

    private Boolean rule(String uuid, Privacy.Key key) {
        Privacy p = client().privacy();
        if (p != null) {
            for (Privacy.Rule r : p.exceptions) {
                if (r.key() == key && r.profile().uuid.equals(uuid)) {
                    return r.allow();
                }
            }
        }
        return null;
    }

    private void privacyRule(String uuid, String name, Privacy.Key key) {
        Boolean now = rule(uuid, key);
        open().add(PopupMenu.Item.header(name + " · " + view.privacyName(key)))
                .add(PopupMenu.Item.choice(ui.t("privacy.rule.none"), now == null, 0, () -> set(uuid, key, null)))
                .add(PopupMenu.Item.choice(ui.t("privacy.rule.allow"), Boolean.TRUE.equals(now), 0, () -> set(uuid, key, true)))
                .add(PopupMenu.Item.choice(ui.t("privacy.rule.deny"), Boolean.FALSE.equals(now), 0, () -> set(uuid, key, false)));
    }

    private void set(String uuid, Privacy.Key key, Boolean allow) {
        ui.run(client().setPrivacyException(uuid, key, allow), null);
    }
}
