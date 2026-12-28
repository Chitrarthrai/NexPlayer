package neel.nex.player;
import static org.junit.Assert.*;
import org.junit.Test;
import java.util.Arrays;
/** D4: refcounted in-flight registry + same-destination refusal. */
public class TransferRegistryTest {
    @Test public void refcountKeepsProtection() {
        String u = "/storage/Movies/a.mkv";
        TransferService.registerInFlight(u);
        TransferService.registerInFlight(u);
        TransferService.unregisterInFlight(u);
        assertTrue(TransferService.isInFlight(u));
        TransferService.unregisterInFlight(u);
        assertFalse(TransferService.isInFlight(u));
    }
    @Test public void tryRegisterRefusesOverlap() {
        String dir = "/storage/Movies";
        assertTrue(TransferService.tryRegisterInFlight(dir));
        try {
            assertFalse(TransferService.tryRegisterInFlight(dir + "/a.mkv"));
            assertFalse(TransferService.tryRegisterInFlight("/storage"));
            assertTrue(TransferService.tryRegisterInFlight("/storage/Other/b.mkv"));
            TransferService.unregisterInFlight("/storage/Other/b.mkv");
        } finally {
            TransferService.unregisterInFlight(dir);
        }
        assertFalse(TransferService.isInFlight(dir));
    }
    @Test public void noDeadPartialDelete() throws Exception {
        // Temp-rename transfers clean their own temp; the old
        // destination-deleting helper has no caller and is gone.
        String t = NetworkRowsGuardTest.src("FileCopierTransferChunk.java");
        assertFalse(t.contains("void deletePartial"));
    }
}
