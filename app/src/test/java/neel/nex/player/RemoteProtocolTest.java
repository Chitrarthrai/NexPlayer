package neel.nex.player;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.interfaces.RSAPublicKey;
import java.util.Arrays;
import java.util.List;

/**
 * Guard tests for the TV Remote protocol chunks (Android TV
 * Remote v2), adapted from the protocol-half delivery's
 * RemoteProtocolTest to the local chunk APIs: the private-LAN
 * gate is LanMedia.isPrivateV4 only (no fe80/IPv6 acceptance),
 * the pairing digest is RemotePairingChunk.secretDigest, and
 * session construction refuses any unpinned/short pin.
 * Source guards pin the Android-bound P0s that plain JVM tests
 * cannot reach (sealed storage, backup exclusion, stuck-key
 * release on close, discovery generation guard, full MIT
 * credit with the upstream commit).
 */
public class RemoteProtocolTest {

    private static String read(String rel) throws Exception {
        String[] candidates = {rel, "app/" + rel, "../app/" + rel};
        for (String c : candidates) {
            File f = new File(c);
            if (f.isFile()) return new String(Files.readAllBytes(f.toPath()),
                    StandardCharsets.UTF_8);
        }
        fail("cannot locate " + rel);
        return "";
    }

    private static String chunk(String name) throws Exception {
        return read("src/main/java/neel/nex/player/" + name);
    }

    // ---- protobuf codec ------------------------------------------

    @Test public void pbRoundTripAndFrame() throws Exception {
        byte[] msg = new RemotePbChunk.Writer().varint(1, 300).string(2, "tv")
                .message(10, new RemotePbChunk.Writer().varint(1, 23).varint(2, 3))
                .toBytes();
        List<RemotePbChunk.Field> f = RemotePbChunk.parse(msg);
        assertEquals(300, RemotePbChunk.find(f, 1).num);
        assertEquals("tv", RemotePbChunk.find(f, 2).str());
        assertEquals(23, RemotePbChunk.find(
                RemotePbChunk.find(f, 10).sub(), 1).num);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        RemotePbChunk.writeFrame(out, msg);
        assertArrayEquals(msg, RemotePbChunk.readFrame(
                new ByteArrayInputStream(out.toByteArray())));
    }

    @Test public void pbRejectsTruncatedAndBadField() throws Exception {
        try { RemotePbChunk.parse(new byte[]{0x12, 0x05, 0x01}); fail(); }
        catch (IllegalArgumentException expected) {}
        try { RemotePbChunk.parse(new byte[]{0x00}); fail(); }
        catch (IllegalArgumentException expected) {}
        // Truncated fixed32 (wire 5) must be bounds-checked.
        try { RemotePbChunk.parse(new byte[]{0x0D, 0x01, 0x02}); fail(); }
        catch (IllegalArgumentException expected) {}
        // Truncated fixed64 (wire 1) likewise.
        try { RemotePbChunk.parse(new byte[]{0x09, 0x01}); fail(); }
        catch (IllegalArgumentException expected) {}
        try { RemotePbChunk.parse(null); fail(); }
        catch (IllegalArgumentException expected) {}
        // Oversize frame length is refused before allocation:
        // varint length 1,000,001 with no payload behind it.
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        long len = RemotePbChunk.MAX_FRAME_BYTES + 1L;
        while ((len & ~0x7FL) != 0) {
            out.write((int) ((len & 0x7F) | 0x80));
            len >>>= 7;
        }
        out.write((int) len);
        try {
            RemotePbChunk.readFrame(new ByteArrayInputStream(out.toByteArray()));
            fail();
        } catch (IOException expected) {}
    }

    // ---- pairing code proof --------------------------------------

