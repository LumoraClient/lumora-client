package dev.lumora.social.server;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.lumora.social.Js;
import dev.lumora.social.Rules;
import dev.lumora.social.model.Profile;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.Callable;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Two devices with the real library (its example {@code talk}, each in its own process) write to each other over the real
 * server. Afterwards nobody finds what they wrote: not in what was sent, not in any file of the server and its database, not
 * in the log, and not on the devices either. Runs in e2ee.yml, which names the program in {@code -Dlumora.talk=...}.
 */
@EnabledIfSystemProperty(named = "lumora.talk", matches = ".+")
@Timeout(240)
class E2eeTalkTest extends DeviceFixture {
    private static final int CHALLENGE = 32;

    @TempDir
    Path devices;
    private final List<Device> open = new ArrayList<>();

    /** The key of the game, which never leaves the library: whoever needs a signature asks for it. */
    private static final class Held extends E2ee.Key {
        private final Device device;

        Held(Device device, byte[] pub) {
            super(null, pub);
            this.device = device;
        }

        @Override
        byte[] sign(String label, byte[] x) {
            byte[] challenge = Arrays.copyOfRange(x, x.length - CHALLENGE, x.length);
            try {
                return E2ee.b64(Js.str(device.ask(command(label).put("challenge", E2ee.b64(challenge))), "sig", ""));
            } catch (IOException e) {
                throw new AssertionError(e);
            }
        }
    }

    /** The game of a player: the library and a connection, with nothing in between that could see the text. */
    private final class Device {
        final Profile player;
        final Profile other;
        final TestPc pc;
        final Process process;
        private final BufferedReader answers;
        private final JsonObject packages;
        private boolean published;
        private TestPlayer on;
        /** How much of what the connection was told is done. */
        private int read;
        /** Requests under way: the number of the connection to the one of the library. */
        private final Map<Long, Long> asked = new HashMap<>();
        private long wakeAt;
        /** Everything the library gave out for the server. */
        final List<String> sent = new ArrayList<>();

        Device(Profile player, Profile other) throws IOException {
            this.player = player;
            this.other = other;
            Path dir = Files.createDirectory(devices.resolve(player.name));
            String id = E2ee.hex(E2ee.random(16));
            process = new ProcessBuilder(System.getProperty("lumora.talk"), dir.toString(), player.uuid, id)
                    .redirectError(ProcessBuilder.Redirect.INHERIT).start();
            answers = process.inputReader(StandardCharsets.UTF_8);
            open.add(this);
            JsonObject hello = answer();
            packages = TestPc.packages(strings(hello.getAsJsonArray("packages")), Js.str(hello, "lastResort", ""));
            pc = new TestPc(player.uuid, "PC", id, E2ee.Key.create(), new Held(this, E2ee.b64(Js.str(hello, "key", ""))));
            try (TestPlayer launcher = E2eeTalkTest.this.connect(player, "launcher")) {
                pc.create(launcher);
            }
        }

        private JsonObject answer() throws IOException {
            String line = answers.readLine();
            if (line == null) {
                throw new IOException("the device of " + player.name + " ended");
            }
            return Js.object(line);
        }

        JsonObject ask(Js.Obj command) throws IOException {
            process.getOutputStream().write((command + "\n").getBytes(StandardCharsets.UTF_8));
            process.getOutputStream().flush();
            return answer();
        }

        void connect() throws IOException {
            on = pc.hello(E2eeTalkTest.this.connect(player, "game"), E2ee.GAME);
            read = 0;
            asked.clear();
            if (!published) {
                TestPc.ok(on, packages);
                published = true;
            }
            identity(player.uuid);
            run(command("connected"));
        }

        void leave() throws IOException {
            on.close();
            on = null;
            asked.clear();
            ask(command("disconnected"));
        }

