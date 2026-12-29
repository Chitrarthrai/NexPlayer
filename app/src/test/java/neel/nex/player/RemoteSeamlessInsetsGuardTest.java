package neel.nex.player;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import org.junit.Test;

/**
 * J/K seamless-edge guards (7.7.1): the arithmetic behind
 * (J) the device sheet extending to the bottom edge with
 * the nav inset as inside padding and the navigation pill
 * never shifting when bars hide/show, and (K) the Apps
 * overlay extending past the padded root to the physical
 * screen edges. Pure functions only — the window/insets
 * wiring itself is device-verified.
 */
public class RemoteSeamlessInsetsGuardTest {

    // J: sheet padding = base + inset, never negative inset.
    @Test public void sheetPaddingAddsInsetInside() {
        assertEquals(48, RemotePadChunk.sheetPadding(24, 24));
        assertEquals(24, RemotePadChunk.sheetPadding(24, 0));
        assertEquals(24, RemotePadChunk.sheetPadding(24, -10));
        assertEquals(0, RemotePadChunk.sheetPadding(0, 0));
    }

    // J: pill rests above the taller of nav bar / keyboard;
    // hiding the bars cannot change the nav value fed in
    // (BottomNav reads it ignoring visibility), so the pill
    // position is identical bars-shown and bars-hidden.
    @Test public void pillBottomPaddingStable() {
        assertEquals(30, BottomNav.pillBottomPadding(6, 24, 0));
        assertEquals(306, BottomNav.pillBottomPadding(6, 24, 300));
        assertEquals(6, BottomNav.pillBottomPadding(6, 0, 0));
        assertEquals(30, BottomNav.pillBottomPadding(6, 24, 10));
    }

    private static String read(String rel) throws Exception {
        for (String c : new String[]{rel, "app/" + rel,
                "../app/" + rel}) {
            File f = new File(c);
            if (f.isFile()) return new String(
                    Files.readAllBytes(f.toPath()),
                    StandardCharsets.UTF_8);
        }
        fail("cannot locate " + rel);
        return "";
    }

    // W (7.7.8): status bar part of the UI — window draws
    // into the cutout (always/shortEdges), transparent bars
    // with no contrast scrim, root top padding = larger of
    // status/cutout, Apps panel never hides the bars (that
    // letterboxed the notch black, screenshot 1366), blur
    // fitXY aligned (no crop-zoom) and no white wash.
    @Test public void wSeamlessStatusAndNotch() throws Exception {
        String nav = read(
                "src/main/java/neel/nex/player/BottomNav.java");
        assertTrue(nav.contains(
                "LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS"));
        assertTrue(nav.contains(
                "LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES"));
        assertTrue(nav.contains("setStatusBarContrastEnforced(false)"));
        assertTrue(nav.contains("Math.max(cutout.top, bars.top)"));
        String apps = read(
                "src/main/java/neel/nex/player/RemoteAppsChunk.java");
        // X supersedes W's keep-bars: status bar hides
        // while the panel is open (1368), nav/gesture
        // stays, background is opaque theme nexBg.
        assertTrue(apps.contains("setStatusBarHidden(true)"));
        assertTrue(apps.contains("setStatusBarHidden(false)"));
        assertTrue(apps.contains(
                "ctl.hide(WindowInsetsCompat.Type.statusBars())"));
        assertFalse(apps.contains(
                "Type.navigationBars())"));
        assertTrue(apps.contains("overlay.setBackgroundColor(bg)"));
        assertTrue(nav.contains("window.setBackgroundDrawable"));
        // 7.8.4: flat solid backdrop, blur removed entirely.
        assertFalse(apps.contains("captureSnapshot"));
        assertFalse(apps.contains("remoteAppsBlur"));
        String layout = read("src/main/res/layout/activity_remote.xml");
        assertTrue(layout.contains("remoteAppsBackdrop"));
        assertFalse(layout.contains("remoteAppsBlur"));
        assertTrue(layout.contains("?attr/nexBg"));
    }

    // K: overlay extension per side = larger of bar/cutout.
    @Test public void edgeExtensionCoversBarsAndCutout() {
        assertEquals(80, RemoteAppsChunk.edgeExtension(80, 0));
        assertEquals(90, RemoteAppsChunk.edgeExtension(80, 90));
        assertEquals(0, RemoteAppsChunk.edgeExtension(0, 0));
        assertEquals(0, RemoteAppsChunk.edgeExtension(-5, -1));
    }
}
