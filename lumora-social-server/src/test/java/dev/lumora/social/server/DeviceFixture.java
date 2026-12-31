package dev.lumora.social.server;

import com.google.gson.JsonObject;
import dev.lumora.social.Js;
import dev.lumora.social.model.Profile;
import org.junit.jupiter.api.AfterEach;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertTrue;

/** A server for players with computers and keys, which may be started again after every step. */
abstract class DeviceFixture extends ServerFixture {
    private static final long RESET = DeviceService.resetMs;
    private static final long ACTIVE = DeviceService.activeMs;
    private static final long WAITING = DeviceService.pendingMs;
    private static final long PACKAGE = DeviceService.packageMs;

    private static final HttpClient HTTP = HttpClient.newHttpClient();

    /** What happens to the server after a step. */
    enum Then { NOTHING, RESTART, CRASH }

    Then then = Then.NOTHING;
    private final List<Seat> seats = new ArrayList<>();
    private final List<TestPlayer> players = Collections.synchronizedList(new ArrayList<>());

    /** The launcher or the game of a player, connected whenever it is asked for something. */
    final class Seat {
        final Profile player;
        final TestPc pc;
        final int kind;
        private boolean known;
        private TestPlayer now;

        private Seat(Profile player, TestPc pc, int kind) {
            this.player = player;
            this.pc = pc;
            this.kind = kind;
        }

        TestPlayer on() throws IOException {
            if (now == null) {
                now = connect(player, TestPc.kind(kind));
                if (known) {
                    pc.hello(now, kind);
                }
            }
            return now;
        }

        /** From now on every connection says which device it is. */
        TestPlayer hello() throws IOException {
            if (!known) {
                pc.hello(on(), kind);
                known = true;
            }
            return on();
        }

        /** A fresh connection, with what the server says at its start. */
        TestPlayer again() throws IOException {
            if (now != null) {
                now.close();
                now = null;
            }
            return on();
        }

        /** Its device does not count any more. */
        void lost() {
            known = false;
            now = null;
        }
    }

    Seat seat(Profile player, TestPc pc, int kind) {
        Seat s = new Seat(player, pc, kind);
        seats.add(s);
        return s;
    }

    TestPlayer connect(Profile p, String kind) throws IOException {
        TestPlayer t = TestPlayer.login(server.port(), p, kind, TestPlayer.CAPS);
        players.add(t);
        return t;
    }

    TestPlayer connect(Profile p, List<String> caps) throws IOException {
        TestPlayer t = TestPlayer.login(server.port(), p, "game", caps);
        players.add(t);
        return t;
    }

    /** From a launcher that proves the identity at once. */
    TestPlayer connect(Profile p, TestPc with) throws IOException {
        TestPlayer t = TestPlayer.login(server.port(), p, "launcher", with::login);
        players.add(t);
        return t;
    }

    TestPlayer connect(Profile p) throws IOException {
        return connect(p, "game");
    }

    /** Why a login is refused; the server here only takes connections that name an address, as behind the proxy. */
    @Override
    String rejected(Profile p) throws Exception {
        try (WireClient c = WireClient.open(server.port(), o -> { })) {
            c.logIn(p, "game", TestPlayer.CAPS, null);
            return Js.str(c.expect("rejected"), "code", "");
        }
    }

    /** Files of messages go over it; null if the server takes none. */
    RestApi http;

    /** With a place for files, as in production. */
    void startWithFiles() throws Exception {
        start();
        http = new RestApi(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), null, null, false);
        http.start();
        server.files(data.resolve("files"), http);
    }

    @AfterEach
    void stopHttp() {
        if (http != null) {
            http.close();
            http = null;
        }
    }

    /** One transfer of a file; the status, and what came with it. */
    HttpResponse<byte[]> transfer(String method, String id, String ticket, byte[] body) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + http.port() + "/api/v1/social/files/" + id))
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofByteArray(body));
        if (ticket != null) {
            b.header("Authorization", "Bearer " + ticket);
        }
        return HTTP.send(b.build(), HttpResponse.BodyHandlers.ofByteArray());
    }

    @Override
    void start() throws Exception {
        store = new Breakable(open());
        server = Main.start(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), store, null, true, true);
        api = server.hub();
        TestLimits.raise(api);
        TestLimits.set(api, "connections.max", 16);
    }

    /** Everything confirmed so far has to survive what comes now. */
    void step() throws Exception {
        if (then == Then.NOTHING) {
            return;
        }
        if (then == Then.CRASH) {
            crash();
        } else {
            restart();
        }
    }

    @AfterEach
    void standard() {
        DeviceService.resetMs = RESET;
        DeviceService.activeMs = ACTIVE;
        DeviceService.pendingMs = WAITING;
        DeviceService.packageMs = PACKAGE;
    }

    @Override
    @AfterEach
    void stop() {
        players.forEach(TestPlayer::close);
        players.clear();
        seats.forEach(s -> s.now = null);
        super.stop();
    }

    /** Two friends, stored before anything else happens. */
    void friends(Profile a, Profile b) throws Exception {
        TestPlayer.befriend(connect(a), connect(b));
        restart();
    }

    /** A player with one computer that has the identity. */
    TestPc computer(Profile p, String name) throws IOException {
        TestPc pc = new TestPc(p.uuid, name);
        try (TestPlayer t = connect(p, "launcher")) {
            return pc.create(t);
        }
    }

    /** A further computer, let in by one with the identity. */
    TestPc computer(Profile p, String name, TestPc by) throws IOException {
        TestPc pc = new TestPc(p.uuid, name);
        try (TestPlayer t = connect(p, "launcher")) {
            pc.register(t);
            try (TestPlayer old = connect(p, "launcher")) {
                by.publish(old, by.approve(pending(old), pc.code()));
            }
            if (!pc.accept(TestPc.identityOf(t, p.uuid))) {
                throw new AssertionError("the new computer does not take the list");
            }
        }
        return pc;
    }

    /** The computer does not wait, or not any more. */
    static void refused(TestPlayer on, JsonObject list) throws IOException {
        String code = TestPc.code(on, list);
        assertTrue(code.equals("device.invalid") || code.equals("device.pending_expired"), code);
    }

    static JsonObject pending(TestPlayer t) {
        return Js.obj(TestPc.e2ee(t), "pending");
    }
}
