package dev.lumora.social.server;

import com.google.gson.JsonObject;
import dev.lumora.social.Js;
import dev.lumora.social.model.ChatMessage;
import dev.lumora.social.model.Profile;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** A server that can be started again on the same data, also after a crash. */
abstract class ServerFixture {
    static final Profile MAX = SocialServerTest.MAX;
    static final Profile TOBY = SocialServerTest.TOBY;
    static final Profile SARAH = SocialServerTest.SARAH;
    static final Profile MOD = new Profile("44444444444444444444444444444444", "Moderator");

    /** The store of the server; once broken, nothing is written any more. */
    static final class Breakable implements Persistence {
        private final Persistence to;
        volatile boolean broken;
        /** Changes of keys wait for this; null if they do not. */
        volatile CountDownLatch hold;
        /** The next change of keys is stored, but the server only sees an error. */
        volatile boolean lostAnswer;
        /** Stops only the next one, see {@link #holdNext}. */
        private volatile CompletableFuture<Runnable> next;

        Breakable(Persistence to) {
            this.to = to;
        }

        /** The next change of keys stops before it is stored, until what this gives is run. */
        CompletableFuture<Runnable> holdNext() {
            return next = new CompletableFuture<>();
        }

        private void stop() throws IOException {
            CompletableFuture<Runnable> f = next;
            next = null;
            if (f != null) {
                CountDownLatch go = new CountDownLatch(1);
                f.complete(go::countDown);
                try {
                    if (!go.await(60, TimeUnit.SECONDS)) {
                        throw new IOException("nobody let it go on");
                    }
                } catch (InterruptedException e) {
                    throw new IOException(e);
                }
            }
        }

        private Write breakable(java.util.function.Supplier<Write> w) {
            return broken ? () -> {
                throw new IOException("broken by the test");
            } : w.get();
        }

        @Override
        public State load() throws IOException {
            return to.load();
        }

        @Override
        public Write prepare(State s) {
            return breakable(() -> to.prepare(s));
        }

        @Override
        public Write prepareAll(State s) {
            return breakable(() -> to.prepareAll(s));
        }

        @Override
        public Write prepareMessages(long nextMessageId) {
            return breakable(() -> to.prepareMessages(nextMessageId));
        }

        @Override
        public boolean checkNext(State s) {
            return to.checkNext(s);
        }

        @Override
        public void append(ChatMessage m, String nonce) throws IOException {
            to.append(m, nonce);
        }

        @Override
        public void update(ChatMessage m, Collection<ChatMessage> conversation) throws IOException {
            to.update(m, conversation);
        }

        @Override
        public void deleteConversation(String conv) throws IOException {
            to.deleteConversation(conv);
        }

        @Override
        public Accounts accounts() throws IOException {
            return to.accounts();
        }

        @Override
        public void saveSetting(String key, Long value, String by) throws IOException {
            check();
            to.saveSetting(key, value, by);
        }

        @Override
        public Sanction addSanction(Sanction s) throws IOException {
            check();
            return to.addSanction(s);
        }

        @Override
        public boolean liftSanction(long id, String by, long at) throws IOException {
            check();
            return to.liftSanction(id, by, at);
        }

        @Override
        public List<Sanction> sanctions(String uuid) throws IOException {
            return to.sanctions(uuid);
        }

        @Override
        public void addDeletion(String uuid, Deletion d) throws IOException {
            check();
            to.addDeletion(uuid, d);
        }

        @Override
        public void removeDeletion(String uuid) throws IOException {
            check();
            to.removeDeletion(uuid);
        }

        @Override
        public void deleteAccount(String uuid) {
            to.deleteAccount(uuid);
        }

        @Override
        public void forgetSanctions() throws IOException {
            to.forgetSanctions();
        }

        @Override
        public void addReport(Report r) {
            to.addReport(r);
        }

        @Override
        public List<Report> reports(boolean open, long before, int max) throws IOException {
            check();
            return to.reports(open, before, max);
        }

        @Override
        public Report closeReport(long id, String by, String note, long at) throws IOException {
            check();
            return to.closeReport(id, by, note, at);
        }

        @Override
        public void forgetAudits(long logins, long others) throws IOException {
            to.forgetAudits(logins, others);
        }

        @Override
        public void forgetReports(long time) throws IOException {
            to.forgetReports(time);
        }

        @Override
        public Stored stored(String uuid) throws IOException {
            return to.stored(uuid);
        }

        @Override
        public Map<String, Keyring> keyrings() throws IOException {
            return to.keyrings();
        }

        @Override
        public Keyring keyring(String uuid) throws IOException {
            check();
            return to.keyring(uuid);
        }

        @Override
        public void saveKeyring(String uuid, Keyring before, Keyring after) throws IOException {
            check();
            stop();
            CountDownLatch h = hold;
            try {
                if (h != null && !h.await(30, TimeUnit.SECONDS)) {
                    throw new IOException("held for too long");
                }
            } catch (InterruptedException e) {
                throw new IOException(e);
            }
            to.saveKeyring(uuid, before, after);
            if (lostAnswer) {
                lostAnswer = false;
                throw new IOException("stored, but nobody knows");
            }
        }

        @Override
        public int publish(String device, List<byte[]> packages, byte[] lastResort, long replace, long now, long since)
                throws IOException {
            check();
            return to.publish(device, packages, lastResort, replace, now, since);
        }

