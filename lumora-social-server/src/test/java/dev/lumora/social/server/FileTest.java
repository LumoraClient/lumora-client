package dev.lumora.social.server;

import com.google.gson.JsonObject;
import dev.lumora.social.Js;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.io.IOException;
import java.net.InetAddress;
import java.net.Socket;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Encrypted files of messages: who may send how much, and that nothing stays that nobody needs. */
@Timeout(120)
class FileTest extends DeviceFixture {
    private static final long TICKET = FileService.ticketMs;
    private static final String NONE = "a".repeat(32);

    private static final long GRACE = FileService.graceMs;

    @AfterEach
    void standardFiles() {
        FileService.graceMs = GRACE;
        FileService.ticketMs = TICKET;
    }

    private static JsonObject announce(byte[] file) {
        return Js.op("file.new").put("size", file.length).put("hash", E2ee.b64(KeyFormat.sha256(file))).json();
    }

    /** Sends a file; its ID. */
    private String upload(TestPlayer p, byte[] file) throws Exception {
        JsonObject o = TestPc.ok(p, announce(file));
        String id = Js.str(o, "id", "");
        assertEquals(204, transfer("PUT", id, Js.str(o, "ticket", ""), file).statusCode());
        return id;
    }

    private HttpResponse<byte[]> download(TestPlayer p, String id) throws Exception {
        return transfer("GET", id, Js.str(p.ok("{'op':'file.open','id':'" + id + "'}"), "ticket", ""), null);
    }

    private FileService files() {
        return ((SocialAdmin) api).hub.files;
    }

    private long onDisk() throws IOException {
        try (Stream<Path> all = Files.walk(data.resolve("files"))) {
            return all.filter(Files::isRegularFile).count();
        }
    }

    private static long mb(int n) {
        return FileService.sealed((long) n << 20);
    }

    @Test
    void whatIsSentComesBack() throws Exception {
        startWithFiles();
        TestPlayer max = connect(MAX);
        TestPlayer toby = connect(TOBY);
        assertTrue(max.welcome.get("caps").toString().contains("\"files\""));
        assertEquals(25, Js.num(Js.obj(max.welcome, "limits"), "fileSize", 0));
        byte[] file = E2ee.random((int) FileService.sealed(100_000));
        String id = upload(max, file);
        HttpResponse<byte[]> got = download(toby, id);
        assertEquals(200, got.statusCode());
        assertArrayEquals(file, got.body());
        assertEquals("application/octet-stream", got.headers().firstValue("Content-Type").orElse(""));
        // it is still there after a restart, and what does not belong there is gone
        Files.writeString(data.resolve("files").resolve(id.substring(0, 2)).resolve("left.tmp"), "x");
        stopHttp();
        stop();
        startWithFiles();
        assertEquals(1, onDisk());
        assertArrayEquals(file, download(connect(TOBY), id).body());
        String export = api.export(MAX.uuid).toString();
        assertTrue(export.contains(id), export);
        assertFalse(api.export(TOBY.uuid).toString().contains(id));
    }

    @Test
    void aTicketIsForOneTransferOfOneFile() throws Exception {
        startWithFiles();
        TestPlayer max = connect(MAX);
        byte[] file = E2ee.random(528);
        JsonObject o = TestPc.ok(max, announce(file));
        String id = Js.str(o, "id", "");
        String ticket = Js.str(o, "ticket", "");
        assertEquals(401, transfer("PUT", id, null, file).statusCode());
        assertEquals(401, transfer("PUT", id, "f".repeat(64), file).statusCode());
        assertEquals(404, transfer("PUT", "../" + id, ticket, file).statusCode());
        assertEquals(404, transfer("PUT", "..%2F" + id, ticket, file).statusCode());
        assertEquals(204, transfer("PUT", id, ticket, file).statusCode());
        assertEquals(401, transfer("PUT", id, ticket, file).statusCode(), "used");
        assertEquals(401, transfer("GET", id, ticket, null).statusCode());

        String other = upload(max, file);
        String open = Js.str(max.ok("{'op':'file.open','id':'" + id + "'}"), "ticket", "");
        assertEquals(401, transfer("GET", other, open, null).statusCode(), "of another file");
        assertEquals(401, transfer("GET", id, open, null).statusCode(), "and then it is gone");
        String wrong = Js.str(max.ok("{'op':'file.open','id':'" + id + "'}"), "ticket", "");
        assertEquals(401, transfer("PUT", id, wrong, file).statusCode(), "only to read");
        assertArrayEquals(file, download(max, id).body(), "nobody changed it");

        FileService.ticketMs = 1;
        String late = Js.str(max.ok("{'op':'file.open','id':'" + id + "'}"), "ticket", "");
        Thread.sleep(20);
        assertEquals(401, transfer("GET", id, late, null).statusCode());
        assertEquals("file.gone", max.code("{'op':'file.open','id':'" + NONE + "'}"));
        assertEquals("chat.invalid", max.code("{'op':'file.open','id':'../x'}"));
    }

