package dev.lumora.social.server;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

/** Console log. Never logs message texts, server ids or anything a client sends beyond its player name. */
final class Log {
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    static volatile boolean quiet;

    private Log() {
    }

    static void info(String msg) {
        if (!quiet) {
            System.out.println("[" + LocalDateTime.now().format(TIME) + "] " + msg);
        }
    }

    /** For a bug: which one and where. Its message is left out, it could name a part of the request. */
    static String where(RuntimeException e) {
        StackTraceElement[] at = e.getStackTrace();
        return e.getClass().getName() + (at.length > 0 ? " at " + at[0] : "");
    }

    static void warn(String msg) {
        System.err.println("[" + LocalDateTime.now().format(TIME) + "] WARN " + msg);
    }
}
