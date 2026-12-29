package neel.nex.player;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import android.content.ContextWrapper;

import org.junit.Test;

/** §6 resolver scheme table + §11 error taxonomy/redaction.
 *  5.4.8: content resolves to a real path or a named cache
 *  copy, never an fd (TV showed "fd://118" blank). */
public class CastUriResolverTest {
    @Test public void classifySchemeTable() {
        assertEquals(CastUriResolver.Kind.CONTENT,
                CastUriResolver.classify("content://media/1"));
        assertEquals(CastUriResolver.Kind.FILE_PATH,
                CastUriResolver.classify("file:///sdcard/m.mp4"));
        assertEquals(CastUriResolver.Kind.FILE_PATH,
                CastUriResolver.classify("/sdcard/m.mp4"));
        assertEquals(CastUriResolver.Kind.NETWORK,
                CastUriResolver.classify("smb://h/s/m.mp4"));
        assertEquals(CastUriResolver.Kind.NETWORK,
                CastUriResolver.classify("http://h/m.mp4"));
        assertEquals(CastUriResolver.Kind.NETWORK,
                CastUriResolver.classify("https://h/m.mp4"));
        assertEquals(CastUriResolver.Kind.NETWORK,
                CastUriResolver.classify("ftp://h/m.mp4"));
        assertEquals(CastUriResolver.Kind.UNSUPPORTED,
                CastUriResolver.classify("javascript:alert(1)"));
        assertEquals(CastUriResolver.Kind.UNSUPPORTED,
                CastUriResolver.classify(""));
        assertEquals(CastUriResolver.Kind.UNSUPPORTED,
                CastUriResolver.classify(null));
    }

    @Test public void filePathDecoding() {
        assertEquals("/sdcard/a b.mp4",
                CastUriResolver.filePathOf(
                        "file:///sdcard/a%20b.mp4"));
        assertEquals("/sdcard/m.mp4",
                CastUriResolver.filePathOf("file:/sdcard/m.mp4"));
        assertEquals("/sdcard/m.mp4",
                CastUriResolver.filePathOf(
                        "file://localhost/sdcard/m.mp4"));
        assertNull(CastUriResolver.filePathOf(
                "file://otherhost/sdcard/m.mp4"));
        assertEquals("/sdcard/m.mp4",
                CastUriResolver.filePathOf("/sdcard/m.mp4"));
        assertNull(CastUriResolver.filePathOf("smb://h/s/m.mp4"));
    }

    @Test public void unsupportedAndUnreadableNamed() {
        try {
            CastUriResolver.resolve(new ContextWrapper(null),
                    "javascript:alert(1)");
            fail("expected CastError");
        } catch (CastError e) {
            assertEquals(CastError.Code.E_URI_UNSUPPORTED, e.code);
            assertEquals("resolve", e.stage());
            assertTrue(e.userText().contains("javascript"));
        }
        try {
            CastUriResolver.resolve(new ContextWrapper(null),
                    "file:///definitely/not/here.mp4");
            fail("expected CastError");
        } catch (CastError e) {
            assertEquals(CastError.Code.E_URI_UNREADABLE, e.code);
        }
    }

    @Test public void networkPassesThroughSmbNameSwapped() {
        try {
            CastUriResolver.Resolved http = CastUriResolver
                    .resolve(new ContextWrapper(null),
                            "http://192.168.1.2/v.mp4");
            assertEquals("http://192.168.1.2/v.mp4",
                    http.libVlcUri);
            assertEquals("http", http.scheme);
            // SMB userinfo (saved login) is kept for libVLC.
            CastUriResolver.Resolved smb = CastUriResolver
                    .resolve(new ContextWrapper(null),
                            "smb://user:pass@192.168.1.1/s/m.mkv");
            assertEquals("smb://user:pass@192.168.1.1/s/m.mkv",
                    smb.libVlcUri);
        } catch (CastError e) {
            fail(e.getMessage());
        }
    }