        @Override
        public List<Issued> claim(Collection<String> devices, int perDay, long now, long since) throws IOException {
            check();
            return to.claim(devices, perDay, now, since);
        }

        @Override
        public java.util.Set<String> supplied(Collection<String> devices, long since) throws IOException {
            check();
            return to.supplied(devices, since);
        }

        @Override
        public Chats chats() throws IOException {
            return to.chats();
        }

        @Override
        public void saveCircle(String id, Circle c) {
            to.saveCircle(id, c);
        }

        @Override
        public void saveGroup(String conv, ChatGroup g) {
            to.saveGroup(conv, g);
        }

        @Override
        public void addEntry(ChatEntry e, Collection<String> devices) {
            to.addEntry(e, devices);
        }

        @Override
        public void ackEntries(String device, long n) {
            to.ackEntries(device, n);
        }

        @Override
        public void dropEntries(String conv, String device, long n) {
            to.dropEntries(conv, device, n);
        }

        @Override
        public Page entries(String device, long n, int max, int bytes) throws IOException {
            check();
            return to.entries(device, n, max, bytes);
        }

        @Override
        public List<Late> late(long time, int max) throws IOException {
            check();
            return to.late(time, max);
        }

        @Override
        public List<StoredFile> files() throws IOException {
            return to.files();
        }

        @Override
        public void saveFile(StoredFile f) {
            to.saveFile(f);
        }

        @Override
        public void forgetFile(String id) {
            to.forgetFile(id);
        }

        @Override
        public byte[] serverKey(String name) throws IOException {
            return to.serverKey(name);
        }

        @Override
        public Map<String, Integer> packages(Collection<String> devices, long since) throws IOException {
            check();
            return to.packages(devices, since);
        }

        @Override
        public void forgetPackages(long time) throws IOException {
            check();
            to.forgetPackages(time);
        }

        @Override
        public void audit(String actor, String action, String target, String detail) {
            to.audit(actor, action, target, detail);
        }

        @Override
        public void close() {
            to.close();
        }

        private void check() throws IOException {
            if (broken) {
                throw new IOException("broken by the test");
            }
        }
    }

    @TempDir
    Path data;
    Main.Running server;
    Breakable store;
    SocialApi api;
    private final List<RawClient> clients = new ArrayList<>();
    private final Map<String, String> ranks = new HashMap<>();

    @BeforeAll
    static void quiet() {
        SocialServerTest.quiet();
    }

    Persistence open() throws Exception {
        return new FileStore(data);
    }

    void start() throws Exception {
        store = new Breakable(open());
        server = Main.start(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), store, null, true);
        api = server.hub();
    }

    void restart() throws Exception {
        stop();
        start();
    }

    /** The server ends without saving anything more. */
    void crash() throws Exception {
        store.broken = true;
        restart();
    }

    @AfterEach
    void stop() {
        clients.forEach(RawClient::close);
        clients.clear();
        if (server != null) {
            server.close();
            server = null;
        }
    }

    /** The account must have signed in before. */
    void rank(Profile p, String rank) throws Exception {
        ranks.put(p.uuid, rank);
        JsonObject o = new JsonObject();
        ranks.forEach(o::addProperty);
        Files.writeString(data.resolve("ranks.json"), o.toString());
    }

    RawClient login(Profile p) throws Exception {
        RawClient c = RawClient.login(server.port(), p);
        clients.add(c);
        c.await("account");
        return c;
    }

    String rejected(Profile p) throws Exception {
        return Js.str(Js.object(RawClient.rejected(server.port(), p)), "code", "");
    }

    static void befriend(RawClient a, Profile pa, RawClient b, Profile pb) throws Exception {
        a.ok("{\"op\":\"friend.request\",\"name\":\"" + pb.name + "\"}");
        b.ok("{\"op\":\"friend.accept\",\"uuid\":\"" + pa.uuid + "\"}");
    }

    static List<JsonObject> all(RawClient c, String op) {
        return c.received.stream().map(Js::object).filter(o -> op.equals(Js.str(o, "op", ""))).toList();
    }

    static JsonObject last(RawClient c, String op) {
        List<JsonObject> l = all(c, op);
        return l.get(l.size() - 1);
    }

    /** Waits until the newest message of this kind is as expected. */
    static JsonObject awaitLast(RawClient c, String op, Predicate<JsonObject> is) {
        SocialServerTest.await(() -> !all(c, op).isEmpty() && is.test(last(c, op)), op);
        return last(c, op);
    }

    /** The group the player made. */
    static String group(RawClient c, String name) throws Exception {
        c.ok("{\"op\":\"group.create\",\"name\":\"" + name + "\"}");
        return Js.str(Js.obj(awaitLast(c, "group", o -> name.equals(Js.str(Js.obj(o, "group"), "name", ""))), "group"), "id", "");
    }

    static void send(RawClient c, String conv, String text) throws Exception {
        c.ok(message(conv, text));
    }

    static String message(String conv, String text) {
        return Js.op("msg.send").put("conv", conv).put("text", text).put("nonce", "n" + System.nanoTime()).toString();
    }

    static void refused(String code, org.junit.jupiter.api.function.Executable e) {
        assertEquals(code, assertThrows(Hub.Refusal.class, e).getMessage());
    }
}
