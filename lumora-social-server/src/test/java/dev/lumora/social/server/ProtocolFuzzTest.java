package dev.lumora.social.server;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import dev.lumora.social.Conv;
import dev.lumora.social.Js;
import dev.lumora.social.Rules;
import dev.lumora.social.model.Profile;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Random;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Requests with broken values of every kind, sent by players who have friends, groups and messages of their own, so that
 * they get past the first check. Every one is answered without {@code server.internal}, two players who have nothing to do
 * with it notice nothing, everything is still saved, and a restart finds the same state.
 */
@Timeout(180)
class ProtocolFuzzTest {
    /** The same requests every time; another number with -Dlumora.seed. */
    private static final long SEED = Long.getLong("lumora.seed", 46);
    private static final int PAIRS = 12;
    /** Each attacker sends every request this often: more would only meet the limits. */
    private static final int ROUNDS = 3;
    /** Below the 64 KiB a frame may have. */
    private static final int LONGEST = 60_000;
    /** The ID of every encrypted group among its members. */
    private static final byte[] SECRET = E2ee.random(32);

    private static final List<String> REQUESTS = List.of(
            "{'op':'presence','presence':{'state':'MULTIPLAYER','detail':'mc.example.net','version':'1.8.9'}}",
            "{'op':'status.set','key':'spotify','text':'Song','scope':'all'}",
            "{'op':'status.get','key':'spotify','uuids':['$mate','$victim']}",
            "{'op':'cosmetics.set','loadout':[{'id':'halo','variant':'gold','offset':[0,1.5,0],'scale':120,'rot':[1,2,3],'color':'#ff8000',"
                    + "'glow':true}],'scope':'all'}",
            "{'op':'cosmetics.watch','uuids':['$mate','$victim']}",
            "{'op':'lumora.who','uuids':['$mate','$victim']}",
            "{'op':'emote.play','id':'wave','targets':['$mate','$victim']}",
            "{'op':'emote.stop','targets':['$mate']}",
            "{'op':'friend.request','name':'CuzImMax'}",
            "{'op':'friend.accept','uuid':'$victim'}",
            "{'op':'friend.decline','uuid':'$victim'}",
            "{'op':'friend.remove','uuid':'$mate'}",
            "{'op':'party.invite','uuid':'$mate'}",
            "{'op':'world.open','version':'1.21.4','name':'Meine Welt','friends':true,'max':8,'id':'$group'}",
            "{'op':'world.invite','uuid':'$mate'}",
            "{'op':'world.join','uuid':'$mate','version':'1.21.4'}",
            "{'op':'world.kick','uuid':'$mate'}",
            "{'op':'world.close'}",
            "{'op':'party.accept','id':'$group'}",
            "{'op':'party.decline','id':'$group'}",
            "{'op':'party.leave'}",
            "{'op':'party.kick','uuid':'$mate'}",
            "{'op':'player.card','uuid':'$mate'}",
            "{'op':'group.create','name':'Neu','description':'Text','icon':'flag','color':9133302}",
            "{'op':'group.update','id':'$group','name':'Anders','description':'Text','icon':'flag','color':9133302}",
            "{'op':'group.delete','id':'$group'}",
            "{'op':'group.add','id':'$group','uuid':'$mate'}",
            "{'op':'group.kick','id':'$group','uuid':'$mate'}",
            "{'op':'group.leave','id':'$group'}",
            "{'op':'group.role.save','id':'$group','role':{'id':'$role','name':'Rolle','icon':'star','color':5209343,'manage':true}}",
            "{'op':'group.role.save','id':'$group','role':{'name':'Rolle','icon':'star','color':5209343,'manage':false}}",
            "{'op':'group.role.delete','id':'$group','roleId':'$role'}",
            "{'op':'group.member.role','id':'$group','uuid':'$mate','roleId':'$role'}",
            "{'op':'conv.mute','conv':'$dm','muted':true}",
            "{'op':'block','uuid':'$victim'}",
            "{'op':'unblock','uuid':'$victim'}",
            "{'op':'settings.set','requestPolicy':'nobody','presenceMode':'away','showBadge':false}",
            "{'op':'msg.send','conv':'$dm','text':'Hallo','nonce':'$nonce'}",
            "{'op':'msg.edit','conv':'$dm','id':$message,'text':'Anders'}",
            "{'op':'msg.delete','conv':'$dm','id':$message}",
            "{'op':'msg.search','q':'hallo','conv':'$dm'}",
            "{'op':'msg.history','conv':'$dm','before':0,'limit':50}",
            "{'op':'msg.read','conv':'$dm','id':$message}",
            "{'op':'presence.afk','afk':true}",
            "{'op':'status.text.set','text':'Baue gerade','emoji':'house','until':4102444800000}",
            "{'op':'friend.meta','uuid':'$mate','favorite':true,'pinned':false,'position':1024,'color':9133302,'folders':[$folder]}",
            "{'op':'friend.order','uuids':['$mate','$victim']}",
            "{'op':'friend.folder.save','position':1,'color':9133302,'icon':'star'}",
            "{'op':'friend.folder.save','id':$folder,'position':2,'color':5209343,'icon':'flag'}",
            "{'op':'friend.folder.delete','id':$folder}",
            "{'op':'privacy.set','key':'online','level':'friends_of_friends'}",
            "{'op':'privacy.exception','uuid':'$mate','key':'server','allow':false}",
            "{'op':'privacy.reset'}",
            "{'op':'profile.set','about':'Ich baue gern','color':9133302,'banner':'waves','links':[{'service':'github','name':'max'}],"
                    + "'servers':['mc.example.net']}",
            "{'op':'profile.count','on':true}",
            "{'op':'notify.read','ids':[1]}",
            "{'op':'player.find','q':'CuzImMax'}",
            "{'op':'discover.list'}",
            "{'op':'discover.hide','uuid':'$victim'}",
            "{'op':'discover.unhide'}",
            "{'op':'discover.set','feed':['server','cosmetic'],'levels':true,'history':true}",
            "{'op':'follow.add','uuid':'$victim'}",
            "{'op':'follow.remove','uuid':'$victim'}",
            "{'op':'follow.drop','uuid':'$victim'}",
            "{'op':'feed.list','before':4102444800000}",
            "{'op':'feed.delete','at':1}",
            "{'op':'notify.delete','all':true}",
            "{'op':'report','uuid':'$mate','reason':'spam','text':'Zu viel','messages':[{'content':'$content','at':1,'stamp':'$random'}]}",
            "{'op':'file.new','size':4112,'hash':'$random'}",
            "{'op':'file.open','id':'$oldpc'}",
            "{'op':'file.drop','ids':['$oldpc','$newpc']}",
            "{'op':'device.hello','device':'$device','sig':'$hello'}",
            "{'op':'device.all'}",
            "{'op':'device.register','pc':'$newpc','name':'Neuer PC','identity':'$identity','nonce':'$random','devices':$proofs}",
            "{'op':'device.list','list':'$list','sig':'$sigList'}",
            "{'op':'device.reject','pc':'$newpc'}",
            "{'op':'device.revoke','pc':'$oldpc'}",
            "{'op':'device.rename','pc':'$pc','name':'Rechner'}",
            "{'op':'identity.create','list':'$reset','sig':'$sigReset','name':'PC','devices':$proofs}",
            "{'op':'identity.get','uuid':'$mate'}",
            "{'op':'identity.reset','list':'$reset','sig':'$sigReset','name':'PC','devices':$proofs}",
            "{'op':'identity.reset.cancel','sig':'$cancel'}",
            "{'op':'recovery.put','data':'$backup','sig':'$sigBackup'}",
            "{'op':'recovery.get'}",
            "{'op':'keys.publish','packages':['$package'],'lastResort':null}",
            "{'op':'keys.claim','uuid':'$mate','devices':$members}",
            "{'op':'mls.sync'}",
            "{'op':'mls.state','uuid':'$mate'}",
            "{'op':'mls.create','uuid':'$mate','id':'$mlsid','group':'$mlsnew','replaces':null,'welcome':'$random','members':$members}",
            "{'op':'mls.create','uuid':'$mate','id':'$mlsid','group':'$random','replaces':'$mlsnew','welcome':'$random','members':$members}",
            "{'op':'mls.commit','uuid':'$mate','id':'$mlsid','group':'$mlsnew','epoch':1,'commit':'$random','add':[],'remove':[]}",
            "{'op':'mls.send','uuid':'$mate','id':'$mlsid','group':'$mlsnew','epoch':1,'data':'$random','proof':'$random'}",
            "{'op':'mls.ack','n':1}",
            "{'op':'mls.lost','uuid':'$mate','group':'$mlsnew'}",
            "{'op':'typing','uuid':'$mate'}",
            "{'op':'group.accept','id':'$chat'}",
            "{'op':'group.decline','id':'$chat'}",
            "{'op':'group.uninvite','id':'$chat','uuid':'$mate'}",
            "{'op':'group.kick','id':'$chat','uuid':'$mate'}",
            "{'op':'group.link.open','lookup':'$random'}",
            "{'op':'group.link.join','lookup':'$random','sig':'$hello'}",
            "{'op':'mls.state','chat':'$chat'}",
            "{'op':'mls.create','chat':'$chat','id':'$mlsid','group':'$random','replaces':'$secret','welcome':'$random','members':$members}",
            "{'op':'mls.create','chat':'$mlsnone','id':'$mlsid','group':'$random','replaces':null,'members':['$device']}",
            "{'op':'mls.commit','chat':'$chat','id':'$mlsid','group':'$secret','epoch':$epoch,'commit':'$random','add':$members,'remove':[],"
                    + "'welcome':'$random'}",
            "{'op':'mls.commit','chat':'$chat','id':'$mlsid','group':'$secret','epoch':$epoch,'commit':'$random','act':{'invite':'$mate'}}",
            "{'op':'mls.commit','chat':'$chat','id':'$mlsid','group':'$secret','epoch':$epoch,'commit':'$random','act':{'role':"
                    + "{'uuid':'$mate','role':2}}}",
            "{'op':'mls.commit','chat':'$chat','id':'$mlsid','group':'$secret','epoch':$epoch,'commit':'$random','act':{'roles':"
                    + "[[0,127],[1,127],[2,99],[3,0],[4,1]]}}",
            "{'op':'mls.commit','chat':'$chat','id':'$mlsid','group':'$secret','epoch':$epoch,'commit':'$random','act':{'link':"
                    + "{'id':'$oldpc','data':'$random','uses':5,'until':4102444800000}}}",
            "{'op':'mls.commit','chat':'$chat','id':'$mlsid','group':'$secret','epoch':$epoch,'commit':'$random','act':{'unlink':'$oldpc'}}",
            "{'op':'mls.commit','chat':'$chat','id':'$mlsid','group':'$secret','epoch':$epoch,'commit':'$random','act':{'owner':'$mate'}}",
            "{'op':'mls.send','chat':'$chat','id':'$mlsid','group':'$secret','epoch':$epoch,'data':'$random','proof':'$random'}",
            "{'op':'mls.lost','chat':'$chat','group':'$secret'}",
            "{'op':'keys.claim','chat':'$chat','devices':$members}",
            "{'op':'typing','chat':'$chat'}",
            "{'op':'conv.archive','conv':'$dm','on':true}");