    @Test public void redactionNeverLeaksCredentials() {
        assertEquals("smb://192.168.1.1/s/m.mkv",
                CastError.redact(
                        "smb://user:s3cret@192.168.1.1/s/m.mkv"));
        assertFalse(CastError.redact(
                "smb://user:s3cret@h/s/m.mkv").contains("s3cret"));
        assertEquals("http://h/v.mp4",
                CastError.redact("http://h/v.mp4"));
        assertEquals("", CastError.redact(null));
    }

    @Test public void encounteredErrorStageMapping() {
        CastError load = CastError.encountered(false, "content");
        assertEquals(CastError.Code.E_LOAD, load.code);
        assertEquals("load", load.stage());
        assertTrue(load.userText().contains("content"));
        CastError playback = CastError.encountered(true, "smb");
        assertEquals(CastError.Code.E_PLAYBACK, playback.code);
        assertEquals("playback", playback.stage());
        // No bare numeric codes in user wording.
        assertFalse(load.userText().contains("code 3"));
    }

    @Test public void schemeOf() {
        assertEquals("content",
                CastError.schemeOf("content://media/1"));
        assertEquals("smb", CastError.schemeOf("SMB://h/s"));
        assertEquals("", CastError.schemeOf("/sdcard/m.mp4"));
        assertEquals("", CastError.schemeOf(null));
    }

    @Test public void documentPathShapes() {
        // Needs / paths, as on Android.
        org.junit.Assume.assumeTrue(java.io.File.separatorChar == '/');
        assertEquals("/storage/emulated/0/Movies/a.mp4",
                CastUriResolver.documentPath(
                        "com.android.externalstorage.documents",
                        "primary:Movies/a.mp4"));
        assertEquals("/storage/1234-ABCD/Movies/a.mp4",
                CastUriResolver.documentPath(
                        "com.android.externalstorage.documents",
                        "1234-ABCD:Movies/a.mp4"));
        // VAPT H3: downloads raw: ids (arbitrary absolute
        // path) are refused — cache copy of the grant casts.
        assertNull(CastUriResolver.documentPath(
                "com.android.providers.downloads.documents",
                "raw:/storage/emulated/0/Download/a.mp4"));
        assertNull(CastUriResolver.documentPath(
                "com.android.providers.downloads.documents",
                "raw:/data/user/0/neel.nex.player.test/"
                        + "shared_prefs/p.xml"));
        // Ids without a path: DATA query / cache copy decide.
        assertNull(CastUriResolver.documentPath(
                "com.android.providers.media.documents",
                "video:123"));
        assertNull(CastUriResolver.documentPath(
                "com.android.providers.downloads.documents",
                "msf:123"));
        assertNull(CastUriResolver.documentPath(null, "primary:x"));
        assertNull(CastUriResolver.documentPath(
                "com.android.externalstorage.documents", null));
    }

    @Test public void cacheFileNameKeepsRealNameAndExtension() {
        assertEquals("Screen recording.mp4",
                CastUriResolver.cacheFileName(
                        "Screen recording.mp4", "video/mp4", ""));
        // Path pieces and control chars never survive.
        assertEquals("a_b.mkv", CastUriResolver.cacheFileName(
                "/x/y/a\nb.mkv", null, ""));
        assertEquals("hidden.mp4", CastUriResolver.cacheFileName(
                ".hidden.mp4", null, ""));
        // No extension in the name: MIME supplies it, so the
        // sout chain can name the stream for the receiver.
        assertEquals("clip.mp4", CastUriResolver.cacheFileName(
                "clip", "video/mp4", ""));
        assertEquals("movie.mkv", CastUriResolver.cacheFileName(
                "movie", "video/x-matroska", ""));
        assertEquals("subs.vtt", CastUriResolver.cacheFileName(
                "subs", "text/vtt", ""));
        // Title hint, then a plain fallback.
        assertEquals("My Title.mp4", CastUriResolver.cacheFileName(
                "", "video/mp4", "My Title"));
        assertEquals("cast", CastUriResolver.cacheFileName(
                null, null, null));
    }

