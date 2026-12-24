package dev.lumora.core.addon;

import java.util.List;

/**
 * Why something in the addon store did not work, as the player gets to see it ({@link StoreTexts#error}).
 *
 * @param args values for the text (the names of the two addons for {@link Kind#DEPENDENCY})
 */
public record StoreFailure(Kind kind, List<String> args) {
    public enum Kind {
        /** The server did not answer. */
        OFFLINE,
        /** The server answered, but not with the file. */
        DOWNLOAD,
        /** The statement is not signed by Lumora, or it is about something else than the entry in the list. */
        SIGNATURE,
        /** The file is not the signed one (size or hash). */
        CONTENT,
        /** The jar holds another addon or needs other things than the list says. */
        MISMATCH,
        TOO_LARGE,
        /** A required addon is neither installed nor available. */
        DEPENDENCY,
        INCOMPATIBLE,
        /** No longer in the store. */
        GONE,
        /** The file could not be written. */
        DISK,
        /** The game has no addon folder. */
        FOLDER,
        /** The addon could not be removed. */
        REMOVE
    }

    static StoreFailure of(Kind kind, String... args) {
        return new StoreFailure(kind, List.of(args));
    }

    /** Stops an installation; the message is for the log. */
    static final class StoreException extends Exception {
        private static final long serialVersionUID = 1L;
        final transient StoreFailure failure;

        StoreException(StoreFailure failure, String message) {
            super(message);
            this.failure = failure;
        }

        StoreException(Kind kind, String message) {
            this(of(kind), message);
        }
    }
}
