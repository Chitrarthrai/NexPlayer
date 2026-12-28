package neel.nex.player;
import static org.junit.Assert.*;
import org.junit.Test;
/** D2/D11: temp-rename transfer guards (static source checks +
 *  pure helper). No device/build in this audit round. */
public class TempRenameTransferTest {
    @Test public void tempIsSibling() {
        assertEquals("/storage/Movies/.nex-copy-u.tmp",
                FileCopier.tempSiblingUri("/storage/Movies/a.mkv", "u"));
        assertEquals("smb://nas/share/.nex-copy-u.tmp",
                FileCopier.tempSiblingUri("smb://nas/share/a.mkv", "u"));
    }
    @Test public void transferNeverTruncatesDestination() throws Exception {
        String t = NetworkRowsGuardTest.src("FileCopierTransferChunk.java");
        assertTrue(t.contains("createTempSibling"));
        assertTrue(t.contains("verifyTransfer"));
        assertTrue(t.contains("renameTempToDest"));
        assertTrue(t.contains("NOFOLLOW_LINKS"));
        assertTrue(t.contains("createNewFile()"));
        // The old parallel truncate-first block is gone.
        assertFalse(t.contains("Create/truncate the destination first"));
        // Callers must not delete the destination on failure:
        // with overwrite it is the pre-existing file (D2).
        assertFalse(NetworkRowsGuardTest.src("FileCopierBatchChunk.java")
                .contains("deletePartial(activity, smb, finalDestUri"));
        assertFalse(NetworkRowsGuardTest.src("FileCopierRunChunk.java")
                .contains("deletePartial(activity, smb, destFileUri"));
    }
    @Test public void moveManifestRecheckedBeforeDelete() throws Exception {
        String c = NetworkRowsGuardTest.src("FileCopier.java");
        assertTrue(c.contains("recordMoveManifest"));
        assertTrue(c.contains("originalChanged(item, srcCreds, smb)"));
        assertTrue(NetworkRowsGuardTest.src("SelectionTransferChunk.java")
                .contains("FileCopier.originalChanged"));
        assertTrue(NetworkRowsGuardTest.src("FileCopierBatchChunk.java")
                .contains("if (isMove) FileCopier.recordMoveManifest(item, p.size, 0, p.tree)"));
    }
}
