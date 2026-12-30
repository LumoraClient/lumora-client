package dev.lumora.core.interaction;

import dev.lumora.api.game.WorldAccess;
import dev.lumora.api.interaction.PlayerMenuEntry;
import dev.lumora.api.interaction.PlayerTarget;
import dev.lumora.api.notify.Notification;
import dev.lumora.api.notify.NotificationType;
import dev.lumora.core.LumoraCore;
import dev.lumora.core.cosmetics.Cosmetics;
import dev.lumora.core.cosmetics.EmoteDefinition;
import dev.lumora.core.Platform;
import dev.lumora.core.social.LumoraSocial;
import dev.lumora.core.social.SocialTexts;
import dev.lumora.social.Conv;
import dev.lumora.social.SocialClient;
import dev.lumora.social.model.Party;
import dev.lumora.social.model.PlayerCard;
import dev.lumora.social.model.Presence;
import dev.lumora.social.model.Profile;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * The player menu, built into the client: looking at a player and pressing the middle mouse button (the mouse wheel)
 * opens it. Lumora's own entries: friend request, party invitation (the server's {@code /party invite}), Lumora
 * message, private message and copying the name; addons add theirs through {@link PlayerMenuRegistry}. The player
 * card next to the list shows the client profile.
 */
public final class PlayerInteraction {
    private final LumoraCore core;
    private final Platform platform;
    private static final long SURE_NS = 3_000_000_000L;
    private final PlayerMenuRegistry registry;
    private final SocialTexts texts;
    private boolean wasDown;
    /** The middle button went down since the last tick (noticed every frame, so a short click is not missed). */
    private boolean pressed;
    private PlayerMenuView shown;

    public PlayerInteraction(LumoraCore core, PlayerMenuRegistry registry) {
        this.core = core;
        this.platform = core.platform();
        this.registry = registry;
        this.texts = new SocialTexts(platform.translations());
        builtins();
    }

    PlayerMenuRegistry registry() {
        return registry;
    }

    // ------------------------------------------------------------------ opening

    /** Every frame while the HUD is drawn. */
    public void frame() {
        boolean down = middleDown();
        if (down && !wasDown) {
            pressed = true;
        }
        wasDown = down;
    }

    /** Invites the player in the crosshair into the Lumora party (key). */
    public void inviteToParty() {
        platform.world().crosshairPlayer().ifPresent(p -> {
            SocialClient c = client();
            if (!socialOnline()) {
                note(t("failed"), t("menu.reason.offline"), NotificationType.ERROR);
            } else if (p.id() != null && p.id().version() == 4) {
                invite(c, p.id().toString().replace("-", ""), p.name());
            }
        });
    }

    private void invite(SocialClient c, String uuid, String name) {
        report(c.inviteToParty(uuid), t("party.invite.sent", name));
    }

    /** Every client tick: opens the menu if the middle button went down while looking at a player. */
    public void tick() {
        frame();
        if (!pressed) {
            return;
        }
        pressed = false;
        if (shown != null || !platform.keys().acceptsKeybinds()) {
            return;
        }
        WorldAccess world = platform.world();
        world.crosshairPlayer().ifPresent(p -> open(p.id(), p.name(), middleDown()));
    }

    /** Opens the menu for a player; {@code holding}: the middle button is still down. */
    public void open(UUID id, String name, boolean holding) {
        if (id == null || name == null) {
            return;
        }
        Target t = new Target(id, name, platform.game().inWorld() && platform.game().connection().multiplayer(),
                safePermissionLevel());
        t.owner = this;
        SocialClient c = client();
        if (c != null && c.status() == SocialClient.Status.ONLINE) {
            c.playerCard(t.uuid32).whenComplete((card, e) -> {
                if (card != null) {
                    t.card = card;
                }
            });
        }
        texts.opened();
        PlayerMenuView v = new PlayerMenuView(this, t, holding);
        shown = v;
        platform.views().show(v);
    }

    /** The menu shown right now (smoke test), or null. */
    public boolean isOpen() {
        return shown != null;
    }

    /** Opens the actions of a category in the open menu (smoke test; normally a click on its row). */
    public void openCategory(String name) {
        if (shown != null) {
            shown.openCategory(name);
        }
    }

    void close(PlayerMenuView v) {
        platform.views().close(v);
        closed(v);
    }

    void closed(PlayerMenuView v) {
        if (shown == v) {
            shown = null;
        }
    }

    boolean middleDown() {
        try {
            return platform.extras().mouseMiddleDown();
        } catch (RuntimeException | LinkageError e) {
            return false;
        }
    }

    private int safePermissionLevel() {
        try {
            return Math.max(0, Math.min(4, platform.extras().permissionLevel()));
        } catch (RuntimeException | LinkageError e) {
            return 0;
        }
    }

    // ------------------------------------------------------------------ the target

    /** The player of an open menu; the card from the Lumora server arrives a moment later. */
    static final class Target implements PlayerTarget {
        private final UUID id;
        private final String name;
        final String uuid32;
        private final boolean multiplayer;
        private final int permissionLevel;
        volatile PlayerCard card;
        PlayerInteraction owner;
        /** The action that waits for a second click and since when. */
        String asked;
        long askedAt;

