package neel.nex.player;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/** Group D guards: D3 verbose-gated shared log + cast-log
 *  deletion/cap, D7 redaction, D13 DebugLog tail, B-03 vapt
 *  id/signing, backup exclusions, pack/gitignore, R8 Log
 *  strip, C4/C9/C10/C11. Static source guards + pure
 *  DebugLog/CastLogTail behaviour. */
public class GroupDGuardTest {

    private static String read(String rel) throws Exception {
        String[] candidates = {rel, "app/" + rel, "../" + rel,
                "../app/" + rel};
        for (String c : candidates) {
            File f = new File(c);
            if (f.isFile()) return new String(
                    Files.readAllBytes(f.toPath()),
                    StandardCharsets.UTF_8);
        }
        fail("cannot locate " + rel);
        return "";
    }

    private static String main(String name) throws Exception {
        return read("src/main/java/neel/nex/player/" + name);
    }

    @Test public void sharedLogGatedOnVerbose() throws Exception {
        assertTrue(main("CastVlcOptions.java")
                .contains("if (p.verboseLogs"));
        String shared = main("SharedLibVlc.java");
        assertTrue(shared.contains("p.verboseLogs = prefs.verboseLogs()"));
        assertTrue(shared.contains("DebugLog.castFile(app).delete()"));
        assertTrue(shared.contains("DebugLog.rotateIfOversized"));
        // Verbose is a creation-time pref in the options key,
        // so a pre-handout toggle recreates the instance.
        assertTrue(shared.contains("prefs.verboseLogs()"));
    }

    @Test public void castLogsDeletedOffForgetStartup()
            throws Exception {
        assertTrue(main("Prefs.java")
                .contains("DebugLog.deleteAll(ctx)"));
        String wipe = main("DataWipe.java");
        assertTrue(wipe.contains("DebugLog.castFile(app)"));
        assertTrue(wipe.contains("DebugLog.stageFile(app)"));
        String app = main("NexPlayerApp.java");
        assertTrue(app.contains("Prefs.deleteVlcLog(this)"));
        assertTrue(app.contains("DebugLog.rotateAll(this)"));
        String log = main("DebugLog.java");
        assertTrue(log.contains("static void deleteAll"));
        assertTrue(log.contains("MAX_LOG_BYTES"));
    }

