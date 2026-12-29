package neel.nex.player;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/** Guards B + C (7.7.0 alphabet ideas):
 *  B — Skip setup dialog buttons ("Stay here" / "Go to Home")
 *      touched with no gap: the shared NexDialogButton style
 *      must keep comfortable padding + a 48dp tap target, in
 *      theme colours (?attr selectors), never stock.
 *  C — Remote swipe haptic was CLOCK_TICK (weakest, dropped
 *      by some OEMs) while tap was VIRTUAL_KEY: every swipe
 *      path must use VIRTUAL_KEY, with no flag that ignores
 *      the system haptic setting. */
public class SkipDialogSwipeHapticGuardTest {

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

    /** The XML block of one named style, start tag to </style>. */
    private static String styleBlock(String xml, String name) {
        int start = xml.indexOf("name=\"" + name + "\"");
        assertTrue("style " + name + " exists", start >= 0);
        int end = xml.indexOf("</style>", start);
        assertTrue(end > start);
        return xml.substring(start, end);
    }

    // ---- B: Skip setup dialog buttons ------------------------

    @Test public void dialogButtonsHaveGapPaddingAndTapTarget()
            throws Exception {
        String themes = read("src/main/res/values/themes.xml");
        String btn = styleBlock(themes, "NexDialogButton");
        // 16dp each side = 32dp text gap between neighbours,
        // 48dp minimum height = comfortable tap target.
        assertTrue(btn.contains(
                "<item name=\"android:paddingStart\">16dp</item>"));
        assertTrue(btn.contains(
                "<item name=\"android:paddingEnd\">16dp</item>"));
        assertTrue(btn.contains(
                "<item name=\"android:minHeight\">48dp</item>"));
        // Theme colours, not stock blue/white: positive label
        // is the nexAccentInk selector, quiet is nexText, and
        // the dialog surface behind them is nexCard.
        assertTrue(btn.contains("@color/btn_text_accent_ink"));
        String quiet = styleBlock(themes, "NexDialogButton.Quiet");
        assertTrue(quiet.contains("@color/btn_text_primary"));
        assertTrue(read("src/main/res/color/"
                + "btn_text_accent_ink.xml")
                .contains("?attr/nexAccentInk"));
        assertTrue(read("src/main/res/color/btn_text_primary.xml")
                .contains("?attr/nexText"));
        assertTrue(read("src/main/res/drawable/dialog_bg.xml")
                .contains("?attr/nexCard"));
        // The Skip setup dialog actually rides this style via
        // the app dialog overlay (positive + negative slots).
        String overlay = styleBlock(themes,
                "ThemeOverlay.NexPlayer.Dialog");
        assertTrue(overlay.contains(
                "buttonBarPositiveButtonStyle\">"
                        + "@style/NexDialogButton<"));
        assertTrue(overlay.contains(
                "buttonBarNegativeButtonStyle\">"
                        + "@style/NexDialogButton.Quiet<"));
    }

    @Test public void skipSetupDialogBehaviourUnchanged()
            throws Exception {
        String perm = main("PermissionsActivity.java");
        assertTrue(perm.contains("R.string.perm_skip_title"));
        assertTrue(perm.contains("R.string.perm_skip_msg"));
        assertTrue(perm.contains("R.string.perm_skip_stay"));
        assertTrue(perm.contains("R.string.perm_skip_go_home"));
        assertTrue(perm.contains("finishSetup()"));
    }

    // ---- C: swipe haptic = tap haptic ------------------------

    @Test public void swipeHapticIsVirtualKeyLikeTap()
            throws Exception {
        String pad = main("RemoteTouchpadView.java");
        // No weak tick left anywhere on the swipe pad.
        assertFalse(pad.contains(
                "HapticFeedbackConstants.CLOCK_TICK"));
        // The one funnel every swipe path uses (one-finger,
        // two-finger, direction change, held repeat) buzzes
        // with the same type as the tap paths in this file.
        int start = pad.indexOf("private void dispatchStroke");
        assertTrue(start >= 0);
        String dispatch = pad.substring(start,
                pad.indexOf("\n    }", start));
        assertTrue(dispatch.contains("performHapticFeedback"));
        assertTrue(dispatch.contains(
                "HapticFeedbackConstants.VIRTUAL_KEY"));
        // Haptic only for an accepted stroke, as before.
        assertTrue(dispatch.contains(
                "if (fire(keyCode, RemoteUiChunk.DIR_SHORT))"));
    }

    @Test public void hapticsRespectSystemSetting()
            throws Exception {
        // performHapticFeedback without an ignore flag honours
        // the system (and view) haptic setting; none of the
        // remote input paths may bypass it.
        for (String name : new String[]{"RemoteTouchpadView.java",
                "RemoteDpadView.java", "RemotePadChunk.java"}) {
            String src = main(name);
            assertFalse(name, src.contains(
                    "FLAG_IGNORE_GLOBAL_SETTING"));
            assertFalse(name, src.contains(
                    "FLAG_IGNORE_VIEW_SETTING"));
        }
    }
}