        Target(UUID id, String name, boolean multiplayer, int permissionLevel) {
            this.id = id;
            this.name = name;
            this.uuid32 = id.toString().replace("-", "");
            this.multiplayer = multiplayer;
            this.permissionLevel = permissionLevel;
        }

        String uuid32() {
            return uuid32;
        }

        PlayerCard card() {
            return card;
        }

        @Override public UUID id() { return id; }
        @Override public String name() { return name; }
        @Override public boolean multiplayer() { return multiplayer; }
        @Override public int permissionLevel() { return permissionLevel; }

        @Override
        public boolean lumoraUser() {
            PlayerCard c = card;
            return c != null && c.lumora;
        }

        @Override
        public boolean friend() {
            SocialClient c = owner == null ? null : owner.client();
            return c != null && c.friend(uuid32) != null;
        }

        @Override
        public boolean inYourParty() {
            Party p = party();
            return p != null && p.member(uuid32);
        }

        @Override
        public boolean partyLeader() {
            SocialClient c = owner == null ? null : owner.client();
            Party p = party();
            return p != null && c != null && c.self() != null && p.leader.equals(c.self().uuid);
        }

        private Party party() {
            SocialClient c = owner == null ? null : owner.client();
            return c == null ? null : c.party();
        }
    }

    /** An entry of the category "Lumora": only for real accounts (the NPCs of servers have other UUIDs) and with a connection. */
    private PlayerMenuEntry.Builder lumora(String id, String text, String icon, int order) {
        return entry(id, text).icon(icon).order(order).category("Lumora", "✦")
                .visibleWhen(t -> t instanceof Target && t.id().version() == 4 && socialOnline());
    }

    private boolean blocked(PlayerTarget t) {
        for (Profile p : client().blocked()) {
            if (p.uuid.equals(target(t).uuid32)) {
                return true;
            }
        }
        return false;
    }

    /** Whether the player clicked {@code what} once and the entry waits for the second click. */
    private boolean asked(String what, PlayerTarget t) {
        return what.equals(target(t).asked) && System.nanoTime() - target(t).askedAt < SURE_NS;
    }

    /** The first click only asks. */
    private boolean sure(String what, PlayerTarget t) {
        if (asked(what, t)) {
            return true;
        }
        target(t).asked = what;
        target(t).askedAt = System.nanoTime();
        return false;
    }

    /** The decision was made: closes the menu and tells how it went. */
    private void done(CompletableFuture<Void> f, String success) {
        if (shown != null) {
            close(shown);
        }
        report(f, success);
    }

    private static Target target(PlayerTarget t) {
        return (Target) t;
    }

    // ------------------------------------------------------------------ Lumora's own entries

    /** One of Lumora's entries; its label always comes from the language files. */
    private PlayerMenuEntry.Builder entry(String id, String text) {
        return PlayerMenuEntry.builder(id, id).label(t -> texts.get(text));
    }

