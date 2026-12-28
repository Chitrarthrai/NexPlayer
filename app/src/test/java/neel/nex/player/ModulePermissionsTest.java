package neel.nex.player;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Collections;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.Test;

public class ModulePermissionsTest {
    @Test public void plainWordsAndUnknownNamesKept() {
        String s = ModulePermissions.describe(Arrays.asList("player-events", "made-up"));
        assertTrue(s.contains("See which videos you play"));
        assertFalse(s.contains("player-events"));
        assertTrue(s.contains("• made-up"));
        assertEquals("This module asks for no special access.",
                ModulePermissions.describe(Collections.<String>emptyList()));
    }

    /** Every permission an official module declares has plain words. */
    @Test public void everyOfficialPermissionIsExplained() throws Exception {
        int seen = 0;
        for (File f : new File("../tools").listFiles((d, n) -> n.startsWith("pack-") && n.endsWith(".sh"))) {
            Matcher m = Pattern.compile("\"permissions\": \\[([^\\]]*)\\]")
                    .matcher(new String(Files.readAllBytes(f.toPath())));
            while (m.find()) for (String p : m.group(1).replace("\"", "").split(",")) {
                p = p.trim();
                if (p.isEmpty()) continue;
                seen++;
                assertFalse(f.getName() + ": " + p, p.equals(ModulePermissions.label(p)));
            }
        }
        assertTrue(seen > 10);
    }
}
