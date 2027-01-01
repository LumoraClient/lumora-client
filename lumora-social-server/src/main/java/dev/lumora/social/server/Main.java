package dev.lumora.social.server;

import dev.lumora.social.Rules;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.KeyStore;
import java.security.PublicKey;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;

/**
 * Lumora Social server.
 * <pre>
 * java -jar lumora-social-server.jar [--port 25600] [--bind 0.0.0.0] [--data ./lumora-social-data]
 *                                    [--tls-keystore server.p12]   (password in LUMORA_SOCIAL_TLS_PASSWORD)
 *                                    [--dev-auth]                  (only with --bind 127.0.0.1: no Mojang check)
 * </pre>
 * Without {@code --tls-keystore} the server speaks plain WebSocket; clients accept that only on the local network, so
 * a server on the internet needs TLS here or a reverse proxy (Caddy, nginx) in front. See docs/SOCIAL.md.
 */
public final class Main {
    private Main() {
    }

    /** A running server (also used by tests and by the launcher's integration test). */
    public static final class Running implements AutoCloseable {
        private final WsServer ws;
        private final Hub hub;

        Running(WsServer ws, Hub hub) {
            this.ws = ws;
            this.hub = hub;
        }

        public int port() {
            return ws.port();
        }

        public int onlineUsers() {
            return hub.onlineUsers();
        }

        /** The operations clients can send. */
        Set<String> ops() {
            return hub.ops();
        }

        /** For the REST service. */
        SocialApi hub() {
            return hub.admin;
        }

        /** Takes files of encrypted messages, into this folder. */
        void files(Path dir, RestApi http) throws IOException {
            hub.files.open(dir, http);
        }

        /** Worlds can be shared, with the tunnels of their guests on this address; gives the port. */
        public int worlds(InetSocketAddress bind) throws IOException {
            synchronized (hub) {
                hub.worlds.listen(bind);
                return hub.worlds.port();
            }
        }

        @Override
        public void close() {
            hub.worlds.stop();
            ws.close();
            hub.shutdown();
        }
    }

    /** Starts a server on files in {@code data}; {@code dev} skips the Mojang check (tests) and needs a loopback address. */
    public static Running start(InetSocketAddress bind, Path data, SSLContext tls, boolean dev) throws IOException {
        return start(bind, new FileStore(data), tls, dev, false);
    }

    /** Starts a server on the given storage (PostgreSQL in production). */
    static Running start(InetSocketAddress bind, Persistence store, SSLContext tls, boolean dev) throws IOException {
        return start(bind, store, tls, dev, false);
    }

    /** @param behindProxy behind a local reverse proxy: the client address comes from X-Real-IP (loopback only) */
    static Running start(InetSocketAddress bind, Persistence store, SSLContext tls, boolean dev, boolean behindProxy) throws IOException {
        if (dev && !bind.getAddress().isLoopbackAddress()) {
            throw new IllegalArgumentException("--dev-auth only together with --bind 127.0.0.1 (no Mojang check!)");
        }
        State state = store.load();
        Hub hub = new Hub(store, state, new MojangVerifier(), dev);
        WsServer ws = new WsServer(bind, tls, hub, behindProxy);
        return new Running(ws, hub);
    }

