package dev.lumora.core.addon;

import dev.lumora.api.Version;
import dev.lumora.api.VersionRange;
import dev.lumora.api.addon.AddonDescriptor;
import dev.lumora.api.notify.Notification;
import dev.lumora.core.addon.AddonStore.State;
import dev.lumora.core.addon.StoreFailure.Kind;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.ZipFile;

import static dev.lumora.core.addon.StoreFixture.entry;
import static dev.lumora.core.addon.StoreFixture.install;
import static dev.lumora.core.addon.StoreFixture.item;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AddonStoreTest {
    private static final String NONE = "{}";

    @TempDir
    Path root;
    private StoreFixture f;

    @BeforeEach
    void start() throws IOException {
        f = new StoreFixture(root);
    }

    @AfterEach
    void stop() {
        f.close();
    }

    private List<String> jars() throws IOException {
        if (!Files.isDirectory(f.addons)) {
            return List.of();
        }
        try (Stream<Path> s = Files.list(f.addons)) {
            return s.map(p -> p.getFileName().toString()).sorted().toList();
        }
    }

    private List<String> titles() {
        return f.notes.stream().map(Notification::title).toList();
    }

    private static void await(BooleanSupplier done) {
        long end = System.nanoTime() + 20_000_000_000L;
        while (!done.getAsBoolean()) {
            assertTrue(System.nanoTime() < end, "nothing happens");
            StoreFixture.pause();
        }
    }

    /** Installing must fail this way, leave nothing in the addon folder and no download behind. */
    private void rejected(String id, Kind kind) throws IOException {
        AddonStore s = f.checked();
        AddonStore.Item i = install(s, id);
        assertNotNull(i.failure(), "installed anyway: " + jars());
        assertEquals(kind, i.failure().kind());
        assertEquals(State.AVAILABLE, i.state());
        assertEquals(List.of(), jars());
        try (Stream<Path> left = Files.isDirectory(f.dir.resolve("downloads")) ? Files.list(f.dir.resolve("downloads")) : Stream.empty()) {
            assertEquals(0, left.count(), "download deleted");
        }
    }

    // --- the list

    @Test
    void unknownFieldsAreIgnoredAndBrokenEntriesLeftOut() throws IOException {
        f.put("good", "1.0.0").put("good", "1.2.0");
        String good = f.list.substring(f.list.indexOf("[{") + 1, f.list.lastIndexOf("]"));
        String json = "{\"addons\":[7,null,{},{\"id\":\"../evil\",\"versions\":[]},{\"id\":\"empty\",\"versions\":[]},"
                + "{\"id\":\"bad\",\"versions\":[{\"version\":\"../1\"},{\"version\":\"1.0.0\",\"size\":\"x\"},5]},"
                + good + "," + good + ",{\"id\":\"nested\",\"versions\":{}}]}";
        StoreCatalog c = StoreCatalog.parse(json);
        assertEquals(List.of("good"), c.addons().stream().map(StoreCatalog.Addon::id).toList());
        StoreCatalog.Addon a = c.find("good");
        assertEquals("1.2.0", a.newest().version().toString());
        assertEquals(2, a.releases().size());
        assertEquals(List.of("hud", "game", "from_the_future"), a.newest().permissions(), "also one this version does not know");
        assertThrows(IOException.class, () -> StoreCatalog.parse("<html>"));
        assertThrows(IOException.class, () -> StoreCatalog.parse("{\"addons\":3}"));
        assertThrows(IOException.class, () -> StoreCatalog.parse(""));
        assertEquals("Red text", StoreCatalog.clean("§§Red\u0007 text", 50).replace("§", "?"), "no colour codes from the server");
    }

    @Test
    void theNewestVersionThatRunsHereIsOffered() {
        f.put("multi", "1.0.0", "1.8.9").put("multi", "2.0.0", "26.x").put("multi", "3.0.0", "27.1");
        f.minecraft = "26.3";
        assertEquals("2.0.0", item(f.checked(), "multi").release().version().toString());
        f.minecraft = "1.8.9";
        assertEquals("1.0.0", item(f.checked(), "multi").release().version().toString());
        f.minecraft = "1.21";
        AddonStore.Item none = item(f.checked(), "multi");
        assertEquals(State.INCOMPATIBLE, none.state());
        assertEquals(StoreCatalog.Reason.TOO_OLD, none.unfit().reason(), "the newest version needs 27.1");
        assertTrue(new StoreTexts(f.platform::translations).reason(none.unfit(), "Multi").contains("27.1"));
    }

    @Test
    void anotherLumoraApiDoesNotRunHere() {
        assertEquals(StoreCatalog.Reason.LUMORA_TOO_OLD, unfit("1.999.0", NONE));
        assertEquals(StoreCatalog.Reason.LUMORA_TOO_OLD, unfit("2.0.0", NONE));
        assertEquals(StoreCatalog.Reason.OUTDATED, unfit("0.9.0", NONE));
        assertEquals(StoreCatalog.Reason.LUMORA_TOO_OLD, unfit("1.3.0", "{\"lumora\":\">=1.999.0\"}"));
        assertNull(unfit("1.3.0", "{\"lumora\":\">=1.0.0\"}"));
    }

    private StoreCatalog.Reason unfit(String api, String depends) {
        StoreFixture.Entry e = entry("xx", "1.0.0", "*", depends);
        e.api = api;
        f.put("xx", e);
        try {
            StoreCatalog.Unfit u = StoreCatalog.unfit(StoreCatalog.parse(f.list).find("xx").newest().descriptor(), "26.3");
            return u == null ? null : u.reason();
        } catch (IOException ex) {
            throw new IllegalStateException(ex);
        }
    }

    @Test
    void anUnchangedListIsNotSentAgainAndTheLastOneShowsWithoutConnection() {
        f.put("timer", "1.0.0");
        AddonStore s = f.checked();
        assertEquals("addons", f.requests.get(0));
        s.check();
        assertTrue(f.requests.get(1).startsWith("addons \""), "asks with the ETag: " + f.requests);
        assertFalse(s.snapshot().offline());
        assertEquals(1, s.snapshot().items().size());

        AddonStore restarted = f.checked();
        assertTrue(f.requests.get(2).startsWith("addons \""), "the ETag is kept on the disk");
        assertEquals(1, restarted.snapshot().items().size());

        f.listStatus = 302; // no redirects either
        f.put("more", "1.0.0");
        restarted.check();
        restarted.check();
        assertTrue(restarted.snapshot().offline());
        assertEquals(1, restarted.snapshot().items().size(), "the last list stays");
        assertFalse(f.requests.stream().anyMatch(r -> r.contains("elsewhere")));
        assertEquals(1, f.platform.logs.stream().filter(l -> l.contains("not reachable")).count(), "logged once");

        f.server.stop(0);
        AddonStore offline = f.checked();
        assertTrue(offline.snapshot().loaded() && offline.snapshot().offline());
        assertEquals(1, offline.snapshot().items().size(), "from the disk");
        assertEquals(Kind.OFFLINE, install(offline, "timer").failure().kind());
    }

    @Test
    void nothingAboutThePlayerIsSent() {
        f.put("timer", "1.0.0");
        install(f.checked(), "timer");
        for (String h : f.headers) {
            String name = h.substring(0, h.indexOf(':')).toLowerCase(java.util.Locale.ROOT);
            assertTrue(List.of("user-agent", "host", "connection", "upgrade", "http2-settings", "content-length").contains(name), h);
        }
        assertTrue(f.headers.contains("User-agent: Lumora-Client"), f.headers.toString());
    }

    @Test
    void onlyThisComputerCanReplaceTheStoreAddress() {
        assertEquals("http://127.0.0.1:8080/api/v1", StoreHttp.base("http://127.0.0.1:8080/api/v1/"));
        assertEquals("http://localhost:1/x", StoreHttp.base("http://localhost:1/x"));
        assertEquals("http://[::1]:1/x", StoreHttp.base("http://[::1]:1/x"));
        for (String bad : new String[]{null, "", "https://evil.example/api", "http://127.0.0.1.evil.example/", "http://10.0.0.1/",
                "http://127.0.0.1@evil.example/", "http://user@127.0.0.1/", "file:///C:/x", "not an address", "http://localhost.evil/"}) {
            assertEquals(StoreHttp.OFFICIAL, StoreHttp.base(bad), String.valueOf(bad));
        }
        assertTrue(StoreHttp.OFFICIAL.startsWith("https://"));
    }

    @Test
    void theReleaseKeyIsInTheJar() throws Exception {
        assertNotNull(StoreTrust.releaseKey(), "copied by processResources");
        String key = Files.readString(Path.of("..", "launcher-tauri", "resources", "update-key.pub"));
        assertEquals(StoreTrust.key("# comment\n" + key), StoreTrust.releaseKey(), "the launcher's key");
    }

    // --- installing

    @Test
    void aSignedAddonIsInstalledAndActiveAfterARestart() throws IOException {
        f.put("timer", "1.2.0");
        AddonStore s = f.checked();
        assertEquals(State.AVAILABLE, item(s, "timer").state());
        AddonStore.Item i = install(s, "timer");
        assertNull(i.failure(), String.valueOf(f.platform.logs));
        assertEquals(State.RESTART, i.state());
        assertEquals("1.2.0", i.installed());
        assertEquals(List.of("timer-1.2.0.jar"), jars());
        assertEquals(State.INSTALLED, item(f.checked(), "timer").state(), "after the restart");
        assertEquals(1, new JarAddonLoader(f.addons, getClass().getClassLoader(), f.platform.logger()).discover().size());
    }

    @Test
    void anUpdateReplacesTheOldCopyAlsoWhileTheGameHasItOpen() throws IOException {
        StoreFixture.write(f.addons.resolve("my-timer.jar"), StoreFixture.jar("timer", "1.0.0", "*", NONE));
        f.put("timer", "1.0.0").put("timer", "1.1.0");
        AddonStore s = f.checked();
        AddonStore.Item before = item(s, "timer");
        assertEquals(State.UPDATE, before.state());
        assertEquals("1.0.0", before.installed());
        assertEquals(1, s.snapshot().updates());
        try (ZipFile open = new ZipFile(f.addons.resolve("my-timer.jar").toFile())) {
            assertNotNull(open.getEntry(JarAddonLoader.DESCRIPTOR));
            assertEquals(State.RESTART, install(s, "timer").state());
        }
        assertEquals(0, s.snapshot().updates());
        AddonLibrary.removePending(f.addons); // the next start
        assertEquals(List.of("timer-1.1.0.jar"), jars());
        // an update that comes before the restart is offered again
        f.put("timer", "1.2.0");
        s.check();
        assertEquals(State.UPDATE, item(s, "timer").state());
    }

    @Test
    void aWrongSignatureIsRejected() throws IOException {
        StoreFixture.Entry e = entry("timer", "1.0.0", "*", NONE);
        e.signature = StoreFixture.sign("something else");
        f.put("timer", e);
        rejected("timer", Kind.SIGNATURE);
        assertFalse(f.requests.stream().anyMatch(r -> r.endsWith("/file")), "not even downloaded");
    }

    @Test
    void aSignatureOfAnotherKeyOrNoKeyIsRejected() throws Exception {
        f.put("timer", "1.0.0");
        f.key = java.security.KeyPairGenerator.getInstance("Ed25519").generateKeyPair().getPublic();
        rejected("timer", Kind.SIGNATURE);
        f.key = null;
        rejected("timer", Kind.SIGNATURE);
    }

    @Test
    void aStatementAboutSomethingElseIsRejected() throws IOException {
        // correctly signed by Lumora, but for another addon, version, type or file
        String sha = entry("timer", "1.0.0", "*", NONE).sha256;
        long size = entry("timer", "1.0.0", "*", NONE).size;
        for (String statement : List.of(StoreFixture.statement("other", "1.0.0", sha, size), StoreFixture.statement("timer", "0.9.0", sha, size),
                StoreFixture.statement("timer", "1.0.0", "0".repeat(64), size), StoreFixture.statement("timer", "1.0.0", sha, size + 1),
                StoreFixture.statement("timer", "1.0.0", sha, size).replace("lumora-addon", "lumora-release"), "[]", "{}")) {
            f.close();
            f = new StoreFixture(root);
            StoreFixture.Entry e = entry("timer", "1.0.0", "*", NONE);
            e.statement = statement;
            e.signature = StoreFixture.sign(statement);
            f.put("timer", e);
            rejected("timer", Kind.SIGNATURE);
        }
    }

    @Test
    void anotherFileThanTheSignedOneIsRejected() throws IOException {
        f.put("timer", "1.0.0");
        String path = "addons/timer/1.0.0/file";
        byte[] right = f.files.get(path);
        byte[] changed = right.clone();
        changed[changed.length / 2] ^= 1;
        f.files.put(path, changed);
        rejected("timer", Kind.CONTENT);
        f.files.put(path, java.util.Arrays.copyOf(right, right.length + 5000)); // larger than signed
        rejected("timer", Kind.CONTENT);
        f.files.put(path, java.util.Arrays.copyOf(right, right.length - 1));
        rejected("timer", Kind.CONTENT);
        f.files.remove(path);
        rejected("timer", Kind.DOWNLOAD);
    }

    @Test
    void aFileOverTheLimitIsRejectedBeforeTheDownload() throws IOException {
        StoreFixture.Entry e = entry("timer", "1.0.0", "*", NONE);
        e.size = JarAddonLoader.MAX_JAR_BYTES + 1;
        e.statement = StoreFixture.statement("timer", "1.0.0", e.sha256, e.size);
        e.signature = StoreFixture.sign(e.statement);
        f.put("timer", e);
        rejected("timer", Kind.TOO_LARGE);
        assertFalse(f.requests.stream().anyMatch(r -> r.endsWith("/file")));
    }

    @Test
    void aJarWithAnotherDescriptorIsRejected() throws IOException {
        for (byte[] jar : List.of(StoreFixture.jar("other", "1.0.0", "*", NONE), StoreFixture.jar("timer", "2.0.0", "*", NONE),
                StoreFixture.jar("timer", "1.0.0", "*", "{\"hidden\":\"*\"}"), "no jar".getBytes(java.nio.charset.StandardCharsets.UTF_8))) {
            f.close();
            f = new StoreFixture(root);
            StoreFixture.Entry e = entry("timer", "1.0.0", "*", NONE);
            e.jar = jar;
            e.size = jar.length;
            e.sha256 = StoreFixture.sha(jar);
            e.statement = StoreFixture.statement("timer", "1.0.0", e.sha256, e.size);
            e.signature = StoreFixture.sign(e.statement);
            f.put("timer", e);
            rejected("timer", Kind.MISMATCH);
        }
    }

    // --- dependencies

    @Test
    void requiredAddonsComeAlong() throws IOException {
        f.put("lib", "1.0.0").put("lib", "2.0.0").put("base", "1.0.0");
        f.put("lib", entry("lib", "1.5.0", "*", "{\"base\":\"*\"}"));
        f.put("app", entry("app", "1.0.0", "*", "{\"lib\":\"^1.0.0\",\"lumora\":\">=1.0.0\"}"));
        AddonStore s = f.checked();
        assertNull(install(s, "app").failure(), String.valueOf(f.platform.logs));
        assertEquals(List.of("app-1.0.0.jar", "base-1.0.0.jar", "lib-1.5.0.jar"), jars(), "the newest lib the addon accepts");
        assertEquals(List.of("app name"), item(s, "lib").requiredBy());
    }

    @Test
    void withoutARequiredAddonNothingIsInstalled() throws IOException {
        f.put("app", entry("app", "1.0.0", "*", "{\"lib\":\"^2.0.0\"}"));
        rejected("app", Kind.DEPENDENCY);
        f.put("lib", "1.0.0"); // there, but too old
        rejected("app", Kind.DEPENDENCY);
        StoreFixture.Entry broken = entry("lib", "2.0.0", "*", NONE);
        broken.signature = StoreFixture.sign("x");
        f.put("lib", broken);
        rejected("app", Kind.SIGNATURE);
    }

    @Test
    void whatIsInstalledOrBuiltInIsNotInstalledAgain() throws IOException {
        StoreFixture.write(f.addons.resolve("lib.jar"), StoreFixture.jar("lib", "1.0.0", "*", NONE));
        f.loaded.put("voice", new AddonDescriptor("voice", "Voice", Version.parse("3.0.0"), "", List.of(), Version.parse("1.0.0"),
                List.of("*"), "", List.of(), java.util.Set.of(), true, "built-in"));
        f.put("app", entry("app", "1.0.0", "*", "{\"lib\":\">=1.0.0\",\"voice\":\">=2.0.0\"}")).put("lib", "1.1.0").put("voice", "4.0.0");
        AddonStore s = f.checked();
        assertEquals(State.BUILT_IN, item(s, "voice").state());
        assertFalse(item(s, "voice").removable());
        assertNull(install(s, "app").failure(), String.valueOf(f.platform.logs));
        assertEquals(List.of("app-1.0.0.jar", "lib.jar"), jars());
        install(s, "voice");
        assertEquals(List.of("app-1.0.0.jar", "lib.jar"), jars());
    }

    // --- removing

    @Test
    void removingDeletesTheJarOrMarksItForTheNextStart() throws IOException {
        f.put("timer", "1.0.0");
        AddonStore s = f.checked();
        install(s, "timer");
        assertTrue(item(s, "timer").removable());
        s.remove("timer");
        await(() -> item(s, "timer").state() == State.AVAILABLE);
        assertEquals(List.of(), jars());

        install(s, "timer");
        try (ZipFile open = new ZipFile(f.addons.resolve("timer-1.0.0.jar").toFile())) { // like the running game
            assertNotNull(open.getEntry(JarAddonLoader.DESCRIPTOR));
            s.remove("timer");
            await(() -> item(s, "timer").state() == State.AVAILABLE);
            assertFalse(item(s, "timer").removable());
        }
        AddonLibrary.removePending(f.addons);
        assertEquals(List.of(), jars(), "gone after the next start");
    }

    @Test
    void installingAgainAfterRemovingKeepsTheNewCopy() throws IOException {
        f.put("timer", "1.0.0");
        AddonStore s = f.checked();
        install(s, "timer");
        try (ZipFile open = new ZipFile(f.addons.resolve("timer-1.0.0.jar").toFile())) {
            assertNotNull(open.getEntry(JarAddonLoader.DESCRIPTOR));
            s.remove("timer");
            await(() -> item(s, "timer").state() == State.AVAILABLE);
            assertNull(install(s, "timer").failure());
        }
        AddonLibrary.removePending(f.addons);
        assertEquals(1, jars().size(), jars().toString());
        assertEquals(State.INSTALLED, item(f.checked(), "timer").state());
    }

    // --- notifications

    @Test
    void newsIsReportedOnceAndNotForTheFirstList() throws IOException {
        StoreFixture.write(f.addons.resolve("timer.jar"), StoreFixture.jar("timer", "1.0.0", "*", NONE));
        f.put("timer", "1.0.0").put("aa", "1.0.0").put("bb", "1.0.0");
        AddonStore s = f.checked();
        assertEquals(List.of(), f.notes, "the first list is no news");

        f.put("fresh", "1.0.0").put("timer", "1.1.0").put("aa", "2.0.0").put("old", "1.0.0", "1.8.9");
        s.check();
        assertEquals(List.of("Addon update", "New addon"), titles(), "an update of an addon that is not installed is no news");
        assertTrue(f.notes.get(0).message().contains("timer name 1.1.0"), f.notes.get(0).message());
        assertTrue(f.notes.get(1).message().contains("fresh name"));
        s.check();
        f.checked();
        assertEquals(2, f.notes.size(), "remembered, also after a restart");

        f.put("timer", "1.2.0");
        s.check();
        assertEquals(3, f.notes.size(), "the next version is news again");

        f.put("c1", "1.0.0").put("c2", "1.0.0");
        s.check();
        assertEquals(4, f.notes.size(), "several at once are one notification");
        assertTrue(f.notes.get(3).message().contains("c1 name, c2 name"));

        f.minecraft = "1.8.9";
        f.checked();
        assertTrue(f.notes.get(4).message().contains("old name"), "new for the version it runs with");
    }

    @Test
    void theNotificationsCanBeSwitchedOff() {
        f.put("aa", "1.0.0");
        AddonStore s = f.checked();
        s.setNotifications(false);
        await(() -> !f.store().notifications() || switchedOffOnDisk());
        f.put("bb", "1.0.0");
        s.check();
        assertEquals(List.of(), f.notes);
        AddonStore next = f.store();
        next.load();
        assertFalse(next.notifications(), "kept on the disk");
        next.setNotifications(true);
        next.check();
        assertEquals(List.of(), f.notes, "switching on does not bring up old news");
    }

    private boolean switchedOffOnDisk() {
        AddonStore s = f.store();
        s.load();
        return !s.notifications();
    }

    // --- when it checks

    @Test
    void checksComeSoonAfterTheStartThenRarelyAndOftenWhileThePageIsOpen() {
        f.put("aa", "1.0.0");
        AddonStore s = f.store();
        s.tick();
        s.start();
        s.tick();
        assertEquals(0, asked());
        advance(s, AddonStore.FIRST_CHECK_MS, 1);
        advance(s, AddonStore.CHECK_OPEN_MS, 1);
        advance(s, AddonStore.CHECK_MS, 2);
        for (long t = 0; t < AddonStore.CHECK_OPEN_MS; t += 1000) {
            s.viewed();
            f.clock.addAndGet(1000);
        }
        s.viewed();
        advance(s, 0, 3);
    }

    private long asked() {
        return f.requests.stream().filter(r -> r.startsWith("addons") && !r.contains("/")).count();
    }

    private void advance(AddonStore s, long millis, int expected) {
        f.clock.addAndGet(millis);
        s.tick();
        if (asked() < expected) {
            await(() -> asked() >= expected);
        }
        // the check is over when the next one can start; give a wrong extra one the chance to show
        for (int i = 0; i < 20; i++) {
            StoreFixture.pause();
            s.tick();
        }
        assertEquals(expected, asked());
    }

    // --- icons

    @Test
    void iconsAreCheckedAndKept() {
        byte[] good = StoreFixture.png(64, 64);
        f.put("aa", "1.0.0").icon("aa", good).put("big", "1.0.0").icon("big", StoreFixture.png(513, 10)).put("wrong", "1.0.0").icon("wrong", good.clone());
        String wrong = StoreFixture.sha(new byte[]{1});
        f.list = f.list.replaceFirst("(\"id\":\"wrong\".*?\"icon\":\")[0-9a-f]+", "$1" + wrong);
        AddonStore s = f.checked();
        assertEquals(AddonStore.ICON_SIZE * AddonStore.ICON_SIZE, s.icon(StoreFixture.sha(good)).length);
        assertNull(s.icon(StoreFixture.sha(StoreFixture.png(513, 10))), "too large");
        assertNull(s.icon(wrong), "not the picture of the list");
        long asked = f.requests.stream().filter(r -> r.endsWith("/icon")).count();
        s.check();
        assertEquals(asked, f.requests.stream().filter(r -> r.endsWith("/icon")).count(), "not asked for again");
        AddonStore restarted = f.store();
        restarted.load();
        assertNotNull(restarted.icon(StoreFixture.sha(good)), "from the disk");
        assertNull(AddonStore.decodeIcon(new byte[]{1, 2, 3}));
    }

    // --- texts

    /** Every text of the store is in every language file of every version, with the same number of values. */
    @Test
    void everyTextIsInTheLanguageFiles() throws IOException {
        Map<String, String> used = new java.util.TreeMap<>();
        Pattern call = Pattern.compile("text\\(\\s*\"([a-z_.]+)\",\\s*\"((?:[^\"\\\\]|\\\\.)*)\"");
        Path source = Path.of("src", "main", "java", "dev", "lumora", "core");
        for (String file : List.of("addon/StoreTexts.java", "addon/AddonStore.java", "hub/StorePage.java")) {
            Matcher m = call.matcher(Files.readString(source.resolve(file)));
            while (m.find()) {
                used.put("lumora.store." + m.group(1), m.group(2).replace("\\\"", "\""));
            }
        }
        assertTrue(used.size() > 60, used.toString());
        List<Path> files;
        try (Stream<Path> walk = Files.walk(Path.of("..", "client"))) {
            files = walk.filter(p -> p.toString().replace('\\', '/').matches(".*/src/main/resources/assets/lumora/lang/(de_de|en_us)\\.json"))
                    .toList();
        }
        assertTrue(files.size() >= 32, files.toString());
        com.google.gson.reflect.TypeToken<Map<String, String>> type = new com.google.gson.reflect.TypeToken<>() { };
        for (Path p : files) {
            Map<String, String> texts = new com.google.gson.Gson().fromJson(Files.readString(p), type.getType());
            used.forEach((key, english) -> {
                String text = texts.get(key);
                assertNotNull(text, p + " misses " + key);
                assertEquals(english.split("%s", -1).length, text.split("%s", -1).length, p + ": values of " + key);
                if (p.endsWith("en_us.json")) {
                    assertEquals(english, text, key);
                }
            });
            texts.keySet().stream().filter(k -> k.startsWith("lumora.store.")).forEach(k -> assertTrue(used.containsKey(k), "unused: " + k));
        }
        StoreTexts t = new StoreTexts(f.platform::translations);
        for (dev.lumora.api.addon.AddonPermission p : dev.lumora.api.addon.AddonPermission.values()) {
            assertTrue(used.containsKey("lumora.store.permission." + p.id()), "readable words for " + p);
        }
        Consumer<Kind> readable = k -> assertFalse(t.error(StoreFailure.of(k, "A", "B")).isBlank());
        for (Kind k : Kind.values()) {
            readable.accept(k);
        }
        assertEquals("1 KB", t.size(10));
        assertEquals("1.5 MB", t.size(1536 * 1024));
    }

    @Test
    void aRangeWithoutAMatchFindsNothing() throws IOException {
        f.put("lib", "1.0.0");
        assertNull(StoreCatalog.best(StoreCatalog.parse(f.list).find("lib"), "26.3", VersionRange.parse(">=2")));
    }
}
