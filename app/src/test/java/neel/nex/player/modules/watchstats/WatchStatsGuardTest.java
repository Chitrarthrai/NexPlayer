package neel.nex.player.modules.watchstats;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import neel.nex.player.modules.host.ModuleHost;
import neel.nex.player.modules.host.NexModulePlayerControls;

/** Watch Stats guards: contract-only imports, no network, no player
 *  buttons or menu rows. */
public class WatchStatsGuardTest {
    static File file(String path) {
        File f = new File(path);
        if (!f.exists()) f = new File("../" + path);
        assertTrue(path, f.exists());
        return f;
    }

    static String read(File f) throws Exception {
        return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
    }

    static File[] sources() {
        File[] fs = file("modules-src/watchstats/java/neel/nex/player/modules/watchstats")
                .listFiles((d, n) -> n.endsWith(".java"));
        assertTrue(fs != null && fs.length > 0);
        return fs;
    }

    @Test public void contractOnlyAndNoNetwork() throws Exception {
        for (File f : sources()) {
            String s = read(f);
            assertTrue(f.getName(), s.split("\n", -1).length < 599);
            assertFalse(f.getName(), s.contains("java.net."));
            for (String line : s.split("\n")) {
                if (line.startsWith("import neel.nex.player.")) {
                    assertTrue(line, line.startsWith("import neel.nex.player.modules.host."));
                }
            }
        }
    }

    @Test public void listensButAddsNoButtons() {
        Object m = new WatchStatsModule();
        assertTrue(m instanceof ModuleHost.PlayerEvents);
        assertTrue(m instanceof ModuleHost.PlayerScreenEvents);
        assertFalse(m instanceof NexModulePlayerControls);
        assertNull(((WatchStatsModule) m).itemMenuLabel());
    }

    @Test public void screenIsRealAndDeletesAskFirst() throws Exception {
        String dir = "modules-src/watchstats/java/neel/nex/player/modules/watchstats/";
        assertTrue(read(file(dir + "WatchStatsModule.java")).contains("StatsScreen.create("));
        String s = read(file(dir + "StatsScreen.java"));
        assertTrue(s.contains("from your stats? Its hours are removed too."));
        assertTrue(s.contains("Reset all stats?"));
        assertTrue(s.contains("Music, Vault and hidden folders aren't counted."));
    }

    @Test public void packScriptAndArtwork() throws Exception {
        String s = read(file("tools/pack-watchstats-nx.sh"));
        assertTrue(s.contains("\"id\": \"neel.nex.watchstats\""));
        assertTrue(s.contains("\"version\": \"1.0.0\""));
        assertTrue(s.contains("\"minHost\": 79"));
        assertTrue(s.contains("\"signing\": 2"));
        assertTrue(s.contains("\"permissions\": [\"player-events\"]"));
        assertTrue(s.contains("\"entry\": \"" + WatchStatsModule.class.getName() + "\""));
        assertFalse(s.contains("\"features\""));
        assertTrue(s.contains("12-watch-stats"));
        assertTrue(s.contains("watch-stats-1.0.0.nx"));
        assertTrue(s.contains("vault-signing-private.pem"));
        String art = read(file("modules-src/watchstats/make_art.py"));
        // 7.0 style: a white mask the host tints; no accent, no banner.
        assertTrue(art.contains("icon.png") && !art.contains("banner.png"));
        assertFalse(s.contains("\"accent\""));
    }

    @Test public void deletingDoesNotClaimFilesWereRestored() throws Exception {
        String s = read(file("modules-src/watchstats/java/neel/nex/player/modules/watchstats/"
                + "WatchStatsModule.java"));
        assertTrue(s.contains("return new int[]{0, 0};"));
    }

    /** The accent is too faint on the Dimm theme's cards. */
    @Test public void barsUseTheReadableAccent() throws Exception {
        String s = read(file("modules-src/watchstats/java/neel/nex/player/modules/watchstats/"
                + "StatsScreen.java"));
        assertTrue(s.contains("period.bars(stats, today), p.focus,"));
    }
}
