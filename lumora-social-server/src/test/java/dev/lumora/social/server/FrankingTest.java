package dev.lumora.social.server;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.HexFormat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What makes a report of an encrypted message believable. */
class FrankingTest {
    private static final String CONV = "d:" + "1".repeat(32) + ":" + "2".repeat(32);
    private static final String SENDER = "1".repeat(32);

    private static byte[] content() {
        byte[] b = new byte[100];
        for (int i = 0; i < b.length; i++) {
            b[i] = (byte) i;
        }
        return b;
    }

    /** The clients (tests/content.rs of lumora-e2ee) come to the same one. */
    @Test
    void theValueIsTheOneOfTheClients() {
        assertEquals("8a2df14bda4d482d1d3cd00fb62d935eead6dfe74c823463771f768b3f2bbf72", HexFormat.of().formatHex(Franking.value(content())));
        assertNull(Franking.value(new byte[49]));
    }

    /** What the team sees of a text with everything a message can have. */
    @Test
    void aMessageIsReadLikeInTheClients() {
        byte[] start = new KeyFormat.Bytes().u8(1).u8(1).add(new byte[48]).u8(1).add(new byte[16]).get();
        KeyFormat.Bytes b = new KeyFormat.Bytes().add(start).u8(2).id("a".repeat(32)).id("b".repeat(32)); // two are mentioned
        b.u8(1).id("c".repeat(32)).add(new byte[64]).u32(500).u8(1).u8(0).u8(40).u8(0).u8(30).u8(0).u8(5).add("a.png".getBytes());
        b.u8(1).u8(0).u8(9).add("https://a".getBytes()).u8(0).u8(1).add("T".getBytes()).u8(0).u8(0);
        Persistence.Said said = Franking.read(b.u8(0).u8(2).add("Hi".getBytes()).get(), false, 7);
        assertEquals("Hi", said.text());
        assertEquals("https://a", said.link());
        assertEquals(1, said.files().size());
        String file = said.files().get(0).toString();
        assertTrue(file.contains("\"name\":\"a.png\"") && file.contains("\"width\":40") && file.contains("\"size\":500"), file);
        assertNull(Franking.read(new KeyFormat.Bytes().add(start).u8(200).get(), false, 7), "cut off");
    }

    @Test
    void everythingAboutAMessageIsFixed() {
        Franking server = new Franking(new byte[32]);
        byte[] content = content();
        byte[] proof = server.proof(Franking.value(content), CONV, SENDER, 5);
        byte[] stamp = Arrays.copyOfRange(proof, Franking.VALUE, Franking.PROOF);
        assertTrue(server.proven(content, stamp, CONV, SENDER, 5));
        assertFalse(server.proven(content, stamp, CONV, SENDER, 6), "another time");
        assertFalse(server.proven(content, stamp, CONV, "2".repeat(32), 5), "another sender");
        assertFalse(server.proven(content, stamp, CONV + "3", SENDER, 5), "another chat");
        for (int i = 0; i < content.length; i++) {
            byte[] forged = content.clone();
            forged[i] ^= 1;
            assertFalse(server.proven(forged, stamp, CONV, SENDER, 5), "byte " + i);
        }
        for (int i = 0; i < stamp.length; i++) {
            byte[] forged = stamp.clone();
            forged[i] ^= 1;
            assertFalse(server.proven(content, forged, CONV, SENDER, 5), "stamp " + i);
        }
        assertFalse(server.proven(content, new byte[0], CONV, SENDER, 5));
        assertFalse(new Franking(new byte[]{1}).proven(content, stamp, CONV, SENDER, 5), "another server");
    }
}
