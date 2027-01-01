package dev.lumora.core.worlds;

import dev.lumora.api.game.ConnectionInfo;
import dev.lumora.core.LumoraCore;
import dev.lumora.core.Platform;
import dev.lumora.core.browser.WorldShareView;
import dev.lumora.core.social.SocialTexts;
import dev.lumora.social.Rules;
import dev.lumora.social.SocialClient;
import dev.lumora.social.WorldListener;
import dev.lumora.social.WorldTunnel;
import dev.lumora.social.model.FriendWorld;
import dev.lumora.social.model.Profile;
import dev.lumora.social.model.SharedWorld;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.SocketAddress;
import java.net.UnknownHostException;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.BiConsumer;

/**
 * Playing in the singleplayer world of a friend. The host opens the world for this computer only; every guest gets a
 * {@link WorldTunnel} through the Lumora server, and the guest's Minecraft connects to its own end of it. So nobody learns
 * the address of somebody else, and the one of the tunnel is shown nowhere: {@link #address}.
 *
 * <p>Client thread, except for what says otherwise.
 */
public final class FriendWorlds implements WorldListener {
    /** What the server has to know. */
    public static final String CAP = "worlds";
    /** So long the launcher's wish to join a world waits for the connection to the server and for the world. */
    private static final int JOIN_TICKS = 20 * 60;

    /** A world that takes longer to load is not meant any more. */
    private static final long SHARE_MS = 300_000;

    private static volatile FriendWorlds active;

    /** The world of a friend this game is in, was in last or is on its way to. */
    public static final class Visit {
        /** UUID of the friend, without dashes. */
        public final String host;
        /** "World of Alex". */
        public final String label;
        private final String address;
        private volatile WorldTunnel tunnel;
        /** Why the tunnel ended, 0 while it has not. */
        private volatile int ended;

        Visit(String host, String label, String address) {
            this.host = host;
            this.label = label;
            this.address = address;
        }

        /** Why the connection ended, one of the codes in {@link Rules} or {@link WorldTunnel}; 0 if it has not. */
        public int ended() {
            return ended;
        }

        /** Whether there is a point in joining again by itself. */
        public boolean mayReturn() {
            return ended != Rules.TUNNEL_REMOVED && ended != Rules.TUNNEL_CLOSED && ended != Rules.TUNNEL_DATA;
        }
    }

    /** A friend on the way into the own world or in it. */
    private static final class Guest {
        private volatile WorldTunnel tunnel;
    }

    private final LumoraCore core;
    private final Platform platform;
    private final SocialClient client;
    private final SocialTexts texts;
    private final Path file;
    private final BiConsumer<String, Boolean> say;
    private ShareSettings settings;

    /** Where the own world is open for friends; 0 while it is not shared. */
    private volatile int port;
    /** Only announced friends get into the world that runs now: it was shared once, and may be open until it is left. */
    private volatile boolean guarded;
    private boolean opening;
    /** Lumora opened the world, so only for this computer, and it may still be open. */
    private volatile boolean local;
    private final Map<String, Guest> guests = new ConcurrentHashMap<>();
    /** Ask how to share as soon as the world that is being loaded is there. */
    private boolean shareNext;
    private long shareAsked;

    private volatile Visit visit;
    private boolean joining;
    /** The friend whose world the launcher wants to join; asked for once, not again after switching the account. */
    private String wanted = Rules.uuid(System.clearProperty("lumora.joinWorld"));
    private int wantedTicks;

    /** @param say shows a short message, with true for a failure */
    public FriendWorlds(LumoraCore core, Platform platform, SocialClient client, BiConsumer<String, Boolean> say) {
        this.core = core;
        this.platform = platform;
        this.client = client;
        this.say = say;
        this.texts = new SocialTexts(platform.translations());
        this.file = platform.configDir().resolve("lumora").resolve("shared-worlds.json");
        this.settings = ShareSettings.read(file);
        client.setWorldListener(this);
    }

    /** From now on the version adapter asks this one. */
    public void installGlobal() {
        active = this;
    }

    public static FriendWorlds get() {
        return active;
    }

    private String t(String german, String english) {
        String lang = platform.translations().language();
        return lang != null && lang.toLowerCase(Locale.ROOT).startsWith("de") ? german : english;
    }

