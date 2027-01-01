package neel.nex.player;
import org.junit.Test;import static org.junit.Assert.*;import java.nio.file.*;
public class RemoteCvGuardTest{
 static String read(String p)throws Exception{return new String(Files.readAllBytes(Paths.get(p)),"UTF-8");}
 @Test public void cv()throws Exception{
  String w=read("src/main/java/neel/nex/player/RemoteWidgetProvider.java");
  // Pre-CR Chronometer pill restored; CR-CU ANR machinery gone.
  assertTrue(w.contains("setChronometer"));assertTrue(w.contains("\"setCountDown\""));
  assertTrue(w.contains("widgetNexRemoteTimerText"));
  for(String gone:new String[]{"pendingExpired","seenReceiver","holdExpired","expiredJobDone","pillTick","fadeExpiredWhenSeen","KEY_PENDING_EXPIRED","TimerTextCu"})assertFalse(gone,w.contains(gone));
  String sleep=read("src/main/java/neel/nex/player/RemoteSleepChunk.java");
  assertFalse(sleep.contains("expiredJobDone"));assertTrue(sleep.contains("timerEnded(app, 0L)"));
  assertTrue(sleep.contains("triggerAt < now - 1_000L"));
  for(String f:new String[]{"coral","sage","ocean","lavender","charcoal","warm_arcs","warm_dots","warm_blob"}){
   String l=read("src/main/res/layout/widget_nexremote_"+f+"_compact.xml");
   assertTrue(l.contains("<Chronometer"));assertTrue(l.contains("widgetNexRemoteTimerText"));}
  // CU keyboard frozen.
  String pad=read("src/main/java/neel/nex/player/RemotePadChunk.java");
  assertTrue(pad.contains("scheduleMirror()"));assertTrue(pad.contains("90L"));
  String g=read("build.gradle");assertTrue(g.contains("versionCode 223"));assertTrue(g.contains("'8.2.23'"));}}
