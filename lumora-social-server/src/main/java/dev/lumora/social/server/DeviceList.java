package dev.lumora.social.server;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * The devices of an account as its identity signed them. Whoever remembers the number refuses an older list and another one
 * with the same number, so the server cannot add a device or bring one back.
 *
 * @param generation counts the identities of the account
 * @param number     counts the lists of this identity
 * @param time       when it was signed, by the clock of that PC
 */
record DeviceList(String account, long generation, byte[] identity, long number, long time, List<Entry> entries) {
    static final int MAX_DEVICES = 8;
    static final int MAX_PCS = 4;
    /** Of a list as big as {@link #parse} reads one. */
    static final int MAX_BYTES = 8 << 10;
    private static final int HEAD = 1 + 16 + 4 + 32 + 8 + 8 + 1;
    private static final int ENTRY = 16 + 16 + 1 + 32 + 8;

    /** @param game the device of the game, else the one of the launcher */
    record Entry(String id, String pc, boolean game, byte[] key, long since) {
        boolean same(Entry e) {
            return id.equals(e.id) && pc.equals(e.pc) && game == e.game && Arrays.equals(key, e.key) && since == e.since;
        }
    }

    /**
     * Null unless it has exactly the form that is agreed on. Only that there are too many devices is up to the caller, who can say
     * so to the player ({@link #tooMany}).
     */
    static DeviceList parse(byte[] b) {
        if (b == null || b.length < HEAD + ENTRY || b.length > MAX_BYTES) {
            return null;
        }
        ByteBuffer in = ByteBuffer.wrap(b);
        int form = in.get();
        String account = id(in);
        long generation = in.getInt();
        byte[] identity = key(in);
        long number = in.getLong();
        long time = in.getLong();
        int count = in.get() & 0xff;
        // numbers with the highest bit set are negative here; the clients refuse them too
        if (form != 1 || generation < 1 || number < 1 || time < 0 || in.remaining() != count * ENTRY) {
            return null;
        }
        List<Entry> entries = new ArrayList<>();
        Set<String> kinds = new HashSet<>();
        for (int i = 0; i < count; i++) {
            String id = id(in);
            String pc = id(in);
            int kind = in.get();
            Entry e = new Entry(id, pc, kind == 2, key(in), in.getLong());
            if (kind != 1 && kind != 2 || e.since < 0 || !kinds.add(pc + kind) || !id.equals(KeyFormat.deviceId(e.key))
                    || i > 0 && entries.get(i - 1).id.compareTo(id) >= 0) {
                return null;
            }
            entries.add(e);
        }
        return new DeviceList(account, generation, identity, number, time, List.copyOf(entries));
    }

    private static String id(ByteBuffer in) {
        byte[] b = new byte[16];
        in.get(b);
        return HexFormat.of().formatHex(b);
    }

    private static byte[] key(ByteBuffer in) {
        byte[] b = new byte[KeyFormat.KEY];
        in.get(b);
        return b;
    }

    boolean tooMany() {
        return entries.size() > MAX_DEVICES || pcs().size() > MAX_PCS;
    }

    Set<String> pcs() {
        return entries.stream().map(Entry::pc).collect(Collectors.toSet());
    }

    /** Null if there is no such device. */
    Entry entry(String device) {
        return entries.stream().filter(e -> e.id.equals(device)).findFirst().orElse(null);
    }
}