    @Test
    void onlyWhatWasAnnouncedIsTaken() throws Exception {
        startWithFiles();
        TestPlayer max = connect(MAX);
        byte[] file = E2ee.random(4112);
        for (byte[] other : List.of(Arrays.copyOf(file, 4111), Arrays.copyOf(file, 4113), E2ee.random(4112), new byte[0])) {
            JsonObject o = TestPc.ok(max, announce(file));
            int status = transfer("PUT", Js.str(o, "id", ""), Js.str(o, "ticket", ""), other).statusCode();
            assertTrue(status == 400 || status == 413, "" + status);
            assertEquals("file.gone", max.code("{'op':'file.open','id':'" + Js.str(o, "id", "") + "'}"));
        }
        assertEquals(0, onDisk());
    }

    @Test
    void thereIsALimitForEverything() throws Exception {
        startWithFiles();
        TestPlayer max = connect(MAX);
        TestPlayer toby = connect(TOBY);
        String hash = E2ee.b64(E2ee.random(32));
        String ask = "{'op':'file.new','size':%d,'hash':'" + hash + "'}";
        assertEquals("chat.invalid", max.code(ask.formatted(527)));
        assertEquals("chat.invalid", max.code("{'op':'file.new','size':528,'hash':'x'}"));
        assertEquals("file.too_large", max.code(ask.formatted(mb(25) + 1)));
        TestLimits.set(api, "files.size.max", 2);
        assertEquals("file.too_large", max.code(ask.formatted(mb(2) + 1)));
        TestLimits.set(api, "files.day.max", 5);
        max.ok(ask.formatted(mb(2)));
        max.ok(ask.formatted(mb(2)));
        assertEquals("file.day_full", max.code(ask.formatted(mb(2))));
        max.ok(ask.formatted(mb(1)));
        assertEquals("ok", toby.code(ask.formatted(mb(2))), "each has their own");

        // what came to nothing does not count, but what was sent does, also after it was deleted
        byte[] file = E2ee.random((int) mb(2));
        JsonObject o = TestPc.ok(toby, announce(file));
        assertEquals(400, transfer("PUT", Js.str(o, "id", ""), Js.str(o, "ticket", ""), new byte[9]).statusCode());
        String id = upload(toby, file);
        toby.ok("{'op':'file.drop','ids':['" + id + "']}");
        assertEquals("file.gone", toby.code("{'op':'file.open','id':'" + id + "'}"));
        assertEquals("file.day_full", toby.code(ask.formatted(mb(2))));

        TestLimits.set(api, "files.downloads.day.max", 10);
        TestPlayer sarah = connect(SARAH);
        String small = upload(sarah, file);
        for (int i = 0; i < 5; i++) {
            toby.ok("{'op':'file.open','id':'" + small + "'}");
        }
        assertEquals("file.downloads_full", toby.code("{'op':'file.open','id':'" + small + "'}"));
        TestLimits.set(api, "files.total.max", 1);
        TestLimits.set(api, "files.day.max", 10_000);
        TestLimits.set(api, "files.size.max", 25);
        String code = "ok";
        for (int i = 0; i < 60 && code.equals("ok"); i++) {
            code = (i % 3 == 0 ? max : i % 3 == 1 ? toby : sarah).code(ask.formatted(mb(25)));
        }
        assertEquals("file.server_full", code);
    }

    @Test
    void nothingStaysThatNobodyNeeds() throws Exception {
        startWithFiles();
        TestPlayer max = connect(MAX);
        TestPlayer toby = connect(TOBY);
        byte[] file = E2ee.random(1040);
        String id = upload(max, file);
        String kept = upload(max, file);
        toby.ok("{'op':'file.drop','ids':['" + id + "']}");
        assertArrayEquals(file, download(toby, id).body(), "only its owner deletes it");
        max.ok("{'op':'file.drop','ids':['" + id + "','" + NONE + "','x']}");
        assertEquals("file.gone", toby.code("{'op':'file.open','id':'" + id + "'}"));
        files().clean();
        assertEquals(1, onDisk());
        // one that was announced and never came
        FileService.ticketMs = 1;
        TestPc.ok(max, announce(file));
        Thread.sleep(20);
        files().clean();
        assertEquals(1, onDisk());

        long grace = DeletionService.graceMs;
        DeletionService.graceMs = 50;
        try {
            api.requestDeletion(MAX.uuid);
            SocialServerTest.await(() -> api.me(MAX.uuid) == null, "the deletion");
        } finally {
            DeletionService.graceMs = grace;
        }
        assertEquals("file.gone", toby.code("{'op':'file.open','id':'" + kept + "'}"));
        files().clean();
        assertEquals(0, onDisk());
        assertEquals(List.of(), store.files());
    }

