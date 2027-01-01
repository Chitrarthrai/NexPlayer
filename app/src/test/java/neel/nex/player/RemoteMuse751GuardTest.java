package neel.nex.player;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;

import java.io.File;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.List;

/** 7.5.1 Muse-half remainders (A3/A14/A15/A18/A25/A26/A28/
 *  A29/A31) + missing-item guards. Pure logic where possible,
 *  source guards for Android-bound wiring. */
public class RemoteMuse751GuardTest {

    private static String read(String rel) throws Exception {
        String[] candidates = {rel, "app/" + rel, "../app/" + rel,
                "../" + rel};
        for (String c : candidates) {
            File f = new File(c);
            if (f.isFile()) return new String(
                    Files.readAllBytes(f.toPath()),
                    StandardCharsets.UTF_8);
        }
        fail("cannot locate " + rel);
        return "";
    }

    private static final String PIN_A =
            "0123456789abcdef0123456789abcdef"
                    + "0123456789abcdef0123456789abcdef";
    private static final String PIN_B =
            "fedcba9876543210fedcba9876543210"
                    + "fedcba9876543210fedcba9876543210";

    @Test public void a3SplitTimeouts() {
        // Standby escalation (29 Dec device report): flat 4s
        // aborted every screen-off attempt before the TV's
        // SYN retransmits could land.
        assertEquals(6_000, RemoteSessionChunk.TCP_TIMEOUT_MS);
        assertEquals(6_000,
                RemoteSessionChunk.tcpTimeoutForAttempt(0));
        assertEquals(12_000,
                RemoteSessionChunk.tcpTimeoutForAttempt(1));
        assertEquals(20_000,
                RemoteSessionChunk.tcpTimeoutForAttempt(2));
        assertEquals(20_000,
                RemoteSessionChunk.tcpTimeoutForAttempt(9));
        assertTrue(RemoteSessionChunk.HANDSHAKE_TIMEOUT_MS
                > RemoteSessionChunk.TCP_TIMEOUT_MS);
    }

    @Test public void wakeBurstMdnsQueryShape() {
        byte[] q = RemoteWakeChunk.mdnsQuery(
                "_androidtvremote2._tcp.local");
        assertEquals(0, q[0]); assertEquals(1, q[5]);
        assertEquals(17, q[12]);
        assertEquals(12, q[q.length - 3]);
        assertEquals(1, q[q.length - 1]);
    }

    @Test public void castConnectFrameAndEurekaMac() {
        byte[] f = RemoteWakeChunk.castConnectFrame();
        int len = ((f[0] & 0xFF) << 24) | ((f[1] & 0xFF) << 16)
                | ((f[2] & 0xFF) << 8) | (f[3] & 0xFF);
        assertEquals(f.length - 4, len);
        String body = new String(f, 4, len,
                java.nio.charset.StandardCharsets.UTF_8);
        assertTrue(body.contains("sender-nexwake"));
        assertTrue(body.contains("receiver-0"));
        assertTrue(body.contains(
                "urn:x-cast:com.google.cast.tp.connection"));
        assertTrue(body.contains("{\"type\":\"CONNECT\"}"));
        assertEquals("AA:BB:CC:DD:EE:FF",
                RemoteWakeChunk.macFromEureka(
                        "{\"mac_address\":\"aa:bb:cc:dd:ee:ff\"}"));
        assertEquals("", RemoteWakeChunk.macFromEureka("{}"));
        assertEquals("", RemoteWakeChunk.macFromEureka(null));
        assertEquals(224, RemoteUiChunk.KEY_WAKEUP);
    }

    @Test public void a14GraphemeDeleteCount() {
        assertEquals(1, RemotePadChunk.deleteCount("\uD83D\uDE00"));
        // ZWJ family is one grapheme cluster.
        assertEquals(1, RemotePadChunk.deleteCount(
                "\uD83D\uDC68\u200D\uD83D\uDC69\u200D"
                        + "\uD83D\uDC67"));
        assertEquals(3, RemotePadChunk.deleteCount("a\uD83D\uDE00b"));
        assertEquals(0, RemotePadChunk.deleteCount(""));
        // Prefix never splits a surrogate pair.
        assertEquals(1, RemotePadChunk.commonPrefix(
                "a\uD83D\uDE00", "a\uD83D\uDE01"));
        assertEquals(3, RemotePadChunk.commonPrefix(
                "a\uD83D\uDE00x", "a\uD83D\uDE00y"));
    }

    @Test public void a14TextInsertRangeAtZero() {
        byte[] msg = RemoteSessionChunk.textMessage("hi", 7, 9);
        List<RemotePbChunk.Field> outer = RemotePbChunk.parse(msg);
        RemotePbChunk.Field batch = RemotePbChunk.find(outer, 21);
        RemotePbChunk.Field edit = RemotePbChunk.find(
                batch.sub(), 3);
        RemotePbChunk.Field field = RemotePbChunk.find(
                edit.sub(), 2);
        List<RemotePbChunk.Field> f = field.sub();
        // AF: bare sendText inserts at offset 0; typing
        // diffs carry their own old-field offset.
        assertEquals(0, RemotePbChunk.find(f, 1).num);
        assertEquals(0, RemotePbChunk.find(f, 2).num);
    }

    @Test public void a27KnownFields() {
        for (int n : new int[]{1, 2, 8, 20, 21, 22, 40, 50}) {
            assertTrue(RemoteSessionChunk.isKnownField(n));
        }
        for (int n : new int[]{0, 9, 10, 30, 90, 999}) {
            assertFalse(RemoteSessionChunk.isKnownField(n));
        }
    }