    // ------------------------------------------------------------------ for the version adapter

    /** The address as it may be shown, sent and kept: empty for the tunnel to a friend's world. Any thread. */
    public static String address(String address) {
        return visit(address) == null ? address : "";
    }

    /** The friend's world behind this address, or null. Any thread. */
    public static Visit visit(String address) {
        FriendWorlds w = active;
        Visit v = w == null ? null : w.visit;
        return v != null && address != null && v.address.equals(address.strip()) ? v : null;
    }

    /** The friend's world the player is in, or null. */
    public static Visit here(ConnectionInfo c) {
        FriendWorlds w = active;
        return w != null && c != null && c.multiplayer() && (c.address() == null || c.address().isBlank()) ? w.visit : null;
    }

    /** Whether the own world is open only for this computer. Any thread. */
    public static boolean local() {
        FriendWorlds w = active;
        return w != null && w.local;
    }

    /** Where a world that is being opened listens. */
    public static InetAddress bind(InetAddress wanted) {
        return local() ? here() : wanted;
    }

    private static InetAddress here() {
        try {
            return InetAddress.getByAddress(new byte[]{127, 0, 0, 1});
        } catch (UnknownHostException e) {
            throw new IllegalStateException(e); // four bytes are always an address
        }
    }

    /**
     * Why this player does not get into the own world, or null. Lumora's tunnels come from this computer, and only friends
     * the Lumora server has just announced use them. Server thread.
     */
    public static String refuse(SocketAddress from, UUID player) {
        FriendWorlds w = active;
        if (w == null || !w.guarded || !(from instanceof InetSocketAddress a) || a.getAddress() == null || !a.getAddress().isLoopbackAddress()) {
            return null; // the host, or a guest from the home network in a world that is open there, too
        }
        if (player != null && w.guests.containsKey(player.toString().replace("-", ""))) {
            return null;
        }
        return w.t("In diese Welt kommst du nur über Lumora.", "You can only join this world through Lumora.");
    }

    // ------------------------------------------------------------------ the own world

    private WorldHostPlatform host() {
        return platform.worldHost();
    }

    /** Whether the player is in an own world that can be shared, or is. */
    public boolean canShare() {
        return sharing() || canHost() && platform.game().inWorld() && host().port() >= 0;
    }

    /** Whether a world could be shared once the player is in it. */
    public boolean canHost() {
        return client.status() == SocialClient.Status.ONLINE && client.can(CAP) && host() != null;
    }

    public boolean sharing() {
        return port > 0;
    }

    /** Whether the game mode and cheats of guests can still be chosen: Minecraft sets them when the world is opened. */
    public boolean rulesOpen() {
        return !sharing() && host() != null && host().port() == 0;
    }

    public boolean modesOpen() {
        return rulesOpen() && host().modes();
    }

    /** As many guests as the server allows, and as Minecraft has room for besides the host. */
    public int mostGuests() {
        return Math.min(Rules.WORLD_GUESTS, client.limits().worldGuests());
    }

    public SocialClient client() {
        return client;
    }

    public ShareSettings settings() {
        return settings;
    }

    /** Changes how worlds are shared, also the one that is shared now. */
    public void settings(ShareSettings s) {
        settings = s;
        Path to = file;
        later(() -> {
            try {
                s.write(to);
            } catch (IOException e) {
                core.logger().warn("Settings for shared worlds could not be saved", e);
            }
        });
        if (sharing()) {
            open().whenComplete((r, e) -> failed(e));
        }
    }

    private CompletableFuture<Void> open() {
        return client.openWorld(platform.minecraftVersion(), settings.showName() ? host().worldName() : "", settings.friends(), settings.max());
    }

    /** Shares the world the player is in. */
    public void share() {
        if (sharing() || opening || !canShare()) {
            return;
        }
        opening = true;
        open().whenComplete((r, e) -> core.taskService().onClientThread(() -> {
            try {
                if (e != null) {
                    failed(e);
                } else if (!publish()) {
                    client.closeWorld();
                    say.accept(t("Die Welt konnte nicht geöffnet werden.", "The world could not be opened."), true);
                }
            } finally {
                opening = false;
            }
        }));
    }