    @Test public void cacheCopyCloseDeletesOnlyTheCopy()
            throws Exception {
        java.io.File dir = java.nio.file.Files
                .createTempDirectory("cast-test").toFile();
        java.io.File copy = new java.io.File(dir, "a.mp4");
        assertTrue(copy.createNewFile());
        CastUriResolver.Resolved r = new CastUriResolver.Resolved(
                copy.getAbsolutePath(), copy, "content",
                CastUriResolver.Kind.CONTENT, "a.mp4");
        assertEquals(copy.getAbsolutePath(), r.slaveUri());
        assertFalse(r.isNetwork());
        r.close();
        assertFalse(copy.exists());
        assertFalse(dir.exists());
        // A real path owns nothing: close deletes nothing.
        java.io.File real = java.io.File.createTempFile(
                "cast-real", ".mp4");
        new CastUriResolver.Resolved(real.getAbsolutePath(),
                null, "content", CastUriResolver.Kind.CONTENT,
                real.getName()).close();
        assertTrue(real.exists());
        real.delete();
    }

    @Test public void documentPathEscapesRefused() {
        // Needs / paths, as on Android.
        org.junit.Assume.assumeTrue(java.io.File.separatorChar == '/');
        String ext = "com.android.externalstorage.documents";
        // ../ out of the volume root: refused.
        assertNull(CastUriResolver.documentPath(ext,
                "primary:../../data/user/0/x/shared_prefs/p.xml"));
        assertNull(CastUriResolver.documentPath(ext,
                "primary:Movies/../../etc/passwd"));
        assertNull(CastUriResolver.documentPath(ext,
                "1234-ABCD:../emulated/0/secret"));
        // Volume tricks: refused.
        assertNull(CastUriResolver.documentPath(ext,
                "..:Movies/a.mp4"));
        assertNull(CastUriResolver.documentPath(ext,
                "a/b:Movies/a.mp4"));
        assertNull(CastUriResolver.documentPath(ext,
                "primary:"));
        // .. that stays inside the volume normalises.
        assertEquals("/storage/emulated/0/Download/a.mp4",
                CastUriResolver.documentPath(ext,
                        "primary:Movies/../Download/a.mp4"));
    }

    @Test public void canonicalConfinementAndDataValidation()
            throws Exception {
        // Needs / paths, as on Android.
        org.junit.Assume.assumeTrue(java.io.File.separatorChar == '/');
        java.io.File root = java.nio.file.Files
                .createTempDirectory("cast-root").toFile();
        java.io.File inside = new java.io.File(root, "m.mp4");
        assertTrue(inside.createNewFile());
        java.util.List<String> roots =
                java.util.Collections.singletonList(
                        root.getCanonicalPath());
        assertEquals(inside.getCanonicalPath(),
                CastUriResolver.canonicalConfined(
                        inside.getAbsolutePath(), roots));
        assertEquals(inside.getCanonicalPath(),
                CastUriResolver.validatedDataPath(
                        inside.getAbsolutePath(), roots));
        // Provider DATA pointing at app-private / outside:
        assertNull(CastUriResolver.validatedDataPath(
                "/data/user/0/neel.nex.player.test/"
                        + "shared_prefs/p.xml", roots));
        assertNull(CastUriResolver.validatedDataPath(
                root.getAbsolutePath() + "/../outside.mp4",
                roots));
        assertNull(CastUriResolver.validatedDataPath(
                "relative/path.mp4", roots));
        assertNull(CastUriResolver.validatedDataPath(
                null, roots));
        // Symlink inside the root pointing out: refused.
        java.io.File outside = java.io.File.createTempFile(
                "cast-outside", ".mp4");
        java.io.File link = new java.io.File(root, "link.mp4");
        try {
            java.nio.file.Files.createSymbolicLink(
                    link.toPath(), outside.toPath());
            assertNull(CastUriResolver.canonicalConfined(
                    link.getAbsolutePath(), roots));
        } catch (Exception unsupported) {
            // Host without symlinks: lexical cases above
            // still cover the escape shapes.
        }
        inside.delete(); link.delete(); outside.delete();
        root.delete();
    }

