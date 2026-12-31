package dev.lumora.core.social;

import dev.lumora.core.LumoraCore;
import dev.lumora.core.Platform;
import dev.lumora.social.SocialClient;
import dev.lumora.social.alerts.AlertFile;
import dev.lumora.social.alerts.AlertKind;
import dev.lumora.social.alerts.AlertLog;
import dev.lumora.social.alerts.AlertSettings;
import dev.lumora.social.alerts.FriendWatch;
import dev.lumora.social.model.Notice;
import dev.lumora.social.model.Profile;

import java.time.LocalTime;
import java.util.List;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * What the player is told in the game: whether something pops up and sounds, as the settings of this computer say, and the
 * history. Client thread only; the file is read and written in the background.
 */
final class Alerts {
    private static final float VOLUME = 0.7f;

    private final LumoraCore core;
    private final Platform platform;
    private final SocialClient client;
    private final AlertFile file;
    private final AlertLog log = new AlertLog();
    final FriendWatch friends = new FriendWatch();
    private final AtomicBoolean running = new AtomicBoolean();
    /** The newest entry of the server that was looked at; -1: none since the login. */
    private long newest = -1;
    // the joined history and what it was made of
    private List<AlertLog.Entry> all = List.of();
    private int waiting;
    private List<Notice> madeOf;
    private int made = -1;

    Alerts(LumoraCore core, Platform platform, SocialClient client) {
        this.core = core;
        this.platform = platform;
        this.client = client;
        this.file = new AlertFile(LumoraSocial.notesDir(platform));
    }

    AlertSettings settings() {
        return file.get();
    }

    void settings(AlertSettings s) {
        file.set(s);
        sync();
    }

    boolean unsaved() {
        return file.unsaved();
    }

    /** Writes what was changed here, reads what the launcher changed; does nothing while that is running. */
    void sync() {
        if (!running.compareAndSet(false, true)) {
            return;
        }
        try {
            core.taskService().io().execute(() -> {
                try {
                    file.sync();
                } finally {
                    running.set(false);
                }
            });
        } catch (RejectedExecutionException ended) {
            running.set(false); // the game closes
        }
    }

    /** The player does not want to be disturbed now. */
    private boolean silent() {
        LocalTime now = LocalTime.now();
        return "busy".equals(client.presenceMode()) || settings().silent(now.getHour() * 60 + now.getMinute());
    }

    /**
     * Something happened: it goes into the history unless the server has it there, and is shown if the player wants that.
     *
     * @param conv where a message is, or null
     * @param name the group, or null
     */
    void tell(AlertKind kind, Profile player, String conv, String name, Runnable show) {
        boolean kept = client.can("notify") && switch (kind) {
            case FRIEND_REQUEST, FRIEND_ACCEPTED, FRIEND_REMOVED, PARTY_INVITE, GROUP_INVITE, FOLLOWER -> true;
            default -> false;
        };
        if (!kept) {
            log.add(kind, player, conv, name, System.currentTimeMillis());
        }
        AlertSettings.Choice c = settings().of(kind);
        if (!c.game() || silent()) {
            return;
        }
        show.run();
        sound(c.sound());
    }

    void sound(String sound) {
        switch (sound) {
            case "bright" -> platform.extras().playSound("mention", VOLUME);
            case "soft" -> platform.extras().playSound("ready", VOLUME);
            case "short" -> platform.extras().playSound("cooldown", VOLUME);
            default -> {
            }
        }
    }

    /** After the end of a connection: the next list is what there is, not what is new. */
    void ended() {
        newest = -1;
    }

    /** What is new in the history of the server and is not told in another way, newest first. */
    List<Notice> fresh() {
        List<Notice> list = client.notices();
        long before = newest;
        newest = Math.max(before, list.isEmpty() ? 0 : list.get(0).id());
        return before < 0 ? List.of() : list.stream().filter(n -> n.id() > before && !n.read()
                && (n.kind() == Notice.Kind.FRIEND_ACCEPTED || n.kind() == Notice.Kind.FRIEND_REMOVED
                || n.kind() == Notice.Kind.FOLLOWER)).toList();
    }

    // ------------------------------------------------------------------ the history

    /** Newest first; the same list until something changes. */
    List<AlertLog.Entry> all() {
        List<Notice> server = client.notices();
        if (made != log.revision() || madeOf != server) {
            made = log.revision();
            madeOf = server;
            all = log.all(server);
            waiting = AlertLog.waiting(all);
        }
        return all;
    }

    int waiting() {
        all();
        return waiting;
    }

    void read(AlertLog.Entry e) {
        if (e.read()) {
            return;
        }
        if (e.here()) {
            log.read(x -> x.id() == e.id());
        } else {
            client.readNotices(List.of(e.id()));
        }
    }

    /** The messages of {@code conv} are on the screen. */
    void seen(String conv) {
        log.read(e -> conv.equals(e.conv()));
    }

    /** Returns null if the server has nothing to do. */
    java.util.concurrent.CompletableFuture<Void> readAll() {
        log.read(e -> true);
        return client.notices().stream().anyMatch(n -> !n.read()) ? client.readNotices(null) : null;
    }

    java.util.concurrent.CompletableFuture<Void> delete(AlertLog.Entry e) {
        if (!e.here()) {
            return client.deleteNotices(List.of(e.id()));
        }
        log.delete(x -> x.id() == e.id());
        return null;
    }

    java.util.concurrent.CompletableFuture<Void> deleteAll() {
        log.delete(e -> true);
        return client.notices().isEmpty() ? null : client.deleteNotices(null);
    }

    /** Nothing stays about somebody who was blocked. */
    void forgetBlocked() {
        log.delete(e -> e.player() != null && client.isBlocked(e.player().uuid));
    }
}
