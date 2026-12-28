package neel.nex.player;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;

/** Stale discovery: a completed subnet scan drops discovered
 *  servers it no longer finds; saved hosts always survive. */
public class StaleDiscoveryTest {

    private static String read(String path) throws Exception {
        File f = new File(path);
        if (!f.isFile()) f = new File("app/" + path);
        return new String(Files.readAllBytes(f.toPath()),
                StandardCharsets.UTF_8);
    }

    @Test public void staleDiscoveredDropsSavedSurvives() {
        List<SmbClient.SmbServer> live = Arrays.asList(
                new SmbClient.SmbServer("ROUTER", "192.168.1.1"));
        List<SmbClient.SmbServer> out = SmbClient.mergeLiveAndSaved(
                live, new HashSet<>(Arrays.asList("192.168.1.9")));
        // Live + saved only: the once-discovered phone server
        // (not live, not saved) is not resurrected.
        assertEquals(2, out.size());
        assertEquals("192.168.1.1", out.get(0).address);
        assertEquals("192.168.1.9", out.get(1).address);
    }

    @Test public void savedAlreadyLiveNotDuplicated() {
        List<SmbClient.SmbServer> live = Arrays.asList(
                new SmbClient.SmbServer("NAS", "192.168.1.9"));
        // Same ADDRESS (any spelling) dedupes; a saved host that
        // only matches the live row's NAME does not — the name
        // is attacker-controlled, so both rows must show and
        // the saved row keeps its login.
        List<SmbClient.SmbServer> out = SmbClient.mergeLiveAndSaved(
                live, new HashSet<>(Arrays.asList("192.168.1.9", "")));
        assertEquals(1, out.size());
        List<SmbClient.SmbServer> spoof = SmbClient.mergeLiveAndSaved(
                Arrays.asList(new SmbClient.SmbServer("NAS", "192.168.1.66")),
                new HashSet<>(Arrays.asList("nas")));
        assertEquals(2, spoof.size());
        assertEquals("192.168.1.66", spoof.get(0).address);
        assertEquals("nas", spoof.get(1).address);
    }

    @Test public void liveDuplicatesDedupedByAddress() {
        List<SmbClient.SmbServer> out = SmbClient.mergeLiveAndSaved(
                Arrays.asList(
                        new SmbClient.SmbServer("NAS", "192.168.1.9"),
                        new SmbClient.SmbServer("OTHER", "192.168.1.9:445"),
                        new SmbClient.SmbServer("PC", "192.168.1.10")),
                new HashSet<>(Arrays.asList("NAS", "nas:445")));
        // Live dup dropped; saved NAS/nas:445 collapse to one
        // saved row (name match never suppresses it).
        assertEquals(3, out.size());
    }

    @Test public void scanCompletenessRule() {
        assertTrue(SmbClient.scanComplete("192.168.1.", "192.168.1.", true));
        // Timed-out sweep, network change, or no subnet: absence
        // is not proven, nothing may be pruned.
        assertFalse(SmbClient.scanComplete("192.168.1.", "192.168.1.", false));
        assertFalse(SmbClient.scanComplete("192.168.1.", "10.0.0.", true));
        assertFalse(SmbClient.scanComplete(null, null, true));
        assertFalse(SmbClient.scanComplete("192.168.1.", null, true));
    }

    @Test public void cachedServersFreshness() {
        long now = 100L * 24 * 60 * 60_000L;
        assertTrue(SmbClient.cachedServersFresh(0, now)); // unstamped legacy
        assertTrue(SmbClient.cachedServersFresh(now - 60_000L, now));
        assertFalse(SmbClient.cachedServersFresh(
                now - 31L * 24 * 60 * 60_000L, now));
    }

    @Test public void scanCachesLiveOnlyWhenAuthoritative() throws Exception {
        String src = read(
                "src/main/java/neel/nex/player/SmbSetupListChunk.java");
        assertTrue(src.contains("scanServersResult"));
        assertTrue(src.contains("result.complete"));
        assertTrue(src.contains(
                "cacheServers(selfSmbSetupActivity(), live)"));
        assertTrue(src.contains("mergeLiveAndSaved(live, saved)"));
        // The old immortal merge must not come back on the
        // authoritative path: quick results merge only in the
        // no-subnet branch, after the authoritative check.
        int auth = src.indexOf("if (authoritative)");
        int quickMerge = src.indexOf("for (SmbClient.SmbServer q : quick)");
        assertTrue(auth >= 0 && quickMerge > auth);
        assertFalse(src.contains("cacheServers(selfSmbSetupActivity(), found);\n                }\n                runOnUiThread"));
    }

    @Test public void unsavedRowHasRemoveEscape() throws Exception {
        String setup = read(
                "src/main/java/neel/nex/player/SmbSetupListChunk.java");
        assertTrue(setup.contains("removeDiscoveredServer(server)"));
        assertTrue(setup.contains("R.string.smb_remove_discovered"));
        String scan = read(
                "src/main/java/neel/nex/player/SmbScanChunk.java");
        assertTrue(scan.contains("removeCachedServer"));
        assertTrue(scan.contains("removeCachedServersMatching"));
    }
}
