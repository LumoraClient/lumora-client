package dev.lumora.core.account;

import dev.lumora.core.CoreLogger;
import dev.lumora.core.Platform;
import dev.lumora.core.hub.OsFiles;
import dev.lumora.core.social.GameSession;
import dev.lumora.social.Rules;

import java.io.IOException;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * Switching the Minecraft account in the running game: the accounts of the launcher, signing in to another one and
 * removing one. One thing at a time, in the background; what it did is put in place by {@link #poll()}, so nothing changes
 * once the menu that asked for it is closed ({@link #cancel()}). Client thread only, unless noted.
 */
public final class Accounts {
    /** What the menu shows. */
    public enum State { IDLE, SWITCHING, BROWSER }

    /** An account of the launcher; {@code uuid} without dashes. */
    public record Entry(String uuid, String name) {
    }

    /** One switch or sign-in; its fields are written by its thread. */
    private final class Run {
        final boolean signIn;
        volatile boolean cancelled;
        volatile RedirectReceiver receiver;
        volatile String page;
        volatile Runnable change;
        volatile LoginException error;
        volatile boolean ended;

        Run(boolean signIn) {
            this.signIn = signIn;
        }

        void start(Work work) {
            Thread t = new Thread(() -> {
                try {
                    work.run(this);
                } catch (LoginException e) {
                    error = e;
                } catch (InterruptedException e) {
                    cancelled = true;
                } catch (Exception | LinkageError e) {
                    log.warn("Switching the account failed: " + e.getClass().getSimpleName()); // no message: it may name a token
                    error = new LoginException("Der Kontowechsel ist fehlgeschlagen.", "Switching the account failed.");
                } finally {
                    ended = true;
                }
            }, "lumora-account");
            t.setDaemon(true);
            t.start();
        }
    }

    private interface Work {
        void run(Run r) throws Exception;
    }

    private final Platform platform;
    private final AccountPlatform game;
    private final AccountStore store;
    private final MicrosoftLogin login;
    private final Consumer<String> browser;
    private final CoreLogger log;
    private final boolean german;
    private List<Entry> entries = List.of();
    private Run run;
    private String error;

    Accounts(Platform platform, AccountPlatform game, AccountStore store, MicrosoftLogin login, Consumer<String> browser, boolean german) {
        this.platform = platform;
        this.game = game;
        this.store = store;
        this.login = login;
        this.browser = browser;
        this.log = platform.logger();
        this.german = german;
    }

    /** Null when this version cannot switch or the game was not started by the Lumora launcher. */
    public static Accounts open(Platform platform) {
        AccountPlatform game = platform.accounts();
        AccountStore store = game == null ? null : AccountStore.ofLauncher();
        if (store == null) {
            return null;
        }
        String language = platform.translations() == null ? null : platform.translations().language();
        boolean german = language != null && language.toLowerCase(Locale.ROOT).startsWith("de");
        return new Accounts(platform, game, store, new MicrosoftLogin(german), OsFiles::openSignIn, german);
    }

    /** Reads the accounts again (the launcher may have changed them). */
    public void reload() {
        try {
            entries = store.list().stream().map(a -> new Entry(a.id(), a.name())).toList();
        } catch (IOException e) {
            entries = List.of();
            error = german ? "Die Konten des Launchers sind nicht lesbar." : "The launcher's accounts cannot be read.";
        }
    }

    public List<Entry> entries() {
        return entries;
    }

    /** UUID of the account the game uses now, without dashes; null: none. */
    public String current() {
        return platform.session().map(GameSession::uuid).map(Rules::uuid).orElse(null);
    }

    public State state() {
        return run == null ? State.IDLE : run.signIn && run.page != null && run.receiver != null ? State.BROWSER : State.SWITCHING;
    }

    /** Address of Microsoft's sign-in page, for a browser that did not open; null while there is none. */
    public String page() {
        return run == null ? null : run.page;
    }

    /** Why the last try failed, or null. */
    public String error() {
        return error;
    }

    /** Switches to an account of the launcher. */
    public void use(String uuid) {
        begin(new Run(false), r -> {
            StoredSession s = store.load(uuid);
            if (s == null) {
                throw MicrosoftLogin.expired();
            }
            if (!s.valid(System.currentTimeMillis() / 1000)) {
                s = login.refresh(s);
                store.save(s); // also after cancelling: the old tokens may be used up
            }
            prepare(r, s);
        });
    }

    /** Signs in to another account in the browser, keeps it for the launcher as well and switches to it. */
    public void add() {
        begin(new Run(true), r -> {
            StoredSession s = login.signIn(receiver -> {
                r.receiver = receiver;
                if (r.cancelled) {
                    receiver.close();
                }
            }, page -> {
                r.page = page;
                browser.accept(page);
            });
            r.receiver = null;
            if (r.cancelled) {
                return;
            }
            if (s == null) {
                throw new LoginException("Die Anmeldung im Browser wurde nicht rechtzeitig abgeschlossen.",
                        "The sign-in in the browser was not finished in time.");
            }
            store.save(s);
            prepare(r, s);
        });
    }

    private void begin(Run r, Work work) {
        cancel();
        error = null;
        run = r;
        r.start(work);
    }

    private void prepare(Run r, StoredSession s) throws Exception {
        if (!r.cancelled) {
            String u = s.uuid();
            UUID id = new UUID(Long.parseUnsignedLong(u.substring(0, 16), 16), Long.parseUnsignedLong(u.substring(16), 16));
            r.change = game.prepare(s.name(), id, s.accessToken());
        }
    }

    /** Ends what is running; the account stays as it is. */
    public void cancel() {
        Run r = run;
        run = null;
        if (r != null) {
            r.cancelled = true;
            RedirectReceiver open = r.receiver;
            if (open != null) {
                open.close();
            }
        }
    }

    /** Every frame while the menu or its screen is there: true once the account was switched. */
    public boolean poll() {
        Run r = run;
        if (r == null || !r.ended) {
            return false;
        }
        run = null;
        reload();
        if (r.error != null) {
            error = german ? r.error.german : r.error.getMessage();
            return false;
        }
        if (platform.game() != null && platform.game().inWorld()) {
            error = german ? "In einer Welt lässt sich das Konto nicht wechseln." : "The account cannot be switched in a world.";
            return false;
        }
        if (r.change == null) { // the game is ending
            return false;
        }
        try {
            r.change.run();
        } catch (RuntimeException | LinkageError e) {
            log.warn("Switching the account failed: " + e.getClass().getSimpleName());
            error = german ? "Der Kontowechsel ist fehlgeschlagen." : "Switching the account failed.";
            return false;
        }
        log.info("Switched the Minecraft account");
        return true;
    }

    /** Removes an account from this computer, also for the launcher; never the one the game uses. */
    public void remove(String uuid) {
        if (uuid.equals(current())) {
            return;
        }
        error = null;
        try {
            store.remove(uuid);
        } catch (IOException e) {
            error = german ? "Das Konto konnte nicht entfernt werden." : "The account could not be removed.";
        }
        reload();
    }
}
