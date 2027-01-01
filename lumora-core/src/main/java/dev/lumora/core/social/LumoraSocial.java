package dev.lumora.core.social;

import dev.lumora.api.game.ConnectionInfo;
import dev.lumora.api.game.GameContext;
import dev.lumora.api.notify.Notification;
import dev.lumora.api.notify.NotificationType;
import dev.lumora.api.render.NameTags;
import dev.lumora.api.screen.AddonView;
import dev.lumora.core.LumoraCore;
import dev.lumora.core.Platform;
import dev.lumora.core.chat.emoji.EmojiRegistry;
import dev.lumora.core.chat.preview.LinkPreviews;
import dev.lumora.core.worlds.FriendWorlds;
import dev.lumora.social.Conv;
import dev.lumora.social.Endpoint;
import dev.lumora.social.LocalNotes;
import dev.lumora.social.MojangSession;
import dev.lumora.social.Rules;
import dev.lumora.social.SocialClient;
import dev.lumora.social.SocialEvent;
import dev.lumora.social.alerts.AlertKind;
import dev.lumora.social.alerts.FriendWatch;
import dev.lumora.social.e2ee.DeviceKeys;
import dev.lumora.social.e2ee.Library;
import dev.lumora.social.model.ConversationInfo;
import dev.lumora.social.model.Friend;
import dev.lumora.social.model.FriendRequest;
import dev.lumora.social.model.Group;
import dev.lumora.social.model.Notice;
import dev.lumora.social.model.Presence;
import dev.lumora.social.model.Profile;
import dev.lumora.social.model.StatusText;

