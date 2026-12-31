package dev.lumora.social.e2ee;

/**
 * The functions of the native library {@code lumora-e2ee-jni}, nothing else; {@link Library} loads it, {@link NativeStore}
 * turns bytes into types. No function hands out a private key. UUIDs and device IDs are 16 bytes, numbers big endian.
 * Every call may take a while and none may run on the game's threads.
 */
final class Native {
    /** The {@link #abi} this class was written for. */
    static final int ABI = 4;

    // results of trustCheck
    static final int FIRST = 0;
    static final int SAME = 1;
    static final int NEW_DEVICES = 2;
    static final int CHANGED = 3;
    /** Changed, and the player had compared the identity before. */
    static final int CHANGED_VERIFIED = 4;
    /** Older than what is known, or another list with the same number: never used. */
    static final int ROLLBACK = 5;
    /** The accepted identity again, after another one that nobody has accepted: still {@link #UNACCEPTED}. */
    static final int BACK = 6;

    // trustState: nothing for a player never seen, else a 1 and these flags
    static final int VERIFIED = 1;
    /** Another identity than before that nobody has accepted yet. */
    static final int UNACCEPTED = 2;
    /** The identity before the change was compared. */
    static final int WAS_VERIFIED = 4;

    private Native() {
    }

    static native int abi();

    static native boolean selfTest();

    /**
     * Opens the databases of the account in {@code dir}; reads their keys from the standard input, so only once per process.
     * Waits up to 10 seconds for a game before this one that has not ended yet.
     */
    static native long open(String dir) throws E2eeException;

    static native void close(long handle);

    static native byte[] account(long handle) throws E2eeException;

    static native byte[] deviceId(long handle) throws E2eeException;

    static native byte[] signHello(long handle, byte[] challenge) throws E2eeException;

    /** {@code n} new packages, each as {@code u32 length · bytes}. */
    static native byte[] keyPackages(long handle, int n) throws E2eeException;

    /** The emergency package; the library makes a new one when the last is a week old. */
    static native byte[] lastResort(long handle) throws E2eeException;

    /** Packages whose private part is on this computer. */
    static native int packageCount(long handle) throws E2eeException;

    /**
     * Checks a signed device list and remembers it, also the one of the own account. An identity that is new for a known
     * player stays {@link #CHANGED} until {@link #trustAccept}, {@link #trustVerified} or {@link #trustKeep}.
     *
     * @param blocked device IDs one after the other
     */
    static native int trustCheck(long handle, byte[] uuid, byte[] list, byte[] sig, byte[] blocked) throws E2eeException;

    static native void trustAccept(long handle, byte[] uuid) throws E2eeException;

    /**
     * Stays with the accepted identity and refuses the new one for ever; what was compared stays compared. {@code invalid}
     * if there is no new one, {@code not_trusted} for the own account, like {@link #trustAccept}.
     */
    static native void trustKeep(long handle, byte[] uuid) throws E2eeException;

    static native void trustVerified(long handle, byte[] uuid, boolean verified) throws E2eeException;

    static native byte[] trustState(long handle, byte[] uuid) throws E2eeException;

    /** 60 digits for the newest identity known; needs a list of the own account that was checked. */
    static native String safetyNumber(long handle, byte[] uuid) throws E2eeException;

    /** Everything about the encrypted chats: a command and its answer, both JSON in UTF-8. {@link Chats} knows what is in them. */
    static native byte[] chat(long handle, byte[] command) throws E2eeException;

    /**
     * Encrypts a file for the server: {@code u32 length · what a message has to say about it, JSON in UTF-8 · the encrypted file}.
     * A picture loses what a camera or a program wrote into it; {@code corrupt} if it is damaged.
     */
    static native byte[] sealFile(byte[] name, byte[] data) throws E2eeException;

    /**
     * Decrypts what the server sent; {@code invalid} if it is not what the message says.
     *
     * @param file    the answer to the command {@code file}
     * @param picture only a picture, without anything else in it
     */
    static native byte[] openFile(byte[] file, byte[] data, boolean picture) throws E2eeException;
}