    public static void main(String[] args) throws Exception {
        int port = 25600;
        String bind = "0.0.0.0";
        Path data = Path.of("lumora-social-data");
        Path keystore = null;
        Path importDir = null;
        boolean behindProxy = false;
        boolean dev = false;
        int releasesPort = 0;
        int worldsPort = 0;
        String[] role = null;
        String[] token = null;
        String[] ban = null;
        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--port" -> port = Integer.parseInt(args[++i]);
                case "--bind" -> bind = args[++i];
                case "--data" -> data = Path.of(args[++i]);
                case "--tls-keystore" -> keystore = Path.of(args[++i]);
                case "--dev-auth" -> dev = true;
                case "--import" -> importDir = Path.of(args[++i]);
                case "--behind-proxy" -> behindProxy = true;
                case "--releases-port" -> releasesPort = Integer.parseInt(args[++i]);
                case "--worlds-port" -> worldsPort = Integer.parseInt(args[++i]);
                case "--set-role" -> role = new String[]{args[++i], args[++i]};
                case "--ban", "--unban" -> ban = new String[]{args[i], args[++i]};
                case "--release-token" -> token = new String[]{args[++i], args[++i], args[++i]};
                case "--quiet" -> Log.quiet = true;
                case "--help", "-h" -> {
                    System.out.println("Lumora Social server (protocol " + Rules.PROTOCOL + ")\n"
                            + "  --port <n>             default 25600\n"
                            + "  --bind <address>       default 0.0.0.0\n"
                            + "  --data <dir>           default ./lumora-social-data\n"
                            + "  --tls-keystore <p12>   TLS (wss://); password in env LUMORA_SOCIAL_TLS_PASSWORD\n"
                            + "  --dev-auth             no Mojang check, only with --bind 127.0.0.1 (testing)\n"
                            + "  --import <dir>         copy a file data directory into an empty database once\n"
                            + "  --releases-port <n>    also the release service (builds for the launcher) on 127.0.0.1, needs a database;\n"
                            + "                         files in <data>/releases, public keys (base64) in env\n"
                            + "                         LUMORA_RELEASE_KEY_PRODUCTION and LUMORA_RELEASE_KEY_SNAPSHOT\n"
                            + "  --worlds-port <n>      friends can join shared worlds, whose connections come to 127.0.0.1:<n>\n"
                            + "  --set-role <uuid> <role>   user, lac_plus, gremium, team or founder; then exits\n"
                            + "  --ban <uuid>, --unban <uuid>   locks an account out of Lumora Social (at the latest after 30 s); then exits\n"
                            + "  --release-token <name> <upload|manage> <file>   new token for the build pipeline (valid one year),\n"
                            + "                         written to a new file only its owner can read; then exits\n"
                            + "Database: env LUMORA_DB_URL (jdbc:postgresql://...), LUMORA_DB_USER, LUMORA_DB_PASSWORD;\n"
                            + "without LUMORA_DB_URL the server keeps its data in files (--data).");
                    return;
                }
                default -> {
                    System.err.println("Unknown option " + args[i] + " (--help)");
                    System.exit(2);
                }
            }
        }
        if (role != null || token != null || ban != null) {
            administrate(role, token, ban);
            return;
        }
        SSLContext tls = keystore == null ? null : tls(keystore);
        if (dev) {
            Log.warn("--dev-auth: logins are NOT checked with Mojang. Testing only.");
        }
        PgStore pg = PgStore.fromEnvironment();
        Persistence store;
        String where;
        if (pg != null) {
            if (importDir != null) {
                importInto(pg, importDir);
            }
            store = pg;
            where = "PostgreSQL";
        } else {
            if (importDir != null) {
                throw new IllegalArgumentException("--import needs a database (LUMORA_DB_URL)");
            }
            store = new FileStore(data);
            where = "files in " + data.toAbsolutePath();
        }
        Running r = start(new InetSocketAddress(InetAddress.getByName(bind), port), store, tls, dev, behindProxy);
        Log.info("Lumora Social server listening on " + bind + ":" + r.port() + (tls != null ? " (TLS)" : " (no TLS)")
                + ", data: " + where);
        ReleaseService releases = releasesPort == 0 ? null : releases(releasesPort, data, dev);
        if (releases != null) {
            releases.social(r.hub());
            r.files(data.resolve("files"), releases.http());
        }
        if (worldsPort != 0) {
            Log.info("Shared worlds on 127.0.0.1:" + r.worlds(new InetSocketAddress(InetAddress.getLoopbackAddress(), worldsPort)));
        }
        CountDownLatch stop = new CountDownLatch(1);
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            Log.info("Stopping");
            try {
                if (releases != null) {
                    releases.close(); // first: its requests need the hub
                }
            } finally {
                r.close(); // saves, whatever became of the other
                stop.countDown();
            }
        }));
        stop.await();
    }

    private static ReleaseStore releaseStore() throws IOException {
        // also creates or updates the tables
        PgStore pg = PgStore.fromEnvironment();
        if (pg == null) {
            throw new IllegalArgumentException("This needs a database (LUMORA_DB_URL)");
        }
        pg.close();
        return new ReleaseStore(System.getenv("LUMORA_DB_URL").strip(), System.getenv("LUMORA_DB_USER"), System.getenv("LUMORA_DB_PASSWORD"));
    }

    private static ReleaseService releases(int port, Path data, boolean dev) throws Exception {
        Map<String, PublicKey> keys = new HashMap<>();
        for (String channel : new String[]{"production", "snapshot"}) {
            String key = System.getenv("LUMORA_RELEASE_KEY_" + channel.toUpperCase(Locale.ROOT));
            if (key != null && !key.isBlank()) {
                keys.put(channel, ReleaseManifest.key(key));
            }
        }
        ReleaseService s = new ReleaseService(new InetSocketAddress(InetAddress.getLoopbackAddress(), port), releaseStore(),
                data.resolve("releases"), keys, new MojangVerifier(), dev);
        Log.info("Release service listening on 127.0.0.1:" + s.port() + ", accepts builds for " + keys.keySet());
        return s;
    }

    /** Commands for the administrator of the server; there is no way to do this over the network. */
    private static void administrate(String[] role, String[] token, String[] ban) throws Exception {
        try (ReleaseStore store = releaseStore()) {
            if (role != null) {
                String uuid = Rules.uuid(role[0]);
                if (uuid == null || !ReleaseStore.ROLES.contains(role[1])) {
                    throw new IllegalArgumentException("--set-role <uuid> <user|lac_plus|gremium|team|founder>");
                }
                if (!store.setRole(uuid, role[1])) {
                    throw new IllegalArgumentException("This account has never signed in to Lumora");
                }
                Log.info("Role of " + uuid + " is now " + role[1]);
            }
            if (ban != null) {
                String uuid = Rules.uuid(ban[1]);
                if (uuid == null || !store.setBanned(uuid, ban[0].equals("--ban"))) {
                    throw new IllegalArgumentException(ban[0] + " <uuid> of an account that has signed in to Lumora");
                }
                Log.info(ban[0].substring(2) + " " + uuid);
            }
            if (token != null) {
                String permission = switch (token[1]) {
                    case "upload" -> ReleaseStore.UPLOAD;
                    case "manage" -> ReleaseStore.MANAGE;
                    default -> throw new IllegalArgumentException("--release-token <name> <upload|manage> <file>");
                };
                Path file = Path.of(token[2]);
                Files.createFile(file); // never overwrites
                if (Files.getFileStore(file).supportsFileAttributeView("posix")) {
                    Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-------"));
                }
                String secret = ReleaseService.random(32);
                Files.writeString(file, secret);
                long now = System.currentTimeMillis();
                store.saveToken(ReleaseService.sha256(secret), token[0], permission, now, now + 365L * 24 * 3600 * 1000);
                Log.info("Token " + token[0] + " (" + permission + ") written to " + file.toAbsolutePath());
            }
        }
    }

    /** Copies a file data directory (state.json, messages/) into an empty database; refuses a database with data. */
    static void importInto(PgStore pg, Path dir) throws IOException {
        pg.claim();
        if (!pg.empty()) {
            Log.info("Import skipped: the database already holds players");
            return;
        }
        FileStore files = new FileStore(dir);
        State s = files.load();
        for (var conv : s.messages.values()) {
            for (var m : conv) {
                pg.append(m, null);
            }
        }
        s.reports.values().stream().filter(Persistence.Report::open).forEach(pg::addReport);
        pg.save(s);
        for (var ring : files.keyrings().entrySet()) { // the devices make new packages by themselves
            pg.saveKeyring(ring.getKey(), Keyring.NONE, ring.getValue());
        }
        Log.info("Imported " + s.users.size() + " players, " + s.groups.size() + " groups and " + pg.messageCount()
                + " messages from " + dir.toAbsolutePath());
    }

    private static SSLContext tls(Path keystore) throws Exception {
        String pw = System.getenv("LUMORA_SOCIAL_TLS_PASSWORD");
        char[] password = pw == null ? new char[0] : pw.toCharArray();
        KeyStore ks = KeyStore.getInstance("PKCS12");
        try (InputStream in = Files.newInputStream(keystore)) {
            ks.load(in, password);
        }
        KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        kmf.init(ks, password);
        SSLContext ctx = SSLContext.getInstance("TLS");
        ctx.init(kmf.getKeyManagers(), null, null);
        return ctx;
    }
}
