package dev.lumora.core.account;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;

/**
 * XChaCha20-Poly1305 as the launcher uses it ({@code secret.rs}, mod sealed): a random nonce of 24 bytes, then the
 * ciphertext with its tag. Java only has the variant with 12 bytes; the longer nonce is that one with a key made by
 * HChaCha20 (draft-irtf-cfrg-xchacha).
 */
final class Sealed {
    private static final int NONCE = 24;
    private static final int TAG = 16;

    private Sealed() {
    }

    static byte[] seal(byte[] key, byte[] boundTo, byte[] plain) throws IOException {
        byte[] nonce = new byte[NONCE];
        new SecureRandom().nextBytes(nonce);
        byte[] secret = run(Cipher.ENCRYPT_MODE, key, nonce, boundTo, plain, 0);
        byte[] out = Arrays.copyOf(nonce, NONCE + secret.length);
        System.arraycopy(secret, 0, out, NONCE, secret.length);
        return out;
    }

    static byte[] open(byte[] key, byte[] boundTo, byte[] sealed) throws IOException {
        if (sealed.length < NONCE + TAG) {
            throw new IOException("truncated");
        }
        return run(Cipher.DECRYPT_MODE, key, sealed, boundTo, sealed, NONCE);
    }

    private static byte[] run(int mode, byte[] key, byte[] nonce, byte[] boundTo, byte[] data, int from) throws IOException {
        byte[] own = subkey(key, nonce);
        try {
            byte[] iv = new byte[12];
            System.arraycopy(nonce, 16, iv, 4, 8);
            Cipher c = Cipher.getInstance("ChaCha20-Poly1305");
            c.init(mode, new SecretKeySpec(own, "ChaCha20"), new IvParameterSpec(iv));
            c.updateAAD(boundTo);
            return c.doFinal(data, from, data.length - from);
        } catch (GeneralSecurityException e) {
            throw new IOException("damaged, or encrypted with another key");
        } finally {
            Arrays.fill(own, (byte) 0);
        }
    }

    /** HChaCha20 with the first 16 bytes of {@code nonce}. */
    static byte[] subkey(byte[] key, byte[] nonce) {
        int[] s = new int[16];
        s[0] = 0x61707865;
        s[1] = 0x3320646e;
        s[2] = 0x79622d32;
        s[3] = 0x6b206574;
        ByteBuffer.wrap(key).order(ByteOrder.LITTLE_ENDIAN).asIntBuffer().get(s, 4, 8);
        ByteBuffer.wrap(nonce).order(ByteOrder.LITTLE_ENDIAN).asIntBuffer().get(s, 12, 4);
        for (int i = 0; i < 10; i++) {
            quarter(s, 0, 4, 8, 12);
            quarter(s, 1, 5, 9, 13);
            quarter(s, 2, 6, 10, 14);
            quarter(s, 3, 7, 11, 15);
            quarter(s, 0, 5, 10, 15);
            quarter(s, 1, 6, 11, 12);
            quarter(s, 2, 7, 8, 13);
            quarter(s, 3, 4, 9, 14);
        }
        ByteBuffer out = ByteBuffer.allocate(32).order(ByteOrder.LITTLE_ENDIAN);
        out.asIntBuffer().put(s, 0, 4).put(s, 12, 4);
        Arrays.fill(s, 0);
        return out.array();
    }

    private static void quarter(int[] s, int a, int b, int c, int d) {
        s[a] += s[b];
        s[d] = Integer.rotateLeft(s[d] ^ s[a], 16);
        s[c] += s[d];
        s[b] = Integer.rotateLeft(s[b] ^ s[c], 12);
        s[a] += s[b];
        s[d] = Integer.rotateLeft(s[d] ^ s[a], 8);
        s[c] += s[d];
        s[b] = Integer.rotateLeft(s[b] ^ s[c], 7);
    }
}
