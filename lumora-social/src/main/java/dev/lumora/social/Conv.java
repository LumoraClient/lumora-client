package dev.lumora.social;

/**
 * Conversation ids: {@code dm:<uuidA>:<uuidB>} (UUIDs sorted, so both sides use the same id) for direct messages and
 * {@code g:<groupId>} for group chats. Only this exact form counts: there is one id per conversation, and whatever a
 * client makes up besides it is no conversation.
 */
public final class Conv {
    private Conv() {
    }

    public static String dm(String a, String b) {
        return a.compareTo(b) <= 0 ? "dm:" + a + ":" + b : "dm:" + b + ":" + a;
    }

    public static String group(String groupId) {
        return "g:" + groupId;
    }

    public static boolean isDm(String conv) {
        return conv != null && conv.length() == 3 + 32 + 1 + 32 && conv.startsWith("dm:") && conv.charAt(35) == ':'
                && hex(conv, 3, 35) && hex(conv, 36, 68) && conv.substring(3, 35).compareTo(conv.substring(36)) < 0;
    }

    private static boolean hex(String s, int from, int to) {
        for (int i = from; i < to; i++) {
            char c = s.charAt(i);
            if ((c < '0' || c > '9') && (c < 'a' || c > 'f')) {
                return false;
            }
        }
        return true;
    }

    public static boolean isGroup(String conv) {
        if (conv == null || !conv.startsWith("g:") || conv.length() < 3 || conv.length() > 2 + 32) {
            return false;
        }
        for (int i = 2; i < conv.length(); i++) {
            char c = conv.charAt(i);
            if ((c < '0' || c > '9') && (c < 'a' || c > 'z')) {
                return false;
            }
        }
        return true;
    }

    /** An encrypted group; the ID of an old one is shorter. */
    public static boolean isEncryptedGroup(String conv) {
        return conv != null && conv.length() == 2 + 32 && conv.startsWith("g:") && hex(conv, 2, 34);
    }

    /** The group id of a group conversation, else null. */
    public static String groupId(String conv) {
        return isGroup(conv) ? conv.substring(2) : null;
    }

    /** The other participant of a direct conversation, or null if {@code self} is not part of it. */
    public static String other(String conv, String self) {
        if (!isDm(conv)) {
            return null;
        }
        String a = conv.substring(3, 35);
        String b = conv.substring(36);
        return a.equals(self) ? b : b.equals(self) ? a : null;
    }

    public static boolean involves(String conv, String uuid) {
        return other(conv, uuid) != null;
    }
}
