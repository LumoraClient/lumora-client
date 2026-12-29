package dev.lumora.social.e2ee;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** The library without the library. A list is the name of an identity and a number ("alice 3"), signed with 64 ones. */
final class FakeStore implements DeviceStore {
    private static final class Entry {
        String identity;
        int number;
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

    FakeStore(String account) {
        this.account = account;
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
        String[] list = new String(d.list(), java.nio.charset.StandardCharsets.US_ASCII).split(" ");
        int number = Integer.parseInt(list[1]);
        Entry e = entries.get(uuid);
        if (e == null) {
            e = new Entry();
            e.identity = list[0];
            e.number = number;
            entries.put(uuid, e);
            return Check.FIRST;
        }
        if (!e.identity.equals(list[0])) {
            e.identity = list[0];
            e.number = number;
            e.wasVerified = e.verified;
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
        entries.get(uuid).unaccepted = false;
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
    public void close() {
        closed = true;
    }
}