    @Test public void castUriGrammar() {
        for (String ok : new String[]{
                "/storage/emulated/0/Movies/a b.mkv",
                "/storage/1234-ABCD/a.mkv",
                "/sdcard/Movies/a.mkv",
                "file:///storage/emulated/0/a.mkv",
                "file://localhost/storage/emulated/0/a.mkv",
                "/data/user/0/neel.nex.player.test/cache/a.mkv",
                "content://media/external/video/1",
                "content://com.android.externalstorage"
                        + ".documents/document/"
                        + "primary%3AMovies%2Fa.mkv",
                "smb://192.168.1.1/share/a.mkv",
                "smb://user:pass@router_name/share/a.mkv",
                "smb://[fe80::1]/share/a.mkv",
                "http://192.168.1.2:8200/MediaItems/1.mp4",
                "https://example.com/live.m3u8?token=x",
                "ftp://host/movie.mp4"}) {
            assertTrue(ok, CastUriResolver.isValidCastUri(ok));
        }
        for (String bad : new String[]{
                null, "", "javascript:alert(1)",
                "/data/user/0/neel.nex.player.test/"
                        + "shared_prefs/p.xml",
                "/data/user/0/other.app/cache/a.mkv"
                        .replace("other.app/cache",
                                "other.app/files"),
                "/system/build.prop",
                "/storage/emulated/0/../../data/x",
                "//server/share/a.mkv",
                "file:///data/user/0/x/files/vault.bin",
                "file://evilhost/storage/a.mkv",
                "content:///no-authority",
                "content://user@host/path",
                "smb://host/share",          // no file
                "smb://host//a.mkv",         // empty segment
                "smb://host/share/../secret",
                "smb://host/share/%2e%2e/secret",
                "smb://@host/share/a.mkv",   // empty userinfo
                "smb://host:0/share/a.mkv",
                "smb://host:99999/share/a.mkv",
                "http://999.1.1.1/a.mp4",    // bad IPv4
                "http://2130706433/a.mp4",   // inet alias
                "http://0x7f000001/a.mp4",   // hex alias
                "http://ho st/a.mp4",
                "http://host",               // no media path
                "http://host/a.mp4\n:smb-pwd=x",
                "rtsp://host/a.mp4"}) {
            assertFalse(String.valueOf(bad),
                    CastUriResolver.isValidCastUri(bad));
        }
    }

    @Test public void subtitleSlaveGate() {
        String smb = "smb://192.168.1.1/share/movie.mkv";
        assertTrue(CastUriResolver.isValidSubtitleUri(
                "smb://192.168.1.1/share/movie.vtt", smb));
        assertTrue(CastUriResolver.isValidSubtitleUri(
                "smb://user:pass@192.168.1.1:445/share/m.srt",
                smb));
        // Cross-host / cross-scheme slave: refused (would
        // point libVLC credentials at another server).
        assertFalse(CastUriResolver.isValidSubtitleUri(
                "smb://attacker/share/movie.vtt", smb));
        assertFalse(CastUriResolver.isValidSubtitleUri(
                "http://192.168.1.1/share/movie.vtt", smb));
        assertFalse(CastUriResolver.isValidSubtitleUri(
                "smb://192.168.1.1:8445/share/movie.vtt", smb));
        // Wrong extension: refused even same-host.
        assertFalse(CastUriResolver.isValidSubtitleUri(
                "smb://192.168.1.1/share/movie.mkv", smb));
        assertFalse(CastUriResolver.isValidSubtitleUri(
                "smb://192.168.1.1/share/movie.vtt.exe", smb));
        // Local + content sidecars: confinement decides.
        assertTrue(CastUriResolver.isValidSubtitleUri(
                "/storage/emulated/0/Movies/movie.vtt", smb));
        assertTrue(CastUriResolver.isValidSubtitleUri(
                "content://media/external/file/2", smb));
        assertFalse(CastUriResolver.isValidSubtitleUri(
                "/data/user/0/x/shared_prefs/p.vtt", smb));
        assertFalse(CastUriResolver.isValidSubtitleUri(
                "javascript:alert(1)", smb));
    }