    @Test public void debugLogTailAndRotate() throws Exception {
        File f = File.createTempFile("nexlog", ".log");
        try {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 200; i++)
                sb.append("line ").append(i).append('\n');
            Files.write(f.toPath(),
                    sb.toString().getBytes(StandardCharsets.UTF_8));
            String tail = DebugLog.readTail(f, 128);
            assertTrue(tail.length() <= 128);
            assertTrue(tail.contains("line 199"));
            assertFalse(tail.contains("line 0\n"));
            // Starts on a line boundary.
            assertTrue(tail.startsWith("line "));
            assertEquals("", DebugLog.readTail(f, 0));
            assertEquals("", DebugLog.readTail(null, 10));

            // Rotate: > cap keeps newest half only, with
            // real lines so the assertion cannot pass
            // vacuously on an empty result.
            StringBuilder big = new StringBuilder();
            for (int i = 0; big.length()
                    <= DebugLog.MAX_LOG_BYTES + 4096; i++)
                big.append("rotline ").append(i).append('\n');
            Files.write(f.toPath(), big.toString()
                    .getBytes(StandardCharsets.UTF_8));
            DebugLog.rotateIfOversized(f);
            assertTrue(f.length() <= DebugLog.MAX_LOG_BYTES / 2);
            String rotated = new String(Files.readAllBytes(
                    f.toPath()), StandardCharsets.UTF_8);
            assertTrue(rotated.length() > 0);
            assertFalse(rotated.contains("rotline 0\n"));
            assertTrue(rotated.trim().endsWith(
                    big.toString().trim()
                            .substring(big.toString().trim()
                                    .lastIndexOf('\n') + 1)));
        } finally {
            f.delete();
        }
    }

    @Test public void shareOffUiThread() throws Exception {
        String about = main("AboutActivity.java");
        int share = about.indexOf("private void doShareLog()");
        String block = about.substring(share,
                about.indexOf("private String redactedLogText",
                        share));
        assertTrue(block.contains("new Thread"));
        assertTrue(block.contains("runOnUiThread"));
    }

    @Test public void redactionPaths() throws Exception {
        // Crash handler redacts + caps, never raw toString.
        String app = main("NexPlayerApp.java");
        assertTrue(app.contains("SecUtil.redactError(c)"));
        assertFalse(app.contains("sb.append(c).append"));
        // CastLogTail delegates to SecUtil.
        assertTrue(main("CastLogTail.java")
                .contains("SecUtil.redact"));
        // describeThrowable redacts centrally.
        assertTrue(main("SmbStateChunk.java")
                .contains("return SecUtil.redact(b.toString())"));
        // Converted raw sites stay converted.
        for (String name : new String[]{"ApkInstaller.java",
                "MediaInfoSlots.java", "VideoIndex.java",
                "ModuleLoader.java"}) {
            assertFalse(name, main(name).contains("Log.w(TAG"));
            assertFalse(name, main(name).contains("Log.e(TAG"));
        }
    }

    @Test public void castTailRedactsAllForms() {
        String log = "sout error: :smb-pwd=hunter2 x\n"
                + "sout error: password: my pass phrase\n"
                + "chromecast error: user:secret@host/share/f.mkv\n"
                + "sout error: {\"password\":\"jsonsecret\"}\n"
                + "sout error: Authorization: Bearer tok123\n"
                + "sout error: token=tok456 secret: sec789\n";
        String tail = CastLogTail.summarize(log);
        for (String bad : new String[]{"hunter2", "my pass",
                "secret@", "jsonsecret", "tok123", "tok456",
                "sec789"}) {
            assertFalse(bad, tail.contains(bad));
        }
    }

    @Test public void vaptDistinctIdDebugSigning()
            throws Exception {
        String g = read("build.gradle");
        int vapt = g.indexOf("vapt {");
        String block = g.substring(vapt, g.indexOf("}", vapt));
        assertTrue(block.contains("applicationIdSuffix '.vapt'"));
        assertTrue(block.contains(
                "signingConfig signingConfigs.debug"));
        assertFalse(block.contains("signingConfigs.release"));
        // Provider authority follows the applicationId.
        assertTrue(read("src/main/AndroidManifest.xml")
                .contains("${applicationId}.fileprovider"));
        assertTrue(main("ApkDiagChunk.java")
                .contains("BuildConfig.APPLICATION_ID"));
    }

    @Test public void backupExclusionsComplete()
            throws Exception {
        String[] paths = {"module_features.xml",
                "dlna_servers.xml", "nexplayer_skipintro.xml",
                "app_vlc/", "modules/", "themes/", "hookprobe/",
                "subtitle_module/"};
        String rules = read("src/main/res/xml/backup_rules.xml");
        String dx = read(
                "src/main/res/xml/data_extraction_rules.xml");
        for (String p : paths) {
            assertTrue(p, rules.contains(p));
            // cloud-backup + device-transfer
            assertEquals(p, 2, dx.split(
                    java.util.regex.Pattern.quote(p), -1).length - 1);
        }
    }

    @Test public void manifestC4C9() throws Exception {
        String m = read("src/main/AndroidManifest.xml");
        assertTrue(m.contains(
                ".MainActivity\" android:exported=\"false\""));
        assertFalse(m.contains("requestLegacyExternalStorage"));
    }

    @Test public void receiversAndClipboard() throws Exception {
        assertTrue(main("AudioPlaybackService.java")
                .contains("RECEIVER_NOT_EXPORTED"));
        assertTrue(main("UsbStorageMonitor.java")
                .contains("RECEIVER_NOT_EXPORTED"));
        assertTrue(main("CastHostState.java")
                .contains("SecUtil.sensitiveClip"));
    }

    @Test public void packAndGitignore() throws Exception {
        String ignore = read(".gitignore");
        for (String p : new String[]{"*.pem", "*.keystore",
                "module-keys/", ".dev-key/"}) {
            assertTrue(p, ignore.contains(p));
        }
        for (String s : new String[]{"pack-vault-nx.sh",
                "pack-smbserver-nx.sh", "pack-themes-nx.sh",
                "pack-nexplayertheme-nx.sh"}) {
            String script = read("tools/" + s);
            assertFalse(s, script.contains("source ~/workspace"));
            assertTrue(s, script.contains("ANDROID_HOME"));
            assertTrue(s, script.contains("does not match"));
        }
        assertTrue(read("tools/nx-sign-v2.sh")
                .contains("entry not allowed"));
        assertTrue(read("tools/pack-hookprobe-nx.sh")
                .contains("chmod 600"));
    }

    @Test public void r8StripsLogNarrowsKeeps()
            throws Exception {
        // w/e strip is release/vapt only; debug test
        // variant keeps NexLog diagnostics. slf4j/mbassy
        // keeps stay whole until an SMB-copy device round.
        String rules = read("proguard-rules.pro");
        assertFalse(rules.contains("public static int w(...);"));
        assertTrue(rules.contains(
                "-keep class org.slf4j.** { *; }"));
        assertTrue(rules.contains(
                "-keep class net.engio.mbassy.** { *; }"));
        String rel = read("proguard-release.pro");
        assertTrue(rel.contains("public static int w(...);"));
        assertTrue(rel.contains("public static int e(...);"));
    }
}