        /** Runs a command and does what the library wants then. */
        JsonObject run(Js.Obj command) throws IOException {
            JsonObject r = ask(command);
            JsonObject out = Js.obj(r, "out");
            if (out == null || on == null) {
                return r;
            }
            assertFalse(out.has("error"), out::toString);
            assertEquals("{}", Js.obj(out, "failed").toString());
            for (JsonObject request : Js.list(out, "requests", x -> x)) {
                JsonObject body = Js.obj(request, "body");
                sent.add(body.toString());
                long id = Js.num(request, "id", 0);
                if (id == 0) {
                    on.wire.send(body.toString());
                    continue;
                }
                long rid = on.wire.nextRid();
                body.addProperty("rid", rid);
                asked.put(rid, id);
                on.wire.request(rid, body.toString());
            }
            long wake = Js.num(out, "wake", 0);
            wakeAt = wake == 0 ? 0 : System.currentTimeMillis() + Math.max(1, wake - Js.num(out, "now", wake));
            for (String uuid : strings(out.getAsJsonArray("check"))) {
                identity(uuid);
            }
            return r;
        }

        private void identity(String uuid) throws IOException {
            JsonObject i = TestPc.identityOf(on, uuid);
            run(command("identity").put("uuid", uuid).put("list", Js.str(i, "list", "")).put("sig", Js.str(i, "sig", "")));
        }

        /** Does what has come since, in its order. */
        void work() throws IOException {
            if (on == null) {
                return;
            }
            for (; read < on.told.size(); read++) {
                JsonObject o = on.told.get(read);
                String op = Js.str(o, "op", "");
                if (op.equals("mls.entry") || op.equals("mls.changed")) {
                    JsonArray one = new JsonArray();
                    one.add(o);
                    run(command("pushed").put("messages", one));
                } else if (op.equals("ok") || op.equals("error")) {
                    Long id = asked.remove(Js.num(o, "rid", 0));
                    if (id != null) {
                        Js.Obj answered = command("answered").put("id", id);
                        run(op.equals("ok") ? answered.put("answer", o)
                                : answered.put("code", Js.str(o, "code", "")).put("retryAfter", Js.num(o, "retryAfter", 0)));
                    }
                }
            }
            if (wakeAt > 0 && System.currentTimeMillis() >= wakeAt) {
                run(command("step"));
            }
        }

        /** What the player does with a message; its number. */
        String write(String kind, Js.Obj what) throws IOException {
            return Js.str(run(command("write").putAll(what.json()).put("uuid", other.uuid).put("kind", kind)), "result", "");
        }

        List<JsonObject> history() throws IOException {
            return Js.list(ask(command("history").put("uuid", other.uuid)), "result", x -> x);
        }

        JsonObject line(int i) throws IOException {
            return history().get(i);
        }

        List<String> texts() throws IOException {
            return history().stream().map(m -> Js.str(m, "text", "")).toList();
        }
    }

    private static Js.Obj command(String what) {
        return Js.obj().put("do", what);
    }

    private static List<String> strings(JsonArray a) {
        List<String> l = new ArrayList<>();
        a.forEach(e -> l.add(e.getAsString()));
        return l;
    }

    /** Lets the devices work until something is as expected. */
    private void until(String what, Callable<Boolean> is) throws Exception {
        long end = System.currentTimeMillis() + 60_000;
        while (!is.call()) {
            for (Device d : open) {
                d.work();
            }
            if (System.currentTimeMillis() > end) {
                StringBuilder now = new StringBuilder();
                for (Device d : open) {
                    now.append('\n').append(d.player.name).append(": ").append(d.history());
                }
                throw new AssertionError("does not happen: " + what + now);
            }
            Thread.sleep(5);
        }
    }

    @AfterEach
    void end() {
        open.forEach(d -> d.process.destroyForcibly());
        open.clear();
    }

    private static String secret(String name) {
        return name + "-" + E2ee.hex(E2ee.random(12)); // long enough to be nowhere by chance
    }