    private boolean publish() {
        int p = host().port();
        if (p < 0) {
            return false; // left meanwhile
        }
        guarded = true;
        if (p == 0) {
            local = true;
            try {
                p = host().open(settings.mode(), settings.cheats(), freePort());
            } catch (IOException | RuntimeException | LinkageError e) {
                core.logger().warn("The world could not be opened for friends", e);
                p = 0;
            }
            local = p > 0;
        }
        port = Math.max(0, p);
        return port > 0;
    }

    private static int freePort() throws IOException {
        try (ServerSocket s = new ServerSocket()) {
            s.bind(new InetSocketAddress(here(), 0));
            return s.getLocalPort();
        }
    }

    /** Nobody gets in any more, and whoever is in the world has to leave. */
    public void stopSharing() {
        if (!sharing()) {
            return;
        }
        port = 0;
        client.closeWorld();
        guests.values().forEach(g -> {
            if (g.tunnel != null) {
                g.tunnel.close();
            }
        });
        guests.clear();
        if (local && host().port() > 0) { // one that Minecraft opened in the home network stays open there
            try {
                if (host().close()) {
                    local = false;
                    guarded = false;
                }
            } catch (RuntimeException | LinkageError e) {
                core.logger().warn("The world could not be closed for friends", e);
            }
        }
    }

    /** Opens the menu to share the own world. */
    public void openShare() {
        if (platform.browsers() != null) {
            platform.views().show(new WorldShareView(platform, platform.browsers(), this));
        }
    }

    /** The text of the button in the pause menu, or null if there is nothing to share. */
    public static String button() {
        FriendWorlds w = active;
        if (w == null || !w.canShare()) {
            return null;
        }
        SharedWorld s = w.sharing() ? w.client.sharedWorld() : null;
        return s == null ? w.t("Mit Freunden spielen", "Play with friends")
                : w.t("Geteilt · ", "Shared · ") + s.guests().size() + "/" + s.max();
    }

    /** The button in the pause menu was clicked. */
    public static void clicked() {
        FriendWorlds w = active;
        if (w != null) {
            w.openShare();
        }
    }

    /** The world that is loaded next is for playing with friends. */
    public void shareNext() {
        shareNext = true;
        shareAsked = System.currentTimeMillis();
    }

    @Override
    public void guest(Profile guest, String ticket) { // not the client thread
        int to = port;
        if (to <= 0) {
            return;
        }
        Guest g = new Guest();
        Guest before = guests.put(guest.uuid, g);
        if (before != null && before.tunnel != null) {
            before.tunnel.close();
        }
        g.tunnel = client.hostTunnel(ticket, to, code -> guests.remove(guest.uuid, g));
        if (g.tunnel.ended()) {
            guests.remove(guest.uuid, g);
        }
    }

    public void invite(String uuid) {
        String name = client.nameOf(uuid);
        client.inviteToWorld(uuid).whenComplete((r, e) -> {
            if (e != null) {
                failed(e);
            } else {
                say(t(name + " ist eingeladen", name + " is invited"), false);
            }
        });
    }

    /** Sends a guest away or takes an invitation back. */
    public void remove(String uuid) {
        client.kickFromWorld(uuid).whenComplete((r, e) -> failed(e));
    }

    // ------------------------------------------------------------------ the world of a friend

    /** Whether this version can join worlds of friends. */
    public boolean canJoin() {
        return platform.browsers() != null && client.can(CAP);
    }

    /** Whether the friend's world has the Minecraft version that runs here. */
    public boolean fits(FriendWorld w) {
        return w.version().equals(platform.minecraftVersion());
    }

    public String label(String uuid) {
        String name = client.nameOf(uuid);
        return t("Welt von ", "World of ") + name;
    }

