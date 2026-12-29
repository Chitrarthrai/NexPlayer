package neel.nex.player;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;

import java.io.EOFException;
import java.io.File;
import java.io.IOException;
import java.net.ConnectException;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import javax.net.ssl.SSLException;
import javax.net.ssl.SSLHandshakeException;
import javax.net.ssl.SSLKeyException;
import javax.net.ssl.SSLPeerUnverifiedException;
import javax.net.ssl.SSLProtocolException;

/** 7.5.3 Cast+Remote loop fix, Remote half: pairing
 *  rejection classifier (incl. the Connection reset /
 *  SSLProtocolException holes), 3-strike cap with standby
 *  decay, probe-before-save ordering, wake gate. Pure
 *  logic where possible, source guards for Android-bound
 *  wiring (existing style). */
public class RemotePairingRejectionTest {

    private static String read(String name) throws Exception {
        String[] candidates = {
                "app/src/main/java/neel/nex/player/" + name,
                "src/main/java/neel/nex/player/" + name,
                "../app/src/main/java/neel/nex/player/" + name};
        for (String c : candidates) {
            File f = new File(c);
            if (f.isFile()) return new String(
                    Files.readAllBytes(f.toPath()),
                    StandardCharsets.UTF_8);
        }
        fail("cannot locate " + name);
        return "";
    }

    @Test public void classifierRejectionClasses() {
        // The two holes that kept the loop alive:
        assertEquals("connection-reset",
                RemoteUiChunk.classifyFailure(
                        new SocketException("Connection reset")));
        assertEquals("connection-reset",
                RemoteUiChunk.classifyFailure(new IOException(
                        "wrap", new SocketException(
                                "Connection reset by peer"))));
        assertEquals("ssl-protocol",
                RemoteUiChunk.classifyFailure(
                        new SSLProtocolException(
                                "protocol_version")));
        assertEquals("ssl-handshake",
                RemoteUiChunk.classifyFailure(
                        new SSLHandshakeException(
                                "handshake_failure")));
        assertEquals("ssl", RemoteUiChunk.classifyFailure(
                new SSLException("alert")));
        assertEquals("certificate",
                RemoteUiChunk.classifyFailure(
                        new SSLPeerUnverifiedException("x")));
        assertEquals("eof", RemoteUiChunk.classifyFailure(
                new EOFException("connection closed")));
        assertEquals("connection-reset",
                RemoteUiChunk.classifyFailure(
                        new SocketException("Broken pipe")));
        for (String cls : new String[]{"certificate",
                "ssl-handshake", "ssl-protocol", "ssl", "eof",
                "connection-reset", "ready-deadline"}) {
            assertTrue(cls,
                    RemoteUiChunk.isIdentityRejection(cls));
            assertFalse(cls, RemoteUiChunk.isStandbyDecay(cls));
        }
    }

    @Test public void classifierStandbyAndLocalClasses() {
        assertEquals("tcp-timeout",
                RemoteUiChunk.classifyFailure(
                        new SocketTimeoutException("tcp-timeout")));
        assertEquals("handshake-timeout",
                RemoteUiChunk.classifyFailure(
                        new SocketTimeoutException(
                                "handshake-timeout")));
        assertEquals("timeout", RemoteUiChunk.classifyFailure(
                new SocketTimeoutException("Read timed out")));
        assertEquals("connect-refused",
                RemoteUiChunk.classifyFailure(
                        new ConnectException(
                                "Connection refused")));
        // Local cancellation / local key fault: never strikes.
        assertEquals("cancelled",
                RemoteUiChunk.classifyFailure(
                        new SocketException("Socket closed")));
        assertEquals("cancelled",
                RemoteUiChunk.classifyFailure(
                        new IOException("session closed")));
        assertEquals("ssl-key", RemoteUiChunk.classifyFailure(
                new SSLKeyException("bad key")));
        assertEquals("pair-probe-timeout",
                RemoteUiChunk.classifyFailure(
                        new IOException("pair-probe-timeout")));
        assertEquals("none",
                RemoteUiChunk.classifyFailure(null));
        for (String cls : new String[]{"tcp-timeout",
                "handshake-timeout", "timeout",
                "connect-refused", "configure-timeout"}) {
            assertTrue(cls, RemoteUiChunk.isStandbyDecay(cls));
            assertFalse(cls,
                    RemoteUiChunk.isIdentityRejection(cls));
        }
        for (String cls : new String[]{"cancelled", "ssl-key",
                "pin-mismatch", "unknown-host", "IOException",
                null}) {
            assertFalse(String.valueOf(cls),
                    RemoteUiChunk.isIdentityRejection(cls));
        }
    }

    @Test public void threeStrikesTerminalAndSelfReset() {
        RemoteUiChunk.RejectionGate g =
                new RemoteUiChunk.RejectionGate();
        assertFalse(g.note("eof", false, true));
        assertEquals(1, g.strikes());
        assertFalse(g.note("connection-reset", false, true));
        assertEquals(2, g.strikes());
        assertTrue(g.note("ssl-protocol", false, true));
        // Self-reset: a later manual reconnect starts clean.
        assertEquals(0, g.strikes());
        assertFalse(g.note("eof", false, true));
    }

    @Test public void standbyDecaysNeverTerminal() {
        RemoteUiChunk.RejectionGate g =
                new RemoteUiChunk.RejectionGate();
        // Pure standby: forever retry, never terminal.
        for (int i = 0; i < 10; i++) {
            assertFalse(g.note("tcp-timeout", false, true));
            assertFalse(g.note("connect-refused", false, true));
            assertFalse(g.note("handshake-timeout", false, true));
            assertFalse(g.note("configure-timeout", false, true));
        }
        assertEquals(0, g.strikes());
        // Mixed: sleep between rejections decays the count,
        // so no false terminal from accumulated history.
        assertFalse(g.note("eof", false, true));        // 1
        assertFalse(g.note("tcp-timeout", false, true)); // 0
        assertFalse(g.note("eof", false, true));        // 1
        assertFalse(g.note("eof", false, true));        // 2
        assertFalse(g.note("connect-refused", false, true)); // 1
        assertFalse(g.note("ready-deadline", false, true)); // 2
        assertTrue(g.note("ssl-handshake", false, true));   // 3
    }

