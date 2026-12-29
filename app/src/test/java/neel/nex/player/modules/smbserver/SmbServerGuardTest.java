package neel.nex.player.modules.smbserver;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/** Guards: module boundary (smbserver code imports only the host
 *  contract), additive contract v1 (no bump, Vault compat),
 *  manifest (service only, no new permissions, no multicast
 *  lock), backup exclusion, read-only default, sealed creds,
 *  chunk sizes, and the pack script. */
public class SmbServerGuardTest {
    private static String read(String path) throws Exception {
        return new String(Files.readAllBytes(new File(path).toPath()),
                StandardCharsets.UTF_8);
    }

    @Test public void moduleBoundaryImports() throws Exception {
        File dir = new File("../modules-src/smbserver/java/neel/nex/player"
                + "/modules/smbserver");
        File[] files = dir.listFiles((d, n) -> n.endsWith(".java"));
        assertTrue(files != null && files.length >= 10);
        for (File f : files) {
            for (String line : read(f.getPath()).split("\n")) {
                String s = line.trim();
                if (!s.startsWith("import neel.nex.player.")) continue;
                assertTrue(f.getName() + ": " + s,
                        s.startsWith("import neel.nex.player.modules.host."));
            }
            // Chunked files, no GOD files.
            int lines = read(f.getPath()).split("\n").length;
            assertTrue(f.getName() + " has " + lines + " lines", lines < 599);
        }
        assertFalse(new File("src/main/java/neel/nex/player/modules/smbserver")
                .exists());
    }

    @Test public void contractAdditiveV1VaultCompat() throws Exception {
        String host = read("src/main/java/neel/nex/player/modules/host"
                + "/ModuleHost.java");
        assertTrue(host.contains("int CONTRACT_VERSION = 1;"));
        assertTrue(host.contains("startModuleService"));
        assertTrue(host.contains("updateModuleService"));
        assertTrue(host.contains("stopModuleService"));
        assertTrue(host.contains("isModuleServiceRunning"));
        assertTrue(host.contains("pickFolder"));
        assertTrue(host.contains("networkState"));
        assertTrue(host.contains("final class NetworkState"));
        // Vault entry still implements only NexModule (unchanged).
        String nex = read("src/main/java/neel/nex/player/modules/host"
                + "/NexModule.java");
        assertFalse(nex.contains("startModuleService"));
        String bridge = read("src/main/java/neel/nex/player/HostBridge.java");
        // Constructors are package-private: a module must not
        // construct its own (official) bridge.
        assertFalse(bridge.contains("public HostBridge("));
        assertTrue(bridge.contains("HostBridge(String moduleId)"));
        assertTrue(bridge.contains("EXTRA_PICK_LOCAL_ONLY"));
        String loader = read("src/main/java/neel/nex/player/ModuleLoader.java");
        // Per-module bridge bound to the id (5.1 also passes the
        // manifest permissions).
        assertTrue(loader.contains("new HostBridge(p.manifest.id"));
        assertTrue(loader.contains("forceStop(id, \"delete\")"));
    }

    @Test public void manifestServiceOnlyNoNewPermissions() throws Exception {
        String manifest = read("src/main/AndroidManifest.xml");
        assertTrue(manifest.contains(".ModuleForegroundService"));
        assertTrue(manifest.contains("foregroundServiceType=\"dataSync\""));
        // CHANGE_WIFI_MULTICAST_STATE is Cast's (5.4.7 libVLC
        // renderer discovery holds a MulticastLock), not
        // smbserver's; the set below is exact, nothing else.
        String[] expected = {"INTERNET", "USE_BIOMETRIC", "ACCESS_NETWORK_STATE",
                "ACCESS_WIFI_STATE", "CHANGE_WIFI_MULTICAST_STATE",
                "WAKE_LOCK", "READ_EXTERNAL_STORAGE",
                "READ_MEDIA_VIDEO", "READ_MEDIA_AUDIO", "MANAGE_EXTERNAL_STORAGE",
                "POST_NOTIFICATIONS", "REQUEST_INSTALL_PACKAGES",
                "WRITE_EXTERNAL_STORAGE", "FOREGROUND_SERVICE\"",
                "FOREGROUND_SERVICE_MEDIA_PLAYBACK",
                "FOREGROUND_SERVICE_DATA_SYNC",
                // 7.5.2 Remote grace FGS + boot prep:
                "FOREGROUND_SERVICE_CONNECTED_DEVICE",
                "RECEIVE_BOOT_COMPLETED"};
        for (String p : expected)
            assertTrue(p, manifest.contains("android.permission." + p));
        int count = manifest.split("uses-permission").length - 1;
        assertEquals(expected.length, count);
    }

