package dev.lumora.social.e2ee;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.lumora.social.Js;
import dev.lumora.social.Rules;
import dev.lumora.social.SocialClient;
import dev.lumora.social.SocialText;

import java.io.FileOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.UserDefinedFileAttributeView;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;

/**
 * Files of encrypted messages: encrypted here, given to the server with a ticket that is good for one time, and the way back.
 * The server learns neither name nor kind, and keys never leave the library except into the message itself. Nothing of a file
 * is written to the disk unless the player saves it. Everything happens on two threads of its own.
 */
public final class ChatFiles implements AutoCloseable {
    /** Named by both sides that know files. */
    public static final String CAP = "files";
    /** Files of one message. */
    public static final int MAX = 10;
    /** Megabytes of one file, whatever the server allows. */
    public static final int MEGABYTES_MAX = 25;
    /** Pictures up to this size are loaded without being asked for. */
    public static final long LOAD_ALONE = 10L << 20;
    private static final String ROUTE = "/api/v1/social/files/";
    /** So long one file may take. */
    private static final long TIME_MAX_S = 300;
    private static final long ANSWER_MAX_S = 60;

    /** The part of the library that needs no account; tests have their own. */
    interface Cipher {
        /** {@code u32 length · what the message says about it, JSON in UTF-8 · the encrypted file} */
        byte[] seal(byte[] name, byte[] data) throws E2eeException;

        /** @param picture only a picture, without anything else in it */
        byte[] open(byte[] file, byte[] data, boolean picture) throws E2eeException;
    }

    private static final Cipher NATIVE = new Cipher() {
        @Override
        public byte[] seal(byte[] name, byte[] data) throws E2eeException {
            return Native.sealFile(name, data);
        }

        @Override
        public byte[] open(byte[] file, byte[] data, boolean picture) throws E2eeException {
            return Native.openFile(file, data, picture);
        }
    };

    private final Chats chats;
    private final Function<JsonObject, CompletableFuture<JsonObject>> server;
    private final HttpClient http;
    private final URI base;
    private final Cipher cipher;
    private final ThreadPoolExecutor pool;

    /** @param server of the connection; the files are at the same one */
    public ChatFiles(Chats chats, Function<JsonObject, CompletableFuture<JsonObject>> call, HttpClient http, URI server) {
        this(chats, call, http, base(server, System.getProperty("lumora.social.files")), NATIVE);
    }

    ChatFiles(Chats chats, Function<JsonObject, CompletableFuture<JsonObject>> call, HttpClient http, URI base, Cipher cipher) {
        this.chats = chats;
        this.server = call;
        this.http = http; // follows no redirects: a ticket goes nowhere else
        this.base = base;
        this.cipher = cipher;
        this.pool = new ThreadPoolExecutor(2, 2, 20, TimeUnit.SECONDS, new LinkedBlockingQueue<>(64), r -> {
            Thread t = new Thread(r, "lumora-social-files");
            t.setDaemon(true);
            return t;
        });
        pool.allowCoreThreadTimeOut(true);
    }

    /** @param byHand of a local test server, which has a port of its own for them */
    static URI base(URI server, String byHand) {
        if (byHand != null && server.getScheme().equals("ws") && byHand.startsWith("http://127.0.0.1:")) {
            return URI.create(byHand);
        }
        return URI.create((server.getScheme().equals("wss") ? "https://" : "http://") + server.getRawAuthority());
    }

    private interface Work<T> {
        T run() throws Exception;
    }

    private <T> CompletableFuture<T> later(Work<T> work) {
        CompletableFuture<T> done = new CompletableFuture<>();
        try {
            Future<?> task = pool.submit(() -> {
                try {
                    done.complete(work.run());
                } catch (SocialClient.SocialException e) {
                    done.completeExceptionally(e);
                } catch (Exception | LinkageError | OutOfMemoryError e) {
                    done.completeExceptionally(failure("file_failed"));
                }
            });
            done.whenComplete((r, e) -> {
                if (done.isCancelled()) {
                    task.cancel(true);
                }
            });
        } catch (RejectedExecutionException busy) {
            done.completeExceptionally(failure("file_failed"));
        }
        return done;
    }

