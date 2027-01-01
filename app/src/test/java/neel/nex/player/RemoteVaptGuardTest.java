package neel.nex.player;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/**
 * Guard tests for the Remote VAPT subset (M1-M5, L1-L12,
 * 2026-12-28): pure checks for the caps/validators, source
 * guards for the Android-bound lifecycle paths (handshake
 * cancellation/deadline, generation-checked secret writes,
 * bounded writer, discovery debounce, typed-text hygiene,
 * pairing-dismiss socket close, promotion ordering).
 */
public class RemoteVaptGuardTest {

    private static String read(String rel) throws Exception {
        String[] candidates = {rel, "app/" + rel, "../app/" + rel};
        for (String c : candidates) {
            File f = new File(c);
            if (f.isFile()) return new String(Files.readAllBytes(f.toPath()),
                    StandardCharsets.UTF_8).replace("\r\n", "\n");
        }
        fail("cannot locate " + rel);
        return "";
    }

    private static String chunk(String name) throws Exception {
        return read("src/main/java/neel/nex/player/" + name);
    }

    // ---- M3 inbound caps (pure) --------------------------------

    @Test public void frameAndFieldCaps() throws Exception {
        assertEquals(65_536, RemotePbChunk.MAX_FRAME_BYTES);
        assertEquals(4_096, RemotePbChunk.MAX_TEXT_CHARS);
        // 257 tiny fields in one message are refused.
        RemotePbChunk.Writer w = new RemotePbChunk.Writer();
        for (int i = 0; i < RemotePbChunk.MAX_FIELDS + 1; i++) {
            w.varint(1, 1);
        }
        try {
            RemotePbChunk.parse(w.toBytes());
            fail();
        } catch (IllegalArgumentException expected) {}
        // Exactly at the cap still parses.
        RemotePbChunk.Writer ok = new RemotePbChunk.Writer();
        for (int i = 0; i < RemotePbChunk.MAX_FIELDS; i++) {
            ok.varint(1, 1);
        }
        assertEquals(RemotePbChunk.MAX_FIELDS,
                RemotePbChunk.parse(ok.toBytes()).size());
        // Empty frames are not a keepalive flood channel.
        try {
            RemotePbChunk.readFrame(new ByteArrayInputStream(
                    new byte[]{0}));
            fail();
        } catch (IOException expected) {}
        // Oversize outbound frames are refused too.
        try {
            RemotePbChunk.writeFrame(new ByteArrayOutputStream(),
                    new byte[RemotePbChunk.MAX_FRAME_BYTES + 1]);
            fail();
        } catch (IOException expected) {}
    }