    @Test public void backupExcludesSmbServerData() throws Exception {
        assertTrue(read("src/main/res/xml/backup_rules.xml")
                .contains("path=\"smbserver/\""));
        String extraction = read("src/main/res/xml/data_extraction_rules.xml");
        assertEquals(2, extraction.split("path=\"smbserver/\"").length - 1);
    }

    @Test public void readOnlyDefaultSealedCredsAndDeleteWipe()
            throws Exception {
        String settings = read("../modules-src/smbserver/java/neel/nex/player"
                + "/modules/smbserver/SmbSettings.java");
        assertTrue(settings.contains("boolean readOnly = true"));
        assertTrue(settings.contains("nex_smbserver_settings"));
        assertTrue(settings.contains("AES/GCM/NoPadding"));
        assertTrue(settings.contains("deleteEntry(KEY_ALIAS)"));
        String module = read("../modules-src/smbserver/java/neel/nex/player"
                + "/modules/smbserver/SmbServerModule.java");
        assertTrue(module.contains("PORT = 1445"));
        assertTrue(module.contains("new SmbSettings(activity).wipe()"));
        assertTrue(module.contains("shared folder"));
    }

    @Test public void packScriptAndArtwork() throws Exception {
        String pack = read("../tools/pack-smbserver-nx.sh");
        assertTrue(pack.contains("smb-server-1.0.2.nx"));
        assertTrue(pack.contains("\"contract\": 1"));
        assertTrue(pack.contains("modules-src/smbserver/assets/icon.png"));
        assertTrue(pack.contains("modules-src/smbserver/assets/banner.png"));
        assertTrue(pack.contains("vault-signing-private.pem"));
        assertTrue(new File("../modules-src/smbserver/assets/icon.png").isFile());
        assertTrue(new File("../modules-src/smbserver/assets/banner.png").isFile());
    }

    @Test public void sessionTreeHandleCaps() {
        SmbState state = new SmbState(new SmbConfig(
                new File("."), "Share", "", null, true,
                "127.0.0.1", 24, 0, "Test", new byte[16], 4, 0));
        Object owner = new Object();
        SmbState.Session first = null;
        for (int i = 0; i < SmbState.MAX_SESSIONS_PER_CONNECTION; i++) {
            SmbState.Session s = state.newSession(owner);
            assertTrue(s != null);
            if (first == null) first = s;
        }
        assertTrue(state.newSession(owner) == null);
        // Another connection still gets sessions (global cap).
        assertTrue(state.newSession(new Object()) != null);
        for (int i = 0; i < SmbState.MAX_TREES_PER_SESSION; i++) {
            assertTrue(state.newTree(first.id, false) != null);
        }
        assertTrue(state.newTree(first.id, false) == null);
        SmbState.Tree tree = state.trees.values().iterator().next();
        for (int i = 0; i < SmbState.MAX_HANDLES_PER_SESSION; i++) {
            assertTrue(state.newHandle(first.id, tree.id) != null);
        }
        assertTrue(state.newHandle(first.id, tree.id) == null);
        assertFalse(state.canAllocateHandle(first.id));
    }

    @Test public void compoundSegmentsValidatedAndCapped() {
        byte[] one = new byte[64];
        one[0] = (byte) 0xFE; one[1] = 'S'; one[2] = 'M'; one[3] = 'B';
        assertEquals(1, SmbState.splitCompound(one).size());
        // Non-8-aligned NextCommand: whole packet dropped.
        byte[] bad = one.clone();
        bad[20] = 65;
        assertTrue(SmbState.splitCompound(bad).isEmpty());
        // NextCommand past the packet: dropped.
        byte[] past = one.clone();
        past[20] = (byte) 128;
        assertTrue(SmbState.splitCompound(past).isEmpty());
        // Two valid segments.
        byte[] two = new byte[128];
        System.arraycopy(one, 0, two, 0, 64);
        System.arraycopy(one, 0, two, 64, 64);
        two[20] = 64;
        assertEquals(2, SmbState.splitCompound(two).size());
    }

    @Test public void keystoreKeyGenerationLocked() throws Exception {
        String settings = read("../modules-src/smbserver/java/neel/nex/player"
                + "/modules/smbserver/SmbSettings.java");
        assertTrue(settings.contains("KEY_LOCK"));
        String server = read("../modules-src/smbserver/java/neel/nex/player"
                + "/modules/smbserver/SmbServer.java");
        assertTrue(server.contains("transientFailures"));
    }

    @Test public void hostVersionBumped() throws Exception {
        String gradle = read("build.gradle");
        // At least the 5.0.21 SMB-server host (76); later hosts only
        // go up (5.1.0 = 77).
        java.util.regex.Matcher vc = java.util.regex.Pattern
                .compile("versionCode (\\d+)").matcher(gradle);
        assertTrue(vc.find());
        assertTrue(Integer.parseInt(vc.group(1)) >= 76);
        assertTrue(gradle.contains("../modules-src/smbserver/java"));
    }
}
