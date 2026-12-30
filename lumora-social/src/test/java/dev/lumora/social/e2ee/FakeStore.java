package dev.lumora.social.e2ee;

import com.google.gson.JsonObject;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** The library without the library. A list has the real form with the name of an identity as its key, signed with 64 ones. */
final class FakeStore implements DeviceStore {
    private static final class Entry {
        String identity;
        int number;
        /** The known one while {@link #identity} waits for a decision. */
        String known;
        int knownNumber;
        final Set<String> refused = new HashSet<>();
        boolean verified;
        boolean unaccepted;
        boolean wasVerified;
    }

    final Map<String, Entry> entries = new HashMap<>();
    final String account;
    /** Threads other than that of the keys that called something. */
    final List<String> strangers = new ArrayList<>();
    volatile int made;
    volatile boolean broken;
    volatile boolean closed;

    /** Answers the commands of the chats; without one there are none. */
    volatile java.util.function.Function<JsonObject, JsonObject> chat;

    FakeStore(String account) {
        this.account = account;
    }

    /** The bytes of a list for "name number" with these devices. */
    static byte[] list(String text, String... devices) {
        String[] parts = text.split(" ");
        ByteBuffer b = ByteBuffer.allocate(70 + 73 * devices.length).put((byte) 1).position(21);
        b.put(Arrays.copyOf(parts[0].getBytes(StandardCharsets.US_ASCII), 32)).putLong(Integer.parseInt(parts[1])).putLong(0);
        b.put((byte) devices.length);
        for (String device : devices) {
            b.put(HexFormat.of().parseHex(device)).put(new byte[57]);
        }
        return b.array();
    }

    private void enter() throws E2eeException {
        if (!Thread.currentThread().getName().equals("lumora-social-keys")) {
            strangers.add(Thread.currentThread().getName());
        }
        if (closed) {
            throw new AssertionError("called after closing");
        }
        if (broken) {
            throw new E2eeException("io");
        }
    }

    @Override
    public String account() {
        return account;
    }

    @Override
    public String device() {
        return "d".repeat(32);
    }

    @Override
    public byte[] signHello(byte[] challenge) throws E2eeException {
        enter();
        byte[] sig = new byte[64];
        System.arraycopy(challenge, 0, sig, 0, 32);
        return sig;
    }

    @Override
    public List<byte[]> packages(int n) throws E2eeException {
        enter();
        List<byte[]> l = new ArrayList<>();
        for (int i = 0; i < n; i++, made++) {
            l.add(new byte[1000]);
        }
        return l;
    }

    @Override
    public byte[] lastResort() throws E2eeException {
        enter();
        return new byte[]{7};
    }

    @Override
    public int packageCount() throws E2eeException {
        enter();
        return made;
    }

    @Override
    public Check check(String uuid, IdentityData d) throws E2eeException {
        enter();
        if (d.sig()[0] != 1) {
            throw new E2eeException("invalid");
        }
        ByteBuffer list = ByteBuffer.wrap(d.list());
        byte[] key = new byte[32];
        list.position(21).get(key);
        String identity = new String(key, StandardCharsets.US_ASCII).trim();
        int number = (int) list.getLong();
        Entry e = entries.get(uuid);
        if (e == null) {
            e = new Entry();
            e.identity = identity;
            e.number = number;
            entries.put(uuid, e);
            return Check.FIRST;
        }
        if (e.refused.contains(identity)) {
            return Check.ROLLBACK;
        }
        if (e.unaccepted && identity.equals(e.known)) {
            return number < e.knownNumber ? Check.ROLLBACK : Check.BACK;
        }
        if (!e.identity.equals(identity)) {
            if (!e.unaccepted) {
                e.known = e.identity;
                e.knownNumber = e.number;
                e.wasVerified = e.verified;
            }
            e.identity = identity;
            e.number = number;
            e.verified = false;
            e.unaccepted = true;
        }
        if (number < e.number) {
            return Check.ROLLBACK;
        }
        boolean more = number > e.number;
        e.number = number;
        return e.unaccepted ? Check.CHANGED : more ? Check.NEW_DEVICES : Check.SAME;
    }

    @Override
    public void accept(String uuid) throws E2eeException {
        enter();
        Entry e = entries.get(uuid);
        if (e.unaccepted) {
            e.refused.add(e.known);
        }
        e.unaccepted = false;
        e.wasVerified = false;
    }

    @Override
    public void keep(String uuid) throws E2eeException {
        enter();
        Entry e = entries.get(uuid);
        if (!e.unaccepted) {
            throw new E2eeException("invalid");
        }
        e.refused.add(e.identity);
        e.identity = e.known;
        e.number = e.knownNumber;
        e.verified = e.wasVerified;
        e.wasVerified = false;
        e.unaccepted = false;
    }

    @Override
    public void verified(String uuid, boolean verified) throws E2eeException {
        enter();
        entries.get(uuid).verified = verified;
        entries.get(uuid).unaccepted &= !verified;
    }

    @Override
    public Known known(String uuid) throws E2eeException {
        enter();
        Entry e = entries.get(uuid);
        return e == null ? null : new Known(e.verified, e.unaccepted, e.wasVerified);
    }

    @Override
    public String safetyNumber(String uuid) throws E2eeException {
        enter();
        return number(entries.get(uuid).identity);
    }

    static String number(String identity) {
        return String.format("%060d", identity.hashCode() & 0xFFFFL);
    }

    @Override
    public JsonObject chat(JsonObject command) throws E2eeException {
        enter();
        if (chat == null) {
            throw new E2eeException("unavailable");
        }
        return chat.apply(command);
    }

    @Override
    public void close() {
        closed = true;
    }
}