    /** Joins the world of a friend, and leaves the one the player is in. */
    public void join(String uuid) {
        if (joining || platform.browsers() == null) {
            return;
        }
        joining = true;
        String label = label(uuid);
        client.joinWorld(uuid, platform.minecraftVersion()).thenApplyAsync(ticket -> {
            CompletableFuture<Visit> made = new CompletableFuture<>();
            try {
                WorldTunnel tunnel = client.guestTunnel(ticket, code -> made.thenAccept(v -> v.ended = code));
                Visit v = new Visit(uuid, label, "127.0.0.1:" + tunnel.port());
                v.tunnel = tunnel;
                made.complete(v);
                return v;
            } catch (IOException e) {
                throw new CompletionException(e);
            }
        }, core.taskService().io()).whenComplete((v, e) -> core.taskService().onClientThread(() -> {
            joining = false;
            if (e != null) {
                failed(e);
                return;
            }
            Visit before = visit;
            visit = v;
            if (before != null) {
                before.tunnel.close();
            }
            if (platform.game().inWorld() && host() != null) {
                host().leave();
            }
            platform.browsers().join(v.address, v.label);
        }));
    }

    /** Why the player is no longer in the world, or null if only the connection broke. */
    public String why(Visit v) {
        return switch (v.ended) {
            case Rules.TUNNEL_REMOVED -> t("Du kannst nicht mehr in dieser Welt spielen.", "You can no longer play in this world.");
            case Rules.TUNNEL_CLOSED -> t("Die Welt wird nicht mehr geteilt.", "The world is no longer shared.");
            case Rules.TUNNEL_DATA -> t("Für heute ist die Datenmenge für geteilte Welten aufgebraucht.",
                    "The amount of data for shared worlds is used up for today.");
            case Rules.TUNNEL_NOBODY -> t("Das Spiel deines Freundes hat nicht geantwortet.", "Your friend's game did not answer.");
            default -> null;
        };
    }

    // ------------------------------------------------------------------ everything else

    private void failed(Throwable e) {
        if (e != null) {
            String why = texts.reason(e);
            say(why.isEmpty() ? t("Das hat nicht geklappt. Versuche es gleich noch einmal.", "That did not work. Try again in a moment.") : why, true);
        }
    }

    private void say(String text, boolean failure) {
        core.taskService().onClientThread(() -> say.accept(text, failure));
    }

    private void later(Runnable r) {
        try {
            core.taskService().io().execute(r);
        } catch (RejectedExecutionException ended) {
            // the game closes
        }
    }

    private volatile BiConsumer<String, FriendWorld> whenInvited = (u, w) -> { };

    /** @param to gets every invitation into the world of a friend, on the client thread */
    public void onInvited(BiConsumer<String, FriendWorld> to) {
        whenInvited = to;
    }

    @Override
    public void invited(String uuid, FriendWorld world) { // not the client thread
        core.taskService().onClientThread(() -> whenInvited.accept(uuid, world));
    }

    /** Every tick. */
    public void tick() {
        WorldHostPlatform h = host();
        if (h == null) {
            return;
        }
        if ((sharing() || guarded) && !opening && h.port() < 0) {
            stopSharing(); // the world was left
            guarded = false;
            local = false;
        } else if (sharing() && !client.sharesWorld()) {
            stopSharing(); // another game of this player shares one now
        }
        if (shareNext && platform.game().inWorld()) {
            shareNext = false;
            if (platform.game().connection().multiplayer() || System.currentTimeMillis() - shareAsked > SHARE_MS) {
                return; // the player did something else meanwhile
            }
            if (canShare()) {
                openShare();
            } else {
                say.accept(t("Die Welt kann gerade nicht geteilt werden: keine Verbindung zum Lumora-Server.",
                        "The world cannot be shared right now: no connection to the Lumora server."), true);
            }
        }
        if (wanted != null) {
            joinWanted(h);
        }
    }

    private void joinWanted(WorldHostPlatform h) {
        if (!h.ready()) {
            return;
        }
        if (client.status() == SocialClient.Status.ONLINE && client.world(wanted) != null) {
            String uuid = wanted;
            wanted = null;
            join(uuid);
        } else if (++wantedTicks > JOIN_TICKS || platform.game().inWorld()) {
            wanted = null;
            say.accept(t("Die Welt deines Freundes ist nicht erreichbar.", "Your friend's world cannot be reached."), true);
        }
    }

    /** The game closes. */
    public void stop() {
        stopSharing();
        Visit v = visit;
        if (v != null) {
            v.tunnel.close();
        }
    }
}
