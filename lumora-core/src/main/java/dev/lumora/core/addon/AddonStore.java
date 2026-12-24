package dev.lumora.core.addon;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import dev.lumora.api.Version;
import dev.lumora.api.VersionRange;
import dev.lumora.api.addon.AddonDependency;
import dev.lumora.api.addon.AddonDescriptor;
import dev.lumora.api.i18n.Translations;
import dev.lumora.api.notify.Notification;
import dev.lumora.api.notify.NotificationType;
import dev.lumora.api.notify.Notifications;
import dev.lumora.core.CoreLogger;
import dev.lumora.core.LumoraCore;
import dev.lumora.core.addon.StoreFailure.Kind;
import dev.lumora.core.addon.StoreFailure.StoreException;
import dev.lumora.core.browser.Icons;
import dev.lumora.core.io.AtomicFiles;
import dev.lumora.core.io.Json;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.PublicKey;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import java.util.stream.Stream;

/**
 * The addon store: Lumora's addons on its server, to be browsed, installed and updated in the hub. The list is asked
 * for shortly after the start, every five minutes and every 30 seconds while the page is open; new addons and updates
 * are reported by a notification. The last list is kept in {@code config/lumora/addon-store}, so the page also shows
 * something without a connection.
 * <p>
 * An addon is code that runs in the game, so the server is not trusted: {@link StoreTrust} checks Lumora's signature,
 * then size and hash of the file and the descriptor inside the jar, and only then {@link AddonLibrary} puts it into the
 * addon folder. It runs after a restart, like any other jar there.
 * <p>
 * Network and files are used on own threads only; the client thread reads the finished {@link Snapshot}.
 */
public final class AddonStore {
    static final long FIRST_CHECK_MS = 5_000;
    static final long CHECK_MS = 5 * 60_000;
    static final long CHECK_OPEN_MS = 30_000;
    /** The page counts as open this long after it was last drawn. */
    static final long OPEN_MS = 2_000;
    /** Marked as new this long after the release. */
    static final long NEW_MS = 14L * 24 * 60 * 60 * 1000;
    static final int CATALOG_MAX = 4 * 1024 * 1024;
    static final int ICON_MAX = 256 * 1024;
    static final int ICON_MAX_SIDE = 512;
    /** Icons are scaled to this square for the hub. */
    public static final int ICON_SIZE = 96;

    public enum State {
        /** Can be installed. */
        AVAILABLE,
        INSTALLING,
        INSTALLED,
        UPDATE,
        /** Installed in this session, runs after a restart. */
        RESTART,
        INCOMPATIBLE,
        /** Part of the client now: nothing to install. */
        BUILT_IN,
        /** Loaded from somewhere else than the addon folder; the store leaves it alone. */
        EXTERNAL
    }

    /**
     * One addon of the store as the hub shows it.
     *
     * @param state      never {@link State#INSTALLING}, see {@link AddonStore#state(Item)}
     * @param release    the version offered here, or the newest one if none runs in this game
     * @param installed  version in the addon folder, null if not installed
     * @param unfit      why no version runs here, null if one does
     * @param fresh      came to the store a short time ago
     * @param leaving    removed, but still running until the restart
     * @param requiredBy names of installed addons that need this one
     * @param failure    what went wrong the last time, null if nothing
     */
    public record Item(StoreCatalog.Addon addon, State state, StoreCatalog.Release release, String installed,
                       StoreCatalog.Unfit unfit, boolean fresh, boolean leaving, List<String> requiredBy, StoreFailure failure) {
        public String id() {
            return addon.id();
        }

        /** Can be taken out of the addon folder. */
        public boolean removable() {
            return installed != null && state != State.BUILT_IN && state != State.EXTERNAL;
        }
    }

    /**
     * @param loaded  there is a list (from the server or the last one from the disk)
     * @param offline the last check failed
     * @param items   updates first, then new addons, then by name
     */
    public record Snapshot(boolean loaded, boolean offline, List<Item> items, int updates) {
    }

    private static final Snapshot EMPTY = new Snapshot(false, false, List.of(), 0);

    /** A running installation. */
    private static final class Job {
        volatile long total;
        volatile long received;
    }

