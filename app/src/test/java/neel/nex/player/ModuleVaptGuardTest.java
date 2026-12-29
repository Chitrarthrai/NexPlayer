package neel.nex.player;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/** VAPT group A guards (modules/.nx): reserved ids, downgrade
 *  refusal, rollback/quarantine, honest consent, official-only
 *  sensitive contract calls, tapjacking, v2 pack defaults. */
public class ModuleVaptGuardTest {

    private static String read(String rel) throws Exception {
        String[] candidates = {rel, "app/" + rel, "../app/" + rel,
                "src/main/java/neel/nex/player/" + rel,
                "app/src/main/java/neel/nex/player/" + rel};
        for (String c : candidates) {
            File f = new File(c);
            if (f.isFile()) return new String(Files.readAllBytes(f.toPath()),
                    StandardCharsets.UTF_8);
        }
        fail("cannot locate " + rel);
        return "";
    }

    private static String readTool(String name) throws Exception {
        String[] candidates = {"tools/" + name, "../tools/" + name,
                "app/../tools/" + name};
        for (String c : candidates) {
            File f = new File(c);
            if (f.isFile()) return new String(Files.readAllBytes(f.toPath()),
                    StandardCharsets.UTF_8);
        }
        fail("cannot locate tools/" + name);
        return "";
    }

    @Test public void loaderReservesIdsAndRefusesDowngrade() throws Exception {
        String s = read("ModuleLoader.java");
        assertTrue(s.contains("startsWith(\"neel.nex.\")"));
        assertTrue(s.contains("reserved for official"));
        assertTrue(s.contains("downgrade refused"));
        assertTrue(s.contains("versionCode < old.manifest.versionCode"));
    }

    @Test public void loaderRollsBackAndQuarantines() throws Exception {
        String s = read("ModuleLoader.java");
        assertTrue(s.contains(".nx.bak"));
        assertTrue(s.contains("tryRollback"));
        assertTrue(s.contains("deleteQuarantined"));
        assertTrue(s.contains("MAX_MODULES"));
        assertTrue(s.contains("modules-opt"));
    }

    @Test public void consentIsHonestAndVerdictFirst() throws Exception {
        String s = read("ModuleConsent.java");
        assertTrue(s.contains("NOT verified by NexPlayer"));
        assertTrue(s.contains("There is no sandbox"));
        assertTrue(s.contains("not enforced"));
        assertTrue(s.contains("Author key fingerprint"));
        assertTrue(s.contains("Replaces installed"));
        String nx = read("NxInstallActivity.java");
        assertTrue(nx.contains("ScrollView"));
        assertTrue(nx.contains("guardSensitiveWindow"));
        assertTrue(nx.contains("acceptableUri"));
        assertTrue(nx.contains("fileprovider"));
    }

    @Test public void sensitiveCallsNeedOfficialKey() throws Exception {
        String s = read("HostBridge.java");
        assertTrue(s.contains("!official || !permissions.contains(\"smb-login\")"));
        assertTrue(s.contains("Only official modules can install app updates"));
        assertTrue(s.contains("has(\"theme\")"));
        assertTrue(s.contains("has(\"network-state\")"));
        assertTrue(s.contains("has(\"foreground-service\")"));
        assertTrue(s.contains("has(\"biometric\")"));
        assertTrue(s.contains("has(\"play-for-me\")"));
        assertTrue(s.contains("has(\"player-controls\")"));
        String cast = read("CastHostState.java");
        assertTrue(cast.contains("l.official"));
    }

    @Test public void moduleScreenTapjackingGuarded() throws Exception {
        String s = read("ModuleScreenActivity.java");
        assertTrue(s.contains("setFilterTouchesWhenObscured(true)"));
        assertTrue(s.contains("consumedBacks < 5"));
    }

    @Test public void packScriptsDefaultToV2() throws Exception {
        for (String name : new String[]{"pack-vault-nx.sh",
                "pack-nexplayertheme-nx.sh"}) {
            String s = readTool(name);
            assertTrue(name, s.contains("\"signing\": 2"));
            assertTrue(name, s.contains("NX_SIGN_V2:-1"));
            assertFalse(name, s.contains("NX_SIGN_V2:-0"));
        }
        assertFalse(readTool("pack-hookprobe-nx.sh")
                .contains("neel.nex.hookprobe"));
    }

    @Test public void playableUrlSchemes() {
        assertTrue(HostBridge.playableUrl("/storage/movie.mp4"));
        assertTrue(HostBridge.playableUrl("http://127.0.0.1:9/v.mp4"));
        assertTrue(HostBridge.playableUrl("smb://h/s/m.mp4"));
        assertFalse(HostBridge.playableUrl("javascript:alert(1)"));
        assertFalse(HostBridge.playableUrl("intent://x"));
        assertFalse(HostBridge.playableUrl(null));
        assertFalse(HostBridge.playableUrl("http://h/\nInjected"));
    }
}