    @Test public void mediaAndSlaveSchemeGuard() throws Exception {
        // Local/content -> Media(String path) + slave
        // Uri.fromFile; network -> Uri.parse unchanged;
        // unsupported never reaches Media (7.5.3).
        for (String u : new String[]{"content://media/1",
                "file:///sdcard/a%23b.mp4", "/sdcard/a#b?.mp4"}) {
            CastUriResolver.Kind k = CastUriResolver.classify(u);
            assertTrue(u, CastUriResolver
                    .mediaUsesPathConstructor(k));
            assertTrue(u, CastUriResolver.slaveUsesFromFile(k));
        }
        for (String u : new String[]{"smb://h/s/m.mkv",
                "http://h/m.mp4", "https://h/m.mp4",
                "ftp://h/m.mp4"}) {
            CastUriResolver.Kind k = CastUriResolver.classify(u);
            assertEquals(u, CastUriResolver.Kind.NETWORK, k);
            assertFalse(u, CastUriResolver
                    .mediaUsesPathConstructor(k));
            assertFalse(u, CastUriResolver.slaveUsesFromFile(k));
        }
        for (String u : new String[]{"fd://118",
                "javascript:alert(1)", "rtsp://h/m", "", null}) {
            CastUriResolver.Kind k = CastUriResolver.classify(u);
            assertEquals(String.valueOf(u),
                    CastUriResolver.Kind.UNSUPPORTED, k);
            assertFalse(CastUriResolver
                    .mediaUsesPathConstructor(k));
        }
        // Resolved local path keeps '#'/'?' as filename.
        CastUriResolver.Resolved local =
                new CastUriResolver.Resolved(
                        "/sdcard/a#b?.mp4", null, "file",
                        CastUriResolver.Kind.FILE_PATH, "a#b?.mp4");
        assertTrue(local.isLocalPath());
        assertFalse(local.isNetwork());
        assertEquals("/sdcard/a#b?.mp4", local.libVlcUri);
        CastUriResolver.Resolved net =
                new CastUriResolver.Resolved(
                        "smb://h/s/m.mkv", null, "smb",
                        CastUriResolver.Kind.NETWORK, "");
        assertFalse(net.isLocalPath());
        assertTrue(net.isNetwork());
        // Engine wiring: path ctor + fromFile for local,
        // Uri.parse retained for network.
        String engine = readHost("CastVlcEngine.java");
        assertTrue(engine.contains(
                "new Media(vlc, mediaRes.libVlcUri)"));
        assertTrue(engine.contains(
                "Uri.parse(mediaRes.libVlcUri)"));
        assertTrue(engine.contains("slaveUsesFromFile("));
        assertTrue(engine.contains(".fromFile("));
        assertTrue(engine.contains(
                "Uri.parse(\n                                                        heldS.slaveUri())")
                || engine.contains("heldS.slaveUri()"));
    }

    private static String readHost(String name) throws Exception {
        String[] candidates = {
                "app/src/main/java/neel/nex/player/" + name,
                "src/main/java/neel/nex/player/" + name,
                "../app/src/main/java/neel/nex/player/" + name};
        for (String c : candidates) {
            java.io.File f = new java.io.File(c);
            if (f.isFile()) return new String(
                    java.nio.file.Files.readAllBytes(f.toPath()),
                    java.nio.charset.StandardCharsets.UTF_8);
        }
        fail("cannot locate " + name);
        return "";
    }
}
