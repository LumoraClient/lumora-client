package dev.lumora.core.account;

import com.sun.jna.Function;
import com.sun.jna.Memory;
import com.sun.jna.NativeLibrary;
import com.sun.jna.Pointer;
import com.sun.jna.WString;

import java.io.IOException;

/**
 * Windows' encryption for the current user (CryptProtectData), like the launcher. Calls the functions directly through
 * the JNA that Minecraft brings along (3.4.0 to 5.x): the JNA platform classes of 1.12.2 and 1.16.5 do not fit their JNA.
 * 64-bit only, like every Java that starts Lumora.
 */
final class Dpapi {
    private static final int UI_FORBIDDEN = 1;
    /** DATA_BLOB: length (4 bytes, 4 unused), address. */
    private static final int BLOB = 16;

    private Dpapi() {
    }

    static byte[] protect(byte[] plain, byte[] entropy, String description) throws IOException {
        return call("CryptProtectData", plain, entropy, new WString(description));
    }

    static byte[] unprotect(byte[] data, byte[] entropy) throws IOException {
        return call("CryptUnprotectData", data, entropy, null);
    }

    private static byte[] call(String name, byte[] data, byte[] entropy, WString description) throws IOException {
        try {
            Memory in = bytes(data);
            Memory salt = bytes(entropy);
            Memory out = new Memory(BLOB);
            out.clear();
            try {
                Function f = NativeLibrary.getInstance("crypt32").getFunction(name);
                Object[] args = {blob(in, data.length), description, blob(salt, entropy.length), null, null, UI_FORBIDDEN, out};
                if (f.invokeInt(args) == 0) {
                    throw new IOException(name + " failed");
                }
            } finally {
                in.clear();
            }
            int length = out.getInt(0);
            Pointer result = out.getPointer(8);
            byte[] bytes = result.getByteArray(0, length);
            result.setMemory(0, length, (byte) 0);
            NativeLibrary.getInstance("kernel32").getFunction("LocalFree").invokePointer(new Object[]{result});
            return bytes;
        } catch (LinkageError | RuntimeException e) {
            throw new IOException(name + " is not available: " + e.getClass().getSimpleName());
        }
    }

    private static Memory bytes(byte[] b) {
        Memory m = new Memory(Math.max(1, b.length));
        m.write(0, b, 0, b.length);
        return m;
    }

    private static Memory blob(Memory data, int length) {
        Memory m = new Memory(BLOB);
        m.clear();
        m.setInt(0, length);
        m.setPointer(8, data);
        return m;
    }
}