    private record Pick(StoreCatalog.Addon addon, StoreCatalog.Release release) {
    }

    private final AddonLibrary library;
    private final Path dir;
    private final StoreHttp http;
    private final Supplier<PublicKey> key;
    private final String minecraft;
    /** The addon loaded in this session, null if none has the id. */
    private final Function<String, AddonDescriptor> loaded;
    private final StoreTexts texts;
    private final Consumer<Notification> notifier;
    private final CoreLogger log;
    private final LongSupplier clock;

    /** Checks and icons, installations, and everything short on the disk: a slow download must not hold up the rest. */
    private final ExecutorService net = pool("Lumora addon store");
    private final ExecutorService work = pool("Lumora addon install");
    private final ExecutorService disk = pool("Lumora addon files");

    private volatile Snapshot snapshot = EMPTY;
    private final Map<String, Job> jobs = new ConcurrentHashMap<>();
    private final Map<String, StoreFailure> failures = new ConcurrentHashMap<>();
    /** Scaled icons by hash. */
    private final Map<String, int[]> icons = new ConcurrentHashMap<>();
    /** Icons that are no usable picture (not asked for again). */
    private final Set<String> badIcons = ConcurrentHashMap.newKeySet();
    private volatile boolean notifications = true;
    private volatile boolean started;
    private volatile boolean closed;
    private volatile boolean checking;
    private volatile long lastCheck;
    private volatile boolean checked;
    private long startedAt;
    private volatile long viewedAt;
    private volatile boolean viewed;

    // guarded by this
    private StoreCatalog catalog;
    private String etag;
    private boolean offline;
    private boolean failureLogged;
    /** Addons reported as new (or there from the beginning); null before the very first list. */
    private Set<String> known;
    /** Reported updates, {@code id@version}. */
    private final Set<String> announced = new LinkedHashSet<>();

    AddonStore(AddonLibrary library, Path dir, String base, Supplier<PublicKey> key, String minecraft,
               Function<String, AddonDescriptor> loaded, Supplier<Translations> translations, Consumer<Notification> notifier,
               CoreLogger log, LongSupplier clock) {
        this.library = library;
        this.dir = dir;
        this.http = new StoreHttp(base);
        this.key = key;
        this.minecraft = minecraft;
        this.loaded = loaded;
        this.texts = new StoreTexts(translations);
        this.notifier = notifier;
        this.log = log;
        this.clock = clock;
    }

    /** The store of a running client; nothing happens before {@link #start}. */
    public static AddonStore create(LumoraCore core, Notifications notifications) {
        Path addons = core.platform().addonsDir();
        AddonLibrary library = new AddonLibrary(AddonLibrary.locate(addons), addons, core.minecraftVersion());
        return new AddonStore(library, core.platform().configDir().resolve("lumora").resolve("addon-store"),
                StoreHttp.base(System.getProperty(StoreHttp.PROPERTY)), StoreTrust::releaseKey, core.minecraftVersion(),
                id -> core.addonManager().record(id).map(AddonRecord::descriptor).orElse(null), core::translations,
                notifications::show, core.logger(), System::currentTimeMillis);
    }

    private static ExecutorService pool(String name) {
        ThreadPoolExecutor p = new ThreadPoolExecutor(1, 1, 20, TimeUnit.SECONDS, new LinkedBlockingQueue<>(1024), r -> {
            Thread t = new Thread(r, name);
            t.setDaemon(true);
            return t;
        });
        p.allowCoreThreadTimeOut(true);
        return p;
    }

    private void submit(ExecutorService pool, Runnable task) {
        try {
            pool.execute(() -> {
                try {
                    task.run();
                } catch (RuntimeException | LinkageError e) {
                    log.warn("Addon store: " + e);
                }
            });
        } catch (RejectedExecutionException e) {
            // the client is closing
        }
    }

    // --- client thread

    /** The library that installs the jars; shared with the library page, so both know what is active after a restart. */
    public AddonLibrary library() {
        return library;
    }

    public StoreTexts texts() {
        return texts;
    }

    public Snapshot snapshot() {
        return snapshot;
    }

    /** The state of an addon including a running installation. */
    public State state(Item item) {
        return jobs.containsKey(item.id()) ? State.INSTALLING : item.state();
    }