    @TempDir
    Path data;
    private Main.Running server;
    private final ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor();
    private final Queue<WireClient> open = new ConcurrentLinkedQueue<>();
    private final Queue<String> problems = new ConcurrentLinkedQueue<>();
    /** How often the server said what, to see that the requests get somewhere. */
    private final Map<String, Integer> answers = new ConcurrentHashMap<>();

    private interface Storage {
        Persistence open() throws IOException;
    }

    /** One of a pair of friends who send nonsense. */
    private final class Attacker {
        final Profile self;
        final Random random;
        final WireClient wire;
        Attacker mate;
        volatile String group = "none";
        volatile String role = "none";
        volatile long message;
        volatile long folder;
        /** Of the encrypted group of the two. */
        volatile String chat = "none";
        volatile long epoch = 1;
        int nonces;
        final TestPc pc;
        /** Values of the keys, right for this connection. */
        final Map<String, String> keys = new TreeMap<>();

        Attacker(int n) throws IOException {
            self = attacker(n);
            random = new Random(SEED * 1000 + n);
            pc = new TestPc(self.uuid, "PC");
            TestPc old = new TestPc(self.uuid, "Alt");
            try (TestPlayer t = TestPlayer.login(server.port(), self)) {
                pc.create(t);
                old.register(t);
                pc.publish(t, pc.list.with(old.devices(1)));
            }
            wire = WireClient.open(server.port(), this::told);
            open.add(wire);
            signKeys(old, E2ee.b64(Js.str(Js.obj(wire.login(self, "game", TestPlayer.CAPS), "e2ee"), "challenge", "")));
        }

