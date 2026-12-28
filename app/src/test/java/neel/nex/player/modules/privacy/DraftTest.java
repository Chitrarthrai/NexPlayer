package neel.nex.player.modules.privacy;

import static org.junit.Assert.*;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;

import neel.nex.player.modules.host.ModuleHost;

public class DraftTest {
    @Test public void presets() {
        assertNotNull(Draft.kids().toProfile().onlyFolders);
        assertFalse(Draft.kids().network);
        assertNull(Draft.guest().toProfile().onlyFolders);
    }

    /** Switching the choice keeps both lists apart, and only the chosen
     *  one is saved. */
    @Test public void switchingTheChoice() {
        Draft d = Draft.kids();
        d.add("/storage/emulated/0/Cartoons");
        d.add("/storage/emulated/0/Cartoons");
        assertEquals(1, d.only.size());
        d.onlyChosen = false;
        assertTrue(d.toProfile().hiddenFolders.isEmpty());
        assertNull(d.toProfile().onlyFolders);
    }

    @Test public void newIdsDontCollide() {
        ModuleHost.Profile p = new ModuleHost.Profile("profile-1", "A", null, null, false);
        assertEquals("profile-2", Draft.blank(Collections.singletonList(p)).id);
    }

    @Test public void summaries() {
        assertEquals("Only Cartoons and Songs. No network.", Draft.summary(new ModuleHost.Profile(
                "k", "K", Arrays.asList("/s/Cartoons", "/s/Songs/"), null, false)));
        assertEquals("All folders. Network on.", Draft.summary(
                new ModuleHost.Profile("g", "G", null, null, true)));
        assertEquals("Everything except A, B and 2 more. No network.", Draft.summary(
                new ModuleHost.Profile("g", "G", null, Arrays.asList("/A", "/B", "/C", "/D"), false)));
    }
}