    /** Progress of a running installation, 0 to 1. */
    public float progress(String id) {
        Job j = jobs.get(id);
        return j == null || j.total <= 0 ? 0 : Math.min(1f, j.received / (float) j.total);
    }

    /** The icon with this hash, {@link #ICON_SIZE} square (ARGB); null while it is not there. */
    public int[] icon(String sha) {
        return sha == null ? null : icons.get(sha);
    }

    /** Client started: shows the last list and asks the server from now on. */
    public void start() {
        if (started || closed) {
            return;
        }
        startedAt = clock.getAsLong();
        started = true;
        submit(net, this::load);
    }

    /** Client thread, every tick: starts a check when it is time for one. */
    public void tick() {
        if (!started || closed || checking) {
            return;
        }
        long now = clock.getAsLong();
        // the clock of the computer may be set back: only the distance counts
        boolean due = checked ? Math.abs(now - lastCheck) >= (viewing() ? CHECK_OPEN_MS : CHECK_MS)
                : viewing() || Math.abs(now - startedAt) >= FIRST_CHECK_MS;
        if (due) {
            checking = true;
            submit(net, () -> {
                try {
                    check();
                } finally {
                    lastCheck = clock.getAsLong();
                    checked = true;
                    checking = false;
                }
            });
        }
    }

    /** The store page is being drawn: the list is kept fresh while it is open. */
    public void viewed() {
        boolean opened = !viewing();
        viewedAt = clock.getAsLong();
        viewed = true;
        if (opened) {
            refresh();
        }
    }

    private boolean viewing() {
        return viewed && Math.abs(clock.getAsLong() - viewedAt) < OPEN_MS;
    }

    /** Looks at the addon folder again (something was installed elsewhere). */
    public void refresh() {
        submit(disk, this::rebuild);
    }

    /** Installs or updates an addon with everything it needs. */
    public void install(String id) {
        if (closed || jobs.putIfAbsent(id, new Job()) != null) {
            return;
        }
        failures.remove(id);
        submit(work, () -> {
            try {
                runInstall(id);
            } finally {
                rebuild();
                jobs.remove(id);
            }
        });
    }

    public void updateAll() {
        for (Item i : snapshot.items()) {
            if (i.state() == State.UPDATE) {
                install(i.id());
            }
        }
    }

    /** Takes an addon out of the addon folder, at the latest at the next start. */
    public void remove(String id) {
        failures.remove(id);
        submit(disk, () -> {
            try {
                library.remove(id);
            } catch (IOException e) {
                log.warn("Addon store: " + id + " not removed: " + e);
                failures.put(id, StoreFailure.of(Kind.REMOVE));
            }
            rebuild();
        });
    }

    /** Whether new addons and updates are reported. */
    public boolean notifications() {
        return notifications;
    }

    public void setNotifications(boolean on) {
        notifications = on;
        submit(disk, this::saveState);
    }

