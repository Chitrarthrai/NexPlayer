package neel.nex.player;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.After;
import org.junit.Test;

/** 5.3: libVLC's SMB code can't look up Windows computer names
 *  ("Can not resolv into IPv4/v6"), so the host swaps the name for its
 *  IPv4 address right where an smb:// address goes to libVLC, and
 *  swaps it back on what libVLC returns. */
public class SmbHostResolverTest {
    @After public void tearDown() {
        SmbHostResolver.clear();
        SmbHostResolver.lookup = null;
    }

    @Test public void privateV4RejectsBadOctets() {
        assertTrue(SmbHostResolver.isPrivateV4("192.168.10.1"));
        assertFalse(SmbHostResolver.isPrivateV4("192.168.999.1"));
        assertFalse(SmbHostResolver.isPrivateV4("10.0.0.256"));
        assertFalse(SmbHostResolver.isPrivateV4("8.8.8.8"));
    }

    @Test public void ipLiterals() {
        assertTrue(SmbHostResolver.isIpLiteral("192.168.1.41"));
        assertTrue(SmbHostResolver.isIpLiteral("192.168.1.41:445"));
        assertTrue(SmbHostResolver.isIpLiteral("[fe80::1]"));
        assertFalse(SmbHostResolver.isIpLiteral("CHITRARTH-LAPII"));
        assertFalse(SmbHostResolver.isIpLiteral("nas.local"));
        assertFalse(SmbHostResolver.isIpLiteral(""));
    }

    @Test public void nameSwappedWhenKnown() {
        SmbHostResolver.remember("CHITRARTH-LAPII", "192.168.1.41");
        assertEquals("smb://192.168.1.41/Telegram/a.mp4",
                SmbHostResolver.toVlc("smb://CHITRARTH-LAPII/Telegram/a.mp4"));
        assertEquals("smb://192.168.1.41/", SmbHostResolver.toVlc("smb://chitrarth-lapii/"));
    }

    @Test public void loginAndPortKept() {
        SmbHostResolver.remember("LAPTOP", "192.168.1.41");
        assertEquals("smb://neel:pw@192.168.1.41:445/s/",
                SmbHostResolver.toVlc("smb://neel:pw@LAPTOP:445/s/"));
    }

    @Test public void unknownNameAndIpUnchanged() {
        assertEquals("smb://LAPTOP/s/", SmbHostResolver.toVlc("smb://LAPTOP/s/"));
        assertEquals("smb://192.168.1.5/s/", SmbHostResolver.toVlc("smb://192.168.1.5/s/"));
        assertEquals("/sdcard/a.mp4", SmbHostResolver.toVlc("/sdcard/a.mp4"));
        assertEquals(null, SmbHostResolver.toVlc(null));
    }

    @Test public void backToName() {
        SmbHostResolver.remember("LAPTOP", "192.168.1.41");
        assertEquals("smb://LAPTOP/Telegram/a.mp4",
                SmbHostResolver.fromVlc("smb://192.168.1.41/Telegram/a.mp4", "smb://LAPTOP/Telegram/"));
        assertEquals("smb://192.168.1.41/x", // asked by IP: nothing to swap
                SmbHostResolver.fromVlc("smb://192.168.1.41/x", "smb://192.168.1.41/"));
        assertEquals("smb://10.0.0.9/x", // a different host: untouched
                SmbHostResolver.fromVlc("smb://10.0.0.9/x", "smb://LAPTOP/"));
    }

    @Test public void ensureLooksUpOnceAndCaches() {
        final int[] calls = {0};
        SmbHostResolver.lookup = name -> { calls[0]++; return "LAPTOP".equalsIgnoreCase(name) ? "192.168.1.41" : null; };
        assertEquals("smb://192.168.1.41/s/", SmbHostResolver.ensureForVlc("smb://LAPTOP/s/"));
        assertEquals("smb://192.168.1.41/t/", SmbHostResolver.ensureForVlc("smb://laptop/t/"));
        assertEquals(1, calls[0]);
        assertEquals("smb://OTHER/s/", SmbHostResolver.ensureForVlc("smb://OTHER/s/"));
    }

