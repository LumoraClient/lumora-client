package dev.lumora.core.social;

import dev.lumora.social.Conv;
import dev.lumora.social.SocialClient;
import dev.lumora.social.e2ee.Chats;

import java.util.ArrayList;
import java.util.List;

/**
 * Lumora Social part of the in-game smoke test (only when the launcher passed a server, e.g. the --dev-auth test
 * server of .t/smoke-all.sh): send a friend request to {@code -Dlumora.smokeTest.socialFriend} (default CuzImMax; the
 * test bots accept), and if the account is in an encrypted group, open its chat, send a message and check that the
 * server confirmed it.
 */
public final class SocialSmoke {
    private static volatile String text;
    private static volatile String group;

    private SocialSmoke() {
    }

    static boolean configured() {
        String s = System.getProperty("lumora.social.server");
        return s != null && !s.isBlank();
    }

    /** Before the first social screenshot. */
    public static void begin(LumoraSocial social) {
        SocialClient c = social == null ? null : social.client();
        if (c == null) {
            return;
        }
        String friend = System.getProperty("lumora.smokeTest.socialFriend", "CuzImMax");
        if (c.friends().stream().noneMatch(f -> f.profile.name.equalsIgnoreCase(friend))) {
            c.addFriend(friend);
        }
    }

    /** Lets the next view open on the first group and sends the test message. */
    public static void send(LumoraSocial social, String minecraftVersion) {
        SocialClient c = social == null ? null : social.client();
        if (c == null || c.circles().isEmpty()) {
            return;
        }
        group = c.circles().keySet().iterator().next();
        social.openNext(Conv.group(group));
        text = "Hallo aus Minecraft " + minecraftVersion + " (Lumora-Smoke-Test " + (System.currentTimeMillis() % 100000) + ")";
        c.chats().say(group, text, null, false);
    }

    /** "PASSED: …" or "FAILED: …" ("not run" without a configured server). */
    public static String result(LumoraSocial social) {
        if (!configured()) {
            return "not run (no Lumora Social server)";
        }
        SocialClient c = social == null ? null : social.client();
        if (c == null) {
            return "FAILED: " + (social == null ? "not started" : social.disabledReason());
        }
        if (c.status() != SocialClient.Status.ONLINE) {
            return "FAILED: " + c.status() + " " + c.statusText();
        }
        if (c.friends().isEmpty()) {
            return "FAILED: online as " + c.self().name + ", but no friend accepted the request";
        }
        if (c.circles().isEmpty()) {
            return "PASSED: online as " + c.self().name + ", " + c.friends().size() + " friend(s), in no encrypted group, so no message was tried";
        }
        if (text == null || group == null) {
            return "FAILED: test message not sent";
        }
        boolean confirmed = false;
        int replies = 0;
        Chats.History h = c.chats().history(group); // the view shows it
        for (Chats.Line m : h == null ? List.<Chats.Line>of() : h.lines()) {
            if (m.mine() && m.text().equals(text)) {
                confirmed = m.state() == Chats.Delivery.SENT;
            } else if (confirmed) {
                replies++;
            }
        }
        if (!confirmed) {
            return "FAILED: message not confirmed by the server";
        }
        return "PASSED: online as " + c.self().name + ", " + c.friends().size() + " friend(s), group \""
                + c.chats().groupName(group) + "\", message delivered" + (replies > 0 ? ", " + replies + " reply(s)" : "");
    }

    /** Problems for the smoke verdict (empty when no server is configured or everything passed). */
    public static List<String> problems(LumoraSocial social) {
        List<String> p = new ArrayList<>();
        String r = result(social);
        if (r.startsWith("FAILED")) {
            p.add("social " + r);
        }
        return p;
    }
}