    @Test public void pairingDigestOrderAndUnsigned() throws Exception {
        KeyPairGenerator g = KeyPairGenerator.getInstance("RSA");
        g.initialize(2048);
        RSAPublicKey client = (RSAPublicKey) g.generateKeyPair().getPublic();
        RSAPublicKey server = (RSAPublicKey) g.generateKeyPair().getPublic();
        byte[] digest = RemotePairingChunk.secretDigest(client, server, "A1B2C3");
        MessageDigest sha = MessageDigest.getInstance("SHA-256");
        for (BigInteger v : new BigInteger[]{client.getModulus(),
                client.getPublicExponent(), server.getModulus(),
                server.getPublicExponent()}) {
            byte[] b = v.toByteArray();
            sha.update(b.length > 1 && b[0] == 0
                    ? Arrays.copyOfRange(b, 1, b.length) : b);
        }
        sha.update(new byte[]{(byte) 0xB2, (byte) 0xC3});
        assertArrayEquals(sha.digest(), digest);
        // Lower-case / padded input normalizes to the same digest.
        assertArrayEquals(digest,
                RemotePairingChunk.secretDigest(client, server, " a1b2c3 "));
    }

    @Test public void pairingCodeTrimAndGuards() {
        assertEquals("A1B2C3", RemotePairingChunk.normalizeCode("  a1b2c3 "));
        assertEquals("012345", RemotePairingChunk.normalizeCode("012345"));
        assertNull(RemotePairingChunk.normalizeCode(null));
        assertNull(RemotePairingChunk.normalizeCode(""));
        assertNull(RemotePairingChunk.normalizeCode("A1B2C"));
        assertNull(RemotePairingChunk.normalizeCode("A1B2C34"));
        assertNull(RemotePairingChunk.normalizeCode("A1B2CG"));
        assertNull(RemotePairingChunk.normalizeCode("A1 B2C"));
        byte[] digest = new byte[32];
        digest[0] = (byte) 0xA1;
        assertTrue(RemotePairingChunk.codeMatchesDigest(digest, "A1B2C3"));
        assertFalse(RemotePairingChunk.codeMatchesDigest(digest, "A2B2C3"));
        assertFalse(RemotePairingChunk.codeMatchesDigest(null, "A1B2C3"));
        assertFalse(RemotePairingChunk.codeMatchesDigest(digest, null));
    }

    @Test public void pairingCtorGuards() {
        // Public host and missing identity are refused before
        // any socket exists.
        try {
            new RemotePairingChunk(null, "8.8.8.8", "NexPlayer");
            fail();
        } catch (IllegalArgumentException expected) {}
        try {
            new RemotePairingChunk(null, "192.168.1.20", "NexPlayer");
            fail();
        } catch (IllegalArgumentException expected) {}
    }

    // ---- private-LAN gate: LanMedia.isPrivateV4 only -------------

    @Test public void privateLanGateIsLanMediaOnly() {
        assertTrue(RemoteIdentityChunk.isPrivateHost("192.168.1.20"));
        assertTrue(RemoteIdentityChunk.isPrivateHost("10.0.0.5"));
        assertTrue(RemoteIdentityChunk.isPrivateHost("172.16.0.5"));
        assertTrue(RemoteIdentityChunk.isPrivateHost("172.31.0.5"));
        assertTrue(RemoteIdentityChunk.isPrivateHost("169.254.1.5"));
        // No IPv6/link-local acceptance: the gate is the shared
        // LanMedia.isPrivateV4 dotted-quad check and nothing else.
        assertFalse(RemoteIdentityChunk.isPrivateHost("fe80::1"));
        assertFalse(RemoteIdentityChunk.isPrivateHost("::1"));
        assertFalse(RemoteIdentityChunk.isPrivateHost("8.8.8.8"));
        assertFalse(RemoteIdentityChunk.isPrivateHost("172.32.0.5"));
        assertFalse(RemoteIdentityChunk.isPrivateHost("192.169.1.5"));
        assertFalse(RemoteIdentityChunk.isPrivateHost("tv.local"));
        assertFalse(RemoteIdentityChunk.isPrivateHost("192.168.001.5"));
        assertFalse(RemoteIdentityChunk.isPrivateHost("192.168.1"));
        assertFalse(RemoteIdentityChunk.isPrivateHost("192.168.1.1.1"));
        assertFalse(RemoteIdentityChunk.isPrivateHost(" 192.168.1.5"));
        assertFalse(RemoteIdentityChunk.isPrivateHost(""));
        assertFalse(RemoteIdentityChunk.isPrivateHost(null));
        // The gate delegates to LanMedia, it does not reimplement.
        assertEquals(LanMedia.isPrivateV4("192.168.1.20"),
                RemoteIdentityChunk.isPrivateHost("192.168.1.20"));
        assertEquals(LanMedia.isPrivateV4("fe80::1"),
                RemoteIdentityChunk.isPrivateHost("fe80::1"));
    }