    @Test public void onlyPrivateAnswersKept() {
        SmbHostResolver.lookup = name -> "8.8.8.8";
        assertEquals("smb://LAPTOP/s/", SmbHostResolver.ensureForVlc("smb://LAPTOP/s/"));
    }

    @Test public void leadingZeroAndTtlAndPurge() {
        assertFalse(SmbHostResolver.isPrivateV4("010.0.0.1"));
        assertFalse(SmbHostResolver.isPrivateV4("192.168.001.1"));
        long now = 1_000_000L;
        assertTrue(SmbHostResolver.isFresh(now, now + 1_000L, 60_000L));
        assertFalse(SmbHostResolver.isFresh(now, now + 61_000L, 60_000L));
        assertFalse(SmbHostResolver.isFresh(0, now, 60_000L));
        // Forget purge drops the answer by name and by address.
        SmbHostResolver.remember("LAPTOP", "192.168.1.41");
        SmbHostResolver.purge(new java.util.HashSet<>(
                java.util.Arrays.asList("192.168.1.41")));
        assertEquals("smb://LAPTOP/s/", SmbHostResolver.toVlc("smb://LAPTOP/s/"));
    }

    @Test public void subItemHostValidator() {
        SmbHostResolver.remember("LAPTOP", "192.168.1.41");
        // Same host, and proven name/IP alias both ways.
        assertTrue(VlcSmb.subItemAllowed(
                "smb://192.168.1.41/share/", "smb://192.168.1.41/share/a.mkv"));
        assertTrue(VlcSmb.subItemAllowed(
                "smb://LAPTOP/share/", "smb://192.168.1.41/share/a.mkv"));
        assertTrue(VlcSmb.subItemAllowed(
                "smb://192.168.1.41/share/", "smb://LAPTOP/share/a.mkv"));
        // Cross-host redirect, other scheme, userinfo, and
        // leading-zero spelling are all dropped.
        assertFalse(VlcSmb.subItemAllowed(
                "smb://192.168.1.41/share/", "smb://192.168.1.99/share/a.mkv"));
        assertFalse(VlcSmb.subItemAllowed(
                "smb://192.168.1.41/share/", "http://192.168.1.41/a.mkv"));
        assertFalse(VlcSmb.subItemAllowed(
                "smb://192.168.1.41/share/", "file:///sdcard/a.mkv"));
        assertFalse(VlcSmb.subItemAllowed(
                "smb://192.168.1.41/share/", "smb://user@192.168.1.41/share/a.mkv"));
        assertFalse(VlcSmb.subItemAllowed(
                "smb://010.0.0.1/share/", "smb://010.0.0.1/share/a.mkv"));
        assertFalse(VlcSmb.subItemAllowed(null, "smb://192.168.1.41/x"));
        assertFalse(VlcSmb.subItemAllowed("smb://192.168.1.41/", null));
    }

    @Test public void vlcCallSitesUseIt() throws Exception {
        assertTrue(NetworkRowsGuardTest.src("VlcSmbBrowseChunk.java").contains("SmbHostResolver.ensureForVlc("));
        assertTrue(NetworkRowsGuardTest.src("VlcSmb.java").contains("SmbHostResolver.ensureForVlc("));
        assertTrue(NetworkRowsGuardTest.src("PlayerStartChunk.java").contains("SmbHostResolver.toVlc("));
        assertTrue(NetworkRowsGuardTest.src("AudioEngineChunk.java").contains("SmbHostResolver.toVlc("));
        assertTrue(NetworkRowsGuardTest.src("AudioQueueChunk.java").contains("SmbHostResolver.toVlc("));
    }
}
