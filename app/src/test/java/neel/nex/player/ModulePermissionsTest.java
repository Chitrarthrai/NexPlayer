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
        String s = ModulePermissions.lines(Arrays.asList("player-events", "made-up"));
        assertTrue(s.contains("See which videos you play"));
        assertFalse(s.contains("player-events"));
        assertTrue(s.contains("• made-up"));
        assertEquals("", ModulePermissions.lines(Collections.<String>emptyList()));
    }

    /** 7.6: the lock and the backup are for official modules only. */
    @Test public void lockAndBackupAreSensitive() {
        assertTrue(neel.nex.player.modules.host.NxPackage.SENSITIVE_PERMISSIONS
                .containsAll(Arrays.asList(ProfileLock.PERMISSION, AppBackup.PERMISSION)));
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
                assertTrue(f.getName() + " would be refused: " + p, neel.nex.player.modules.host
                        .NxPackage.KNOWN_PERMISSIONS.contains(p));
            }
        }
        assertTrue(seen > 10);
    }
}