    private void builtins() {
        registry.builtin(entry("friend", "menu.friend.add").icon("✚").order(10)
                .visibleWhen(t -> t instanceof Target && client() != null && !t.friend())
                .label(t -> switch (request(t)) {
                    case INCOMING -> t("menu.friend.accept");
                    case OUTGOING -> t("menu.friend.requested");
                    default -> t("menu.friend.add") + socialReason(target(t));
                })
                .enabledWhen(t -> socialReason(target(t)).isEmpty() && request(t) != PlayerCard.Request.OUTGOING)
                .onSelect(t -> {
                    SocialClient c = client();
                    if (request(t) == PlayerCard.Request.INCOMING) {
                        report(c.acceptFriend(target(t).uuid32), t("menu.friend.accepted", t.name()));
                    } else {
                        report(c.addFriend(t.name()), t("menu.friend.sent", t.name()));
                    }
                }).build());
        // the party of the server (Hypixel, BedWars networks ...): the server's own /party command
        registry.builtin(entry("party", "menu.party").icon("⚑").order(20)
                .visibleWhen(t -> t.multiplayer() && commandName(t.name()))
                .onSelect(t -> {
                    String command = "party invite " + t.name();
                    if (!sendCommand(command)) {
                        platform.extras().openChat("/" + command);
                    }
                }).build());
        registry.builtin(entry("emote", "menu.emote").icon("♪").order(30)
                .visibleWhen(t -> joinableEmote(t) != null)
                .onSelect(t -> {
                    // starting the same emote close by is all it takes
                    EmoteDefinition e = joinableEmote(t);
                    if (e != null) {
                        Cosmetics.get().playEmote(e);
                    }
                }).build());
        registry.builtin(entry("message", "menu.message").icon("✉").order(40)
                .visibleWhen(t -> t instanceof Target && socialOnline() && t.friend())
                .onSelect(t -> {
                    LumoraSocial s = core.social();
                    SocialClient c = client();
                    if (s != null && c != null && c.self() != null) {
                        s.openConversation(Conv.dm(c.self().uuid, target(t).uuid32));
                    }
                }).build());
        registry.builtin(entry("whisper", "menu.whisper").icon("✎").order(50)
                .visibleWhen(PlayerTarget::multiplayer)
                .onSelect(t -> platform.extras().openChat("/msg " + t.name() + " ")).build());
        registry.builtin(lumora("profile", "menu.profile", "☺", 30)
                .onSelect(t -> core.social().openProfile(target(t).uuid32, t.name())).build());
        registry.builtin(lumora("lumoraparty", "menu.lumoraparty", "⚑", 31)
                .visibleWhen(t -> t.lumoraUser() && !t.inYourParty() && (client().party() == null || t.partyLeader()))
                .onSelect(t -> invite(client(), target(t).uuid32, t.name())).build());
        registry.builtin(lumora("block", "menu.block", "✖", 32)
                .label(t -> blocked(t) ? t("menu.unblock") : asked("block", t) ? t("menu.block.sure", t.name()) : t("menu.block"))
                .keepMenuOpen()
                .onSelect(t -> {
                    if (blocked(t)) {
                        done(client().unblock(target(t).uuid32), t("menu.unblocked", t.name()));
                    } else if (sure("block", t)) {
                        done(client().block(target(t).uuid32), t("menu.blocked", t.name()));
                    }
                }).build());
        registry.builtin(lumora("report", "menu.report", "⚠", 33)
                .visibleWhen(t -> client().can("report"))
                .onSelect(t -> core.social().openReport(target(t).uuid32, t.name())).build());
        registry.builtin(lumora("remove", "menu.remove", "−", 34)
                .visibleWhen(PlayerTarget::friend)
                .label(t -> asked("remove", t) ? t("menu.remove.sure", t.name()) : t("menu.remove"))
                .keepMenuOpen()
                .onSelect(t -> {
                    if (sure("remove", t)) {
                        done(client().removeFriend(target(t).uuid32), t("menu.removed", t.name()));
                    }
                }).build());
        registry.builtin(entry("copy", "menu.copy").icon("⧉").order(60)
                .onSelect(t -> {
                    platform.views().setClipboard(t.name());
                    note(t("menu.copied"), t.name(), NotificationType.SUCCESS);
                }).build());
    }

    private static EmoteDefinition joinableEmote(PlayerTarget t) {
        Cosmetics c = Cosmetics.get();
        return c == null ? null : c.joinable(t.id());
    }

    /** Why friend and party entries cannot be used right now (" · reason"), or "" when they can. */
    private String socialReason(Target t) {
        if (!socialOnline()) {
            return " · " + t("menu.reason.offline");
        }
        PlayerCard c = t.card;
        if (c != null && !c.lumora) {
            return " · " + t("menu.reason.no_lumora");
        }
        return ""; // card still loading or unknown: the server answers the request itself
    }

    private static PlayerCard.Request request(PlayerTarget t) {
        PlayerCard c = t instanceof Target x ? x.card : null;
        return c == null ? PlayerCard.Request.NONE : c.request;
    }

    // ------------------------------------------------------------------ helpers for the view

    SocialClient client() {
        LumoraSocial s = core.social();
        return s == null ? null : s.client();
    }

    boolean socialOnline() {
        SocialClient c = client();
        return c != null && c.status() == SocialClient.Status.ONLINE;
    }

    /** Ping of the player in the server's tab list in milliseconds, -1 if unknown (singleplayer, old versions). */
    int latency(Target t) {
        if (!t.multiplayer()) {
            return -1;
        }
        try {
            return platform.extras().latency(t.id());
        } catch (RuntimeException | LinkageError e) {
            return -1;
        }
    }

    private boolean sendCommand(String command) {
        try {
            return platform.extras().sendCommand(command);
        } catch (RuntimeException | LinkageError e) {
            return false;
        }
    }

    /** A real player name (letters, digits, underscore), safe to put into a command; NPC names with spaces are not. */
    static boolean commandName(String name) {
        return name != null && name.matches("[A-Za-z0-9_]{1,16}");
    }

    String presence(Presence p) {
        return switch (p.state) {
            case OFFLINE -> t("presence.offline");
            case LAUNCHER -> t("card.launcher");
            case MENU -> t("presence.menu");
            case SINGLEPLAYER -> t("presence.singleplayer");
            case MULTIPLAYER -> p.detail.isEmpty() ? t("presence.multiplayer") : p.detail;
        };
    }

    dev.lumora.api.i18n.Translations translations() {
        return platform.translations();
    }

    SocialTexts texts() {
        return texts;
    }

    String t(String key) {
        return texts.get(key);
    }

    private String t(String key, String arg) {
        return texts.get(key, arg);
    }

    private <T> void report(CompletableFuture<T> f, String success) {
        f.whenComplete((r, e) -> core.taskService().onClientThread(() -> {
            if (e == null) {
                note(success, "", NotificationType.SUCCESS);
            } else {
                note(t("failed"), texts.reason(e), NotificationType.ERROR);
            }
        }));
    }

    private void note(String title, String message, NotificationType type) {
        core.notificationCenter().show(Notification.builder(title).message(message).type(type).duration(4000).build());
    }
}