    @Test
    void nobodyFindsWhatWasWritten() throws Exception {
        String first = secret("Geheimnis");
        String changed = secret("Geaendert");
        String reply = secret("Antwort");
        String reported = secret("Gemeldet");
        ByteArrayOutputStream log = new ByteArrayOutputStream();
        PrintStream out = System.out;
        PrintStream err = System.err;
        System.setOut(new PrintStream(log, true, StandardCharsets.UTF_8));
        System.setErr(System.out);
        Log.quiet = false;
        List<String> sent = new ArrayList<>();
        try {
            Log.info("is on");
            start();
            friends(MAX, TOBY);
            Device max = new Device(MAX, TOBY);
            Device toby = new Device(TOBY, MAX);
            toby.connect();
            until("packages for Toby", () -> toby.asked.isEmpty());
            toby.leave();

            // written while the other one is away: that is when the server has to keep something
            max.connect();
            String id = max.write("text", Js.obj().put("text", first));
            until("sent", () -> "sent".equals(Js.str(max.line(0), "state", "")));
            max.leave();
            restart();
            String device = toby.pc.device(E2ee.GAME);
            assertEquals(List.of("welcome", "message"),
                    store.entries(device, 0, 10, 1 << 20).entries().stream().map(e -> e.kind()).toList(), "they wait for Toby");
            assertEquals(Set.of(), where(kept(), first), "while they wait");

            toby.connect();
            max.connect();
            until("read by Toby", () -> toby.texts().equals(List.of(first)));
            assertEquals(id, Js.str(toby.line(0), "id", ""));
            toby.write("text", Js.obj().put("text", reply).put("quote", id));
            toby.write("react", Js.obj().put("id", id).put("code", 2));
            max.write("edit", Js.obj().put("id", id).put("text", changed));
            until("the same on both sides", () -> max.texts().equals(List.of(changed, reply)) && toby.texts().equals(List.of(changed, reply))
                    && max.line(0).get("reactions").toString().equals("[0,2]"));
            assertEquals(changed, Js.str(Js.obj(max.line(1), "quote"), "text", ""));

            // the only way the server ever learns a text; it also shows that the search below finds one
            max.write("text", Js.obj().put("text", reported));
            until("the last one", () -> toby.texts().equals(List.of(changed, reply, reported)));
            toby.on.ok("{'op':'report','uuid':'" + MAX.uuid + "','reason':'" + Rules.REPORT_REASONS.iterator().next()
                    + "','text':'','messages':[{'mine':false,'at':1,'text':'" + reported + "'}]}");

            for (Device d : List.of(max, toby)) {
                d.leave();
                d.ask(command("reopen"));
                assertEquals(List.of(changed, reply, reported), d.texts(), "what a device has it still has the next time");
                sent.addAll(d.sent);
            }
            restart();
            assertEquals(1, store.reports(true, Long.MAX_VALUE, 10).size());
        } finally {
            Log.quiet = true;
            System.setOut(out);
            System.setErr(err);
        }
        assertFalse(where(kept(), reported).isEmpty(), "the search has to find what is there");
        for (String s : List.of(first, changed, reply)) {
            assertEquals(Set.of(), where(kept(), s), "at the server");
        }
        String said = log.toString(StandardCharsets.UTF_8);
        assertTrue(said.contains("is on"), "the log was not on");
        assertTrue(sent.stream().anyMatch(s -> s.contains("mls.send")), "nothing was looked at");
        for (String s : List.of(first, changed, reply, reported)) {
            assertFalse(holds(said, s), "in the log");
            assertTrue(sent.stream().noneMatch(m -> holds(m, s)), "in what was sent");
            assertEquals(Set.of(), where(devices, s), "on the devices");
        }
    }

    /** The folder with everything the server keeps. */
    Path kept() throws Exception {
        return data;
    }

    /** The files below a folder with these letters in them, in whatever form. */
    private static Set<String> where(Path folder, String text) throws IOException {
        Set<String> found = new TreeSet<>();
        int files = 0;
        try (Stream<Path> all = Files.walk(folder)) {
            for (Path f : all.filter(Files::isRegularFile).toList()) {
                try {
                    files++;
                    if (holds(Files.readString(f, StandardCharsets.ISO_8859_1), text)) {
                        found.add(folder.relativize(f).toString());
                    }
                } catch (NoSuchFileException e) {
                    // a running database clears up
                }
            }
        }
        assertTrue(files > 0, "nothing in " + folder);
        return found;
    }

    private static boolean holds(String all, String text) {
        byte[] b = text.getBytes(StandardCharsets.US_ASCII);
        if (all.contains(text) || all.contains(String.join("\0", text.split(""))) || all.contains(HexFormat.of().formatHex(b))) {
            return true;
        }
        for (int before = 0; before < 3; before++) { // Base64 looks different after one or two other bytes
            byte[] shifted = new byte[before + b.length];
            System.arraycopy(b, 0, shifted, before, b.length);
            String s = E2ee.b64(shifted);
            if (all.contains(s.substring((before * 8 + 5) / 6, shifted.length * 8 / 6))) {
                return true;
            }
        }
        return false;
    }
}
