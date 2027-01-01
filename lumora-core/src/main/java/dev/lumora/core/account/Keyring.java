package dev.lumora.core.account;

import com.sun.jna.Function;
import com.sun.jna.Memory;
import com.sun.jna.NativeLibrary;
import com.sun.jna.Pointer;

import java.io.IOException;
import java.lang.ref.Reference;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;

/**
 * The key of the sessions in the keyring of a Linux desktop (GNOME Keyring, KWallet), where the launcher put it
 * ({@code secret.rs}, mod keyring). Read through libsecret, which nearly every desktop has, with the JNA that Minecraft
 * brings along (see {@link Dpapi}). Nothing is ever written: only the launcher makes a key. 64-bit only.
 */
final class Keyring {
    private static final String SCHEMA = "dev.lumora.launcher.Key";
    private static final String SESSIONS = "dev.lumora.launcher.session";
    /** SecretSchema: name, flags, 32 attributes of a name and a type each, reserved fields; with room to spare. */
    private static final int SCHEMA_SIZE = 1024;
    private static final int ATTRIBUTES_AT = 16;
    private static final int KEY = 32;

    private Keyring() {
    }

    private static NativeLibrary secret() {
        return NativeLibrary.getInstance("libsecret-1.so.0");
    }

    private static NativeLibrary glib() {
        return NativeLibrary.getInstance("libglib-2.0.so.0");
    }

    /** Whether this system has libsecret; says nothing about the keyring. */
    static boolean usable() {
        try {
            return secret() != null && glib() != null;
        } catch (LinkageError | RuntimeException e) {
            return false;
        }
    }

    /** The key of the sessions. May wait for the player, who has to unlock the keyring: never on the game's threads. */
    static byte[] sessions() throws IOException {
        return key(SESSIONS);
    }

    static byte[] key(String name) throws IOException {
        Pointer table = null;
        Memory schemaName = text(SCHEMA);
        Memory attribute = text("name");
        Memory value = text(name);
        Memory schema = new Memory(SCHEMA_SIZE);
        try {
            schema.clear();
            schema.setPointer(0, schemaName);
            schema.setPointer(ATTRIBUTES_AT, attribute); // type 0: text
            Memory error = new Memory(8);
            error.clear();
            NativeLibrary glib = glib();
            table = glib.getFunction("g_hash_table_new").invokePointer(new Object[]{glib.getFunction("g_str_hash"), glib.getFunction("g_str_equal")});
            glib.getFunction("g_hash_table_insert").invokeInt(new Object[]{table, attribute, value});
            Pointer found = secret().getFunction("secret_password_lookupv_sync").invokePointer(new Object[]{schema, table, null, error});
            Pointer failed = error.getPointer(0);
            if (failed != null) {
                glib.getFunction("g_error_free").invoke(Void.class, new Object[]{failed});
                throw new IOException("the keyring refused");
            }
            if (found == null) {
                throw new IOException("no key in the keyring");
            }
            byte[] text = found.getByteArray(0, (int) found.indexOf(0, (byte) 0));
            Function free = secret().getFunction("secret_password_free"); // clears it, too
            free.invoke(Void.class, new Object[]{found});
            byte[] key = Base64.getDecoder().decode(text);
            Arrays.fill(text, (byte) 0);
            if (key.length != KEY) {
                throw new IOException("the key in the keyring is damaged");
            }
            return key;
        } catch (LinkageError | RuntimeException e) {
            throw new IOException("the keyring is not available: " + e.getClass().getSimpleName());
        } finally {
            if (table != null) {
                glib().getFunction("g_hash_table_unref").invoke(Void.class, new Object[]{table});
            }
            // the library only knows their addresses
            for (Memory m : new Memory[]{schemaName, attribute, value, schema}) {
                Reference.reachabilityFence(m);
            }
        }
    }

    private static Memory text(String s) {
        byte[] b = s.getBytes(StandardCharsets.UTF_8);
        Memory m = new Memory(b.length + 1);
        m.clear();
        m.write(0, b, 0, b.length);
        return m;
    }
}
