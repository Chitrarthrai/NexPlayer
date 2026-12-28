package neel.nex.player;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** VAPT subset A pure guards: host grammar, segment encoding,
 *  playlist/dot rejection, dialog host mismatch, pending-login
 *  window, proven logon failure. */
public class NetworkGuardTest {

    @Test public void hostGrammar() {
        assertTrue(NetworkGuard.validSmbHost("192.168.1.1"));
        assertTrue(NetworkGuard.validSmbHost("nas"));
        assertTrue(NetworkGuard.validSmbHost("my-nas.local"));
        assertTrue(NetworkGuard.validSmbHost("[fe80::1]"));
        assertFalse(NetworkGuard.validSmbHost("user@evil"));
        assertFalse(NetworkGuard.validSmbHost("evil/path"));
        assertFalse(NetworkGuard.validSmbHost("evil:445"));
        assertFalse(NetworkGuard.validSmbHost("evil?x"));
        assertFalse(NetworkGuard.validSmbHost("evil#x"));
        assertFalse(NetworkGuard.validSmbHost("010.0.0.1"));
        assertFalse(NetworkGuard.validSmbHost("999.1.1.1"));
        assertFalse(NetworkGuard.validSmbHost("-bad"));
        assertFalse(NetworkGuard.validSmbHost("bad..name"));
        assertFalse(NetworkGuard.validSmbHost(""));
        assertFalse(NetworkGuard.validSmbHost(null));
        assertFalse(NetworkGuard.validSmbHost("a b"));
    }

    @Test public void segmentEncoding() {
        assertEquals("USB%20Drive", NetworkGuard.encodeSegment("USB Drive"));
        assertEquals("a%2Fb", NetworkGuard.encodeSegment("a/b"));
        assertEquals("a%3Fb%23c", NetworkGuard.encodeSegment("a?b#c"));
        assertEquals("%2e%2e", NetworkGuard.encodeSegment(".."));
        assertEquals("%2e", NetworkGuard.encodeSegment("."));
        assertEquals("Movie%20(2024).mkv",
                NetworkGuard.encodeSegment("Movie (2024).mkv"));
        assertTrue(NetworkGuard.validShareName("USB Drive"));
        assertFalse(NetworkGuard.validShareName(".."));
        assertFalse(NetworkGuard.validShareName("a/b"));
        assertFalse(NetworkGuard.validShareName("a\\b"));
        assertFalse(NetworkGuard.validShareName(""));
    }

    @Test public void dotSegments() {
        assertTrue(NetworkGuard.hasDotSegment("smb://h/share/%2e%2e/secret"));
        assertTrue(NetworkGuard.hasDotSegment("smb://h/share/../secret"));
        assertTrue(NetworkGuard.hasDotSegment("http://192.168.1.5/a/%2e/b"));
        assertFalse(NetworkGuard.hasDotSegment("smb://h/share/Movie%20One.mkv"));
        assertFalse(NetworkGuard.hasDotSegment("smb://h/share/a..b.mkv"));
    }

    @Test public void playlistAndApk() {
        assertTrue(NetworkGuard.isPlaylistName("http://192.168.1.5/list.m3u8"));
        assertTrue(NetworkGuard.isPlaylistName("list.PLS"));
        assertTrue(NetworkGuard.isPlaylistName("http://192.168.1.5/x.mpd?y=1"));
        assertFalse(NetworkGuard.isPlaylistName("Movie.mkv"));
        assertFalse(NetworkGuard.isPlaylistName("http://192.168.1.5/MediaItems/22"));
        assertTrue(NetworkGuard.looksLikeApk("/update%2eapk"));
        assertTrue(NetworkGuard.looksLikeApk("update.apk;.mp4"));
        assertTrue(NetworkGuard.looksLikeApk("update.APK"));
        assertFalse(NetworkGuard.looksLikeApk("apkinstall.mp4"));
    }

    @Test public void dialogHostMismatch() {
        // Dialog naming another host: never answer.
        assertTrue(NetworkGuard.dialogHostMismatch("Login",
                "Enter login for smb://192.168.1.99/share",
                "192.168.1.1", null));
        assertTrue(NetworkGuard.dialogHostMismatch("HTTP",
                "Authentication required for 10.0.0.9",
                "192.168.1.1", null));
        // Dialog naming the pending host or its alias: fine.
        assertFalse(NetworkGuard.dialogHostMismatch("SMB login",
                "Please enter login for 192.168.1.1",
                "192.168.1.1", null));
        assertFalse(NetworkGuard.dialogHostMismatch("SMB login",
                "smb://192.168.1.1/share", "router", "192.168.1.1"));
        // No host named: no evidence; expiry/single-use decide.
        assertFalse(NetworkGuard.dialogHostMismatch("SMB login",
                "Please enter your username and password",
                "192.168.1.1", null));
    }

    @Test public void pendingLoginWindow() {
        assertTrue(NetworkGuard.pendingLoginUsable(
                1000, 2000, 20_000, 3, 3, false));
        assertFalse("expired", NetworkGuard.pendingLoginUsable(
                1000, 1000 + 20_001, 20_000, 3, 3, false));
        assertFalse("stale generation", NetworkGuard.pendingLoginUsable(
                1000, 2000, 20_000, 3, 4, false));
        assertFalse("already answered", NetworkGuard.pendingLoginUsable(
                1000, 2000, 20_000, 3, 3, true));
        assertFalse("never armed", NetworkGuard.pendingLoginUsable(
                0, 2000, 20_000, 3, 3, false));
    }

    @Test public void provenLogonOnly() {
        assertTrue(NetworkGuard.isProvenLogonFailure(
                "SMBApiException: STATUS_LOGON_FAILURE (0xc000006d)"));
        assertTrue(NetworkGuard.isProvenLogonFailure("0xC000006A"));
        assertFalse(NetworkGuard.isProvenLogonFailure(
                "TransportException: Connection reset"));
        assertFalse(NetworkGuard.isProvenLogonFailure(null));
    }

    @Test public void decodeSmbPathKeepsDotEncoded() {
        assertEquals("smb://h/share/%2e%2e/secret",
                SmbClient.decodeSmbPath("smb://h/share/%2e%2e/secret"));
        assertEquals("smb://h/share/Movie One.mkv",
                SmbClient.decodeSmbPath("smb://h/share/Movie%20One.mkv"));
    }

    @Test public void deleteContainmentParity() {
        MediaItem inside = new MediaItem("x.mkv",
                "smb://h/share/folder/x.mkv", false, true, 0);
        MediaItem escape = new MediaItem("secret",
                "smb://h/share/folder/%2e%2e/secret", false, true, 0);
        MediaItem sibling = new MediaItem("x.mkv",
                "smb://h/share2/x.mkv", false, true, 0);
        assertTrue(FileDeleter.isInsideFolder(inside, "smb://h/share/folder/"));
        assertFalse(FileDeleter.isInsideFolder(escape, "smb://h/share/folder/"));
        assertFalse(FileDeleter.isInsideFolder(sibling, "smb://h/share/"));
    }
}
