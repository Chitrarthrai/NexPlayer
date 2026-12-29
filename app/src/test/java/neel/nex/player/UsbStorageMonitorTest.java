package neel.nex.player;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.os.Environment;

import org.junit.Test;

/** Generic USB/OTG detection helpers: volume-root derivation
 *  from app-specific external dirs (the source that names every
 *  mounted volume even when /storage cannot be listed) and the
 *  mounted-state gate. */
public class UsbStorageMonitorTest {

    @Test public void volumeRootFromAppDir() {
        assertEquals("/storage/1234-ABCD", UsbStorageMonitor.volumeRootOf(
                "/storage/1234-ABCD/Android/data/neel.nex.player/files"));
        assertEquals("/mnt/media_rw/1234-ABCD",
                UsbStorageMonitor.volumeRootOf(
                        "/mnt/media_rw/1234-ABCD/Android/data/x/files"));
    }

    @Test public void volumeRootRejectsNonAppDirs() {
        assertNull(UsbStorageMonitor.volumeRootOf(null));
        assertNull(UsbStorageMonitor.volumeRootOf("/storage/1234-ABCD"));
        assertNull(UsbStorageMonitor.volumeRootOf("/Android/data/x/files"));
        assertNull(UsbStorageMonitor.volumeRootOf(""));
    }

    @Test public void mountedStates() {
        assertTrue(UsbStorageMonitor.isMountedState(
                Environment.MEDIA_MOUNTED));
        assertTrue(UsbStorageMonitor.isMountedState(
                Environment.MEDIA_MOUNTED_READ_ONLY));
        assertFalse(UsbStorageMonitor.isMountedState(
                Environment.MEDIA_UNMOUNTED));
        assertFalse(UsbStorageMonitor.isMountedState(null));
    }
}
