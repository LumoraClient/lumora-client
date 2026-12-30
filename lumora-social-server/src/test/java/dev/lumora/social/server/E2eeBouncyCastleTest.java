package dev.lumora.social.server;

import org.bouncycastle.crypto.params.X25519PrivateKeyParameters;
import org.bouncycastle.mls.TreeKEM.LeafNode;
import org.bouncycastle.mls.TreeKEM.LifeTime;
import org.bouncycastle.mls.codec.Capabilities;
import org.bouncycastle.mls.codec.Credential;
import org.bouncycastle.mls.codec.CredentialType;
import org.bouncycastle.mls.codec.KeyPackage;
import org.bouncycastle.mls.codec.MLSInputStream;
import org.bouncycastle.mls.codec.MLSMessage;
import org.bouncycastle.mls.codec.MLSOutputStream;
import org.bouncycastle.mls.crypto.MlsCipherSuite;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * KeyPackages between {@link MlsPackage} and the MLS implementation of BouncyCastle, in both directions. BouncyCastle 1.87
 * refuses extensions it does not know, so it cannot read packages of last resort; those are only read by {@link MlsPackage}.
 */
class E2eeBouncyCastleTest {
    private static final String ACCOUNT = SocialServerTest.MAX.uuid;

    /** What BouncyCastle has to find in a package of this device. */
    static void check(byte[] bytes, String account, byte[] device) throws Exception {
        KeyPackage k = (KeyPackage) MLSInputStream.decode(bytes, KeyPackage.class);
        assertTrue(k.verify(), "signatures");
        assertEquals(MlsCipherSuite.getSuite((short) MlsPackage.SUITE).getSuiteID(), k.getSuite().getSuiteID());
        LeafNode leaf = k.getLeafNode();
        assertTrue(leaf.verifyLifetime());
        assertArrayEquals(device, leaf.getSignatureKey());
        assertEquals(CredentialType.basic, leaf.getCredential().getCredentialType());
        assertArrayEquals(MlsPackage.credential(account, E2ee.deviceId(device)), leaf.getCredential().getIdentity());
        assertArrayEquals(bytes, MLSOutputStream.encode(k), "written the same way again");
    }

    /** A package as BouncyCastle makes it, for a device of Lumora. */
    static byte[] create(String account, E2ee.Key device) throws Exception {
        MlsCipherSuite suite = MlsCipherSuite.getSuite((short) MlsPackage.SUITE);
        long now = System.currentTimeMillis() / 1000;
        LifeTime month = new LifeTime(new MLSInputStream(E2ee.bytes(now - MlsPackage.BEFORE, now + MlsPackage.LIFETIME)));
        LeafNode leaf = new LeafNode(suite, x25519(), device.pub, Credential.forBasic(MlsPackage.credential(account,
                E2ee.deviceId(device.pub))), new Capabilities(), month, List.of(), device.seed);
        return MLSOutputStream.encode(new KeyPackage(suite, x25519(), leaf, List.of(), device.seed));
    }

    private static byte[] x25519() {
        return new X25519PrivateKeyParameters(E2ee.random(32), 0).generatePublicKey().getEncoded();
    }

    @Test
    void bouncyCastleReadsOurs() throws Exception {
        E2ee.Key device = E2ee.Key.create();
        byte[] ours = MlsPackage.create(ACCOUNT, device, false);
        check(ours, ACCOUNT, device.pub);
        // the last byte belongs to the signature
        ours[ours.length - 1] ^= 1;
        assertFalse(((KeyPackage) MLSInputStream.decode(ours, KeyPackage.class)).verify());
    }

    @Test
    void weReadTheOnesOfBouncyCastle() throws Exception {
        E2ee.Key device = E2ee.Key.create();
        E2ee.Device d = E2ee.Device.of("0f".repeat(16), E2ee.GAME, device.pub, 1);
        E2ee.DeviceList list = new E2ee.DeviceList(ACCOUNT, 1, E2ee.Key.create().pub, 1, 1, List.of(d));
        byte[] theirs = create(ACCOUNT, device);
        assertEquals(d, MlsPackage.read(theirs).owner(list, List.of(), System.currentTimeMillis()));
        KeyPackage k = (KeyPackage) MLSInputStream.decode(theirs, KeyPackage.class);
        byte[] message = MLSOutputStream.encode(MLSMessage.keyPackage(k));
        assertThrows(IllegalArgumentException.class, () -> MlsPackage.read(message), "agreed is the bare package, not an MLSMessage");
    }

    /** The same signature, by the form with label and length of RFC 9420. */
    @Test
    void signaturesWithALabelAreTheSame() throws Exception {
        MlsCipherSuite suite = MlsCipherSuite.getSuite((short) MlsPackage.SUITE);
        E2ee.Key k = E2ee.Key.create();
        byte[] content = E2ee.random(100);
        assertArrayEquals(suite.signWithLabel(k.seed, "Test", content), k.raw(E2ee.named("MLS 1.0 Test", content)));
        assertTrue(suite.verifyWithLabel(k.pub, "Test", content, k.raw(E2ee.named("MLS 1.0 Test", content))));
        assertFalse(suite.verifyWithLabel(k.pub, "Test", content, k.sign("Test", content)), "ours never counts for MLS");
    }
}
