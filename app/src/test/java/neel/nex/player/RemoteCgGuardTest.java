package neel.nex.player;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/** CJ guard: only list Power removed from 8.2.7. */
public class RemoteCgGuardTest {
    private static String read(String rel) throws Exception {
        String[] c = {rel, "app/" + rel, "../app/" + rel};
        for (String p : c) {
            File f = new File(p);
            if (f.isFile()) return new String(
                    Files.readAllBytes(f.toPath()),
                    StandardCharsets.UTF_8);
        }
        fail("cannot locate " + rel);
        return "";
    }

    @Test public void listPowerRemovedRowOpensPad()
            throws Exception {
        String l = read("src/main/java/neel/nex/player/"
                + "RemoteListChunk.java");
        assertTrue(l.contains("host.openRemote(tv)"));
        assertFalse(l.contains("powerTv"));
        String a = read("src/main/java/neel/nex/player/"
                + "RemoteActivity.java");
        assertFalse(a.contains("powerTv"));
        String x = read("src/main/res/layout/item_remote_tv.xml");
        assertFalse(x.contains("remoteTvPower"));
        assertTrue(x.contains("remoteTvChevron"));
    }

    @Test public void version213() throws Exception {
        String g = read("build.gradle");
        assertTrue(g.contains("versionCode 230"));
        assertTrue(g.contains("'8.2.30'"));
    }
}