    @Test public void capTextTruncatesSafely() {
        assertEquals("", RemotePbChunk.capText(null));
        assertEquals("hi", RemotePbChunk.capText("hi"));
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < RemotePbChunk.MAX_TEXT_CHARS + 100; i++) {
            sb.append('a');
        }
        assertEquals(RemotePbChunk.MAX_TEXT_CHARS,
                RemotePbChunk.capText(sb.toString()).length());
        // A surrogate pair straddling the cap is not split.
        StringBuilder pair = new StringBuilder();
        for (int i = 0; i < RemotePbChunk.MAX_TEXT_CHARS - 1; i++) {
            pair.append('a');
        }
        pair.append("\uD83D\uDE00");
        String capped = RemotePbChunk.capText(pair.toString());
        assertEquals(RemotePbChunk.MAX_TEXT_CHARS - 1, capped.length());
        assertFalse(Character.isHighSurrogate(
                capped.charAt(capped.length() - 1)));
    }

    // ---- L7/L8 validators (pure) -------------------------------

    @Test public void sanitizeNameStripsSpoofing() {
        assertEquals("Living Room TV",
                RemoteStoreChunk.sanitizeName("  Living   Room\nTV  "));
        assertEquals("EvilTV", RemoteStoreChunk.sanitizeName(
                "Evil\u202ETV\u200B\uFEFF"));
        assertEquals("", RemoteStoreChunk.sanitizeName(null));
        assertEquals("", RemoteStoreChunk.sanitizeName("\n\t\u0007"));
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 200; i++) sb.append('x');
        assertEquals(RemoteStoreChunk.MAX_NAME_CHARS,
                RemoteStoreChunk.sanitizeName(sb.toString()).length());
        // Display path sanitises too, IP still hidden.
        assertEquals("Android TV",
                RemoteListChunk.displayName("\u202E", "192.168.1.50"));
    }

    @Test public void launchPackageValidation() {
        assertTrue(RemoteAppsChunk.isValidPackage(
                RemoteAppsChunk.PKG_CRUNCHYROLL));
        assertTrue(RemoteAppsChunk.isValidPackage(
                RemoteAppsChunk.PKG_YOUTUBE));
        assertTrue(RemoteAppsChunk.isValidPackage(
                RemoteAppsChunk.PKG_NEXPLAYER));
        for (String bad : new String[]{null, "", "nodots",
                "com..evil", ".com.evil", "com.evil.",
                "1com.evil", "com.evil?id=x", "com.evil#x",
                "com.evil/x", "com.evil x", "com.evil&x=1",
                "market://launch?id=com.evil"}) {
            assertFalse(String.valueOf(bad),
                    RemoteAppsChunk.isValidPackage(bad));
            try {
                RemoteAppsChunk.launchLink(bad);
                fail(String.valueOf(bad));
            } catch (IllegalArgumentException expected) {}
        }
        assertTrue(RemoteSessionChunk.isValidLaunchLink(
                "market://launch?id=com.google.android.youtube.tv"));
        assertTrue(RemoteSessionChunk.isValidLaunchLink(
                "https://example.com/watch?v=1"));
        for (String bad : new String[]{null, "",
                "market://launch?id=com.evil&x=1",
                "market://launch?id=",
                "https://user@example.com/",
                "https://exa mple.com/",
                "javascript:alert(1)",
                "file:///etc/passwd",
                "intent://x#Intent;end"}) {
            assertFalse(String.valueOf(bad),
                    RemoteSessionChunk.isValidLaunchLink(bad));
        }
    }

    @Test public void passwordLabelDetection() {
        assertTrue(RemoteSessionChunk.isPasswordLabel("Password"));
        assertTrue(RemoteSessionChunk.isPasswordLabel(
                "Enter your Wi-Fi password"));
        assertTrue(RemoteSessionChunk.isPasswordLabel("PIN"));
        assertTrue(RemoteSessionChunk.isPasswordLabel("Enter PIN:"));
        assertTrue(RemoteSessionChunk.isPasswordLabel("Passcode"));
        assertFalse(RemoteSessionChunk.isPasswordLabel("Search"));
        assertFalse(RemoteSessionChunk.isPasswordLabel("Shopping"));
        assertFalse(RemoteSessionChunk.isPasswordLabel("Typing"));
        assertFalse(RemoteSessionChunk.isPasswordLabel(null));
        assertFalse(RemoteSessionChunk.isPasswordLabel(""));
    }

    @Test public void hostTagHidesIp() {
        String tag = RemoteIdentityChunk.hostTag("192.168.1.50");
        assertEquals(64, tag.length());
        assertFalse(tag.contains("192.168"));
        assertEquals(tag, RemoteIdentityChunk.hostTag("192.168.1.50"));
        assertFalse(tag.equals(
                RemoteIdentityChunk.hostTag("192.168.1.51")));
    }

    @Test public void capsAreBounded() {
        assertEquals(32, RemoteStoreChunk.MAX_TVS);
        assertEquals(32, RemoteDiscoveryChunk.MAX_TVS);
        assertTrue(RemoteSessionChunk.MAX_PENDING_FRAMES > 0);
        assertTrue(RemoteSessionChunk.MAX_PENDING_FRAMES <= 512);
        assertTrue(RemoteSessionChunk.MAX_PENDING_BYTES > 0);
    }

    // ---- M1 handshake / generation (source guards) -------------

    @Test public void handshakeCancellableDeadlineGeneration()
            throws Exception {
        String identity = chunk("RemoteIdentityChunk.java");
        assertTrue(identity.contains("class ConnectHandle"));
        assertTrue(identity.contains("closeAtDeadline"));
        assertTrue(identity.contains("SECRET_GENERATION"));
        assertTrue(identity.contains("checkGeneration(gen)"));
        // Wipe bumps the generation before sweeping keys.
        int wipe = identity.indexOf("static boolean wipeAll");
        String wipeBody = identity.substring(wipe, wipe + 900);
        assertTrue(wipeBody.indexOf("SECRET_GENERATION.incrementAndGet()")
                < wipeBody.indexOf("edit.remove"));
        // TLS floor.
        assertTrue(identity.contains("\"TLSv1.2\""));
        assertTrue(identity.contains("applyTlsFloor"));
        assertTrue(identity.contains("checkPairingCert"));
        assertTrue(identity.contains("PinMismatchException"));
        // Pin keys are hashed, never the raw host.
        assertTrue(identity.contains("pinKey(host)"));
        assertTrue(identity.contains("hostTag(host)"));

        String pairing = chunk("RemotePairingChunk.java");
        assertTrue(pairing.contains("connectPairing(\n"
                + "                    host, PORT, HANDSHAKE_TIMEOUT_MS, handle)")
                || pairing.contains("HANDSHAKE_TIMEOUT_MS, handle)"));
        assertTrue(pairing.contains("closeAtDeadline"));
        int close = pairing.indexOf("public void close()");
        // Async cancel only: cancelPairing() runs on the main
        // thread and a synchronous SSLSocket.close() there
        // writes TLS close_notify on main (7.5.0 crash class).
        assertTrue(pairing.substring(close, close + 900)
                .contains("handle.cancelAsync()"));
        // 7.5.3: synchronous cancel exists ONLY inside
        // closeSync() (pairing background thread, post-ack);
        // close() itself stays async for main-thread callers.
        int sync = pairing.indexOf("void closeSync()");
        assertTrue(sync > 0 && sync < close);
        assertEquals(1, pairing.split("handle\\.cancel\\(\\)", -1)
                .length - 1);
        assertTrue(pairing.substring(sync, close)
                .contains("handle.cancel()"));
        assertTrue(pairing.contains("closeStarted.compareAndSet"));

        String ui = chunk("RemoteUiChunk.java");
        // Cancel-before-start race: generation checked in task.
        assertTrue(ui.contains("pairGen"));
        assertTrue(ui.contains("gen != pairGen.get()"));
        // Secret writes carry the captured generation.
        assertTrue(ui.contains("secretGen"));
        // E: pairing commit (identity + name + pin) carries
        // the captured secret generation, like savePin did.
        assertTrue(ui.contains("commitPairedIdentity(")
                && ui.contains("ctx, p.identity(), host, pin,")
                && ui.contains("secretGen);"));
        // Bounded background queue.
        assertTrue(ui.contains("new ArrayBlockingQueue<Runnable>(8)"));
        assertTrue(ui.contains("executeBg"));
    }

    // ---- M2 writer bounds (source guards) ----------------------

    @Test public void writerBoundedWatchdogPriority() throws Exception {
        String session = chunk("RemoteSessionChunk.java");
        assertTrue(session.contains("MAX_PENDING_FRAMES"));
        assertTrue(session.contains("MAX_PENDING_BYTES"));
        assertTrue(session.contains("ArrayBlockingQueue"));
        // END_LONG is priority, never dropped for space.
        assertTrue(session.contains("direction == KEY_END_LONG"));
        assertTrue(session.contains("releaseAllKeys()"));
        // Pongs/replies coalesce; DELs coalesce.
        assertTrue(session.contains("COALESCE_PONG"));
        assertTrue(session.contains("sendDelLocked"));
        // Write watchdog + close grace force-close.
        assertTrue(session.contains("writeWatchdog"));
        assertTrue(session.contains("forceCloseLater"));
        assertTrue(session.contains("connectHandle.cancelAsync()"));
        // 7.5.3: sync cancel only inside closeSync() (probe,
        // background thread); every other path async.
        int sync = session.indexOf("void closeSync()");
        assertTrue(sync > 0);
        assertEquals(1, session.split(
                "connectHandle\\.cancel\\(\\)", -1).length - 1);
        assertTrue(session.substring(sync, sync + 1200)
                .contains("connectHandle.cancel()"));
        // sendText capped.
        assertTrue(session.contains("RemotePbChunk.capText(text)"));
        // Inbound flood bound + coalesced callbacks.
        assertTrue(session.contains("inWindow > 100"));
        assertTrue(session.contains("postMainCoalesced"));
    }

    // ---- 7.5.0 onStop crash: no TLS close on main -------------

    @Test public void remoteCloseNeverNetworkIoOnCallerThread()
            throws Exception {
        // Crash: RemoteActivity.onStop -> disconnect ->
        // session.close -> connectHandle.cancel() closed the
        // live SSLSocket synchronously on main; TLS close_notify
        // writeInternal threw NetworkOnMainThreadException.
        String identity = chunk("RemoteIdentityChunk.java");
        assertTrue(identity.contains("void cancelAsync()"));
        assertTrue(identity.contains("static void closeAsync("));
        assertTrue(identity.contains("asyncCloseScheduled"));
        assertTrue(identity.contains(
                "catch (IOException | RuntimeException ignored)"));
        String session = chunk("RemoteSessionChunk.java");
        int close = session.indexOf("public void close()");
        int syncAt = session.indexOf("void closeSync()");
        String body = session.substring(close, syncAt);
        // END_LONG first, live session never handle-cancelled,
        // in-flight connect aborted async, rejected writer
        // still closes async — never on the caller.
        assertTrue(body.indexOf("releaseAllKeys()")
                < body.indexOf("closed = true"));
        assertTrue(body.contains(
                "if (out == null) connectHandle.cancelAsync()"));
        assertTrue(body.contains("RejectedExecutionException"));
        assertTrue(!body.contains("s.close()"));
        // Sync close confined to closeSync() (7.5.3 probe,
        // background only); close()/fail() stay async.
        int sync = syncAt;
        assertTrue(sync > close);
        assertEquals(1, session.split("s\\.close\\(\\)", -1)
                .length - 1);
        assertTrue(session.substring(sync, sync + 1200)
                .contains("s.close()"));
        // fail() also closes async (BG: one deduped funnel,
        // queueSocketClose -> closeAsync on the close thread).
        assertTrue(session.contains("queueSocketClose()"));
        assertTrue(session.contains(
                "RemoteIdentityChunk.closeAsync(socket,"));
        String pairing = chunk("RemotePairingChunk.java");
        int pSync = pairing.indexOf("void closeSync()");
        int pClose = pairing.indexOf("public void close()");
        assertTrue(pSync > 0 && pSync < pClose);
        assertEquals(1, pairing.split("s\\.close\\(\\)", -1)
                .length - 1);
        assertTrue(pairing.substring(pSync, pClose)
                .contains("s.close()"));
        assertTrue(pairing.contains(
                "RemoteIdentityChunk.closeAsync(s)"));
    }

    // ---- M4 discovery (source guards) --------------------------

    @Test public void discoveryCappedDebouncedSanitised()
            throws Exception {
        String discovery = chunk("RemoteDiscoveryChunk.java");
        assertTrue(discovery.contains("MAX_TVS"));
        assertTrue(discovery.contains("FOUND_DEBOUNCE_MS"));
        assertTrue(discovery.contains("queueFound"));
        assertTrue(discovery.contains(
                "RemoteStoreChunk.sanitizeName(service)"));
        String list = chunk("RemoteListChunk.java");
        assertTrue(list.contains("queueRebuildFound"));
        assertTrue(list.contains("RemoteStoreChunk.MAX_TVS"));
        // Duplicate advertised names get ordinals.
        assertTrue(list.contains("nameCounts"));
    }

    // ---- M5/L1/L11 typed text, dismiss, repeats ----------------

    @Test public void typedTextHygieneAndDismiss() throws Exception {
        String pad = chunk("RemotePadChunk.java");
        assertTrue(pad.contains("keyboardInput.setSaveEnabled(false)"));
        assertTrue(pad.contains("setPrivateImeOptions(\"nm\")"));
        assertTrue(pad.contains("IME_FLAG_NO_PERSONALIZED_LEARNING"));
        assertTrue(pad.contains("InputFilter.LengthFilter"));
        assertTrue(pad.contains("clearTypedText()"));
        assertTrue(pad.contains("TYPE_TEXT_VARIATION_PASSWORD"));
        // Disconnect clears + closes typing.
        int status = pad.indexOf("void setStatus");
        String statusBody = pad.substring(status, status + 700);
        assertTrue(statusBody.contains("STATE_DISCONNECTED"));
        assertTrue(statusBody.contains("clearTypedText()"));
        // Mode switch stops repeats.
        int mode = pad.indexOf("private void applyMode()");
        assertTrue(pad.substring(mode, mode + 500)
                .contains("stopPadRepeats()"));

        String list = chunk("RemoteListChunk.java");
        int dismiss = list.indexOf("d.setOnDismissListener(dialog -> {\n"
                + "            // ANY dismissal");
        assertTrue(dismiss >= 0);
        assertTrue(list.substring(dismiss, dismiss + 700)
                .contains("cancelPairing()"));
        assertTrue(list.contains("input.setSaveEnabled(false)"));

        for (String view : new String[]{"RemoteDpadView.java",
                "RemoteTouchpadView.java"}) {
            String src = chunk(view);
            assertTrue(view, src.contains("stopRepeatAndRelease"));
            assertTrue(view, src.contains("onVisibilityChanged"));
        }
    }

    // ---- L9/L10/L12 promotion, wipe residue, re-pair -----------

    @Test public void promotionSafetyAndWipeResidue() throws Exception {
        String ui = chunk("RemoteUiChunk.java");
        int promote = ui.indexOf("private void promoteCandidate");
        String body = ui.substring(promote, promote + 2200);
        // Old record removed only after the new save succeeds.
        assertTrue(body.indexOf("RemoteStoreChunk.save(ctx, tv, secretGen)")
                < body.indexOf("RemoteStoreChunk.remove(ctx, old.host)"));
        assertTrue(body.contains("if (saved &&"));
        assertTrue(body.contains("old.pin.equals(tv.pin)"));
        // Pin mismatch stops the retry loop with re-pair prompt.
        assertTrue(ui.contains("isPinMismatch(e)"));
        assertTrue(ui.contains("remote_pair_again"));
        // Shutdown clears in-memory residue.
        int shutdown = ui.indexOf("public void shutdown()");
        String shutdownBody = ui.substring(shutdown, shutdown + 900);
        assertTrue(shutdownBody.contains("foundByHost.clear()"));
        assertTrue(shutdownBody.contains("candidateTriedAt.clear()"));
        assertTrue(shutdownBody.contains("currentTv = null"));

        String store = chunk("RemoteStoreChunk.java");
        assertTrue(store.contains("static boolean wipeAll"));
        assertTrue(store.contains("static boolean remove"));
        assertTrue(store.contains("MAX_TVS"));
        assertTrue(store.contains("sanitizeName(tv.name)"));

        String activity = chunk("RemoteActivity.java");
        assertTrue(activity.contains(
                "RemoteIdentityChunk.hostTag(padHost)"));
        assertFalse(activity.contains(
                "putString(STATE_PAD_HOST, padHost)"));
    }
}
