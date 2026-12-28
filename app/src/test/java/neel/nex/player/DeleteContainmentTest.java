package neel.nex.player;
import static org.junit.Assert.*;
import org.junit.Test;
/** D1: delete containment is normalized; dot segments refused. */
public class DeleteContainmentTest {
    private static MediaItem smb(String uri) {
        return new MediaItem("x", uri, true, true, 0);
    }
    @Test public void encodedDotDotNotInsideShare() {
        assertFalse(FileDeleter.isInsideFolder(
                smb("smb://host/share/%2e%2e/"), "smb://host/share/"));
        assertFalse(FileDeleter.isInsideFolder(
                smb("smb://host/share/%2e%2e/other/"), "smb://host/share/"));
        assertFalse(FileDeleter.isInsideFolder(
                smb("smb://host/share/../other/"), "smb://host/share/"));
        assertFalse(FileDeleter.isInsideFolder(
                smb("smb://host/share/.%2e/other"), "smb://host/share/"));
        assertFalse(FileDeleter.isInsideFolder(
                smb("smb://host/share2/x"), "smb://host/share/"));
        assertFalse(FileDeleter.isInsideFolder(
                smb("smb://host/share/"), "smb://host/share/"));
    }
    @Test public void normalChildInside() {
        assertTrue(FileDeleter.isInsideFolder(
                smb("smb://host/share/Movies/"), "smb://host/share/"));
        assertTrue(FileDeleter.isInsideFolder(
                smb("smb://HOST/SHARE/a..b.mkv"), "smb://host/share/"));
        assertTrue(FileDeleter.isInsideFolder(
                smb("smb://host/share/..hidden"), "smb://host/share/"));
    }
    @Test public void dotSegmentDetection() {
        assertTrue(FileOps.hasDotSegment("smb://h/s/%2E%2E/x"));
        assertTrue(FileOps.hasDotSegment("smb://h/s/./x"));
        assertTrue(FileOps.hasDotSegment("smb://h/s/a%2fb"));
        assertFalse(FileOps.hasDotSegment("smb://h/s/a..b"));
        assertFalse(FileOps.hasDotSegment("/storage/a%20b.mkv"));
    }
    @Test public void listingRejectsEscape() {
        assertFalse(VlcSmb.subItemAllowed(
                "smb://192.168.1.41/share/", "smb://192.168.1.41/share/%2e%2e/"));
        assertFalse(VlcSmb.subItemAllowed(
                "smb://192.168.1.41/share/", "smb://192.168.1.41/other/x.mkv"));
        assertTrue(VlcSmb.subItemAllowed(
                "smb://192.168.1.41/share/", "smb://192.168.1.41/share/x.mkv"));
        // Server-root share enumeration still works.
        assertTrue(VlcSmb.subItemAllowed(
                "smb://192.168.1.41/", "smb://192.168.1.41/share/"));
    }
}
