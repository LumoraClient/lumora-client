package dev.lumora.social.e2ee;

import java.util.Set;

/** The library refused or could not do something. Only a fixed code, never any content; the library makes it by its name. */
public final class E2eeException extends Exception {
    private static final long serialVersionUID = 1L;
    /** What {@code lumora-e2ee} knows as errors. */
    static final Set<String> CODES = Set.of("unavailable", "locked", "newer", "corrupt", "invalid", "not_trusted", "io");

    public final String code;

    public E2eeException(String code) {
        super(known(code), null, false, false);
        this.code = known(code);
    }

    private static String known(String code) {
        return code != null && CODES.contains(code) ? code : "io";
    }
}