    /** Transfers that hardly move: they neither keep out others nor last for ever. */
    @Test
    void slowTransfersDoNotKeepOutOthers() throws Exception {
        startWithFiles();
        TestPlayer max = connect(MAX);
        TestPlayer toby = connect(TOBY);
        byte[] file = E2ee.random(528);
        FileService.graceMs = 60_000;
        List<Socket> slow = new ArrayList<>();
        try {
            for (int i = 0; i < 8; i++) {
                if (i == 7) {
                    FileService.graceMs = 1000;
                }
                JsonObject o = TestPc.ok(max, announce(file));
                Socket s = new Socket(InetAddress.getLoopbackAddress(), http.port());
                slow.add(s);
                s.setSoTimeout(20_000);
                s.getOutputStream().write(("PUT /api/v1/social/files/" + Js.str(o, "id", "") + " HTTP/1.1\r\nHost: x\r\nContent-Length: 528\r\n"
                        + "Authorization: Bearer " + Js.str(o, "ticket", "") + "\r\n\r\nx").getBytes(StandardCharsets.US_ASCII));
                int n = i + 1;
                SocialServerTest.await(() -> files().transfers() == n, "transfer " + n);
            }
            JsonObject o = TestPc.ok(max, announce(file));
            assertEquals(503, transfer("PUT", Js.str(o, "id", ""), Js.str(o, "ticket", ""), file).statusCode());
            assertEquals(200, download(toby, upload(toby, file)).statusCode(), "nobody else notices");
            // the last one has less time: its connection ends, and its place is free
            assertEnded(slow.get(7));
            SocialServerTest.await(() -> files().transfers() == 7, "a free place");
            upload(max, file);
        } finally {
            for (Socket s : slow) {
                s.close();
            }
        }
        SocialServerTest.await(() -> files().transfers() == 0, "all of them to end");
    }

    private static void assertEnded(Socket s) throws IOException {
        try {
            assertEquals(-1, s.getInputStream().read());
        } catch (java.net.SocketTimeoutException e) {
            throw new AssertionError("still open", e);
        } catch (IOException e) {
            // reset
        }
    }

    /** Whoever reports a message with a file shows the moderation both, and the writer cannot take it back any more. */
    @Test
    void aReportedFileStays() throws Exception {
        startWithFiles();
        TestPlayer max = connect(MAX);
        TestPlayer toby = connect(TOBY);
        connect(MOD).close();
        rank(MOD, "team");
        ((SocialAdmin) api).hub.accounts.refresh();
        byte[] file = E2ee.random(528);
        String id = upload(max, file);
        String other = upload(max, file);
        long at = System.currentTimeMillis();
        byte[] content = new KeyFormat.Bytes().u8(1).u8(1).add(E2ee.random(48)).u8(0).add(new byte[16]).u8(0)
                .u8(1).id(id).add(E2ee.random(32)).add(KeyFormat.sha256(file)).u32(500).u8(0).u32(0).u8(0).u8(5).add(ChatTest.bytes("a.txt"))
                .u8(0).u8(0).u8(0).get();
        Hub hub = ((SocialAdmin) api).hub;
        byte[] proof = hub.franking.proof(Franking.value(content), dev.lumora.social.Conv.dm(MAX.uuid, TOBY.uuid), MAX.uuid, at);
        toby.ok(Js.op("report").put("uuid", MAX.uuid).put("reason", "spam").put("text", "")
                .put("messages", Js.array(List.of(proof), p -> Js.obj().put("content", E2ee.b64(content)).put("at", at)
                        .put("stamp", E2ee.b64(Arrays.copyOfRange(p, 32, 64))).json())).toString());
        max.ok("{'op':'file.drop','ids':['" + id + "','" + other + "']}");

        JsonObject shown = Js.list(api.reports(MOD.uuid, true, Long.MAX_VALUE), "reports", x -> x).get(0);
        JsonObject said = Js.list(shown, "messages", x -> x).get(0);
        assertEquals("a.txt", Js.str(Js.list(said, "files", x -> x).get(0), "name", ""));
        long number = Js.num(shown, "id", 0);
        JsonObject ticket = api.reportedFile(MOD.uuid, number, id);
        assertArrayEquals(file, transfer("GET", id, Js.str(ticket, "ticket", ""), null).body());
        assertEquals(null, api.reportedFile(MOD.uuid, number, other), "only what is part of it");
        assertEquals(null, api.reportedFile(MOD.uuid, number + 1, id));
        refused("not_allowed", () -> api.reportedFile(TOBY.uuid, 1, id));
        stopHttp();
        stop();
        startWithFiles();
        assertTrue(store.files().get(0).held());
    }

    @Test
    void withoutAPlaceThereAreNoFiles() throws Exception {
        start();
        TestPlayer max = connect(MAX);
        assertFalse(max.welcome.get("caps").toString().contains("\"files\""));
        assertEquals("file.off", max.code(announce(new byte[528]).toString()));
        assertEquals("file.off", max.code("{'op':'file.open','id':'" + NONE + "'}"));
    }

    /** The same numbers as in file.rs. */
    @Test
    void sizesAreRounded() {
        assertEquals(528, FileService.sealed(1));
        assertEquals(528, FileService.sealed(512));
        for (long n : new long[]{513, 10_000, 1_000_000, 3_333_333, 25 << 20}) {
            long s = FileService.sealed(n) - 16;
            assertTrue(s >= n && s <= n * 1.12, n + ": " + s);
            assertEquals(s + 16, FileService.sealed(s));
        }
    }
}