    private static SocialClient.SocialException failure(String code, String... args) {
        return new SocialClient.SocialException(new SocialText("client." + code, List.of(args), "client." + code));
    }

    /** Waits on a thread of this class for an answer; the reason of the server stays what it is. */
    private static <T> T answer(CompletableFuture<T> f) throws Exception {
        try {
            return f.get(ANSWER_MAX_S, TimeUnit.SECONDS);
        } catch (ExecutionException e) {
            SocialText why = SocialClient.SocialException.textOf(e);
            throw why == null ? failure("file_failed") : new SocialClient.SocialException(why);
        }
    }

    /** Waits to the end, also when cancelled by now: files of a message that exists have to stay. */
    private static Void written(CompletableFuture<Void> message) {
        try {
            return message.join();
        } catch (CompletionException e) {
            SocialText why = SocialClient.SocialException.textOf(e);
            throw why == null ? failure("file_failed") : new SocialClient.SocialException(why);
        }
    }

    /**
     * Gives files to the server and then writes the message; when something goes wrong or the result is cancelled, nothing stays there.
     *
     * @param megabytes what the server takes
     * @param link      null without one
     */
    public CompletableFuture<Void> send(String uuid, List<Path> files, int megabytes, String text, String quote, List<String> mentions, Chats.Card link) {
        List<Path> chosen = List.copyOf(files);
        return later(() -> {
            List<String> there = new ArrayList<>();
            try {
                JsonArray all = new JsonArray();
                for (Path file : chosen) {
                    all.add(give(file, Math.min(megabytes, MEGABYTES_MAX), there));
                }
                if (Thread.interrupted()) {
                    throw new InterruptedException();
                }
                return written(chats.say(uuid, text, quote, mentions, link, all));
            } catch (Exception | LinkageError | OutOfMemoryError e) {
                if (!there.isEmpty()) {
                    server.apply(Js.op("file.drop").put("ids", Js.array(there, Js::prim)).json());
                }
                throw e;
            }
        });
    }

    private JsonObject give(Path file, int megabytes, List<String> there) throws Exception {
        String name = file.getFileName().toString();
        long size = Files.size(file);
        if (size > (long) megabytes << 20) {
            throw failure("file_too_large", Integer.toString(megabytes));
        }
        ByteBuffer sealed;
        JsonObject about;
        try {
            sealed = ByteBuffer.wrap(cipher.seal(name.getBytes(StandardCharsets.UTF_8), Files.readAllBytes(file)));
            byte[] json = new byte[sealed.getInt()];
            sealed.get(json);
            about = Js.object(new String(json, StandardCharsets.UTF_8));
        } catch (E2eeException e) {
            throw failure("file_damaged", name);
        }
        JsonObject place = answer(server.apply(Js.op("file.new").put("size", sealed.remaining()).put("hash", Js.str(about, "hash", "")).json()));
        String id = Rules.uuid(Js.str(place, "id", ""));
        if (id == null) {
            throw failure("file_failed");
        }
        there.add(id);
        HttpRequest put = request(id, place).PUT(HttpRequest.BodyPublishers.ofByteArray(sealed.array(), sealed.position(), sealed.remaining())).build();
        if (exchange(put, HttpResponse.BodyHandlers.discarding()).statusCode() != 204) {
            throw failure("file_failed");
        }
        about.addProperty("id", id);
        return about;
    }

    private HttpRequest.Builder request(String id, JsonObject place) {
        return HttpRequest.newBuilder(base.resolve(ROUTE + id)).version(HttpClient.Version.HTTP_1_1).timeout(Duration.ofSeconds(TIME_MAX_S))
                .header("Authorization", "Bearer " + Js.str(place, "ticket", ""));
    }

