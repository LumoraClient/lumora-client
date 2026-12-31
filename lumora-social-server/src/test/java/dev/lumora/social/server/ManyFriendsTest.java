package dev.lumora.social.server;

import dev.lumora.social.Js;
import dev.lumora.social.model.Profile;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** As many friends as the limit allows, all of them online: whatever one player does goes to all of them. */
@Tag("load")
class ManyFriendsTest extends ServerFixture {
    private static final Profile POPULAR = new Profile("f".repeat(32), "Popular");
    private static final long SLOWEST_MS = 2000;

    /** Every client has an address of its own, as behind the proxy. */
    @Override
    void start() throws Exception {
        store = new Breakable(open());
        server = Main.start(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), store, null, true, true);
        api = server.hub();
    }

    @Test
    @Timeout(240)
    void theLastFriendHearsOfItSoonToo() throws Exception {
        start();
        TestLimits.raise(api);
        int most = (int) LimitService.Limit.FRIENDS.standard();
        List<WireClient> friends = new ArrayList<>();
        ConcurrentLinkedQueue<CountDownLatch> hears = new ConcurrentLinkedQueue<>();
        try (TestPlayer popular = TestPlayer.login(server.port(), POPULAR)) {
            for (int i = 0; i <= most; i++) {
                Profile p = new Profile(String.format("%032x", 0x500f0000L + i), "Friend" + i);
                WireClient c = WireClient.login(server.port(), p, o -> {
                    if ("presence".equals(Js.str(o, "op", "")) && POPULAR.uuid.equals(Js.str(o, "uuid", ""))) {
                        hears.forEach(CountDownLatch::countDown);
                    }
                });
                friends.add(c);
                c.ok(Js.op("friend.request").put("name", POPULAR.name).json());
                String accept = "{'op':'friend.accept','uuid':'" + p.uuid + "'}";
                if (i < most) {
                    popular.ok(accept);
                } else {
                    assertEquals("friend.list_full", popular.code(accept));
                }
            }
            for (String mode : List.of("invisible", "online", "invisible", "online")) {
                CountDownLatch all = new CountDownLatch(most);
                hears.clear();
                hears.add(all);
                long start = System.nanoTime();
                popular.ok("{'op':'settings.set','presenceMode':'" + mode + "'}");
                assertTrue(all.await(30, TimeUnit.SECONDS), all.getCount() + " friends never heard of " + mode);
                long ms = (System.nanoTime() - start) / 1_000_000;
                System.out.println("ManyFriendsTest: " + mode + " reached " + most + " friends after " + ms + " ms");
                assertTrue(ms < SLOWEST_MS, mode + " took " + ms + " ms");
            }
            long start = System.nanoTime();
            try (TestPlayer again = TestPlayer.login(server.port(), POPULAR)) {
                assertEquals(most, Js.list(again.welcome, "friends", x -> x).size());
            }
            assertTrue((System.nanoTime() - start) / 1_000_000 < SLOWEST_MS, "the login of somebody with many friends");
        } finally {
            friends.forEach(WireClient::close);
        }
    }
}
