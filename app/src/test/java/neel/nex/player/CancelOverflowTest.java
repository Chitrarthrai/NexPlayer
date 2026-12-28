package neel.nex.player;
import static org.junit.Assert.*;
import org.junit.Test;
/** D12: saturating size arithmetic; bounded parallel cancel. */
public class CancelOverflowTest {
    @Test public void saturatingAddNeverWraps() {
        assertEquals(3, FolderTree.saturatingAdd(1, 2));
        assertEquals(Long.MAX_VALUE,
                FolderTree.saturatingAdd(Long.MAX_VALUE - 1, 100));
        assertEquals(Long.MAX_VALUE, FolderTree.saturatingAdd(5, -1));
    }
    @Test public void parallelAwaitIsBounded() throws Exception {
        String t = NetworkRowsGuardTest.src("FileCopierTransferChunk.java");
        assertFalse(t.contains("awaitTermination(Long.MAX_VALUE"));
        assertTrue(t.contains("closeChunkIOs(srcIOs);\n                    closeChunkIOs(dstIOs);"));
    }
}
