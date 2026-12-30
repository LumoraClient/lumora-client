package dev.lumora.social.e2ee;

import com.google.gson.JsonObject;

import java.util.List;

/**
 * The keys of this device and the remembered identities of others, kept by the native library ({@link NativeStore}); tests
 * have their own. UUIDs and IDs are 32 hex digits. Every call may wait for the disk: only {@link DeviceKeys} calls it, on
 * its own thread.
 */
public interface DeviceStore extends AutoCloseable {
    /** What a signed list is compared with what is remembered about the player. */
    enum Check {
        FIRST, SAME, NEW_DEVICES,
        /** Another identity; stays so until it is accepted or compared. */
        CHANGED,
        /** Older than what is known: must not be used. */
        ROLLBACK,
        /** The known identity again while another one waits for a decision; that one still does. */
        BACK
    }

    /** What is remembered about a player. */
    record Known(boolean verified, boolean unaccepted, boolean wasVerified) {
    }

    /** The account these keys are for. */
    String account();

    /** The ID of this device. */
    String device();

    byte[] signHello(byte[] challenge) throws E2eeException;

    List<byte[]> packages(int n) throws E2eeException;

    /** The emergency package, a new one every week. */
    byte[] lastResort() throws E2eeException;

    int packageCount() throws E2eeException;

    /** Checks and remembers a list; {@code invalid} if it is not signed by the identity in it for this player. */
    Check check(String uuid, IdentityData identity) throws E2eeException;

    void accept(String uuid) throws E2eeException;

    /** Stays with the known identity and refuses the new one for good; a comparison remains. */
    void keep(String uuid) throws E2eeException;

    void verified(String uuid, boolean verified) throws E2eeException;

    /** Null for a player never seen. */
    Known known(String uuid) throws E2eeException;

    /** 60 digits. */
    String safetyNumber(String uuid) throws E2eeException;

    /** A command for the encrypted chats and its answer, see {@link Chats}. */
    default JsonObject chat(JsonObject command) throws E2eeException {
        throw new E2eeException("unavailable");
    }

    @Override
    void close();
}