    // ---- session guards + message shapes -------------------------

    private static RemoteSessionChunk.Listener noopListener() {
        return new RemoteSessionChunk.Listener() {
            @Override public void onReady() {}
            @Override public void onVolume(int level, int max, boolean muted) {}
            @Override public void onPower(boolean on) {}
            @Override public void onClosed(Exception reason) {}
        };
    }

    @Test public void sessionRequiresMandatory32BytePin() {
        // No unpinned session, ever — null and short pins and a
        // public host are refused in the constructor.
        try {
            new RemoteSessionChunk(null, "192.168.1.20", null, noopListener());
            fail();
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("pin"));
        }
        try {
            new RemoteSessionChunk(null, "192.168.1.20",
                    new byte[31], noopListener());
            fail();
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("pin"));
        }
        try {
            new RemoteSessionChunk(null, "8.8.8.8",
                    new byte[32], noopListener());
            fail();
        } catch (IllegalArgumentException expected) {}
        try {
            new RemoteSessionChunk(null, "192.168.1.20",
                    new byte[32], null);
            fail();
        } catch (IllegalArgumentException expected) {}
    }

    @Test public void sessionKeyAndTextMessages() {
        List<RemotePbChunk.Field> key = RemotePbChunk.parse(
                RemoteSessionChunk.keyMessage(
                        RemoteSessionChunk.KEY_CENTER,
                        RemoteSessionChunk.KEY_START_LONG));
        List<RemotePbChunk.Field> inner =
                RemotePbChunk.find(key, 10).sub();
        assertEquals(RemoteSessionChunk.KEY_CENTER,
                RemotePbChunk.find(inner, 1).num);
        assertEquals(RemoteSessionChunk.KEY_START_LONG,
                RemotePbChunk.find(inner, 2).num);
        assertEquals(1, RemoteSessionChunk.KEY_START_LONG);
        assertEquals(2, RemoteSessionChunk.KEY_END_LONG);
        assertEquals(3, RemoteSessionChunk.KEY_SHORT);

        List<RemotePbChunk.Field> text = RemotePbChunk.parse(
                RemoteSessionChunk.textMessage("hi", 7, 9));
        List<RemotePbChunk.Field> ime = RemotePbChunk.find(text, 21).sub();
        assertEquals(7, RemotePbChunk.find(ime, 1).num);
        assertEquals(9, RemotePbChunk.find(ime, 2).num);
    }

    @Test public void sessionVolumeMutePowerHelpersExist() throws Exception {
        // Grafted helpers: present, boolean-returning like sendKey.
        for (String name : new String[]{"volumeUp", "volumeDown",
                "mute", "power", "isOpen"}) {
            assertEquals(name, boolean.class, RemoteSessionChunk.class
                    .getDeclaredMethod(name).getReturnType());
        }
        assertEquals(void.class, RemoteSessionChunk.class
                .getDeclaredMethod("releaseAllKeys").getReturnType());
    }

    // ---- source guards for the Android-bound P0s -----------------

    @Test public void fullMitCreditWithUpstreamCommit() throws Exception {
        for (String name : new String[]{"RemotePbChunk.java",
                "RemoteIdentityChunk.java", "RemotePairingChunk.java",
                "RemoteSessionChunk.java", "RemoteDiscoveryChunk.java"}) {
            String src = chunk(name);
            assertTrue(name, src.contains("Copyright (c) 2026 Shivu"));
            assertTrue(name, src.contains(
                    "64c004ecfeca86fabc8f06015a94417c446a5ab7"));
            assertTrue(name, src.contains(
                    "WITHOUT WARRANTY OF ANY KIND,"));
            assertTrue(name, src.contains(
                    "IN NO EVENT SHALL THE AUTHORS OR COPYRIGHT"));
            assertTrue(name, src.contains(
                    "The above copyright notice and this permission "
                            + "notice shall be"));
        }
    }

    @Test public void sealedStorageInBackupExcludedPrefs() throws Exception {
        String identity = chunk("RemoteIdentityChunk.java");
        // Storage is the existing backup-excluded prefs file.
        assertTrue(identity.contains("PrefsKeysChunk.NAME"));
        assertFalse(identity.contains("nexplayer_remote"));
        // isSealed is checked before every reveal, and a seal
        // result that is not sealed is refused, never stored.
        assertTrue(identity.indexOf("SecretStore.isSealed(stored)")
                < identity.indexOf("SecretStore.reveal(stored)"));
        assertTrue(identity.contains("!SecretStore.isSealed(sealed)"));
        // Both backup rule files exclude that prefs file.
        assertTrue(read("src/main/res/xml/backup_rules.xml")
                .contains("path=\"nexplayer.xml\""));
        assertTrue(read("src/main/res/xml/data_extraction_rules.xml")
                .contains("path=\"nexplayer.xml\""));
    }

    @Test public void pinnedSessionAndPairingOnlyUnpinned()
            throws Exception {
        String identity = chunk("RemoteIdentityChunk.java");
        assertTrue(identity.contains("connectPinned"));
        assertTrue(identity.contains("connectPairing"));
        assertTrue(identity.contains("pinSha256.length != 32"));
        String session = chunk("RemoteSessionChunk.java");
        assertTrue(session.contains("identity.connectPinned("));
        assertFalse(session.contains("connectPairing"));
        String pairing = chunk("RemotePairingChunk.java");
        assertTrue(pairing.contains("identity.connectPairing("));
        assertFalse(pairing.contains("connectPinned"));
    }

    @Test public void stuckKeyReleaseAndSingleClose() throws Exception {
        String session = chunk("RemoteSessionChunk.java");
        // close() releases held keys BEFORE marking closed, so
        // END_LONG still reaches the TV.
        int close = session.indexOf("public void close()");
        assertTrue(close >= 0);
        String body = session.substring(close, close + 400);
        assertTrue(body.indexOf("releaseAllKeys()")
                < body.indexOf("closed = true"));
        assertTrue(session.contains("keyMessage(keyCode, KEY_END_LONG)"));
        // Single connect attempt, single failure/onClosed path.
        assertTrue(session.contains("connectStarted.compareAndSet"));
        assertTrue(session.contains("failStarted.compareAndSet"));
        assertTrue(session.contains("closedNotified.compareAndSet"));
        assertTrue(session.contains("volatile SSLSocket socket"));
        assertTrue(session.contains("volatile OutputStream out"));
        assertTrue(session.contains("volatile boolean closed"));
    }

    @Test public void sessionWritesNeverOnCallerThread()
            throws Exception {
        // Device crash 2026-12-28: swipe touch handler wrote the
        // TLS socket on the main thread
        // (NetworkOnMainThreadException). Every frame must queue
        // on the single ordered writer; writeFrame may appear
        // only inside that writer runnable.
        String session = chunk("RemoteSessionChunk.java");
        assertTrue(session.contains("nexplayer-tv-remote-writer"));
        assertTrue(session.contains("writer.execute(new Runnable()"));
        int write = session.indexOf("RemotePbChunk.writeFrame(o, msg)");
        assertTrue(write > session.indexOf("private boolean sendLocked"));
        assertEquals(write,
                session.lastIndexOf("RemotePbChunk.writeFrame(o, msg)"));
        // close queues socket close behind END_LONG releases.
        int close = session.indexOf("public void close()");
        String body = session.substring(close, close + 1600);
        assertTrue(body.indexOf("releaseAllKeys()")
                < body.indexOf("writer.execute"));
        assertTrue(body.contains("writer.shutdown()"));
    }

    @Test public void discoveryDedupeMainThreadGeneration()
            throws Exception {
        String discovery = chunk("RemoteDiscoveryChunk.java");
        assertTrue(discovery.contains("_androidtvremote2._tcp."));
        assertTrue(discovery.contains("gen != generation"));
        assertTrue(discovery.contains("generation++"));
        assertTrue(discovery.contains("Looper.getMainLooper()"));
        assertTrue(discovery.contains("nameByHost"));
        assertTrue(discovery.contains("hostByService"));
        // The only host gate is the LanMedia-backed identity one.
        assertTrue(discovery.contains(
                "RemoteIdentityChunk.isPrivateHost(host)"));
        assertFalse(discovery.contains("fe80"));
    }
}
