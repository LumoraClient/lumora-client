package dev.lumora.social.server;

import com.google.gson.JsonObject;
import dev.lumora.social.Conv;
import dev.lumora.social.Js;
import dev.lumora.social.Rules;
import dev.lumora.social.model.ChatMessage;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * Files of a server instance in the data directory:
 * <ul>
 *   <li>{@code state.json}: players, friendships, requests, groups, read positions, privacy (written atomically),</li>
 *   <li>{@code messages/<conversation>.jsonl}: one message per line, appended; on start the newest
 *       {@link Rules#HISTORY_KEPT} are loaded and longer files are shortened.</li>
 *   <li>{@code accounts.json}: changed limits, punishments, reports, deletions asked for and the names players had,</li>
 *   <li>{@code keyrings.json} and {@code packages.json}: identities and devices of the accounts, and their key packages,</li>
 *   <li>{@code chats.json}: groups of encrypted chats and what waits for their devices,</li>
 *   <li>{@code files.json} and {@code keys.json}: which files of messages there are, and random keys of the server,</li>
 *   <li>{@code audit.jsonl}: the protocol of security-relevant actions,</li>
 *   <li>{@code ranks.json} and {@code banned.json}, optional and only read: Lumora ranks for tests,
 *       {@code {"<uuid>": "founder"}}, and accounts that are locked out.</li>
 * </ul>
 * Texts of the old chat are stored as plain text: whoever runs the server can read them (documented in SOCIAL.md).
 */
final class FileStore implements Persistence {
    private final Path dir;
    private final Path messagesDir;
    // the content of accounts.json; this and the files of messages are guarded by "this"
    private final Map<String, Long> settings = new HashMap<>();
    private final List<Sanction> sanctions = new ArrayList<>();
    private final Map<String, Deletion> deletions = new HashMap<>();
    private final Map<String, Map<String, Long>> names = new HashMap<>();
    private long nextSanction = 1;
    private final List<Report> reports = new ArrayList<>();
    /** There is a name or a report accounts.json does not have yet. */
    private boolean unwritten;
    /** Accounts to delete with the next write. */
    private final Set<String> deleted = new HashSet<>();
    /** What keyrings.json and packages.json hold; only replaced once it is written. */
    private Map<String, Keyring> keyrings = Map.of();
    private List<KeyPackage> packages = List.of();

    /** Written as chats.json; the queue holds what the next write adds to it. */
    private final Map<String, ChatGroup> groups = new HashMap<>();
    private final Map<String, Circle> circles = new HashMap<>();
    private final TreeMap<Long, ChatEntry> entries = new TreeMap<>();
    /** Device to the numbers of the entries it does not have yet. */
    private final Map<String, TreeSet<Long>> deliveries = new HashMap<>();
    private long lastEntry;
    private List<Runnable> chatQueue = new ArrayList<>();
    private boolean chatsUnwritten;
    /** Written as files.json. */
    private final Map<String, StoredFile> files = new LinkedHashMap<>();
    private boolean filesUnwritten;

    /** @param issued when it was given to somebody; then only the hash is left and {@code data} is null */
    private record KeyPackage(String device, String hash, String data, boolean lastResort, long created, long issued) {
        boolean free(String device, long since) {
            return !lastResort && data != null && created > since && this.device.equals(device);
        }
    }

    FileStore(Path dir) throws IOException {
        this.dir = dir;
        this.messagesDir = dir.resolve("messages");
        Files.createDirectories(messagesDir);
        readAccounts();
        readKeys();
        readChats();
        readFiles();
    }

    // ------------------------------------------------------------------ files.json, keys.json

    private void readFiles() throws IOException {
        Path f = dir.resolve("files.json");
        if (Files.isRegularFile(f)) {
            for (JsonObject x : Js.list(Js.object(Files.readString(f, StandardCharsets.UTF_8)), "files", x -> x)) {
                String id = Js.str(x, "id", "");
                files.put(id, new StoredFile(id, Js.str(x, "owner", null), Js.num(x, "size", 0), chatBytes(x, "hash"),
                        Js.num(x, "created", 0), Js.num(x, "expires", 0), Js.bool(x, "held", false)));
            }
        }
    }

    private void writeFiles() throws IOException {
        writeAtomically(dir.resolve("files.json"), Js.obj().put("files", Js.array(List.copyOf(files.values()), f -> Js.obj().put("id", f.id())
                .put("owner", f.owner()).put("size", f.size()).put("hash", KeyFormat.text(f.hash())).put("created", f.created())
                .put("expires", f.expires()).put("held", f.held()).json())).toString());
        filesUnwritten = false;
    }

    @Override
    public synchronized List<StoredFile> files() {
        return List.copyOf(files.values());
    }

    @Override
    public synchronized void saveFile(StoredFile f) {
        files.put(f.id(), f);
        filesUnwritten = true;
    }

    @Override
    public synchronized void forgetFile(String id) {
        files.remove(id);
        filesUnwritten = true;
    }

    @Override
    public synchronized byte[] serverKey(String name) throws IOException {
        Path f = dir.resolve("server-keys.json");
        JsonObject all = Files.isRegularFile(f) ? Js.object(Files.readString(f, StandardCharsets.UTF_8)) : new JsonObject();
        if (!all.has(name)) {
            all.addProperty(name, KeyFormat.text(Hub.random(32)));
            writeAtomically(f, all.toString());
        }
        return KeyFormat.bytes(Js.str(all, name, null), 32, 32);
    }

    // ------------------------------------------------------------------ chats.json

    private void readChats() throws IOException {
        Path f = dir.resolve("chats.json");
        if (!Files.isRegularFile(f)) {
            return;
        }
        JsonObject o = Js.object(Files.readString(f, StandardCharsets.UTF_8));
        lastEntry = Js.num(o, "last", 0);
        for (JsonObject g : Js.list(o, "groups", x -> x)) {
            Map<String, Boolean> members = new LinkedHashMap<>();
            JsonObject m = Js.obj(g, "members");
            m.keySet().forEach(device -> members.put(device, Js.bool(m, device, false)));
            groups.put(Js.str(g, "conv", ""), new ChatGroup(chatBytes(g, "id"), Js.num(g, "epoch", 1), members));
        }
        for (JsonObject c : Js.list(o, "circles", x -> x)) {
            circles.put(Js.str(c, "id", ""), circle(c));
        }
        for (JsonObject e : Js.list(o, "entries", x -> x)) {
            long n = Js.num(e, "n", 0);
            entries.put(n, new ChatEntry(n, Js.str(e, "conv", ""), Js.str(e, "sender", ""), chatBytes(e, "group"), Js.num(e, "epoch", 0),
                    Js.str(e, "kind", ""), chatBytes(e, "id"), Js.num(e, "at", 0), chatBytes(e, "data"), chatBytes(e, "proof")));
            e.getAsJsonArray("to").forEach(d -> deliveries.computeIfAbsent(d.getAsString(), k -> new TreeSet<>()).add(n));
        }
    }

    private static byte[] chatBytes(JsonObject o, String key) {
        return KeyFormat.bytes(Js.str(o, key, null), 1, ChatService.GROUP_HANDSHAKE_MAX);
    }

    private static Circle circle(JsonObject o) {
        Circle.Draft d = new Circle.Draft(Js.str(o, "owner", null), Js.num(o, "created", 0));
        Js.list(o, "roles", x -> x).forEach(r -> d.roles.put((int) Js.num(r, "role", 0), (int) Js.num(r, "rights", 0)));
        Js.list(o, "members", x -> x).forEach(m -> d.members.put(Js.str(m, "uuid", ""), new Circle.Member((int) Js.num(m, "role", 0),
                Js.num(m, "joined", 0), Js.str(m, "link", null), chatBytes(m, "proof"))));
        Js.list(o, "invites", x -> x).forEach(i -> d.invites.put(Js.str(i, "uuid", ""),
                new Circle.Invite(Js.str(i, "by", null), (int) Js.num(i, "role", 0), Js.num(i, "until", 0))));
        Js.list(o, "links", x -> x).forEach(l -> d.links.put(Js.str(l, "id", ""), new Circle.Link(Js.str(l, "by", null),
                chatBytes(l, "data"), (int) Js.num(l, "uses", 0), (int) Js.num(l, "used", 0), Js.num(l, "until", 0))));
        return d.done();
    }

    private static JsonObject json(String id, Circle c) {
        return Js.obj().put("id", id).put("owner", c.owner()).put("created", c.created())
                .put("roles", Js.array(List.copyOf(c.roles().entrySet()), r -> Js.obj().put("role", r.getKey()).put("rights", r.getValue())
                        .json()))
                .put("members", Js.array(List.copyOf(c.members().entrySet()), m -> Js.obj().put("uuid", m.getKey())
                        .put("role", m.getValue().role()).put("joined", m.getValue().joined()).put("link", m.getValue().link())
                        .put("proof", m.getValue().proof() == null ? null : KeyFormat.text(m.getValue().proof())).json()))
                .put("invites", Js.array(List.copyOf(c.invites().entrySet()), i -> Js.obj().put("uuid", i.getKey())
                        .put("by", i.getValue().by()).put("role", i.getValue().role()).put("until", i.getValue().until()).json()))
                .put("links", Js.array(List.copyOf(c.links().entrySet()), l -> Js.obj().put("id", l.getKey()).put("by", l.getValue().by())
                        .put("data", KeyFormat.text(l.getValue().data())).put("uses", l.getValue().uses()).put("used", l.getValue().used())
                        .put("until", l.getValue().until()).json())).json();
    }

    private void writeChats() throws IOException {
        Map<Long, List<String>> to = new HashMap<>();
        deliveries.forEach((device, l) -> l.forEach(n -> to.computeIfAbsent(n, k -> new ArrayList<>()).add(device)));
        writeAtomically(dir.resolve("chats.json"), Js.obj().put("last", lastEntry)
                .put("groups", Js.array(List.copyOf(groups.entrySet()), g -> {
                    Js.Obj members = Js.obj();
                    g.getValue().members().forEach((device, on) -> members.put(device, on.booleanValue()));
                    return Js.obj().put("conv", g.getKey()).put("id", KeyFormat.text(g.getValue().id())).put("epoch", g.getValue().epoch())
                            .put("members", members.json()).json();
                })).put("circles", Js.array(List.copyOf(circles.entrySet()), c -> json(c.getKey(), c.getValue()))).put("entries", Js.array(List.copyOf(entries.values()), e -> Js.obj().put("n", e.n()).put("conv", e.conv())
                        .put("sender", e.sender()).put("group", KeyFormat.text(e.group())).put("epoch", e.epoch()).put("kind", e.kind())
                        .put("id", KeyFormat.text(e.id())).put("at", e.at()).put("data", KeyFormat.text(e.data()))
                        .put("proof", e.proof() == null ? null : KeyFormat.text(e.proof()))
                        .put("to", Js.array(to.getOrDefault(e.n(), List.of()), Js::prim)).json())).toString());
    }

    /** Takes what was queued so far; the caller writes it later. */
    private Write chatWrite() {
        List<Runnable> queued = chatQueue;
        chatQueue = new ArrayList<>();
        return () -> {
            synchronized (this) {
                if (!queued.isEmpty()) {
                    chatsUnwritten = true;
                    queued.forEach(Runnable::run);
                    queued.clear(); // done, also if the file cannot be written: the next write has all of it
                    Set<Long> needed = new HashSet<>();
                    deliveries.values().forEach(needed::addAll);
                    entries.keySet().retainAll(needed);
                }
                if (chatsUnwritten) {
                    writeChats();
                    chatsUnwritten = false;
                }
                if (filesUnwritten) {
                    writeFiles();
                }
            }
            return Set.of();
        };
    }

    @Override
    public synchronized Chats chats() {
        return new Chats(Map.copyOf(groups), Map.copyOf(circles), lastEntry);
    }

    @Override
    public synchronized void saveCircle(String id, Circle c) {
        chatQueue.add(() -> {
            if (c != null) {
                circles.put(id, c);
                return;
            }
            String conv = Conv.group(id);
            circles.remove(id);
            groups.remove(conv);
            deliveries.values().forEach(l -> l.removeIf(n -> entries.get(n).conv().equals(conv)));
        });
    }

    @Override
    public synchronized void saveGroup(String conv, ChatGroup g) {
        chatQueue.add(() -> groups.put(conv, g));
    }

    @Override
    public synchronized void addEntry(ChatEntry e, Collection<String> devices) {
        List<String> to = List.copyOf(devices);
        chatQueue.add(() -> {
            entries.put(e.n(), e);
            lastEntry = Math.max(lastEntry, e.n());
            to.forEach(d -> deliveries.computeIfAbsent(d, k -> new TreeSet<>()).add(e.n()));
        });
    }

    @Override
    public synchronized void ackEntries(String device, long n) {
        chatQueue.add(() -> deliveries.getOrDefault(device, new TreeSet<>()).headSet(n, true).clear());
    }

    @Override
    public synchronized void dropEntries(String conv, String device, long n) {
        chatQueue.add(() -> deliveries.getOrDefault(device, new TreeSet<>())
                .removeIf(x -> x <= n && entries.get(x).conv().equals(conv)));
    }

    @Override
    public synchronized Page entries(String device, long n, int max, int bytes) {
        List<ChatEntry> l = new ArrayList<>();
        long size = 0;
        for (long x : deliveries.getOrDefault(device, new TreeSet<>()).tailSet(n, false)) {
            ChatEntry e = entries.get(x);
            size += e.data().length;
            if (l.size() >= max || !l.isEmpty() && size > bytes) {
                return new Page(l, true);
            }
            l.add(e);
        }
        return new Page(l, false);
    }

    @Override
    public synchronized List<Late> late(long time, int max) {
        List<Late> l = new ArrayList<>();
        deliveries.forEach((device, waiting) -> {
            Map<String, List<ChatEntry>> convs = new HashMap<>();
            waiting.forEach(n -> convs.computeIfAbsent(entries.get(n).conv(), k -> new ArrayList<>()).add(entries.get(n)));
            convs.forEach((conv, es) -> {
                if (es.size() > max || es.get(0).at() < time) {
                    l.add(new Late(conv, device));
                }
            });
        });
        return l;
    }

    // ------------------------------------------------------------------ keyrings.json, packages.json

    private void readKeys() throws IOException {
        Path f = dir.resolve("keyrings.json");
        if (Files.isRegularFile(f)) {
            JsonObject o = Js.object(Files.readString(f, StandardCharsets.UTF_8));
            Map<String, Keyring> m = new HashMap<>();
            o.keySet().forEach(uuid -> m.put(uuid, Keyring.read(Js.obj(o, uuid))));
            keyrings = m;
        }
        f = dir.resolve("packages.json");
        if (Files.isRegularFile(f)) {
            JsonObject o = Js.object(Files.readString(f, StandardCharsets.UTF_8));
            packages = Js.list(o, "packages", p -> new KeyPackage(Js.str(p, "device", ""), Js.str(p, "hash", ""),
                     Js.str(p, "data", null), Js.bool(p, "lastResort", false), Js.num(p, "created", 0), Js.num(p, "issued", 0)));
        }
    }

    private void writeKeyrings(Map<String, Keyring> m) throws IOException {
        Js.Obj o = Js.obj();
        m.forEach((uuid, k) -> o.put(uuid, k.json()));
        writeAtomically(dir.resolve("keyrings.json"), o.toString());
        keyrings = m;
    }

    private void writePackages(List<KeyPackage> l) throws IOException {
        writeAtomically(dir.resolve("packages.json"), Js.obj().put("packages", Js.array(l, p -> Js.obj().put("device", p.device)
                .put("hash", p.hash).put("data", p.data).put("lastResort", p.lastResort).put("created", p.created).put("issued", p.issued).json())).toString());
        packages = l;
    }

    /** Without the packages of these devices. */
    private void dropPackages(Set<String> devices) throws IOException {
        List<KeyPackage> left = packages.stream().filter(p -> !devices.contains(p.device)).toList();
        if (left.size() < packages.size()) {
            writePackages(left);
        }
    }

    @Override
    public synchronized Map<String, Keyring> keyrings() {
        return Map.copyOf(keyrings);
    }

    @Override
    public synchronized Keyring keyring(String uuid) {
        return keyrings.getOrDefault(uuid, Keyring.NONE);
    }

    @Override
    public synchronized void saveKeyring(String uuid, Keyring before, Keyring after) throws IOException {
        Keyring stored = keyring(uuid);
        if (!names.containsKey(uuid) || (stored.identity() == null) != (before.identity() == null) || stored.identity() != null
                && !Arrays.equals(stored.identity().signed(), before.identity().signed())) {
            throw new IOException("The stored account or identity is another one");
        }
        Set<String> gone = new HashSet<>();
        after.devices().values().stream().filter(d -> !d.active()).forEach(d -> gone.add(d.id()));
        dropPackages(gone); // first: a crash in between only costs packages, which the device then makes again
        Map<String, Keyring> m = new HashMap<>(keyrings);
        m.put(uuid, after);
        writeKeyrings(m);
    }

    @Override
    public synchronized int publish(String device, List<byte[]> fresh, byte[] lastResort, long replace, long now, long since)
            throws IOException {
        List<KeyPackage> l = new ArrayList<>(packages);
        Set<String> hashes = new HashSet<>();
        l.forEach(p -> hashes.add(p.hash));
        for (byte[] p : fresh) {
            add(l, hashes, device, p, false, now);
        }
        if (lastResort != null) {
            String hash = KeyFormat.text(KeyFormat.sha256(lastResort));
            if (l.stream().noneMatch(p -> p.lastResort && p.device.equals(device) && (p.hash.equals(hash) || p.created >= replace))) {
                l.removeIf(p -> p.lastResort && p.device.equals(device));
                add(l, hashes, device, lastResort, true, now);
            }
        }
        dropOldest(l, p -> p.free(device, 0), PACKAGES);
        dropOldest(l, p -> p.data == null && p.device.equals(device), ISSUED);
        writePackages(l);
        return count(device, since);
    }

    private static void add(List<KeyPackage> l, Set<String> hashes, String device, byte[] p, boolean lastResort, long now) {
        String hash = KeyFormat.text(KeyFormat.sha256(p));
        if (!hashes.add(hash)) {
            throw new Hub.Refusal("keys.invalid");
        }
        l.add(new KeyPackage(device, hash, KeyFormat.text(p), lastResort, now, 0));
    }

    private static void dropOldest(List<KeyPackage> l, Predicate<KeyPackage> which, int keep) {
        long[] over = {l.stream().filter(which).count() - keep};
        l.removeIf(p -> over[0] > 0 && which.test(p) && over[0]-- > 0);
    }

    private int count(String device, long since) {
        return (int) packages.stream().filter(p -> p.free(device, since)).count();
    }

    @Override
    public synchronized Set<String> supplied(Collection<String> devices, long since) {
        Set<String> s = new HashSet<>(devices);
        s.retainAll(packages.stream().filter(p -> p.data != null && p.created > since).map(KeyPackage::device).toList());
        return s;
    }

    @Override
    public synchronized List<Issued> claim(Collection<String> devices, int perDay, long now, long since) throws IOException {
        List<KeyPackage> l = new ArrayList<>(packages);
        Map<String, KeyPackage> taken = new LinkedHashMap<>();
        for (String device : devices) {
            boolean enough = l.stream().filter(x -> x.device.equals(device) && x.issued > now - DeviceService.DAY).count() >= perDay;
            KeyPackage p = enough ? null : l.stream().filter(x -> x.free(device, since)).findFirst().orElse(null);
            if (p != null) {
                l.set(l.indexOf(p), new KeyPackage(device, p.hash, null, false, p.created, now));
            } else {
                p = l.stream().filter(x -> x.lastResort && x.device.equals(device) && x.created > since).findFirst().orElse(null);
            }
            taken.put(device, p);
        }
        writePackages(l); // before anybody gets one
        List<Issued> out = new ArrayList<>();
        taken.forEach((device, p) -> out.add(new Issued(device, p == null ? null : KeyFormat.bytes(p.data, 1, DeviceList.MAX_BYTES),
                p == null || p.lastResort, count(device, since))));
        return out;
    }

    @Override
    public synchronized Map<String, Integer> packages(Collection<String> devices, long since) {
        Map<String, Integer> n = new HashMap<>();
        devices.forEach(d -> n.put(d, count(d, since)));
        return n;
    }

    @Override
    public synchronized void forgetPackages(long time) throws IOException {
        List<KeyPackage> left = packages.stream().filter(p -> p.created > time).toList();
        if (left.size() < packages.size()) {
            writePackages(left);
        }
    }

    // ------------------------------------------------------------------ accounts.json

    private void readAccounts() throws IOException {
        Path f = dir.resolve("accounts.json");
        if (!Files.isRegularFile(f)) {
            return;
        }
        JsonObject o = Js.object(Files.readString(f, StandardCharsets.UTF_8));
        longs(Js.obj(o, "settings"), settings);
        nextSanction = Js.num(o, "nextSanction", 1);
        sanctions.addAll(Js.list(o, "sanctions", s -> new Sanction(Js.num(s, "id", 0), Js.str(s, "uuid", ""), Js.str(s, "kind", ""),
                Js.str(s, "reason", ""), Js.str(s, "by", null), Js.num(s, "issued", 0), Js.num(s, "expires", 0),
                Js.num(s, "lifted", 0), Js.str(s, "liftedBy", null))));
        reports.addAll(Js.list(o, "reports", r -> new Report(Js.num(r, "id", 0), Js.str(r, "reporter", null), Js.str(r, "target", ""),
                Js.str(r, "reason", ""), Js.str(r, "text", ""), Js.num(r, "created", 0), Js.num(r, "closed", 0),
                Js.str(r, "closedBy", null),
                Js.str(r, "note", ""), Said.read(r))));
        for (JsonObject x : Js.list(o, "deletions", x -> x)) {
            deletions.put(Js.str(x, "uuid", ""), new Deletion(Js.num(x, "requested", 0), Js.num(x, "due", 0)));
        }
        JsonObject n = Js.obj(o, "names");
        if (n != null) {
            n.keySet().forEach(uuid -> longs(Js.obj(n, uuid), names.computeIfAbsent(uuid, k -> new LinkedHashMap<>())));
        }
    }

    private static void longs(JsonObject from, Map<String, Long> into) {
        if (from != null) {
            from.keySet().forEach(k -> into.put(k, Js.num(from, k, 0)));
        }
    }

    private static JsonObject longs(Map<String, Long> m) {
        Js.Obj o = Js.obj();
        m.forEach((k, v) -> o.put(k, v.longValue()));
        return o.json();
    }

    private void writeAccounts() throws IOException {
        Js.Obj n = Js.obj();
        names.forEach((uuid, m) -> n.put(uuid, longs(m)));
        writeAtomically(dir.resolve("accounts.json"), Js.obj().put("settings", longs(settings)).put("nextSanction", nextSanction)
                .put("sanctions", Js.array(sanctions, s -> Js.obj().put("id", s.id()).put("uuid", s.uuid()).put("kind", s.kind())
                        .put("reason", s.reason()).put("by", s.by()).put("issued", s.issued()).put("expires", s.expires())
                        .put("lifted", s.lifted()).put("liftedBy", s.liftedBy()).json()))
                .put("reports", Js.array(reports, r -> Js.obj().put("id", r.id()).put("reporter", r.reporter()).put("target", r.target())
                        .put("reason", r.reason()).put("text", r.text()).put("created", r.created()).put("closed", r.closed())
                        .put("closedBy", r.closedBy()).put("note", r.note()).put("messages", Said.json(r.messages())).json()))
                .put("deletions", Js.array(List.copyOf(deletions.entrySet()), e -> Js.obj().put("uuid", e.getKey())
                        .put("requested", e.getValue().requested()).put("due", e.getValue().due()).json()))
                .put("names", n.json()).toString());
        unwritten = false;
    }

    @Override
    public synchronized Accounts accounts() throws IOException {
        long now = System.currentTimeMillis();
        return new Accounts(values("ranks.json"), values("banned.json").keySet(), sanctions.stream().filter(s -> s.inForce(now)).toList(),
                Map.copyOf(deletions), Map.copyOf(settings), PERMISSIONS);
    }

    @Override
    public synchronized void saveSetting(String key, Long value, String by) throws IOException {
        if (value == null) {
            settings.remove(key);
        } else {
            settings.put(key, value);
        }
        writeAccounts();
    }

    @Override
    public synchronized Sanction addSanction(Sanction s) throws IOException {
        Sanction added = new Sanction(nextSanction++, s.uuid(), s.kind(), s.reason(), s.by(), s.issued(), s.expires(), 0, null);
        sanctions.add(added);
        writeAccounts();
        return added;
    }

    @Override
    public synchronized boolean liftSanction(long id, String by, long at) throws IOException {
        for (int i = 0; i < sanctions.size(); i++) {
            Sanction s = sanctions.get(i);
            if (s.id() == id && s.inForce(at)) {
                sanctions.set(i, new Sanction(id, s.uuid(), s.kind(), s.reason(), s.by(), s.issued(), s.expires(), at, by));
                writeAccounts();
                return true;
            }
        }
        return false;
    }

    @Override
    public synchronized List<Sanction> sanctions(String uuid) {
        return sanctions.stream().filter(s -> s.uuid().equals(uuid)).sorted(Comparator.comparingLong(Sanction::id).reversed()).toList();
    }

    @Override
    public synchronized void addDeletion(String uuid, Deletion d) throws IOException {
        deletions.putIfAbsent(uuid, d);
        writeAccounts();
    }

    @Override
    public synchronized void removeDeletion(String uuid) throws IOException {
        deletions.remove(uuid);
        writeAccounts();
    }

    @Override
    public synchronized void addReport(Report r) {
        reports.add(r);
        unwritten = true;
    }

    @Override
    public synchronized List<Report> reports(boolean open, long before, int max) {
        return reports.stream().filter(r -> r.open() == open && r.id() < before)
                .sorted(Comparator.comparingLong(Report::id).reversed()).limit(max).toList();
    }

    @Override
    public synchronized Report closeReport(long id, String by, String note, long at) throws IOException {
        for (int i = 0; i < reports.size(); i++) {
            Report r = reports.get(i);
            if (r.id() == id && r.open()) {
                Report closed = new Report(id, r.reporter(), r.target(), r.reason(), r.text(), r.created(), at, by, note, r.messages());
                reports.set(i, closed);
                try {
                    writeAccounts();
                } catch (IOException e) {
                    reports.set(i, r);
                    throw e;
                }
                return closed;
            }
        }
        return null;
    }

    @Override
    public synchronized void forgetAudits(long logins, long others) throws IOException {
        Path f = dir.resolve("audit.jsonl");
        StringBuilder kept = new StringBuilder();
        boolean[] gone = new boolean[1];
        each(f, o -> {
            if (Js.num(o, "at", 0) < (Js.str(o, "action", "").equals("login") ? Math.max(logins, others) : others)) {
                gone[0] = true;
            } else {
                kept.append(o).append('\n');
            }
        });
        if (gone[0]) {
            writeAtomically(f, kept.toString());
        }
    }

    @Override
    public synchronized void forgetReports(long time) throws IOException {
        if (reports.removeIf(r -> !r.open() && r.closed() < time)) {
            writeAccounts();
        }
    }

    @Override
    public synchronized void deleteAccount(String uuid) {
        deleted.add(uuid);
    }

    /** Every step can be repeated, and the job goes last: a crash in between starts it again. */
    private void delete(Set<String> uuids) throws IOException {
        if (uuids.isEmpty()) {
            return;
        }
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(messagesDir, "*.jsonl")) {
            for (Path p : ds) {
                String conv = fileToConv(p.getFileName().toString());
                if (conv != null && uuids.stream().anyMatch(u -> Conv.involves(conv, u))) {
                    Files.delete(p);
                } else {
                    filter(p, o -> !uuids.contains(Js.str(o, "sender", "")));
                }
            }
        }
        filter(dir.resolve("audit.jsonl"), o -> {
            for (String who : List.of("actor", "target")) {
                if (uuids.contains(Js.str(o, who, ""))) {
                    o.remove(who);
                    if (who.equals("actor") && Js.str(o, "action", "").equals("login")) {
                        o.remove("detail"); // can be the name
                    }
                }
            }
            return true;
        });
        long now = System.currentTimeMillis();
        sanctions.removeIf(s -> uuids.contains(s.uuid()) && (s.kind().equals("warning") || !s.inForce(now)));
        sanctions.replaceAll(s -> new Sanction(s.id(), s.uuid(), s.kind(), s.reason(), uuids.contains(s.by()) ? null : s.by(), s.issued(),
                s.expires(), s.lifted(), uuids.contains(s.liftedBy()) ? null : s.liftedBy()));
        reports.removeIf(r -> uuids.contains(r.target()) || uuids.contains(r.reporter()) && !r.open());
        reports.replaceAll(r -> new Report(r.id(), uuids.contains(r.reporter()) ? null : r.reporter(), r.target(), r.reason(), r.text(),
                r.created(), r.closed(), uuids.contains(r.closedBy()) ? null : r.closedBy(), r.note(), r.messages()));
        Map<String, Keyring> rings = new HashMap<>(keyrings);
        Set<String> devices = new HashSet<>();
        uuids.forEach(u -> devices.addAll(keyring(u).devices().keySet()));
        dropPackages(devices);
        if (rings.keySet().removeAll(uuids)) {
            writeKeyrings(rings);
        }
        Predicate<String> theirs = conv -> uuids.stream().anyMatch(u -> Conv.involves(conv, u));
        if (groups.keySet().removeIf(theirs) | entries.values().removeIf(e -> theirs.test(e.conv()))) {
            deliveries.keySet().removeAll(devices);
            deliveries.values().forEach(l -> l.retainAll(entries.keySet()));
            writeChats();
        }
        names.keySet().removeAll(uuids);
        deletions.keySet().removeAll(uuids);
        writeAccounts();
    }

    /** Rewrites a file of JSON lines with those {@code keep} wants, as it leaves them. */
    private static void filter(Path f, Predicate<JsonObject> keep) throws IOException {
        if (!Files.isRegularFile(f)) {
            return;
        }
        StringBuilder b = new StringBuilder();
        for (String line : Files.readAllLines(f, StandardCharsets.UTF_8)) {
            try {
                JsonObject o = Js.object(line);
                if (keep.test(o)) {
                    b.append(o).append('\n');
                }
            } catch (RuntimeException ignored) {
                // a torn last line after a crash
            }
        }
        writeAtomically(f, b.toString());
    }

    @Override
    public synchronized Stored stored(String uuid) throws IOException {
        List<ChatMessage> messages = new ArrayList<>();
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(messagesDir, "*.jsonl")) {
            for (Path p : ds) {
                each(p, o -> {
                    ChatMessage m = ChatMessage.read(o);
                    if (m != null && m.sender.equals(uuid)) {
                        messages.add(m);
                    }
                });
            }
        }
        messages.sort(Comparator.comparingLong(m -> m.id));
        List<Audit> audits = new ArrayList<>();
        each(dir.resolve("audit.jsonl"), o -> {
            if (uuid.equals(Js.str(o, "actor", null))) {
                audits.add(new Audit(Js.num(o, "at", 0), Js.str(o, "action", ""), Js.str(o, "target", null), Js.str(o, "detail", null)));
            }
        });
        return new Stored(new LinkedHashMap<>(names.getOrDefault(uuid, Map.of())), messages, audits,
                reports.stream().filter(r -> uuid.equals(r.reporter())).toList(), entriesOf(keyring(uuid).devices().keySet()));
    }

    private List<ChatEntry> entriesOf(Set<String> devices) {
        Set<Long> waiting = new HashSet<>();
        devices.forEach(d -> waiting.addAll(deliveries.getOrDefault(d, new TreeSet<>())));
        return entries.values().stream().filter(e -> devices.contains(e.sender()) || waiting.contains(e.n())).toList();
    }

    private static void each(Path f, Consumer<JsonObject> then) throws IOException {
        if (Files.isRegularFile(f)) {
            for (String line : Files.readAllLines(f, StandardCharsets.UTF_8)) {
                try {
                    then.accept(Js.object(line));
                } catch (RuntimeException ignored) {
                    // a torn last line after a crash
                }
            }
        }
    }

    @Override
    public synchronized void audit(String actor, String action, String target, String detail) {
        try {
            append(dir.resolve("audit.jsonl"), Js.obj().put("at", System.currentTimeMillis()).put("actor", actor).put("action", action)
                    .put("target", target).put("detail", detail).toString());
        } catch (IOException e) {
            Log.warn("Writing the protocol failed: " + e);
        }
    }

    // ------------------------------------------------------------------ state.json, messages/

    /** A flat JSON object with text values; empty if there is no such file. */
    private Map<String, String> values(String name) throws IOException {
        Path f = dir.resolve(name);
        Map<String, String> m = new HashMap<>();
        if (Files.isRegularFile(f)) {
            try {
                Js.object(Files.readString(f, StandardCharsets.UTF_8)).entrySet().forEach(e -> m.put(e.getKey(), e.getValue().getAsString()));
            } catch (RuntimeException e) {
                throw new IOException(name + ": " + e.getMessage(), e);
            }
        }
        return m;
    }

    @Override
    public synchronized State load() throws IOException {
        Path f = dir.resolve("state.json");
        State s = Files.isRegularFile(f) ? State.read(Js.object(Files.readString(f, StandardCharsets.UTF_8))) : new State();
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(messagesDir, "*.jsonl")) {
            for (Path p : ds) {
                String conv = fileToConv(p.getFileName().toString());
                if (conv == null) {
                    continue;
                }
                List<String> lines = Files.readAllLines(p, StandardCharsets.UTF_8);
                ArrayDeque<ChatMessage> q = new ArrayDeque<>();
                for (String line : lines) {
                    try {
                        ChatMessage m = ChatMessage.read(Js.object(line));
                        if (m != null && m.conv.equals(conv)) {
                            q.addLast(m);
                            s.nextMessageId = Math.max(s.nextMessageId, m.id + 1);
                            if (q.size() > Rules.HISTORY_KEPT) {
                                q.removeFirst();
                            }
                        }
                    } catch (RuntimeException ignored) {
                        // a torn last line after a crash
                    }
                }
                if (!q.isEmpty()) {
                    s.messages.put(conv, q);
                }
                if (lines.size() > Rules.HISTORY_KEPT + Rules.HISTORY_KEPT / 2) {
                    rewrite(conv, q);
                }
            }
        }
        long day = System.currentTimeMillis() - ReportService.DAY;
        for (Report r : reports) {
            if (r.open() || r.created() > day) {
                s.reports.put(r.id(), r);
            }
            s.nextReportId = Math.max(s.nextReportId, r.id() + 1);
        }
        s.settle();
        return s;
    }

    @Override
    public synchronized Write prepare(State s) {
        s.takeChanged(); // always written as a whole
        String json = s.json().toString();
        for (State.User u : s.users.values()) {
            unwritten |= names.computeIfAbsent(u.uuid, k -> new LinkedHashMap<>()).putIfAbsent(u.name, System.currentTimeMillis()) == null;
        }
        Set<String> gone = new HashSet<>(deleted);
        Write chats = chatWrite();
        return () -> {
            synchronized (this) {
                chats.run(); // first: after a failure of the others nothing of it is lost
                writeAtomically(dir.resolve("state.json"), json);
                delete(gone);
                deleted.removeAll(gone);
                if (unwritten) { // still so after a failure
                    writeAccounts();
                }
            }
            return Set.of();
        };
    }

    /** Messages of the old chat are written at once. */
    @Override
    public synchronized Write prepareMessages(long nextMessageId) {
        return chatWrite();
    }

    @Override
    public synchronized void append(ChatMessage m, String nonce) throws IOException {
        append(file(m.conv), m.json().toString());
    }

    private static void append(Path f, String line) throws IOException {
        try (BufferedWriter w = Files.newBufferedWriter(f, StandardCharsets.UTF_8, StandardOpenOption.CREATE,
                StandardOpenOption.APPEND, StandardOpenOption.WRITE)) {
            w.write(line);
            w.write('\n');
        }
    }

    @Override
    public synchronized void update(ChatMessage m, Collection<ChatMessage> conversation) throws IOException {
        rewrite(m.conv, new ArrayDeque<>(conversation));
    }

    @Override
    public synchronized void deleteConversation(String conv) throws IOException {
        Files.deleteIfExists(file(conv));
    }

    private void rewrite(String conv, ArrayDeque<ChatMessage> q) throws IOException {
        StringBuilder b = new StringBuilder();
        for (ChatMessage m : q) {
            b.append(m.json()).append('\n');
        }
        writeAtomically(file(conv), b.toString());
    }

    private Path file(String conv) {
        return messagesDir.resolve(conv.replace(':', '_') + ".jsonl");
    }

    private static String fileToConv(String name) {
        String base = name.substring(0, name.length() - ".jsonl".length());
        if (base.startsWith("dm_") && base.length() == 3 + 32 + 1 + 32) {
            return "dm:" + base.substring(3, 35) + ":" + base.substring(36);
        }
        if (base.startsWith("g_") && base.substring(2).matches("[a-z0-9]{1,24}")) {
            return "g:" + base.substring(2);
        }
        return null;
    }

    private static void writeAtomically(Path target, String content) throws IOException {
        Path tmp = target.resolveSibling(target.getFileName() + ".tmp");
        Files.writeString(tmp, content, StandardCharsets.UTF_8);
        try {
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }
}