        private void signKeys(TestPc old, byte[] challenge) {
            TestPc fresh = new TestPc(self.uuid, "Neu");
            keys.put("$oldpc", old.id);
            keys.put("$newpc", fresh.id);
            keys.put("$pc", pc.id);
            keys.put("$device", pc.device(E2ee.GAME));
            keys.put("$hello", E2ee.b64(pc.game.sign("DeviceHello", E2ee.hello(self.uuid, pc.device(E2ee.GAME), challenge))));
            keys.put("$identity", E2ee.b64(pc.pinned));
            keys.put("$mlsid", E2ee.b64(E2ee.random(16)));
            keys.put("$mlsnew", E2ee.b64(new byte[32]));
            keys.put("$mlsnone", E2ee.hex(E2ee.random(16)));
            keys.put("$secret", E2ee.b64(SECRET));
            keys.put("$random", E2ee.b64(E2ee.random(32)));
            keys.put("$content", E2ee.b64(ChatTest.content("Hallo")));
            keys.put("$proofs", fresh.proofs(challenge).toString());
            JsonObject list = TestPc.signed("device.list", pc.list.next(2, pc.list.devices()), pc.identity);
            keys.put("$list", Js.str(list, "list", ""));
            keys.put("$sigList", Js.str(list, "sig", ""));
            E2ee.Key next = E2ee.Key.create();
            JsonObject reset = TestPc.signed("identity.reset", new E2ee.DeviceList(self.uuid, 2, next.pub, 1, 1,
                    List.of(fresh.devices(1))), next);
            keys.put("$reset", Js.str(reset, "list", ""));
            keys.put("$sigReset", Js.str(reset, "sig", ""));
            keys.put("$cancel", E2ee.b64(pc.identity.sign("ResetCancel", E2ee.resetCancel(self.uuid, pc.pinned, challenge))));
            byte[] blob = E2ee.seal(E2ee.random(32), self.uuid, 1, pc.identity, E2ee.random(16), E2ee.random(24));
            JsonObject backup = pc.backup(blob, challenge);
            keys.put("$backup", Js.str(backup, "data", ""));
            keys.put("$sigBackup", Js.str(backup, "sig", ""));
        }

