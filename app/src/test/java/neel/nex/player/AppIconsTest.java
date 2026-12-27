package neel.nex.player;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/** User app-icon picker guards: five choices, Stock default,
 *  borderless previews, Apply restarts, in-app uses follow. */
public class AppIconsTest {
    @Test public void choicesNormalizeToStock() {
        assertEquals(AppIcons.STOCK, AppIcons.normalize(null));
        assertEquals(AppIcons.STOCK, AppIcons.normalize(""));
        assertEquals(AppIcons.STOCK, AppIcons.normalize("shuriken"));
        assertEquals(AppIcons.SIMPLE_LIGHT,
                AppIcons.normalize(" SIMPLE_LIGHT "));
        assertEquals(".LauncherDefault", AppIcons.componentFor("stock"));
        assertEquals(".LauncherSimpleDark",
                AppIcons.componentFor(AppIcons.SIMPLE_DARK));
        assertEquals(".LauncherAuroraDark",
                AppIcons.componentFor(AppIcons.AURORA_DARK));
        assertEquals(5, AppIcons.VALUES.length);
    }

    @Test public void pickerAndInAppWiring() throws Exception {
        String settings = read("SettingsActivity.java");
        assertTrue(settings.contains("R.id.rowIcons"));
        assertTrue(settings.contains("IconsActivity.class"));
        String picker = read("IconsActivity.java");
        assertTrue(picker.contains("AppIcons.show(preview, selected)"));
        assertTrue(picker.contains("applyAndRestart"));
        String icons = read("AppIcons.java");
        assertTrue(icons.contains("setClipToOutline(true)"));
        assertTrue(icons.contains("makeRestartActivityTask"));
        assertTrue(icons.contains("COMPONENT_ENABLED_STATE_ENABLED"));
        // In-app mark is always circle-cropped (Home/Welcome/
        // About/Cast); only the picker keeps the rounded square.
        assertTrue(icons.contains("outline.setOval("));
        assertTrue(read("HomeActivity.java")
                .contains("AppIcons.showCurrentRound("));
        assertTrue(read("WelcomeActivity.java")
                .contains("AppIcons.showCurrentRound("));
        assertTrue(read("AboutActivity.java")
                .contains("AppIcons.showCurrentRound("));
        assertTrue(read("CastPlaybackService.java")
                .contains("AppIcons.currentRoundBitmap(this)"));
    }

    private static String read(String name) throws Exception {
        File f = new File("app/src/main/java/neel/nex/player/" + name);
        if (!f.isFile()) f = new File("src/main/java/neel/nex/player/" + name);
        return new String(Files.readAllBytes(f.toPath()),
                StandardCharsets.UTF_8);
    }
}