    private <T> HttpResponse<T> exchange(HttpRequest request, HttpResponse.BodyHandler<T> body) throws Exception {
        CompletableFuture<HttpResponse<T>> answer = http.sendAsync(request, body);
        try {
            return answer.get(TIME_MAX_S, TimeUnit.SECONDS);
        } catch (TimeoutException | InterruptedException e) {
            answer.cancel(true);
            throw e;
        }
    }

    /** A file of a message as it was sent. */
    public CompletableFuture<byte[]> load(Chats.Line m, int index) {
        return later(() -> open(m, index, false));
    }

    /** A picture of a message, only the picture without anything else in it. */
    public CompletableFuture<byte[]> picture(Chats.Line m, int index) {
        return later(() -> open(m, index, true));
    }

    private byte[] open(Chats.Line m, int index, boolean picture) throws Exception {
        JsonObject file = answer(chats.file(m.uuid(), m.id(), index));
        String id = Js.str(file, "id", "");
        JsonObject place = answer(server.apply(Js.op("file.open").put("id", id).json()));
        // encrypted it is at most an eighth longer
        long size = Js.num(file, "size", 0);
        long max = size + size / 8 + 1024;
        HttpResponse<byte[]> got = exchange(request(id, place).GET().build(), i -> {
            long length = i.headers().firstValueAsLong("Content-Length").orElse(-1);
            return i.statusCode() == 200 && length > 0 && length <= max ? HttpResponse.BodySubscribers.ofByteArray()
                    : HttpResponse.BodySubscribers.replacing(new byte[0]);
        });
        if (got.statusCode() == 404) {
            throw new SocialClient.SocialException(new SocialText("file.gone", List.of(), "file.gone"));
        }
        if (got.statusCode() != 200) {
            throw failure("file_failed");
        }
        try {
            return cipher.open(file.toString().getBytes(StandardCharsets.UTF_8), got.body(), picture);
        } catch (E2eeException e) {
            throw failure("file_wrong");
        }
    }

    /** Loads a file and puts it into a folder under its name; one that is there already stays. */
    public CompletableFuture<Path> save(Chats.Line m, int index, Path folder) {
        return later(() -> {
            byte[] data = open(m, index, false);
            Files.createDirectories(folder);
            String name = m.files().get(index).name();
            for (int n = 1; n < 1000; n++) {
                Path to = inside(folder, numbered(name, n));
                try {
                    Files.write(to, data, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
                } catch (FileAlreadyExistsException e) {
                    continue;
                }
                mark(to);
                return to;
            }
            throw failure("file_failed");
        });
    }

    /** The library has cleaned the name already; this only makes sure that it is one. */
    static Path inside(Path folder, String name) throws IOException {
        try {
            Path to = folder.resolve(name).normalize();
            if (folder.normalize().equals(to.getParent())) {
                return to;
            }
        } catch (InvalidPathException e) {
            // below
        }
        throw new IOException("no name of a file");
    }

    static String numbered(String name, int n) {
        int dot = name.lastIndexOf('.');
        int end = dot > 0 ? dot : name.length();
        return n == 1 ? name : name.substring(0, end) + " (" + n + ")" + name.substring(end);
    }

    /** Tells the system that the file came from somebody else: it warns before a program among them is started. */
    private static void mark(Path file) {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        try {
            if (os.startsWith("windows")) {
                try (FileOutputStream zone = new FileOutputStream(file + ":Zone.Identifier")) {
                    zone.write("[ZoneTransfer]\r\nZoneId=3\r\n".getBytes(StandardCharsets.US_ASCII));
                }
            } else if (os.startsWith("mac")) {
                UserDefinedFileAttributeView view = Files.getFileAttributeView(file, UserDefinedFileAttributeView.class);
                if (view != null) {
                    String value = "0081;" + Long.toHexString(System.currentTimeMillis() / 1000) + ";Lumora;";
                    view.write("com.apple.quarantine", ByteBuffer.wrap(value.getBytes(StandardCharsets.US_ASCII)));
                }
            }
        } catch (IOException | RuntimeException e) {
            // a stick without NTFS has no place for it
        }
    }

    @Override
    public void close() {
        pool.shutdownNow();
    }
}