        private void told(JsonObject o) {
            String op = Js.str(o, "op", "");
            if (op.equals("msg") && self.uuid.equals(Js.str(Js.obj(o, "message"), "sender", ""))) {
                message = Js.num(Js.obj(o, "message"), "id", 0);
            } else if (op.equals("mls.entry") && Js.str(o, "kind", "").equals("commit") && chat.equals(Js.str(o, "chat", ""))) {
                epoch = Js.num(o, "epoch", 0) + 1;
            } else if (op.equals("friend.meta") && o.has("folders")) {
                folder = Js.list(o, "folders", f -> Js.num(f, "id", 0)).stream().findFirst().orElse(0L);
            } else if (op.equals("error") && Js.str(o, "code", "server.internal").equals("server.internal")) {
                problems.add("server.internal for " + self + ": " + o);
            }
        }

        String fill(String request, Stranger stranger) {
            for (Map.Entry<String, String> k : keys.entrySet()) {
                request = request.replace(k.getKey(), k.getValue());
            }
            if (request.contains("$package")) {
                request = request.replace("$package", E2ee.b64(MlsPackage.create(self.uuid, pc.game, false)));
            }
            request = request.replace("$members", "['" + pc.device(E2ee.GAME) + "','" + mate.pc.device(E2ee.GAME) + "']");
            return request.replace('\'', '"').replace("$mate", mate.self.uuid).replace("$victim", stranger.uuid).replace("$group", group)
                    .replace("$role", role).replace("$dm", Conv.dm(self.uuid, mate.self.uuid)).replace("$message", Long.toString(message))
                    .replace("$folder", Long.toString(folder)).replace("$chat", chat).replace("$epoch", Long.toString(epoch)).replace("$nonce", "f" + ++nonces);
        }

        void attack(Stranger stranger) throws IOException {
            List<String> order = new ArrayList<>(REQUESTS);
            Collections.shuffle(order, random);
            for (String r : order) {
                JsonObject valid = Js.object(fill(r, stranger));
                send(random.nextInt(8) == 0 ? valid : broken(valid, this, stranger));
            }
        }

        /** Every request with a request id gets one answer; what comes after it shows that the others did no harm. */
        void send(JsonObject o) throws IOException {
            String op = Js.str(o, "op", "");
            boolean strange = random.nextInt(20) == 0;
            if (strange) {
                o.add("rid", garbage(random, 0, List.of("-1")));
                if (ascii(o).length() > LONGEST) {
                    o.addProperty("rid", "-1");
                }
            }
            String text = ascii(o);
            try {
                if (strange || TestPlayer.SILENT.contains(op)) {
                    wire.send(text); // these say nothing back
                    wire.sync();
                    return;
                }
                long rid = wire.nextRid();
                o.addProperty("rid", rid);
                JsonObject r = WireClient.answer(wire.request(rid, ascii(o)), text);
                String said = Js.str(r, "op", "").equals("ok") ? "ok" : Js.str(r, "code", "server.internal");
                answers.merge(said, 1, Integer::sum);
                if (said.equals("server.internal")) {
                    problems.add(self + " got " + r + " for " + WireClient.cut(text));
                }
            } catch (IOException e) {
                throw new IOException("after " + WireClient.cut(text) + ": " + e.getMessage(), e);
            }
        }
    }

    /** Somebody the attackers know of, but have nothing to do with. */
    private record Stranger(String uuid, String group, String conv, long message) {
    }

    private static Profile attacker(int n) {
        return new Profile(String.format("%032x", 0xf0000 + n), "Fuzz" + n);
    }

    @BeforeAll
    static void quiet() {
        Log.quiet = true;
        System.out.println("ProtocolFuzzTest: seed " + SEED + " (-Dlumora.seed=...)");
    }

    @AfterEach
    void stop() {
        open.forEach(WireClient::close);
        threads.shutdownNow();
        if (server != null) {
            server.close();
        }
    }