    /** Client is closing: running downloads stop, nothing half-finished is installed. */
    public void close() {
        closed = true;
        net.shutdownNow();
        work.shutdownNow();
        http.close();
        disk.shutdown();
        try {
            long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
            for (ExecutorService e : List.of(work, net, disk)) {
                e.awaitTermination(Math.max(1, end - System.nanoTime()), TimeUnit.NANOSECONDS);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    // --- the list (net thread)

    /** Reads the last list, what was reported, and the icons from the disk. */
    void load() {
        JsonObject state = read(dir.resolve("state.json"));
        JsonObject cache = read(dir.resolve("catalog.json"));
        synchronized (this) {
            if (state != null) {
                notifications = !(state.get("notifications") instanceof JsonPrimitive p) || p.getAsBoolean();
                known = state.get("known") instanceof JsonArray a ? strings(a) : null;
                if (state.get("announced") instanceof JsonArray a) {
                    announced.addAll(strings(a));
                }
            }
            try {
                if (cache != null && http.base().equals(cache.get("base").getAsString())) {
                    catalog = StoreCatalog.parse(cache.get("catalog").getAsString());
                    etag = cache.has("etag") ? cache.get("etag").getAsString() : null;
                }
            } catch (IOException | RuntimeException e) {
                catalog = null; // asked for again
                etag = null;
            }
        }
        cleanDownloads();
        rebuild();
        loadIcons(false);
    }

    /** Asks the server once; a failed check keeps the last list. */
    void check() {
        String tag;
        synchronized (this) {
            tag = catalog == null ? null : etag;
        }
        boolean ok = false;
        String problem = null;
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            StoreHttp.Answer a = http.get("addons", tag, out, CATALOG_MAX);
            if (a.status() == 304 && tag != null) {
                ok = true;
            } else if (a.status() != 200 || !a.complete()) {
                problem = a.status() == 200 ? "list too large" : "status " + a.status();
            } else {
                String json = out.toString(StandardCharsets.UTF_8);
                StoreCatalog next = StoreCatalog.parse(json);
                synchronized (this) {
                    StoreCatalog last = catalog;
                    catalog = next;
                    etag = a.etag();
                    // an old error is no news about a new version
                    failures.keySet().removeIf(id -> last == null || last.find(id) == null || next.find(id) == null
                            || !last.find(id).newest().sha256().equals(next.find(id).newest().sha256()));
                }
                save(json, a.etag());
                ok = true;
            }
        } catch (IOException e) {
            problem = e.toString();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return;
        }
        synchronized (this) {
            offline = !ok;
            if (!ok && !failureLogged) {
                failureLogged = true;
                log.info("Addon store not reachable: " + problem);
            }
        }
        rebuild();
        if (ok) {
            announce();
            loadIcons(true);
        }
    }

    private void save(String json, String tag) {
        JsonObject o = new JsonObject();
        o.addProperty("base", http.base());
        if (tag != null) {
            o.addProperty("etag", tag);
        }
        o.addProperty("catalog", json);
        write(dir.resolve("catalog.json"), o);
    }

    private synchronized void saveState() {
        JsonObject o = new JsonObject();
        o.addProperty("notifications", notifications);
        if (known != null) {
            o.add("known", array(known));
        }
        o.add("announced", array(announced));
        write(dir.resolve("state.json"), o);
    }

    private void write(Path file, JsonObject o) {
        try {
            AtomicFiles.write(file, o.toString());
        } catch (IOException e) {
            log.warn("Addon store: could not save " + file + ": " + e);
        }
    }

    private static JsonObject read(Path file) {
        try {
            if (Files.isRegularFile(file) && Files.size(file) <= 4L * CATALOG_MAX
                    && Json.parse(Files.readString(file, StandardCharsets.UTF_8)) instanceof JsonObject o) {
                return o;
            }
        } catch (IOException | RuntimeException e) {
            // like no file
        }
        return null;
    }

    private static JsonArray array(Set<String> values) {
        JsonArray a = new JsonArray();
        for (String v : values) {
            a.add(new JsonPrimitive(v)); // JsonArray#add(String) needs Gson 2.4+, 1.8.9 ships 2.2.4
        }
        return a;
    }

    private static Set<String> strings(JsonArray a) {
        Set<String> out = new LinkedHashSet<>();
        for (JsonElement e : a) {
            if (e.isJsonPrimitive()) {
                out.add(e.getAsString());
            }
        }
        return out;
    }

    // --- what the hub shows

    /** Builds the snapshot from the list and the addon folder. Never on the client thread. */
    synchronized void rebuild() {
        if (catalog == null) {
            snapshot = new Snapshot(false, offline, List.of(), 0);
            return;
        }
        Map<String, AddonLibrary.Installed> installed = library.installed();
        long now = clock.getAsLong();
        List<Item> items = new ArrayList<>();
        for (StoreCatalog.Addon a : catalog.addons()) {
            items.add(item(a, installed, now));
        }
        items.sort(Comparator.comparing((Item i) -> i.state() == State.UPDATE ? 0 : i.fresh() ? 1 : 2)
                .thenComparing(i -> i.addon().name().toLowerCase(Locale.ROOT)).thenComparing(Item::id));
        int updates = (int) items.stream().filter(i -> i.state() == State.UPDATE).count();
        snapshot = new Snapshot(true, offline, List.copyOf(items), updates);
    }

    private Item item(StoreCatalog.Addon a, Map<String, AddonLibrary.Installed> installed, long now) {
        StoreCatalog.Release best = StoreCatalog.best(a, minecraft, VersionRange.ANY);
        AddonDescriptor running = loaded.apply(a.id());
        AddonLibrary.Installed local = installed.get(a.id());
        Version have = local == null ? null : local.descriptor().version();
        State state;
        if (running != null && running.builtIn()) {
            state = State.BUILT_IN;
        } else if (have == null && running != null && !fromFolder(running)) {
            state = State.EXTERNAL;
            have = running.version();
        } else if (have == null) {
            state = best == null ? State.INCOMPATIBLE : State.AVAILABLE;
        } else if (best != null && best.version().compareTo(have) > 0) {
            state = State.UPDATE;
        } else {
            state = library.pending(a.id()) ? State.RESTART : State.INSTALLED;
        }
        List<String> requiredBy = new ArrayList<>();
        for (AddonLibrary.Installed other : installed.values()) {
            for (AddonDependency d : other.descriptor().dependencies()) {
                if (!d.optional() && d.id().equals(a.id())) {
                    requiredBy.add(other.descriptor().name());
                }
            }
        }
        boolean open = state == State.AVAILABLE || state == State.INCOMPATIBLE;
        return new Item(a, state, best != null ? best : a.newest(), have == null ? null : have.toString(),
                best != null ? null : StoreCatalog.unfit(a.newest().descriptor(), minecraft),
                open && now - a.created() < NEW_MS, open && running != null, List.copyOf(requiredBy), failures.get(a.id()));
    }

    /** Loaded by {@link JarAddonLoader} from the addon folder. */
    private static boolean fromFolder(AddonDescriptor d) {
        return d.source() != null && d.source().startsWith("addons/");
    }

    // --- notifications

    /**
     * Reports updates of installed addons and addons that were not in the store before, each once. The first list ever
     * only sets what is known. What does not run here is not reported (and not marked: another Minecraft version may
     * share this folder).
     */
    private void announce() {
        List<Item> updates = new ArrayList<>();
        List<Item> added = new ArrayList<>();
        synchronized (this) {
            boolean first = known == null;
            boolean changed = first;
            if (first) {
                known = new LinkedHashSet<>();
            }
            Set<String> releases = new HashSet<>();
            for (Item i : snapshot.items()) {
                for (StoreCatalog.Release r : i.addon().releases()) {
                    releases.add(i.id() + "@" + r.version());
                }
                if (i.state() == State.UPDATE && announced.add(i.id() + "@" + i.release().version())) {
                    updates.add(i);
                    changed = true;
                }
                if ((first || i.state() != State.INCOMPATIBLE) && known.add(i.id())) {
                    changed = true;
                    if (!first && i.state() == State.AVAILABLE) {
                        added.add(i);
                    }
                }
            }
            changed |= announced.retainAll(releases);
            if (changed) {
                saveState();
            }
        }
        if (!notifications) {
            return;
        }
        if (updates.size() == 1) {
            Item i = updates.get(0);
            notify(NotificationType.INFO, texts.text("notify.update.title", "Addon update"),
                    texts.text("notify.update.one", "%s %s is here. Get it in the addon store.", i.addon().name(), i.release().version()));
        } else if (!updates.isEmpty()) {
            notify(NotificationType.INFO, texts.text("notify.update.title", "Addon update"),
                    texts.text("notify.update.many", "%s updates: %s", updates.size(), names(updates)));
        }
        if (added.size() == 1) {
            notify(NotificationType.INFO, texts.text("notify.new.title", "New addon"),
                    texts.text("notify.new.one", "%s is now in the addon store.", added.get(0).addon().name()));
        } else if (!added.isEmpty()) {
            notify(NotificationType.INFO, texts.text("notify.new.title", "New addon"),
                    texts.text("notify.new.many", "%s new addons: %s", added.size(), names(added)));
        }
    }

    private static String names(List<Item> items) {
        return String.join(", ", items.stream().map(i -> i.addon().name()).toList());
    }

    private void notify(NotificationType type, String title, String message) {
        notifier.accept(Notification.builder(title).message(message).type(type).duration(7000).build());
    }

    // --- installing (work thread)

    private void runInstall(String id) {
        String name = id;
        try {
            StoreCatalog c;
            synchronized (this) {
                c = catalog;
            }
            StoreCatalog.Addon a = c == null ? null : c.find(id);
            if (a == null) {
                throw new StoreException(Kind.GONE, id + " is not in the list");
            }
            name = a.name();
            if (!library.hasAddonFolder()) {
                throw new StoreException(Kind.FOLDER, "no addon folder");
            }
            StoreCatalog.Release best = StoreCatalog.best(a, minecraft, VersionRange.ANY);
            if (best == null) {
                throw new StoreException(Kind.INCOMPATIBLE, id + ": no version for this game");
            }
            Map<String, AddonLibrary.Installed> installed = library.installed();
            AddonLibrary.Installed local = installed.get(id);
            if (local != null && best.version().compareTo(local.descriptor().version()) <= 0) {
                return; // came along with another addon in the meantime
            }
            AddonDescriptor running = loaded.apply(id);
            if (running != null && (running.builtIn() || local == null && !fromFolder(running))) {
                return; // nothing to install, a second copy would only be in the way
            }
            Map<String, Pick> plan = new LinkedHashMap<>();
            plan(c, new Pick(a, best), installed, new HashSet<>(), plan);
            install(id, plan, installed);
            log.info("Addon store: installed " + String.join(", ", plan.values().stream()
                    .map(p -> p.addon().id() + " " + p.release().version()).toList()));
            if (!viewing()) {
                notify(NotificationType.SUCCESS, name, texts.text("notify.installed", "Installed. Active after a restart."));
            }
        } catch (StoreException e) {
            log.warn("Addon store: " + id + " not installed: " + e.getMessage());
            failures.put(id, e.failure);
            if (!viewing()) {
                notify(NotificationType.ERROR, name, texts.error(e.failure));
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt(); // the client is closing
        }
    }

    /** The addon and what it needs and is not there yet, what is needed first. */
    private void plan(StoreCatalog c, Pick pick, Map<String, AddonLibrary.Installed> installed, Set<String> visited,
                      Map<String, Pick> out) throws StoreException {
        visited.add(pick.addon().id());
        for (AddonDependency d : pick.release().descriptor().dependencies()) {
            if (d.optional() || d.id().equals(AddonManager.API_ID) || visited.contains(d.id()) || present(d, installed)) {
                continue;
            }
            StoreCatalog.Addon need = c.find(d.id());
            AddonDescriptor running = loaded.apply(d.id());
            boolean fixed = running != null && (running.builtIn() || !installed.containsKey(d.id()) && !fromFolder(running));
            StoreCatalog.Release r = need == null || fixed ? null : StoreCatalog.best(need, minecraft, d.versions());
            if (r == null) {
                throw new StoreException(StoreFailure.of(Kind.DEPENDENCY, pick.addon().name(), need == null ? d.id() : need.name()),
                        "needs " + d.id() + " " + d.versions());
            }
            plan(c, new Pick(need, r), installed, visited, out);
        }
        out.put(pick.addon().id(), pick);
    }

    /** The dependency is installed (or part of the client) in a version that fits. */
    private boolean present(AddonDependency d, Map<String, AddonLibrary.Installed> installed) {
        AddonDescriptor running = loaded.apply(d.id());
        AddonLibrary.Installed local = installed.get(d.id());
        Version v = running != null && (running.builtIn() || local == null && !fromFolder(running)) ? running.version()
                : local == null ? null : local.descriptor().version();
        return v != null && d.versions().matches(v);
    }

    /** Downloads and checks everything first; the addon folder is only touched when all of it is right. */
    private void install(String id, Map<String, Pick> plan, Map<String, AddonLibrary.Installed> installed)
            throws StoreException, InterruptedException {
        PublicKey releaseKey = key.get();
        Job job = jobs.getOrDefault(id, new Job());
        long total = 0;
        for (Pick p : plan.values()) {
            StoreTrust.check(releaseKey, p.release());
            if (p.release().size() > JarAddonLoader.MAX_JAR_BYTES) {
                throw new StoreException(Kind.TOO_LARGE, p.addon().id() + ": " + p.release().size() + " bytes");
            }
            total += p.release().size();
        }
        job.total = total;
        Map<String, Path> files = new LinkedHashMap<>();
        Map<String, AddonDescriptor> descriptors = new LinkedHashMap<>();
        try {
            long before = 0;
            for (Pick p : plan.values()) {
                Path file = temporary(p.addon().id());
                files.put(p.addon().id(), file);
                long done = before;
                download(p, file, n -> job.received = done + n);
                before += p.release().size();
                descriptors.put(p.addon().id(), inspect(p, file));
            }
            for (AddonDescriptor d : descriptors.values()) {
                for (AddonDependency dep : d.dependencies()) {
                    AddonDescriptor planned = descriptors.get(dep.id());
                    if (!dep.optional() && !dep.id().equals(AddonManager.API_ID)
                            && !(planned != null ? dep.versions().matches(planned.version()) : present(dep, installed))) {
                        throw new StoreException(Kind.MISMATCH, d.id() + " needs " + dep.id() + " " + dep.versions()
                                + ", which the list does not say");
                    }
                }
            }
            if (closed || Thread.interrupted()) {
                throw new InterruptedException();
            }
            for (Pick p : plan.values()) {
                String addon = p.addon().id();
                library.place(files.get(addon), descriptors.get(addon), addon + "-" + p.release().version() + ".jar");
            }
        } catch (IOException e) {
            throw new StoreException(Kind.DISK, "could not write: " + e);
        } finally {
            for (Path f : files.values()) {
                try {
                    Files.deleteIfExists(f);
                } catch (IOException e) {
                    // removed at the next start
                }
            }
        }
    }

    private Path temporary(String id) throws IOException {
        Path folder = dir.resolve("downloads");
        Files.createDirectories(folder);
        return Files.createTempFile(folder, id + "-", ".part");
    }

    private void download(Pick p, Path file, java.util.function.LongConsumer progress) throws StoreException, InterruptedException {
        StoreCatalog.Release r = p.release();
        String what = p.addon().id() + " " + r.version();
        MessageDigest sha = sha256();
        try (OutputStream out = new DigestOutputStream(Files.newOutputStream(file), sha)) {
            StoreHttp.Answer a = http.download("addons/" + p.addon().id() + "/" + r.version() + "/file", out, r.size(), progress);
            if (a.status() != 200) {
                throw new StoreException(Kind.DOWNLOAD, what + ": status " + a.status());
            }
            if (!a.complete()) {
                throw new StoreException(Kind.CONTENT, what + ": more than the signed " + r.size() + " bytes");
            }
        } catch (IOException e) {
            for (Throwable t = e; t != null; t = t.getCause()) {
                if (t instanceof StoreHttp.WriteException || t instanceof java.nio.file.FileSystemException) {
                    throw new StoreException(Kind.DISK, what + ": " + t);
                }
            }
            throw new StoreException(e instanceof java.net.ConnectException || e instanceof java.net.http.HttpConnectTimeoutException
                    ? Kind.OFFLINE : Kind.DOWNLOAD, what + ": " + e);
        }
        String hash = HexFormat.of().formatHex(sha.digest());
        if (!hash.equals(r.sha256())) {
            throw new StoreException(Kind.CONTENT, what + ": hash " + hash + ", signed is " + r.sha256());
        }
    }

    /** The descriptor inside the jar: the same addon and version as signed, and it runs here. */
    private AddonDescriptor inspect(Pick p, Path file) throws StoreException {
        String what = p.addon().id() + " " + p.release().version();
        AddonDescriptor d;
        try {
            if (Files.size(file) != p.release().size()) {
                throw new StoreException(Kind.CONTENT, what + ": " + Files.size(file) + " bytes, signed are " + p.release().size());
            }
            d = AddonLibrary.descriptor(file);
        } catch (IOException | AddonDescriptorParser.InvalidDescriptorException e) {
            throw new StoreException(Kind.MISMATCH, what + ": " + e.getMessage());
        }
        if (!d.id().equals(p.addon().id()) || !d.version().toString().equals(p.release().version().toString())) {
            throw new StoreException(Kind.MISMATCH, what + ": the jar holds " + d.id() + " " + d.version());
        }
        if (StoreCatalog.unfit(d, minecraft) != null) {
            throw new StoreException(Kind.INCOMPATIBLE, what + ": the jar does not support this game");
        }
        return d;
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Downloads left over from a game that was closed; another running game may still use new ones. */
    private void cleanDownloads() {
        long old = System.currentTimeMillis() - TimeUnit.DAYS.toMillis(1);
        clean(dir.resolve("downloads"), p -> {
            try {
                return Files.getLastModifiedTime(p).toMillis() < old;
            } catch (IOException e) {
                return false;
            }
        });
    }

    private static void clean(Path folder, java.util.function.Predicate<Path> unwanted) {
        if (!Files.isDirectory(folder)) {
            return;
        }
        try (Stream<Path> s = Files.list(folder)) {
            for (Path p : s.filter(Files::isRegularFile).filter(unwanted).toList()) {
                Files.deleteIfExists(p);
            }
        } catch (IOException | RuntimeException e) {
            // tried again at the next start
        }
    }

    // --- icons (net thread)

    /** Reads the icons of the list from the disk and, if allowed, asks for the missing ones. */
    private void loadIcons(boolean download) {
        List<StoreCatalog.Addon> addons;
        synchronized (this) {
            addons = catalog == null ? List.of() : catalog.addons();
        }
        Set<String> used = new HashSet<>();
        for (StoreCatalog.Addon a : addons) {
            String sha = a.icon();
            if (sha == null) {
                continue;
            }
            used.add(sha);
            if (icons.containsKey(sha) || badIcons.contains(sha) || closed) {
                continue;
            }
            try {
                byte[] png = iconBytes(a, download);
                if (png == null) {
                    continue;
                }
                int[] pixels = decodeIcon(png);
                if (pixels == null) {
                    badIcons.add(sha);
                } else {
                    icons.put(sha, pixels);
                }
            } catch (IOException e) {
                download = false; // the server went away: the others at the next check
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
        icons.keySet().retainAll(used);
        if (download) {
            clean(dir.resolve("icons"), p -> !used.contains(p.getFileName().toString().replace(".png", "")));
        }
    }

    private byte[] iconBytes(StoreCatalog.Addon a, boolean download) throws IOException, InterruptedException {
        Path file = dir.resolve("icons").resolve(a.icon() + ".png");
        if (Files.isRegularFile(file) && Files.size(file) <= ICON_MAX) {
            byte[] png = Files.readAllBytes(file);
            if (a.icon().equals(HexFormat.of().formatHex(sha256().digest(png)))) {
                return png;
            }
        }
        if (!download) {
            return null;
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        StoreHttp.Answer answer = http.get("addons/" + a.id() + "/icon", null, out, ICON_MAX);
        if (answer.status() != 200) {
            return null;
        }
        byte[] png = out.toByteArray();
        if (!answer.complete() || !a.icon().equals(HexFormat.of().formatHex(sha256().digest(png)))) {
            badIcons.add(a.icon());
            return null;
        }
        Files.createDirectories(file.getParent());
        Path tmp = file.resolveSibling(a.icon() + ".tmp");
        Files.write(tmp, png);
        Files.move(tmp, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        return png;
    }

    /** The scaled picture; null if it is no PNG or larger than allowed (read from the header, before unpacking it). */
    static int[] decodeIcon(byte[] png) {
        if (png.length < 24 || (png[0] & 0xFF) != 0x89 || png[1] != 'P' || png[2] != 'N' || png[3] != 'G') {
            return null;
        }
        int w = side(png, 16);
        int h = side(png, 20);
        if (w < 1 || h < 1 || w > ICON_MAX_SIDE || h > ICON_MAX_SIDE) {
            return null;
        }
        int[] pixels = Icons.decode(png, ICON_SIZE);
        return pixels.length == 0 ? null : pixels;
    }

    private static int side(byte[] b, int at) {
        return (b[at] & 0xFF) << 24 | (b[at + 1] & 0xFF) << 16 | (b[at + 2] & 0xFF) << 8 | b[at + 3] & 0xFF;
    }
}
