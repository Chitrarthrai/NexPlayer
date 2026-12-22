package neel.nex.player.modules.watchstats;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

import org.junit.Test;

public class VideoIdTest {
    private static String show(String uri) {
        VideoId v = VideoId.of(uri);
        assertNotNull(uri, v);
        return v.show;
    }

    @Test public void seasonFolderUsesTheShowAbove() {
        for (String s : new String[]{"Season 1", "S01", "Staffel 2", "Specials", "Season%201",
                "season 02 1080p"}) {
            assertEquals(s, "Dark", show("file:///storage/emulated/0/TV/Dark/" + s + "/e1.mkv"));
        }
    }

    @Test public void folderIsTheShow() {
        assertEquals("Planet Earth", show("smb://nas/media/Planet%20Earth/e1.mkv"));
        assertEquals("Movies", show("/storage/emulated/0/Movies/a.mp4"));
        assertEquals("100% Wolf", show("/storage/emulated/0/100% Wolf/a.mp4"));
        assertEquals("Seasons", show("/storage/emulated/0/Seasons/a.mp4"));
    }

    @Test public void noUsefulParent() {
        assertEquals("Season 1", show("smb://nas/Season 1/e1.mkv"));
        assertEquals("Season 1", show("/storage/emulated/0/Season 1/e1.mkv"));
        assertEquals("Internal storage", show("/storage/emulated/0/a.mp4"));
        assertEquals("SD card", show("/storage/12AB-34CD/a.mp4"));
    }

    @Test public void dlnaAndOpenWithHaveNoShow() {
        assertEquals("", show("http://192.168.1.41:2869/x/22.mp4"));
        assertEquals("", show("content://media/external/video/5"));
        assertNotEquals(VideoId.of("http://a/1.mp4").file, VideoId.of("http://a/2.mp4").file);
    }

    @Test public void vaultAndHiddenAreNeverRecorded() {
        for (String u : new String[]{"http://127.0.0.1:4000/token", "http://localhost/x",
                "HTTP://LOCALHOST:9/x", "http://[::1]:80/x",
                "/storage/emulated/0/.private/a.mp4", "/storage/emulated/0/Movies/.a.mp4",
                "smb://nas/m/%2Ehid/a.mkv", "smb://nas/m/%252Ehid/a.mkv",
                "smb://nas/m/a%2F.hid/a.mkv", null, ""}) {
            assertNull(String.valueOf(u), VideoId.of(u));
        }
    }

    @Test public void seasonIsPartOfTheFile() {
        assertNotEquals(VideoId.of("/s/Dark/Season 1/01.mkv").file,
                VideoId.of("/s/Dark/Season 2/01.mkv").file);
    }

    @Test public void sameEpisodeFromTwoPlacesIsOneFile() {
        VideoId a = VideoId.of("smb://nas/tv/Dark/Season%201/01.mkv");
        VideoId b = VideoId.of("file:///storage/emulated/0/Dark/Season 1/01.mkv");
        assertEquals(a.show, b.show);
        assertEquals(a.file, b.file);
        assertEquals(12, a.file.length());
    }
}