import java.io.IOException;
import java.net.URI;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * Lumora Social in the game: connects to the official Lumora backend ({@link Endpoint#configured()}; tests point it at a
 * local server with {@code -Dlumora.social.server}), proves the account with the game's own session (official Mojang join), keeps the presence up to date
 * (menu / singleplayer / server, the server address only if {@code -Dlumora.social.shareServer} allows it) and shows
 * Lumora notifications for new messages, friend requests and friends coming online. Events from the network thread
 * are handled on the client thread in {@link #tick()}. What pops up and sounds is decided by {@link Alerts}: with the status
 * "busy", in quiet hours and when muted nothing does; the numbers on the buttons still count.
 */
public final class LumoraSocial {
    /** Where files of messages are saved, in the folder of the game. */
    static final String DOWNLOADS = "lumora/downloads";
    private final LumoraCore core;
    private final Platform platform;
    private final SocialClient client;
    /** Key of the text why there is no client, and its argument (or null). */
    private final String disabledKey;
    private final String disabledArg;
    private final boolean shareServer;
    private final SocialTexts texts;
    private final ConcurrentLinkedQueue<SocialEvent> events = new ConcurrentLinkedQueue<>();
    private final Set<String> knownRequests = new HashSet<>();
    /** Tries that failed before the player is told. */
    private static final int NOTES_HINT = 5;
    private boolean primed;
    private long ticks;
    private String viewConv;
    private volatile String openConversation;
    /** The open view, null while closed. */
    private SocialView view;
    private final Set<String> knownInvites = new HashSet<>();
    private final Set<String> knownGroupInvites = new HashSet<>();
    private final SharedStatuses statuses = new SharedStatuses();
    private final ServerPlayers serverPlayers = new ServerPlayers();
    /** Notes about friends on this computer, null without an account. */
    private final LocalNotes notes;
    private final AtomicBoolean notesRunning = new AtomicBoolean();
    /** The player was told that notes cannot be saved. */
    private volatile boolean notesHinted;
    private volatile int notesFailed;
    /** The account was deleted: its notes go, and nothing writes them again. */
    private boolean forgetting;
    private volatile boolean notesDeleted;
    /** What the player is told, null without an account. */
    private final Alerts alerts;
    /** Worlds of friends and the own one, null without an account. */
    private final FriendWorlds worlds;
    private volatile EmojiRegistry emojis;
    private boolean emojisAsked;
    /** Pictures of encrypted chats. */
    private final ChatPictures pictures;
    /** The state of the keys in the log. */
    private DeviceKeys.Status keysLogged;

    LumoraSocial(LumoraCore core, Platform platform, SocialClient client, String disabledKey, String disabledArg,
                         boolean shareServer) {
        this.core = core;
        this.platform = platform;
        this.client = client;
        this.disabledKey = disabledKey;
        this.disabledArg = disabledArg;
        this.shareServer = shareServer;
        this.texts = newTexts();
        this.pictures = new ChatPictures(new LinkPreviews.Textures() {
            @Override
            public boolean upload(String path, int width, int height, int[] argb) {
                return platform.uploadTexture(path, width, height, argb);
            }

            @Override
            public void release(String path) {
                platform.releaseTexture(path);
            }
        });
        this.notes = client == null ? null : new LocalNotes(notesDir(platform), client.self().uuid);
        this.alerts = client == null ? null : new Alerts(core, platform, client);
        this.worlds = client == null ? null : new FriendWorlds(core, platform, client,
                (text, failure) -> show("Lumora Social", text, failure ? NotificationType.WARNING : NotificationType.SUCCESS));
        if (client != null) {
            client.addListener(events::add);
            worlds.onInvited((uuid, world) -> {
                Friend f = client.friend(uuid);
                if (f != null) {
                    alerts.tell(AlertKind.WORLD_INVITE, f.profile, null, null, () -> show(texts.text("notify.world"),
                            texts.text("notify.world.text", f.profile.name, keyHint()), NotificationType.INFO));
                }
            });
        }
        Faces.use(platform);
    }

    /** The keys of encrypted chats were asked for: once per game, for the account it was started with. */
    private static final AtomicBoolean KEYS_ASKED = new AtomicBoolean();

    /** Reads the launcher's settings and connects; a disabled instance (with reason) when that is not possible. */
    public static LumoraSocial start(LumoraCore core, Platform platform) {
        boolean share = !"false".equals(System.getProperty("lumora.social.shareServer"));
        URI uri;
        try {
            uri = Endpoint.configured(); // the official Lumora backend (tests: -Dlumora.social.server)
        } catch (IllegalArgumentException e) {
            return new LumoraSocial(core, platform, null, "disabled.address", System.getProperty("lumora.social.server"), share);
        }
        Optional<GameSession> s = platform.session();
        String uuid = s.map(x -> Rules.uuid(x.uuid())).orElse(null);
        if (s.isEmpty() || uuid == null || !Rules.validName(s.get().name())) {
            return new LumoraSocial(core, platform, null, "disabled.session", null, share);
        }
        Profile me = new Profile(uuid, s.get().name());
        GameSession session = s.get();
        SocialClient c = new SocialClient(uri, new SocialClient.Identity() {
            @Override
            public Profile profile() {
                return me;
            }

            @Override
            public void join(String serverId) throws IOException {
                MojangSession.join(session.accessToken().get(), me.uuid, serverId);
            }
        }, "game", platform.minecraftVersion(), new Presence(Presence.State.MENU, "", platform.minecraftVersion()),
                new DeviceKeys(KEYS_ASKED.compareAndSet(false, true) ? Library::open : () -> {
                    throw new Library.Unavailable(Library.Reason.ACCOUNT); // after switching the account
                }));
        LumoraSocial social = new LumoraSocial(core, platform, c, null, null, share);
        social.saveNotes(); // reads them
        social.alerts.sync();
        social.worlds.installGlobal();
        c.start();
        core.logger().info("Lumora Social: connecting to " + Endpoint.display(uri) + " as " + me.name);
        return social;
    }

    /** Whether the game uses another account now than the one this was started with. */
    public boolean outdated() {
        String now = platform.session().map(x -> Rules.uuid(x.uuid())).orElse(null);
        return now != null && client != null && !now.equals(client.self().uuid);
    }

    /** The rank the server gave the account {@code uuid}, if that is the one signed in here; else {@link dev.lumora.social.model.Rank#USER}. */
    public dev.lumora.social.model.Rank ownRank(String uuid) {
        Profile me = client == null ? null : client.self();
        return me != null && me.uuid.equals(Rules.uuid(uuid)) ? me.rank : dev.lumora.social.model.Rank.USER;
    }

    /** The client, or null when disabled. */
    public SocialClient client() {
        return client;
    }

    /** Where launcher and game keep the notes: the launcher tells it; an older one keeps them beside its other files. */
    static Path notesDir(Platform platform) {
        try {
            String told = System.getProperty("lumora.socialDir", "");
            if (!told.isBlank()) {
                return Path.of(told);
            }
            String diagnostics = System.getProperty("lumora.diagnosticsDir", "");
            if (!diagnostics.isBlank()) {
                return Path.of(diagnostics).toAbsolutePath().resolveSibling("social");
            }
        } catch (InvalidPathException e) {
            platform.logger().warn("Folder for notes about friends is no path: the one of the game is used");
        }
        return platform.configDir().resolve("lumora").resolve("social");
    }

    /** Notes, tags and folder names of this account on this computer, or null. */
    LocalNotes notes() {
        return notes;
    }

    /** Worlds of friends and the own one, or null. */
    public FriendWorlds worlds() {
        return worlds;
    }

    Alerts alerts() {
        return alerts;
    }

    void onClient(Runnable r) {
        core.taskService().onClientThread(r);
    }

    void nameFolder(int id, String name) {
        if (notes != null) {
            notes.setFolderName(id, name);
            saveNotes();
        }
    }

    /** Writes what changed and reads what the launcher wrote, in the background; does nothing while that is running. */
    void saveNotes() {
        if (notes == null || forgetting || !notesRunning.compareAndSet(false, true)) {
            return;
        }
        try {
            core.taskService().io().execute(() -> {
                LocalNotes.Result r;
                try {
                    r = notes.sync();
                } finally {
                    notesRunning.set(false);
                }
                boolean full = r == LocalNotes.Result.FULL;
                notesFailed = r == LocalNotes.Result.OK || full ? 0 : notesFailed + 1;
                if (full) { // every time: what the player wrote is not there
                    core.taskService().onClientThread(() -> show("Lumora Social", texts.text("notes.full"), NotificationType.WARNING));
                } else if (r == LocalNotes.Result.OK) {
                    notesHinted = false;
                } else if (!notesHinted && (r == LocalNotes.Result.READ_ONLY || notesFailed >= NOTES_HINT)) {
                    notesHinted = true;
                    core.taskService().onClientThread(() -> show("Lumora Social",
                            r == LocalNotes.Result.READ_ONLY ? texts.text("notes.read_only") : texts.text("notes.later"),
                                    NotificationType.WARNING));
                }
            });
        } catch (RejectedExecutionException ended) {
            notesRunning.set(false); // the game closes
        }
    }

    /** Who is on this server. */
    public ServerPlayers serverPlayers() {
        return serverPlayers;
    }

    /** The emojis for status texts; null until they are loaded. */
    EmojiRegistry emojis() {
        if (emojis == null && !emojisAsked) {
            emojisAsked = true;
            try {
                core.taskService().io().execute(() -> {
                    try {
                        emojis = EmojiRegistry.load();
                    } catch (IOException e) {
                        core.logger().warn("Emojis for status texts could not be loaded", e);
                    }
                });
            } catch (RejectedExecutionException ended) {
                return null;
            }
        }
        return emojis;
    }

    ChatPictures pictures() {
        return pictures;
    }

    /** The folder for {@link #DOWNLOADS}; null if this version has none. */
    Path downloads() {
        Path game = platform.gameDir();
        return game == null ? null : game.resolve(DOWNLOADS);
    }

    Path screenshots() {
        Path game = platform.gameDir();
        return game == null ? null : game.resolve("screenshots");
    }

    /** Something with files, on the thread for them. */
    void later(Runnable task) {
        try {
            core.taskService().io().execute(task);
        } catch (RejectedExecutionException ended) {
            // the game is being closed
        }
    }

    /** A text of the emoji list. */
    String emojiText(String key) {
        return platform.translations().translate("lumora.emojichat." + key);
    }

    /** Status lines other players share per addon (SocialInfo#sharedStatus). */
    public SharedStatuses statuses() {
        return statuses;
    }

    /** What addons show at a friend in the friends list (NameTags.Decorator#note), or empty; {@code uuid} without dashes. */
    Optional<String> friendNote(String uuid) {
        return core.nameTags().note(SocialInfoImpl.uuid(uuid), NameTags.Place.FRIENDS);
    }

    /** The name of a Lumora rank in the player's language. */
    String rankName(dev.lumora.social.model.Rank rank) {
        return Ranks.name(platform.translations(), rank);
    }

    /** The name of a cosmetic, null if this version does not know it. */
    String cosmeticName(String id) {
        dev.lumora.core.cosmetics.Cosmetics c = dev.lumora.core.cosmetics.Cosmetics.get();
        dev.lumora.core.cosmetics.CosmeticDefinition d = c == null ? null : c.registry().cosmetic(id);
        return d == null ? null : d.translated() ? platform.translations().translate(d.name()) : d.name();
    }

    /** Why there is no client (for the screen), else null. */
    public String disabledReason() {
        return disabledReason(newTexts());
    }

    /** {@link #disabledReason()} from the texts a view keeps. */
    String disabledReason(SocialTexts view) {
        return disabledKey == null ? null : disabledArg == null ? view.get(disabledKey) : view.get(disabledKey, disabledArg);
    }

    /** The texts for one view, in the language chosen now. */
    SocialTexts newTexts() {
        return new SocialTexts(platform.translations());
    }

    /** The player does not want to be disturbed: nothing pops up. */
    private boolean busy() {
        return "busy".equals(client.presenceMode());
    }

    /** Unread messages and incoming requests (badge on the Lumora buttons). */
    public int badge() {
        return client == null ? 0 : client.unreadTotal() + client.incomingRequests();
    }

    /** The social screen shows {@code conv} (null: closed); its messages count as read and do not notify. */
    public void viewing(String conv) {
        viewConv = conv;
        if (client != null) {
            client.setFocused(conv);
            if (conv != null) {
                alerts.seen(conv);
            }
        }
    }

    /** A new view for a screen; views of the core are guarded like those of addons. */
    public AddonView newView() {
        return newView(null);
    }

    /** @param first where the view goes when it is drawn for the first time, or null */
    private AddonView newView(Consumer<SocialView> first) {
        SocialView v = new SocialView(this, platform.views(), first);
        AddonView guarded = core.views().guarded("Lumora Social", v);
        v.shownAs(guarded);
        return guarded;
    }

    /** Opens the view over the current screen unless it is open (client thread). */
    public void open() {
        if (view == null) {
            platform.views().show(newView());
        }
    }

    /** The view is drawn for the first time. */
    void showing(SocialView v) {
        view = v;
        saveNotes(); // what the launcher wrote since the last time
        if (alerts != null) {
            alerts.sync();
        }
    }

    void closed(SocialView v) {
        if (view == v) {
            view = null;
        }
    }

    /** The open view, or null. */
    SocialView view() {
        return view;
    }

    /** Opens the view on {@code conv} (a direct message from the player menu). */
    public void openConversation(String conv) {
        if (view != null) {
            view.select(conv);
            return;
        }
        openConversation = conv;
        open();
    }

    /** Opens the messages. */
    public void openMessages() {
        openAt(v -> v.show(SocialView.Section.MESSAGES));
    }

    /** Opens what there is to know about a player. */
    public void openProfile(String uuid, String name) {
        openAt(v -> v.profile(uuid, name));
    }

    /** Opens the form to report a player. */
    public void openReport(String uuid, String name) {
        openAt(v -> v.report(uuid, name));
    }

    private void openAt(Consumer<SocialView> place) {
        if (view != null) {
            place.accept(view);
        } else {
            platform.views().show(newView(place));
        }
    }

    /** The next view opens on {@code conv}. */
    void openNext(String conv) {
        openConversation = conv;
    }

    /** The conversation the next social screen opens on (once), or null. */
    public String takeOpenConversation() {
        String c = openConversation;
        openConversation = null;
        return c;
    }

    /** Tells addons (Lumora API 1.5) that the connection, the friends or the party changed. */
    private void addonEvent(SocialEvent.Kind kind) {
        dev.lumora.api.event.social.SocialChangedEvent.Kind k = switch (kind) {
            case STATUS -> dev.lumora.api.event.social.SocialChangedEvent.Kind.CONNECTION;
            case FRIENDS -> dev.lumora.api.event.social.SocialChangedEvent.Kind.FRIENDS;
            case PARTY -> dev.lumora.api.event.social.SocialChangedEvent.Kind.PARTY;
            default -> null;
        };
        if (k != null && core.events().hasListeners(dev.lumora.api.event.social.SocialChangedEvent.class)) {
            core.events().post(new dev.lumora.api.event.social.SocialChangedEvent(k));
        }
    }

    /** Shows a short note (player menu actions). */
    public void note(String title, String message, boolean error) {
        show(title, message, error ? NotificationType.ERROR : NotificationType.SUCCESS);
    }

    /** Client thread, every tick. */
    public void tick() {
        if (client == null) {
            return;
        }
        worlds.tick();
        if (++ticks % 20 == 0) {
            client.setPresence(presenceNow());
            serverPlayers.refresh(platform.world());
            // what the launcher writes meanwhile shows in the open view
            if (forgetting) {
                forgetNotes(); // again if the launcher had the file
            } else if (notes != null && (notes.unsaved() || view != null && ticks % 40 == 0)) {
                saveNotes();
            }
            if (alerts.unsaved() || ticks % 100 == 0) {
                alerts.sync(); // mostly one look at the time of the file
            }
        }
        if (client.status() == SocialClient.Status.ONLINE) {
            statuses.tick(client::sharedStatuses, System.currentTimeMillis());
        }
        SocialEvent e;
        SocialEvent friends = null;
        while ((e = events.poll()) != null) {
            if (e.kind == SocialEvent.Kind.FRIENDS) {
                friends = e; // many in a row after a login or a server restart: all friends are looked at once
            } else {
                handle(e);
            }
        }
        if (friends != null) {
            handle(friends);
        }
    }

    /** Whether there is a world behind the menus. */
    boolean inWorld() {
        return platform.game().inWorld();
    }

    private Presence presenceNow() {
        GameContext game = platform.game();
        String v = platform.minecraftVersion();
        if (!game.inWorld()) {
            return new Presence(Presence.State.MENU, "", v);
        }
        ConnectionInfo c = game.connection();
        if (c.multiplayer()) {
            return new Presence(Presence.State.MULTIPLAYER, shareServer ? Rules.clean(c.address(), Rules.PRESENCE_DETAIL_MAX, false) : "", v);
        }
        return new Presence(Presence.State.SINGLEPLAYER, "", v);
    }

    private void handle(SocialEvent e) {
        addonEvent(e.kind);
        switch (e.kind) {
            case STATUS -> {
                if (client.status() != SocialClient.Status.ONLINE) {
                    primed = false;
                    alerts.ended();
                }
                if (client.status() == SocialClient.Status.REJECTED && "account.deleted".equals(client.statusText().code)) {
                    forgetNotes();
                }
            }
            case FRIENDS -> {
                for (FriendWatch.Change x : alerts.friends.look(client.friends(), primed, System.currentTimeMillis())) {
                    alerts.tell(x.kind(), x.friend().profile, null, null, () -> show(x.friend().profile.name, friendText(x), NotificationType.INFO));
                }
                primed = client.status() == SocialClient.Status.ONLINE;
            }
            case REQUESTS -> {
                boolean notify = client.status() == SocialClient.Status.ONLINE;
                Set<String> now = new HashSet<>();
                for (FriendRequest r : client.requests()) {
                    if (r.incoming) {
                        now.add(r.profile.uuid);
                        if (notify && !knownRequests.contains(r.profile.uuid)) {
                            alerts.tell(AlertKind.FRIEND_REQUEST, r.profile, null, null, () -> show(texts.text("notify.request"),
                                    texts.text("notify.request.text", r.profile.name, keyHint()), NotificationType.INFO));
                        }
                    }
                }
                knownRequests.clear();
                knownRequests.addAll(now);
            }
            case PARTY -> {
                boolean notify = client.status() == SocialClient.Status.ONLINE;
                Set<String> now = new HashSet<>();
                for (dev.lumora.social.model.PartyInvite inv : client.partyInvites()) {
                    now.add(inv.id);
                    if (notify && !knownInvites.contains(inv.id)) {
                        alerts.tell(AlertKind.PARTY_INVITE, inv.from, null, null, () -> show(texts.text("notify.party"),
                                texts.text("notify.party.text", inv.from.name, keyHint()), NotificationType.INFO));
                    }
                }
                knownInvites.clear();
                knownInvites.addAll(now);
            }
            case GROUPS -> {
                boolean notify = client.status() == SocialClient.Status.ONLINE;
                Set<String> now = new HashSet<>();
                for (dev.lumora.social.model.GroupInvite inv : client.groupInvites()) {
                    now.add(inv.id());
                    if (notify && inv.from() != null && !knownGroupInvites.contains(inv.id())) {
                        alerts.tell(AlertKind.GROUP_INVITE, inv.from(), null, null, () -> show(texts.text("notify.group"),
                                texts.text("notify.group.text", inv.from().name, keyHint()), NotificationType.INFO));
                    }
                }
                knownGroupInvites.clear();
                knownGroupInvites.addAll(now);
            }
            case MESSAGE -> {
                if (e.message == null || e.conv.equals(viewConv)) {
                    return;
                }
                ConversationInfo ci = client.conversation(e.conv);
                if (ci != null && ci.muted && !e.mentioned) {
                    return;
                }
                String sender = client.nameOf(e.message.sender);
                Group g = Conv.isGroup(e.conv) ? client.group(Conv.groupId(e.conv)) : null;
                String group = g != null ? g.name : Conv.isEncryptedGroup(e.conv) && client.chats() != null ? client.chats().groupName(Conv.groupId(e.conv))
                        : null;
                String title = (e.mentioned ? texts.text("notify.mentioned") + " · " : "") + (group == null ? sender : sender + " · " + group);
                String text = e.message.text.isEmpty() ? texts.text("chat.new") : e.message.text.length() > 90 ? e.message.text.substring(0, SocialUi.whole(e.message.text, 88)) + "…"
                        : e.message.text;
                alerts.tell(e.mentioned ? AlertKind.MENTION : AlertKind.MESSAGE, new Profile(e.message.sender, sender), e.conv, group,
                        () -> show(title, text.replace('\n', ' '), NotificationType.INFO));
            }
            case NOTICES -> {
                for (Notice n : alerts.fresh()) {
                    String what = switch (n.kind()) {
                        case FRIEND_ACCEPTED -> texts.text("notify.accepted");
                        case FOLLOWER -> texts.text("notify.follower");
                        default -> texts.text("notify.removed");
                    };
                    alerts.tell(AlertKind.of(n.kind()), n.player(), null, null, () -> show(n.player().name, what,
                            NotificationType.INFO));
                }
            }
            case SETTINGS -> alerts.forgetBlocked();
            case NOTICE -> {
                String said = texts.text(e.info);
                if (e.info.code.startsWith("group.")) {
                    alerts.tell(AlertKind.GROUP, null, null, said, () -> show("Lumora Social", said, NotificationType.INFO));
                } else if (!busy()) {
                    show("Lumora Social", said, NotificationType.INFO);
                }
            }
            case KEYS -> {
                DeviceKeys.Status s = client.keys().status();
                if (keysLogged == null || s.state() != keysLogged.state()) {
                    keysLogged = s;
                    core.logger().info("Lumora Social keys: " + s.state() + (s.reason() == null ? "" : " (" + s.reason() + ")"));
                }
            }
            case ERROR -> show("Lumora Social", texts.text(e.info), NotificationType.WARNING);
            default -> {
            }
        }
    }

    private String friendText(FriendWatch.Change x) {
        return switch (x.kind()) {
            case ONLINE -> texts.text("notify.online");
            case OFFLINE -> texts.text("notify.offline");
            case SERVER -> texts.text("notify.server", x.detail());
            default -> {
                StatusText s = x.friend().statusText;
                yield s == null || s.text.isEmpty() ? texts.text("notify.status") : texts.text("notify.status.text", s.text);
            }
        };
    }

    /** The account is gone for good: so are the notes about its friends on this computer. */
    private void forgetNotes() {
        if (notes == null || notesDeleted) {
            return;
        }
        forgetting = true;
        if (!notesRunning.compareAndSet(false, true)) {
            return; // the next second
        }
        try {
            core.taskService().io().execute(() -> {
                try {
                    notesDeleted = notes.delete();
                } finally {
                    notesRunning.set(false);
                }
            });
        } catch (RejectedExecutionException ended) {
            notesRunning.set(false); // the game closes
        }
    }

    private String keyHint() {
        for (var k : core.keybindManager().of("lumora")) {
            if (k.id().endsWith("social") && k.key() >= 0) {
                return texts.text("notify.key", core.keybindManager().keyName(k.key()));
            }
        }
        return texts.text("notify.hub");
    }

    private void show(String title, String message, NotificationType type) {
        core.notificationCenter().show(Notification.builder(title).message(message).type(type).duration(5000).build());
    }

    public void stop() {
        if (client != null) {
            if (notes != null && notes.unsaved()) {
                saveNotes(); // the queue for files is finished before the game ends
            }
            if (alerts.unsaved()) {
                alerts.sync();
            }
            worlds.stop();
            client.close();
        }
    }
}
