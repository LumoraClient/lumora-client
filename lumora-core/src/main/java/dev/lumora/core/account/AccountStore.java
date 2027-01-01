package dev.lumora.core.account;

import com.google.gson.JsonObject;
import dev.lumora.core.io.AtomicFiles;
import dev.lumora.social.Js;
import dev.lumora.social.Rules;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * The accounts of the Lumora launcher, in its files and format ({@code accounts.rs}, {@code secret.rs}): names and UUIDs in
 * {@code auth/accounts.json}, each session with its tokens in {@code auth/accounts/<uuid>.bin}, encrypted for the
 * Windows user or on Linux with a key from the keyring; a Linux system without a keyring has them unencrypted. An account added here is also there in the launcher and the other way round. Which account the launcher
 * starts next is left alone.
 */
final class AccountStore {
    /** @param uuid as the launcher wrote it; {@link #id()} is the one to compare */
    record Account(String uuid, String name, long added, long lastUsed) {
        String id() {
            return Rules.uuid(uuid);
        }
    }

    /** Where the key for the sessions comes from on Linux; may ask the player for the password of the keyring. */
    interface Keys {
        byte[] get() throws IOException;
    }

    private static final byte[] ENCRYPTED = {'L', 'M', 'D', '1'};
    private static final byte[] KEYRING = {'L', 'M', 'K', '1'};
    private static final byte[] PLAIN = {'L', 'M', 'P', '1'};
    private static final byte[] ENTROPY = "dev.lumora.launcher.session".getBytes(StandardCharsets.UTF_8);

    private final Path dir;
    private final Path index;
    private final boolean windows;
    private final Keys keys;

    AccountStore(Path auth, boolean windows) {
        this(auth, windows, Keyring::sessions);
    }

    AccountStore(Path auth, boolean windows, Keys keys) {
        this.dir = auth.resolve("accounts");
        this.index = auth.resolve("accounts.json");
        this.windows = windows;
        this.keys = keys;
    }

    /**
     * The store of the launcher that started this game, or null: another launcher, macOS (keys in the Keychain), or a
     * Linux system whose keyring the game cannot read.
     */
    static AccountStore ofLauncher() {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        String diagnostics = System.getProperty("lumora.diagnosticsDir", "");
        if (diagnostics.isBlank() || os.startsWith("mac")) {
            return null;
        }
        try {
            Path auth = Path.of(diagnostics).toAbsolutePath().resolveSibling("auth");
            if (!Files.isDirectory(auth)) {
                return null;
            }
            AccountStore store = new AccountStore(auth, os.startsWith("windows"));
            return store.windows || !store.usesKeyring() || Keyring.usable() ? store : null;
        } catch (InvalidPathException e) {
            return null;
        }
    }

    /** The launcher has encrypted a session here with a key from the keyring: then nothing is written without one. */
    private boolean usesKeyring() {
        try (DirectoryStream<Path> files = Files.newDirectoryStream(dir, "*.bin")) {
            for (Path f : files) {
                try (InputStream in = Files.newInputStream(f)) {
                    if (Arrays.equals(in.readNBytes(4), KEYRING)) {
                        return true;
                    }
                }
            }
        } catch (NoSuchFileException e) {
            return false; // no account yet
        } catch (IOException | DirectoryIteratorException e) {
            return true;
        }
        return false;
    }

    private static byte[] boundTo() {
        byte[] b = Arrays.copyOf(KEYRING, KEYRING.length + ENTROPY.length);
        System.arraycopy(ENTROPY, 0, b, KEYRING.length, ENTROPY.length);
        return b;
    }

    private byte[] key() throws LoginException {
        try {
            return keys.get();
        } catch (IOException e) {
            throw new LoginException("Der Schlüsselbund ist gesperrt oder nicht erreichbar.", "The keyring is locked or not available.");
        }
    }

    synchronized List<Account> list() throws IOException {
        return accounts(read());
    }

    private JsonObject read() throws IOException {
        if (!Files.isRegularFile(index)) {
            return new JsonObject();
        }
        try {
            return Js.object(Files.readString(index));
        } catch (RuntimeException e) {
            throw new IOException("account list unreadable"); // never written over
        }
    }

    private static List<Account> accounts(JsonObject o) {
        List<Account> out = new ArrayList<>();
        for (Account a : Js.list(o, "accounts", e -> new Account(Js.str(e, "uuid", ""), Js.str(e, "username", ""),
                Js.num(e, "added", 0), Js.num(e, "lastUsed", 0)))) {
            if (a.id() != null) {
                out.add(a);
            }
        }
        return out;
    }