    @Test public void a8A18A31Classify() {
        assertEquals("pin-mismatch", RemoteUiChunk.classifyFailure(
                new RemoteIdentityChunk.PinMismatchException("x")));
        assertEquals("non-rsa-cert", RemoteUiChunk.classifyFailure(
                new java.io.IOException("wrap",
                        new RemoteIdentityChunk
                                .NonRsaCertException("x"))));
        assertEquals("cert-validity", RemoteUiChunk.classifyFailure(
                new RemoteIdentityChunk.CertValidityException(
                        "x", null)));
        assertEquals(R.string.remote_pair_ec,
                RemoteUiChunk.pairFailureMessage(
                        new RemoteIdentityChunk
                                .NonRsaCertException("x"), false));
        assertEquals(R.string.remote_pair_clock,
                RemoteUiChunk.pairFailureMessage(
                        new RemoteIdentityChunk
                                .CertValidityException("x", null),
                        true));
        assertEquals(R.string.remote_pair_unreachable,
                RemoteUiChunk.pairFailureMessage(
                        new java.io.IOException("no"), false));
    }

    @Test public void a29WakeBindAndBroadcast() throws Exception {
        List<InetAddress> candidates = Arrays.asList(
                InetAddress.getByName("10.8.0.2"),
                InetAddress.getByName("192.168.1.20"));
        assertEquals("192.168.1.20",
                RemoteWakeChunk.pickBindAddress(
                        candidates, "192.168.1.50")
                        .getHostAddress());
        // No same-/24 address: unbound, never the VPN address.
        assertNull(RemoteWakeChunk.pickBindAddress(
                candidates, "192.168.2.60"));
        assertEquals("192.168.1.255", RemoteWakeChunk.broadcastFor(
                "192.168.1.20", 24, "192.168.1.50"));
        assertEquals("192.168.255.255",
                RemoteWakeChunk.broadcastFor(
                        "192.168.1.20", 16, "192.168.9.50"));
        assertNull(RemoteWakeChunk.broadcastFor(
                "192.168.1.20", 24, "192.168.2.60"));
    }

    @Test public void a30StoreDecodeDedupes() {
        String raw = "One\t192.168.1.50\t" + PIN_A
                + "\nDupHost\t192.168.1.50\t" + PIN_B
                + "\nDupPin\t192.168.1.51\t" + PIN_A
                + "\nTwo\t192.168.1.52\t" + PIN_B;
        List<RemoteStoreChunk.Tv> back =
                RemoteStoreChunk.decode(raw);
        assertEquals(2, back.size());
        assertEquals("One", back.get(0).name);
        assertEquals("Two", back.get(1).name);
    }

    @Test public void remoteWiringGuards() throws Exception {
        String ui = read("src/main/java/neel/nex/player/"
                + "RemoteUiChunk.java");
        assertTrue(ui.contains("storeBg")); // A25 off-main
        assertTrue(ui.contains("volatile int connectGen"));
        assertFalse(ui.contains("RejectionGate")); // CQ
        assertTrue(ui.contains("isConnectingOrConnected"));
        String pad = read("src/main/java/neel/nex/player/"
                + "RemotePadChunk.java");
        assertTrue(pad.contains("typingDirty")); // A13 owed
        assertTrue(pad.contains("onKeyboardHidden")); // A15
        assertTrue(pad.contains("savedPadClearance")); // A16
        assertTrue(pad.contains("deviceDialog")); // A17
        assertTrue(pad.contains("void onPower")); // A28
        assertTrue(pad.contains("resetMute"));
        String store = read("src/main/java/neel/nex/player/"
                + "RemoteStoreChunk.java");
        assertTrue(store.contains("writesBlocked")); // A26
        assertTrue(store.contains("noteEnabled"));
        String wake = read("src/main/java/neel/nex/player/"
                + "RemoteWakeChunk.java");
        assertTrue(wake.contains("bindSocket")); // A29 Network
        assertTrue(wake.contains("MulticastLock"));
        String list = read("src/main/java/neel/nex/player/"
                + "RemoteListChunk.java");
        assertTrue(list.contains("pairRetryArmed")); // A18
        assertTrue(list.contains("openDialogs")); // A17
        String pairing = read("src/main/java/neel/nex/player/"
                + "RemotePairingChunk.java");
        assertTrue(pairing.contains(
                "(RSAPublicKey) chain[0].getPublicKey()")); // CQ Pocket
    }

    @Test public void platformGuards() throws Exception {
        String browser = read("src/main/java/neel/nex/player/"
                + "BrowserStateChunk.java");
        assertTrue(browser.contains("onSaveInstanceState")); // D5
        assertTrue(browser.contains("onRestoreInstanceState"));
        assertFalse(browser.contains("pendingCopyDestPass = in"));
        String secret = read("src/main/java/neel/nex/player/"
                + "SecretStore.java");
        assertTrue(secret.contains(
                "private static synchronized SecretKey key()"));
        String apk = read("src/main/java/neel/nex/player/"
                + "ApkInstaller.java");
        assertTrue(apk.contains("IS_PENDING")); // D15
        assertTrue(apk.contains("OWNER_PACKAGE_NAME"));
        String diag = read("src/main/java/neel/nex/player/"
                + "ApkDiagChunk.java");
        assertTrue(diag.contains("INSTALL_IN_FLIGHT"));
        String fgs = read("src/main/java/neel/nex/player/"
                + "ModuleForegroundService.java");
        assertTrue(fgs.contains("shownNotifIds.clear()")); // D11
        String nav = read("src/main/res/layout/"
                + "view_bottom_nav.xml");
        assertTrue(nav.contains("ellipsize")); // D14
        assertTrue(nav.contains("minHeight"));
    }
}
