package dev.lumora.social.e2ee;

import com.google.gson.JsonObject;
import dev.lumora.social.Js;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;

/** The library behind types; answers of the wrong form count as an error of the library. */
final class NativeStore implements DeviceStore {
    private static final int PACKAGE_MAX = 4096;

    private long handle;
    private final String account;
    private final String device;

    NativeStore(long handle) throws E2eeException {
        this.handle = handle;
        this.account = HexFormat.of().formatHex(sized(Native.account(handle), 16));
        this.device = HexFormat.of().formatHex(sized(Native.deviceId(handle), 16));
    }

    private static byte[] sized(byte[] b, int length) throws E2eeException {
        if (b == null || b.length != length) {
            throw new E2eeException("io");
        }
        return b;
    }

    private static byte[] id(String uuid) {
        return HexFormat.of().parseHex(uuid);
    }

    /** A closed library must never be called: it would use memory that is gone. */
    private long open() throws E2eeException {
        if (handle == 0) {
            throw new E2eeException("unavailable");
        }
        return handle;
    }

    @Override
    public String account() {
        return account;
    }

    @Override
    public String device() {
        return device;
    }

    @Override
    public byte[] signHello(byte[] challenge) throws E2eeException {
        return sized(Native.signHello(open(), challenge), 64);
    }

    @Override
    public List<byte[]> packages(int n) throws E2eeException {
        return split(Native.keyPackages(open(), n), n);
    }

    /** Takes {@code u32 length · bytes}, at most {@code max} times, apart. */
    static List<byte[]> split(byte[] all, int max) throws E2eeException {
        List<byte[]> out = new ArrayList<>();
        ByteBuffer b = ByteBuffer.wrap(all == null ? new byte[0] : all);
        while (b.hasRemaining()) {
            int length = b.remaining() < 4 ? 0 : b.getInt();
            if (length <= 0 || length > PACKAGE_MAX || length > b.remaining() || out.size() == max) {
                throw new E2eeException("io");
            }
            byte[] one = new byte[length];
            b.get(one);
            out.add(one);
        }
        return out;
    }

    @Override
    public byte[] lastResort() throws E2eeException {
        byte[] b = Native.lastResort(open());
        if (b == null || b.length == 0 || b.length > PACKAGE_MAX) {
            throw new E2eeException("io");
        }
        return b;
    }

    @Override
    public int packageCount() throws E2eeException {
        return Native.packageCount(open());
    }

    @Override
    public Check check(String uuid, IdentityData identity) throws E2eeException {
        int result = Native.trustCheck(open(), id(uuid), identity.list(), identity.sig(), identity.blocked());
        return switch (result) {
            case Native.FIRST -> Check.FIRST;
            case Native.SAME -> Check.SAME;
            case Native.NEW_DEVICES -> Check.NEW_DEVICES;
            case Native.CHANGED, Native.CHANGED_VERIFIED -> Check.CHANGED;
            case Native.ROLLBACK -> Check.ROLLBACK;
            case Native.BACK -> Check.BACK;
            default -> throw new E2eeException("io"); // unknown is never good
        };
    }

    @Override
    public void accept(String uuid) throws E2eeException {
        Native.trustAccept(open(), id(uuid));
    }

    @Override
    public void keep(String uuid) throws E2eeException {
        Native.trustKeep(open(), id(uuid));
    }

    @Override
    public void verified(String uuid, boolean verified) throws E2eeException {
        Native.trustVerified(open(), id(uuid), verified);
    }

    @Override
    public Known known(String uuid) throws E2eeException {
        return known(Native.trustState(open(), id(uuid)));
    }

    static Known known(byte[] state) throws E2eeException {
        if (state != null && state.length == 0) {
            return null;
        }
        if (state == null || state.length != 2 || state[0] != 1
                || (state[1] & ~(Native.VERIFIED | Native.UNACCEPTED | Native.WAS_VERIFIED)) != 0) {
            throw new E2eeException("io");
        }
        return new Known((state[1] & Native.VERIFIED) != 0, (state[1] & Native.UNACCEPTED) != 0, (state[1] & Native.WAS_VERIFIED) != 0);
    }

    @Override
    public String safetyNumber(String uuid) throws E2eeException {
        String s = Native.safetyNumber(open(), id(uuid));
        if (s == null || !s.matches("[0-9]{60}")) {
            throw new E2eeException("io");
        }
        return s;
    }

    @Override
    public JsonObject chat(JsonObject command) throws E2eeException {
        byte[] answer = Native.chat(open(), command.toString().getBytes(StandardCharsets.UTF_8));
        if (answer == null) {
            throw new E2eeException("io");
        }
        return Js.object(new String(answer, StandardCharsets.UTF_8));
    }

    @Override
    public void close() {
        long h = handle;
        handle = 0;
        if (h != 0) {
            Native.close(h);
        }
    }
}
