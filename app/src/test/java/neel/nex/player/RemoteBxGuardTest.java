package neel.nex.player;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Guard BX (my half): notification/widget RemoteViews
 *  layouts use only supported view tags. BQ's <Space> in
 *  the compact layout made SystemUI silently drop the
 *  whole Android 13+ custom notification (permission was
 *  granted; 11 used MediaStyle so it showed there). */
public class RemoteBxGuardTest {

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

    // RemoteViews supported layouts/widgets (pre-31 subset;
    // API31 CheckBox/Radio/Switch intentionally excluded so
    // layouts stay inflatable on Android 11 too).
    private static final Set<String> ALLOWED = new HashSet<>(
            Arrays.asList("FrameLayout", "LinearLayout",
                    "RelativeLayout", "GridLayout",
                    "ViewFlipper", "ViewStub", "TextView",
                    "ImageView", "ImageButton", "Button",
                    "Chronometer", "ProgressBar", "TextClock",
                    "AnalogClock"));

    private static void whitelist(String rel) throws Exception {
        String xml = read(rel)
                .replaceAll("(?s)<!--.*?-->", "");
        Matcher m = Pattern.compile("<([A-Za-z][\\w.]*)")
                .matcher(xml);
        while (m.find()) {
            String tag = m.group(1);
            assertTrue(rel + " unsupported RemoteViews tag <"
                    + tag + ">", ALLOWED.contains(tag));
        }
    }

    @Test public void remoteViewsLayoutsWhitelisted()
            throws Exception {
        String l = "src/main/res/layout/";
        whitelist(l + "remote_notification_compact.xml");
        whitelist(l + "remote_notification_big.xml");
        for (String w : new String[]{"charcoal", "coral",
                "lavender", "ocean", "sage", "warm_arcs",
                "warm_blob", "warm_dots"}) {
            whitelist(l + "widget_nexremote_" + w
                    + "_compact.xml");
        }
    }

    @Test public void leaseArmedOnlyNoParked90()
            throws Exception {
        String core = read("src/main/java/neel/nex/player/"
                + "RemoteControlCore.java");
        assertFalse(core.contains("PARKED"));
        assertTrue(core.contains("PAD_SESSION_HELD"));
    }

    @Test public void version202() throws Exception {
        String gradle = read("build.gradle");
        assertTrue(gradle.contains("versionCode 223"));
        assertTrue(gradle.contains("'8.2.23'"));
    }
}