    private void write(String active, List<Account> accounts) throws IOException {
        Js.Obj o = Js.obj();
        if (active != null) {
            o.put("active", active);
        }
        o.put("accounts", Js.array(accounts, a -> Js.obj().put("uuid", a.uuid).put("username", a.name).put("added", a.added)
                .put("lastUsed", a.lastUsed).json()));
        AtomicFiles.write(index, o.toString().getBytes(StandardCharsets.UTF_8));
    }

    private Path file(String uuid) throws IOException {
        String id = Rules.uuid(uuid);
        if (id == null) {
            throw new IOException("no account id");
        }
        return dir.resolve(id + ".bin");
    }

    /**
     * The session of an account, or null if there is none or this user cannot read it.
     *
     * @throws LoginException the keyring is locked: the session may be fine
     */
    synchronized StoredSession load(String uuid) throws LoginException {
        try {
            byte[] data = Files.readAllBytes(file(uuid));
            byte[] magic = Arrays.copyOf(data, 4);
            boolean keyring = !windows && Arrays.equals(magic, KEYRING);
            if (data.length < 5 || !keyring && !Arrays.equals(magic, windows ? ENCRYPTED : PLAIN)) {
                return null;
            }
            byte[] plain = Arrays.copyOfRange(data, 4, data.length);
            if (windows) {
                plain = Dpapi.unprotect(plain, ENTROPY);
            } else if (keyring) {
                byte[] key = key();
                plain = Sealed.open(key, boundTo(), plain);
                Arrays.fill(key, (byte) 0);
            }
            JsonObject o = Js.object(new String(plain, StandardCharsets.UTF_8));
            Arrays.fill(plain, (byte) 0);
            String name = Js.str(o, "username", "");
            String id = Rules.uuid(Js.str(o, "uuid", ""));
            return name.isEmpty() || id == null ? null : new StoredSession(name, id, Js.str(o, "xuid", null),
                    Js.str(o, "accessToken", null), Js.num(o, "accessTokenExpiresAt", 0), Js.str(o, "msRefreshToken", null));
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    /** Adds or updates an account. Without a keyring the session stays unencrypted until the launcher has one. */
    synchronized void save(StoredSession s) throws IOException {
        JsonObject before = read();
        byte[] key = !windows && usesKeyring() ? keys.get() : null;
        Js.Obj o = Js.obj().put("username", s.name()).put("uuid", s.uuid()).put("accessTokenExpiresAt", s.expiresAt());
        if (s.xuid() != null) {
            o.put("xuid", s.xuid());
        }
        if (s.accessToken() != null) {
            o.put("accessToken", s.accessToken());
        }
        if (s.refreshToken() != null) {
            o.put("msRefreshToken", s.refreshToken());
        }
        byte[] plain = o.toString().getBytes(StandardCharsets.UTF_8);
        byte[] body = windows ? Dpapi.protect(plain, ENTROPY, "Lumora session") : key != null ? Sealed.seal(key, boundTo(), plain) : plain;
        byte[] out = Arrays.copyOf(windows ? ENCRYPTED : key != null ? KEYRING : PLAIN, 4 + body.length);
        System.arraycopy(body, 0, out, 4, body.length);
        Arrays.fill(plain, (byte) 0);
        if (key != null) {
            Arrays.fill(key, (byte) 0);
        }
        Path file = file(s.uuid());
        if (!windows) { // readable for this user only from the first byte on: what is there is written into and moved
            Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
            Files.createDirectories(dir);
            Files.deleteIfExists(tmp);
            Files.createFile(tmp, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        }
        AtomicFiles.write(file, out);

        long now = System.currentTimeMillis();
        List<Account> accounts = accounts(before);
        String written = s.uuid();
        int at = -1;
        for (int i = 0; i < accounts.size(); i++) {
            if (s.uuid().equals(accounts.get(i).id())) {
                at = i;
            }
        }
        if (at < 0) {
            accounts.add(new Account(written, s.name(), now, now));
        } else {
            accounts.set(at, new Account(accounts.get(at).uuid, s.name(), accounts.get(at).added, now));
            written = accounts.get(at).uuid;
        }
        write(Js.str(before, "active", written), accounts);
    }

    /** Removes an account and its session, in the launcher too. */
    synchronized void remove(String uuid) throws IOException {
        JsonObject before = read();
        Files.deleteIfExists(file(uuid));
        String id = Rules.uuid(uuid);
        List<Account> accounts = accounts(before);
        accounts.removeIf(a -> a.id().equals(id));
        String active = Js.str(before, "active", null);
        if (active != null && id.equals(Rules.uuid(active))) {
            active = accounts.isEmpty() ? null : accounts.get(0).uuid;
        }
        write(active, accounts);
    }
}
