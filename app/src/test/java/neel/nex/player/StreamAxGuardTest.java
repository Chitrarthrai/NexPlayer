package neel.nex.player;
import org.junit.Test;
import static org.junit.Assert.*;
import java.nio.file.*;
import java.util.*;
public class StreamAxGuardTest {
    static String read(String p) throws Exception {
        return new String(Files.readAllBytes(Paths.get(p)), "UTF-8");
    }
    @Test public void headersSanitisedLikeNextPlayer() {
        Map<String,String> h = StreamApiChunk.headers(new String[]{
            "User-Agent","UA/1","Referer","https://x/","Bad Name","v",
            "X-Ok","a\r\nInjected: 1","Cookie","c=1"});
        assertEquals(3, h.size());
        assertTrue(StreamApiChunk.vlcOptions(h).contains(":http-user-agent=UA/1"));
        assertTrue(StreamApiChunk.vlcOptions(h).contains(":http-referrer=https://x/"));
    }
    @Test public void manifestAndHomeWired() throws Exception {
        String m = read("src/main/AndroidManifest.xml");
        assertTrue(m.contains("android:scheme=\"https\" android:mimeType=\"video/*\""));
        assertTrue(m.contains("application/vnd.apple.mpegurl"));
        assertTrue(m.contains("android:scheme=\"rtsp\""));
        String home = read("src/main/res/layout/activity_home.xml");
        assertTrue(home.contains("btnNetworkStream"));
        String open = read("src/main/java/neel/nex/player/OpenWithActivity.java");
        assertTrue(open.contains("StreamApiChunk.isStreamScheme"));
    }
}
