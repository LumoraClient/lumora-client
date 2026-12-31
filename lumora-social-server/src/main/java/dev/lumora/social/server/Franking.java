package dev.lumora.social.server;

import com.google.gson.JsonArray;
import dev.lumora.social.Js;
import dev.lumora.social.Rules;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.BufferUnderflowException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;

/**
 * Message franking: the server confirms a value that fixes the content of an encrypted message, without learning anything about
 * it. In a report the player hands over the content, whose key is in it, and only then can the server check that it was sent
 * like this, by whom, when and in which chat. See {@code docs/social-e2ee/CHAT.md}; the clients have the same in Rust.
 */
final class Franking {
    static final int VALUE = 32;
    /** The value and what the server made of it. */
    static final int PROOF = 2 * VALUE;
    /** As much as fits into a message. */
    static final int CONTENT_MAX = 18 * 1024;
    private static final int KEY_AT = 18;
    private static final int KEY = 32;
    private static final int FILES_MAX = 10;
    private static final List<String> KINDS = List.of("file", "png", "jpeg", "gif", "webp");

    private final byte[] key;

    /** @param key known to this server only; with another one nothing from before can be proven any more */
    Franking(byte[] key) {
        this.key = key.clone();
    }

    private static byte[] mac(byte[] key, String label, byte[] content) {
        try {
            Mac m = Mac.getInstance("HmacSHA256");
            m.init(new SecretKeySpec(key, "HmacSHA256"));
            return m.doFinal(KeyFormat.framed(label, content));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    /** What the sender of this content fixed it with; null if it is too short to be one. */
    static byte[] value(byte[] content) {
        if (content.length < KEY_AT + KEY) {
            return null;
        }
        byte[] rest = new KeyFormat.Bytes().add(Arrays.copyOf(content, KEY_AT))
                .add(Arrays.copyOfRange(content, KEY_AT + KEY, content.length)).get();
        return mac(Arrays.copyOfRange(content, KEY_AT, KEY_AT + KEY), "Frank", rest);
    }

    private byte[] stamp(byte[] value, String conv, String sender, long at) {
        return mac(key, "Stamp", new KeyFormat.Bytes().add(value).id(sender).u64(at).add(conv.getBytes(StandardCharsets.US_ASCII)).get());
    }

    /** What everybody in the chat gets with the message. */
    byte[] proof(byte[] value, String conv, String sender, long at) {
        return new KeyFormat.Bytes().add(value).add(stamp(value, conv, sender, at)).get();
    }

    /** Whether this account sent exactly this into this chat, and this server saw it at that time. */
    boolean proven(byte[] content, byte[] stamp, String conv, String sender, long at) {
        byte[] value = value(content);
        return value != null && MessageDigest.isEqual(stamp, stamp(value, conv, sender, at));
    }

    /** What a proven message says, or a change of one; null if a player sees nothing of it. */
    static Persistence.Said read(byte[] content, boolean mine, long at) {
        ByteBuffer b = ByteBuffer.wrap(content);
        try {
            int version = b.get();
            int kind = b.get();
            b.position(KEY_AT + KEY);
            if (version != 1 || kind != 1 && kind != 2) {
                return null;
            }
            JsonArray files = new JsonArray();
            String link = null;
            if (kind == 1) {
                b.get(); // forwarded
                b.position(b.position() + 16); // the quoted message
                int mentioned = b.get() & 0xff;
                b.position(b.position() + 16 * mentioned);
                files = files(b);
                if (b.get() != 0) {
                    link = text(b);
                    text(b);
                    text(b);
                }
            } else {
                b.position(b.position() + 16); // the message that was changed
            }
            String text = Rules.clean(text(b), Rules.MESSAGE_MAX, true);
            if (b.hasRemaining()) {
                return null;
            }
            return new Persistence.Said(mine, at, text, kind == 2, files, link == null ? null : Rules.clean(link, 1000, false));
        } catch (BufferUnderflowException | IllegalArgumentException | CharacterCodingException e) {
            return null; // the clients do not show it either
        }
    }

    private static JsonArray files(ByteBuffer b) throws CharacterCodingException {
        int n = b.get() & 0xff;
        if (n > FILES_MAX) {
            throw new IllegalArgumentException();
        }
        JsonArray out = new JsonArray();
        for (int i = 0; i < n; i++) {
            String id = HexFormat.of().formatHex(bytes(b, 16));
            String key = KeyFormat.text(bytes(b, 32));
            String hash = KeyFormat.text(bytes(b, 32));
            long size = b.getInt() & 0xffffffffL;
            int kind = b.get() & 0xff;
            int width = b.getShort() & 0xffff;
            int height = b.getShort() & 0xffff;
            out.add(Js.obj().put("id", id).put("key", key).put("hash", hash).put("size", size)
                    .put("kind", KINDS.get(kind < KINDS.size() ? kind : 0)).put("width", width).put("height", height)
                    .put("name", Rules.clean(text(b), 255, false)).json());
        }
        return out;
    }

    private static byte[] bytes(ByteBuffer b, int n) {
        byte[] out = new byte[n];
        b.get(out);
        return out;
    }

    private static String text(ByteBuffer b) throws CharacterCodingException {
        return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes(b, b.getShort() & 0xffff))).toString();
    }
}
