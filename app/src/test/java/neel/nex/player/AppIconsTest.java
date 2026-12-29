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

    @Test public void updateMigrationHealWiring() throws Exception {
        // Pre-7.0.0 theme could disable .LauncherDefault and
        // enable the deleted Shuriken/Cloud alias: no launcher
        // entry after updating, reconcile unreachable. The
        // MY_PACKAGE_REPLACED receiver must heal it without a
        // launch, and stay unexported (protected broadcast).
        String manifest = readManifest();
        assertTrue(manifest.contains(".IconReconcileReceiver"));
        assertTrue(manifest.contains(
                "android.intent.action.MY_PACKAGE_REPLACED"));
        int at = manifest.indexOf(".IconReconcileReceiver");
        assertTrue(manifest.substring(at, at + 120)
                .contains("android:exported=\"false\""));
        String receiver = read("IconReconcileReceiver.java");
        assertTrue(receiver.contains("ACTION_MY_PACKAGE_REPLACED"));
        assertTrue(receiver.contains("AppIcons.reconcile(context)"));
        // Startup reconcile stays as the second heal path.
        assertTrue(read("NexPlayerApp.java")
                .contains("AppIcons.reconcile(this)"));
    }

    @Test public void aliasManifestContractAndMissingFallback()
            throws Exception {
        // Enabled state is part of the contract, not just the
        // names: disabling LauncherDefault or deleting an alias
        // in the manifest can leave an updated install (whose
        // persisted component state had a non-Stock alias on and
        // Default off) with no launcher entry.
        String manifest = readManifest();
        String[][] aliases = {
                {".LauncherDefault", "true", "@mipmap/ic_launcher\""},
                {".LauncherSimpleLight", "false",
                        "@mipmap/ic_launcher_simple_light\""},
                {".LauncherSimpleDark", "false",
                        "@mipmap/ic_launcher_simple_dark\""},
                {".LauncherAuroraLight", "false",
                        "@mipmap/ic_launcher_aurora_light\""},
                {".LauncherAuroraDark", "false",
                        "@mipmap/ic_launcher_aurora_dark\""},
                {".LauncherNexRemote", "false",
                        "@mipmap/ic_launcher_nexremote\""}};
        for (String[] alias : aliases) {
            String block = aliasBlock(manifest, alias[0]);
            assertTrue(alias[0], block.contains(
                    "android:enabled=\"" + alias[1] + "\""));
            assertTrue(alias[0], block.contains(alias[2]));
            assertTrue(alias[0], block.contains(
                    "android:targetActivity=\".MainActivity\""));
            assertTrue(alias[0],
                    block.contains("android:exported=\"true\""));
            assertTrue(alias[0], block.contains("android:roundIcon="));
            assertTrue(alias[0],
                    block.contains("android.intent.action.MAIN"));
            assertTrue(alias[0],
                    block.contains("android.intent.category.LAUNCHER"));
        }
        // Missing-alias tolerance: reconcile must not abort on a
        // deleted alias, and setAlias falls back to
        // LauncherDefault instead of leaving no launcher entry.
        String icons = read("AppIcons.java");
        assertTrue(icons.contains("fall back to LauncherDefault"));
        assertTrue(icons.contains("componentExists(pm, c, desired)"));
        // Reconcile runs at app start, before LibVLC prewarm.
        String app = read("NexPlayerApp.java");
        assertTrue(app.indexOf("AppIcons.reconcile(this)")
                < app.indexOf("SharedLibVlc.prewarmAsync(this)"));
    }

    private static String aliasBlock(String manifest, String name) {
        int start = manifest.indexOf("android:name=\"" + name + "\"");
        assertTrue(name + " alias present", start >= 0);
        int end = manifest.indexOf("</activity-alias>", start);
        assertTrue(name + " alias closed", end > start);
        return manifest.substring(start, end);
    }

    private static String readManifest() throws Exception {
        File f = new File("app/src/main/AndroidManifest.xml");
        if (!f.isFile()) f = new File("src/main/AndroidManifest.xml");
        return new String(Files.readAllBytes(f.toPath()),
                StandardCharsets.UTF_8);
    }

    private static String read(String name) throws Exception {
        File f = new File("app/src/main/java/neel/nex/player/" + name);
        if (!f.isFile()) f = new File("src/main/java/neel/nex/player/" + name);
        return new String(Files.readAllBytes(f.toPath()),
                StandardCharsets.UTF_8);
    }
}
