package neel.nex.player;
import org.junit.Test;
import java.nio.file.*;
import static org.junit.Assert.*;
public class RemoteCrGuardTest {
  static String read(String p)throws Exception{return new String(Files.readAllBytes(Paths.get(p)),"UTF-8");}
  @Test public void crPillRevertedCv()throws Exception{
    assertEquals("00:00",RemoteWidgetProvider.timerText(-20_000L));
    String w=read("src/main/java/neel/nex/player/RemoteWidgetProvider.java");
    assertFalse(w.contains("holdExpired"));
    assertFalse(w.contains("KEY_PENDING_EXPIRED"));
    assertFalse(w.contains("fadeExpiredWhenSeen"));
    assertFalse(w.contains("expiredJobDone"));
    String sleep=read("src/main/java/neel/nex/player/RemoteSleepChunk.java");
    assertTrue(sleep.contains("setAlarmClock(new AlarmManager.AlarmClockInfo("));
    assertTrue(w.contains("setCountDown"));
    assertFalse(w.contains("schedulePillTick"));
    assertFalse(sleep.contains("expiredJobDone(app)"));
    assertTrue(sleep.contains("triggerAt < now - 1_000L"));
    assertFalse(w.contains("final tick holds at zero itself"));
    assertTrue(w.contains("setChronometer"));
    assertFalse(w.contains("ACTION_CLOSE_SYSTEM_DIALOGS"));
    assertFalse(w.contains("watchForSeen"));
    String gr=read("build.gradle");
    assertTrue(gr.contains("versionCode 230"));assertTrue(gr.contains("'8.2.30'"));
  }
}
