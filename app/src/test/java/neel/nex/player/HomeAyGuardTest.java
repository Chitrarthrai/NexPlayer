package neel.nex.player;
import org.junit.Test;
import static org.junit.Assert.*;
import java.nio.file.*;
public class HomeAyGuardTest {
    static String read(String p) throws Exception {
        return new String(Files.readAllBytes(Paths.get(p)), "UTF-8");
    }
    @Test public void usedPermilleMath() {
        assertEquals(0, HomeLiveChunk.usedPermille(0, 0));
        assertEquals(0, HomeLiveChunk.usedPermille(100, 100));
        assertEquals(500, HomeLiveChunk.usedPermille(100, 50));
        assertEquals(1000, HomeLiveChunk.usedPermille(100, 0));
        assertEquals(1000, HomeLiveChunk.usedPermille(100, -5));
    }
    @Test public void homeLayoutAy() throws Exception {
        String home = read("src/main/res/layout/activity_home.xml");
        int net = home.indexOf("btnNetworkStream");
        int add = home.indexOf("btnAddServer");
        int streams = home.indexOf("section_streams");
        int usb = home.indexOf("btnUsb");
        assertTrue(net > 0 && net < add && add < streams && streams < usb);
        assertTrue(home.contains("usbStorageBar"));
        assertTrue(home.contains("usbLiveDot"));
        String live = read("src/main/java/neel/nex/player/HomeLiveChunk.java");
        assertTrue(live.contains("StatFs"));
        assertTrue(live.contains("refreshLiveCards"));
        assertTrue(live.contains("ic_usb_connected_live"));
        String player = read("src/main/res/layout/activity_player.xml");
        assertFalse(player.contains("btnRemote"));
        assertTrue(player.contains("android:layout_width=\"42dp\""));
        String g = read("build.gradle");
        assertTrue(g.contains("versionCode 223"));
        assertTrue(g.contains("'8.2.23'"));
    }
}