    private void start(Storage storage) throws IOException {
        // behind a proxy, so that the connections of the test count for different addresses
        server = Main.start(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), storage.open(), null, true, true);
        server.worlds(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0));
    }

    @Test
    void everyOperationOfTheServerIsAttacked() throws Exception {
        start(() -> new FileStore(data));
        TreeSet<String> ops = new TreeSet<>();
        for (String r : REQUESTS) {
            ops.add(Js.str(Js.object(r.replace('\'', '"').replaceAll("\\$(message|folder|proofs|members|epoch)", "1")), "op", ""));
        }
        assertEquals(new TreeSet<>(server.ops()), ops, "add new operations to REQUESTS");
    }

    @Test
    void brokenRequestsDoNoHarmWithPostgres() throws Exception {
        try (TestPostgres postgres = new TestPostgres()) {
            String url = postgres.create("lumora_fuzz");
            try {
                brokenRequestsDoNoHarm(() -> new PgStore(url, TestPostgres.USER, null));
            } finally {
                if (server != null) { // before the database goes
                    server.close();
                    server = null;
                }
            }
        }
    }

    @Test
    void brokenRequestsDoNoHarmWithFiles() throws Exception {
        brokenRequestsDoNoHarm(() -> new FileStore(data));
    }

    private void brokenRequestsDoNoHarm(Storage storage) throws Exception {
        start(storage);
        Profile max = SocialServerTest.MAX;
        Profile toby = SocialServerTest.TOBY;
        String dm = Conv.dm(max.uuid, toby.uuid);
        Queue<JsonObject> atToby = new ConcurrentLinkedQueue<>();
        WireClient maxWire = login(max);
        WireClient tobyWire = WireClient.login(server.port(), toby, atToby::add);
        open.add(tobyWire);
        maxWire.ok(Js.op("friend.request").put("name", toby.name));
        tobyWire.ok(Js.op("friend.accept").put("uuid", max.uuid));
        String group = Js.str(maxWire.ok(Js.op("group.create").put("name", "Fremde Gruppe").put("description", "").put("icon", "flag")
                .put("color", 0x8B5CF6)), "id", "");
        maxWire.ok(Js.op("group.add").put("id", group).put("uuid", toby.uuid));
        maxWire.ok(Js.op("msg.send").put("conv", dm).put("text", "Vorher").put("nonce", "before"));
        long message = message(atToby, "Vorher");
        String friendsBefore = parts(max).get("friends");
        String groupBefore = parts(max).get("groups");

        attack(new Stranger(max.uuid, group, dm, message), maxWire);
        System.out.println("ProtocolFuzzTest: answers " + new TreeMap<>(answers));
        assertEquals(List.of(), problems.stream().limit(20).toList(), "seed " + SEED);
        assertTrue(answers.getOrDefault("ok", 0) > 100 && answers.size() > 15, "the requests hardly got anywhere: " + answers);

        // the two others: still connected, nothing of theirs changed, and what they do now is saved
        assertFalse(maxWire.isClosed() || tobyWire.isClosed(), "somebody else lost the connection");
        assertEquals(friendsBefore, parts(max).get("friends"));
        assertEquals(groupBefore, parts(max).get("groups"));
        maxWire.ok(Js.op("msg.send").put("conv", dm).put("text", "Nachher").put("nonce", "after"));
        message(atToby, "Nachher");

        // a restart finds what everybody saw before it
        List<Profile> everybody = new ArrayList<>(List.of(max, toby));
        for (int i = 0; i < 2 * PAIRS; i++) {
            everybody.add(attacker(i));
        }
        Map<String, Map<String, String>> before = new TreeMap<>();
        for (Profile p : everybody) {
            before.put(p.name, parts(p));
        }
        open.forEach(WireClient::close);
        open.clear();
        server.close();
        start(storage);
        for (Profile p : everybody) {
            assertEquals(before.get(p.name), parts(p), p.name + " after the restart, seed " + SEED);
        }
        Queue<JsonObject> pages = new ConcurrentLinkedQueue<>();
        try (WireClient again = WireClient.login(server.port(), toby, pages::add)) {
            again.ok(Js.op("msg.history").put("conv", dm).put("before", 0).put("limit", 50));
            JsonObject page = pages.stream().filter(o -> "history".equals(Js.str(o, "op", ""))).findFirst().orElseThrow();
            assertEquals(List.of("Vorher", "Nachher"), Js.list(page, "messages", m -> Js.str(m, "text", "")));
        }
    }

    private void attack(Stranger stranger, WireClient witness) throws Exception {
        List<Future<?>> pairs = new ArrayList<>();
        for (int i = 0; i < PAIRS; i++) {
            int n = i;
            pairs.add(threads.submit(() -> {
                Attacker a = new Attacker(2 * n);
                Attacker b = new Attacker(2 * n + 1);
                a.mate = b;
                b.mate = a;
                a.wire.ok(Js.op("friend.request").put("name", b.self.name));
                b.wire.ok(Js.op("friend.accept").put("uuid", a.self.uuid));
                a.group = Js.str(a.wire.ok(Js.op("group.create").put("name", "Gruppe " + n)), "id", "");
                a.wire.ok(Js.op("group.add").put("id", a.group).put("uuid", b.self.uuid));
                a.role = Js.str(a.wire.ok(Js.op("group.role.save").put("id", a.group)
                        .put("role", Js.obj().put("name", "Rolle").json())), "id", "");
                b.group = a.group;
                b.role = a.role;
                a.wire.ok(Js.object(a.fill(REQUESTS.stream().filter(r -> r.contains("msg.send")).findFirst().orElseThrow(), stranger)));
                b.wire.ok(Js.op("msg.send").put("conv", Conv.group(b.group)).put("text", "Hallo Gruppe").put("nonce", "group"));
                // an encrypted group with both
                for (Attacker x : List.of(a, b)) {
                    x.wire.ok(Js.object(x.fill("{'op':'device.hello','device':'$device','sig':'$hello'}", stranger)));
                    x.wire.ok(Js.op("mls.sync"));
                }
                String chat = E2ee.hex(E2ee.random(16));
                a.chat = chat;
                b.chat = chat;
                String to = "{'op':'%s','chat':'$chat','id':'$mlsid','group':'$secret',%s}";
                a.wire.ok(Js.object(a.fill(to.formatted("mls.create", "'members':['$device']"), stranger)));
                a.wire.ok(Js.object(a.fill(to.formatted("mls.commit", "'epoch':1,'commit':'$random','act':{'invite':'$mate'}"), stranger)));
                b.wire.ok(Js.op("group.accept").put("id", chat));
                a.wire.ok(Js.object(a.fill(to.formatted("mls.commit", "'epoch':2,'commit':'$random','add':['" + b.pc.device(E2ee.GAME)
                        + "'],'welcome':'$random'"), stranger)));
                a.epoch = 3;
                b.epoch = 3;
                for (int r = 0; r < ROUNDS; r++) {
                    a.attack(stranger);
                    b.attack(stranger);
                }
                a.wire.close();
                b.wire.close();
                return null;
            }));
        }
        for (Future<?> f : pairs) {
            // somebody else is answered all the time
            while (true) {
                witness.sync();
                try {
                    f.get(200, TimeUnit.MILLISECONDS);
                    break;
                } catch (TimeoutException e) {
                    // still at it
                }
            }
        }
    }

    private WireClient login(Profile p) throws IOException {
        WireClient c = WireClient.login(server.port(), p, o -> { });
        open.add(c);
        return c;
    }

    private static long message(Queue<JsonObject> told, String text) {
        long[] id = new long[1];
        SocialServerTest.await(() -> told.stream().anyMatch(o -> {
            JsonObject m = Js.obj(o, "message");
            id[0] = Js.num(m, "id", 0);
            return "msg".equals(Js.str(o, "op", "")) && text.equals(Js.str(m, "text", ""));
        }), text);
        return id[0];
    }

    /** What the server stores about a player, as a new login shows it; lists in a fixed order. */
    private Map<String, String> parts(Profile p) throws IOException {
        Map<String, String> parts = new TreeMap<>();
        Queue<JsonObject> told = new ConcurrentLinkedQueue<>();
        try (WireClient c = WireClient.open(server.port(), told::add)) {
            JsonObject welcome = c.login(p, "launcher", TestPlayer.CAPS);
            c.sync(); // these two come right after the welcome
            for (JsonObject o : told) {
                if (List.of("privacy", "friend.meta").contains(Js.str(o, "op", ""))) {
                    parts.put(Js.str(o, "op", ""), sorted(o).toString());
                }
            }
            assertTrue(parts.keySet().containsAll(List.of("privacy", "friend.meta")), parts.toString());
            for (String part : List.of("friends", "requests", "groups", "conversations", "blocked", "encryptedGroups", "groupInvites")) {
                List<String> items = new ArrayList<>();
                for (JsonObject o : Js.list(welcome, part, x -> x)) {
                    o.remove("presence"); // depends on who is connected
                    o.remove("lastSeen"); // asking for the parts is a visit itself; InvisibleTest compares this one
                    items.add(o.toString());
                }
                Collections.sort(items);
                parts.put(part, String.join("\n", items));
            }
            parts.put("settings", String.valueOf(welcome.get("settings")));
            JsonObject keys = Js.obj(welcome, "e2ee"); // without what is only of this connection or ends by itself
            parts.put("keys", keys.get("identity") + " " + keys.get("reset") + " " + keys.get("recovery"));
        }
        return parts;
    }

    /** The same with all names and entries in a fixed order. */
    private static JsonElement sorted(JsonElement e) {
        if (e.isJsonObject()) {
            JsonObject o = new JsonObject();
            new TreeMap<>(e.getAsJsonObject().asMap()).forEach((k, v) -> o.add(k, sorted(v)));
            return o;
        }
        if (e.isJsonArray()) {
            JsonArray a = new JsonArray();
            e.getAsJsonArray().asList().stream().map(ProtocolFuzzTest::sorted).sorted(java.util.Comparator.comparing(JsonElement::toString))
                    .forEach(a::add);
            return a;
        }
        return e;
    }

    // ------------------------------------------------------------------ broken values

    private record Slot(JsonObject in, String key) {
    }

    private static void slots(JsonElement e, List<Slot> into) {
        if (e.isJsonObject()) {
            for (Map.Entry<String, JsonElement> x : e.getAsJsonObject().entrySet()) {
                into.add(new Slot(e.getAsJsonObject(), x.getKey()));
                slots(x.getValue(), into);
            }
        } else if (e.isJsonArray()) {
            e.getAsJsonArray().forEach(x -> slots(x, into));
        }
    }

    /** The request with one to three fields missing or broken; the operation itself mostly stays. */
    private static JsonObject broken(JsonObject valid, Attacker by, Stranger stranger) {
        Random r = by.random;
        List<String> ids = List.of(stranger.uuid, stranger.group, stranger.conv, Conv.group(stranger.group),
                Long.toString(stranger.message), by.self.uuid, by.mate.self.uuid, by.group, by.role, Conv.group(by.group),
                Conv.dm(by.self.uuid, stranger.uuid), "owner", "member");
        JsonObject o = valid.deepCopy();
        for (int i = 1 + r.nextInt(3); i > 0; i--) {
            List<Slot> slots = new ArrayList<>();
            slots(o, slots);
            slots.removeIf(s -> s.key.equals("op") && r.nextInt(20) != 0);
            if (slots.isEmpty()) {
                break;
            }
            Slot s = slots.get(r.nextInt(slots.size()));
            if (r.nextInt(6) == 0) {
                s.in.remove(s.key);
            } else {
                s.in.add(s.key, garbage(r, 0, ids));
            }
        }
        return ascii(o).length() > LONGEST ? valid : o;
    }

    private static JsonElement garbage(Random r, int depth, List<String> ids) {
        return switch (r.nextInt(20)) {
            case 0 -> JsonNull.INSTANCE;
            case 1 -> new JsonPrimitive(r.nextBoolean());
            case 2 -> new JsonPrimitive(List.of(0L, -1L, 1L, Long.MAX_VALUE, Long.MIN_VALUE, 1L << 31, 1L << 53).get(r.nextInt(7)));
            case 3 -> new JsonPrimitive(new BigDecimal(r.nextBoolean() ? "1E+999999999" : "-1E-999999999"));
            case 4 -> new JsonPrimitive(new BigInteger("9".repeat(1 + r.nextInt(400))));
            case 5 -> new JsonPrimitive(List.of(0.5, -0.0, Double.NaN, Double.NEGATIVE_INFINITY, Double.MAX_VALUE).get(r.nextInt(5)));
            case 6 -> new JsonPrimitive("");
            case 7 -> new JsonPrimitive("\u0000\u0001\b\r\n\t\u001b[31m\u007f\u0085\u2028");
            case 8 -> new JsonPrimitive("\ud800x\udc00\ud83d"); // halves of characters
            case 9 -> new JsonPrimitive("\u202e\u200b\ufeff§kText§\ud83d\ude00\ue000\uffff");
            case 10 -> new JsonPrimitive("x".repeat(20_000));
            case 11 -> new JsonPrimitive("\ud83d\ude00 \n".repeat(1 + r.nextInt(600)));
            case 12 -> nested(r.nextBoolean(), 80); // three in each other are still less than the 255 the parser takes
            case 13 -> {
                JsonArray a = new JsonArray();
                for (int i = depth > 0 ? 3 : r.nextInt(300); i > 0; i--) {
                    a.add(depth > 0 ? JsonNull.INSTANCE : r.nextInt(3) == 0 ? new JsonPrimitive(ids.get(r.nextInt(ids.size())))
                            : small(garbage(r, 1, ids)));
                }
                yield a;
            }
            case 14 -> new JsonPrimitive(List.of("'; DROP TABLE users; --", "%s%n{0}{1}", "../../state", "dm:|", "g:", "invisible", "none")
                    .get(r.nextInt(7)));
            case 15 -> new JsonPrimitive(String.format("%016x%016X", r.nextLong(), r.nextLong()));
            case 16 -> new JsonPrimitive("dm:" + ids.get(0) + ":" + ids.get(r.nextInt(ids.size())));
            default -> new JsonPrimitive(ids.get(r.nextInt(ids.size()))); // of others or of the wrong kind
        };
    }

    /** Keeps a list of values from growing beyond a frame. */
    private static JsonElement small(JsonElement e) {
        return e.toString().length() > 100 ? JsonNull.INSTANCE : e;
    }

    private static JsonElement nested(boolean arrays, int depth) {
        JsonElement e = JsonNull.INSTANCE;
        for (int i = 0; i < depth; i++) {
            if (arrays) {
                JsonArray a = new JsonArray();
                a.add(e);
                e = a;
            } else {
                JsonObject o = new JsonObject();
                o.add("id", e);
                e = o;
            }
        }
        return e;
    }

    /** As JSON with escapes: halves of characters would not survive the way as UTF-8. */
    private static String ascii(JsonObject o) {
        String s = o.toString();
        StringBuilder b = new StringBuilder(s.length() + 16);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < 0x7F) {
                b.append(c);
            } else {
                b.append(String.format("\\u%04x", (int) c));
            }
        }
        return b.toString();
    }

    // ------------------------------------------------------------------ broken connections

    /** What is no request at all ends the connection it came on, and only that one. */
    @Test
    void whatIsNoRequestEndsOnlyItsOwnConnection() throws Exception {
        start(() -> new FileStore(data));
        WireClient witness = login(SocialServerTest.MAX);
        List<String> texts = List.of("", "null", "42", "[]", "\"op\"", "{", "{\"op\":", "{} {}", "}", "[".repeat(5000),
                "{\"op\":".repeat(5000),
                "{\"op\":\"friend.request\",\"rid\":1,\"name\":" + "[".repeat(300) + "]".repeat(300) + "}", // complete, but too deep
                "{\"op\":\"presence\"".repeat(10));
        for (int i = 0; i < texts.size(); i++) {
            try (WireClient c = WireClient.login(server.port(), attacker(i), o -> { })) {
                c.send(texts.get(i));
                assertTrue(c.awaitClosed().startsWith("1007"), texts.get(i));
            }
            witness.sync();
        }
        int ff = 0xFF;
        List<int[]> frames = List.of(
                new int[]{0x81, 0x02, '{', '}'}, // not masked
                new int[]{0xF1, 0x80, 0, 0, 0, 0}, // reserved bits
                new int[]{0x82, 0x81, 0, 0, 0, 0, 1}, // not a text
                new int[]{0x80, 0x80, 0, 0, 0, 0}, // the end of nothing
                new int[]{0x81, 0x82, 0, 0, 0, 0, 0xC3, 0x28}, // not UTF-8
                new int[]{0x81, 0xFF, 0, 0, 0, 0, 0, 12, 0, 1, 0, 0, 0, 0}, // longer than allowed
                new int[]{0x81, 0xFF, 0x7F, ff, ff, ff, ff, ff, ff, ff, 0, 0, 0, 0},
                new int[]{0x81, 0xFF, ff, ff, ff, ff, ff, ff, ff, ff, 0, 0, 0, 0}); // negative as a signed number
        for (int i = 0; i < frames.size(); i++) {
            byte[] bytes = new byte[frames.get(i).length];
            for (int k = 0; k < bytes.length; k++) {
                bytes[k] = (byte) frames.get(i)[k];
            }
            try (WireClient c = WireClient.login(server.port(), attacker(100 + i), o -> { })) {
                c.raw(bytes);
                c.awaitClosed();
            }
            witness.sync();
        }
        assertFalse(witness.isClosed());
    }

    /** Before the login only the two messages of it count; a broken one is refused or ends the connection. */
    @Test
    void brokenLoginsAreRefused() throws Exception {
        start(() -> new FileStore(data));
        WireClient witness = login(SocialServerTest.MAX);
        Random r = new Random(SEED);
        List<String> ids = List.of(SocialServerTest.MAX.uuid, "launcher", "1", "CuzImMax");
        for (int i = 0; i < 80; i++) {
            JsonObject hello = Js.op("hello").put("v", Rules.PROTOCOL).put("profile", attacker(i).json()).put("client", "game")
                    .put("version", "0.4.6").json();
            List<Slot> slots = new ArrayList<>();
            slots(hello, slots);
            Slot s = slots.get(i % slots.size());
            if (i < slots.size()) {
                s.in.remove(s.key);
            } else {
                s.in.add(s.key, garbage(r, 0, ids));
            }
            String text = ascii(hello);
            if (text.length() > LONGEST) {
                continue;
            }
            try (WireClient c = WireClient.open(server.port(), o -> { })) {
                c.send(text);
                String op = Js.str(c.nextOfLogin(), "op", "");
                assertTrue(Arrays.asList("challenge", "rejected", "closed").contains(op), op);
                if (op.equals("challenge")) {
                    // nothing else is possible before the proof
                    c.send("{\"op\":\"msg.search\",\"q\":\"hallo\",\"rid\":1}");
                }
                assertTrue(c.awaitClosed().startsWith("1008"), () -> c.awaitClosed() + " for " + WireClient.cut(text));
            }
        }
        witness.sync();
        assertEquals(1, server.onlineUsers(), "nobody got in");
    }
}