    @Test public void candidateAndPostReadyNeverStrike() {
        RemoteUiChunk.RejectionGate g =
                new RemoteUiChunk.RejectionGate();
        for (int i = 0; i < 5; i++) {
            assertFalse(g.note("eof", true, true));
            assertFalse(g.note("eof", false, false));
        }
        assertEquals(0, g.strikes());
        // Candidate standby does not decay saved-host strikes.
        assertFalse(g.note("eof", false, true));
        assertFalse(g.note("tcp-timeout", true, true));
        assertEquals(1, g.strikes());
        g.reset();
        assertEquals(0, g.strikes());
    }

    @Test public void probeReadyBeforeSavePinAndOnPaired()
            throws Exception {
        String ui = read("RemoteUiChunk.java");
        int finish = ui.indexOf("pin = p.finish(code)");
        int closeSync = ui.indexOf("p.closeSync()", finish);
        int grace = ui.indexOf("awaitPairGrace(gen,", closeSync);
        int probe = ui.indexOf(
                "probePairedSession(p.identity(), host,",
                grace);
        // E: identity + unique name + pin commit atomically
        // at the old savePin point, after the probe.
        int save = ui.indexOf(
                "RemoteIdentityChunk.commitPairedIdentity(", probe);
        int paired = ui.indexOf("cb.onPaired(pinHex)", save);
        assertTrue(finish > 0 && closeSync > finish
                && grace > closeSync && probe > grace
                && save > probe && paired > save);
        // Probe uses the exact pairing identity object and
        // never re-loads/re-mints one.
        int probeBody = ui.indexOf(
                "private void probePairedSession(");
        String body = ui.substring(probeBody,
                ui.indexOf("// -- session --", probeBody));
        assertFalse(body.contains("loadOrCreate"));
        assertTrue(body.contains("probe.closeSync()"));
        assertTrue(body.contains("PROBE_OVERALL_MS"));
        // Cancellable: cancel closes probe + counts latch.
        int cancel = ui.indexOf("public void cancelPairing()");
        String cancelBody = ui.substring(cancel,
                ui.indexOf("private boolean awaitPairGrace(",
                        cancel));
        assertTrue(cancelBody.contains("probe.close()"));
        assertTrue(cancelBody.contains("latch.countDown()"));
        assertTrue(cancelBody.contains("notifyAll()"));
        // closeSync callers: pairing thread only (submit +
        // probe finally), never a main-thread page.
        assertEquals(2, ui.split("\\.closeSync\\(\\)", -1)
                .length - 1);
        assertFalse(read("RemoteActivity.java")
                .contains("closeSync"));
        assertFalse(read("RemoteListChunk.java")
                .contains("closeSync"));
    }

    @Test public void deadlineCountsPostConfigureOnly()
            throws Exception {
        String ui = read("RemoteUiChunk.java");
        assertTrue(ui.contains("onConfigured"));
        assertTrue(ui.contains("\"ready-deadline\""));
        assertTrue(ui.contains("\"configure-timeout\""));
        assertTrue(ui.contains(
                "CONFIGURED_READY_DEADLINE_MS"));
        String session = read("RemoteSessionChunk.java");
        assertTrue(session.contains("listener.onConfigured()"));
        // Terminal cleanup: stale session/queue/candidates.
        int term = ui.indexOf("private void terminalPairAgain(");
        String body = ui.substring(term,
                ui.indexOf("private boolean noteFailureOutcome(",
                        term));
        assertTrue(body.contains("wantConnected = false"));
        assertTrue(body.contains("pendingCandidates.clear()"));
        assertTrue(body.contains("clearIntents()"));
        assertTrue(body.contains("closeSession()"));
        assertTrue(body.contains("currentTv = null"));
        assertTrue(body.contains("onPairAgainNeeded(tv)"));
        // Resets: ready, disconnect, host/pin change.
        assertTrue(ui.contains("rejections.reset()"));
    }

    @Test public void identityCacheAndStability()
            throws Exception {
        String id = read("RemoteIdentityChunk.java");
        assertTrue(id.contains("cachedIdentity"));
        assertTrue(id.contains("sameIdentity(back, fresh)"));
        assertTrue(id.contains(
                "remote identity is not stable in storage"));
        // Wipe clears the cache with the generation bump.
        int wipe = id.indexOf("static boolean wipeAll(");
        assertTrue(id.substring(wipe, wipe + 400)
                .contains("cachedIdentity = null"));
        String pairing = read("RemotePairingChunk.java");
        assertTrue(pairing.contains(
                "RemoteIdentityChunk identity()"));
        assertTrue(pairing.contains("void closeSync()"));
    }

    @Test public void wakeGateAndSecureDefault()
            throws Exception {
        String wake = read("RemoteWakeChunk.java");
        assertTrue(wake.contains("\"sender-nexwake\""));
        assertFalse(wake.contains("\"sender-0\""));
        String ui = read("RemoteUiChunk.java");
        assertTrue(ui.contains(
                "CastHostState.get().hasSession()"));
        assertTrue(ui.contains("!castActive"));
        // Remote tab default-off (secure default).
        String prefs = read("Prefs.java");
        assertTrue(prefs.contains(
                "safeBoolean(sp, KEY_REMOTE_TAB, false)"));
    }
}
