package neel.nex.player;

import static org.junit.Assert.*;

import org.junit.After;
import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

public class ProfileRulesTest {
    private static final String R = "/storage/emulated/0";

    private static ProfileRules only(String... f) {
        return new ProfileRules("kids", "Kids", Arrays.asList(f), null, false);
    }
    private static ProfileRules except(boolean net, String... f) {
        return new ProfileRules("guest", "Guest", null, Arrays.asList(f), net);
    }

    @After public void reset() { ProfileLock.setActiveForTest(null); }

    @Test public void onlyChosenFolders() {
        ProfileRules r = only(R + "/Cartoons");
        assertTrue(r.allowsFile(R + "/Cartoons/a.mkv"));
        assertTrue(r.allowsFile(R + "/Cartoons/S1/a.mkv"));
        assertFalse(r.allowsFile(R + "/Cartoons2/a.mkv"));
        assertFalse(r.allowsFile(R + "/a.mkv"));
        assertFalse(r.allowsFile("smb://pc/Cartoons/a.mkv"));
    }

    @Test public void wayToAChosenFolderIsShownButNothingElse() {
        ProfileRules r = only(R + "/Movies/Kids");
        assertTrue(r.showsFolder(R));
        assertTrue(r.showsFolder(R + "/Movies"));
        assertFalse(r.showsFolder(R + "/Movies/Other"));
        assertFalse(r.allowsFile(R + "/Movies/x.mkv"));
    }

    @Test public void otherSpellingsOfThePathDontHelp() {
        ProfileRules g = except(false, R + "/Private");
        for (String p : new String[]{R + "/Private/x.mkv", R + "/private/x.mkv",
                "/sdcard/Private/x.mkv", "/storage/self/primary/PRIVATE/x.mkv",
                "file://" + R + "/Private/x.mkv", R + "//Private/./x.mkv",
                R + "/Movies/../Private/x.mkv", "Private/x.mkv", "", null})
            assertFalse("" + p, g.allowsFile(p));
        assertTrue(g.allowsFile(R + "/Privateer/x.mkv"));
    }

    @Test public void networkIsOneSwitchAndContentUrisNever() {
        assertFalse(except(false).allowsFile("smb://pc/a.mkv"));
        assertTrue(except(true).allowsFile("smb://user:pw@pc/a.mkv"));
        assertTrue(except(true).allowsFile("http://192.168.1.2/a.mkv"));
        assertFalse(except(true).allowsFile("content://media/1"));
    }

    @Test public void filterDropsApksAndHiddenRows() {
        List<MediaItem> in = Arrays.asList(
                new MediaItem("a.mkv", R + "/a.mkv", false, false, 0),
                new MediaItem("a.apk", R + "/a.apk", false, false, 0),
                new MediaItem("Private", R + "/Private", true, false, 0));
        List<MediaItem> out = except(false, R + "/Private").filter(in);
        assertEquals(1, out.size());
        assertEquals("a.mkv", out.get(0).name);
        assertSame("no profile: untouched", in, ProfileLock.filter(in));
    }

    @Test public void savedAndReadBack() {
        List<ProfileRules> l = ProfileRules.listFromJson(ProfileRules.listToJson(
                Arrays.asList(only(R + "/A"), except(true, R + "/B"))));
        assertEquals(2, l.size());
        assertEquals(Collections.singletonList(R + "/A"), l.get(0).only);
        assertNull(l.get(1).only);
        assertTrue(l.get(1).network);
    }

    /** A damaged "only" list must not turn into "everything". */
    @Test public void damagedRulesNeverOpenUp() {
        assertTrue(ProfileRules.listFromJson(
                "[{\"id\":\"kids\",\"name\":\"K\",\"only\":5}]").isEmpty());
        assertTrue(ProfileRules.listFromJson("not json").isEmpty());
        ProfileRules none = new ProfileRules("x", "X", Collections.emptyList(), null, false);
        assertFalse(none.allowsFile(R + "/a.mkv"));
        assertFalse(none.showsFolder(R));
    }

    @Test public void problemsAreNamed() {
        assertNull(ProfileRules.problem("kids", "Kids", Arrays.asList(R + "/A"), null));
        assertNotNull(ProfileRules.problem("kids", " ", null, null));
        assertNotNull(ProfileRules.problem("kids", "Kids", Collections.emptyList(), null));
        assertNotNull(ProfileRules.problem("kids", "Kids", Arrays.asList("smb://pc/a"), null));
        assertNotNull(ProfileRules.problem("../x", "Kids", null, null));
    }

    @Test public void playerAndVaultWhileRunning() {
        assertTrue(ProfileLock.allowsPlayer("content://x", true));
        ProfileLock.setActiveForTest(except(true));
        assertTrue(ProfileLock.allowsPlayer(R + "/a.mkv", false));
        assertFalse(ProfileLock.allowsPlayer(R + "/a.mkv", true));
        assertFalse(ProfileLock.allowsPlayer("content://x", false));
    }

    @Test public void statsModulesHearNothingWhileRunning() {
        assertTrue(PlayerEventHub.observerOnly(Arrays.asList("player-events")));
        assertFalse(PlayerEventHub.observerOnly(Arrays.asList("player-events", "player-controls")));
        assertFalse(PlayerEventHub.observerOnly(Arrays.asList("player-events", "media-info")));
    }

    @Test public void pinWaits() {
        assertEquals(0, PinWait.left(4, 1000, 1, 1000, 1));
        assertEquals(30_000, PinWait.left(5, 1000, 1, 1000, 1));
        assertEquals(10_000, PinWait.left(5, 1000, 1, 21_000, 1));
        assertEquals(0, PinWait.left(5, 1000, 1, 31_000, 1));
        assertEquals("restart: wait starts again", 25_000, PinWait.left(5, 900_000, 1, 5_000, 2));
        assertEquals(1_800_000, PinWait.waitMs(50));
        assertTrue(ProfileLock.validPin("1234"));
        assertFalse(ProfileLock.validPin("123"));
        assertFalse(ProfileLock.validPin("12a4"));
    }
}
